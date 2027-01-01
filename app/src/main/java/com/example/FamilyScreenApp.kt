package com.example

import android.app.Application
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

class FamilyScreenApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var logger: DiagnosticLogBuffer
        private set
    lateinit var database: AppDatabase
        private set
    lateinit var settingsStore: SettingsStore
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

    override fun onCreate() {
        super.onCreate()
        logger = DiagnosticLogBuffer()
        com.example.service.WatchSessionTracker.init(this)
        database = AppDatabase.getInstance(this)
        settingsStore = SettingsStore(this)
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
            onPinRecovered = { code, pin ->
                if (settingsStore.consumeRecoveryCode(code)) updatePinFromTv(pin)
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
                    if (!msg.isLocalTest) {
                        webSocketManager.sendAck(msg.id, "DISPLAYED")
                        val s = settingsStore.getSnapshot()
                        cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "DISPLAYED")
                    }
                }
            },
            onClosedByRemote = { msg ->
                appScope.launch {
                    val s = settingsStore.getSnapshot()
                    cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "CLOSED_BY_REMOTE")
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
            }
        )
        updateManager = com.example.service.UpdateManager(this, appScope, logger)
        messageGate = com.example.service.PendingMessageGate(
            scope = appScope,
            isScreenOn = { com.example.service.WatchSessionTracker.isScreenOn() },
            onSkipped = { msg ->
                logger.info("FS_OVERLAY", "Chỉ hiện tin mới nhất, tin ${msg.id} nằm trong lịch sử")
                appScope.launch {
                    val s = settingsStore.getSnapshot()
                    cloudClient.sendMessageAck(s.serverUrl, s.deviceToken, msg.id, "SKIPPED")
                }
            }
        )
        localSenderStore = LocalSenderStore(this)
        localHttpServer = LocalHttpServer(
            context = this,
            settingsStore = settingsStore,
            senderStore = localSenderStore,
            logger = logger,
            getRecentMessages = { database.messageDao().getRecentMessages().map { it.toDomain() } },
            onMessageReceived = { msg ->
                database.messageDao().insertIgnore(com.example.data.local.MessageEntity.fromDomain(msg))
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
                    settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
                    tvLockOverlay.refreshContent()
                }
            },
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
        logger.info("FS_APP", "Khởi tạo Family Screen TV Receiver (Wi-Fi nội bộ + Cloud tùy chọn, không GMS/FCM)")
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
        TvPowerAccessibilityService.goHomeOrIntent(this)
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

    suspend fun updatePinFromTv(pin: String) {
        val updated = settingsStore.setLockPin(pin, version = System.currentTimeMillis())
        settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
        tvLockOverlay.refreshContent()
        pushTvStateToCloud(updated)
    }

    suspend fun updatePinHashFromRemote(salt: String, hash: String, version: Long) {
        settingsStore.setLockPinHash(salt, hash, version)
        settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
        tvLockOverlay.refreshContent()
    }

    suspend fun resetPinViaTelegram(pin: String): Result<Unit> {
        val settings = settingsStore.getSnapshot()
        if (settings.connectionMode != com.example.data.model.ConnectionMode.CLOUD_REMOTE ||
            settings.serverUrl.isBlank() || settings.deviceToken.isBlank()
        ) return Result.failure(IllegalStateException("TV chưa kết nối máy chủ từ xa. Khôi phục Telegram cần Internet và ghép nối Cloud."))
        val request = cloudClient.requestPinReset(settings.serverUrl, settings.deviceToken)
        if (request.isFailure) return Result.failure(request.exceptionOrNull()!!)
        var token = ""
        val deadline = System.currentTimeMillis() + 10 * 60_000L
        while (System.currentTimeMillis() < deadline && token.isBlank()) {
            kotlinx.coroutines.delay(4_000L)
            val status = cloudClient.getPinResetStatus(settings.serverUrl, settings.deviceToken)
            if (status.isFailure) return Result.failure(status.exceptionOrNull()!!)
            when (status.getOrThrow().status) {
                "APPROVED" -> token = status.getOrThrow().resetToken
                "REJECTED" -> return Result.failure(IllegalStateException("Gia đình đã từ chối yêu cầu khôi phục PIN."))
                "EXPIRED" -> return Result.failure(IllegalStateException("Yêu cầu đã hết hạn. Hãy thử lại."))
            }
        }
        if (token.isBlank()) return Result.failure(IllegalStateException("Chưa được duyệt trong 10 phút. Hãy thử lại."))
        val updated = cloudClient.setPinWithReset(settings.serverUrl, settings.deviceToken, pin, token)
        if (updated.isFailure) return Result.failure(updated.exceptionOrNull()!!)
        val (salt, hash, version) = updated.getOrThrow()
        settingsStore.setLockPinHash(salt, hash, version)
        settingsStore.createRecoveryCodeIfMissing()?.let { tvLockOverlay.showRecoveryCodeOnce(it) }
        tvLockOverlay.refreshContent()
        return Result.success(Unit)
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
        )
    }

    fun refreshLocalServerStatus() {
        _localServerStatus.value = localHttpServer.currentStatus()
    }
}
