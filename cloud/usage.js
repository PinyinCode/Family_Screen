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

module.exports = { mergeUsageSessions, buildUsageResponse };
