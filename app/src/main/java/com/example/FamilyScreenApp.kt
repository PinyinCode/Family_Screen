package com.example

import android.app.Application
import android.media.AudioManager
import android.view.KeyEvent
import android.os.SystemClock
import coil.ImageLoader
import com.example.data.local.AppDatabase
import com.example.data.local.DiagnosticLogBuffer
import com.example.data.local.SettingsStore
import com.example.data.remote.WebSocketManager
import com.example.localserver.LocalHttpServer
import com.example.localserver.LocalSenderStore
import com.example.localserver.LocalServerStatus
import com.example.overlay.OverlayManager
import com.example.overlay.TvLockOverlay
import com.example.service.TvPowerAccessibilityService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

private const val MAX_STORED_MESSAGES = 200

class FamilyScreenApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var logger: DiagnosticLogBuffer
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var settingsStore: SettingsStore
        private set
    lateinit var telegramDirectSecretStore: com.example.telegramdirect.TelegramDirectSecretStore
        private set
    lateinit var telegramDirectClient: com.example.telegramdirect.TelegramDirectClient
        private set
    lateinit var telegramGatewayPoller: com.example.telegramdirect.TelegramGatewayPoller
        private set
    lateinit var telegramGatewayCoordinator: com.example.telegramdirect.TelegramGatewayCoordinator
        private set
    lateinit var imageLoader: ImageLoader
        private set
    lateinit var webSocketManager: WebSocketManager
        private set
    lateinit var overlayManager: OverlayManager
        private set
    lateinit var tvLockOverlay: TvLockOverlay
        private set

    lateinit var cloudClient: com.example.data.remote.CloudPairingClient
        private set

    lateinit var updateManager: com.example.service.UpdateManager
        private set

    lateinit var messageGate: com.example.service.PendingMessageGate
        private set

    lateinit var localSenderStore: LocalSenderStore
        private set

    lateinit var localHttpServer: LocalHttpServer
        private set

    private val _localServerStatus = MutableStateFlow(LocalServerStatus())
    val localServerStatus: StateFlow<LocalServerStatus> = _localServerStatus.asStateFlow()

    @Volatile
    var bootAutoHideConsumed: Boolean = false

    @Volatile
    var pendingWakeAutoHide: Boolean = false

    @Volatile
    var isTvLockedCached: Boolean = false

    @Volatile
    private var lastExecutedStandbyAtMs: Long = 0L

    @Volatile
    private var pendingDirectStandbyUntilMs: Long = 0L

    @Volatile
    private var pendingDirectStandbyChatId: Long = 0L

    @Volatile
    private var pendingDirectStandbySenderId: Long = 0L

    @Volatile private var pendingPinResetCode: String = ""
    @Volatile private var pendingPinResetExpiresAtMs: Long = 0L
    @Volatile private var pendingPinResetDecision: kotlinx.coroutines.CompletableDeferred<Boolean>? = null

    override fun onCreate() {
        super.onCreate()
        logger = DiagnosticLogBuffer()
        com.example.service.WatchSessionTracker.init(this)
        database = AppDatabase.getInstance(this)
        settingsStore = SettingsStore(this)
        telegramDirectSecretStore = com.example.telegramdirect.TelegramDirectSecretStore(this)
        telegramDirectClient = com.example.telegramdirect.TelegramDirectClient(this, this, appScope)
        telegramGatewayPoller = com.example.telegramdirect.TelegramGatewayPoller(this, this, appScope)
        telegramGatewayCoordinator = com.example.telegramdirect.TelegramGatewayCoordinator(this, this, appScope)
        cloudClient = com.example.data.remote.CloudPairingClient()
        imageLoader = ImageLoader.Builder(this)
            .crossfade(true)
            .build()
        webSocketManager = WebSocketManager(
            scope = appScope,
            logger = logger,
            sinceSeqProvider = { settingsStore.getSnapshot().lastAckedSeq },
            canStandbyProvider = { TvPowerAccessibilityService.isConnected() }
        )
        tvLockOverlay = TvLockOverlay(
            context = this,
            scope = appScope,
            logger = logger,
            settingsProvider = { settingsStore.getSnapshot() },
            verifyRecoveryCode = { code -> settingsStore.verifyRecoveryCode(code) },
            onOnlinePinReset = { pin -> resetPinViaTelegram(pin) },
            onOnlinePinResetApproval = { requestPinResetApproval() },
            onOnlinePinResetCancelled = { notifyPinResetApprovalCancelled() },
            onPinRecovered = { code, pin ->
                if (settingsStore.consumeRecoveryCode(code)) updatePinFromTv(pin, syncToCloud = false)
                else logger.warn("FS_LOCK", "Mã khôi phục đã hết hiệu lực trước khi lưu PIN mới.")
            },
            onUnlockedByPin = {
                // PIN verification and the unlock state are local. Never wait for Render
                // before removing the lock; cloud sync is best-effort and retried by the
                // normal state-sync loop when connectivity returns.
                appScope.launch {
                    val unlockEventId = System.currentTimeMillis()
                    settingsStore.queuePinUnlockNotification(unlockEventId)
                    unlockTv(version = unlockEventId, syncToCloud = false)
                    runCatching { reportPendingPinUnlockNotification() }
                    // When operating without Render, send the same PIN-unlock event
                    // through the TV's authenticated Telegram Direct session.
                    val current = settingsStore.getSnapshot()
                    if (current.connectionMode != com.example.data.model.ConnectionMode.CLOUD_REMOTE) {
                        runCatching {
                            telegramDirectClient.notifyConfiguredGroup(
                                "TV ${current.deviceName}: Đã mở khóa bằng PIN trực tiếp trên TV."
                            )
                        }.onFailure {
                            logger.warn("FS_TG_DIRECT", "Chưa gửi được xác nhận mở khóa PIN qua Telegram: ${it.message}")
                        }
                    }
                    runCatching { pushTvStateToCloud() }
                        .onFailure { logger.warn("FS_LOCK", "Đã mở khóa cục bộ; sẽ đồng bộ lại khi có mạng: ${it.message}") }
                }
            }
        )
        overlayManager = OverlayManager(
            context = this,
            scope = appScope,
            logger = logger,
            imageLoader = imageLoader,
            onMessageDisplayed = { msg ->
                appScope.launch {
                    database.messageDao().markDisplayed(msg.id, System.currentTimeMillis())
                    if (!msg.isLocalTest && !msg.id.startsWith("tg-direct-")) {
                        webSocketManager.sendAck(msg.id, "DISPLAYED")
                        val s = settingsStore.getSnapshot()
                        cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "DISPLAYED")
                    }
                }
            },
            onClosedByRemote = { msg ->
                appScope.launch {
                    val s = settingsStore.getSnapshot()
                    if (msg.id.startsWith("tg-direct-")) {
                        // A Telegram Direct message was delivered through the TV's MTProto
                        // session, so its remote-dismissal acknowledgement must also go
                        // straight to the configured Telegram group, regardless of Render mode.
                        telegramDirectClient.notifyConfiguredGroup(
                            "📺 TV ${s.deviceName} (${s.deviceId}): Người dùng đã nhấn OK/Back trên điều khiển để ẩn tin nhắn."
                        )
                    } else {
                        cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "CLOSED_BY_REMOTE")
                    }
                }
            },
            onLockRequestedAfterCountdown = { standbyAfter ->
                appScope.launch {
                    lockTv(
                        message = null,
                        standby = standbyAfter,
                        version = System.currentTimeMillis(),
                        syncToCloud = true
                    )
                }
            },
            onStandbyRequestedAfterCountdown = {
                standbyTv()
            },
            onReplyRequested = { msg ->
                runCatching { startActivity(com.example.reply.ReplyActivity.intent(this, msg.body)) }
                    .onFailure {
                        logger.warn("FS_REPLY", "Không mở được màn hình trả lời: ${it.message}")
                        overlayManager.onReplyScreenClosed()
                    }
            }
        )
        updateManager = com.example.service.UpdateManager(this, appScope, logger)
        messageGate = com.example.service.PendingMessageGate(
            scope = appScope,
            isScreenOn = { com.example.service.WatchSessionTracker.isScreenOn() },
            onSkipped = { msg ->
                logger.info("FS_OVERLAY", "Chỉ hiện tin mới nhất, tin ${msg.id} nằm trong lịch sử")
                if (!msg.id.startsWith("tg-direct-")) {
                    appScope.launch {
                        val s = settingsStore.getSnapshot()
                        cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "SKIPPED")
                    }
                }
            }
        )
        localSenderStore = LocalSenderStore(this)
        // Rolling storage cleanup: keep only recent app message history and uploaded media.
        appScope.launch {
            runCatching { database.messageDao().pruneToLatest(MAX_STORED_MESSAGES) }
                .onFailure { logger.warn("FS_STORAGE", "Chưa dọn được lịch sử tin nhắn cũ: ${it.message}") }
            runCatching { localSenderStore.cleanupOldMedia() }
                .onFailure { logger.warn("FS_STORAGE", "Chưa dọn được ảnh tạm cũ: ${it.message}") }
        }
        localHttpServer = LocalHttpServer(
            context = this,
            settingsStore = settingsStore,
            senderStore = localSenderStore,
            logger = logger,
            getRecentMessages = { database.messageDao().getRecentMessages().map { it.toDomain() } },
            onMessageReceived = { msg ->
                database.messageDao().insertIgnore(com.example.data.local.MessageEntity.fromDomain(msg))
                database.messageDao().pruneToLatest(MAX_STORED_MESSAGES)
                val settings = settingsStore.getSnapshot()
                val effectiveDuration = (msg.durationSeconds ?: settings.overlayDurationSeconds).coerceIn(5, 3600)
                messageGate.submit(msg) {
                    overlayManager.enqueue(
                        message = msg,
                        options = com.example.overlay.OverlayDisplayOptions(
                            durationSeconds = effectiveDuration,
                            position = settings.overlayPosition,
                            allowFocusForImportant = false,
                            turnOffTvAfter = msg.turnOffTvAfter,
                            lockTvAfter = msg.lockTvAfter
                        )
                    )
                }
            },
            onDismissRequested = { messageId ->
                overlayManager.dismissCurrent(messageId)
            },
            onDeleteMessage = { id ->
                val existing = database.messageDao().getById(id)
                database.messageDao().deleteById(id)
                val img = existing?.imageUrl
                if (img != null && img.startsWith("file://")) {
                    val mediaId = img.substringAfterLast('/').substringBeforeLast('.')
                    localSenderStore.deleteMediaById(mediaId)
                }
            },
            onClearAllMessages = {
                database.messageDao().clearAll()
            },
            onLockTvRequested = { msg, standby ->
                lockTv(message = msg, standby = standby, version = System.currentTimeMillis(), syncToCloud = false)
            },
            onUnlockTvRequested = {
                unlockTv(version = System.currentTimeMillis(), syncToCloud = false)
            },
            onStandbyTvRequested = {
                standbyTv()
            },
            onUpdateRequested = {
                appScope.launch { updateManager.checkAndInstall(settingsStore.getSnapshot().tvLocked) }
            },
            onPinUpdatedLocally = {
                appScope.launch {
                    settingsStore.setLockPinSyncPending(true)
                    settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
                    tvLockOverlay.refreshContent()
                    val current = settingsStore.getSnapshot()
                    if (current.connectionMode == com.example.data.model.ConnectionMode.CLOUD_REMOTE) {
                        runCatching { pushTvStateToCloud(current) }
                            .onFailure { logger.warn("FS_LOCK", "PIN đã lưu trên TV; Render sẽ được đồng bộ lại khi có mạng: ${it.message}") }
                    }
                }
            },
            onPinChangeRequested = { requestId, finish ->
                appScope.launch {
                    val current = settingsStore.getSnapshot()
                    if (!com.example.service.WatchSessionTracker.isScreenOn() ||
                        !com.example.service.PermissionHelper.canDrawOverlays(this@FamilyScreenApp)
                    ) {
                        finish("UNAVAILABLE")
                    } else {
                        tvLockOverlay.showDirectPinRequest(false) { pin, result ->
                            appScope.launch {
                                val finalStatus = if (result == "SUCCESS") {
                                    runCatching { updatePinFromTv(pin.orEmpty()) }
                                        .fold(
                                            onSuccess = { "COMPLETED" },
                                            onFailure = {
                                                logger.warn("FS_LOCK", "Không lưu được PIN từ yêu cầu Wi-Fi: ${it.message}")
                                                "FAILED"
                                            }
                                        )
                                } else result
                                logger.info("FS_LOCK", "Yêu cầu đổi PIN Wi-Fi " + requestId + ": " + finalStatus + " (" + current.deviceName + ")")
                                finish(finalStatus)
                            }
                        }
                    }
                }
            },
            remoteConfig = com.example.localserver.RemoteTvConfig(this),
            onStatusChanged = { status ->
                _localServerStatus.value = status
            }
        )
        appScope.launch {
            val initial = settingsStore.getSnapshot()
            isTvLockedCached = initial.tvLocked
            if (initial.hasLockPin) {
                settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
            }
        }
        appScope.launch {
            while (true) {
                kotlinx.coroutines.delay(60_000L)
                val current = settingsStore.getSnapshot()
                if (current.connectionMode == com.example.data.model.ConnectionMode.CLOUD_REMOTE &&
                    current.serverUrl.isNotBlank() && current.deviceToken.isNotBlank()
                ) {
                    if (settingsStore.isLockPinSyncPending()) {
                        runCatching { pushTvStateToCloud(current) }
                            .onFailure { logger.warn("FS_LOCK", "PIN đã đổi cục bộ; đang chờ mạng để đồng bộ lên Render: ${it.message}") }
                    }
                    if (settingsStore.isDeviceNameSyncPending()) {
                        cloudClient.updateDeviceName(current.serverUrl, current.deviceToken, current.deviceName)
                            .onSuccess { settingsStore.setDeviceNameSyncPending(false) }
                            .onFailure { logger.warn("FS_TG_DIRECT", "Đang chờ mạng để đồng bộ tên TV lên Render: ${it.message}") }
                    }
                }
            }
        }
        logger.info("FS_APP", "Khởi tạo Family Screen TV Receiver (Wi-Fi nội bộ + Cloud tùy chọn, không GMS/FCM)")
    }

    /**
     * Executes one authenticated Telegram Direct text command locally.
     * The caller must pass sender/chat metadata from the MTProto update, never from message text.
     * No Render request is made from this path.
     */
    suspend fun handleTelegramDirectCommand(
        text: String,
        chatId: Long,
        senderUserId: Long,
        telegramMessageId: Long,
        messageDateSeconds: Long,
        isForwarded: Boolean = false,
        isEdited: Boolean = false
    ): String {
        val settings = settingsStore.getSnapshot()
        val allowedGroupId = settings.telegramDirectGroupId.toLongOrNull()
            ?: return "Telegram Direct chưa được cấu hình Group ID trên TV."
        val allowedUsers = settings.telegramDirectAllowedUserIds
            .split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .toSet()
        val parsed = com.example.telegramdirect.TelegramDirectCommandParser.parse(
            text = text,
            chatId = chatId,
            senderUserId = senderUserId,
            targetDeviceId = settings.deviceId,
            targetDeviceName = settings.deviceName,
            telegramMessageId = telegramMessageId,
            messageDateSeconds = messageDateSeconds,
            nowSeconds = System.currentTimeMillis() / 1000L,
            allowedGroupId = allowedGroupId,
            allowedSenderIds = allowedUsers,
            isForwarded = isForwarded,
            isEdited = isEdited
        )
        if (parsed !is com.example.telegramdirect.TelegramDirectCommandParser.Result.Accepted) {
            val reason = (parsed as? com.example.telegramdirect.TelegramDirectCommandParser.Result.Rejected)?.reason
            logger.warn("FS_TG_DIRECT", "Bỏ qua lệnh Telegram không hợp lệ: $reason")
            return "Lệnh không hợp lệ hoặc không được cấp quyền."
        }
        if (!settingsStore.rememberTelegramDirectReplayKey(parsed.replayKey)) {
            logger.warn("FS_TG_DIRECT", "Từ chối lệnh Telegram đã xử lý: ${parsed.replayKey}")
            return "Lệnh này đã được xử lý trước đó."
        }

        val command = parsed.command
        return when (command.action) {
            com.example.telegramdirect.TelegramDirectCommandParser.Action.APPROVE_PIN_RESET,
            com.example.telegramdirect.TelegramDirectCommandParser.Action.REJECT_PIN_RESET -> {
                val suppliedCode = command.message.orEmpty()
                val valid = pendingPinResetCode.isNotBlank() &&
                    suppliedCode == pendingPinResetCode &&
                    System.currentTimeMillis() <= pendingPinResetExpiresAtMs
                if (!valid) {
                    "Yêu cầu khôi phục PIN không còn hiệu lực hoặc mã xác nhận không đúng."
                } else {
                    val approved = command.action == com.example.telegramdirect.TelegramDirectCommandParser.Action.APPROVE_PIN_RESET
                    pendingPinResetDecision?.complete(approved)
                    if (approved) "Đã duyệt khôi phục PIN cho TV ${settings.deviceName}. TV sẽ tiếp tục quy trình đặt PIN mới."
                    else "Đã từ chối yêu cầu khôi phục PIN cho TV ${settings.deviceName}."
                }
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.RENAME -> {
                val newName = command.message?.trim().orEmpty()
                if (newName.isBlank() || newName.length > 60) return "Tên TV phải có từ 1 đến 60 ký tự."
                settingsStore.updateDeviceName(newName)
                // Telegram Direct must remain independent of Render. Do not enqueue
                // a cloud-name sync from this command path.
                settingsStore.setDeviceNameSyncPending(false)
                logger.info("FS_TG_DIRECT", "Đã đổi tên TV cục bộ thành $newName qua Telegram Direct.")
                "Đã đổi tên TV thành '$newName' trực tiếp trên TV."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.UPDATE -> {
                val current = settingsStore.getSnapshot()
                updateManager.checkAndInstall(current.tvLocked)
                "Đã nhận yêu cầu cập nhật trực tiếp. Trạng thái cập nhật hiện tại: ${com.example.service.UpdateManager.status.ifBlank { "đang khởi động" }}"
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.SET_PIN,
            com.example.telegramdirect.TelegramDirectCommandParser.Action.RESET_PIN -> {
                val recovery = command.action == com.example.telegramdirect.TelegramDirectCommandParser.Action.RESET_PIN
                val current = settingsStore.getSnapshot()
                if (!com.example.service.WatchSessionTracker.isScreenOn()) {
                    return "🔐 PIN DIRECT TV ${current.deviceName} (${current.deviceId}): TV đang tắt màn hình/Standby; chưa thực hiện yêu cầu."
                }
                if (!com.example.service.PermissionHelper.canDrawOverlays(this)) {
                    return "🔐 PIN DIRECT TV ${current.deviceName} (${current.deviceId}): TV chưa cấp quyền hiển thị hộp thoại; chưa thực hiện yêu cầu."
                }
                tvLockOverlay.showDirectPinRequest(recovery) { pin, result ->
                    appScope.launch {
                        val outcome = when (result) {
                            "SUCCESS" -> {
                                val value = pin.orEmpty()
                                runCatching {
                                    // Keep Direct PIN changes on the same local-first sync path as TV PIN changes.
                                    updatePinFromTv(value, syncToCloud = false)
                                }.fold(
                                    onSuccess = { "Đã ${if (recovery) "khôi phục" else "đổi"} PIN thành công trên TV." },
                                    onFailure = { "Không lưu được PIN trên TV: ${it.message}" }
                                )
                            }
                            "EXPIRED" -> "Yêu cầu PIN đã hết hạn sau 5 phút."
                            "REPLACED" -> "Yêu cầu PIN cũ đã bị thay thế bởi yêu cầu mới."
                            else -> "Yêu cầu PIN đã bị hủy trên TV."
                        }
                        telegramDirectClient.notifyConfiguredGroup(
                            "🔐 PIN DIRECT TV ${current.deviceName} (${current.deviceId}): $outcome"
                        )
                    }
                }
                "Đã gửi yêu cầu đến TV. Hãy nhập và xác nhận PIN ngay trên màn hình TV trong 5 phút."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.HISTORY -> {
                val dateFormat = java.text.SimpleDateFormat("dd/MM HH:mm", java.util.Locale("vi", "VN"))
                val sessions = com.example.service.WatchSessionTracker.getUsageSessions().takeLast(6).asReversed()
                val sessionText = if (sessions.isEmpty()) {
                    "Chưa có lịch sử bật/tắt TV."
                } else {
                    sessions.mapIndexed { index, session ->
                        val endAt = session.offAtMs ?: System.currentTimeMillis()
                        val duration = com.example.service.WatchSessionTracker.formatDurationVi(
                            (endAt - session.onAtMs).coerceAtLeast(0L)
                        )
                        "${index + 1}. ${dateFormat.format(java.util.Date(session.onAtMs))} · ${if (session.offAtMs == null) "đang bật" else "đã tắt"} · $duration"
                    }.joinToString("\n")
                }
                val messages = database.messageDao().getRecentMessages().take(6)
                val messageText = if (messages.isEmpty()) {
                    "Chưa có tin nhắn lưu trên TV."
                } else {
                    messages.joinToString("\n") { message ->
                        val body = message.body.replace("\\s+".toRegex(), " ").take(90)
                        val media = if (message.imageUrl != null) " [có ảnh]" else ""
                        "• ${dateFormat.format(java.util.Date(message.createdAtMs))} ${message.senderName}: $body$media"
                    }
                }
                "📺 LỊCH SỬ TV ${settings.deviceName} (${settings.deviceId})\n\nBẬT/TẮT GẦN ĐÂY\n$sessionText\n\nTIN NHẮN GẦN ĐÂY\n$messageText"
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.STATUS -> {
                val current = settingsStore.getSnapshot()
                val sessions = com.example.service.WatchSessionTracker.getUsageSessions()
                val lastSession = sessions.lastOrNull()
                val screenOn = lastSession?.offAtMs == null && lastSession != null
                val lastActivity = lastSession?.let { session ->
                    val endAt = session.offAtMs ?: System.currentTimeMillis()
                    val dateTime = java.text.SimpleDateFormat(
                        "dd/MM/yyyy HH:mm:ss", java.util.Locale("vi", "VN")
                    ).format(java.util.Date(session.onAtMs))
                    val duration = com.example.service.WatchSessionTracker.formatDurationVi(
                        (endAt - session.onAtMs).coerceAtLeast(0L)
                    )
                    "$dateTime · thời lượng $duration"
                } ?: "Chưa có dữ liệu bật/tắt TV"
                "TV: ${current.deviceName} (${current.deviceId})\n" +
                    "Màn hình: ${if (screenOn) "ĐANG BẬT" else "ĐANG TẮT / STANDBY"}\n" +
                    "Ứng dụng: ${if (screenOn) "Đang hoạt động" else "Không ghi nhận phiên xem đang mở"}\n" +
                    "Khóa: ${if (current.tvLocked) "ĐANG KHÓA" else "ĐANG MỞ"}\n" +
                    "PIN cục bộ: ${if (current.hasLockPin) "Đã cài" else "Chưa cài"}\n" +
                    "Hoạt động gần nhất: $lastActivity"
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.MESSAGE -> {
                val body = command.message ?: return "Tin nhắn trống."
                val now = System.currentTimeMillis()
                val message = com.example.data.model.FamilyMessage(
                    id = "tg-direct-${command.chatId}-${command.telegramMessageId}",
                    senderName = "Telegram • ${command.senderUserId}",
                    body = body,
                    createdAtMs = now
                )
                database.messageDao().insertIgnore(
                    com.example.data.local.MessageEntity.fromDomain(message)
                )
                database.messageDao().pruneToLatest(MAX_STORED_MESSAGES)
                val current = settingsStore.getSnapshot()
                // Reuse the normal gate/overlay behavior. Its acknowledgement callback
                // explicitly excludes tg-direct messages, so this path never calls Render.
                messageGate.submit(message) {
                    overlayManager.enqueue(
                        message = message,
                        options = com.example.overlay.OverlayDisplayOptions(
                            durationSeconds = current.overlayDurationSeconds,
                            position = current.overlayPosition,
                            allowFocusForImportant = false,
                            turnOffTvAfter = false,
                            lockTvAfter = false
                        )
                    )
                }
                logger.info("FS_TG_DIRECT", "Đã nhận tin nhắn trực tiếp từ Telegram user ${command.senderUserId}")
                "Đã gửi tin nhắn đến TV."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.LOCK_STANDBY -> {
                lockTv(standby = true, version = System.currentTimeMillis(), syncToCloud = false)
                val current = settingsStore.getSnapshot()
                if (current.tvLocked) "Đã khóa TV và gửi lệnh Standby bằng Telegram Direct."
                else "Không thể khóa: hãy cài PIN cục bộ trên TV trước."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.LOCK -> {
                lockTv(version = System.currentTimeMillis(), syncToCloud = false)
                val locked = settingsStore.getSnapshot().tvLocked
                if (locked) "Đã khóa TV bằng Telegram Direct." else "Không thể khóa: hãy cài PIN cục bộ trên TV trước."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.UNLOCK -> {
                unlockTv(version = System.currentTimeMillis(), syncToCloud = false)
                "Đã mở khóa TV bằng Telegram Direct."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.DISMISS -> {
                overlayManager.dismissCurrent()
                "Đã đóng thông báo hiện tại."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.STANDBY -> {
                pendingDirectStandbyChatId = command.chatId
                pendingDirectStandbySenderId = command.senderUserId
                pendingDirectStandbyUntilMs = System.currentTimeMillis() + 30_000L
                "TV ${settings.deviceName} sắp tắt màn hình. Gửi ' ${settings.deviceName} xác nhận tắt TV ' trong 30 giây để xác nhận."
            }
            com.example.telegramdirect.TelegramDirectCommandParser.Action.CONFIRM_STANDBY -> {
                val confirmed = System.currentTimeMillis() <= pendingDirectStandbyUntilMs &&
                    command.chatId == pendingDirectStandbyChatId &&
                    command.senderUserId == pendingDirectStandbySenderId
                pendingDirectStandbyUntilMs = 0L
                pendingDirectStandbyChatId = 0L
                pendingDirectStandbySenderId = 0L
                if (!confirmed) {
                    "Không có yêu cầu tắt TV đang chờ xác nhận hoặc yêu cầu đã hết hạn. Hãy gửi lệnh 'tắt TV' trước."
                } else {
                    sleepTvDisplay()
                    "Đã xác nhận. TV đang chuyển sang Standby; nếu firmware không hỗ trợ, màn hình sẽ chuyển đen và vẫn giữ trạng thái khóa."
                }
            }
        }
    }

    suspend fun lockTv(
        message: String? = null,
        standby: Boolean = false,
        version: Long = System.currentTimeMillis(),
        syncToCloud: Boolean = true
    ) {
        val prev = settingsStore.getSnapshot()
        if (version < prev.tvLockVersion) return
        // A locked TV must always have an offline recovery path. Do not enter a
        // globally key-blocking state until a parent PIN is stored on this device.
        if (!prev.hasLockPin) {
            logger.warn("FS_LOCK", "Từ chối khóa TV: chưa cài PIN mở khóa cục bộ. Hãy đặt PIN trong Cài đặt trước.")
            return
        }
        val updated = settingsStore.setTvLocked(locked = true, message = message, version = version)
        isTvLockedCached = true
        overlayManager.clearAll()
        // Keep the currently viewed app in the foreground. Pause its media session
        // before covering it with the local child-lock overlay; never navigate Home.
        runCatching {
            val audio = getSystemService(AUDIO_SERVICE) as AudioManager
            val downTime = SystemClock.uptimeMillis()
            audio.dispatchMediaKeyEvent(KeyEvent(downTime, downTime, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
            audio.dispatchMediaKeyEvent(KeyEvent(downTime, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PAUSE, 0))
        }.onFailure { logger.warn("FS_LOCK", "Không gửi được lệnh tạm dừng media: ${it.message}") }
        tvLockOverlay.show(updated.tvLockMessage)
        if (standby) {
            val triedA11y = TvPowerAccessibilityService.sleepOnlyIfConnected(delayMs = 450L) { hardwareSlept ->
                if (!hardwareSlept) {
                    logger.info("FS_LOCK", "Kích hoạt màn đen Standby dự phòng (vẫn giữ khóa trẻ em)")
                    tvLockOverlay.enterBlackout()
                }
            }
            logger.info(
                "FS_LOCK",
                if (triedA11y) "Đã khóa TV và gửi lệnh tắt màn hình (tự chuyển màn đen nếu firmware chặn)"
                else "Đã khóa TV và bật màn đen dự phòng (chưa bật quyền Trợ năng)"
            )
        }
        if (syncToCloud) {
            pushTvStateToCloud(updated)
        }
    }

    suspend fun unlockTv(
        version: Long = System.currentTimeMillis(),
        syncToCloud: Boolean = true
    ) {
        val prev = settingsStore.getSnapshot()
        if (version < prev.tvLockVersion) return
        val updated = settingsStore.setTvLocked(locked = false, message = null, version = version)
        isTvLockedCached = false
        tvLockOverlay.hide()
        if (syncToCloud) {
            pushTvStateToCloud(updated)
        }
    }

    fun standbyTv(requestedAtMs: Long = 0L) {
        if (requestedAtMs > 0L && requestedAtMs <= lastExecutedStandbyAtMs) return
        if (requestedAtMs > 0L) lastExecutedStandbyAtMs = requestedAtMs
        val usedA11y = TvPowerAccessibilityService.stopTvOrGoHome(this) { hardwareSlept ->
            if (!hardwareSlept) {
                logger.info("FS_LOCK", "Bật màn đen Standby dự phòng do firmware không tắt đèn nền")
                tvLockOverlay.showStandbyBlackoutOnly()
            }
        }
        logger.info(
            "FS_LOCK",
            if (usedA11y) "Đã gửi lệnh tắt TV (Standby) từ xa — sẽ chuyển màn đen nếu TV vẫn sáng"
            else "Chưa bật Trợ năng — đã đưa về màn hình chính và bật màn đen Standby dự phòng"
        )
    }

    /**
     * Requests Android TV screen standby without navigating away from the current app.
     * If the device/firmware blocks the system action, retain the lock and use blackout.
     */
    fun sleepTvDisplay() {
        val requested = TvPowerAccessibilityService.sleepOnlyIfConnected(delayMs = 0L) { hardwareSlept ->
            if (!hardwareSlept) {
                if (isTvLockedCached) tvLockOverlay.enterBlackout()
                else tvLockOverlay.showStandbyBlackoutOnly()
                logger.info("FS_LOCK", "Thiết bị không thực hiện được Standby phần cứng; đã chuyển màn hình sang đen")
            }
        }
        if (!requested) {
            if (isTvLockedCached) tvLockOverlay.enterBlackout()
            else tvLockOverlay.showStandbyBlackoutOnly()
            logger.info("FS_LOCK", "Chưa bật Trợ năng; dùng màn đen Standby dự phòng")
        }
    }

    suspend fun updatePinFromTv(pin: String, syncToCloud: Boolean = true) {
        val previous = settingsStore.getSnapshot()
        val nextVersion = maxOf(System.currentTimeMillis(), previous.tvLockPinVersion + 1L)
        val updated = settingsStore.setLockPin(pin, version = nextVersion)
        settingsStore.setLockPinSyncPending(syncToCloud)
        settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
        tvLockOverlay.refreshContent()
        // Telegram Direct / offline recovery stores the PIN locally and never waits for Render.
        if (syncToCloud) {
            runCatching { pushTvStateToCloud(updated) }
                .onFailure { logger.warn("FS_LOCK", "Đã lưu PIN trên TV; Render sẽ được đồng bộ lại khi có mạng: ${it.message}") }
        }
    }

    suspend fun updatePinHashFromRemote(salt: String, hash: String, version: Long) {
        settingsStore.setLockPinHash(salt, hash, version)
        settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
        tvLockOverlay.refreshContent()
    }

    suspend fun requestPinResetApproval(): Result<Unit> {
        if (telegramDirectClient.state.value !is com.example.telegramdirect.TelegramDirectClient.State.Connected) {
            return Result.failure(IllegalStateException("TV chưa kết nối Telegram Direct. Hãy kiểm tra Internet, Group ID và phiên Telegram trên TV."))
        }
        val code = java.security.SecureRandom().nextInt(100_000_000).toString().padStart(8, '0')
        val decision = kotlinx.coroutines.CompletableDeferred<Boolean>()
        pendingPinResetCode = code
        pendingPinResetExpiresAtMs = System.currentTimeMillis() + 10 * 60_000L
        pendingPinResetDecision = decision
        val current = settingsStore.getSnapshot()
        try {
            telegramDirectClient.sendConfiguredGroupMessage(
                "🔐 YÊU CẦU KHÔI PHỤC PIN FAMILY SCREEN\n" +
                    "TV: ${current.deviceName} (${current.deviceId})\n" +
                    "Mã xác nhận dùng một lần: $code\n" +
                    "Để duyệt, thành viên được phép gửi trong nhóm: /fs approve-pinreset ${current.deviceId} $code\n" +
                    "Để từ chối: /fs reject-pinreset ${current.deviceId} $code\n" +
                    "Yêu cầu hết hạn sau 10 phút. Không gửi PIN mới vào Telegram."
            ).getOrElse { return Result.failure(it) }
            logger.info("FS_TG_DIRECT", "Telegram đã xác nhận gửi yêu cầu duyệt khôi phục PIN cho TV ${current.deviceId}.")
            val approved = kotlinx.coroutines.withTimeoutOrNull(10 * 60_000L) { decision.await() }
                ?: return Result.failure(IllegalStateException("Hết 10 phút chờ xác nhận Telegram. Hãy gửi yêu cầu mới nếu cần."))
            if (!approved) return Result.failure(IllegalStateException("Gia đình đã từ chối yêu cầu khôi phục PIN."))
            return Result.success(Unit)
        } catch (error: Exception) {
            if (error is kotlinx.coroutines.CancellationException) throw error
            return Result.failure(error)
        } finally {
            if (pendingPinResetDecision === decision) {
                if (!decision.isCompleted) decision.cancel()
                pendingPinResetCode = ""
                pendingPinResetExpiresAtMs = 0L
                pendingPinResetDecision = null
            }
        }
    }

    suspend fun notifyPinResetApprovalCancelled() {
        val current = settingsStore.getSnapshot()
        val message =
            "🚫 ĐÃ HỦY YÊU CẦU KHÔI PHỤC PIN FAMILY SCREEN\\n" +
            "TV: ${current.deviceName} (${current.deviceId})\\n" +
            "Yêu cầu đã được hủy trực tiếp trên TV. Mã xác nhận cũ không còn hiệu lực; không cần duyệt yêu cầu này."
        telegramDirectClient.sendConfiguredGroupMessage(message)
            .onSuccess {
                logger.info("FS_TG_DIRECT", "Đã gửi thông báo hủy yêu cầu khôi phục PIN lên Telegram.")
            }
            .onFailure {
                logger.warn("FS_TG_DIRECT", "Không gửi được thông báo hủy yêu cầu khôi phục PIN: ${it.message}")
            }
    }

    suspend fun resetPinViaTelegram(pin: String): Result<Unit> {
        return runCatching {
            // Approval was already received through the TV's authenticated Telegram Direct session.
            // The PIN is generated, hashed, and stored locally; Render is not used for this flow.
            updatePinFromTv(pin, syncToCloud = false)
            val current = settingsStore.getSnapshot()
            telegramDirectClient.notifyConfiguredGroup(
                "✅ TV ${current.deviceName} (${current.deviceId}) đã cập nhật PIN thành công. Không gửi PIN qua Telegram."
            )
        }
    }

    suspend fun reportPendingPinUnlockNotification() {
        val settings = settingsStore.getSnapshot()
        if (settings.connectionMode != com.example.data.model.ConnectionMode.CLOUD_REMOTE ||
            settings.serverUrl.isBlank() || settings.deviceToken.isBlank()
        ) return
        val eventId = settingsStore.getPendingPinUnlockNotification()
        if (eventId <= 0L) return
        cloudClient.reportPinUnlock(settings.serverUrl, settings.deviceToken, eventId)
            .onSuccess { settingsStore.clearPendingPinUnlockNotification(eventId) }
            .onFailure { logger.warn("FS_LOCK", "Chưa gửi được thông báo mở khóa PIN lên Telegram; sẽ thử lại: ${it.message}") }
    }

    suspend fun pushTvStateToCloud(settingsOverride: com.example.data.model.AppSettings? = null) {
        val s = settingsOverride ?: settingsStore.getSnapshot()
        if (s.connectionMode != com.example.data.model.ConnectionMode.CLOUD_REMOTE) return
        if (s.serverUrl.isBlank() || s.deviceToken.isBlank()) return
        val canStandby = TvPowerAccessibilityService.isConnected()
        webSocketManager.sendTvState(
            locked = s.tvLocked,
            lockMessage = s.tvLockMessage,
            lockVersion = s.tvLockVersion,
            hasPin = s.hasLockPin,
            pinSalt = s.tvLockPinSalt,
            pinHash = s.tvLockPinHash,
            pinVersion = s.tvLockPinVersion,
            canStandby = canStandby
        )
        cloudClient.postTvState(
            rawServerUrl = s.serverUrl,
            deviceToken = s.deviceToken,
            locked = s.tvLocked,
            lockMessage = s.tvLockMessage,
            lockVersion = s.tvLockVersion,
            hasPin = s.hasLockPin,
            pinSalt = s.tvLockPinSalt,
            pinHash = s.tvLockPinHash,
            pinVersion = s.tvLockPinVersion,
            canStandby = canStandby
        ).onSuccess {
            if (settingsStore.isLockPinSyncPending()) {
                settingsStore.setLockPinSyncPending(false)
                logger.info("FS_LOCK", "Đã đồng bộ PIN TV lên Render thành công.")
            }
        }.onFailure {
            if (settingsStore.isLockPinSyncPending()) {
                logger.warn("FS_LOCK", "PIN vẫn an toàn trên TV; chưa đồng bộ được Render: ${it.message}")
            }
        }

        if (settingsStore.isDeviceNameSyncPending()) {
            cloudClient.updateDeviceName(s.serverUrl, s.deviceToken, s.deviceName)
                .onSuccess { settingsStore.setDeviceNameSyncPending(false) }
                .onFailure { logger.warn("FS_TG_DIRECT", "Chưa đồng bộ được tên TV; sẽ thử lại khi có mạng: ${it.message}") }
        }
    }

    fun refreshLocalServerStatus() {
        _localServerStatus.value = localHttpServer.currentStatus()
    }
}
