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
  const gatewaySecret = crypto.createHash("sha256").update(token).digest("hex");
  const allowed = new Set(String(process.env.TELEGRAM_ALLOWED_USER_IDS || "").split(",").map(x => x.trim()).filter(Boolean));
  const allowedChatIds = new Set(String(process.env.TELEGRAM_ALLOWED_CHAT_IDS || "").split(",").map(x => x.trim()).filter(Boolean));
  if (!token || !base) {
    console.log("[Telegram] Chưa bật: cần TELEGRAM_BOT_TOKEN, TELEGRAM_WEBHOOK_SECRET và URL HTTPS công khai (RENDER_EXTERNAL_URL hoặc PUBLIC_BASE_URL).");
    return;
  }
  function pairedTvs() {
    const state = deps.getState();
    return (state.devices || []).filter(d => d && !d.revoked).map(d => {
      const sender = (state.senders || []).filter(x => x && x.deviceId === d.deviceId)
        .sort((a, b) => Number(b.createdAtMs || 0) - Number(a.createdAtMs || 0))[0];
      return sender ? { device: d, sender } : null;
    }).filter(Boolean);
  }
  function selectionMap() {
    const state = deps.getState();
    if (!state.telegramDeviceSelections || typeof state.telegramDeviceSelections !== "object") state.telegramDeviceSelections = {};
    return state.telegramDeviceSelections;
  }
  function controlModeMap() {
    const state = deps.getState();
    if (!state.telegramControlModes || typeof state.telegramControlModes !== "object") state.telegramControlModes = {};
    return state.telegramControlModes;
  }
  function gatewayMap() {
    const state = deps.getState();
    if (!state.telegramGateways || typeof state.telegramGateways !== "object") state.telegramGateways = {};
    return state.telegramGateways;
  }
  function selectedGateway(userId) {
    const id = String(gatewayMap()[String(userId)] || "");
    return pairedTvs().find(x => x.device.deviceId === id) || null;
  }
  function gatewayPicker(userId) {
    const online = pairedTvs().filter(x => deps.isDeviceOnline(x.device.deviceId));
    if (!online.length) return {
      text: "Không có TV nào đang online để làm Gateway. Hãy bật một TV đã ghép nối rồi thử lại.",
      keyboard: { inline_keyboard: [[{ text: "↻ Kiểm tra lại", callback_data: "gatewaypick" }], [{ text: "⬅️ Cài đặt", callback_data: "settings" }]] }
    };
    const current = String(gatewayMap()[String(userId)] || "");
    return {
      text: "🔀 Chọn TV làm Gateway nhận nút bấm Telegram. Chỉ TV đang online mới xuất hiện. Nếu Gateway mất kết nối, hãy mở lại mục này để chọn TV khác.",
      keyboard: { inline_keyboard: online.slice(0, 30).map(({device:d}) => [{
        text: (d.deviceName || d.deviceModel || "TV") + (d.deviceId === current ? " ✓" : "") + " · Online",
        callback_data: "gateway:" + d.deviceId
      }]).concat([[{ text: "⬅️ Cài đặt", callback_data: "settings" }]]) }
    };
  }
  function gatewayIsOnline(userId) {
    const gateway = selectedGateway(userId);
    return Boolean(gateway && deps.isDeviceOnline(gateway.device.deviceId));
  }
  function controlMode(userId) { return controlModeMap()[String(userId)] === "DIRECT" ? "DIRECT" : "RENDER"; }
  function modeMenu(userId) {
    const current = controlMode(userId);
    return { inline_keyboard: [
      [{ text: (current === "RENDER" ? "✓ " : "") + "Render Server", callback_data: "mode:render" }],
      [{ text: (current === "DIRECT" ? "✓ " : "") + "Telegram Direct", callback_data: "mode:direct" }],
      [{ text: "📡 Chọn / đổi Gateway", callback_data: "gatewaypick" }],
      [{ text: "⬅️ Cài đặt", callback_data: "settings" }]
    ] };
  }
  function directHelp(userId) {
    const d = device(userId);
    if (!d) return "Chưa chọn TV. Vào Cài đặt → Đổi TV trước.";
    const tvName = String(d.deviceName || "TV").trim();
    return "Gửi trong nhóm gia đình bằng tài khoản Telegram đã được cấp quyền (không gửi cho Bot):\n" +
      tvName + " trạng thái\n" +
      tvName + " khóa\n" +
      tvName + " mở khóa\n" +
      tvName + " nhắn nội dung tin nhắn\n" +
      tvName + " đóng thông báo\n\n" +
      tvName + " đổi tên Tên mới\n" +
      "Tên TV phải khớp với tên trong ứng dụng. Nếu dùng nhiều TV trong cùng nhóm, hãy đặt tên riêng cho từng TV.\n" +
      "Gateway hiện tại: " + (selectedGateway(userId) ? (selectedGateway(userId).device.deviceName || selectedGateway(userId).device.deviceId) + (gatewayIsOnline(userId) ? " · Online" : " · Offline") : "Chưa chọn") + "\n" +
      "TV cần đăng nhập Telegram Direct và cấp quyền cho nhóm cùng thành viên trong ứng dụng TV.";
  }
  function getSender(userId) {
    const pairs = pairedTvs();
    const selectedId = String(selectionMap()[String(userId)] || "");
    if (selectedId) return (pairs.find(x => x.device.deviceId === selectedId) || {}).sender || null;
    return pairs.length === 1 ? pairs[0].sender : null;
  }
  function tvPicker(userId) {
    const pairs = pairedTvs();
    if (!pairs.length) return { text: "Chưa có TV ghép nối hợp lệ. Hãy ghép nối TV bằng giao diện Family Screen trước.", keyboard: null };
    const selectedId = String(selectionMap()[String(userId)] || "");
    return { text: "📺 Chọn TV cần điều khiển. Lựa chọn được lưu riêng cho tài khoản Telegram của bạn.",
      keyboard: { inline_keyboard: pairs.slice(0, 30).map(({device:d}) => [{
        text: (d.deviceName || d.deviceModel || "TV") + (d.deviceId === selectedId ? " ✓" : "") + (deps.isDeviceOnline(d.deviceId) ? " · Online" : " · Offline"),
        callback_data: "tv:" + d.deviceId
      }]) } };
  }
  function removeTvPicker() {
    const pairs = pairedTvs();
    if (!pairs.length) return { text: "Không còn TV ghép nối nào cần xóa.", keyboard: null };
    return { text: "⚠️ Chọn TV cũ cần xóa. Thao tác sẽ thu hồi ghép nối và ngắt quyền của tất cả điện thoại đang kết nối TV đó.",
      keyboard: { inline_keyboard: pairs.slice(0, 30).map(({device:d}) => [{
        text: "🗑 " + (d.deviceName || d.deviceModel || "TV") + (deps.isDeviceOnline(d.deviceId) ? " · Online" : " · Offline"),
        callback_data: "rmask:" + d.deviceId
      }]) } };
  }
  const api = "https://api.telegram.org/bot" + token;
  const processed = new Set();

  async function call(method, body) {
    let lastError;
    for (let attempt = 0; attempt < 3; attempt++) {
      try {
        const response = await fetch(api + "/" + method, {
          method: "POST",
          headers: { "content-type": "application/json" },
          body: JSON.stringify(body || {}),
          signal: AbortSignal.timeout(12000)
        });
        const data = await response.json().catch(() => ({}));
        if (!response.ok || !data.ok) {
          const error = new Error(data.description || ("Telegram " + method + " failed"));
          error.telegram = true;
          throw error;
        }
        return data.result;
      } catch (error) {
        lastError = error;
        // Telegram API rejections (including expired callback IDs) are not network failures.
        if (error.telegram || (error.name !== "TypeError" && error.name !== "TimeoutError" && error.name !== "AbortError")) throw error;
        if (attempt < 2) await new Promise(resolve => setTimeout(resolve, 400 * (attempt + 1)));
      }
    }
    throw lastError || new Error("Telegram " + method + " network request failed");
  }
  async function send(chatId, text, keyboard) {
    return call("sendMessage", { chat_id: chatId, text: String(text).slice(0, 3900), reply_markup: keyboard, disable_web_page_preview: true });
  }
  const menu = { inline_keyboard: [
    [{ text: "💬 Nhắn tin", callback_data: "compose" }],
    [{ text: "📺 Trạng thái", callback_data: "status" }],
    [{ text: "⚙️ Cài đặt", callback_data: "settings" }]
  ] };
  const settingsMenu = { inline_keyboard: [
    [{ text: "🔒 Khóa TV", callback_data: "ask:lock" }, { text: "🔓 Mở khóa TV", callback_data: "ask:unlock" }],
    [{ text: "🌙 Khóa + Standby", callback_data: "ask:lockstandby" }, { text: "⏻ Standby", callback_data: "ask:standby" }],
    [{ text: "🕘 Tin nhắn", callback_data: "history" }, { text: "📋 Nhật ký", callback_data: "audit" }],
    [{ text: "📺 Đổi TV", callback_data: "picktv" }, { text: "🗑 Xóa TV cũ", callback_data: "removetv" }],
    [{ text: "🔀 Chế độ điều khiển", callback_data: "controlmode" }],
    [{ text: "⬅️ Menu chính", callback_data: "mainmenu" }]
  ] };
  function device(userId) {
    const activeSender = getSender(userId);
    if (!activeSender) return null;
    return deps.getState().devices.find(d => d.deviceId === activeSender.deviceId && !d.revoked) || null;
  }
  // In Redirect mode, Bot actions are routed through the selected online Gateway.
  // The regular TV selection remains unchanged for Render mode and device settings.
  function controlPair(userId) {
    return controlMode(userId) === "DIRECT" ? selectedGateway(userId) : (() => {
      const d = device(userId);
      if (!d) return null;
      const sender = pairedTvs().find(x => x.device.deviceId === d.deviceId);
      return sender || null;
    })();
  }
  function controlDevice(userId) {
    return controlPair(userId)?.device || null;
  }
  function isOnline(d) { return Boolean(d && deps.isDeviceOnline(d.deviceId)); }
  function status(userId) {
    const d = controlDevice(userId);
    if (!d) return "Không tìm thấy TV đã ghép nối.";
    const lock = deps.ensureDeviceLock(d);
    const now = Date.now();
    const usage = buildUsageResponse(d, now);
    const lastSession = usage.sessions.length ? usage.sessions[usage.sessions.length - 1] : null;
    const formatDateTime = (ms) => new Date(ms).toLocaleString("vi-VN", {
      timeZone: "Asia/Ho_Chi_Minh", day: "2-digit", month: "2-digit", year: "numeric",
      hour: "2-digit", minute: "2-digit", second: "2-digit", hour12: false
    });
    const formatDuration = (ms) => {
      const totalMinutes = Math.max(0, Math.floor(ms / 60_000));
      const hours = Math.floor(totalMinutes / 60);
      const minutes = totalMinutes % 60;
      return hours > 0 ? hours + " giờ " + minutes + " phút" : minutes + " phút";
    };
    const lastActivity = lastSession
      ? formatDateTime(lastSession.onAtMs) + " · thời lượng " +
        formatDuration((lastSession.offAtMs == null ? now : lastSession.offAtMs) - lastSession.onAtMs)
      : "Chưa có dữ liệu bật/tắt TV";
    const screenState = usage.tvScreenOn === true ? "🟢 Đang bật" :
      usage.tvScreenOn === false ? "⚫ Đang tắt / Standby" : "⚪ Chưa có dữ liệu";
    return "📺 " + (d.deviceName || d.deviceId) +
      "\nKết nối ứng dụng: " + (isOnline(d) ? "🟢 Online" : "⚪ Offline") +
      "\nMàn hình TV: " + screenState +
      "\nKhóa: " + (lock.locked ? "🔒 Đang khóa" : "🔓 Đang mở") +
      "\nPIN: " + (lock.hasPin || (lock.pinSalt && lock.pinHash) ? "Đã thiết lập" : "Chưa thiết lập") +
      "\nStandby hỗ trợ: " + (lock.canStandby ? "Có" : "Chưa xác nhận") +
      "\nHoạt động gần nhất: " + lastActivity +
      "\nChế độ Telegram: " + (controlMode(userId) === "DIRECT" ? "Telegram Direct" : "Render Server");
  }
  function history(userId) {
    const activeSender = getSender(userId);
    if (!activeSender) return "Chưa có TV ghép nối.";
    const rows = deps.getState().messages.filter(m => m.deviceId === activeSender.deviceId).slice(0, 10);
    return rows.length ? rows.map(m => "#" + m.seq + " · " + new Date(m.createdAtMs).toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" }) +
      "\n" + m.senderName + ": " + m.text + "\nTrạng thái: " + (m.status === "SKIPPED" ? "Nằm trong lịch sử (không hiện)" : m.status === "CLOSED_BY_REMOTE" ? "Đã tắt bằng điều khiển" : m.status || "QUEUED")).join("\n\n").slice(0, 3900) : "Chưa có tin nhắn.";
  }
  function audit(userId) {
    const d = device(userId);
    if (!d) return "Không tìm thấy TV đã ghép nối.";
    return formatActivityReport(d, deps.getState().messages, Date.now());
  }
  async function sendMessage(text, updateId, chatId, userId) {
    const body = String(text || "").trim().slice(0, 500);
    if (!body) throw new Error("Bạn chưa nhập nội dung.");
    const activeSender = controlPair(userId)?.sender;
    if (!activeSender) throw new Error(controlMode(userId) === "DIRECT"
      ? "Chưa chọn TV Gateway hợp lệ. Hãy chọn lại Gateway trong Cài đặt."
      : "Chưa có TV ghép nối với Family Screen. Hãy ghép nối TV trước.");
    const state = deps.getState();
    const clientMsgId = "tg-" + updateId;
    const duplicate = state.messages.find(m => m.senderId === activeSender.senderId && m.clientMsgId === clientMsgId);
    if (duplicate) return duplicate;
    if (!controlDevice(userId)) throw new Error("Không tìm thấy TV/Gateway đã chọn.");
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
  const NO_PIN_TEXT = "TV chưa cài mã PIN nên không thể khóa. Hãy đặt PIN 4 số trên trang điều khiển hoặc trên TV trước.";
  function lacksPin(action, userId) {
    if (action !== "lock" && action !== "lockstandby") return false;
    const target = controlDevice(userId);
    if (!target) return false;
    const ls = deps.ensureDeviceLock(target);
    return Boolean(ls) && !(ls.hasPin || (ls.pinSalt && ls.pinHash));
  }
  async function control(action, userId) {
    const d = controlDevice(userId);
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
  async function textHandler(chatId, text, updateId, userId) {
    let raw = String(text || "").trim();
    // Telegram group commands may be addressed as /command@BotUsername.
    raw = raw.replace(/^([/][a-z0-9_]+)@[a-z0-9_]+(?=\s|$)/i, "$1");
    if (raw === "/start" || raw === "/menu" || raw === "Menu") {
      const selected = device(userId);
      const selectedLabel = selected
        ? "\nTV đang chọn: " + (selected.deviceName || selected.deviceId)
        : "\nChưa chọn TV. Mở Cài đặt → Đổi TV để chọn thiết bị.";
      return send(chatId, "Family Screen – bảng điều khiển." + selectedLabel, menu);
    }
    if (raw === "/tv" || raw === "/devices") { const pick = tvPicker(userId); return send(chatId, pick.text, pick.keyboard || menu); }
    if (raw === "/remove_tv" || raw === "/cleanup_tv") { const pick = removeTvPicker(); return send(chatId, pick.text, pick.keyboard || menu); }
    if (raw === "/settings") return send(chatId, "⚙️ Cài đặt Family Screen", settingsMenu);
    if (raw === "/mode") return send(chatId, "🔀 Chọn chế độ điều khiển:", modeMenu(userId));
    if (raw === "/help") return send(chatId, "Lệnh: /tv, /remove_tv, /status, /settings, /mode, /history, /audit, /send nội dung, /menu. Tin nhắn văn bản thông thường cũng được chuyển lên TV.", menu);
    if (raw === "/status") {
      if (controlMode(userId) === "DIRECT" && !gatewayIsOnline(userId)) {
        return send(chatId, "⚠️ Gateway hiện offline. Hãy bật Gateway hoặc chọn TV Gateway khác rồi thử lại.", menu);
      }
      return send(chatId, status(controlMode(userId) === "DIRECT" ? String(userId) : userId), menu);
    }
    if (raw === "/history") return send(chatId, history(userId), menu);
    if (raw === "/audit") return send(chatId, audit(userId), menu);
    if (raw === "/lock" || raw === "/unlock" || raw === "/standby" || raw === "/lockstandby") {
      if (!controlDevice(userId)) { const pick = controlMode(userId) === "DIRECT" ? gatewayPicker(userId) : tvPicker(userId); return send(chatId, pick.text, pick.keyboard || menu); }
      if (controlMode(userId) === "DIRECT" && !gatewayIsOnline(userId)) {
        return send(chatId, "⚠️ Gateway hiện offline. Hãy bật Gateway hoặc chọn TV Gateway khác rồi thử lại.", menu);
      }
      if (lacksPin(raw.slice(1), userId) && controlMode(userId) !== "DIRECT") return send(chatId, NO_PIN_TEXT, menu);
      return ask(chatId, raw.slice(1));
    }
    if (!device(userId)) { const pick = tvPicker(userId); return send(chatId, pick.text, pick.keyboard || menu); }
    if (controlMode(userId) === "DIRECT" && !gatewayIsOnline(userId)) {
      return send(chatId, "⚠️ Gateway hiện offline. Hãy bật Gateway hoặc chọn TV Gateway khác rồi thử lại.", menu);
    }
    const body = raw.startsWith("/send ") ? raw.slice(6).trim() : raw;
    const msg = await sendMessage(body, updateId, chatId, userId);
    const selectedDevice = device(userId);
    return send(chatId, "Đã tiếp nhận tin #" + msg.seq + " cho " + (selectedDevice.deviceName || selectedDevice.deviceId) + ". TV " + (isOnline(selectedDevice) && buildUsageResponse(selectedDevice, Date.now()).tvScreenOn !== false ? "đang mở." : "đang tắt; khi bật lại chỉ tin mới nhất hiện lên."), menu);
  }
  async function callbackHandler(query) {
    const chatId = query.message && query.message.chat && query.message.chat.id;
    if (!chatId || !allowed.has(String(query.from && query.from.id))) return;
    const callbackChat = query.message && query.message.chat;
    if (!callbackChat || !isAllowedChat(callbackChat)) return;
    const data = String(query.data || "");
    const userId = String(query.from.id);
    // Confirm the exact PIN decision in Telegram's callback toast immediately.
    // The bot also sends a persistent chat message after the decision is saved.
    const pinDecision = data.indexOf("pinreset:") === 0 ? data.split(":")[1] : "";
    const callbackAck = pinDecision === "approve" ? "Đã nhận nút Đồng ý, đang xử lý…" :
      pinDecision === "reject" ? "Đã nhận nút Từ chối, đang xử lý…" : "Đã nhận thao tác, đang xử lý…";
    try {
      await call("answerCallbackQuery", { callback_query_id: query.id, text: callbackAck });
    } catch (error) {
      if (!/query is too old|query ID is invalid|response timeout expired/i.test(String(error.message || ""))) throw error;
      console.warn("[Telegram] Bỏ qua callback đã hết hạn:", error.message);
    }
    if (data.indexOf("pinreset:") === 0) {
      const parts = data.split(":");
      const decision = parts[1], requestId = parts[2];
      const target = deps.getState().devices.find(d => !d.revoked &&
        deps.ensureDeviceLock(d).pinResetRequest?.id === requestId);
      const lock = target && deps.ensureDeviceLock(target);
      const request = lock && lock.pinResetRequest;
      if (!target || !request || Number(request.expiresAtMs || 0) < Date.now()) {
        return send(chatId, "Yêu cầu khôi phục PIN đã hết hạn hoặc không còn hợp lệ.", menu);
      }
      if (request.status !== "PENDING") {
        const decidedAt = request.approvedBy === "WEB" ? "giao diện web" : "Telegram";
        const resultText = request.status === "APPROVED"
          ? "Yêu cầu đã được duyệt tại " + decidedAt + ". Không cần xác nhận lại."
          : "Yêu cầu đã bị từ chối tại " + (request.rejectedBy === "WEB" ? "giao diện web" : "Telegram") + ".";
        return send(chatId, resultText, menu);
      }
      if (decision === "approve") {
        lock.pinResetGrant = { token: crypto.randomBytes(32).toString("hex"), expiresAtMs: Date.now() + 5 * 60 * 1000, approvedBy: userId };
        request.status = "APPROVED";
        request.approvedAtMs = Date.now();
        request.approvedBy = "TELEGRAM";
        await deps.saveStateNow();
        deps.addAudit("TV_PIN_RESET_APPROVED", (target.deviceName || target.deviceId) + " được duyệt khôi phục PIN bởi Telegram user " + userId);
        return send(chatId, "✅ TELEGRAM ĐÃ NHẬN NÚT ĐỒNG Ý\nĐã duyệt yêu cầu khôi phục PIN cho " + (target.deviceName || target.deviceId) + ". TV được phép nhập PIN mới trong 5 phút, dùng một lần.\n\nNếu TV chưa hiện màn hình nhập PIN, hãy kiểm tra kết nối TV với máy chủ.", menu);
      }
      if (decision === "reject") {
        request.status = "REJECTED";
        lock.pinResetGrant = null;
        await deps.saveStateNow();
        deps.addAudit("TV_PIN_RESET_REJECTED", (target.deviceName || target.deviceId) + " bị từ chối khôi phục PIN bởi Telegram user " + userId);
        return send(chatId, "❌ TELEGRAM ĐÃ NHẬN NÚT TỪ CHỐI\nĐã từ chối yêu cầu khôi phục PIN cho " + (target.deviceName || target.deviceId) + ". PIN hiện tại không thay đổi.", menu);
      }
    }
    if (data === "settings") return send(chatId, "⚙️ Cài đặt Family Screen – chọn chức năng cần dùng.", settingsMenu);
    if (data === "controlmode") return send(chatId, "🔀 Chọn chế độ điều khiển:", modeMenu(userId));
    if (data === "mode:render") {
      controlModeMap()[userId] = "RENDER";
      await deps.saveStateNow();
      deps.addAudit("TELEGRAM_CONTROL_MODE", "Telegram user " + userId + " chọn RENDER");
      return send(chatId, "✅ Đã chọn Render Server. Các nút Bot điều khiển TV qua Render.", settingsMenu);
    }
    if (data === "mode:direct") {
      const pick = gatewayPicker(userId);
      return send(chatId, "Bước 1/1: chọn TV Gateway cho chế độ Redirect. Chỉ TV online mới được chọn.\n\n" + pick.text, pick.keyboard);
    }
    if (data === "gatewaypick") {
      const pick = gatewayPicker(userId);
      return send(chatId, pick.text, pick.keyboard);
    }
    if (data.indexOf("gateway:") === 0) {
      const deviceId = data.slice(8);
      const pair = pairedTvs().find(x => x.device.deviceId === deviceId);
      if (!pair || !deps.isDeviceOnline(deviceId)) {
        const pick = gatewayPicker(userId);
        return send(chatId, "TV này vừa offline hoặc không còn ghép nối. Hãy chọn một Gateway đang online.\n\n" + pick.text, pick.keyboard);
      }
      gatewayMap()[userId] = deviceId;
      controlModeMap()[userId] = "DIRECT";
      const gatewayStarted = Boolean(deps.sendToTv(deviceId, { type: "TV_TELEGRAM_GATEWAY_START", requestedAtMs: Date.now() }));
      await deps.saveStateNow();
      deps.addAudit("TELEGRAM_GATEWAY_SELECTED", "Telegram user " + userId + " chọn Gateway " + (pair.device.deviceName || deviceId));
      return send(chatId, "✅ Đã chọn " + (pair.device.deviceName || deviceId) + " làm Gateway và bật Redirect. " +
        (gatewayStarted ? "Đã gửi yêu cầu khởi động Gateway đến TV; chờ TV kết nối Bot." : "Không gửi được lệnh khởi động. Hãy mở Telegram Direct trên TV và bật Gateway thủ công.") +
        " Nếu Gateway tắt, chọn Gateway khác khi có TV online. Các TV đích vẫn điều khiển trực tiếp qua Telegram.", settingsMenu);
    }
    if (data === "mainmenu") return send(chatId, "Family Screen – menu chính.", menu);
    if (data === "picktv") { const pick = tvPicker(userId); return send(chatId, pick.text, pick.keyboard || settingsMenu); }
    if (data === "removetv") { const pick = removeTvPicker(); return send(chatId, pick.text, pick.keyboard || settingsMenu); }
    if (data.indexOf("rmask:") === 0) {
      const targetId = data.slice(6);
      const target = pairedTvs().find(x => x.device.deviceId === targetId);
      if (!target) return send(chatId, "TV này đã được xóa hoặc không còn ghép nối. Hãy mở lại danh sách.", menu);
      return send(chatId, "Xác nhận xóa ghép nối TV: " + (target.device.deviceName || target.device.deviceId) + "?\nTất cả điện thoại đang kết nối TV này sẽ phải ghép nối lại.", { inline_keyboard: [[
        { text: "🗑 Xác nhận xóa", callback_data: "rmconfirm:" + targetId },
        { text: "Hủy", callback_data: "cancel" }
      ]] });
    }
    if (data.indexOf("rmconfirm:") === 0) {
      const targetId = data.slice(10);
      const target = pairedTvs().find(x => x.device.deviceId === targetId);
      if (!target) return send(chatId, "TV này đã được xóa hoặc không còn ghép nối.", menu);
      const result = await deps.revokeDevice(targetId, "Telegram");
      if (!result || !result.ok) return send(chatId, "Không thể xóa TV: " + ((result && result.error) || "TV không còn ghép nối."), menu);
      return send(chatId, "✅ Đã xóa TV " + (result.deviceName || target.device.deviceName || targetId) + ". TV đã bị thu hồi ghép nối và sẽ không còn xuất hiện trong danh sách Đổi TV. Các điện thoại cần ghép nối lại nếu muốn sử dụng.", menu);
    }
    if (data.indexOf("tv:") === 0) {
      const deviceId = data.slice(3);
      const pair = pairedTvs().find(x => x.device.deviceId === deviceId);
      if (!pair) return send(chatId, "TV này không còn được ghép nối. Hãy dùng /tv để tải lại danh sách.", menu);
      selectionMap()[userId] = deviceId;
      await deps.saveStateNow();
      return send(chatId, "Đã chọn TV: " + (pair.device.deviceName || pair.device.deviceId) + ". Lựa chọn này chỉ áp dụng cho tài khoản của bạn.", menu);
    }
    if (data === "compose") return send(chatId, "Hãy nhập nội dung để gửi lên TV bằng cách trả lời trực tiếp tin nhắn này.", { force_reply: true, input_field_placeholder: "Nhập tin nhắn gửi lên TV..." });
    if (data === "status") return send(chatId, status(userId), menu);
    if (data === "history") return send(chatId, history(userId), settingsMenu);
    if (data === "audit") return send(chatId, audit(userId), settingsMenu);
    if (data.indexOf("ask:") === 0) {
      if (!controlDevice(userId)) { const pick = controlMode(userId) === "DIRECT" ? gatewayPicker(userId) : tvPicker(userId); return send(chatId, pick.text, pick.keyboard || menu); }
      if (controlMode(userId) === "DIRECT" && !gatewayIsOnline(userId)) {
        const pick = gatewayPicker(userId);
        return send(chatId, "Gateway hiện offline. Chọn một Gateway đang online.\n\n" + pick.text, pick.keyboard);
      }
      if (lacksPin(data.slice(4), userId)) return send(chatId, NO_PIN_TEXT, settingsMenu);
      return ask(chatId, data.slice(4));
    }
    if (data === "cancel") return send(chatId, "Đã hủy thao tác.", settingsMenu);
    if (data.indexOf("confirm:") === 0) {
      if (controlMode(userId) === "DIRECT" && !gatewayIsOnline(userId)) {
        const pick = gatewayPicker(userId);
        return send(chatId, "Gateway hiện offline. Chọn một Gateway đang online.\n\n" + pick.text, pick.keyboard);
      }
      const action = data.slice(8);
      if (lacksPin(action, userId)) return send(chatId, NO_PIN_TEXT, settingsMenu);
      const pushed = await control(action, userId);
      return send(chatId, "Đã ghi nhận lệnh " + action + ". " + (pushed ? "TV đã nhận lệnh." : "TV đang offline; trạng thái lệnh đã lưu để đồng bộ khi TV kết nối lại."), settingsMenu);
    }
  }

  function isAllowedChat(chat) {
    if (!chat) return false;
    if (chat.type === "private") return true;
    return (chat.type === "group" || chat.type === "supergroup") && allowedChatIds.has(String(chat.id));
  }

  function safeSecretEqual(incoming, expected) {
    const a = Buffer.from(String(incoming || ""));
    const b = Buffer.from(String(expected || ""));
    return b.length > 0 && a.length === b.length && crypto.timingSafeEqual(a, b);
  }

  let webhookRegistered = false;
  async function registerRenderWebhook() {
    await call("setWebhook", {
      url: base + "/api/telegram/webhook",
      secret_token: gatewaySecret,
      allowed_updates: ["message", "callback_query"],
      drop_pending_updates: false
    });
    webhookRegistered = true;
    console.log("[Telegram] Render webhook registered:", base + "/api/telegram/webhook");
  }

  async function reconcileWebhookOwnership() {
    const state = deps.getState();
    // Direct mode is persisted in Render's own state when selected through the Bot.
    // Do not reclaim the Bot webhook on process restart: the TV Gateway owns getUpdates
    // and Render must not steal updates merely because it restarted.
    const directSelected = Object.values(state.telegramControlModes || {}).some(mode => String(mode).toUpperCase() === "DIRECT");
    if (directSelected || String(state.telegramUpdateOwner || "") === "GATEWAY") return;
    if (webhookRegistered) return;
    try { await registerRenderWebhook(); }
    catch (error) { console.error("[Telegram] Webhook setup failed for " + new URL(base).hostname + ":", error.message); }
  }

  app.post("/api/telegram/gateway/lease", async (req, res) => {
    const incoming = String(req.headers["x-fs-gateway-secret"] || "");
    if (!safeSecretEqual(incoming, gatewaySecret)) return res.sendStatus(401);
    const action = String((req.body && req.body.action) || "");
    const state = deps.getState();
    if (action === "acquire" || action === "heartbeat") {
      state.telegramUpdateOwner = "GATEWAY";
      webhookRegistered = false;
      state.telegramGatewayHeartbeatAtMs = Date.now();
      await deps.saveStateNow();
      return res.json({ ok: true, owner: "GATEWAY", heartbeatAtMs: state.telegramGatewayHeartbeatAtMs });
    }
    if (action === "release") {
      const userId = String((req.body && req.body.userId) || "");
      if (userId && allowed.has(userId)) controlModeMap()[userId] = "RENDER";
      state.telegramUpdateOwner = "RENDER";
      state.telegramGatewayHeartbeatAtMs = 0;
      webhookRegistered = false;
      await deps.saveStateNow();
      try {
        await registerRenderWebhook();
        return res.json({ ok: true, owner: "RENDER" });
      } catch (error) {
        return res.status(502).json({ ok: false, error: error.message });
      }
    }
    return res.status(400).json({ ok: false, error: "Invalid lease action." });
  });

  app.post("/api/telegram/gateway/devices", (req, res) => {
    const incoming = String(req.headers["x-fs-gateway-secret"] || "");
    if (!safeSecretEqual(incoming, gatewaySecret)) return res.sendStatus(401);
    const userId = String((req.body && req.body.userId) || "");
    if (!allowed.has(userId)) return res.sendStatus(403);
    const selectedId = String(selectionMap()[userId] || "");
    const devices = pairedTvs().map(({device:d}) => ({
      deviceId: d.deviceId,
      deviceName: d.deviceName || d.deviceModel || "TV",
      online: Boolean(deps.isDeviceOnline(d.deviceId)),
      selected: d.deviceId === selectedId
    }));
    return res.json({ ok: true, devices });
  });

  app.post("/api/telegram/webhook", async (req, res) => {
    const incoming = String(req.headers["x-telegram-bot-api-secret-token"] || "");
    if (!safeSecretEqual(incoming, secret) && !safeSecretEqual(incoming, gatewaySecret)) return res.sendStatus(401);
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
      else if (msg && msg.text) await textHandler(chat.id, msg.text, id, userId);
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

  reconcileWebhookOwnership();
  const ownershipTimer = setInterval(reconcileWebhookOwnership, 10_000);
  if (ownershipTimer && typeof ownershipTimer.unref === "function") ownershipTimer.unref();
  async function notifyPinUnlock(device, eventId) {
    const chats = Array.from(allowedChatIds);
    if (!chats.length) return false;
    const time = new Date().toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" });
    const message = "🔓 TV đã được mở khóa bằng mã PIN trên điều khiển TV.\n" +
      "📺 Thiết bị: " + String(device.deviceName || device.deviceId) + "\n" +
      "🕒 Thời gian: " + time;
    const results = await Promise.allSettled(chats.map(chatId => send(chatId, message)));
    return results.some(result => result.status === "fulfilled");
  }

  async function requestPinReset(device, requestId) {
    const chats = Array.from(allowedChatIds);
    if (!chats.length) throw new Error("Chưa cấu hình TELEGRAM_ALLOWED_CHAT_IDS.");
    const time = new Date().toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" });
    const message = "🔐 YÊU CẦU KHÔI PHỤC PIN FAMILY SCREEN\n" +
      "📺 TV: " + String(device.deviceName || device.deviceId) + "\n" +
      "🕒 Thời gian: " + time + "\n" +
      "Chỉ duyệt nếu đã xác minh trực tiếp yêu cầu. Quyền đặt PIN mới có hiệu lực 5 phút, dùng một lần. Không gửi PIN qua Telegram.";
    const keyboard = { inline_keyboard: [[
      { text: "✅ Duyệt", callback_data: "pinreset:approve:" + requestId },
      { text: "❌ Từ chối", callback_data: "pinreset:reject:" + requestId }
    ]] };
    const results = await Promise.allSettled(chats.map(chatId => send(chatId, message, keyboard)));
    if (!results.some(x => x.status === "fulfilled")) throw new Error("Không gửi được đến nhóm Telegram được phép.");
  }
  async function notifyPinResetDecision(device, decision, source) {
    const chats = Array.from(allowedChatIds);
    if (!chats.length) return false;
    const approved = String(decision).toUpperCase() === "APPROVE";
    const message = (approved ? "✅ YÊU CẦU KHÔI PHỤC PIN ĐÃ ĐƯỢC DUYỆT" : "❌ YÊU CẦU KHÔI PHỤC PIN ĐÃ BỊ TỪ CHỐI") +
      "\n📺 TV: " + String(device.deviceName || device.deviceId) +
      "\n📍 Xác nhận tại: " + (source === "WEB" ? "Giao diện quản lý Family Screen" : "Telegram") +
      "\n" + (approved ? "TV có thể nhập PIN mới trong 5 phút. Không cần xác nhận lần nữa." : "TV sẽ không được phép đặt PIN mới từ yêu cầu này.") ;
    const results = await Promise.allSettled(chats.map(chatId => send(chatId, message)));
    return results.some(result => result.status === "fulfilled");
  }

  async function notifyPinResetComplete(device) {
    const chats = Array.from(allowedChatIds);
    await Promise.allSettled(chats.map(chatId => send(chatId,
      "✅ PIN đã được TV cập nhật thành công.\n📺 Thiết bị: " + String(device.deviceName || device.deviceId) +
      "\n🕒 " + new Date().toLocaleString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh" }))));
  }

  function notifyClosed(msg) {
    if (!msg.telegramChatId) return;
    const time = new Date().toLocaleTimeString("vi-VN", { timeZone: "Asia/Ho_Chi_Minh", hour: "2-digit", minute: "2-digit" });
    send(msg.telegramChatId, "✅ Tin #" + msg.seq + " đã được tắt bằng điều khiển TV lúc " + time + ".\n" + String(msg.text).slice(0, 200))
      .catch(error => console.error("[Telegram] Không báo được tin đã tắt:", error.message));
  }
  console.log("[Telegram] Bot enabled for " + allowed.size + " authorized account(s).");
  return { notifyClosed, notifyPinUnlock, requestPinReset, notifyPinResetComplete, notifyPinResetDecision };
}

module.exports = { registerTelegram };
