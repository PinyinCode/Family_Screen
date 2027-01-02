package com.example.ui

import android.app.Application
import android.os.Build
import android.Manifest
import android.content.Context
import android.location.LocationManager
import android.net.wifi.WifiManager
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.FamilyScreenApp
import com.example.data.local.PinSecurity
import com.example.data.model.AppSettings
import com.example.data.model.ConnectionMode
import com.example.data.model.ConnectionState
import com.example.data.model.DiagnosticLogEntry
import com.example.data.model.FamilyMessage
import com.example.data.model.OverlayPosition
import com.example.data.remote.CloudPairingClient
import com.example.data.remote.PairedPhone
import com.example.data.remote.PairCreateResult
import com.example.localserver.LocalServerStatus
import com.example.service.FamilyScreenService
import com.example.service.PermissionHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject

enum class AppDestination(val labelVi: String) {
    HOME("Thử ngay"),
    HISTORY("Tin đã nhận"),
    SETTINGS("Cài đặt")
}

data class SystemStatusUi(
    val canDrawOverlays: Boolean = false,
    val ignoringBatteryOpt: Boolean = false,
    val accessibilityEnabled: Boolean = false,
    val deviceModel: String = Build.MODEL,
    val manufacturer: String = Build.MANUFACTURER,
    val androidVersion: String = Build.VERSION.RELEASE,
    val sdkInt: Int = Build.VERSION.SDK_INT,
    val packageName: String = "",
    val connectedWifiSsid: String = "",
    val hasLocationPermission: Boolean = false,
    val locationEnabled: Boolean = true
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as FamilyScreenApp

    val settings: StateFlow<AppSettings> = app.settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())

    val messages: StateFlow<List<FamilyMessage>> = app.database.messageDao().observeMessages()
        .map { list -> list.map { it.toDomain() } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val connectionState: StateFlow<ConnectionState> = app.webSocketManager.connectionState
    val localServerStatus: StateFlow<LocalServerStatus> = app.localServerStatus
    val lastWsError: StateFlow<String?> = app.webSocketManager.lastError
    val reconnectAttempt: StateFlow<Int> = app.webSocketManager.reconnectAttempt
    val logs: StateFlow<List<DiagnosticLogEntry>> = app.logger.entries
    val overlayShowing: StateFlow<Boolean> = app.overlayManager.isShowing
    val testCountdown: StateFlow<Int?> = FamilyScreenService.countdownSeconds
    val telegramDirectState: StateFlow<com.example.telegramdirect.TelegramDirectClient.State> = app.telegramDirectClient.state

    private val pairingClient = CloudPairingClient()

    private val _systemStatus = MutableStateFlow(readSystemStatus())
    val systemStatus: StateFlow<SystemStatusUi> = _systemStatus

    private val _activePair = MutableStateFlow<PairCreateResult?>(null)
    val activePair: StateFlow<PairCreateResult?> = _activePair

    private val _pairError = MutableStateFlow<String?>(null)
    val pairError: StateFlow<String?> = _pairError

    private val _pairLoading = MutableStateFlow(false)
    val pairLoading: StateFlow<Boolean> = _pairLoading

    val qrPayload: StateFlow<String> = combine(
        settings,
        localServerStatus,
        _activePair
    ) { s, localStatus, pair ->
        when {
            s.connectionMode == ConnectionMode.LOCAL_WIFI -> {
                if (localStatus.baseUrl.isNotBlank() && s.localPairCode.length == 6) {
                    "${localStatus.baseUrl}/?code=${s.localPairCode}"
                } else {
                    localStatus.baseUrl
                }
            }
            pair != null && pair.pairUrl.isNotBlank() -> pair.pairUrl
            else -> ""
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "")

    init {
        viewModelScope.launch {
            app.settingsStore.ensureDeviceId()
            app.settingsStore.ensureLocalPairCode()
            val saved = app.settingsStore.getSnapshot()
            if (saved.connectionMode == ConnectionMode.LOCAL_WIFI) {
                FamilyScreenService.start(app, FamilyScreenService.ACTION_APPLY_CONNECTION_MODE)
            } else if (saved.serverUrl.isNotBlank() && saved.deviceToken.isNotBlank()) {
                FamilyScreenService.start(app, FamilyScreenService.ACTION_START_OR_SYNC)
            }
        }
        refreshSystemStatus()
    }

    fun refreshSystemStatus() {
        _systemStatus.value = readSystemStatus()
    }

    private fun readSystemStatus(): SystemStatusUi = SystemStatusUi(
        canDrawOverlays = PermissionHelper.canDrawOverlays(app),
        ignoringBatteryOpt = PermissionHelper.isIgnoringBatteryOptimizations(app),
        accessibilityEnabled = PermissionHelper.isAccessibilityServiceEnabled(app),
        deviceModel = Build.MODEL ?: "Android TV",
        manufacturer = Build.MANUFACTURER ?: "Unknown",
        androidVersion = Build.VERSION.RELEASE ?: "?",
        sdkInt = Build.VERSION.SDK_INT,
        packageName = app.packageName,
        connectedWifiSsid = readConnectedWifiSsid(),
        hasLocationPermission = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED,
        locationEnabled = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { app.getSystemService(LocationManager::class.java)?.isLocationEnabled ?: false }.getOrDefault(false)
        } else true
    )

    @Suppress("DEPRECATION")
    private fun readConnectedWifiSsid(): String {
        val hasPermission =
            ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return ""
        return runCatching {
            val wifi = app.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            wifi?.connectionInfo?.ssid?.trim('"')
                ?.takeIf { it.isNotBlank() && it != "<unknown ssid>" }
                .orEmpty()
        }.getOrDefault("")
    }

    fun ensureServiceRunning() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_START_OR_SYNC)
    }

    fun requestPairingCode(rawServerUrl: String) {
        viewModelScope.launch {
            _pairLoading.value = true
            _pairError.value = null
            app.settingsStore.updateServerUrl(rawServerUrl)
            val deviceId = app.settingsStore.ensureDeviceId()
            val s = app.settingsStore.getSnapshot()
            val sys = readSystemStatus()
            val result = pairingClient.requestPairCode(
                rawServerUrl = rawServerUrl,
                deviceId = deviceId,
                deviceName = s.deviceName,
                deviceModel = sys.deviceModel
            )
            result.onSuccess { pair ->
                _activePair.value = pair
                FamilyScreenService.start(app, FamilyScreenService.ACTION_CONNECT_PAIRING) {
                    putExtra(FamilyScreenService.EXTRA_PAIR_TOKEN, pair.pairToken)
                }
                viewModelScope.launch {
                    while (System.currentTimeMillis() < pair.expiresAtMs && _activePair.value?.pairToken == pair.pairToken) {
                        kotlinx.coroutines.delay(3000L)
                        val poll = pairingClient.pollPairStatus(rawServerUrl, pair.pairToken).getOrNull() ?: continue
                        if (poll.status == "CONFIRMED" && !poll.deviceId.isNullOrBlank() && !poll.deviceToken.isNullOrBlank()) {
                            app.settingsStore.updateDeviceCredentials(poll.deviceId, poll.deviceToken)
                            _activePair.value = null
                            FamilyScreenService.start(app, FamilyScreenService.ACTION_CONNECT_WS)
                            break
                        }
                        if (poll.status == "EXPIRED") {
                            _activePair.value = null
                            break
                        }
                    }
                }
            }.onFailure { err ->
                _pairError.value = err.message ?: "Không lấy được mã ghép nối."
            }
            _pairLoading.value = false
        }
    }

    fun connectWebSocket(url: String) {
        viewModelScope.launch {
            app.settingsStore.updateServerUrl(url)
            FamilyScreenService.start(app, FamilyScreenService.ACTION_CONNECT_WS)
        }
    }

    fun startTelegramDirect() = FamilyScreenService.start(app, FamilyScreenService.ACTION_START_TELEGRAM_DIRECT)
    fun disconnectTelegramDirect() = app.telegramDirectClient.disconnect(logOut = false)
    fun logoutTelegramDirect() = app.telegramDirectClient.disconnect(logOut = true)
    fun submitTelegramPhone(value: String) = app.telegramDirectClient.submitPhoneNumber(value)
    fun submitTelegramCode(value: String) = app.telegramDirectClient.submitCode(value)
    fun submitTelegramPassword(value: String) = app.telegramDirectClient.submitPassword(value)
    fun submitTelegramEmail(value: String) = app.telegramDirectClient.submitEmail(value)
    fun submitTelegramEmailCode(value: String) = app.telegramDirectClient.submitEmailCode(value)

    fun saveTelegramGatewayBotToken(token: String, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            val clean = token.trim()
            runCatching {
                require(clean.matches(Regex("[0-9]{5,15}:[A-Za-z0-9_-]{20,}"))) { "Bot Token không đúng định dạng." }
                withContext(Dispatchers.IO) {
                    val request = Request.Builder().url("https://api.telegram.org/bot$clean/getMe").get().build()
                    OkHttpClient().newCall(request).execute().use { response ->
                        val body = response.body?.string().orEmpty()
                        check(response.isSuccessful) { "Telegram không xác thực được Bot Token (HTTP ${response.code})." }
                        val json = JSONObject(body)
                        check(json.optBoolean("ok")) { "Bot Token không hợp lệ hoặc bot chưa sẵn sàng." }
                        val result = json.optJSONObject("result") ?: error("Telegram không trả thông tin bot.")
                        check(result.optBoolean("is_bot")) { "Token này không thuộc Telegram Bot." }
                        result.optString("username").takeIf { it.isNotBlank() }
                    }
                }.also {
                    app.telegramDirectSecretStore.saveBotToken(clean)
                    app.telegramGatewayCoordinator.onBotTokenConfigured()
                }
            }.onSuccess { username ->
                onResult(if (username.isNullOrBlank()) "Đã xác thực và lưu Bot Token." else "Đã xác thực bot @$username và lưu token mã hóa trên TV này.")
            }.onFailure { onResult(it.message ?: "Không xác thực được Bot Token.") }
        }
    }

    fun clearTelegramGatewayBotToken() {
        app.telegramGatewayCoordinator.stop()
        FamilyScreenService.start(app, FamilyScreenService.ACTION_STOP_TELEGRAM_GATEWAY)
        app.telegramDirectSecretStore.clearBotToken()
    }

    fun saveTelegramDirectApiCredentials(apiId: String, apiHash: String, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            runCatching {
                app.telegramDirectSecretStore.saveApiCredentials(apiId, apiHash)
                app.settingsStore.setTelegramDirectApiConfigured(true)
            }.onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Không lưu được API credentials.") }
        }
    }

    fun updateTelegramDirectAuthorization(groupId: String, allowedUserIds: String, onResult: (String?) -> Unit = {}) {
        viewModelScope.launch {
            runCatching { app.settingsStore.updateTelegramDirectAuthorization(groupId, allowedUserIds) }
                .onSuccess { onResult(null) }
                .onFailure { onResult(it.message ?: "Không lưu được cấu hình Telegram.") }
        }
    }

    fun disconnectWebSocket() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_DISCONNECT_WS)
    }

    fun sendWsPing() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_SEND_WS_PING)
    }

    fun scheduleTestOverlay(delaySeconds: Int, includeImage: Boolean, important: Boolean) {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_SCHEDULE_TEST_OVERLAY) {
            putExtra(FamilyScreenService.EXTRA_DELAY_SECONDS, delaySeconds)
            putExtra(FamilyScreenService.EXTRA_INCLUDE_IMAGE, includeImage)
            putExtra(FamilyScreenService.EXTRA_IMPORTANT, important)
        }
    }

    fun cancelTestOverlay() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_CANCEL_TEST_OVERLAY)
    }

    fun dismissOverlayNow() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_DISMISS_OVERLAY)
    }

    fun setConnectionMode(mode: ConnectionMode) {
        viewModelScope.launch {
            _pairError.value = null
            _activePair.value = null
            app.settingsStore.updateConnectionMode(mode)
            if (mode == ConnectionMode.LOCAL_WIFI) {
                app.settingsStore.ensureLocalPairCode()
            }
            FamilyScreenService.start(app, FamilyScreenService.ACTION_APPLY_CONNECTION_MODE)
        }
    }

    fun regenerateLocalPairCode() {
        viewModelScope.launch {
            app.settingsStore.regenerateLocalPairCode()
            app.refreshLocalServerStatus()
        }
    }

    fun refreshLocalServerStatus() {
        FamilyScreenService.start(app, FamilyScreenService.ACTION_REFRESH_LOCAL_SERVER)
    }

    fun updateServerUrl(url: String) {
        viewModelScope.launch { app.settingsStore.updateServerUrl(url) }
    }

    fun updateDeviceName(name: String) {
        viewModelScope.launch { app.settingsStore.updateDeviceName(name) }
    }

    fun updateAutoStartOnBoot(enabled: Boolean) {
        viewModelScope.launch { app.settingsStore.updateAutoStartOnBoot(enabled) }
    }

    fun updateAutoHideOnBootLaunch(enabled: Boolean) {
        viewModelScope.launch { app.settingsStore.updateAutoHideOnBootLaunch(enabled) }
    }

    fun updateOverlayDuration(seconds: Int) {
        viewModelScope.launch { app.settingsStore.updateOverlayDuration(seconds) }
    }

    fun updateOverlayPosition(position: OverlayPosition) {
        viewModelScope.launch { app.settingsStore.updateOverlayPosition(position) }
    }

    fun updateAllowFocusForImportant(allowed: Boolean) {
        viewModelScope.launch { app.settingsStore.updateAllowFocusForImportant(allowed) }
    }

    fun deleteMessage(id: String) {
        viewModelScope.launch { app.database.messageDao().deleteById(id) }
    }

    fun clearAllMessages() {
        viewModelScope.launch { app.database.messageDao().clearAll() }
    }

    fun setLockPinFromTv(
        currentPin: String,
        newPin: String,
        onResult: (ok: Boolean, errorMsg: String?) -> Unit
    ) {
        viewModelScope.launch {
            val saved = app.settingsStore.getSnapshot()
            val cleanNew = newPin.trim()
            if (!PinSecurity.isValidPin(cleanNew)) {
                onResult(false, "Mã PIN mới phải gồm đúng 4 chữ số.")
                return@launch
            }
            if (saved.hasLockPin) {
                val ok = PinSecurity.verifyPin(
                    pin = currentPin.trim(),
                    salt = saved.tvLockPinSalt,
                    expectedHashHex = saved.tvLockPinHash
                )
                if (!ok) {
                    onResult(false, "Mã PIN hiện tại chưa đúng.")
                    return@launch
                }
            }
            app.updatePinFromTv(cleanNew)
            onResult(true, null)
        }
    }

    private var wrongPinCount = 0
    private var pinBlockedUntilMs = 0L

    /** Mở phần quản lý điện thoại: sai PIN 5 lần thì phải chờ 60 giây. */
    fun checkParentPin(pin: String, onResult: (errorMsg: String?) -> Unit) {
        viewModelScope.launch {
            val waitMs = pinBlockedUntilMs - System.currentTimeMillis()
            if (waitMs > 0) {
                onResult("Nhập sai nhiều lần. Thử lại sau ${waitMs / 1000 + 1} giây.")
                return@launch
            }
            val saved = app.settingsStore.getSnapshot()
            if (saved.hasLockPin && PinSecurity.verifyPin(pin, saved.tvLockPinSalt, saved.tvLockPinHash)) {
                wrongPinCount = 0
                onResult(null)
            } else {
                if (++wrongPinCount >= 5) {
                    wrongPinCount = 0
                    pinBlockedUntilMs = System.currentTimeMillis() + 60_000L
                }
                onResult("Mã PIN chưa đúng.")
            }
        }
    }

    fun loadPairedPhones(onResult: (phones: List<PairedPhone>, errorMsg: String?) -> Unit) {
        viewModelScope.launch {
            val local = app.localSenderStore.list().map {
                PairedPhone(it.senderId, it.senderName, it.clientLabel, it.createdAtMs, it.lastSeenMs, isLocal = true)
            }
            val s = app.settingsStore.getSnapshot()
            if (s.serverUrl.isBlank() || s.deviceToken.isBlank()) {
                onResult(local, null)
                return@launch
            }
            app.cloudClient.fetchPairedPhones(s.serverUrl, s.deviceToken)
                .onSuccess { onResult(it + local, null) }
                .onFailure { onResult(local, it.message ?: "Không kết nối được máy chủ.") }
        }
    }

    fun removePairedPhones(phones: List<PairedPhone>, onResult: (errorMsg: String?) -> Unit) {
        viewModelScope.launch {
            var error: String? = null
            val s = app.settingsStore.getSnapshot()
            phones.forEach { phone ->
                if (phone.isLocal) {
                    app.localSenderStore.revoke(phone.senderId)
                } else {
                    app.cloudClient.removePairedPhone(s.serverUrl, s.deviceToken, phone.senderId)
                        .onFailure { error = it.message ?: "Không xóa được." }
                }
            }
            // Mã Wi-Fi nội bộ không tự hết hạn: đổi mã để máy vừa xóa không ghép lại bằng mã cũ.
            if (phones.any { it.isLocal }) app.settingsStore.regenerateLocalPairCode()
            onResult(error)
        }
    }

    fun lockTvNow(standby: Boolean = false) {
        viewModelScope.launch {
            app.lockTv(
                message = null,
                standby = standby,
                version = System.currentTimeMillis(),
                syncToCloud = true
            )
        }
    }

    fun unlockTvNow() {
        viewModelScope.launch {
            app.unlockTv(version = System.currentTimeMillis(), syncToCloud = true)
        }
    }

    fun clearLogs() {
        app.logger.clear()
    }
}
