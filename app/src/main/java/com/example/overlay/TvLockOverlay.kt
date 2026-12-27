package com.example.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.KeyEvent
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.local.DiagnosticLogBuffer
import com.example.data.local.PinSecurity
import com.example.data.model.AppSettings
import com.example.service.PermissionHelper
import com.example.service.WatchSessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Full-screen focusable TYPE_APPLICATION_OVERLAY child-lock screen.
 * Stays above Launcher, YouTube, and other apps so pressing Home/Back or
 * power-cycling the TV cannot bypass the lock until unlocked by the parent's
 * 4-digit PIN or remotely from the paired phone.
 */
class TvLockOverlay(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogBuffer,
    private val settingsProvider: suspend () -> AppSettings,
    private val onUnlockedByPin: () -> Unit
) {
    private val tag = "FS_LOCK"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager

    private val _isShowing = MutableStateFlow(false)
    val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

    private var lockView: View? = null
    private var currentPinBuffer = StringBuilder()
    private var wrongAttempts = 0
    private var cooldownUntilElapsedMs = 0L
    private var cooldownJob: Job? = null
    private var watchTickJob: Job? = null

    fun show(messageOverride: String? = null) {
        scope.launch {
            val settings = settingsProvider()
            mainHandler.post {
                if (!PermissionHelper.canDrawOverlays(context)) {
                    logger.warn(tag, "Không thể hiện màn hình khóa: thiếu quyền SYSTEM_ALERT_WINDOW")
                    return@post
                }
                val title = messageOverride?.takeIf { it.isNotBlank() } ?: settings.tvLockMessage
                if (lockView != null) {
                    updateContentLocked(lockView!!, title, settings.hasLockPin)
                    return@post
                }
                attachViewLocked(title, settings.hasLockPin)
            }
        }
    }

    fun hide() {
        mainHandler.post {
            cooldownJob?.cancel()
            watchTickJob?.cancel()
            cooldownJob = null
            watchTickJob = null
            currentPinBuffer.clear()
            wrongAttempts = 0
            cooldownUntilElapsedMs = 0L
            val view = lockView ?: return@post
            lockView = null
            _isShowing.value = false
            runCatching {
                windowManager.removeViewImmediate(view)
                logger.info(tag, "Đã gỡ màn hình khóa trẻ em")
            }.onFailure { err ->
                logger.warn(tag, "Lỗi gỡ màn hình khóa: ${err.message}")
            }
        }
    }

    fun refreshContent() {
        if (lockView == null) return
        scope.launch {
            val settings = settingsProvider()
            mainHandler.post {
                lockView?.let { v ->
                    updateContentLocked(v, settings.tvLockMessage, settings.hasLockPin)
                }
            }
        }
    }

    private fun attachViewLocked(title: String, hasPin: Boolean) {
        val themedContext = ContextThemeWrapper(context, R.style.Theme_MyApplication)
        val rawView = LayoutInflater.from(themedContext).inflate(R.layout.view_tv_lock_screen, null)

        // Wrap in a key-intercepting FrameLayout so Back/Menu/Search/AppSwitch cannot exit lock
        val root = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                if (event.action == KeyEvent.ACTION_DOWN) {
                    when (event.keyCode) {
                        KeyEvent.KEYCODE_BACK,
                        KeyEvent.KEYCODE_ESCAPE,
                        KeyEvent.KEYCODE_MENU,
                        KeyEvent.KEYCODE_SEARCH,
                        KeyEvent.KEYCODE_APP_SWITCH,
                        KeyEvent.KEYCODE_HOME -> return true
                        KeyEvent.KEYCODE_0 -> { onDigitPressed("0"); return true }
                        KeyEvent.KEYCODE_1 -> { onDigitPressed("1"); return true }
                        KeyEvent.KEYCODE_2 -> { onDigitPressed("2"); return true }
                        KeyEvent.KEYCODE_3 -> { onDigitPressed("3"); return true }
                        KeyEvent.KEYCODE_4 -> { onDigitPressed("4"); return true }
                        KeyEvent.KEYCODE_5 -> { onDigitPressed("5"); return true }
                        KeyEvent.KEYCODE_6 -> { onDigitPressed("6"); return true }
                        KeyEvent.KEYCODE_7 -> { onDigitPressed("7"); return true }
                        KeyEvent.KEYCODE_8 -> { onDigitPressed("8"); return true }
                        KeyEvent.KEYCODE_9 -> { onDigitPressed("9"); return true }
                        KeyEvent.KEYCODE_DEL -> { onClearPressed(); return true }
                    }
                }
                return super.dispatchKeyEvent(event)
            }
        }
        root.addView(
            rawView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Focusable full-screen opaque overlay covering system bars & underlying TV apps
        @Suppress("DEPRECATION")
        val flags = WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD or
            WindowManager.LayoutParams.FLAG_FULLSCREEN

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            flags,
            PixelFormat.OPAQUE
        ).apply {
            gravity = Gravity.CENTER
            screenOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }

        bindFontsAndKeys(root)
        updateContentLocked(root, title, hasPin)

        try {
            windowManager.addView(root, params)
            lockView = root
            _isShowing.value = true
            logger.info(tag, "Đã bật màn hình khóa trẻ em (hasPin=$hasPin)")
            root.post {
                if (hasPin) {
                    root.findViewById<Button>(R.id.pin_key_1)?.requestFocus()
                } else {
                    root.requestFocus()
                }
            }
            startWatchDurationTicker(root)
        } catch (e: Exception) {
            logger.error(tag, "Không thể hiện cửa sổ khóa trẻ em", e)
            lockView = null
            _isShowing.value = false
        }
    }

    private fun bindFontsAndKeys(view: View) {
        val mainFont = runCatching { ResourcesCompat.getFont(context, R.font.be_vietnam_pro) }.getOrNull()
        val monoFont = runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
        mainFont?.let { tf ->
            view.findViewById<TextView>(R.id.lock_title)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_subtitle)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_watch_duration)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_phone_hint)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_pin_label)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_pin_error)?.typeface = tf
        }

        val digitIds = mapOf(
            R.id.pin_key_0 to "0",
            R.id.pin_key_1 to "1",
            R.id.pin_key_2 to "2",
            R.id.pin_key_3 to "3",
            R.id.pin_key_4 to "4",
            R.id.pin_key_5 to "5",
            R.id.pin_key_6 to "6",
            R.id.pin_key_7 to "7",
            R.id.pin_key_8 to "8",
            R.id.pin_key_9 to "9"
        )
        digitIds.forEach { (resId, digit) ->
            view.findViewById<Button>(resId)?.apply {
                monoFont?.let { typeface = it }
                setOnClickListener { onDigitPressed(digit) }
            }
        }
        view.findViewById<Button>(R.id.pin_key_clear)?.apply {
            mainFont?.let { typeface = it }
            setOnClickListener { onClearPressed() }
        }
        view.findViewById<Button>(R.id.pin_key_ok)?.apply {
            mainFont?.let { typeface = it }
            setOnClickListener { verifyCurrentPin() }
        }
    }

    private fun updateContentLocked(view: View, title: String, hasPin: Boolean) {
        view.findViewById<TextView>(R.id.lock_title)?.text = title
        view.findViewById<TextView>(R.id.lock_subtitle)?.text = context.getString(
            if (hasPin) R.string.tv_lock_subtitle_with_pin else R.string.tv_lock_subtitle_no_pin
        )
        view.findViewById<LinearLayout>(R.id.lock_pin_panel)?.visibility =
            if (hasPin) View.VISIBLE else View.GONE
        updateWatchDurationText(view)
        updatePinDots(view)
    }

    private fun updateWatchDurationText(view: View) {
        val formatted = WatchSessionTracker.formatDurationVi(WatchSessionTracker.getCurrentSessionDurationMs())
        view.findViewById<TextView>(R.id.lock_watch_duration)?.text =
            context.getString(R.string.tv_lock_watch_duration_format, formatted)
    }

    private fun startWatchDurationTicker(view: View) {
        watchTickJob?.cancel()
        watchTickJob = scope.launch {
            while (lockView === view) {
                delay(30_000L)
                mainHandler.post {
                    if (lockView === view) updateWatchDurationText(view)
                }
            }
        }
    }

    private fun onDigitPressed(digit: String) {
        val view = lockView ?: return
        if (isInCooldown()) return
        if (currentPinBuffer.length >= 4) return
        currentPinBuffer.append(digit)
        view.findViewById<TextView>(R.id.lock_pin_error)?.text = ""
        updatePinDots(view)
        if (currentPinBuffer.length == 4) {
            verifyCurrentPin()
        }
    }

    private fun onClearPressed() {
        val view = lockView ?: return
        if (currentPinBuffer.isNotEmpty()) {
            currentPinBuffer.deleteCharAt(currentPinBuffer.length - 1)
            updatePinDots(view)
        }
        if (!isInCooldown()) {
            view.findViewById<TextView>(R.id.lock_pin_error)?.text = ""
        }
    }

    private fun verifyCurrentPin() {
        val view = lockView ?: return
        if (isInCooldown()) return
        val attempt = currentPinBuffer.toString()
        if (attempt.length != 4) return

        scope.launch {
            val settings = settingsProvider()
            val ok = settings.hasLockPin && PinSecurity.verifyPin(
                pin = attempt,
                salt = settings.tvLockPinSalt,
                expectedHashHex = settings.tvLockPinHash
            )
            mainHandler.post {
                if (ok) {
                    logger.info(tag, "Đã mở khóa TV bằng mã PIN 4 số của bố mẹ")
                    currentPinBuffer.clear()
                    wrongAttempts = 0
                    hide()
                    onUnlockedByPin()
                } else {
                    currentPinBuffer.clear()
                    updatePinDots(view)
                    wrongAttempts += 1
                    if (wrongAttempts >= MAX_ATTEMPTS) {
                        startCooldown(view)
                    } else {
                        view.findViewById<TextView>(R.id.lock_pin_error)?.text =
                            context.getString(R.string.tv_lock_wrong_pin, wrongAttempts)
                    }
                }
            }
        }
    }

    private fun isInCooldown(): Boolean = SystemClock.elapsedRealtime() < cooldownUntilElapsedMs

    private fun startCooldown(view: View) {
        cooldownUntilElapsedMs = SystemClock.elapsedRealtime() + COOLDOWN_SECONDS * 1000L
        cooldownJob?.cancel()
        cooldownJob = scope.launch {
            for (sec in COOLDOWN_SECONDS downTo 1) {
                mainHandler.post {
                    if (lockView === view) {
                        view.findViewById<TextView>(R.id.lock_pin_error)?.text =
                            context.getString(R.string.tv_lock_cooldown, sec)
                    }
                }
                delay(1000L)
            }
            mainHandler.post {
                wrongAttempts = 0
                cooldownUntilElapsedMs = 0L
                if (lockView === view) {
                    view.findViewById<TextView>(R.id.lock_pin_error)?.text = ""
                }
            }
        }
    }

    private fun updatePinDots(view: View) {
        val len = currentPinBuffer.length
        val dotIds = listOf(R.id.pin_dot_0, R.id.pin_dot_1, R.id.pin_dot_2, R.id.pin_dot_3)
        dotIds.forEachIndexed { idx, id ->
            view.findViewById<View>(id)?.setBackgroundResource(
                if (idx < len) R.drawable.bg_pin_dot_filled else R.drawable.bg_pin_dot_empty
            )
        }
    }

    companion object {
        private const val MAX_ATTEMPTS = 5
        private const val COOLDOWN_SECONDS = 30
    }
}
