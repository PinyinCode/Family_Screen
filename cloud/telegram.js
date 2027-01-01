const crypto = require("crypto");
const { formatActivityReport, buildUsageResponse } = require("./usage");

function registerTelegram(app, deps) {
  const token = String(process.env.TELEGRAM_BOT_TOKEN || "").trim();
  const secret = String(process.env.TELEGRAM_WEBHOOK_SECRET || "").trim();
  const configuredBase = String(process.env.PUBLIC_BASE_URL || process.env.RENDER_EXTERNAL_URL || "").trim();
  let base = "";
  try {
    if (configuredBase) {
      const normalizedBase = /^https?:\/\//i.test(configuredBase) ? configuredBase : "https://" + configuredBase;
      const parsedBase = new URL(normalizedBase);
      if (parsedBase.protocol !== "https:") throw new Error("Webhook URL phải dùng HTTPS.");
      base = parsedBase.origin;
    }
  } catch (error) {
    console.error("[Telegram] URL webhook không hợp lệ:", error.message);
    return;
  }
  const targetDeviceId = String(process.env.TELEGRAM_FAMILY_SCREEN_DEVICE_ID || "").trim();
  const allowed = new Set(String(process.env.TELEGRAM_ALLOWED_USER_IDS || "").split(",").map(x => x.trim()).filter(Boolean));
  const allowedChatIds = new Set(String(process.env.TELEGRAM_ALLOWED_CHAT_IDS || "").split(",").map(x => x.trim()).filter(Boolean));
  if (!token || !secret || !base) {
    console.log("[Telegram] Chưa bật: cần TELEGRAM_BOT_TOKEN, TELEGRAM_WEBHOOK_SECRET và URL HTTPS công khai (RENDER_EXTERNAL_URL hoặc PUBLIC_BASE_URL).");
    return;
  }
  // Resolve the paired sender dynamically. The webhook and /start must work
  // even when no TV is paired yet or the TV is temporarily offline.
  function getSender() {
    const state = deps.getState();
    const active = (state.senders || []).find(s =>
      !s.revoked && (!targetDeviceId || s.deviceId === targetDeviceId) &&
      (state.devices || []).some(d => d.deviceId === s.deviceId && !d.revoked)
    );
    return active || null;
  }
  const api = "https://api.telegram.org/bot" + token;
  const processed = new Set();

  async function call(method, body) {
    const response = await fetch(api + "/" + method, {
      method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body || {})
    });
    const data = await response.json().catch(() => ({}));
    if (!response.ok || !data.ok) throw new Error(data.description || ("Telegram " + method + " failed"));
    return data.result;
  }
  async function send(chatId, text, keyboard) {
    return call("sendMessage", { chat_id: chatId, text: String(text).slice(0, 3900), reply_markup: keyboard, disable_web_page_preview: true });
  }
  const menu = { inline_keyboard: [
    [{ text: "💬 Nhắn tin", callback_data: "compose" }, { text: "📺 Trạng thái TV", callback_data: "status" }],
    [{ text: "🔒 Khóa TV", callback_data: "ask:lock" }, { text: "🔓 Mở khóa", callback_data: "ask:unlock" }],
    [{ text: "🌙 Khóa + Standby", callback_data: "ask:lockstandby" }, { text: "⏻ Standby", callback_data: "ask:standby" }],
    [{ text: "🕘 Tin nhắn", callback_data: "history" }, { text: "📋 Nhật ký", callback_data: "audit" }]
  ] };
  function device() {
    const activeSender = getSender();
    if (!activeSender) return null;
    return deps.getState().devices.find(d => d.deviceId === activeSender.deviceId && !d.revoked) || null;
  }
  function isOnline(d) { return Boolean(d && deps.isDeviceOnline(d.deviceId)); }
  function status() {
    const d = device();
    if (!d) return "Không tìm thấy TV đã ghép nối.";
    const lock = deps.ensureDeviceLock(d);
    const seen = d.lastSeenMs ? new Date(d.lastSeenMs).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" }) : "Chưa có dữ liệu";
    return "📺 " + (d.deviceName || d.deviceId) +
      "\nKết nối: " + (isOnline(d) ? "🟢 Online" : "⚪ Offline") +
      "\nKhóa: " + (lock.locked ? "🔒 Đang khóa" : "🔓 Đang mở") +
      "\nPIN: " + (lock.hasPin || (lock.pinSalt && lock.pinHash) ? "Đã thiết lập" : "Chưa thiết lập") +
      "\nStandby hỗ trợ: " + (lock.canStandby ? "Có" : "Chưa xác nhận") +
      "\nHoạt động gần nhất: " + seen;
  }
  function history() {
    const activeSender = getSender();
    if (!activeSender) return "Chưa có TV ghép nối.";
    const rows = deps.getState().messages.filter(m => m.deviceId === activeSender.deviceId).slice(0, 10);
    return rows.length ? rows.map(m => "#" + m.seq + " · " + new Date(m.createdAtMs).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" }) +
      "\n" + m.senderName + ": " + m.text + "\nTrạng thái: " + (m.status === "SKIPPED" ? "Nằm trong lịch sử (không hiện)" : m.status === "CLOSED_BY_REMOTE" ? "Đã tắt bằng điều khiển" : m.status || "QUEUED")).join("\n\n").slice(0, 3900) : "Chưa có tin nhắn.";
  }
  function audit() {
    const d = device();
    if (!d) return "Không tìm thấy TV đã ghép nối.";
    return formatActivityReport(d, deps.getState().messages, Date.now());
  }
  async function sendMessage(text, updateId, chatId) {
    const body = String(text || "").trim().slice(0, 500);
    if (!body) throw new Error("Bạn chưa nhập nội dung.");
    const activeSender = getSender();
    if (!activeSender) throw new Error("Chưa có TV ghép nối với Family Screen. Hãy ghép nối TV trước.");
    const state = deps.getState();
    const clientMsgId = "tg-" + updateId;
    const duplicate = state.messages.find(m => m.senderId === activeSender.senderId && m.clientMsgId === clientMsgId);
    if (duplicate) return duplicate;
    if (!device()) throw new Error("Không tìm thấy TV đã ghép nối.");
    state.lastSeq += 1;
    const msg = {
      id: "msg-" + crypto.randomUUID().slice(0, 10), seq: state.lastSeq, deviceId: activeSender.deviceId,
      senderId: activeSender.senderId, senderName: activeSender.senderName + " (Telegram)", clientMsgId,
      text: body, mediaId: null, priority: "NORMAL", durationSeconds: 60,
      telegramChatId: chatId,
      turnOffTvAfter: false, lockTvAfter: false, status: "QUEUED",
      createdAtMs: Date.now(), displayedAtMs: null
    };
    state.messages.unshift(msg);
    if (state.messages.length > deps.maxMessagesHistory) state.messages.length = deps.maxMessagesHistory;
    await deps.saveStateNow();
    const pushed = deps.sendToTv(activeSender.deviceId, deps.toWireMessage(msg, base));
    if (pushed) { msg.status = "SENT"; deps.saveState(); }
    deps.addAudit("MESSAGE_NEW", msg.senderName + " gửi tin #" + msg.seq + " qua Telegram");
    return msg;
  }
  async function control(action) {
    const d = device();
    if (!d) throw new Error("Không tìm thấy TV.");
    const ls = deps.ensureDeviceLock(d);
    const version = Date.now();
    let payload, type, detail;
    if (action === "lock" || action === "lockstandby") {
      ls.locked = true; ls.lockMessage = "Đã hết giờ xem tivi"; ls.lockVersion = version;
      if (action === "lockstandby") ls.standbyRequestedAtMs = version;
      payload = { type: "TV_LOCK", lockMessage: ls.lockMessage, standby: action === "lockstandby", lockVersion: version, ts: version };
      type = "TV_LOCK"; detail = "Telegram khóa TV" + (action === "lockstandby" ? " + Standby" : "");
    } else if (action === "unlock") {
      ls.locked = false; ls.lockVersion = version;
      payload = { type: "TV_UNLOCK", lockVersion: version, ts: version };
      type = "TV_UNLOCK"; detail = "Telegram mở khóa TV";
    } else if (action === "standby") {
      ls.standbyRequestedAtMs = version;
      payload = { type: "TV_STANDBY", standbyRequestedAtMs: version, ts: version };
      type = "TV_STANDBY"; detail = "Telegram gửi lệnh Standby";
    } else throw new Error("Lệnh không hợp lệ.");
    await deps.saveStateNow();
    const pushed = deps.sendToTv(d.deviceId, payload);
    deps.addAudit(type, detail + " (" + (pushed ? "TV online" : "chờ TV") + ")");
    return pushed;
  }
  async function ask(chatId, action) {
    const labels = { lock: "khóa TV", unlock: "mở khóa TV", standby: "đưa TV về Standby", lockstandby: "khóa và đưa TV về Standby" };
    await send(chatId, "Xác nhận " + labels[action] + "?", { inline_keyboard: [[
      { text: "Xác nhận", callback_data: "confirm:" + action }, { text: "Hủy", callback_data: "cancel" }
    ]] });
  }
  async function textHandler(chatId, text, updateId) {
    let raw = String(text || "").trim();
    // Telegram group commands may be addressed as /command@BotUsername.
    raw = raw.replace(/^([/][a-z0-9_]+)@[a-z0-9_]+(?=\s|$)/i, "$1");
    if (raw === "/start" || raw === "/menu" || raw === "Menu") {
      return send(chatId, "Family Screen – bảng điều khiển.\nChọn nút bên dưới hoặc gửi tin nhắn để chuyển lên TV.", menu);
    }
    if (raw === "/help") return send(chatId, "Lệnh: /status, /history, /audit, /send nội dung, /lock, /unlock, /standby, /lockstandby, /menu.\nTin nhắn văn bản thông thường cũng được chuyển lên TV.", menu);
    if (raw === "/status") return send(chatId, status(), menu);
    if (raw === "/history") return send(chatId, history(), menu);
    if (raw === "/audit") return send(chatId, audit(), menu);
    if (raw === "/lock") return ask(chatId, "lock");
    if (raw === "/unlock") return ask(chatId, "unlock");
    if (raw === "/standby") return ask(chatId, "standby");
    if (raw === "/lockstandby") return ask(chatId, "lockstandby");
    const body = raw.startsWith("/send ") ? raw.slice(6).trim() : raw;
    const msg = await sendMessage(body, updateId, chatId);
    return send(chatId, "Đã tiếp nhận tin #" + msg.seq + ". TV " + (isOnline(device()) && buildUsageResponse(device(), Date.now()).tvScreenOn !== false ? "đang mở." : "đang tắt; khi bật lại chỉ tin mới nhất hiện lên."), menu);
  }
  async function callbackHandler(query) {
    const chatId = query.message && query.message.chat && query.message.chat.id;
    if (!chatId || !allowed.has(String(query.from && query.from.id))) return;
    const callbackChat = query.message && query.message.chat;
    if (!callbackChat || !isAllowedChat(callbackChat)) return;
    const data = String(query.data || "");
    await call("answerCallbackQuery", { callback_query_id: query.id });
    if (data === "compose") return send(chatId, "Hãy nhập nội dung tin nhắn cần gửi lên TV.");
    if (data === "status") return send(chatId, status(), menu);
    if (data === "history") return send(chatId, history(), menu);
    if (data === "audit") return send(chatId, audit(), menu);
    if (data.indexOf("ask:") === 0) return ask(chatId, data.slice(4));
    if (data === "cancel") return send(chatId, "Đã hủy thao tác.", menu);
    if (data.indexOf("confirm:") === 0) {
      const action = data.slice(8);
      const pushed = await control(action);
      return send(chatId, "Đã ghi nhận lệnh " + action + ". " + (pushed ? "TV đã nhận lệnh." : "TV đang offline; trạng thái lệnh đã lưu để đồng bộ khi TV kết nối lại."), menu);
    }
  }

  function isAllowedChat(chat) {
    if (!chat) return false;
    if (chat.type === "private") return true;
    return (chat.type === "group" || chat.type === "supergroup") && allowedChatIds.has(String(chat.id));
  }

  app.post("/api/telegram/webhook", async (req, res) => {
    const incoming = String(req.headers["x-telegram-bot-api-secret-token"] || "");
    if (incoming.length !== secret.length || !crypto.timingSafeEqual(Buffer.from(incoming), Buffer.from(secret))) return res.sendStatus(401);
    const update = req.body || {};
    const id = Number(update.update_id);
    if (!Number.isSafeInteger(id)) return res.sendStatus(400);
    const savedIds = Array.isArray(deps.getState().telegramProcessedUpdateIds) ? deps.getState().telegramProcessedUpdateIds : [];
    if (processed.has(id) || savedIds.includes(id)) return res.sendStatus(200);
    const msg = update.message;
    const cb = update.callback_query;
    const userId = String((msg && msg.from && msg.from.id) || (cb && cb.from && cb.from.id) || "");
    const chat = (msg && msg.chat) || (cb && cb.message && cb.message.chat);
    if (!chat || !["private", "group", "supergroup"].includes(chat.type)) {
      processed.add(id);
      return res.sendStatus(200);
    }
    if (!allowed.has(userId)) {
      if (msg && chat.type === "private") {
        await send(chat.id, "Bot chưa được cấp quyền cho tài khoản này. Telegram user ID của bạn: " + userId + "\nHãy nhờ Admin thêm ID vào TELEGRAM_ALLOWED_USER_IDS trên Render.");
      }
      processed.add(id);
      return res.sendStatus(200);
    }
    if (!isAllowedChat(chat)) {
      if (msg && (chat.type === "group" || chat.type === "supergroup") && /^[/]start(?:@[a-z0-9_]+)?$/i.test(String(msg.text || "").trim())) {
        await send(chat.id, "Nhóm này chưa được cấp quyền sử dụng Family Screen.\nGroup ID: " + chat.id + "\nHãy thêm ID này vào TELEGRAM_ALLOWED_CHAT_IDS trên Render rồi khởi động lại dịch vụ.");
      }
      processed.add(id);
      return res.sendStatus(200);
    }
    try {
      if (cb) await callbackHandler(cb);
      else if (msg && msg.text) await textHandler(chat.id, msg.text, id);
      processed.add(id);
      const state = deps.getState();
      state.telegramProcessedUpdateIds = savedIds.concat(id).slice(-2000);
      await deps.saveStateNow();
      if (processed.size > 2000) processed.delete(processed.values().next().value);
      return res.sendStatus(200);
    } catch (error) {
      console.error("[Telegram] Update error:", error.message);
      return res.sendStatus(500);
    }
  });

  call("setWebhook", {
    url: base + "/api/telegram/webhook",
    secret_token: secret,
    allowed_updates: ["message", "callback_query"],
    drop_pending_updates: false
  }).then(() => console.log("[Telegram] Webhook registered:", base + "/api/telegram/webhook"))
    .catch(error => console.error("[Telegram] Webhook setup failed for " + new URL(base).hostname + ":", error.message));
  function notifyClosed(msg) {
    if (!msg.telegramChatId) return;
    const time = new Date().toLocaleTimeString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh", hour: "2-digit", minute: "2-digit" });
    send(msg.telegramChatId, "✅ Tin #" + msg.seq + " đã được tắt bằng điều khiển TV lúc " + time + ".\n" + String(msg.text).slice(0, 200))
      .catch(error => console.error("[Telegram] Không báo được tin đã tắt:", error.message));
  }
  console.log("[Telegram] Bot enabled for " + allowed.size + " authorized account(s).");
  return { notifyClosed };
}

module.exports = { registerTelegram };
