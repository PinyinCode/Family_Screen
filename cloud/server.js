const crypto = require("crypto");
const express = require("express");
const fs = require("fs");
const http = require("http");
const multer = require("multer");
const path = require("path");
const { WebSocketServer, WebSocket } = require("ws");
const { registerTelegram } = require("./telegram");
const {
  UPLOADS_DIR,
  initStore,
  isPostgresEnabled,
  getState,
  saveState,
  saveStateNow,
  saveMediaBinary,
  readMediaBinary,
  deleteMediaItems,
  addAudit,
  randomToken,
  generatePinCode,
  cleanupExpired
} = require("./store");

const { mergeUsageSessions, buildUsageResponse } = require("./usage");

const PORT = Number(process.env.PORT || 3000);
const PUBLIC_BASE_URL = (process.env.PUBLIC_BASE_URL || "").replace(/\/+$/, "");
const MEDIA_SIGNING_SECRET = process.env.MEDIA_SIGNING_SECRET || crypto.randomBytes(32).toString("hex");
const MEDIA_RETENTION_DAYS = Number(process.env.MEDIA_RETENTION_DAYS || 14);
const MAX_MESSAGES_HISTORY = Number(process.env.MAX_MESSAGES_HISTORY || 500);
const ALLOWED_MIME = new Set(["image/jpeg", "image/png", "image/webp"]);
const EXT_BY_MIME = { "image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp" };

if (!process.env.MEDIA_SIGNING_SECRET) {
  console.warn("[LƯU Ý] Chưa đặt MEDIA_SIGNING_SECRET — dùng khóa tạm thời cho phiên chạy này.");
}

const app = express();
app.use(express.json({ limit: "1mb" }));

// CORS headers for optional standalone Sender hosting
app.use((req, res, next) => {
  res.setHeader("Access-Control-Allow-Origin", "*");
  res.setHeader("Access-Control-Allow-Headers", "Content-Type, Authorization");
  res.setHeader("Access-Control-Allow-Methods", "GET, POST, DELETE, OPTIONS");
  if (req.method === "OPTIONS") return res.sendStatus(204);
  next();
});

// Track connected TV WebSockets: deviceId -> Set<WebSocket>
const tvSockets = new Map();
// Track pairing sockets waiting for confirmation: pairToken -> WebSocket
const pairingSockets = new Map();

function baseUrlFromReq(req) {
  if (PUBLIC_BASE_URL) return PUBLIC_BASE_URL;
  const proto = req.headers["x-forwarded-proto"] || req.protocol || "http";
  return `${proto}://${req.headers.host}`;
}

function extractBearer(req) {
  const auth = req.headers.authorization || "";
  if (auth.toLowerCase().startsWith("bearer ")) return auth.slice(7).trim();
  if (typeof req.query.token === "string") return req.query.token.trim();
  return "";
}

function describeClient(userAgent) {
  const ua = String(userAgent || "");
  const os = /iPad/.test(ua) ? "iPad" : /iPhone/.test(ua) ? "iPhone" : /Android/.test(ua) ? "Android"
    : /Windows/.test(ua) ? "Windows" : /Mac OS X/.test(ua) ? "Mac" : /Linux/.test(ua) ? "Linux" : "";
  const browser = /Zalo/i.test(ua) ? "Zalo" : /FBAN|FBAV/.test(ua) ? "Facebook" : /Edg/.test(ua) ? "Edge"
    : /SamsungBrowser/.test(ua) ? "Samsung Internet" : /CocCoc|coc_coc/i.test(ua) ? "Cốc Cốc"
    : /Firefox|FxiOS/.test(ua) ? "Firefox" : /Chrome|CriOS/.test(ua) ? "Chrome" : /Safari/.test(ua) ? "Safari" : "";
  return [os, browser].filter(Boolean).join(" · ") || "Thiết bị không rõ";
}

function findSender(token) {
  if (!token) return null;
  const sender = getState().senders.find((s) => s.senderToken === token && !s.revoked) || null;
  // Để TV cho bố mẹ biết điện thoại nào còn dùng; được lưu cùng lần ghi trạng thái kế tiếp.
  if (sender) sender.lastSeenMs = Date.now();
  return sender;
}

function findDevice(token) {
  if (!token) return null;
  return getState().devices.find((d) => d.deviceToken === token && !d.revoked) || null;
}

function signMediaUrl(baseUrl, mediaId, ttlSeconds = 600) {
  const exp = Math.floor(Date.now() / 1000) + ttlSeconds;
  const sig = crypto
    .createHmac("sha256", MEDIA_SIGNING_SECRET)
    .update(`${mediaId}:${exp}`)
    .digest("hex");
  return `${baseUrl}/api/media/${mediaId}?exp=${exp}&sig=${sig}`;
}

function verifyMediaSig(mediaId, expStr, sig) {
  const exp = Number(expStr);
  if (!Number.isFinite(exp) || exp < Math.floor(Date.now() / 1000)) return false;
  if (!sig) return false;
  const expected = crypto
    .createHmac("sha256", MEDIA_SIGNING_SECRET)
    .update(`${mediaId}:${exp}`)
    .digest("hex");
  try {
    return crypto.timingSafeEqual(Buffer.from(sig), Buffer.from(expected));
  } catch {
    return false;
  }
}

function clampDurationSeconds(raw) {
  const num = Number(raw);
  if (!Number.isFinite(num)) return 30;
  return Math.max(5, Math.min(3600, Math.round(num)));
}

function toWireMessage(msg, baseUrl) {
  return {
    type: "MESSAGE_NEW",
    id: msg.id,
    seq: msg.seq,
    sender: msg.senderName,
    text: msg.text,
    body: msg.text,
    imageUrl: msg.mediaId ? signMediaUrl(baseUrl, msg.mediaId, 900) : null,
    priority: msg.priority,
    durationSeconds: clampDurationSeconds(msg.durationSeconds),
    turnOffTvAfter: Boolean(msg.turnOffTvAfter),
    lockTvAfter: Boolean(msg.lockTvAfter),
    ts: msg.createdAtMs
  };
}

function sendToTv(deviceId, payload) {
  const set = tvSockets.get(deviceId);
  if (!set || set.size === 0) return 0;
  const raw = JSON.stringify(payload);
  let sent = 0;
  for (const ws of set) {
    if (ws.readyState === WebSocket.OPEN) {
      ws.send(raw);
      sent += 1;
    }
  }
  return sent;
}

// Configure safe multer upload
const storage = multer.diskStorage({
  destination: (_req, _file, cb) => cb(null, UPLOADS_DIR),
  filename: (_req, file, cb) => {
    const ext = EXT_BY_MIME[file.mimetype] || ".bin";
    cb(null, `${crypto.randomUUID()}${ext}`);
  }
});

const upload = multer({
  storage,
  limits: { fileSize: 5 * 1024 * 1024 },
  fileFilter: (_req, file, cb) => {
    if (!ALLOWED_MIME.has(file.mimetype)) {
      return cb(new Error("Chỉ hỗ trợ ảnh JPG, PNG hoặc WebP."));
    }
    cb(null, true);
  }
});

function isDeviceOnline(deviceId) {
  if ((tvSockets.get(deviceId)?.size || 0) > 0) return true;
  const dev = getState().devices.find((d) => d.deviceId === deviceId && !d.revoked);
  return Boolean(dev && Date.now() - (dev.lastSeenMs || 0) < 75_000);
}

function recordDeviceSessionStart(device, rawMs) {
  if (!device) return false;
  const ms = Number(rawMs);
  if (!Number.isFinite(ms) || ms < 1_577_836_800_000 || ms > Date.now() + 5 * 60_000) {
    return false;
  }
  const prev = Number(device.sessionStartedAtMs || 0);
  if (!prev || Math.abs(ms - prev) > 5_000) {
    device.sessionStartedAtMs = Math.round(ms);
    return true;
  }
  return false;
}

function getDeviceSessionStartedAtMs(deviceId) {
  const dev = getState().devices.find((d) => d.deviceId === deviceId && !d.revoked);
  const ms = Number(dev?.sessionStartedAtMs || 0);
  return Number.isFinite(ms) && ms > 0 ? ms : null;
}

const DEFAULT_LOCK_MESSAGE = "Đã hết giờ xem tivi";

function ensureDeviceLock(device) {
  if (!device) return null;
  if (!device.lockState || typeof device.lockState !== "object") {
    device.lockState = {
      locked: false,
      lockMessage: DEFAULT_LOCK_MESSAGE,
      lockVersion: 0,
      hasPin: false,
      pinSalt: "",
      pinHash: "",
      pinVersion: 0,
      pinChangeRequest: null,
      canStandby: false,
      standbyRequestedAtMs: 0
    };
  }
  return device.lockState;
}

const NO_PIN_ERROR = "TV chưa cài mã PIN nên không thể khóa. Hãy đặt PIN 4 số trước.";

function hasTvPin(device) {
  const ls = ensureDeviceLock(device);
  return Boolean(ls?.hasPin || (ls?.pinSalt && ls?.pinHash));
}

function publicLockFieldsForPhone(device) {
  const ls = ensureDeviceLock(device);
  return {
    tvLocked: Boolean(ls?.locked),
    tvLockMessage: ls?.lockMessage || DEFAULT_LOCK_MESSAGE,
    tvHasPin: Boolean(ls?.hasPin || (ls?.pinSalt && ls?.pinHash)),
    tvLockVersion: Number(ls?.lockVersion || 0),
    tvCanStandby: Boolean(ls?.canStandby)
  };
}

function lockStateForTv(device) {
  const ls = ensureDeviceLock(device);
  return {
    locked: Boolean(ls?.locked),
    lockMessage: ls?.lockMessage || DEFAULT_LOCK_MESSAGE,
    lockVersion: Number(ls?.lockVersion || 0),
    hasPin: Boolean(ls?.hasPin || (ls?.pinSalt && ls?.pinHash)),
    pinSalt: ls?.pinSalt || "",
    pinHash: ls?.pinHash || "",
    pinVersion: Number(ls?.pinVersion || 0),
    standbyRequestedAtMs: Number(ls?.standbyRequestedAtMs || 0),
    updateRequestedAtMs: Number(ls?.updateRequestedAtMs || 0)
  };
}

function hashPinWithSalt(pin, salt) {
  return crypto.createHash("sha256").update(`${salt}:${pin}`).digest("hex");
}


// ---- Health ----
app.get("/api/health", (_req, res) => {
  const state = getState();
  const activeDevices = state.devices.filter((d) => !d.revoked);
  const onlineTvs = activeDevices.filter((d) => isDeviceOnline(d.deviceId)).length;
  res.json({
    ok: true,
    onlineTvs,
    totalDevices: activeDevices.length,
    totalMessages: state.messages.length,
    storage: isPostgresEnabled() ? "postgres" : "file",
    ts: Date.now()
  });
});

// ---- Pairing ----
app.post("/api/pair/create", (req, res) => {
  cleanupExpired(MEDIA_RETENTION_DAYS);
  const state = getState();
  const deviceId = String(req.body?.deviceId || `TV-${crypto.randomUUID().slice(0, 8).toUpperCase()}`);
  const deviceName = String(req.body?.deviceName || "Tivi Phòng Khách").slice(0, 60);
  const deviceModel = String(req.body?.deviceModel || "Android TV").slice(0, 60);
  const pairCode = generatePinCode();
  const pairToken = randomToken(16);
  const expiresAtMs = Date.now() + 5 * 60 * 1000;

  state.pairSessions.push({
    pairCode,
    pairToken,
    deviceId,
    deviceName,
    deviceModel,
    expiresAtMs,
    claimedBy: null
  });
  saveState();
  addAudit("PAIR_CREATE", `Tạo mã ghép nối ${pairCode} cho ${deviceName} (${deviceId})`);

  const baseUrl = baseUrlFromReq(req);
  res.json({
    pairCode,
    pairToken,
    deviceId,
    expiresAtMs,
    pairUrl: `${baseUrl}/?code=${pairCode}`
  });
});

app.post("/api/pair/claim", (req, res) => {
  cleanupExpired(MEDIA_RETENTION_DAYS);
  const state = getState();
  const pairCode = String(req.body?.pairCode || "").trim();
  const senderName = String(req.body?.senderName || "Bố mẹ").trim().slice(0, 40) || "Bố mẹ";

  const session = state.pairSessions.find((p) => p.pairCode === pairCode);
  if (!session) {
    return res.status(404).json({ error: "Không tìm thấy mã ghép nối này. Hãy kiểm tra lại 6 số trên tivi." });
  }
  if (session.expiresAtMs < Date.now()) {
    return res.status(410).json({ error: "Mã ghép nối đã hết hạn. Hãy bấm lấy mã mới trên tivi." });
  }
  if (session.claimedBy) {
    return res.status(409).json({ error: "Mã này đã được dùng rồi. Hãy lấy mã mới trên tivi." });
  }

  let device = state.devices.find((d) => d.deviceId === session.deviceId);
  if (!device) {
    device = {
      deviceId: session.deviceId,
      deviceName: session.deviceName,
      deviceModel: session.deviceModel,
      deviceToken: randomToken(24),
      createdAtMs: Date.now(),
      lastSeenMs: Date.now(),
      revoked: false
    };
    state.devices.push(device);
  } else {
    device.deviceName = session.deviceName;
    device.revoked = false;
  }

  const senderId = `SND-${crypto.randomUUID().slice(0, 8).toUpperCase()}`;
  const senderToken = randomToken(24);
  state.senders.push({
    senderId,
    senderName,
    deviceId: device.deviceId,
    senderToken,
    createdAtMs: Date.now(),
    lastSeenMs: Date.now(),
    clientLabel: describeClient(req.headers["user-agent"]),
    revoked: false
  });
  session.claimedBy = senderId;
  saveStateNow();
  addAudit("PAIR_CLAIM", `${senderName} đã ghép nối với ${device.deviceName}`);

  // Notify TV waiting on pairingSocket immediately
  const waitWs = pairingSockets.get(session.pairToken);
  if (waitWs && waitWs.readyState === WebSocket.OPEN) {
    waitWs.send(
      JSON.stringify({
        type: "PAIR_CONFIRMED",
        deviceId: device.deviceId,
        deviceToken: device.deviceToken
      })
    );
    pairingSockets.delete(session.pairToken);
  }

  res.json({
    senderId,
    senderName,
    senderToken,
    device: {
      deviceId: device.deviceId,
      deviceName: device.deviceName,
      deviceModel: device.deviceModel,
      online: isDeviceOnline(device.deviceId)
    }
  });
});

// HTTPS backup polling for TV pairing confirmation (in case WebSocket hiccups during pairing)
app.get("/api/pair/status", (req, res) => {
  const pairToken = String(req.query.pairToken || "").trim();
  if (!pairToken) return res.status(400).json({ error: "Thiếu pairToken" });
  const state = getState();
  const session = state.pairSessions.find((p) => p.pairToken === pairToken);
  if (!session) return res.status(404).json({ status: "EXPIRED" });
  if (session.claimedBy) {
    const device = state.devices.find((d) => d.deviceId === session.deviceId && !d.revoked);
    if (device) {
      return res.json({
        status: "CONFIRMED",
        deviceId: device.deviceId,
        deviceToken: device.deviceToken
      });
    }
  }
  if (session.expiresAtMs < Date.now()) {
    return res.json({ status: "EXPIRED" });
  }
  return res.json({ status: "WAITING" });
});


app.delete("/api/devices/:deviceId", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa xác thực điện thoại." });
  const deviceId = String(req.params.deviceId || "").trim();
  if (!deviceId || sender.deviceId !== deviceId) return res.status(403).json({ error: "Chỉ có thể xóa TV bằng kết nối đã ghép nối với chính TV đó." });
  const state = getState();
  const device = state.devices.find((d) => d.deviceId === deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "TV này đã được xóa hoặc không còn ghép nối." });
  device.revoked = true;
  device.deviceToken = randomToken(24);
  device.revokedAtMs = Date.now();
  for (const item of state.senders) if (item.deviceId === deviceId) item.revoked = true;
  const pendingPairs = state.pairSessions.filter((p) => p.deviceId === deviceId);
  state.pairSessions = state.pairSessions.filter((p) => p.deviceId !== deviceId);
  for (const pending of pendingPairs) {
    const waiting = pairingSockets.get(pending.pairToken);
    if (waiting && waiting.readyState === WebSocket.OPEN) waiting.close(4001, "TV pairing removed");
    pairingSockets.delete(pending.pairToken);
  }
  for (const [userId, selectedId] of Object.entries(state.telegramDeviceSelections || {})) {
    if (String(selectedId) === deviceId) delete state.telegramDeviceSelections[userId];
  }
  const sockets = tvSockets.get(deviceId);
  if (sockets) {
    for (const ws of sockets) if (ws.readyState === WebSocket.OPEN) ws.close(4001, "TV pairing revoked");
    tvSockets.delete(deviceId);
  }
  saveStateNow();
  addAudit("DEVICE_REVOKE", "Đã xóa ghép nối TV " + (device.deviceName || deviceId) + "; thu hồi tất cả điện thoại và lựa chọn Telegram.");
  res.json({ ok: true, deviceId, revoked: true });
});

// ---- Media upload & signed download ----
app.post("/api/media", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });

  upload.single("image")(req, res, async (err) => {
    if (err) {
      return res.status(400).json({ error: err.message || "Tải ảnh thất bại." });
    }
    if (!req.file) {
      return res.status(400).json({ error: "Bạn chưa chọn ảnh nào." });
    }
    try {
      const mediaId = path.parse(req.file.filename).name;
      const meta = {
        mediaId,
        filename: req.file.filename,
        mimeType: req.file.mimetype,
        sizeBytes: req.file.size,
        deviceId: sender.deviceId,
        createdAtMs: Date.now()
      };
      await saveMediaBinary(meta, req.file.path);
      addAudit("MEDIA_UPLOAD", `${sender.senderName} tải ảnh (${Math.round(req.file.size / 1024)}KB)`);
      res.json({
        mediaId,
        sizeBytes: req.file.size,
        previewUrl: signMediaUrl(baseUrlFromReq(req), mediaId, 900)
      });
    } catch (dbErr) {
      console.error("Lỗi lưu ảnh:", dbErr.message);
      res.status(500).json({ error: "Không lưu được ảnh trên máy chủ." });
    }
  });
});

app.get("/api/media/:mediaId", async (req, res) => {
  const { mediaId } = req.params;
  const { exp, sig } = req.query;
  const sender = findSender(extractBearer(req));
  const device = findDevice(extractBearer(req));
  const sigOk = verifyMediaSig(mediaId, exp, sig);
  if (!sigOk && !sender && !device) {
    return res.status(403).json({ error: "Đường dẫn ảnh đã hết hạn hoặc không hợp lệ." });
  }
  const item = getState().media.find((m) => m.mediaId === mediaId);
  if (!item) return res.status(404).json({ error: "Không tìm thấy ảnh." });
  try {
    const media = await readMediaBinary(item);
    if (!media) return res.status(404).json({ error: "Ảnh đã bị xóa." });
    res.setHeader("Content-Type", media.mimeType);
    res.setHeader("Cache-Control", "private, max-age=300");
    res.send(media.buffer);
  } catch (dbErr) {
    console.error("Lỗi đọc ảnh:", dbErr.message);
    res.status(500).json({ error: "Không tải được ảnh." });
  }
});

// ---- Messages ----
app.post("/api/messages", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });

  const state = getState();
  const clientMsgId = String(req.body?.clientMsgId || crypto.randomUUID()).slice(0, 80);
  const text = String(req.body?.text || "").trim().slice(0, 500);
  const mediaId = req.body?.mediaId ? String(req.body.mediaId) : null;
  const priority = req.body?.priority === "IMPORTANT" ? "IMPORTANT" : "NORMAL";
  const durationSeconds = clampDurationSeconds(req.body?.durationSeconds);
  const turnOffTvAfter = Boolean(req.body?.turnOffTvAfter);
  const lockTvAfter = Boolean(req.body?.lockTvAfter);
  if (lockTvAfter) {
    const target = state.devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
    if (target && !hasTvPin(target)) return res.status(409).json({ error: NO_PIN_ERROR });
  }
  const customSenderName = String(req.body?.senderName || "").trim().slice(0, 40);
  const effectiveSenderName = customSenderName || sender.senderName;

  if (!text && !mediaId) {
    return res.status(400).json({ error: "Hãy nhập tin nhắn hoặc chọn ảnh trước khi gửi." });
  }

  // Idempotency check
  const duplicate = state.messages.find(
    (m) => m.senderId === sender.senderId && m.clientMsgId === clientMsgId
  );
  if (duplicate) {
    return res.json({
      message: duplicate,
      deduplicated: true,
      tvOnline: isDeviceOnline(sender.deviceId)
    });
  }

  if (mediaId && !state.media.some((m) => m.mediaId === mediaId && m.deviceId === sender.deviceId)) {
    return res.status(400).json({ error: "Ảnh đính kèm không hợp lệ." });
  }

  state.lastSeq += 1;
  const msg = {
    id: `msg-${crypto.randomUUID().slice(0, 10)}`,
    seq: state.lastSeq,
    deviceId: sender.deviceId,
    senderId: sender.senderId,
    senderName: effectiveSenderName,
    clientMsgId,
    text: text || "Hình ảnh từ gia đình",
    mediaId,
    priority,
    durationSeconds,
    turnOffTvAfter,
    lockTvAfter,
    status: "QUEUED",
    createdAtMs: Date.now(),
    displayedAtMs: null
  };
  state.messages.unshift(msg);
  if (state.messages.length > MAX_MESSAGES_HISTORY) {
    state.messages.length = MAX_MESSAGES_HISTORY;
  }
  saveStateNow();

  const baseUrl = baseUrlFromReq(req);
  const pushedCount = sendToTv(sender.deviceId, toWireMessage(msg, baseUrl));
  if (pushedCount > 0) {
    msg.status = "SENT";
    saveState();
  }
  addAudit(
    "MESSAGE_NEW",
    `${effectiveSenderName} gửi tin #${msg.seq} (${durationSeconds}s${turnOffTvAfter ? ", tắt TV" : ""}${lockTvAfter ? ", khóa TV" : ""}, ${pushedCount > 0 ? "TV online" : "chờ TV mở lại"})`
  );

  const dev = state.devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  res.status(201).json({
    message: {
      ...msg,
      imageUrl: msg.mediaId ? signMediaUrl(baseUrl, msg.mediaId, 900) : null
    },
    tvOnline: pushedCount > 0 || isDeviceOnline(sender.deviceId),
    tvSessionStartedAtMs: getDeviceSessionStartedAtMs(sender.deviceId),
    ...publicLockFieldsForPhone(dev)
  });
});

let telegramBot = null;

// "Đã tắt bằng điều khiển" là trạng thái cuối: ack DISPLAYED đến muộn không được ghi đè.
function applyAck(msg, state) {
  if (msg.status === "CLOSED_BY_REMOTE") return;
  msg.status = state;
  msg.displayedAtMs = Date.now();
  if (state === "CLOSED_BY_REMOTE") telegramBot?.notifyClosed(msg);
}

app.post("/api/messages/:id/ack", (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  device.lastSeenMs = Date.now();
  const msg = getState().messages.find(
    (m) => m.id === req.params.id && m.deviceId === device.deviceId
  );
  if (!msg) return res.status(404).json({ error: "Không tìm thấy tin nhắn." });
  applyAck(msg, String(req.body?.state || "DISPLAYED"));
  saveState();
  res.json({ ok: true });
});

app.post("/api/messages/:id/dismiss", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });

  const msg = getState().messages.find(
    (m) => m.id === req.params.id && m.deviceId === sender.deviceId
  );
  if (!msg) return res.status(404).json({ error: "Không tìm thấy tin nhắn." });
  const sent = sendToTv(sender.deviceId, { type: "DISMISS", messageId: msg.id });
  res.json({ ok: true, tvOnline: sent > 0 || isDeviceOnline(sender.deviceId) });
});

app.delete("/api/messages/:id", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });

  const state = getState();
  const idx = state.messages.findIndex(
    (m) => m.id === req.params.id && m.deviceId === sender.deviceId
  );
  if (idx === -1) return res.status(404).json({ error: "Không tìm thấy tin nhắn để xóa." });

  const [removed] = state.messages.splice(idx, 1);
  if (removed.mediaId) {
    deleteMediaItems([removed.mediaId], sender.deviceId);
  }
  saveStateNow();
  addAudit("MESSAGE_DELETE", `${sender.senderName} đã xóa tin #${removed.seq}`);
  res.json({ ok: true, deletedId: removed.id });
});

app.delete("/api/messages", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });

  const state = getState();
  const removedMediaIds = [];
  const keep = [];
  let deletedCount = 0;
  for (const m of state.messages) {
    if (m.deviceId === sender.deviceId) {
      deletedCount += 1;
      if (m.mediaId) removedMediaIds.push(m.mediaId);
    } else {
      keep.push(m);
    }
  }
  state.messages = keep;
  if (removedMediaIds.length > 0) {
    deleteMediaItems(removedMediaIds, sender.deviceId);
  }
  saveStateNow();
  addAudit("MESSAGE_CLEAR_ALL", `${sender.senderName} đã xóa toàn bộ ${deletedCount} tin đã gửi`);
  res.json({ ok: true, deletedCount });
});

app.get("/api/messages", (req, res) => {
  const token = extractBearer(req);
  const sender = findSender(token);
  const device = findDevice(token);
  if (!sender && !device) return res.status(401).json({ error: "Chưa xác thực thiết bị." });

  if (device) {
    const now = Date.now();
    const prevSeen = Number(device.lastSeenMs || 0);
    const sessionChanged = recordDeviceSessionStart(device, req.query.sessionStartedAtMs);
    if (req.query.canStandby !== undefined) {
      const ls = ensureDeviceLock(device);
      ls.canStandby = req.query.canStandby === "1" || req.query.canStandby === "true";
    }
    device.lastSeenMs = now;
    if (sessionChanged || now - prevSeen > 25_000) {
      saveState();
    }
  }

  const deviceId = sender ? sender.deviceId : device.deviceId;
  const targetDevice = device || getState().devices.find((d) => d.deviceId === deviceId && !d.revoked);
  const sinceSeq = Number(req.query.sinceSeq || 0);
  const baseUrl = baseUrlFromReq(req);

  let items = getState().messages.filter((m) => m.deviceId === deviceId && m.seq > sinceSeq);
  if (device && sinceSeq > 0) {
    items = items.slice().sort((a, b) => a.seq - b.seq);
  }
  items = items.slice(0, 100).map((m) => ({
    ...m,
    telegramChatId: undefined,
    durationSeconds: clampDurationSeconds(m.durationSeconds),
    turnOffTvAfter: Boolean(m.turnOffTvAfter),
    lockTvAfter: Boolean(m.lockTvAfter),
    imageUrl: m.mediaId ? signMediaUrl(baseUrl, m.mediaId, 900) : null
  }));

  res.json({
    messages: items,
    tvOnline: isDeviceOnline(deviceId),
    tvSessionStartedAtMs: getDeviceSessionStartedAtMs(deviceId),
    ...publicLockFieldsForPhone(targetDevice),
    deviceName: targetDevice?.deviceName || "",
    // Chỉ đổi khi tên được đặt qua /api/tv/name, để TV không ghi đè tên vừa sửa tại chỗ.
    nameUpdatedAtMs: Number(targetDevice?.nameUpdatedAtMs || 0),
    ...(device ? { lockState: lockStateForTv(targetDevice) } : {})
  });
});

// ---- Child Lock, PIN & Remote Standby ----
// ---- TV on/off history ----
app.post("/api/tv/pin-unlocked", async (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  const eventId = Number(req.body?.eventId);
  if (!Number.isSafeInteger(eventId) || eventId <= 0) return res.status(400).json({ error: "eventId không hợp lệ." });
  if (Number(device.telegramPinUnlockNotifiedEventId || 0) >= eventId) {
    return res.json({ ok: true, duplicate: true, telegramNotified: true });
  }
  const isNewEvent = Number(device.lastPinUnlockEventId || 0) < eventId;
  if (isNewEvent) {
    device.lastPinUnlockEventId = eventId;
    device.lastPinUnlockAtMs = Date.now();
    await saveStateNow();
    addAudit("TV_PIN_UNLOCK", `${device.deviceName || device.deviceId} đã mở khóa TV bằng PIN trên điều khiển TV`);
  }
  const notified = await telegramBot?.notifyPinUnlock(device, eventId).catch((error) => {
    console.error("[Telegram] Không gửi được thông báo mở khóa PIN:", error.message);
    return false;
  });
  if (notified) {
    device.telegramPinUnlockNotifiedEventId = eventId;
    await saveStateNow();
  }
  res.json({ ok: true, telegramNotified: Boolean(notified) });
});

app.post("/api/tv/usage", (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  const now = Date.now();
  device.lastSeenMs = now;
  device.usageReportedAtMs = now;
  let changed = mergeUsageSessions(device, req.body?.sessions);
  const appVersion = String(req.body?.appVersion || "").slice(0, 20);
  const updateStatus = String(req.body?.updateStatus || "").slice(0, 200);
  if (device.appVersion !== appVersion || device.updateStatus !== updateStatus) changed = true;
  device.appVersion = appVersion;
  device.updateStatus = updateStatus;
  // Heartbeats only move timestamps: persist them at most once a minute.
  if (changed || now - Number(device.usageSavedAtMs || 0) > 60_000) {
    device.usageSavedAtMs = now;
    saveState();
  }
  res.json({ ok: true });
});

app.get("/api/tv/usage", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });
  res.json(buildUsageResponse(device, Date.now()));
});

app.post("/api/tv/update", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });
  const requestedAtMs = Date.now();
  ensureDeviceLock(device).updateRequestedAtMs = requestedAtMs;
  saveStateNow();
  const sent = sendToTv(device.deviceId, {
    type: "TV_UPDATE",
    ts: requestedAtMs
  });
  addAudit("TV_UPDATE", `${sender.senderName} yêu cầu TV cập nhật ứng dụng (${sent > 0 ? "đã gửi trực tiếp" : "đang chờ TV đồng bộ"})`);
  res.json({ ok: true, tvOnline: sent > 0 || isDeviceOnline(device.deviceId), delivered: sent > 0 });
});

app.post("/api/tv/lock", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });
  if (!hasTvPin(device)) return res.status(409).json({ error: NO_PIN_ERROR });

  const lockMessage = String(req.body?.message || "").trim().slice(0, 120) || DEFAULT_LOCK_MESSAGE;
  const standby = Boolean(req.body?.standby);
  const version = Date.now();
  const ls = ensureDeviceLock(device);
  ls.locked = true;
  ls.lockMessage = lockMessage;
  ls.lockVersion = version;
  if (standby) ls.standbyRequestedAtMs = version;
  saveStateNow();

  const sent = sendToTv(device.deviceId, {
    type: "TV_LOCK",
    lockMessage,
    standby,
    lockVersion: version,
    ts: version
  });
  addAudit("TV_LOCK", `${sender.senderName} khóa TV${standby ? " + Standby" : ""} (${sent > 0 ? "online" : "chờ TV"})`);
  res.json({ ok: true, tvOnline: sent > 0 || isDeviceOnline(device.deviceId), ...publicLockFieldsForPhone(device) });
});

app.post("/api/tv/unlock", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });

  const version = Date.now();
  const ls = ensureDeviceLock(device);
  ls.locked = false;
  ls.lockVersion = version;
  saveStateNow();

  const sent = sendToTv(device.deviceId, {
    type: "TV_UNLOCK",
    lockVersion: version,
    ts: version
  });
  addAudit("TV_UNLOCK", `${sender.senderName} mở khóa TV (${sent > 0 ? "online" : "chờ TV"})`);
  res.json({ ok: true, tvOnline: sent > 0 || isDeviceOnline(device.deviceId), ...publicLockFieldsForPhone(device) });
});

app.post("/api/tv/standby", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });

  const ts = Date.now();
  const ls = ensureDeviceLock(device);
  ls.standbyRequestedAtMs = ts;
  saveState();

  const sent = sendToTv(device.deviceId, {
    type: "TV_STANDBY",
    standbyRequestedAtMs: ts,
    ts
  });
  addAudit("TV_STANDBY", `${sender.senderName} gửi lệnh tắt TV (Standby)`);
  res.json({ ok: true, tvOnline: sent > 0 || isDeviceOnline(device.deviceId), ...publicLockFieldsForPhone(device) });
});

app.post("/api/tv/pin", (req, res) => {
  return res.status(410).json({
    error: "PIN chỉ được tạo hoặc thay đổi trực tiếp trên TV. Hãy gửi yêu cầu để TV hiển thị hộp nhập PIN."
  });
});

app.post("/api/tv/pin-change-request", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });
  const ls = ensureDeviceLock(device);
  const recovery = Boolean(req.body?.recovery);
  if (recovery) {
    const resetToken = String(req.body?.resetToken || "");
    const grant = ls.pinResetGrant;
    if (!grant || grant.token !== resetToken || Number(grant.expiresAtMs || 0) < Date.now() || grant.usedAtMs ||
        ls.pinResetRequest?.status !== "APPROVED") {
      return res.status(403).json({ error: "Yêu cầu khôi phục chưa được duyệt hoặc đã hết hạn." });
    }
  }
  const requestId = crypto.randomUUID();
  const request = {
    id: requestId,
    status: "PENDING",
    recovery,
    createdAtMs: Date.now(),
    expiresAtMs: Date.now() + 5 * 60 * 1000,
    requestedBy: sender.senderName || "Điện thoại"
  };
  ls.pinChangeRequest = request;
  const pushed = sendToTv(device.deviceId, {
    type: "TV_PIN_CHANGE_REQUEST",
    pinRequestId: requestId,
    pinRecovery: recovery,
    ts: request.createdAtMs
  });
  if (!pushed) {
    ls.pinChangeRequest = null;
    if (recovery && ls.pinResetRequest) ls.pinResetRequest.status = "APPROVED";
    return res.status(409).json({ error: "TV đang offline. Chưa gửi được yêu cầu; PIN không thay đổi." });
  }
  if (recovery && ls.pinResetGrant) {
    ls.pinResetGrant.usedAtMs = Date.now();
    ls.pinResetGrant = null;
  }
  saveStateNow();
  addAudit("TV_PIN_CHANGE_REQUEST", sender.senderName + " yêu cầu TV xác nhận đổi PIN");
  res.status(202).json({ ok: true, tvOnline: true, requestId, status: "PENDING", expiresAtMs: request.expiresAtMs });
});

app.get("/api/tv/pin-change-status", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối với tivi." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy tivi." });
  const request = ensureDeviceLock(device).pinChangeRequest;
  if (!request || request.id !== String(req.query.requestId || "")) return res.json({ status: "NOT_FOUND" });
  if (request.status === "PENDING" && Number(request.expiresAtMs || 0) < Date.now()) request.status = "EXPIRED";
  res.json({ status: request.status, expiresAtMs: request.expiresAtMs || 0 });
});

app.post("/api/tv/pin-reset-request", async (req, res) => {
  const token = extractBearer(req);
  const sender = findSender(token);
  const device = sender
    ? getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked)
    : findDevice(token);
  if (!device) return res.status(401).json({ error: "Chưa xác thực TV hoặc điện thoại đã ghép nối." });
  const ls = ensureDeviceLock(device);
  if (!(ls.hasPin || (ls.pinSalt && ls.pinHash))) return res.status(400).json({ error: "TV chưa thiết lập PIN." });
  if (ls.pinResetRequest && ["PENDING", "APPROVED"].includes(ls.pinResetRequest.status) &&
      Number(ls.pinResetRequest.expiresAtMs || 0) > Date.now()) {
    return res.json({ ok: true, requestId: ls.pinResetRequest.id, status: ls.pinResetRequest.status });
  }
  const id = crypto.randomUUID();
  ls.pinResetRequest = { id, createdAtMs: Date.now(), expiresAtMs: Date.now() + 10 * 60 * 1000, status: "PENDING", requestedBy: sender ? "WEB" : "TV" };
  ls.pinResetGrant = null;
  await saveStateNow();
  if (!telegramBot?.requestPinReset) {
    ls.pinResetRequest = null;
    await saveStateNow();
    return res.status(503).json({ error: "Telegram chưa sẵn sàng hoặc chưa cấu hình nhóm gia đình." });
  }
  try {
    await telegramBot.requestPinReset(device, id);
    addAudit("TV_PIN_RESET_REQUEST", `${device.deviceName || device.deviceId} yêu cầu khôi phục PIN từ ${sender ? "giao diện web" : "TV"}`);
    return res.json({ ok: true, requestId: id, status: "PENDING", expiresAtMs: ls.pinResetRequest.expiresAtMs });
  } catch (error) {
    ls.pinResetRequest = null;
    await saveStateNow();
    return res.status(503).json({ error: "Không gửi được yêu cầu đến Telegram: " + error.message });
  }
});

app.get("/api/tv/pin-reset-status", (req, res) => {
  const token = extractBearer(req);
  const sender = findSender(token);
  const device = sender
    ? getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked)
    : findDevice(token);
  if (!device) return res.status(401).json({ error: "Chưa xác thực TV hoặc điện thoại đã ghép nối." });
  const ls = ensureDeviceLock(device);
  const request = ls.pinResetRequest;
  if (!request || Number(request.expiresAtMs || 0) < Date.now()) return res.json({ status: "EXPIRED" });
  if (request.status === "REJECTED") return res.json({ status: "REJECTED" });
  const grant = ls.pinResetGrant;
  if (grant && Number(grant.expiresAtMs || 0) >= Date.now() && !grant.usedAtMs) {
    return res.json({ status: "APPROVED", resetToken: grant.token, expiresAtMs: grant.expiresAtMs });
  }
  if (request.status === "APPROVED") return res.json({ status: "EXPIRED" });
  return res.json({ status: "PENDING", expiresAtMs: request.expiresAtMs });
});

// Web quản lý chỉ xem trạng thái, không nhận resetToken dùng để đặt PIN.
app.get("/api/tv/pin-reset-approval", (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy TV." });
  const request = ensureDeviceLock(device).pinResetRequest;
  if (!request || Number(request.expiresAtMs || 0) < Date.now()) return res.json({ status: "NONE" });
  res.json({ status: request.status, requestId: request.id, expiresAtMs: request.expiresAtMs, requestedBy: request.requestedBy || "TV", approvedBy: request.approvedBy || "" });
});

app.post("/api/tv/pin-reset-decision", async (req, res) => {
  const sender = findSender(extractBearer(req));
  if (!sender) return res.status(401).json({ error: "Chưa ghép nối." });
  const device = getState().devices.find((d) => d.deviceId === sender.deviceId && !d.revoked);
  if (!device) return res.status(404).json({ error: "Không tìm thấy TV." });
  const ls = ensureDeviceLock(device);
  const request = ls.pinResetRequest;
  const decision = String(req.body?.decision || "").toUpperCase();
  if (!["APPROVE", "REJECT"].includes(decision)) return res.status(400).json({ error: "Quyết định không hợp lệ." });
  if (!request || request.id !== String(req.body?.requestId || "") || Number(request.expiresAtMs || 0) < Date.now()) {
    return res.status(409).json({ error: "Yêu cầu đã hết hạn hoặc không còn tồn tại." });
  }
  if (request.status !== "PENDING") {
    return res.json({ ok: true, alreadyDecided: true, status: request.status });
  }
  let tvCommandSent = false;
  if (decision === "APPROVE") {
    // A TV-originated recovery request has no browser waiting to consume resetToken.
    // Push the approved recovery prompt directly to the TV over its authenticated WebSocket.
    if (request.requestedBy === "TV") {
      const pinRequestId = crypto.randomUUID();
      const pinChangeRequest = {
        id: pinRequestId,
        status: "PENDING",
        recovery: true,
        createdAtMs: Date.now(),
        expiresAtMs: Date.now() + 5 * 60 * 1000,
        requestedBy: "Khôi phục PIN từ giao diện web"
      };
      ls.pinChangeRequest = pinChangeRequest;
      tvCommandSent = sendToTv(device.deviceId, {
        type: "TV_PIN_CHANGE_REQUEST",
        pinRequestId,
        pinRecovery: true,
        ts: pinChangeRequest.createdAtMs
      }) > 0;
      if (!tvCommandSent) {
        ls.pinChangeRequest = null;
        return res.status(409).json({ error: "Đã giữ yêu cầu chờ duyệt, nhưng TV đang offline nên chưa gửi được lệnh. Hãy kết nối TV với máy chủ rồi duyệt lại." });
      }
      ls.pinResetGrant = null;
    } else {
      // A web-originated request is completed by the browser polling for this one-time grant.
      ls.pinResetGrant = { token: crypto.randomBytes(32).toString("hex"), expiresAtMs: Date.now() + 5 * 60 * 1000, approvedBy: "WEB" };
    }
    request.status = "APPROVED";
    request.approvedAtMs = Date.now();
    request.approvedBy = "WEB";
  } else {
    request.status = "REJECTED";
    request.rejectedAtMs = Date.now();
    request.rejectedBy = "WEB";
    ls.pinResetGrant = null;
  }
  await saveStateNow();
  addAudit("TV_PIN_RESET_" + decision, (device.deviceName || device.deviceId) + " được " + (decision === "APPROVE" ? "duyệt" : "từ chối") + " khôi phục PIN từ giao diện web");
  Promise.resolve(telegramBot?.notifyPinResetDecision(device, decision, "WEB")).catch((error) => console.warn("[PIN] Telegram decision notify failed:", error.message));
  res.json({ ok: true, status: request.status, tvCommandSent });
});

// ---- TV quản lý các điện thoại đã ghép nối (màn hình TV yêu cầu PIN trước khi gọi) ----
app.get("/api/tv/senders", (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  const senders = getState().senders
    .filter((s) => s.deviceId === device.deviceId && !s.revoked)
    .map((s) => ({
      senderId: s.senderId,
      senderName: s.senderName,
      clientLabel: s.clientLabel || "",
      createdAtMs: Number(s.createdAtMs || 0),
      lastSeenMs: Number(s.lastSeenMs || 0)
    }));
  res.json({ senders });
});

app.delete("/api/tv/senders/:senderId", async (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  const sender = getState().senders.find((s) => s.senderId === req.params.senderId && s.deviceId === device.deviceId && !s.revoked);
  if (sender) {
    sender.revoked = true;
    sender.revokedAtMs = Date.now();
    await saveStateNow();
    addAudit("SENDER_REVOKED", `TV xóa kết nối ${sender.senderName} (${sender.senderId})`);
  }
  res.json({ ok: true });
});

app.post("/api/tv/name", async (req, res) => {
  const token = extractBearer(req);
  const sender = findSender(token);
  const device = sender
    ? getState().devices.find((item) => item.deviceId === sender.deviceId && !item.revoked)
    : findDevice(token);
  if (!device) return res.status(401).json({ error: "Chưa xác thực TV hoặc kết nối điện thoại." });
  const deviceName = String(req.body?.deviceName || "").trim();
  if (!deviceName || deviceName.length > 60) {
    return res.status(400).json({ error: "Tên TV phải có từ 1 đến 60 ký tự." });
  }
  const previousName = String(device.deviceName || device.deviceId);
  if (previousName === deviceName) return res.json({ ok: true, deviceName, unchanged: true });
  device.deviceName = deviceName;
  device.nameUpdatedAtMs = Date.now();
  await saveStateNow();
  addAudit("TV_RENAME", "Đổi tên " + previousName + " thành " + deviceName + " (" + device.deviceId + ")");
  res.json({ ok: true, deviceName });
});

app.post("/api/tv/state", (req, res) => {
  const device = findDevice(extractBearer(req));
  if (!device) return res.status(401).json({ error: "Chưa xác thực tivi." });
  const ls = ensureDeviceLock(device);
  const body = req.body || {};
  const incomingLockVersion = Number(body.lockVersion || 0);
  const incomingPinVersion = Number(body.pinVersion || 0);
  let changed = false;

  if (incomingLockVersion > Number(ls.lockVersion || 0)) {
    ls.locked = Boolean(body.locked);
    if (body.lockMessage) ls.lockMessage = String(body.lockMessage).slice(0, 120);
    ls.lockVersion = incomingLockVersion;
    changed = true;
  }
  if (incomingPinVersion > Number(ls.pinVersion || 0) && body.pinSalt && body.pinHash) {
    ls.pinSalt = String(body.pinSalt);
    ls.pinHash = String(body.pinHash);
    ls.hasPin = Boolean(body.hasPin);
    ls.pinVersion = incomingPinVersion;
    if (ls.pinChangeRequest && ls.pinChangeRequest.status === "PENDING") {
      ls.pinChangeRequest.status = "COMPLETED";
      ls.pinChangeRequest.completedAtMs = Date.now();
      ls.pinChangeRequest.completedPinVersion = incomingPinVersion;
    }
    if (ls.pinResetRequest && ls.pinResetRequest.status === "APPROVED") {
      ls.pinResetRequest.status = "COMPLETED";
      ls.pinResetGrant = null;
    }
    addAudit("TV_PIN_CHANGED", (device.deviceName || device.deviceId) + " đã cập nhật PIN trực tiếp trên TV");
    Promise.resolve(telegramBot?.notifyPinResetComplete(device)).catch((error) => console.warn("[PIN] Telegram notify failed:", error.message));
    changed = true;
  }
  if (body.canStandby !== undefined) {
    ls.canStandby = Boolean(body.canStandby);
  }
  device.lastSeenMs = Date.now();
  if (changed) saveStateNow();
  const pinAccepted = !body.pinHash || (
    Number(ls.pinVersion || 0) === incomingPinVersion &&
    String(ls.pinSalt || "") === String(body.pinSalt || "") &&
    String(ls.pinHash || "") === String(body.pinHash || "")
  );
  if (body.pinHash && !pinAccepted) {
    return res.status(409).json({ error: "Render đang có phiên bản PIN mới hơn; TV chưa được xác nhận đồng bộ.", pinVersion: ls.pinVersion });
  }
  res.json({ ok: true, pinAccepted, lockState: lockStateForTv(device) });
});

app.get("/api/audit", (req, res) => {
  const sender = findSender(extractBearer(req));
  const device = findDevice(extractBearer(req));
  if (!sender && !device) return res.status(401).json({ error: "Chưa xác thực thiết bị." });
  res.json({ entries: getState().audit.slice(0, 50) });
});

app.delete("/api/devices/:deviceId", (req, res) => {
  const token = extractBearer(req);
  const device = findDevice(token);
  const sender = findSender(token);
  const targetId = req.params.deviceId;
  if ((!device || device.deviceId !== targetId) && (!sender || sender.deviceId !== targetId)) {
    return res.status(403).json({ error: "Không có quyền hủy ghép nối thiết bị này." });
  }
  const state = getState();
  const target = state.devices.find((d) => d.deviceId === targetId);
  if (target) target.revoked = true;
  state.senders.forEach((s) => {
    if (s.deviceId === targetId) s.revoked = true;
  });
  saveState();
  const set = tvSockets.get(targetId);
  if (set) {
    for (const ws of set) ws.close(4001, "Đã hủy ghép nối");
    tvSockets.delete(targetId);
  }
  addAudit("DEVICE_REVOKED", `Đã hủy ghép nối ${targetId}`);
  res.json({ ok: true });
});

// Serve the Parent Sender PWA right from the same server (1 single service to run!)
const SENDER_DIR = path.join(__dirname, "..", "sender");
if (fs.existsSync(SENDER_DIR)) {
  app.use(express.static(SENDER_DIR));
  app.get("*", (req, res, next) => {
    if (req.path.startsWith("/api/")) return next();
    res.sendFile(path.join(SENDER_DIR, "index.html"));
  });
}

// ---- HTTP + WebSocket Server ----
const server = http.createServer(app);
const wss = new WebSocketServer({ server });

wss.on("connection", (ws, req) => {
  const url = new URL(req.url || "/", `http://${req.headers.host || "localhost"}`);
  const authHeader = req.headers.authorization || "";
  const token =
    (authHeader.toLowerCase().startsWith("bearer ") ? authHeader.slice(7).trim() : "") ||
    url.searchParams.get("token") ||
    "";
  const pairToken = url.searchParams.get("pairToken") || "";
  const proto = req.headers["x-forwarded-proto"] || "http";
  const reqBaseUrl = PUBLIC_BASE_URL || `${proto}://${req.headers.host || `localhost:${PORT}`}`;

  // Pairing standby socket (before TV receives deviceToken)
  if (pairToken) {
    const session = getState().pairSessions.find(
      (p) => p.pairToken === pairToken && p.expiresAtMs > Date.now()
    );
    if (!session) {
      ws.close(4004, "Mã ghép nối không tồn tại hoặc đã hết hạn");
      return;
    }
    pairingSockets.set(pairToken, ws);
    ws.isAlive = true;
    ws.on("pong", () => {
      ws.isAlive = true;
    });
    ws.on("close", () => {
      if (pairingSockets.get(pairToken) === ws) pairingSockets.delete(pairToken);
    });
    ws.send(JSON.stringify({ type: "PAIR_WAITING", pairCode: session.pairCode }));
    return;
  }

  // Authenticated TV socket
  const device = findDevice(token);
  if (!device) {
    ws.close(4001, "Chưa ghép nối hoặc token không hợp lệ");
    return;
  }

  device.lastSeenMs = Date.now();
  saveState();

  if (!tvSockets.has(device.deviceId)) tvSockets.set(device.deviceId, new Set());
  tvSockets.get(device.deviceId).add(ws);
  addAudit("TV_ONLINE", `${device.deviceName} đã kết nối`);

  ws.send(
    JSON.stringify({
      type: "AUTH_OK",
      deviceId: device.deviceId,
      latestSeq: getState().lastSeq
    })
  );

  ws.on("message", (buf) => {
    let data;
    try {
      data = JSON.parse(String(buf));
    } catch {
      return;
    }
    const type = String(data.type || "").toUpperCase();
    if (recordDeviceSessionStart(device, data.sessionStartedAtMs)) {
      device.lastSeenMs = Date.now();
      saveState();
    }
    if (data.canStandby !== undefined) {
      ensureDeviceLock(device).canStandby = Boolean(data.canStandby);
    }
    if (type === "PING") {
      ws.send(JSON.stringify({ type: "PONG", ts: Date.now() }));
      return;
    }
    if (type === "TV_PIN_CHANGE_RESULT") {
      const ls = ensureDeviceLock(device);
      const request = ls.pinChangeRequest;
      if (request && request.id === String(data.pinRequestId || "") && request.status === "PENDING") {
        const status = String(data.state || "").toUpperCase();
        if (["CANCELLED", "EXPIRED", "REPLACED", "UNAVAILABLE"].includes(status)) {
          request.status = status;
          request.completedAtMs = Date.now();
          saveStateNow();
          addAudit("TV_PIN_CHANGE_" + status, (device.deviceName || device.deviceId) + " PIN request: " + status);
        }
      }
      return;
    }
    if (type === "TV_STATE") {
      const ls = ensureDeviceLock(device);
      const inLockV = Number(data.lockVersion || 0);
      const inPinV = Number(data.pinVersion || 0);
      let changed = false;
      if (inLockV > Number(ls.lockVersion || 0)) {
        ls.locked = Boolean(data.locked);
        if (data.lockMessage) ls.lockMessage = String(data.lockMessage).slice(0, 120);
        ls.lockVersion = inLockV;
        changed = true;
      }
      if (inPinV > Number(ls.pinVersion || 0) && data.pinSalt && data.pinHash) {
        ls.pinSalt = String(data.pinSalt);
        ls.pinHash = String(data.pinHash);
        ls.hasPin = Boolean(data.hasPin);
        ls.pinVersion = inPinV;
        if (ls.pinChangeRequest && ls.pinChangeRequest.status === "PENDING") {
          ls.pinChangeRequest.status = "COMPLETED";
          ls.pinChangeRequest.completedAtMs = Date.now();
          ls.pinChangeRequest.completedPinVersion = inPinV;
        }
        if (ls.pinResetRequest && ls.pinResetRequest.status === "APPROVED") {
          ls.pinResetRequest.status = "COMPLETED";
          ls.pinResetGrant = null;
        }
        addAudit("TV_PIN_CHANGED", (device.deviceName || device.deviceId) + " đã cập nhật PIN trực tiếp trên TV");
        Promise.resolve(telegramBot?.notifyPinResetComplete(device)).catch((error) => console.warn("[PIN] Telegram notify failed:", error.message));
        changed = true;
      }
      if (changed) saveStateNow();
      return;
    }
    if (type === "SYNC_REQUEST") {
      const sinceSeq = Number(data.sinceSeq || 0);
      const missed = getState()
        .messages.filter((m) => m.deviceId === device.deviceId && m.seq > sinceSeq)
        .sort((a, b) => a.seq - b.seq)
        .slice(-30)
        .map((m) => ({
          id: m.id,
          seq: m.seq,
          sender: m.senderName,
          text: m.text,
          body: m.text,
          imageUrl: m.mediaId ? signMediaUrl(reqBaseUrl, m.mediaId, 900) : null,
          priority: m.priority,
          durationSeconds: clampDurationSeconds(m.durationSeconds),
          turnOffTvAfter: Boolean(m.turnOffTvAfter),
          lockTvAfter: Boolean(m.lockTvAfter),
          createdAtMs: m.createdAtMs
        }));
      ws.send(JSON.stringify({ type: "SYNC_RESPONSE", messages: missed, lockState: lockStateForTv(device) }));
      return;
    }
    if (type === "MESSAGE_ACK" && data.messageId) {
      const msg = getState().messages.find(
        (m) => m.id === data.messageId && m.deviceId === device.deviceId
      );
      if (msg) {
        applyAck(msg, data.state || "DISPLAYED");
        saveState();
      }
    }
  });

  ws.isAlive = true;
  ws.on("pong", () => {
    ws.isAlive = true;
    const now = Date.now();
    const prevSeen = Number(device.lastSeenMs || 0);
    device.lastSeenMs = now;
    if (now - prevSeen > 25_000) {
      saveState();
    }
  });

  ws.on("close", () => {
    const set = tvSockets.get(device.deviceId);
    if (set) {
      set.delete(ws);
      if (set.size === 0) tvSockets.delete(device.deviceId);
    }
  });
});

// Evict dead/half-open TV sockets every 30s so parent phone status stays accurate
setInterval(() => {
  wss.clients.forEach((ws) => {
    if (ws.isAlive === false) {
      ws.terminate();
      return;
    }
    ws.isAlive = false;
    try {
      ws.ping();
    } catch (_) {}
  });
}, 30 * 1000);

// Cleanup expired pairing codes & old images hourly
setInterval(() => cleanupExpired(MEDIA_RETENTION_DAYS), 60 * 60 * 1000);

const os = require("os");

function listLanUrls(port) {
  const urls = [];
  const nets = os.networkInterfaces();
  for (const name of Object.keys(nets)) {
    for (const info of nets[name] || []) {
      if (info.family === "IPv4" && !info.internal) {
        urls.push(`http://${info.address}:${port}`);
      }
    }
  }
  return urls;
}

async function startServer() {
  try {
    await initStore();
  } catch (err) {
    console.error("[DB] Khởi tạo PostgreSQL thất bại, dừng server để kiểm tra DATABASE_URL:", err.message);
    process.exit(1);
  }
  // Register after storage restoration so Telegram can resolve the paired TV/sender.
  telegramBot = registerTelegram(app, {
    findSender,
    getState,
    ensureDeviceLock,
    isDeviceOnline,
    sendToTv,
    toWireMessage,
    saveState,
    saveStateNow,
    addAudit,
    maxMessagesHistory: MAX_MESSAGES_HISTORY,
    revokeDevice: async (deviceId, source) => {
      const state = getState();
      const device = state.devices.find((d) => d.deviceId === deviceId && !d.revoked);
      if (!device) return { ok: false, error: "TV đã được xóa hoặc không còn ghép nối." };
      device.revoked = true;
      device.deviceToken = randomToken(24);
      device.revokedAtMs = Date.now();
      for (const item of state.senders) if (item.deviceId === deviceId) item.revoked = true;
      const pendingPairs = state.pairSessions.filter((p) => p.deviceId === deviceId);
      state.pairSessions = state.pairSessions.filter((p) => p.deviceId !== deviceId);
      for (const pending of pendingPairs) {
        const waiting = pairingSockets.get(pending.pairToken);
        if (waiting && waiting.readyState === WebSocket.OPEN) waiting.close(4001, "TV pairing removed");
        pairingSockets.delete(pending.pairToken);
      }
      for (const [userId, selectedId] of Object.entries(state.telegramDeviceSelections || {})) {
        if (String(selectedId) === deviceId) delete state.telegramDeviceSelections[userId];
      }
      const sockets = tvSockets.get(deviceId);
      if (sockets) {
        for (const ws of sockets) if (ws.readyState === WebSocket.OPEN) ws.close(4001, "TV pairing revoked");
        tvSockets.delete(deviceId);
      }
      await saveStateNow();
      addAudit("DEVICE_REVOKE", "Đã xóa ghép nối TV " + (device.deviceName || deviceId) + " qua " + source + "; thu hồi tất cả điện thoại và lựa chọn Telegram.");
      return { ok: true, deviceName: device.deviceName || deviceId };
    }
  });
  server.listen(PORT, "0.0.0.0", () => {
    console.log("");
    console.log("==================================================");
    console.log("  Family Screen da san sang!");
    console.log(`  Che do luu tru       : ${isPostgresEnabled() ? "PostgreSQL (vinh vien)" : "File tam data/store.json"}`);
    console.log(`  Mo tren may tinh nay : http://localhost:${PORT}`);
    const lanUrls = listLanUrls(PORT);
    if (lanUrls.length > 0) {
      console.log("  Dung tren Tivi & Dien thoai (cung Wi-Fi):");
      lanUrls.forEach((u) => console.log(`    -> ${u}`));
    }
    console.log("  (Dung tat cua so nay khi dang dung thu)");
    console.log("==================================================");
    console.log("");
  });
}

startServer();

