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
    private var lastExecutedStandbyAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        logger = DiagnosticLogBuffer()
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
            onUnlockedByPin = {
                appScope.launch {
                    unlockTv(version = System.currentTimeMillis(), syncToCloud = true)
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
            onLockRequestedAfterCountdown = { standbyAfter ->
                appScope.launch {
                    lockTv(
                        message = null,
                        standby = standbyAfter,
                        version = System.currentTimeMillis(),
                        syncToCloud = true
                    )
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
            onPinUpdatedLocally = {
                tvLockOverlay.refreshContent()
            },
            onStatusChanged = { status ->
                _localServerStatus.value = status
            }
        )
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
        val updated = settingsStore.setTvLocked(locked = true, message = message, version = version)
        overlayManager.clearAll()
        TvPowerAccessibilityService.goHomeOrIntent(this)
        tvLockOverlay.show(updated.tvLockMessage)
        if (standby) {
            val slept = TvPowerAccessibilityService.sleepOnlyIfConnected(delayMs = 450L)
            logger.info(
                "FS_LOCK",
                if (slept) "Đã khóa TV và đưa về chế độ ngủ (Standby)"
                else "Đã khóa TV (chưa bật quyền Trợ năng nên chưa tắt đen màn hình)"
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
        tvLockOverlay.hide()
        if (syncToCloud) {
            pushTvStateToCloud(updated)
        }
    }

    fun standbyTv(requestedAtMs: Long = 0L) {
        if (requestedAtMs > 0L && requestedAtMs <= lastExecutedStandbyAtMs) return
        if (requestedAtMs > 0L) lastExecutedStandbyAtMs = requestedAtMs
        val usedA11y = TvPowerAccessibilityService.stopTvOrGoHome(this)
        logger.info(
            "FS_LOCK",
            if (usedA11y) "Đã thực hiện lệnh tắt TV (Standby) từ xa"
            else "Chưa bật Trợ năng — đã đưa TV về màn hình chính để dừng phát"
        )
    }

    suspend fun updatePinFromTv(pin: String) {
        val updated = settingsStore.setLockPin(pin, version = System.currentTimeMillis())
        tvLockOverlay.refreshContent()
        pushTvStateToCloud(updated)
    }

    suspend fun updatePinHashFromRemote(salt: String, hash: String, version: Long) {
        settingsStore.setLockPinHash(salt, hash, version)
        tvLockOverlay.refreshContent()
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
