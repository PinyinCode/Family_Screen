// Lịch sử bật/tắt TV do tivi gửi lên.
const MAX_SESSIONS = 300;
// Tivi báo mỗi 30 giây khi đang mở; quá lâu không báo nghĩa là đã tắt/ngủ/mất điện.
const STALE_AFTER_MS = 90_000;

function toSession(raw) {
  const id = Number(raw?.id);
  const onAtMs = Number(raw?.onAtMs);
  const lastSeenAtMs = Number(raw?.lastSeenAtMs);
  const offAtMs = raw?.offAtMs == null ? null : Number(raw.offAtMs);
  if (![id, onAtMs, lastSeenAtMs].every((n) => Number.isFinite(n) && n > 0)) return null;
  if (offAtMs !== null && !Number.isFinite(offAtMs)) return null;
  return { id, onAtMs, offAtMs, lastSeenAtMs };
}

/** Gộp theo id. Trả về true nếu có phiên mới hoặc phiên vừa kết thúc. */
function mergeUsageSessions(device, incoming) {
  if (!Array.isArray(incoming)) return false;
  const byId = new Map((device.usageSessions || []).map((s) => [s.id, s]));
  let changed = false;
  for (const session of incoming.slice(-MAX_SESSIONS).map(toSession)) {
    if (!session) continue;
    const prev = byId.get(session.id);
    if (!prev || prev.offAtMs !== session.offAtMs) changed = true;
    byId.set(session.id, session);
  }
  device.usageSessions = [...byId.values()].sort((a, b) => a.id - b.id).slice(-MAX_SESSIONS);
  return changed;
}

function buildUsageResponse(device, now) {
  const fresh = now - Number(device.usageReportedAtMs || 0) <= STALE_AFTER_MS;
  const stored = device.usageSessions || [];
  const sessions = stored.map((s, i) => {
    if (s.offAtMs !== null || (fresh && i === stored.length - 1)) return s;
    return { ...s, offAtMs: s.lastSeenAtMs };
  });
  const last = sessions[sessions.length - 1];
  return {
    // null: tivi chưa từng gửi lịch sử (APK cũ)
    tvScreenOn: last ? last.offAtMs === null : null,
    serverNowMs: now,
    appVersion: device.appVersion || "",
    updateStatus: device.updateStatus || "",
    device: { deviceName: device.deviceName, deviceModel: device.deviceModel },
    sessions: sessions.slice(-100)
  };
}

const VN = { timeZone: "Asia/Ho_Chi_Minh" };
const clock = (ms) => new Date(ms).toLocaleTimeString("vi-VN", { ...VN, hour: "2-digit", minute: "2-digit", hour12: false });
const date = (ms) => new Date(ms).toLocaleDateString("vi-VN", { ...VN, day: "2-digit", month: "2-digit" });

function duration(ms) {
  const minutes = Math.floor(Math.max(0, ms) / 60_000);
  if (minutes < 1) return "dưới 1 phút";
  return minutes < 60 ? `${minutes} phút` : `${Math.floor(minutes / 60)} giờ ${minutes % 60} phút`;
}

/** Nội dung nút "Nhật ký" trên Telegram: vài lần mở TV và vài tin đã đọc gần nhất. */
function formatActivityReport(device, messages, now) {
  const usage = buildUsageResponse(device, now);
  const opened = usage.sessions.slice(-5).reverse().map((s) => {
    const open = s.offAtMs === null;
    const end = open ? now : s.offAtMs;
    return `${date(s.onAtMs)}  ${clock(s.onAtMs)} → ${open ? "đang mở" : clock(end)} (${duration(end - s.onAtMs)})`;
  });
  const read = messages
    .filter((m) => m.deviceId === device.deviceId && (m.status === "DISPLAYED" || m.status === "CLOSED_BY_REMOTE"))
    .sort((a, b) => (b.displayedAtMs || 0) - (a.displayedAtMs || 0))
    .slice(0, 5)
    .map((m) => {
      const at = m.displayedAtMs || m.createdAtMs;
      return `${date(at)} ${clock(at)} · ${m.senderName}: ${String(m.text || "(ảnh)").slice(0, 100)}`;
    });
  return [
    "📺 Mở TV gần đây",
    opened.length ? opened.join("\n") : "Chưa có dữ liệu (TV cần bản ứng dụng mới).",
    "",
    "✅ Tin đã đọc gần đây",
    read.length ? read.join("\n") : "Chưa có tin nào đã đọc."
  ].join("\n");
}

module.exports = { mergeUsageSessions, buildUsageResponse, formatActivityReport };
