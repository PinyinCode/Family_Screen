package com.example.service

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent
import com.example.FamilyScreenApp
import kotlinx.coroutines.launch

/**
 * Minimal AccessibilityService used strictly to:
 * 1) Stop playback (GLOBAL_ACTION_HOME) and attempt sleep (GLOBAL_ACTION_LOCK_SCREEN)
 *    when a parent explicitly requests standby/auto-off.
 * 2) Restore child lock overlay on boot (even when ROMs like Xiaomi MiTV block BOOT_COMPLETED).
 * 3) Globally swallow remote control keys (Home, Back, Menu, Settings, Voice, Input,
 *    AppSwitch, Volume, app shortcuts, D-pad, etc.) STRICTLY while Child Lock is active,
 *    routing only PIN navigation/digit keys directly to [com.example.overlay.TvLockOverlay]
 *    so zero keystrokes can ever leak to the Home screen or other apps behind the overlay.
 *
 * When Child Lock is OFF, [onKeyEvent] immediately returns false with zero overhead.
 * Reads zero screen content.
 */
class TvPowerAccessibilityService : AccessibilityService() {

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // Reinforce key-event filtering flag at runtime (also declared in XML).
        runCatching {
            val info = serviceInfo
            if (info != null) {
                info.flags = info.flags or AccessibilityServiceInfo.FLAG_REQUEST_FILTER_KEY_EVENTS
                serviceInfo = info
            }
        }
        val app = applicationContext as? FamilyScreenApp ?: return
        app.appScope.launch {
            val saved = app.settingsStore.getSnapshot()
            app.isTvLockedCached = saved.tvLocked
            app.logger.info(
                "FS_A11Y",
                "Dịch vụ Trợ năng đã kết nối (tvLocked=${saved.tvLocked}, autoStart=${saved.autoStartOnBoot}, keyFilter=true)"
            )
            if (saved.tvLocked) {
                app.tvLockOverlay.show(saved.tvLockMessage)
                runCatching {
                    FamilyScreenService.start(applicationContext, FamilyScreenService.ACTION_START_OR_SYNC)
                }
            } else if (saved.autoStartOnBoot) {
                runCatching {
                    FamilyScreenService.start(applicationContext, FamilyScreenService.ACTION_START_OR_SYNC)
                }
            }
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val app = applicationContext as? FamilyScreenApp ?: return false
        val locked = app.isTvLockedCached
        val standbyBlackoutOnly = app.tvLockOverlay.isStandbyOnlyActive
        if (!locked && !standbyBlackoutOnly) {
            return handleMessageKey(app, event)
        }

        // Allow hardware power/sleep/wake buttons so parents can still turn the TV off/on.
        // When turned back on while locked, the lock screen restores immediately with all
        // other remote keys blocked.
        when (event.keyCode) {
            KeyEvent.KEYCODE_POWER,
            KeyEvent.KEYCODE_TV_POWER,
            KeyEvent.KEYCODE_SLEEP,
            KeyEvent.KEYCODE_WAKEUP -> return false
        }

        // Unlocked software Blackout Standby: any remote key wakes the screen & swallows the key
        // so it doesn't accidentally click an app icon underneath.
        if (!locked && standbyBlackoutOnly) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                app.tvLockOverlay.hide()
            }
            return true
        }

        // Child Lock is ACTIVE: swallow EVERY remote key globally before PhoneWindowManager
        // can handle Home, Settings, Menu, Voice, Search, Input, PatchWall, Netflix, YouTube,
        // Volume, or Launcher D-pad navigation.
        app.tvLockOverlay.handleGlobalKeyWhenLocked(
            keyCode = event.keyCode,
            isKeyDown = event.action == KeyEvent.ACTION_DOWN,
            repeatCount = event.repeatCount
        )
        return true
    }

    private var pressedCloseKey = 0

    /** OK/Back closes the message on screen. Both key down and up are swallowed. */
    private fun handleMessageKey(app: FamilyScreenApp, event: KeyEvent): Boolean {
        val code = event.keyCode
        if (event.action == KeyEvent.ACTION_DOWN) {
            val isCloseKey = code == KeyEvent.KEYCODE_DPAD_CENTER ||
                code == KeyEvent.KEYCODE_ENTER ||
                code == KeyEvent.KEYCODE_NUMPAD_ENTER ||
                code == KeyEvent.KEYCODE_BACK
            if (!isCloseKey || !app.overlayManager.isRemoteClosable()) return false
            pressedCloseKey = code
            return true
        }
        if (code != pressedCloseKey) return false
        pressedCloseKey = 0
        app.overlayManager.closeByRemote(wantsReply = code != KeyEvent.KEYCODE_BACK)
        return true
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Intentionally unused — we never inspect screen content.
    }

    override fun onInterrupt() {
        // No continuous feedback or state to interrupt.
    }

    override fun onDestroy() {
        if (instance === this) {
            instance = null
        }
        super.onDestroy()
    }

    private fun stopPlaybackAndSleep(onSleepResult: ((hardwareSlept: Boolean) -> Unit)? = null) {
        val mainHandler = Handler(Looper.getMainLooper())
        mainHandler.post {
            runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }
        }
        sleepOnlyInternal(delayMs = 350L, onSleepResult = onSleepResult)
    }

    private fun sleepOnlyInternal(
        delayMs: Long,
        onSleepResult: ((hardwareSlept: Boolean) -> Unit)?
    ) {
        val mainHandler = Handler(Looper.getMainLooper())
        val app = applicationContext as? FamilyScreenApp
        mainHandler.postDelayed({
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
                app?.logger?.warn("FS_A11Y", "Android < 9 không hỗ trợ GLOBAL_ACTION_LOCK_SCREEN")
                onSleepResult?.invoke(false)
                return@postDelayed
            }
            val actionReturned = runCatching {
                performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)
            }.getOrDefault(false)
            app?.logger?.info("FS_A11Y", "Gọi GLOBAL_ACTION_LOCK_SCREEN -> $actionReturned")
            if (!actionReturned) {
                onSleepResult?.invoke(false)
                return@postDelayed
            }
            mainHandler.postDelayed({
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                val stillAwake = pm?.isInteractive ?: true
                app?.logger?.info(
                    "FS_A11Y",
                    if (stillAwake) {
                        "TV vẫn sáng sau lệnh LOCK_SCREEN (firmware chặn tắt màn hình) — chuyển sang chế độ màn đen"
                    } else {
                        "TV đã tắt màn hình (Standby) thành công"
                    }
                )
                onSleepResult?.invoke(!stillAwake)
            }, 1100L)
        }, delayMs.coerceAtLeast(0L))
    }

    companion object {
        @Volatile
        private var instance: TvPowerAccessibilityService? = null

        fun isConnected(): Boolean = instance != null

        fun goHomeIfConnected(): Boolean {
            val svc = instance ?: return false
            return runCatching { svc.performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)
        }

        fun goHomeOrIntent(context: Context): Boolean {
            if (goHomeIfConnected()) return true
            return runCatching {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                }
                context.startActivity(homeIntent)
                true
            }.getOrDefault(false)
        }

        fun sleepOnlyIfConnected(
            delayMs: Long = 0L,
            onSleepResult: ((hardwareSlept: Boolean) -> Unit)? = null
        ): Boolean {
            val svc = instance ?: run {
                onSleepResult?.invoke(false)
                return false
            }
            svc.sleepOnlyInternal(delayMs, onSleepResult)
            return true
        }

        fun stopTvOrGoHome(
            context: Context,
            onSleepResult: ((hardwareSlept: Boolean) -> Unit)? = null
        ): Boolean {
            val svc = instance
            if (svc != null) {
                svc.stopPlaybackAndSleep(onSleepResult)
                return true
            }
            runCatching {
                val homeIntent = Intent(Intent.ACTION_MAIN).apply {
                    addCategory(Intent.CATEGORY_HOME)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(homeIntent)
            }
            onSleepResult?.invoke(false)
            return false
        }
    }
}
