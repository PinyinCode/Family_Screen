(() => {
  const STORAGE_KEY = "family_screen_sender_session_v1";
  const SESSIONS_KEY = "family_screen_sender_sessions_v1";

  const el = {
    headerSubtitle: document.getElementById("header-subtitle"),
    tvStatusPill: document.getElementById("tv-status-pill"),
    pairView: document.getElementById("pair-view"),
    mainView: document.getElementById("main-view"),
    senderNameInput: document.getElementById("sender-name-input"),
    pairCodeInput: document.getElementById("pair-code-input"),
    pairSubmitBtn: document.getElementById("pair-submit-btn"),
    pairError: document.getElementById("pair-error"),
    directDeviceIdInput: document.getElementById("direct-device-id-input"),
    directDeviceNameInput: document.getElementById("direct-device-name-input"),
    directPairBtn: document.getElementById("direct-pair-btn"),
    unpairBtn: document.getElementById("unpair-btn"),
    messageInput: document.getElementById("message-input"),
    cameraInput: document.getElementById("camera-input"),
    galleryInput: document.getElementById("gallery-input"),
    photoPreviewWrap: document.getElementById("photo-preview-wrap"),
    photoPreview: document.getElementById("photo-preview"),
    photoSizeLabel: document.getElementById("photo-size-label"),
    removePhotoBtn: document.getElementById("remove-photo-btn"),
    importantCheckbox: document.getElementById("important-checkbox"),
    turnOffCheckbox: document.getElementById("turn-off-checkbox"),
    lockAfterCheckbox: document.getElementById("lock-after-checkbox"),
    customSenderInput: document.getElementById("custom-sender-input"),
    sendBtn: document.getElementById("send-btn"),
    composeStatus: document.getElementById("compose-status"),
    refreshHistoryBtn: document.getElementById("refresh-history-btn"),
    clearHistoryBtn: document.getElementById("clear-history-btn"),
    tvSessionCard: document.getElementById("tv-session-card"),
    tvSessionMetrics: document.getElementById("tv-session-metrics"),
    tvOpenedAtValue: document.getElementById("tv-opened-at-value"),
    tvWatchedValue: document.getElementById("tv-watched-value"),
    tvSessionNote: document.getElementById("tv-session-note"),
    tvLockCard: document.getElementById("tv-lock-card"),
    tvLockPill: document.getElementById("tv-lock-pill"),
    lockTvBtn: document.getElementById("lock-tv-btn"),
    unlockTvBtn: document.getElementById("unlock-tv-btn"),
    lockStandbyBtn: document.getElementById("lock-standby-btn"),
    standbyTvBtn: document.getElementById("standby-tv-btn"),
    tvStandbyHint: document.getElementById("tv-standby-hint"),
    tvPinStatus: document.getElementById("tv-pin-status"),
    togglePinFormBtn: document.getElementById("toggle-pin-form-btn"),
    pinFormWrap: document.getElementById("pin-form-wrap"),
    tvPinInput: document.getElementById("tv-pin-input"),
    savePinBtn: document.getElementById("save-pin-btn"),
    pinRecoveryBtn: document.getElementById("pin-recovery-btn"),
    lockStatusText: document.getElementById("lock-status-text"),
    historyList: document.getElementById("history-list"),
    usageView: document.getElementById("usage-view"),
    messagesView: document.getElementById("messages-view"),
    usageStatePill: document.getElementById("usage-state-pill"),
    usageStateText: document.getElementById("usage-state-text"),
    usageTodayTotal: document.getElementById("usage-today-total"),
    usageList: document.getElementById("usage-list"),
    refreshUsageBtn: document.getElementById("refresh-usage-btn"),
    updateTvBtn: document.getElementById("update-tv-btn"),
    tvVersionText: document.getElementById("tv-version-text"),
    tvUpdateStatus: document.getElementById("tv-update-status"),
    deviceManager: document.getElementById("device-manager"),
    deviceList: document.getElementById("device-list"),
    addDeviceBtn: document.getElementById("add-device-btn"),
    cancelPairBtn: document.getElementById("cancel-pair-btn"),
    tvNameInput: document.getElementById("tv-name-input"),
    saveTvNameBtn: document.getElementById("save-tv-name-btn"),
    tvNameStatus: document.getElementById("tv-name-status"),
    optionsSummary: document.getElementById("options-summary"),
    lockAfterHint: document.querySelector("#lock-after-checkbox").closest("label").querySelector(".switch-hint")
  };

  const USAGE_KEY = "family_screen_usage_v1";
  const DURATION_KEY = "family_screen_duration_v1";
  const SENDER_CHOICE_KEY = "family_screen_sender_choice_v1";
  const SENDER_CUSTOM_KEY = "family_screen_sender_custom_v1";
  const TRANSPORT_KEY = "family_screen_control_transport_v1";
  let sessions = loadSessions();
  let session = loadSession();
  let isAddingDevice = false;
  let selectedDuration = loadDuration();
  let selectedSenderChoice = localStorage.getItem(SENDER_CHOICE_KEY) || "Bố mẹ";
  let controlTransport = localStorage.getItem(TRANSPORT_KEY) === "telegram" ? "telegram" : "render";
  if (session?.directOnly) controlTransport = "telegram";
  let compressedBlob = null;
  let previewObjectUrl = null;
  let pollTimer = null;
  let toastTimer = null;
  let sessionTickTimer = null;
  let lastTvOnline = false;
  let lastTvSessionStartedAtMs = null;
  let lastTvLocked = false;
  let lastTvHasPin = false;
  let lastTvCanStandby = true;
  // Keep the last copy: in Wi-Fi mode the TV cannot be reached once it is fully off.
  let tvUsage = loadUsage();

  function loadUsage() {
    try {
      return JSON.parse(localStorage.getItem(USAGE_KEY) || "null");
    } catch {
      return null;
    }
  }

  function isTvOn() {
    // A TV in standby can still be reachable, so trust its screen state when known.
    return lastTvOnline && tvUsage?.tvScreenOn !== false;
  }

  function applySenderChoice(choice) {
    selectedSenderChoice = choice;
    localStorage.setItem(SENDER_CHOICE_KEY, choice);
    document.querySelectorAll("[data-sender]").forEach((btn) => {
      btn.classList.toggle("active", btn.getAttribute("data-sender") === choice);
    });
    const isCustom = choice === "__custom__";
    el.customSenderInput.classList.toggle("hidden", !isCustom);
    if (isCustom && !el.customSenderInput.value) {
      el.customSenderInput.value = localStorage.getItem(SENDER_CUSTOM_KEY) || "";
    }
  }

  function resolveSenderName() {
    if (selectedSenderChoice === "__custom__") {
      const custom = el.customSenderInput.value.trim();
      localStorage.setItem(SENDER_CUSTOM_KEY, custom);
      return custom || session?.senderName || "Bố mẹ";
    }
    return selectedSenderChoice || session?.senderName || "Bố mẹ";
  }

  function loadDuration() {
    const saved = Number(localStorage.getItem(DURATION_KEY) || 30);
    return [15, 30, 60, 180, 300].includes(saved) ? saved : 30;
  }

  function setDuration(seconds) {
    selectedDuration = seconds;
    localStorage.setItem(DURATION_KEY, String(seconds));
    document.querySelectorAll("[data-duration]").forEach((btn) => {
      const val = Number(btn.getAttribute("data-duration"));
      btn.classList.toggle("active", val === selectedDuration);
    });
  }

  function formatDurationLabel(seconds) {
    const s = Number(seconds || 30);
    if (s >= 60 && s % 60 === 0) return `${s / 60} phút`;
    if (s >= 60) return `${Math.floor(s / 60)}p${s % 60}s`;
    return `${s}s`;
  }

  function loadSessions() {
    try {
      const saved = JSON.parse(localStorage.getItem(SESSIONS_KEY) || "[]");
      return Array.isArray(saved) ? saved.filter((item) => item?.senderToken) : [];
    } catch { return []; }
  }

  function loadSession() {
    try {
      const active = JSON.parse(localStorage.getItem(STORAGE_KEY) || "null");
      if (active?.senderToken && !sessions.some((item) => item.senderToken === active.senderToken)) {
        sessions.push(active);
        localStorage.setItem(SESSIONS_KEY, JSON.stringify(sessions));
      }
      return active?.senderToken ? active : (sessions[0] || null);
    } catch { return sessions[0] || null; }
  }

  function persistSessions() {
    localStorage.setItem(SESSIONS_KEY, JSON.stringify(sessions));
    if (session) localStorage.setItem(STORAGE_KEY, JSON.stringify(session));
    else localStorage.removeItem(STORAGE_KEY);
  }

  function saveSession(next) {
    if (next) {
      const index = sessions.findIndex((item) => item.senderToken === next.senderToken);
      if (index >= 0) sessions[index] = next;
      else sessions.push(next);
      session = next;
    } else {
      sessions = sessions.filter((item) => item.senderToken !== session?.senderToken);
      session = sessions[0] || null;
    }
    localStorage.removeItem(USAGE_KEY);
    tvUsage = null;
    persistSessions();
  }

  function switchSession(senderToken) {
    const next = sessions.find((item) => item.senderToken === senderToken);
    if (!next || next.senderToken === session?.senderToken) return;
    session = next;
    localStorage.removeItem(USAGE_KEY);
    tvUsage = null;
    persistSessions();
    isAddingDevice = false;
    renderView();
  }

  async function removePairedDevice(item) {
    const name = item.device?.deviceName || "TV này";
    if (!confirm("Xóa " + name + " khỏi Family Screen?\n\nThao tác này sẽ thu hồi kết nối của tất cả điện thoại với TV này và xóa TV khỏi danh sách /start trong Telegram. TV cần ghép nối lại nếu muốn sử dụng tiếp.")) return;
    try {
      await apiFetch("/api/devices/" + encodeURIComponent(item.device?.deviceId || ""), { method: "DELETE" }, item.senderToken);
      sessions = sessions.filter((saved) => saved.senderToken !== item.senderToken);
      if (session?.senderToken === item.senderToken) session = sessions[0] || null;
      localStorage.removeItem(USAGE_KEY);
      tvUsage = null;
      persistSessions();
      renderView();
      if (session) setStatus("Đã xóa TV khỏi Family Screen và danh sách Telegram.");
    } catch (err) {
      setStatus(err.message, true);
    }
  }

  // Tên TV có thể được đổi từ trình duyệt khác, Telegram hoặc trên TV: lấy theo máy chủ.
  function applyDeviceName(token, deviceName) {
    const item = sessions.find((saved) => saved.senderToken === token);
    if (!item || !deviceName || item.device?.deviceName === deviceName) return;
    item.device = { ...(item.device || {}), deviceName };
    if (session?.senderToken === token) {
      session = item;
      renderHeader();
    }
    persistSessions();
    renderDeviceManager();
  }

  function refreshOtherDeviceNames() {
    if (controlTransport === "telegram") return;
    sessions.filter((item) => item.senderToken !== session?.senderToken).forEach(async (item) => {
      try {
        const data = await apiFetch(`/api/messages?sinceSeq=${Number.MAX_SAFE_INTEGER}`, {}, item.senderToken);
        applyDeviceName(item.senderToken, data.deviceName);
      } catch { /* TV kia đang không liên lạc được */ }
    });
  }

  function renderHeader() {
    const name = session?.device?.deviceName || "Tivi gia đình";
    el.headerSubtitle.textContent = `${name} ▾`;
    el.headerSubtitle.classList.remove("hidden");
    if (el.tvNameInput && document.activeElement !== el.tvNameInput) el.tvNameInput.value = session?.device?.deviceName || "";
  }

  function renderDeviceManager() {
    if (!el.deviceList) return;
    el.deviceList.innerHTML = "";
    sessions.forEach((item) => {
      const active = item.senderToken === session?.senderToken;
      const row = document.createElement("button");
      row.type = "button";
      row.className = active ? "device-row active" : "device-row";
      row.setAttribute("aria-pressed", String(active));
      const name = document.createElement("strong");
      name.textContent = item.device?.deviceName || "Tivi gia đình";
      const mark = document.createElement("small");
      mark.textContent = active ? "✓ Đang chọn" : "Chọn";
      row.append(name, mark);
      row.addEventListener("click", () => switchSession(item.senderToken));
      el.deviceList.appendChild(row);
    });
  }

  function showError(node, text) {
    if (!text) {
      node.classList.add("hidden");
      node.textContent = "";
      return;
    }
    node.textContent = text;
    node.classList.remove("hidden");
  }

  function setStatus(text, isError = false) {
    el.composeStatus.textContent = text;
    el.composeStatus.classList.remove("hidden");
    el.composeStatus.className = isError ? "error-text" : "status-text";
    clearTimeout(toastTimer);
    toastTimer = setTimeout(() => el.composeStatus.classList.add("hidden"), 4500);
  }

  function renderView() {
    if (session?.directOnly && controlTransport !== "telegram") {
      controlTransport = "telegram";
      localStorage.setItem(TRANSPORT_KEY, "telegram");
    }
    renderControlTransport();
    if (!session?.senderToken) {
      el.pairView.classList.remove("hidden");
      el.mainView.classList.add("hidden");
      el.cancelPairBtn.classList.add("hidden");
      el.tvStatusPill.classList.add("hidden");
      el.headerSubtitle.textContent = "";
      el.headerSubtitle.classList.add("hidden");
      el.tvSessionCard.classList.add("hidden");
      if (pollTimer) clearInterval(pollTimer);
      if (sessionTickTimer) clearInterval(sessionTickTimer);
      return;
    }
    el.pairView.classList.toggle("hidden", !isAddingDevice);
    el.mainView.classList.toggle("hidden", isAddingDevice);
    el.cancelPairBtn.classList.remove("hidden");
    el.tvStatusPill.classList.remove("hidden");
    renderDeviceManager();
    renderHeader();
    if (controlTransport === "telegram") {
      el.tvStatusPill.classList.add("hidden");
      el.tvSessionCard.classList.add("hidden");
    }
    if (pollTimer) clearInterval(pollTimer);
    if (controlTransport === "render") {
      fetchHistory();
      pollTimer = setInterval(fetchHistory, 8000);
    } else {
      pollTimer = null;
      setStatus("Telegram Direct: lệnh được gửi qua ứng dụng Telegram, không gọi Render/Cloudflare.");
    }
    if (sessionTickTimer) clearInterval(sessionTickTimer);
    sessionTickTimer = setInterval(renderTvSessionBanner, 30000);
  }

  function formatOpenedAtVi(ms) {
    const started = new Date(ms);
    const now = new Date();
    const hhmm = started.toLocaleTimeString("vi-VN", {
      hour: "2-digit",
      minute: "2-digit",
      hour12: false
    });
    const sameDay =
      started.getFullYear() === now.getFullYear() &&
      started.getMonth() === now.getMonth() &&
      started.getDate() === now.getDate();
    if (sameDay) return hhmm;
    const dayMonth = started.toLocaleDateString("vi-VN", {
      day: "2-digit",
      month: "2-digit"
    });
    return `${hhmm} (${dayMonth})`;
  }

  function formatWatchedDurationVi(durationMs) {
    const totalMinutes = Math.floor(Math.max(0, durationMs) / 60000);
    if (totalMinutes < 1) return "Dưới 1 phút";
    if (totalMinutes < 60) return `${totalMinutes} phút`;
    const hours = Math.floor(totalMinutes / 60);
    const mins = totalMinutes % 60;
    return `${String(hours).padStart(2, "0")} giờ ${String(mins).padStart(2, "0")} phút`;
  }

  function renderTvSessionBanner() {
    if (controlTransport === "telegram") {
      el.tvSessionCard.classList.add("hidden");
      return;
    }
    if (!session?.senderToken) {
      el.tvSessionCard.classList.add("hidden");
      return;
    }
    el.tvSessionCard.classList.remove("hidden");
    if (!isTvOn()) {
      // Nhãn "TV đã tắt" trên đầu trang là đủ, không chiếm thêm một hàng.
      el.tvSessionCard.classList.add("hidden");
      return;
    }
    const openSession = usageSessions().find((s) => s.isOpen);
    const startedAtMs = openSession?.onAtMs || lastTvSessionStartedAtMs;
    if (startedAtMs && startedAtMs > 0) {
      const elapsedMs = Math.max(0, Date.now() - startedAtMs);
      el.tvOpenedAtValue.textContent = formatOpenedAtVi(startedAtMs);
      el.tvWatchedValue.textContent = formatWatchedDurationVi(elapsedMs);
      el.tvSessionMetrics.classList.remove("hidden");
      el.tvSessionNote.classList.add("hidden");
    } else {
      el.tvSessionMetrics.classList.add("hidden");
      el.tvSessionNote.textContent = "TV đang mở — cài bản APK mới trên TV để hiện giờ mở và thời gian đã xem.";
      el.tvSessionNote.classList.remove("hidden");
    }
  }

  function setLockStatus(text, isError = false) {
    if (!text) {
      el.lockStatusText.classList.add("hidden");
      el.lockStatusText.textContent = "";
      return;
    }
    el.lockStatusText.textContent = text;
    el.lockStatusText.className = isError ? "error-text" : "status-text";
  }

  function renderOptionsSummary() {
    const on = [];
    if (el.importantCheckbox.checked) on.push("Quan trọng");
    if (el.turnOffCheckbox.checked) on.push("Tắt TV");
    if (el.lockAfterCheckbox.checked) on.push("Khóa TV");
    el.optionsSummary.textContent = on.join(" · ");
  }

  function renderLockCard(data) {
    if (!el.tvLockCard) return;
    if (data && typeof data.tvLocked === "boolean") {
      lastTvLocked = data.tvLocked;
    }
    if (data && typeof data.tvHasPin === "boolean") {
      lastTvHasPin = data.tvHasPin;
    }
    if (data && typeof data.tvCanStandby === "boolean") {
      lastTvCanStandby = data.tvCanStandby;
    }

    el.tvLockCard.classList.toggle("is-locked", lastTvLocked);
    el.tvLockPill.textContent = lastTvLocked ? "Đang khóa" : "Đang mở";
    el.tvLockPill.className = lastTvLocked ? "pill pill-danger" : "pill pill-ok";
    el.tvPinStatus.textContent = lastTvHasPin ? "Mã PIN 4 số: Đã đặt" : "Mã PIN 4 số: Chưa đặt";
    el.togglePinFormBtn.textContent = lastTvHasPin ? "Đổi mã PIN" : "Đặt mã PIN";
    el.tvStandbyHint.classList.toggle("hidden", !lastTvOnline || lastTvCanStandby);
    el.lockAfterCheckbox.disabled = !lastTvHasPin;
    if (!lastTvHasPin) el.lockAfterCheckbox.checked = false;
    el.lockAfterHint.textContent = lastTvHasPin
      ? "Mở bằng PIN 4 số hoặc điện thoại."
      : "Cần đặt mã PIN ở tab Điều khiển trước.";
    renderOptionsSummary();
  }

  function updateTvPill(online, sessionStartedAtMs = undefined, lockData = null) {
    lastTvOnline = Boolean(online);
    if (sessionStartedAtMs !== undefined) {
      lastTvSessionStartedAtMs = Number(sessionStartedAtMs) > 0 ? Number(sessionStartedAtMs) : null;
    }
    renderTvStatus();
    renderLockCard(lockData);
  }

  function renderTvStatus() {
    el.tvStatusPill.textContent = isTvOn() ? "TV đang mở" : "TV đã tắt";
    el.tvStatusPill.className = isTvOn() ? "pill pill-ok" : "pill pill-warn";
    renderTvSessionBanner();
    renderUsage();
  }

  // TV clock is the time source; a session is "open" only while the TV is reachable and lit.
  function usageSessions() {
    const list = tvUsage?.sessions || [];
    return list.map((s, i) => {
      const isOpen = s.offAtMs === null && i === list.length - 1 && isTvOn();
      const endMs = isOpen ? Math.max(Date.now(), s.lastSeenAtMs) : (s.offAtMs ?? s.lastSeenAtMs);
      return { ...s, isOpen, endMs };
    });
  }

  function startOfDay(ms) {
    const d = new Date(ms);
    d.setHours(0, 0, 0, 0);
    return d.getTime();
  }

  function nextDay(dayMs) {
    const d = new Date(dayMs);
    d.setDate(d.getDate() + 1);
    return d.getTime();
  }

  // A session that crosses midnight is split so each day only counts its own minutes.
  function groupUsageByDay(sessions) {
    const days = new Map();
    sessions.forEach((s) => {
      let from = s.onAtMs;
      do {
        const day = startOfDay(from);
        const to = Math.min(s.endMs, nextDay(day));
        if (!days.has(day)) days.set(day, { day, totalMs: 0, rows: [] });
        const group = days.get(day);
        group.totalMs += Math.max(0, to - from);
        group.rows.push({ from, to, isOpen: s.isOpen && to === s.endMs });
        from = to;
      } while (from < s.endMs);
    });
    return [...days.values()].sort((a, b) => b.day - a.day);
  }

  function formatClock(ms) {
    return new Date(ms).toLocaleTimeString("vi-VN", { hour: "2-digit", minute: "2-digit", hour12: false });
  }

  function formatDayLabel(dayMs) {
    const today = startOfDay(Date.now());
    if (dayMs === today) return "Hôm nay";
    if (nextDay(dayMs) === today) return "Hôm qua";
    return new Date(dayMs).toLocaleDateString("vi-VN", { weekday: "short", day: "2-digit", month: "2-digit" });
  }

  function makeNode(tag, className, text) {
    const node = document.createElement(tag);
    if (className) node.className = className;
    if (text !== undefined) node.textContent = text;
    return node;
  }

  function renderUsage() {
    const sessions = usageSessions();
    const days = groupUsageByDay(sessions);
    const deviceName = session?.device?.deviceName || tvUsage?.device?.deviceName || "Tivi gia đình";
    const deviceModel = tvUsage?.device?.deviceModel || session?.device?.deviceModel || "";
    const device = deviceModel ? `${deviceName} (${deviceModel})` : deviceName;

    el.usageStatePill.textContent = isTvOn() ? "Đang mở" : "Đã tắt";
    el.usageStatePill.className = isTvOn() ? "pill pill-ok" : "pill pill-warn";

    const last = sessions[sessions.length - 1];
    if (last?.isOpen) {
      el.usageStateText.textContent = `${device} • bật lúc ${formatOpenedAtVi(last.onAtMs)}, đã xem ${formatWatchedDurationVi(last.endMs - last.onAtMs)}`;
    } else if (last && !isTvOn()) {
      el.usageStateText.textContent = `${device} • tắt lúc ${formatOpenedAtVi(last.endMs)}`;
    } else {
      el.usageStateText.textContent = device;
    }

    const today = days.find((d) => d.day === startOfDay(Date.now()));
    el.usageTodayTotal.textContent = sessions.length
      ? (today ? formatWatchedDurationVi(today.totalMs) : "0 phút")
      : "–";

    el.usageList.innerHTML = "";
    if (!sessions.length) {
      el.usageList.appendChild(makeNode("p", "helper", "Chưa có dữ liệu. Lịch sử được ghi từ khi TV cài bản APK mới."));
      return;
    }
    days.forEach((group) => {
      const head = makeNode("div", "usage-day");
      head.append(
        makeNode("strong", "", formatDayLabel(group.day)),
        makeNode("span", "", `Tổng ${formatWatchedDurationVi(group.totalMs)}`)
      );
      el.usageList.appendChild(head);
      [...group.rows].reverse().forEach((row) => {
        const item = makeNode("div", "history-item");
        const meta = makeNode("div", "history-meta");
        const off = row.isOpen ? "đang mở" : `tắt ${formatClock(row.to)}`;
        meta.append(
          makeNode("span", "usage-time", `Bật ${formatClock(row.from)} → ${off}`),
          makeNode("span", row.isOpen ? "pill pill-ok" : "pill pill-muted", formatWatchedDurationVi(row.to - row.from))
        );
        item.append(meta, makeNode("small", "helper", device));
        el.usageList.appendChild(item);
      });
    });
  }

  function renderUpdateCard() {
    el.tvVersionText.textContent = tvUsage?.appVersion
      ? `Phiên bản trên TV: ${tvUsage.appVersion}`
      : "Chưa rõ phiên bản. TV cần được cài bản mới bằng tay một lần.";
    el.tvUpdateStatus.textContent = tvUsage?.updateStatus || "";
  }

  async function handleSaveTvName() {
    if (!session?.senderToken || !el.tvNameInput) return;
    const deviceName = el.tvNameInput.value.trim();
    if (!deviceName || deviceName.length > 60) {
      el.tvNameStatus.textContent = "Tên TV phải có từ 1 đến 60 ký tự.";
      el.tvNameStatus.classList.remove("hidden");
      el.tvNameStatus.classList.add("error-text");
      return;
    }
    if (controlTransport === "telegram") {
      shareTelegramDirect("rename", deviceName);
      el.tvNameStatus.textContent = "Đã mở Telegram với lệnh đổi tên. Chọn nhóm gia đình và nhấn Gửi; tên chỉ đổi sau khi TV nhận lệnh.";
      el.tvNameStatus.classList.remove("hidden", "error-text");
      el.tvNameStatus.classList.add("status-text");
      return;
    }
    el.saveTvNameBtn.disabled = true;
    el.tvNameStatus.classList.add("hidden");
    try {
      const data = await apiFetch("/api/tv/name", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ deviceName })
      });
      applyDeviceName(session.senderToken, data.deviceName || deviceName);
      el.tvNameStatus.textContent = "Đã đổi tên TV và lưu lên máy chủ.";
      el.tvNameStatus.classList.remove("hidden", "error-text");
      el.tvNameStatus.classList.add("status-text");
    } catch (err) {
      el.tvNameStatus.textContent = err.message || "Không thể đổi tên TV.";
      el.tvNameStatus.classList.remove("hidden");
      el.tvNameStatus.classList.add("error-text");
    } finally {
      el.saveTvNameBtn.disabled = false;
    }
  }

  async function handleUpdateTv() {
    if (!confirm("Tải và cài bản mới nhất lên TV? Ứng dụng trên TV sẽ khởi động lại.")) return;
    if (controlTransport === "telegram") {
      shareTelegramDirect("update");
      el.tvUpdateStatus.textContent = "Đã mở Telegram với lệnh cập nhật. Chọn nhóm gia đình và nhấn Gửi.";
      return;
    }
    el.updateTvBtn.disabled = true;
    try {
      await apiFetch("/api/tv/update", { method: "POST" });
      el.tvUpdateStatus.textContent = "Đã gửi lệnh cập nhật. Chờ TV phản hồi...";
    } catch (err) {
      el.tvUpdateStatus.textContent = err.message;
    } finally {
      el.updateTvBtn.disabled = false;
    }
  }

  async function fetchUsage() {
    if (!session?.senderToken) return;
    try {
      const data = await apiFetch("/api/tv/usage");
      if (!Array.isArray(data.sessions)) return;
      tvUsage = data;
      localStorage.setItem(USAGE_KEY, JSON.stringify(data));
    } catch {
      // Old server or TV unreachable: keep the cached history.
    }
    renderTvStatus();
    renderUpdateCard();
  }

  function showHistoryFilter(name) {
    document.querySelectorAll("[data-history-filter]").forEach((btn) => {
      const active = btn.getAttribute("data-history-filter") === name;
      btn.classList.toggle("active", active);
      btn.setAttribute("aria-pressed", String(active));
    });
    el.usageView.classList.toggle("hidden", name !== "usage");
    el.messagesView.classList.toggle("hidden", name !== "messages");
  }

  function renderControlTransport() {
    const renderBtn = document.getElementById("transport-render-btn");
    const telegramBtn = document.getElementById("transport-telegram-btn");
    const note = document.getElementById("transport-status");
    const pairModeBtn = document.getElementById("render-pair-mode-btn");
    if (renderBtn) {
      renderBtn.disabled = Boolean(session?.directOnly);
      renderBtn.classList.toggle("btn-primary", controlTransport === "render");
      renderBtn.classList.toggle("btn-secondary", controlTransport !== "render");
      renderBtn.setAttribute("aria-pressed", String(controlTransport === "render"));
    }
    if (telegramBtn) {
      telegramBtn.classList.toggle("btn-primary", controlTransport === "telegram");
      telegramBtn.classList.toggle("btn-secondary", controlTransport !== "telegram");
      telegramBtn.setAttribute("aria-pressed", String(controlTransport === "telegram"));
    }
    const direct = controlTransport === "telegram";
    if (el.pairSubmitBtn) el.pairSubmitBtn.disabled = direct;
    if (pairModeBtn) pairModeBtn.classList.toggle("hidden", !direct || Boolean(session?.directOnly));
    if (note) note.textContent = direct
      ? "Telegram Direct không dùng Render/Cloudflare. Có thể gửi trạng thái, lịch sử tóm tắt, khóa/mở khóa, Standby, nhắn văn bản, đổi tên, đóng thông báo và cập nhật TV. Mỗi lần gửi phải chọn nhóm Telegram rồi nhấn Gửi. Lịch sử, ảnh, PIN và ghép nối/xóa thiết bị vẫn cần Render."
      : "Dùng máy chủ Family Screen như hiện tại. Chế độ này hỗ trợ đầy đủ lịch sử, trạng thái và đồng bộ.";
    document.querySelectorAll(".photo-actions input, [data-duration], #important-checkbox, #turn-off-checkbox, #lock-after-checkbox, #toggle-pin-form-btn, #save-pin-btn, #pin-recovery-btn, #pair-submit-btn, #unpair-btn, #refresh-usage-btn, #refresh-history-btn, #clear-history-btn").forEach((control) => {
      control.disabled = direct;
    });
    const historyTab = document.querySelector('.tabbar [data-tab="history"]');
    if (historyTab) historyTab.classList.toggle("hidden", direct);
    const historyPanel = document.querySelector('[data-panel="history"]');
    if (historyPanel && direct && historyPanel.classList.contains("active")) showTab("control");
    const directNote = document.getElementById("telegram-direct-limit-note");
    if (directNote) directNote.classList.toggle("hidden", !direct);
  }

  function setControlTransport(mode) {
    if (mode === "render" && session?.directOnly) {
      setStatus("TV này được thêm bằng Telegram Direct và chưa có thông tin ghép nối Render. Muốn dùng Render, cần ghép nối TV qua mã 6 số trước.");
      return;
    }
    controlTransport = mode === "telegram" ? "telegram" : "render";
    localStorage.setItem(TRANSPORT_KEY, controlTransport);
    renderControlTransport();
    if (session?.senderToken) {
      if (pollTimer) clearInterval(pollTimer);
      pollTimer = null;
      if (controlTransport === "render") {
        fetchHistory();
        pollTimer = setInterval(fetchHistory, 8000);
      } else {
        setStatus("Đã chuyển sang Telegram Direct. Lệnh điều khiển sẽ mở Telegram để gửi vào nhóm gia đình.");
      }
    }
  }

  function shareTelegramDirect(action, body = "") {
    const deviceId = session?.device?.deviceId || session?.deviceId || "";
    if (!/^TV-[A-Z0-9]{8}$/.test(deviceId)) {
      setStatus("Không tìm thấy mã TV trong phiên đã ghép nối. Hãy ghép nối lại khi có kết nối máy chủ.", true);
      return;
    }
    const safeBody = String(body || "").trim();
    if (safeBody.length > 500) {
      setStatus("Tin nhắn Telegram Direct tối đa 500 ký tự.", true);
      return;
    }
    const command = `/fs ${action} ${deviceId}${safeBody ? " " + safeBody : ""}`;
    const shareUrl = "https://t.me/share/url?text=" + encodeURIComponent(command);
    if (typeof navigator.share === "function") {
      try {
        navigator.share({ text: command }).then(() => {
          setStatus("Đã mở bảng chia sẻ. Chọn nhóm Telegram gia đình và nhấn Gửi; ứng dụng không thể tự xác nhận bạn đã gửi.");
        }).catch((error) => {
          if (error?.name !== "AbortError") setStatus("Không mở được chia sẻ Telegram. Hãy thử lại hoặc mở Telegram thủ công.", true);
        });
      } catch (_error) {
        window.location.href = shareUrl;
      }
    } else {
      window.location.href = shareUrl;
    }
  }

  async function apiFetch(path, options = {}, authToken = null) {
    const headers = new Headers(options.headers || {});
    if (authToken || session?.senderToken) {
      headers.set("Authorization", `Bearer ${authToken || session.senderToken}`);
    }
    const res = await fetch(path, { ...options, headers });
    const data = await res.json().catch(() => ({}));
    if (!res.ok) {
      throw new Error(data.error || "Có lỗi xảy ra, bạn thử lại nhé.");
    }
    return data;
  }

  function loadImageFallback(file) {
    return new Promise((resolve, reject) => {
      const reader = new FileReader();
      reader.onerror = () => reject(new Error("Không đọc được tệp ảnh."));
      reader.onload = () => {
        const img = new Image();
        img.onerror = () => reject(new Error("Không giải mã được ảnh."));
        img.onload = () => resolve(img);
        img.src = reader.result;
      };
      reader.readAsDataURL(file);
    });
  }

  // Client-side image compression using Canvas (keeps upload fast & TV RAM safe)
  async function compressImage(file) {
    let source = null;
    let shouldClose = false;
    if (typeof createImageBitmap === "function") {
      try {
        source = await createImageBitmap(file);
        shouldClose = true;
      } catch (_err) {
        source = await loadImageFallback(file);
      }
    } else {
      source = await loadImageFallback(file);
    }

    const srcWidth = source.width || source.naturalWidth || 1;
    const srcHeight = source.height || source.naturalHeight || 1;
    const maxDim = 1600;
    const scale = Math.min(1, maxDim / Math.max(srcWidth, srcHeight));
    const width = Math.max(1, Math.round(srcWidth * scale));
    const height = Math.max(1, Math.round(srcHeight * scale));
    const canvas = document.createElement("canvas");
    canvas.width = width;
    canvas.height = height;
    const ctx = canvas.getContext("2d");
    ctx.drawImage(source, 0, 0, width, height);
    if (shouldClose && typeof source.close === "function") {
      source.close();
    }
    return new Promise((resolve, reject) => {
      canvas.toBlob(
        (blob) => (blob ? resolve(blob) : reject(new Error("Không nén được ảnh."))),
        "image/jpeg",
        0.82
      );
    });
  }

  async function handlePickedFile(file) {
    if (!file) return;
    try {
      setStatus("Đang chuẩn bị ảnh...");
      const blob = await compressImage(file);
      compressedBlob = blob;
      if (previewObjectUrl) URL.revokeObjectURL(previewObjectUrl);
      previewObjectUrl = URL.createObjectURL(blob);
      el.photoPreview.src = previewObjectUrl;
      el.photoSizeLabel.textContent = `Ảnh đã nén gọn (${Math.round(blob.size / 1024)} KB)`;
      el.photoPreviewWrap.classList.remove("hidden");
      el.composeStatus.classList.add("hidden");
    } catch (err) {
      setStatus(err.message, true);
    }
  }

  function clearSelectedPhoto() {
    compressedBlob = null;
    if (previewObjectUrl) URL.revokeObjectURL(previewObjectUrl);
    previewObjectUrl = null;
    el.photoPreview.src = "";
    el.photoPreviewWrap.classList.add("hidden");
    el.cameraInput.value = "";
    el.galleryInput.value = "";
  }

  function handleDirectPair() {
    const deviceId = (el.directDeviceIdInput?.value || "").trim().toUpperCase();
    const deviceName = (el.directDeviceNameInput?.value || "").trim() || deviceId;
    if (!/^TV-[A-Z0-9]{8}$/.test(deviceId)) {
      showError(el.pairError, "Mã TV phải có dạng TV-XXXXXXXX. Xem mã trong Cài đặt trên TV.");
      return;
    }
    const next = {
      senderToken: "telegram-direct:" + deviceId,
      deviceId,
      device: { deviceId, deviceName, online: null },
      senderName: el.senderNameInput?.value.trim() || "Bố mẹ",
      directOnly: true
    };
    controlTransport = "telegram";
    localStorage.setItem(TRANSPORT_KEY, "telegram");
    saveSession(next);
    isAddingDevice = false;
    if (el.directDeviceIdInput) el.directDeviceIdInput.value = "";
    showError(el.pairError, "");
    renderView();
    setStatus("Đã thêm TV vào Telegram Direct trên điện thoại. Không tạo phiên ghép nối Render. Hãy bảo đảm Telegram Direct trên TV đã cấu hình đúng nhóm và Telegram User ID được phép.");
  }

  async function handlePair() {
    if (controlTransport === "telegram") {
      showError(el.pairError, "Bạn đang chọn Telegram Direct. Hãy nhập mã TV ở mục Ghép nối trực tiếp bên dưới; hoặc chuyển về ghép nối Render.");
      return;
    }
    showError(el.pairError, "");
    const pairCode = el.pairCodeInput.value.replace(/\D/g, "").trim();
    const senderName = el.senderNameInput.value.trim() || "Bố mẹ";
    if (pairCode.length !== 6) {
      showError(el.pairError, "Vui lòng nhập đủ 6 chữ số hiện trên màn hình tivi.");
      return;
    }
    el.pairSubmitBtn.disabled = true;
    try {
      const data = await apiFetch("/api/pair/claim", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ pairCode, senderName })
      });
      saveSession(data);
      isAddingDevice = false;
      el.pairCodeInput.value = "";
      showTab("compose");
      renderView();
    } catch (err) {
      showError(el.pairError, err.message);
    } finally {
      el.pairSubmitBtn.disabled = false;
    }
  }

  function makeClientMsgId() {
    if (crypto.randomUUID) return crypto.randomUUID();
    return `c-${Date.now()}-${Math.random().toString(16).slice(2)}`;
  }

  async function handleSend() {
    const text = el.messageInput.value.trim();
    if (!text && !compressedBlob) {
      setStatus("Bạn hãy gõ tin nhắn hoặc chọn một ảnh trước nhé.", true);
      return;
    }
    if (controlTransport === "telegram") {
      if (compressedBlob) {
        setStatus("Telegram Direct hiện chỉ gửi lệnh và tin nhắn văn bản. Gửi ảnh cần chuyển về Render.", true);
        return;
      }
      if (el.importantCheckbox.checked || el.turnOffCheckbox.checked || Boolean(el.lockAfterCheckbox?.checked)) {
        setStatus("Telegram Direct hiện chưa hỗ trợ tùy chọn quan trọng/tự khóa/tự tắt sau tin nhắn. Hãy bỏ chọn các tùy chọn này hoặc chuyển về Render.", true);
        return;
      }
      shareTelegramDirect("message", text);
      return;
    }
    el.sendBtn.disabled = true;
    setStatus("Đang gửi lên tivi...");
    try {
      let mediaId = null;
      if (compressedBlob) {
        const form = new FormData();
        form.append("image", compressedBlob, "photo.jpg");
        const uploaded = await apiFetch("/api/media", { method: "POST", body: form });
        mediaId = uploaded.mediaId;
      }
      const chosenSenderName = resolveSenderName();
      const willTurnOff = Boolean(el.turnOffCheckbox.checked);
      const willLock = Boolean(el.lockAfterCheckbox?.checked);
      const res = await apiFetch("/api/messages", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({
          clientMsgId: makeClientMsgId(),
          senderName: chosenSenderName,
          text,
          mediaId,
          priority: el.importantCheckbox.checked ? "IMPORTANT" : "NORMAL",
          durationSeconds: selectedDuration,
          turnOffTvAfter: willTurnOff,
          lockTvAfter: willLock
        })
      });
      el.messageInput.value = "";
      el.importantCheckbox.checked = false;
      el.turnOffCheckbox.checked = false;
      if (el.lockAfterCheckbox) el.lockAfterCheckbox.checked = false;
      clearSelectedPhoto();
      updateTvPill(Boolean(res.tvOnline), res.tvSessionStartedAtMs, res);
      let okText = "Đã gửi! Tin nhắn đang hiện trên tivi.";
      if (!res.tvOnline || tvUsage?.tvScreenOn === false) {
        okText = "Đã lưu! Khi tivi bật, chỉ tin mới nhất hiện lên.";
      } else if (willLock && willTurnOff) {
        okText = "Đã gửi! Hết giờ thông báo TV sẽ tự khóa & tắt.";
      } else if (willLock) {
        okText = "Đã gửi! Hết giờ thông báo TV sẽ tự khóa màn hình.";
      } else if (willTurnOff) {
        okText = "Đã gửi! Hết giờ thông báo TV sẽ tự dừng & tắt.";
      }
      setStatus(okText);
      fetchHistory();
    } catch (err) {
      setStatus(err.message, true);
    } finally {
      el.sendBtn.disabled = false;
    }
  }

  async function handleLockTv(standby = false) {
    if (controlTransport === "telegram") {
      shareTelegramDirect(standby ? "lockstandby" : "lock");
      setLockStatus(standby
        ? "Đã mở chia sẻ lệnh khóa + Standby. Chọn nhóm gia đình và nhấn Gửi."
        : "Đã mở chia sẻ lệnh khóa. Chọn nhóm gia đình và nhấn Gửi.");
      return;
    }
    setLockStatus(standby ? "Đang gửi lệnh khóa & tắt TV..." : "Đang gửi lệnh khóa TV...");
    el.lockTvBtn.disabled = true;
    el.lockStandbyBtn.disabled = true;
    try {
      const res = await apiFetch("/api/tv/lock", {
        method: "POST",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify({ standby })
      });
      updateTvPill(Boolean(res.tvOnline), undefined, res);
      setLockStatus(
        standby
          ? "Đã khóa TV & gửi lệnh Standby. Bật lại vẫn đòi mở khóa."
          : "Đã khóa màn hình TV. Chỉ mở được bằng điện thoại hoặc PIN 4 số."
      );
    } catch (err) {
      setLockStatus(err.message, true);
    } finally {
      el.lockTvBtn.disabled = false;
      el.lockStandbyBtn.disabled = false;
    }
  }

  async function handleUnlockTv() {
    if (controlTransport === "telegram") {
      shareTelegramDirect("unlock");
      setLockStatus("Đã mở chia sẻ lệnh mở khóa. Chọn nhóm gia đình và nhấn Gửi.");
      return;
    }
    setLockStatus("Đang gửi lệnh mở khóa TV...");
    el.unlockTvBtn.disabled = true;
    try {
      const res = await apiFetch("/api/tv/unlock", { method: "POST" });
      updateTvPill(Boolean(res.tvOnline), undefined, res);
      setLockStatus("Đã mở khóa TV! Cả nhà xem lại bình thường.");
    } catch (err) {
      setLockStatus(err.message, true);
    } finally {
      el.unlockTvBtn.disabled = false;
    }
  }

  async function handleStandbyTv() {
    if (controlTransport === "telegram") {
      shareTelegramDirect("off");
      setLockStatus("Đã mở chia sẻ lệnh Standby. Chọn nhóm gia đình và nhấn Gửi.");
      return;
    }
    setLockStatus("Đang gửi lệnh tắt TV (Standby)...");
    el.standbyTvBtn.disabled = true;
    try {
      const res = await apiFetch("/api/tv/standby", { method: "POST" });
      updateTvPill(Boolean(res.tvOnline), undefined, res);
      setLockStatus(
        res.tvCanStandby
          ? "Đã gửi lệnh tắt màn hình TV (Standby)."
          : "Đã gửi lệnh dừng phát & về màn hình chính (bật Trợ năng trên TV để tắt đen màn hình)."
      );
    } catch (err) {
      setLockStatus(err.message, true);
    } finally {
      el.standbyTvBtn.disabled = false;
    }
  }

  async function submitNewPin({ resetToken = "", currentPin = "" } = {}) {
    const pin = (el.tvPinInput.value || "").replace(/\D/g, "").trim();
    if (pin.length !== 4) throw new Error("Mã PIN mới phải gồm đúng 4 chữ số.");
    const confirmPin = window.prompt("Nhập lại PIN mới để xác nhận:");
    if (confirmPin === null) return false;
    if (confirmPin.replace(/\D/g, "").trim() !== pin) throw new Error("Hai lần nhập PIN mới không trùng nhau.");
    const res = await apiFetch("/api/tv/pin", {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({ pin, confirmPin: confirmPin.replace(/\D/g, "").trim(), currentPin, resetToken })
    });
    el.tvPinInput.value = "";
    el.pinFormWrap.classList.add("hidden");
    updateTvPill(Boolean(res.tvOnline), undefined, res);
    setLockStatus("Đã lưu PIN mới và đồng bộ cho TV.");
    return true;
  }

  async function handleSavePin() {
    const pin = (el.tvPinInput.value || "").replace(/\D/g, "").trim();
    if (pin.length !== 4) {
      setLockStatus("Mã PIN phải gồm đúng 4 chữ số.", true);
      return;
    }
    let currentPin = "";
    if (lastTvHasPin) {
      currentPin = window.prompt("Nhập PIN hiện tại để đổi mã:");
      if (currentPin === null) return;
      currentPin = currentPin.replace(/\D/g, "").trim();
      if (currentPin.length !== 4) {
        setLockStatus("PIN hiện tại phải gồm đúng 4 chữ số.", true);
        return;
      }
    }
    el.savePinBtn.disabled = true;
    setLockStatus("Đang xác minh và cập nhật PIN...");
    try {
      await submitNewPin({ currentPin });
    } catch (err) {
      setLockStatus(err.message, true);
    } finally {
      el.savePinBtn.disabled = false;
    }
  }

  async function handlePinRecovery() {
    if (!session?.senderToken) return;
    if (!confirm("Gửi yêu cầu khôi phục PIN đến nhóm Telegram gia đình? Thành viên được phép sẽ duyệt hoặc từ chối.")) return;
    el.pinRecoveryBtn.disabled = true;
    try {
      const request = await apiFetch("/api/tv/pin-reset-request", { method: "POST" });
      setLockStatus(request.status === "APPROVED"
        ? "Yêu cầu đã được duyệt. Đang lấy quyền đặt PIN mới..."
        : "Đã gửi yêu cầu. Hãy duyệt trong nhóm Telegram gia đình; ứng dụng đang chờ phản hồi.");
      const deadline = Date.now() + 10 * 60 * 1000;
      while (Date.now() < deadline) {
        await new Promise(resolve => setTimeout(resolve, 4000));
        const status = await apiFetch("/api/tv/pin-reset-status");
        if (status.status === "APPROVED" && status.resetToken) {
          const pin = window.prompt("Yêu cầu đã được duyệt. Nhập PIN mới gồm 4 chữ số:");
          if (pin === null) return;
          el.tvPinInput.value = pin.replace(/\D/g, "").slice(0, 4);
          await submitNewPin({ resetToken: status.resetToken });
          return;
        }
        if (status.status === "REJECTED") throw new Error("Nhóm gia đình đã từ chối yêu cầu khôi phục PIN.");
        if (status.status === "EXPIRED") throw new Error("Yêu cầu khôi phục PIN đã hết hạn.");
      }
      throw new Error("Hết thời gian chờ duyệt Telegram. Hãy gửi yêu cầu mới nếu cần.");
    } catch (err) {
      setLockStatus(err.message, true);
    } finally {
      el.pinRecoveryBtn.disabled = false;
    }
  }

  function formatStatusLabel(status) {
    if (status === "DISPLAYED") return { label: "Tivi đã hiện", cls: "pill-ok" };
    if (status === "CLOSED_BY_REMOTE") return { label: "Đã tắt bằng điều khiển", cls: "pill-ok" };
    if (status === "SKIPPED") return { label: "Trong lịch sử", cls: "pill-muted" };
    if (status === "SENT") return { label: "Đã chuyển tới TV", cls: "pill-ok" };
    return { label: "Đang chờ TV", cls: "pill-warn" };
  }

  function formatTime(ms) {
    return new Date(ms).toLocaleString("vi-VN", {
      hour: "2-digit",
      minute: "2-digit",
      day: "2-digit",
      month: "2-digit"
    });
  }

  async function dismissOnTv(messageId) {
    if (controlTransport === "telegram") {
      shareTelegramDirect("dismiss");
      setStatus("Đã mở Telegram với lệnh đóng thông báo hiện tại. Chọn nhóm gia đình và nhấn Gửi.");
      return;
    }
    try {
      await apiFetch(`/api/messages/${messageId}/dismiss`, { method: "POST" });
      setStatus("Đã gửi lệnh đóng thông báo trên tivi.");
    } catch (err) {
      setStatus(err.message, true);
    }
  }

  async function deleteMessage(messageId) {
    if (!confirm("Xóa tin nhắn này khỏi danh sách đã gửi?")) return;
    try {
      await apiFetch(`/api/messages/${messageId}`, { method: "DELETE" });
      setStatus("Đã xóa tin nhắn.");
      fetchHistory();
    } catch (err) {
      setStatus(err.message, true);
    }
  }

  async function clearAllMessages() {
    if (!confirm("Xóa toàn bộ tin nhắn đã gửi? (Không thể hoàn tác)")) return;
    el.clearHistoryBtn.disabled = true;
    try {
      await apiFetch("/api/messages", { method: "DELETE" });
      setStatus("Đã xóa toàn bộ tin nhắn đã gửi.");
      fetchHistory();
    } catch (err) {
      setStatus(err.message, true);
    } finally {
      el.clearHistoryBtn.disabled = false;
    }
  }

  async function fetchHistory() {
    if (!session?.senderToken) return;
    if (controlTransport === "telegram") {
      if (el.usageStateText) el.usageStateText.textContent = "Chế độ Telegram Direct không truy vấn lịch sử qua máy chủ. Hãy xem phản hồi trạng thái trong nhóm Telegram gia đình.";
      if (el.historyList) el.historyList.innerHTML = `<p class="helper">Lịch sử Render không khả dụng trong chế độ Telegram Direct.</p>`;
      if (el.usageList) el.usageList.innerHTML = `<p class="helper">Muốn xem lịch sử sử dụng TV, hãy chuyển về chế độ Render.</p>`;
      return;
    }
    const token = session.senderToken;
    fetchUsage();
    try {
      const data = await apiFetch("/api/messages?sinceSeq=0");
      if (session?.senderToken !== token) return;
      applyDeviceName(token, data.deviceName);
      updateTvPill(Boolean(data.tvOnline), data.tvSessionStartedAtMs, data);
      const items = data.messages || [];
      el.clearHistoryBtn.classList.toggle("hidden", items.length === 0);
      if (items.length === 0) {
        el.historyList.innerHTML = `<p class="helper">Chưa có tin nhắn nào.</p>`;
        return;
      }
      el.historyList.innerHTML = "";
      items.slice(0, 20).forEach((msg) => {
        const st = formatStatusLabel(msg.status);
        const card = document.createElement("div");
        card.className = "history-item";

        const meta = document.createElement("div");
        meta.className = "history-meta";
        const time = document.createElement("span");
        const extraNotes = [];
        if (msg.lockTvAfter) extraNotes.push("Khóa TV");
        if (msg.turnOffTvAfter) extraNotes.push("Tắt TV");
        const suffix = extraNotes.length ? ` • ${extraNotes.join(" + ")}` : "";
        time.textContent = `${msg.senderName} • ${formatTime(msg.createdAtMs)} • ${formatDurationLabel(msg.durationSeconds)}${suffix}`;
        const badge = document.createElement("span");
        badge.className = `pill ${st.cls}`;
        badge.textContent = st.label;
        meta.append(time, badge);
        card.appendChild(meta);

        const body = document.createElement("p");
        body.textContent = msg.text;
        card.appendChild(body);

        if (msg.imageUrl) {
          const img = document.createElement("img");
          img.src = msg.imageUrl;
          img.alt = "Ảnh đã gửi";
          img.loading = "lazy";
          card.appendChild(img);
        }

        const actions = document.createElement("div");
        actions.className = "history-actions";

        const dismissBtn = document.createElement("button");
        dismissBtn.type = "button";
        dismissBtn.className = "btn-link";
        dismissBtn.textContent = "Đóng trên TV";
        dismissBtn.onclick = () => dismissOnTv(msg.id);

        const deleteBtn = document.createElement("button");
        deleteBtn.type = "button";
        deleteBtn.className = "btn-link danger";
        deleteBtn.textContent = "Xóa";
        deleteBtn.onclick = () => deleteMessage(msg.id);

        actions.append(dismissBtn, deleteBtn);
        card.appendChild(actions);

        el.historyList.appendChild(card);
      });
    } catch (err) {
      if (err.message.includes("Chưa xác thực")) {
        saveSession(null);
        renderView();
      } else {
        updateTvPill(false, null);
      }
    }
  }

  function showTab(name) {
    const targetPanel = document.querySelector(`[data-panel="${name}"]`);
    if (!targetPanel) return;
    document.querySelectorAll(".tabbar [data-tab]").forEach((btn) => {
      const active = btn.getAttribute("data-tab") === name;
      btn.classList.toggle("active", active);
      if (active) btn.setAttribute("aria-current", "page");
      else btn.removeAttribute("aria-current");
    });
    document.querySelectorAll(".tab-panel[data-panel]").forEach((panel) => {
      const active = panel === targetPanel;
      panel.classList.toggle("active", active);
      panel.setAttribute("aria-hidden", active ? "false" : "true");
    });
    if (name === "settings") refreshOtherDeviceNames();
    window.scrollTo({ top: 0, behavior: "auto" });
  }

  // Tab navigation: delegate clicks from the fixed bottom bar so taps
  // on the icon, label, or button surface all switch the requested panel.
  const tabbar = document.querySelector(".tabbar");
  tabbar?.addEventListener("click", (event) => {
    const target = event.target instanceof Element ? event.target.closest("[data-tab]") : null;
    if (!target || !tabbar.contains(target)) return;
    event.preventDefault();
    const name = target.getAttribute("data-tab");
    if (name) showTab(name);
  });
  el.pairSubmitBtn.addEventListener("click", handlePair);
  el.headerSubtitle.addEventListener("click", () => showTab("settings"));
  [el.importantCheckbox, el.turnOffCheckbox, el.lockAfterCheckbox].forEach((box) =>
    box.addEventListener("change", renderOptionsSummary));
  el.unpairBtn.addEventListener("click", () => {
    if (session) removePairedDevice(session)
  });
  el.addDeviceBtn?.addEventListener("click", () => {
    isAddingDevice = true;
    el.pairCodeInput.value = "";
    showError(el.pairError, "");
    renderView();
    el.pairCodeInput.focus();
  });
  el.cancelPairBtn?.addEventListener("click", () => {
    isAddingDevice = false;
    showError(el.pairError, "");
    renderView();
  });
  el.cameraInput.addEventListener("change", (e) => handlePickedFile(e.target.files?.[0]));
  el.galleryInput.addEventListener("change", (e) => handlePickedFile(e.target.files?.[0]));
  el.removePhotoBtn.addEventListener("click", clearSelectedPhoto);
  el.sendBtn.addEventListener("click", handleSend);
  document.getElementById("direct-status-btn")?.addEventListener("click", () => shareTelegramDirect("status"));
  document.getElementById("direct-history-btn")?.addEventListener("click", () => {
    shareTelegramDirect("history");
    setLockStatus("Đã mở Telegram với lệnh lấy lịch sử TV. Chọn nhóm gia đình và nhấn Gửi.");
  });
  document.getElementById("direct-dismiss-btn")?.addEventListener("click", () => {
    shareTelegramDirect("dismiss");
    setLockStatus("Đã mở Telegram với lệnh đóng thông báo. Chọn nhóm gia đình và nhấn Gửi.");
  });
  document.getElementById("render-pair-mode-btn")?.addEventListener("click", () => setControlTransport("render"));
  el.directPairBtn?.addEventListener("click", handleDirectPair);
  document.getElementById("transport-render-btn")?.addEventListener("click", () => setControlTransport("render"));
  document.getElementById("transport-telegram-btn")?.addEventListener("click", () => setControlTransport("telegram"));
  el.lockTvBtn?.addEventListener("click", () => handleLockTv(false));
  el.lockStandbyBtn?.addEventListener("click", () => handleLockTv(true));
  el.unlockTvBtn?.addEventListener("click", handleUnlockTv);
  el.standbyTvBtn?.addEventListener("click", handleStandbyTv);
  el.togglePinFormBtn?.addEventListener("click", () => {
    const willOpen = el.pinFormWrap.classList.contains("hidden");
    el.pinFormWrap.classList.toggle("hidden", !willOpen);
    if (willOpen) el.tvPinInput.focus();
  });
  el.savePinBtn?.addEventListener("click", handleSavePin);
  el.pinRecoveryBtn?.addEventListener("click", handlePinRecovery);
  el.tvPinInput?.addEventListener("input", () => {
    el.tvPinInput.value = el.tvPinInput.value.replace(/\D/g, "").slice(0, 4);
  });
  el.updateTvBtn.addEventListener("click", handleUpdateTv);
  el.saveTvNameBtn?.addEventListener("click", handleSaveTvName);
  el.tvNameInput?.addEventListener("keydown", (event) => {
    if (event.key === "Enter") { event.preventDefault(); handleSaveTvName(); }
  });
  el.refreshUsageBtn.addEventListener("click", fetchHistory);
  document.querySelectorAll("[data-history-filter]").forEach((btn) => {
    btn.addEventListener("click", () => showHistoryFilter(btn.getAttribute("data-history-filter")));
  });
  el.refreshHistoryBtn.addEventListener("click", fetchHistory);
  el.clearHistoryBtn.addEventListener("click", clearAllMessages);
  document.querySelectorAll("[data-quick]").forEach((btn) => {
    btn.addEventListener("click", () => {
      el.messageInput.value = btn.getAttribute("data-quick") || "";
      el.messageInput.focus();
    });
  });
  document.querySelectorAll("[data-duration]").forEach((btn) => {
    btn.addEventListener("click", () => {
      setDuration(Number(btn.getAttribute("data-duration") || 30));
    });
  });
  document.querySelectorAll("[data-sender]").forEach((btn) => {
    btn.addEventListener("click", () => {
      const choice = btn.getAttribute("data-sender") || "Bố mẹ";
      applySenderChoice(choice);
      if (choice === "__custom__") el.customSenderInput.focus();
    });
  });
  el.customSenderInput.addEventListener("input", () => {
    localStorage.setItem(SENDER_CUSTOM_KEY, el.customSenderInput.value.trim());
  });
  setDuration(selectedDuration);
  applySenderChoice(selectedSenderChoice);

  // Pre-fill 6-digit PIN if opened from QR link (?code=123456)
  const params = new URLSearchParams(window.location.search);
  const codeFromQr = params.get("code");
  if (codeFromQr && /^\d{6}$/.test(codeFromQr)) {
    el.pairCodeInput.value = codeFromQr;
  }

  if ("serviceWorker" in navigator) {
    navigator.serviceWorker.register("./sw.js").catch(() => {});
  }

  document.addEventListener("visibilitychange", () => {
    if (!document.hidden && session?.senderToken) {
      renderTvSessionBanner();
      fetchHistory();
    }
  });

  renderView();
})();
