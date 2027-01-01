package com.example.service

import android.content.Context
import android.content.SharedPreferences
import android.hardware.display.DisplayManager
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.view.Display
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Tracks how long the TV has actually been ON during the current viewing session.
 *
 * Unlike raw boot uptime (elapsedRealtime = 0), this tracker:
 * - Initializes from the moment the TV/app actually turns on (never 0L / plug-in time).
 * - Resets whenever the screen turns off (ACTION_SCREEN_OFF, Display.STATE_OFF, or
 *   software Blackout Standby) and turns back on after at least [STANDBY_RESET_THRESHOLD_MS].
 * - Persists lightweight timestamps + heartbeats in SharedPreferences so:
 *   - Short service restarts while actively watching keep counting accurately.
 *   - Deep suspend-to-RAM (STR) gaps on Xiaomi MiTV where SCREEN_OFF may not fire still reset.
 *   - Cold boots (unplug/replug) always start fresh from 0.
 */
object WatchSessionTracker {
    private const val PREFS_NAME = "watch_session_prefs"
    private const val KEY_SESSION_START_ELAPSED = "session_start_elapsed_ms"
    private const val KEY_LAST_HEARTBEAT_ELAPSED = "last_heartbeat_elapsed_ms"
    private const val KEY_LAST_SCREEN_OFF_ELAPSED = "last_screen_off_elapsed_ms"
    private const val KEY_LAST_SCREEN_ON = "last_screen_on"

    private const val STANDBY_RESET_THRESHOLD_MS = 5_000L // 5s off -> new viewing session
    private const val WAKE_AUTOHIDE_THRESHOLD_MS = 10_000L // 10s off -> qualifies as wake-up
    private const val HEARTBEAT_SLEEP_GAP_IN_PROCESS_MS = 25_000L // 25s missed loop tick -> STR sleep
    private const val HEARTBEAT_SLEEP_GAP_ON_RESTART_MS = 60_000L // 60s gap on cold service start -> TV was off
    private const val MIN_PERSIST_INTERVAL_MS = 5_000L

    private const val KEY_USAGE_LOG = "usage_log_v1"

    private val lock = Any()
    private val usageLog = TvUsageLog()

    @Volatile
    private var bootCount: Int = 0

    @Volatile
    private var prefs: SharedPreferences? = null

    @Volatile
    private var initialized: Boolean = false

    @Volatile
    private var sessionStartElapsedMs: Long = SystemClock.elapsedRealtime()

    @Volatile
    private var lastScreenOffElapsedMs: Long? = null

    @Volatile
    private var lastHeartbeatElapsedMs: Long = 0L

    @Volatile
    private var lastPersistedElapsedMs: Long = 0L

    @Volatile
    private var isScreenInteractive: Boolean = true

    @Volatile
    private var isBlackoutStandbyActive: Boolean = false

    fun init(context: Context) {
        synchronized(lock) {
            if (initialized) return
            val appContext = context.applicationContext
            val sp = appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            prefs = sp
            bootCount = Settings.Global.getInt(appContext.contentResolver, Settings.Global.BOOT_COUNT, 0)
            usageLog.decode(sp.getString(KEY_USAGE_LOG, "").orEmpty())
            val now = SystemClock.elapsedRealtime()
            val physicallyOn = isDisplayInteractive(appContext)
            val savedStart = sp.getLong(KEY_SESSION_START_ELAPSED, -1L)
            val savedHeartbeat = sp.getLong(KEY_LAST_HEARTBEAT_ELAPSED, -1L)
            val savedOffAt = sp.getLong(KEY_LAST_SCREEN_OFF_ELAPSED, -1L).takeIf { it >= 0L }
            val savedWasOn = sp.getBoolean(KEY_LAST_SCREEN_ON, false)

            val isColdBoot = savedHeartbeat < 0L || now < savedHeartbeat
            val hadLongGapWhileStopped = savedHeartbeat >= 0L &&
                (now - savedHeartbeat) >= HEARTBEAT_SLEEP_GAP_ON_RESTART_MS
            val wasOffBeforeRestart = !savedWasOn || savedOffAt != null

            if (isColdBoot || hadLongGapWhileStopped || wasOffBeforeRestart || savedStart < 0L || savedStart > now) {
                // Start session fresh from actual current TV power-on moment — never from plug-in time (0L)
                sessionStartElapsedMs = now
                lastScreenOffElapsedMs = if (physicallyOn) null else now
                isScreenInteractive = physicallyOn
            } else {
                // Service restarted quickly while child was actively watching TV
                sessionStartElapsedMs = savedStart
                lastScreenOffElapsedMs = if (physicallyOn) null else now
                isScreenInteractive = physicallyOn
            }
            lastHeartbeatElapsedMs = now
            initialized = true
            persistLocked(now, force = true)
        }
    }

    fun onScreenOff() {
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (lastScreenOffElapsedMs == null) {
                lastScreenOffElapsedMs = now
            }
            isScreenInteractive = false
            lastHeartbeatElapsedMs = now
            persistLocked(now, force = true)
        }
    }

    /** Returns true if the TV screen had been off long enough to count as a wake-up. */
    fun onScreenOn(): Boolean {
        synchronized(lock) {
            if (isBlackoutStandbyActive) {
                // Software blackout is still hiding the screen; wait until blackout exits.
                return false
            }
            return handleScreenOnLocked(SystemClock.elapsedRealtime())
        }
    }

    /** Tracks software Blackout Standby transitions (for TVs whose firmware ignores LOCK_SCREEN). */
    fun onBlackoutChanged(active: Boolean) {
        synchronized(lock) {
            val now = SystemClock.elapsedRealtime()
            if (active == isBlackoutStandbyActive) return
            isBlackoutStandbyActive = active
            if (active) {
                if (lastScreenOffElapsedMs == null) {
                    lastScreenOffElapsedMs = now
                }
                isScreenInteractive = false
                lastHeartbeatElapsedMs = now
                persistLocked(now, force = true)
            } else {
                handleScreenOnLocked(now)
            }
        }
    }

    /**
     * Periodically inspects actual PowerManager + Display state and detects STR deep-sleep
     * gaps even if the TV firmware skipped sending ACTION_SCREEN_OFF / ACTION_SCREEN_ON.
     *
     * @return true if a real wake-up transition (off -> on) was detected.
     */
    fun syncScreenStateAndHeartbeat(context: Context): Boolean {
        synchronized(lock) {
            if (!initialized) {
                init(context)
            }
            val now = SystemClock.elapsedRealtime()
            if (isBlackoutStandbyActive) {
                lastHeartbeatElapsedMs = now
                persistLocked(now, force = false)
                return false
            }

            val physicallyOn = isDisplayInteractive(context)
            if (!physicallyOn) {
                if (isScreenInteractive || lastScreenOffElapsedMs == null) {
                    lastScreenOffElapsedMs = now
                    isScreenInteractive = false
                    persistLocked(now, force = true)
                }
                lastHeartbeatElapsedMs = now
                return false
            }

            // Screen is physically ON right now
            val prevHeartbeat = lastHeartbeatElapsedMs
            val missedSleepGap = prevHeartbeat > 0L &&
                (now < prevHeartbeat || (now - prevHeartbeat) >= HEARTBEAT_SLEEP_GAP_IN_PROCESS_MS)

            val wokeFromOff = !isScreenInteractive || lastScreenOffElapsedMs != null
            val offAt = lastScreenOffElapsedMs
            val justTurnedOff = offAt != null && (now - offAt) < 2_000L
            val wokeFlag = if (wokeFromOff) {
                if (justTurnedOff) {
                    false
                } else {
                    handleScreenOnLocked(now)
                }
            } else if (missedSleepGap) {
                // TV slept in Suspend-to-RAM without delivering SCREEN_OFF/ON
                sessionStartElapsedMs = now
                lastScreenOffElapsedMs = null
                isScreenInteractive = true
                lastHeartbeatElapsedMs = now
                persistLocked(now, force = true)
                true
            } else {
                lastHeartbeatElapsedMs = now
                persistLocked(now, force = false)
                false
            }
            return wokeFlag
        }
    }

    private fun handleScreenOnLocked(now: Long): Boolean {
        val offAt = lastScreenOffElapsedMs
        val prevHeartbeat = lastHeartbeatElapsedMs
        val offDurationMs = if (offAt != null) (now - offAt) else -1L
        val wokeFromStandby = offAt != null && offDurationMs >= WAKE_AUTOHIDE_THRESHOLD_MS

        val hadHeartbeatGap = prevHeartbeat > 0L &&
            (now < prevHeartbeat || (now - prevHeartbeat) >= HEARTBEAT_SLEEP_GAP_IN_PROCESS_MS)

        if (!initialized ||
            sessionStartElapsedMs > now ||
            (offAt != null && offDurationMs >= STANDBY_RESET_THRESHOLD_MS) ||
            hadHeartbeatGap ||
            !isScreenInteractive
        ) {
            sessionStartElapsedMs = now
        }
        lastScreenOffElapsedMs = null
        isScreenInteractive = true
        lastHeartbeatElapsedMs = now
        persistLocked(now, force = true)
        return wokeFromStandby || hadHeartbeatGap
    }

    private fun isDisplayInteractive(context: Context): Boolean {
        val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
        val interactive = pm?.isInteractive ?: true
        if (!interactive) return false
        val dm = context.getSystemService(DisplayManager::class.java)
        val displayState = dm?.getDisplay(Display.DEFAULT_DISPLAY)?.state
        return displayState == null ||
            displayState == Display.STATE_ON ||
            displayState == Display.STATE_UNKNOWN
    }

    private fun persistLocked(now: Long, force: Boolean) {
        val sp = prefs ?: return
        // Feed the on/off history on every heartbeat, before the write throttle below.
        usageLog.observe(
            screenOn = isScreenInteractive && !isBlackoutStandbyActive,
            nowElapsedMs = now,
            nowWallMs = System.currentTimeMillis(),
            boot = bootCount
        )
        if (!force && (now - lastPersistedElapsedMs) < MIN_PERSIST_INTERVAL_MS) return
        lastPersistedElapsedMs = now
        sp.edit()
            .putString(KEY_USAGE_LOG, usageLog.encode())
            .putLong(KEY_SESSION_START_ELAPSED, sessionStartElapsedMs)
            .putLong(KEY_LAST_HEARTBEAT_ELAPSED, now)
            .putLong(KEY_LAST_SCREEN_OFF_ELAPSED, lastScreenOffElapsedMs ?: -1L)
            .putBoolean(KEY_LAST_SCREEN_ON, isScreenInteractive && !isBlackoutStandbyActive)
            .apply()
    }

    /** False in standby, including the software blackout. */
    fun isScreenOn(): Boolean = synchronized(lock) { isScreenInteractive && !isBlackoutStandbyActive }

    /** Newest last. */
    fun getUsageSessions(): List<TvUsageSession> = synchronized(lock) { usageLog.sessions() }

    fun getUsageSessionsJson(limit: Int = 100): JSONArray = JSONArray().apply {
        getUsageSessions().takeLast(limit).forEach { s ->
            put(
                JSONObject()
                    .put("id", s.id)
                    .put("onAtMs", s.onAtMs)
                    .put("offAtMs", s.offAtMs ?: JSONObject.NULL)
                    .put("lastSeenAtMs", s.lastSeenAtMs)
            )
        }
    }

    fun getCurrentSessionDurationMs(): Long {
        synchronized(lock) {
            if (!isScreenInteractive || isBlackoutStandbyActive) {
                return 0L
            }
            val now = SystemClock.elapsedRealtime()
            if (sessionStartElapsedMs > now) {
                sessionStartElapsedMs = now
            }
            return (now - sessionStartElapsedMs).coerceAtLeast(0L)
        }
    }

    fun getSessionStartWallTimeMs(): Long {
        return (System.currentTimeMillis() - getCurrentSessionDurationMs()).coerceAtLeast(0L)
    }

    fun formatDurationVi(durationMs: Long): String {
        val totalMinutes = (durationMs / 60_000L).toInt()
        if (totalMinutes < 1) return "Dưới 1 phút"
        if (totalMinutes < 60) return "$totalMinutes phút"
        val hours = totalMinutes / 60
        val mins = totalMinutes % 60
        return String.format(Locale.US, "%02d giờ %02d phút", hours, mins)
    }
}
