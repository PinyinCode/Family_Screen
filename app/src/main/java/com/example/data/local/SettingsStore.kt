package com.example.data.local

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.data.model.AppSettings
import com.example.data.model.ConnectionMode
import com.example.data.model.DEFAULT_SERVER_URL
import com.example.data.model.DEFAULT_TV_LOCK_MESSAGE
import com.example.data.model.OverlayPosition
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

private val Context.settingsDataStore by preferencesDataStore(name = "family_screen_settings")

class SettingsStore(private val context: Context) {

    private object Keys {
        val CONNECTION_MODE = stringPreferencesKey("connection_mode")
        val LOCAL_PAIR_CODE = stringPreferencesKey("local_pair_code")
        val SERVER_URL = stringPreferencesKey("server_url")
        val DEVICE_ID = stringPreferencesKey("device_id")
        val DEVICE_TOKEN = stringPreferencesKey("device_token")
        val DEVICE_NAME = stringPreferencesKey("device_name")
        val AUTO_START_ON_BOOT = booleanPreferencesKey("auto_start_on_boot")
        val AUTO_HIDE_ON_BOOT_LAUNCH = booleanPreferencesKey("auto_hide_on_boot_launch")
        val OVERLAY_DURATION_SEC = intPreferencesKey("overlay_duration_sec")
        val OVERLAY_POSITION = stringPreferencesKey("overlay_position")
        val ALLOW_FOCUS_IMPORTANT = booleanPreferencesKey("allow_focus_important")
        val LAST_ACKED_SEQ = longPreferencesKey("last_acked_seq")
        val TV_LOCKED = booleanPreferencesKey("tv_locked")
        val TV_LOCK_MESSAGE = stringPreferencesKey("tv_lock_message")
        val TV_LOCK_VERSION = longPreferencesKey("tv_lock_version")
        val TV_LOCK_PIN_SALT = stringPreferencesKey("tv_lock_pin_salt")
        val TV_LOCK_PIN_HASH = stringPreferencesKey("tv_lock_pin_hash")
        val TV_LOCK_PIN_VERSION = longPreferencesKey("tv_lock_pin_version")
        val TV_PIN_RECOVERY_SALT = stringPreferencesKey("tv_pin_recovery_salt")
        val TV_PIN_RECOVERY_HASH = stringPreferencesKey("tv_pin_recovery_hash")
        val TV_PIN_RECOVERY_ATTEMPTS = intPreferencesKey("tv_pin_recovery_attempts")
        val TV_PIN_RECOVERY_LOCK_UNTIL = longPreferencesKey("tv_pin_recovery_lock_until")
        val PENDING_PIN_UNLOCK_EVENT_ID = longPreferencesKey("pending_pin_unlock_event_id")
        val TELEGRAM_DIRECT_GROUP_ID = stringPreferencesKey("telegram_direct_group_id")
        val TELEGRAM_DIRECT_ALLOWED_USER_IDS = stringPreferencesKey("telegram_direct_allowed_user_ids")
        val TELEGRAM_DIRECT_API_CONFIGURED = booleanPreferencesKey("telegram_direct_api_configured")
        val TELEGRAM_DIRECT_REPLAY_KEYS = stringPreferencesKey("telegram_direct_replay_keys")
        val DEVICE_NAME_SYNC_PENDING = booleanPreferencesKey("device_name_sync_pending")
        val DEVICE_NAME_VERSION = longPreferencesKey("device_name_version")
        val TV_LOCK_PIN_SYNC_PENDING = booleanPreferencesKey("tv_lock_pin_sync_pending")
    }

    val settingsFlow: Flow<AppSettings> = context.settingsDataStore.data.map { prefs ->
        val savedServerUrl = prefs[Keys.SERVER_URL]?.takeIf { it.isNotBlank() } ?: DEFAULT_SERVER_URL
        val savedToken = prefs[Keys.DEVICE_TOKEN] ?: ""
        val savedModeRaw = prefs[Keys.CONNECTION_MODE]
        val resolvedMode = if (savedModeRaw != null) {
            runCatching { ConnectionMode.valueOf(savedModeRaw) }.getOrDefault(ConnectionMode.LOCAL_WIFI)
        } else if (savedServerUrl.isNotBlank() && savedToken.isNotBlank()) {
            // Preserve existing Render/4G installs on upgrade without interrupting them
            ConnectionMode.CLOUD_REMOTE
        } else {
            ConnectionMode.LOCAL_WIFI
        }
        AppSettings(
            connectionMode = resolvedMode,
            localPairCode = prefs[Keys.LOCAL_PAIR_CODE] ?: "",
            serverUrl = savedServerUrl,
            deviceId = prefs[Keys.DEVICE_ID] ?: "",
            deviceToken = savedToken,
            deviceName = prefs[Keys.DEVICE_NAME] ?: "Xiaomi TV Phòng Khách",
            autoStartOnBoot = prefs[Keys.AUTO_START_ON_BOOT] ?: true,
            autoHideOnBootLaunch = prefs[Keys.AUTO_HIDE_ON_BOOT_LAUNCH] ?: true,
            overlayDurationSeconds = (prefs[Keys.OVERLAY_DURATION_SEC] ?: 30).coerceIn(5, 3600),
            overlayPosition = prefs[Keys.OVERLAY_POSITION]
                ?.let { raw -> runCatching { OverlayPosition.valueOf(raw) }.getOrNull() }
                ?: OverlayPosition.CENTER,
            allowFocusForImportant = prefs[Keys.ALLOW_FOCUS_IMPORTANT] ?: false,
            lastAckedSeq = prefs[Keys.LAST_ACKED_SEQ] ?: 0L,
            tvLocked = prefs[Keys.TV_LOCKED] ?: false,
            tvLockMessage = prefs[Keys.TV_LOCK_MESSAGE]?.takeIf { it.isNotBlank() } ?: DEFAULT_TV_LOCK_MESSAGE,
            tvLockVersion = prefs[Keys.TV_LOCK_VERSION] ?: 0L,
            tvLockPinSalt = prefs[Keys.TV_LOCK_PIN_SALT] ?: "",
            tvLockPinHash = prefs[Keys.TV_LOCK_PIN_HASH] ?: "",
            tvLockPinVersion = prefs[Keys.TV_LOCK_PIN_VERSION] ?: 0L,
            tvPinRecoverySalt = prefs[Keys.TV_PIN_RECOVERY_SALT] ?: "",
            tvPinRecoveryHash = prefs[Keys.TV_PIN_RECOVERY_HASH] ?: "",
            telegramDirectGroupId = prefs[Keys.TELEGRAM_DIRECT_GROUP_ID] ?: "",
            telegramDirectAllowedUserIds = prefs[Keys.TELEGRAM_DIRECT_ALLOWED_USER_IDS] ?: "",
            telegramDirectApiConfigured = prefs[Keys.TELEGRAM_DIRECT_API_CONFIGURED] ?: false
        )
    }

    suspend fun getSnapshot(): AppSettings = settingsFlow.first()

    suspend fun queuePinUnlockNotification(eventId: Long) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.PENDING_PIN_UNLOCK_EVENT_ID] = eventId }
    }

    suspend fun getPendingPinUnlockNotification(): Long =
        context.settingsDataStore.data.first()[Keys.PENDING_PIN_UNLOCK_EVENT_ID] ?: 0L

    suspend fun clearPendingPinUnlockNotification(eventId: Long) {
        context.settingsDataStore.edit { prefs ->
            if ((prefs[Keys.PENDING_PIN_UNLOCK_EVENT_ID] ?: 0L) == eventId) {
                prefs.remove(Keys.PENDING_PIN_UNLOCK_EVENT_ID)
            }
        }
    }

    suspend fun ensureDeviceId(): String {
        val current = context.settingsDataStore.data.first()[Keys.DEVICE_ID]
        if (!current.isNullOrBlank()) return current
        val generated = "TV-${UUID.randomUUID().toString().take(8).uppercase()}"
        context.settingsDataStore.edit { it[Keys.DEVICE_ID] = generated }
        return generated
    }

    suspend fun ensureLocalPairCode(): String {
        val current = context.settingsDataStore.data.first()[Keys.LOCAL_PAIR_CODE]
        if (!current.isNullOrBlank() && current.length == 6) return current
        return regenerateLocalPairCode()
    }

    suspend fun regenerateLocalPairCode(): String {
        val code = (100000..999999).random().toString()
        context.settingsDataStore.edit { it[Keys.LOCAL_PAIR_CODE] = code }
        return code
    }

    suspend fun updateTelegramDirectAuthorization(groupId: String, allowedUserIds: String) {
        val cleanGroup = groupId.trim()
        val cleanUsers = Regex("[,\\s]+").split(allowedUserIds)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        require(cleanGroup.isEmpty() || cleanGroup.matches(Regex("-?[0-9]{5,20}"))) {
            "Mã nhóm Telegram phải là ID số hợp lệ."
        }
        require(cleanUsers.all { it.matches(Regex("[0-9]{1,20}")) }) {
            "Telegram User ID chỉ được chứa chữ số, phân cách bằng dấu phẩy."
        }
        context.settingsDataStore.edit { prefs ->
            prefs[Keys.TELEGRAM_DIRECT_GROUP_ID] = cleanGroup
            prefs[Keys.TELEGRAM_DIRECT_ALLOWED_USER_IDS] = cleanUsers.joinToString(",")
        }
    }

    suspend fun setTelegramDirectApiConfigured(configured: Boolean) {
        context.settingsDataStore.edit { prefs -> prefs[Keys.TELEGRAM_DIRECT_API_CONFIGURED] = configured }
    }

    /** Atomically remembers a Telegram message ID once; retains a bounded replay window. */
    suspend fun rememberTelegramDirectReplayKey(replayKey: String): Boolean {
        var inserted = false
        context.settingsDataStore.edit { prefs ->
            val rawKeys = prefs[Keys.TELEGRAM_DIRECT_REPLAY_KEYS].orEmpty()
            val keys = rawKeys.split("\n").flatMap { it.split("\\n") }
                .filter { it.isNotBlank() }.toMutableList()
            if (replayKey !in keys) {
                keys.add(replayKey)
                while (keys.size > 500) keys.removeAt(0)
                prefs[Keys.TELEGRAM_DIRECT_REPLAY_KEYS] = keys.joinToString("\n")
                inserted = true
            }
        }
        return inserted
    }

    suspend fun updateConnectionMode(mode: ConnectionMode) {
        context.settingsDataStore.edit { it[Keys.CONNECTION_MODE] = mode.name }
    }

    suspend fun updateServerUrl(url: String) {
        context.settingsDataStore.edit { it[Keys.SERVER_URL] = url.trim() }
    }

    suspend fun updateDeviceName(name: String) {
        context.settingsDataStore.edit { it[Keys.DEVICE_NAME] = name.trim().ifEmpty { "Xiaomi TV" } }
    }

    /** Nhận tên được đổi từ điện thoại/web; mỗi lần đổi trên máy chủ chỉ áp dụng một lần. */
    suspend fun applyRemoteDeviceName(name: String, version: Long) {
        context.settingsDataStore.edit {
            if (name.isBlank() || version <= (it[Keys.DEVICE_NAME_VERSION] ?: 0L)) return@edit
            if (it[Keys.DEVICE_NAME_SYNC_PENDING] == true) return@edit
            it[Keys.DEVICE_NAME] = name.take(60)
            it[Keys.DEVICE_NAME_VERSION] = version
        }
    }

    suspend fun setDeviceNameSyncPending(pending: Boolean) {
        context.settingsDataStore.edit { it[Keys.DEVICE_NAME_SYNC_PENDING] = pending }
    }

    suspend fun isDeviceNameSyncPending(): Boolean =
        context.settingsDataStore.data.first()[Keys.DEVICE_NAME_SYNC_PENDING] ?: false

    suspend fun updateDeviceCredentials(deviceId: String, token: String) {
        context.settingsDataStore.edit {
            it[Keys.DEVICE_ID] = deviceId
            it[Keys.DEVICE_TOKEN] = token
        }
    }

    suspend fun updateAutoStartOnBoot(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_START_ON_BOOT] = enabled }
    }

    suspend fun updateAutoHideOnBootLaunch(enabled: Boolean) {
        context.settingsDataStore.edit { it[Keys.AUTO_HIDE_ON_BOOT_LAUNCH] = enabled }
    }

    suspend fun updateOverlayDuration(seconds: Int) {
        context.settingsDataStore.edit { it[Keys.OVERLAY_DURATION_SEC] = seconds.coerceIn(5, 60) }
    }

    suspend fun updateOverlayPosition(position: OverlayPosition) {
        context.settingsDataStore.edit { it[Keys.OVERLAY_POSITION] = position.name }
    }

    suspend fun updateAllowFocusForImportant(allowed: Boolean) {
        context.settingsDataStore.edit { it[Keys.ALLOW_FOCUS_IMPORTANT] = allowed }
    }

    suspend fun updateLastAckedSeq(seq: Long) {
        context.settingsDataStore.edit { prefs ->
            val current = prefs[Keys.LAST_ACKED_SEQ] ?: 0L
            if (seq > current) {
                prefs[Keys.LAST_ACKED_SEQ] = seq
            }
        }
    }

    suspend fun setTvLocked(
        locked: Boolean,
        message: String? = null,
        version: Long = System.currentTimeMillis()
    ): AppSettings {
        context.settingsDataStore.edit { prefs ->
            val currentVersion = prefs[Keys.TV_LOCK_VERSION] ?: 0L
            if (version >= currentVersion) {
                prefs[Keys.TV_LOCKED] = locked
                prefs[Keys.TV_LOCK_VERSION] = version
                if (!message.isNullOrBlank()) {
                    prefs[Keys.TV_LOCK_MESSAGE] = message.trim().take(120)
                }
            }
        }
        return getSnapshot()
    }

    suspend fun setLockPinSyncPending(pending: Boolean) {
        context.settingsDataStore.edit { it[Keys.TV_LOCK_PIN_SYNC_PENDING] = pending }
    }

    suspend fun isLockPinSyncPending(): Boolean =
        context.settingsDataStore.data.first()[Keys.TV_LOCK_PIN_SYNC_PENDING] ?: false

    suspend fun setLockPin(
        pin: String,
        version: Long = System.currentTimeMillis()
    ): AppSettings {
        val clean = pin.trim()
        require(PinSecurity.isValidPin(clean)) { "Mã PIN phải gồm đúng 4 chữ số." }
        val salt = PinSecurity.generateSalt()
        val hash = PinSecurity.hashPin(clean, salt)
        return setLockPinHash(salt, hash, version)
    }

    /** Creates a per-TV recovery code; plaintext is returned only once. */
    suspend fun createRecoveryCodeIfMissing(): String? {
        val current = context.settingsDataStore.data.first()
        if (!current[Keys.TV_PIN_RECOVERY_HASH].isNullOrBlank()) return null
        val code = PinSecurity.generateRecoveryCode()
        val salt = PinSecurity.generateSalt()
        val hash = PinSecurity.hashRecoveryCode(code, salt)
        var created = false
        context.settingsDataStore.edit { prefs ->
            if (prefs[Keys.TV_PIN_RECOVERY_HASH].isNullOrBlank()) {
                prefs[Keys.TV_PIN_RECOVERY_SALT] = salt
                prefs[Keys.TV_PIN_RECOVERY_HASH] = hash
                prefs[Keys.TV_PIN_RECOVERY_ATTEMPTS] = 0
                prefs[Keys.TV_PIN_RECOVERY_LOCK_UNTIL] = 0L
                created = true
            }
        }
        return if (created) code else null
    }

    /** Checks the code without consuming it; consumption occurs only after the new PIN is confirmed. */
    suspend fun verifyRecoveryCode(code: String): Boolean {
        var accepted = false
        context.settingsDataStore.edit { prefs ->
            val now = System.currentTimeMillis()
            val lockUntil = prefs[Keys.TV_PIN_RECOVERY_LOCK_UNTIL] ?: 0L
            if (now < lockUntil) return@edit
            val salt = prefs[Keys.TV_PIN_RECOVERY_SALT].orEmpty()
            val hash = prefs[Keys.TV_PIN_RECOVERY_HASH].orEmpty()
            if (PinSecurity.verifyRecoveryCode(code, salt, hash)) {
                accepted = true
            } else {
                val attempts = (prefs[Keys.TV_PIN_RECOVERY_ATTEMPTS] ?: 0) + 1
                if (attempts >= 5) {
                    prefs[Keys.TV_PIN_RECOVERY_ATTEMPTS] = 0
                    prefs[Keys.TV_PIN_RECOVERY_LOCK_UNTIL] = now + 5 * 60_000L
                } else prefs[Keys.TV_PIN_RECOVERY_ATTEMPTS] = attempts
            }
        }
        return accepted
    }

    suspend fun consumeRecoveryCode(code: String): Boolean {
        var consumed = false
        context.settingsDataStore.edit { prefs ->
            val now = System.currentTimeMillis()
            if (now < (prefs[Keys.TV_PIN_RECOVERY_LOCK_UNTIL] ?: 0L)) return@edit
            val valid = PinSecurity.verifyRecoveryCode(
                code, prefs[Keys.TV_PIN_RECOVERY_SALT].orEmpty(), prefs[Keys.TV_PIN_RECOVERY_HASH].orEmpty()
            )
            if (valid) {
                prefs.remove(Keys.TV_PIN_RECOVERY_SALT)
                prefs.remove(Keys.TV_PIN_RECOVERY_HASH)
                prefs[Keys.TV_PIN_RECOVERY_ATTEMPTS] = 0
                prefs[Keys.TV_PIN_RECOVERY_LOCK_UNTIL] = 0L
                consumed = true
            }
        }
        return consumed
    }

    suspend fun setLockPinHash(
        salt: String,
        hash: String,
        version: Long = System.currentTimeMillis()
    ): AppSettings {
        context.settingsDataStore.edit { prefs ->
            val currentVersion = prefs[Keys.TV_LOCK_PIN_VERSION] ?: 0L
            if (version >= currentVersion) {
                prefs[Keys.TV_LOCK_PIN_SALT] = salt.trim()
                prefs[Keys.TV_LOCK_PIN_HASH] = hash.trim().lowercase()
                prefs[Keys.TV_LOCK_PIN_VERSION] = version
            }
        }
        return getSnapshot()
    }
}
