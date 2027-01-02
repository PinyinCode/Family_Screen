package com.example.overlay

import android.content.Context
import android.app.AlertDialog
import android.text.InputType
import android.widget.EditText
import android.graphics.Color
import android.graphics.PixelFormat
import android.media.AudioManager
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
import com.example.service.TvPowerAccessibilityService
import com.example.service.WatchSessionTracker
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Full-screen focusable TYPE_APPLICATION_OVERLAY child-lock & blackout standby screen.
 *
 * Works together with [com.example.service.TvPowerAccessibilityService.onKeyEvent] so that
 * when Child Lock is active, EVERY remote button (Home, Back, Menu, Settings, Voice, Input,
 * AppSwitch, Volume, app shortcuts, D-pad, etc.) is blocked globally before reaching the
 * TV Launcher or any app underneath. Only internal virtual keypad navigation / digits are
 * accepted by this overlay so parents can enter the 4-digit PIN to unlock.
 */
class TvLockOverlay(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogBuffer,
    private val settingsProvider: suspend () -> AppSettings,
    private val onUnlockedByPin: () -> Unit,
    private val verifyRecoveryCode: suspend (String) -> Boolean = { false },
    private val onPinRecovered: suspend (String, String) -> Unit = { _, _ -> },
    private val onOnlinePinReset: suspend (String) -> Result<Unit> = { Result.failure(IllegalStateException("Không hỗ trợ khôi phục trực tuyến.")) },
    private val onOnlinePinResetApproval: suspend () -> Result<Unit> = { Result.failure(IllegalStateException("Không hỗ trợ duyệt khôi phục PIN qua Telegram.")) },
    private val onOnlinePinResetCancelled: suspend () -> Unit = {}
) {
    private val tag = "FS_LOCK"
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager

    private val _isShowing = MutableStateFlow(false)
    val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

    private val _isBlackout = MutableStateFlow(false)
    val isBlackout: StateFlow<Boolean> = _isBlackout.asStateFlow()

    @Volatile
    var isStandbyOnlyActive: Boolean = false
        private set

    @Volatile
    private var hasPinCached: Boolean = false

    private var lockView: FrameLayout? = null
    private var lockContentView: View? = null
    private var blackoutView: View? = null
    private var currentParams: WindowManager.LayoutParams? = null
    private var keypadButtons: List<Button> = emptyList()
    private var selectedKeypadIndex: Int = 0
    private var isStandbyOnlyMode = false
    private var savedMusicVolume: Int? = null
    private var currentPinBuffer = StringBuilder()
    private var wrongAttempts = 0
    private var cooldownUntilElapsedMs = 0L
    private var cooldownJob: Job? = null
    private var watchTickJob: Job? = null
    private var inactivityStandbyJob: Job? = null
    private var directPinDialog: AlertDialog? = null
    private var directPinTimeout: Runnable? = null
    private var directPinCancel: (() -> Unit)? = null
    private var onlineApprovalDialog: AlertDialog? = null
    private var recoveryOptionsDialog: AlertDialog? = null
    private var recoveryInputDialog: AlertDialog? = null
    private var selectedRecoveryOption: Int = 0
    private var activePinPadDialog: AlertDialog? = null
    private var activePinPadButtons: List<Button> = emptyList()
    private var activePinPadDots: List<View> = emptyList()
    private var activePinPadError: TextView? = null
    private var activePinPadStep: TextView? = null
    private var activePinPadBuffer = StringBuilder()
    private var activePinPadFirstValue = ""
    private var activePinPadIndex = 0
    private var activePinPadConfirming = false
    private var activePinPadOnComplete: ((String?) -> Unit)? = null

    fun show(messageOverride: String? = null, startBlackout: Boolean = false) {
        scope.launch {
            val settings = settingsProvider()
            hasPinCached = settings.hasLockPin
            mainHandler.post {
                if (!PermissionHelper.canDrawOverlays(context)) {
                    logger.warn(tag, "Không thể hiện màn hình khóa: thiếu quyền SYSTEM_ALERT_WINDOW")
                    return@post
                }
                isStandbyOnlyMode = false
                isStandbyOnlyActive = false
                val title = messageOverride?.takeIf { it.isNotBlank() } ?: settings.tvLockMessage
                if (lockView != null) {
                    lockContentView?.let { updateContentLocked(it, title, settings.hasLockPin) }
                    applyBlackoutVisualLocked(startBlackout)
                    if (!startBlackout && settings.hasLockPin) {
                        selectKeypadIndexLocked(selectedKeypadIndex)
                    }
                    return@post
                }
                attachViewLocked(title, settings.hasLockPin, startBlackout = startBlackout, standbyOnly = false)
            }
        }
    }

    /**
     * Activates pure-black silent standby overlay without locking the TV.
     * Any key press on the TV remote exits blackout and restores media volume.
     */
    fun showStandbyBlackoutOnly() {
        mainHandler.post {
            if (!PermissionHelper.canDrawOverlays(context)) {
                logger.warn(tag, "Không thể bật màn đen dự phòng: thiếu quyền SYSTEM_ALERT_WINDOW")
                return@post
            }
            if (lockView != null && !isStandbyOnlyMode) {
                applyBlackoutVisualLocked(true)
                return@post
            }
            if (lockView != null && isStandbyOnlyMode) {
                applyBlackoutVisualLocked(true)
                return@post
            }
            isStandbyOnlyMode = true
            isStandbyOnlyActive = true
            attachViewLocked(title = "", hasPin = false, startBlackout = true, standbyOnly = true)
        }
    }

    /** Darkens an active lock overlay to pitch black and mutes media audio. */
    fun enterBlackout() {
        mainHandler.post {
            if (lockView == null) return@post
            applyBlackoutVisualLocked(true)
        }
    }

    fun hide() {
        mainHandler.post {
            cooldownJob?.cancel()
            watchTickJob?.cancel()
            inactivityStandbyJob?.cancel()
            cooldownJob = null
            watchTickJob = null
            inactivityStandbyJob = null
            currentPinBuffer.clear()
            wrongAttempts = 0
            cooldownUntilElapsedMs = 0L
            isStandbyOnlyMode = false
            isStandbyOnlyActive = false
            selectedKeypadIndex = 0
            WatchSessionTracker.onBlackoutChanged(false)
            restoreVolumeLocked()
            val view = lockView ?: return@post
            lockView = null
            lockContentView = null
            blackoutView = null
            keypadButtons = emptyList()
            currentParams = null
            _isShowing.value = false
            _isBlackout.value = false
            runCatching {
                windowManager.removeViewImmediate(view)
                logger.info(tag, "Đã gỡ màn hình khóa/màn đen")
            }.onFailure { err ->
                logger.warn(tag, "Lỗi gỡ màn hình khóa: ${err.message}")
            }
        }
    }

    fun refreshContent() {
        scope.launch {
            val settings = settingsProvider()
            hasPinCached = settings.hasLockPin
            mainHandler.post {
                if (lockView == null || isStandbyOnlyMode) return@post
                lockContentView?.let { v ->
                    updateContentLocked(v, settings.tvLockMessage, settings.hasLockPin)
                }
            }
        }
    }

    /**
     * Entry point called by [com.example.service.TvPowerAccessibilityService.onKeyEvent]
     * after the AccessibilityService has already swallowed the key globally (so Home,
     * Settings, Menu, Voice, apps, etc. can NEVER see it).
     */
    fun handleGlobalKeyWhenLocked(keyCode: Int, isKeyDown: Boolean, repeatCount: Int) {
        if (!isKeyDown) return
        mainHandler.post {
            if (lockView == null) {
                // Self-heal immediately if the overlay was ever dropped by the ROM
                show()
                return@post
            }
            if (isStandbyOnlyMode) {
                hide()
                return@post
            }
            resetInactivityStandbyTimerLocked()
            handleLockedKeyDownLocked(keyCode, repeatCount)
        }
    }

    private fun handleLockedKeyDownLocked(keyCode: Int, repeatCount: Int) {
        if (isStandbyOnlyMode) {
            hide()
            return
        }

        // The Telegram approval wait dialog has highest priority: Back must
        // always close it, even if another PIN dialog reference is still being cleaned up.
        onlineApprovalDialog?.takeIf { it.isShowing }?.let { dialog ->
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                dialog.cancel()
                if (dialog.isShowing) dialog.dismiss()
            } else {
                dialog.window?.decorView?.let { target ->
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                }
            }
            return
        }

        activePinPadDialog?.takeIf { it.isShowing }?.let {
            handlePinPadKeyLocked(keyCode, repeatCount)
            return
        }
        directPinDialog?.takeIf { it.isShowing }?.let { dialog ->
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) dialog.cancel()
            return
        }

        // Keep remote navigation inside the active recovery PIN-entry dialog.
        recoveryInputDialog?.takeIf { it.isShowing }?.let { dialog ->
            if (keyCode == KeyEvent.KEYCODE_BACK || keyCode == KeyEvent.KEYCODE_ESCAPE) {
                dialog.dismiss()
            } else {
                dialog.window?.decorView?.let { target ->
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, keyCode))
                    target.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, keyCode))
                }
            }
            return
        }

        // The global accessibility key hook also receives D-pad events while an AlertDialog
        // is displayed. Route them to the recovery choice list instead of moving the PIN keypad.
        recoveryOptionsDialog?.takeIf { it.isShowing }?.let { dialog ->
            val list = dialog.listView
            val closeButton = dialog.getButton(AlertDialog.BUTTON_NEGATIVE)
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_UP -> {
                    if (selectedRecoveryOption == 2) {
                        selectedRecoveryOption = 1
                        list.setItemChecked(1, true)
                        list.setSelection(1)
                        list.requestFocus()
                    } else if (selectedRecoveryOption > 0) {
                        selectedRecoveryOption--
                        list.setItemChecked(selectedRecoveryOption, true)
                        list.setSelection(selectedRecoveryOption)
                        list.smoothScrollToPosition(selectedRecoveryOption)
                    }
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    if (selectedRecoveryOption < 1) {
                        selectedRecoveryOption++
                        list.setItemChecked(selectedRecoveryOption, true)
                        list.setSelection(selectedRecoveryOption)
                        list.smoothScrollToPosition(selectedRecoveryOption)
                    } else {
                        selectedRecoveryOption = 2
                        closeButton?.requestFocus()
                    }
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (selectedRecoveryOption == 2) {
                        selectedRecoveryOption = 1
                        list.setItemChecked(1, true)
                        list.setSelection(1)
                        list.requestFocus()
                    }
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (selectedRecoveryOption == 1) {
                        selectedRecoveryOption = 2
                        closeButton?.requestFocus()
                    }
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                    if (repeatCount == 0) {
                        if (selectedRecoveryOption == 2) {
                            dialog.dismiss()
                        } else {
                            list.performItemClick(
                                list.getChildAt(selectedRecoveryOption) ?: list.adapter.getView(selectedRecoveryOption, null, list),
                                selectedRecoveryOption,
                                list.adapter.getItemId(selectedRecoveryOption)
                            )
                        }
                    }
                }
                KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> dialog.dismiss()
            }
            return
        }

        // If currently in pitch-black standby while locked:
        // Only reveal the PIN keypad when a PIN is set AND parent presses OK / D-pad / digit.
        // Home, Settings, Menu, Back, Volume, etc. leave the screen completely black & locked.
        if (_isBlackout.value) {
            if (hasPinCached && isPinWakeKey(keyCode)) {
                applyBlackoutVisualLocked(false)
                selectKeypadIndexLocked(0)
            }
            return
        }

        // If no 4-digit PIN is configured, lock is phone-only: ignore every remote key.
        if (!hasPinCached) return

        when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (selectedKeypadIndex == 12) return
                if (selectedKeypadIndex % 3 == 0) {
                    // Recovery button is visually placed in the left information panel.
                    selectKeypadIndexLocked(12)
                } else {
                    selectKeypadIndexLocked(selectedKeypadIndex - 1)
                }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (selectedKeypadIndex == 12) {
                    selectKeypadIndexLocked(0)
                } else if (selectedKeypadIndex % 3 < 2 && selectedKeypadIndex + 1 < keypadButtons.size) {
                    selectKeypadIndexLocked(selectedKeypadIndex + 1)
                }
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                if (selectedKeypadIndex >= 3) {
                    selectKeypadIndexLocked(selectedKeypadIndex - 3)
                }
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (selectedKeypadIndex + 3 < keypadButtons.size) {
                    selectKeypadIndexLocked(selectedKeypadIndex + 3)
                }
            }
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (repeatCount == 0) {
                    activateSelectedKeypadButtonLocked()
                }
            }
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_NUMPAD_0 -> if (repeatCount == 0) onDigitPressed("0")
            KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_NUMPAD_1 -> if (repeatCount == 0) onDigitPressed("1")
            KeyEvent.KEYCODE_2, KeyEvent.KEYCODE_NUMPAD_2 -> if (repeatCount == 0) onDigitPressed("2")
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_NUMPAD_3 -> if (repeatCount == 0) onDigitPressed("3")
            KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_NUMPAD_4 -> if (repeatCount == 0) onDigitPressed("4")
            KeyEvent.KEYCODE_5, KeyEvent.KEYCODE_NUMPAD_5 -> if (repeatCount == 0) onDigitPressed("5")
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_NUMPAD_6 -> if (repeatCount == 0) onDigitPressed("6")
            KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_NUMPAD_7 -> if (repeatCount == 0) onDigitPressed("7")
            KeyEvent.KEYCODE_8, KeyEvent.KEYCODE_NUMPAD_8 -> if (repeatCount == 0) onDigitPressed("8")
            KeyEvent.KEYCODE_9, KeyEvent.KEYCODE_NUMPAD_9 -> if (repeatCount == 0) onDigitPressed("9")
            KeyEvent.KEYCODE_DEL -> if (repeatCount == 0) onClearPressed()
            else -> {
                // Swallow Home, Back, Escape, Menu, Settings, Voice, Search, TV, Input,
                // Channel, Volume, Mute, AppSwitch, PatchWall, Netflix, YouTube, etc.
            }
        }
    }

    private fun isPinWakeKey(keyCode: Int): Boolean {
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_CENTER,
            KeyEvent.KEYCODE_ENTER,
            KeyEvent.KEYCODE_NUMPAD_ENTER,
            KeyEvent.KEYCODE_0, KeyEvent.KEYCODE_1, KeyEvent.KEYCODE_2,
            KeyEvent.KEYCODE_3, KeyEvent.KEYCODE_4, KeyEvent.KEYCODE_5,
            KeyEvent.KEYCODE_6, KeyEvent.KEYCODE_7, KeyEvent.KEYCODE_8,
            KeyEvent.KEYCODE_9,
            KeyEvent.KEYCODE_NUMPAD_0, KeyEvent.KEYCODE_NUMPAD_1, KeyEvent.KEYCODE_NUMPAD_2,
            KeyEvent.KEYCODE_NUMPAD_3, KeyEvent.KEYCODE_NUMPAD_4, KeyEvent.KEYCODE_NUMPAD_5,
            KeyEvent.KEYCODE_NUMPAD_6, KeyEvent.KEYCODE_NUMPAD_7, KeyEvent.KEYCODE_NUMPAD_8,
            KeyEvent.KEYCODE_NUMPAD_9 -> true
            else -> false
        }
    }

    private fun activateSelectedKeypadButtonLocked() {
        when (selectedKeypadIndex) {
            in 0..8 -> onDigitPressed((selectedKeypadIndex + 1).toString())
            9 -> onClearPressed()
            10 -> onDigitPressed("0")
            11 -> verifyCurrentPin()
            12 -> showRecoveryOptions()
        }
    }

    private fun selectKeypadIndexLocked(index: Int) {
        if (keypadButtons.isEmpty()) return
        val clamped = index.coerceIn(0, keypadButtons.lastIndex)
        selectedKeypadIndex = clamped
        keypadButtons.forEachIndexed { idx, btn ->
            btn.isSelected = (idx == clamped)
        }
        keypadButtons[clamped].requestFocus()
    }

    private fun attachViewLocked(
        title: String,
        hasPin: Boolean,
        startBlackout: Boolean,
        standbyOnly: Boolean
    ) {
        val themedContext = ContextThemeWrapper(context, R.style.Theme_MyApplication)
        val contentView = LayoutInflater.from(themedContext).inflate(R.layout.view_tv_lock_screen, null)
        val pureBlack = View(themedContext).apply {
            setBackgroundColor(Color.BLACK)
            visibility = View.GONE
            isClickable = true
            isFocusable = false
        }

        // Secondary fallback key blocker (in case Accessibility isn't connected).
        // When Accessibility IS connected, onKeyEvent consumes everything globally first.
        val root = object : FrameLayout(themedContext) {
            override fun dispatchKeyEvent(event: KeyEvent): Boolean {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_POWER,
                    KeyEvent.KEYCODE_TV_POWER,
                    KeyEvent.KEYCODE_SLEEP,
                    KeyEvent.KEYCODE_WAKEUP -> return super.dispatchKeyEvent(event)
                }
                if (event.action == KeyEvent.ACTION_DOWN) {
                    if (!isStandbyOnlyMode) resetInactivityStandbyTimerLocked()
                    handleLockedKeyDownLocked(event.keyCode, event.repeatCount)
                }
                // Always consume every non-power key while locked/standby
                return true
            }
        }
        root.isClickable = true
        root.isFocusable = true
        root.isFocusableInTouchMode = true
        root.addView(
            contentView,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        root.addView(
            pureBlack,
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
            screenBrightness = if (startBlackout) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }

        bindFontsAndKeys(contentView)
        if (!standbyOnly) {
            updateContentLocked(contentView, title, hasPin)
        } else {
            contentView.visibility = View.GONE
        }

        try {
            windowManager.addView(root, params)
            lockView = root
            lockContentView = contentView
            blackoutView = pureBlack
            currentParams = params
            _isShowing.value = true
            applyBlackoutVisualLocked(startBlackout)
            logger.info(
                tag,
                if (standbyOnly) "Đã bật màn hình đen Standby dự phòng (bấm phím bất kỳ để bật lại)"
                else "Đã bật màn hình khóa trẻ em (hasPin=$hasPin, blackout=$startBlackout)"
            )
            root.post {
                if (!standbyOnly && !startBlackout && hasPin) {
                    selectKeypadIndexLocked(0)
                } else {
                    root.requestFocus()
                }
            }
            if (!standbyOnly) {
                startWatchDurationTicker(contentView)
                resetInactivityStandbyTimerLocked()
            }
        } catch (e: Exception) {
            logger.error(tag, "Không thể hiện cửa sổ khóa trẻ em", e)
            lockView = null
            lockContentView = null
            blackoutView = null
            keypadButtons = emptyList()
            currentParams = null
            _isShowing.value = false
            _isBlackout.value = false
        }
    }

    private fun applyBlackoutVisualLocked(enabled: Boolean) {
        _isBlackout.value = enabled
        WatchSessionTracker.onBlackoutChanged(enabled)
        blackoutView?.visibility = if (enabled) View.VISIBLE else View.GONE
        lockContentView?.visibility = if (enabled || isStandbyOnlyMode) View.GONE else View.VISIBLE
        if (enabled) {
            muteMediaLocked()
        } else if (!isStandbyOnlyMode) {
            restoreVolumeLocked()
            lockContentView?.let { updateWatchDurationText(it) }
        }
        val params = currentParams
        val root = lockView
        if (params != null && root != null) {
            params.screenBrightness = if (enabled) 0.01f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            runCatching { windowManager.updateViewLayout(root, params) }
        }
    }

    private fun muteMediaLocked() {
        val am = audioManager ?: return
        runCatching {
            val current = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            if (current > 0 && savedMusicVolume == null) {
                savedMusicVolume = current
                am.setStreamVolume(AudioManager.STREAM_MUSIC, 0, 0)
            }
        }
    }

    private fun restoreVolumeLocked() {
        val prev = savedMusicVolume ?: return
        savedMusicVolume = null
        val am = audioManager ?: return
        runCatching {
            am.setStreamVolume(AudioManager.STREAM_MUSIC, prev, 0)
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
            view.findViewById<TextView>(R.id.lock_recovery_hint)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_pin_label)?.typeface = tf
            view.findViewById<TextView>(R.id.lock_pin_error)?.typeface = tf
        }

        // Exact 3x4 grid order matching view_tv_lock_screen.xml
        val orderedIds = listOf(
            R.id.pin_key_1, R.id.pin_key_2, R.id.pin_key_3,
            R.id.pin_key_4, R.id.pin_key_5, R.id.pin_key_6,
            R.id.pin_key_7, R.id.pin_key_8, R.id.pin_key_9,
            R.id.pin_key_clear, R.id.pin_key_0, R.id.pin_key_ok, R.id.pin_forgot
        )
        keypadButtons = orderedIds.mapNotNull { id -> view.findViewById<Button>(id) }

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
                setOnClickListener {
                    val idx = keypadButtons.indexOf(this)
                    if (idx >= 0) selectKeypadIndexLocked(idx)
                    onDigitPressed(digit)
                }
            }
        }
        view.findViewById<Button>(R.id.pin_key_clear)?.apply {
            mainFont?.let { typeface = it }
            setOnClickListener {
                val idx = keypadButtons.indexOf(this)
                if (idx >= 0) selectKeypadIndexLocked(idx)
                onClearPressed()
            }
        }
        view.findViewById<Button>(R.id.pin_forgot)?.apply {
            mainFont?.let { typeface = it }
            setOnClickListener { showRecoveryOptions() }
        }
        view.findViewById<Button>(R.id.pin_key_ok)?.apply {
            mainFont?.let { typeface = it }
            setOnClickListener {
                val idx = keypadButtons.indexOf(this)
                if (idx >= 0) selectKeypadIndexLocked(idx)
                verifyCurrentPin()
            }
        }
    }

    private fun updateContentLocked(view: View, title: String, hasPin: Boolean) {
        hasPinCached = hasPin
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

    /**
     * While Child Lock is active, any remote key resets the idle timer. If the
     * parent leaves the locked TV untouched for five minutes, request Android TV
     * standby; when the firmware blocks it, keep the child lock and use blackout.
     */
    private fun resetInactivityStandbyTimerLocked() {
        inactivityStandbyJob?.cancel()
        if (lockView == null || isStandbyOnlyMode) return
        inactivityStandbyJob = scope.launch {
            delay(LOCK_IDLE_STANDBY_MS)
            mainHandler.post {
                if (lockView == null || isStandbyOnlyMode) return@post
                logger.info(tag, "Không có thao tác remote 5 phút khi TV đang khóa; yêu cầu tắt màn hình")
                val requested = TvPowerAccessibilityService.sleepOnlyIfConnected(delayMs = 0L) { hardwareSlept ->
                    if (!hardwareSlept) {
                        mainHandler.post {
                            if (lockView != null && !isStandbyOnlyMode) {
                                applyBlackoutVisualLocked(true)
                                logger.info(tag, "Firmware không hỗ trợ Standby; giữ khóa và chuyển màn hình sang đen")
                            }
                        }
                    }
                }
                if (!requested) {
                    applyBlackoutVisualLocked(true)
                    logger.info(tag, "Chưa bật Trợ năng; giữ khóa và chuyển màn hình sang đen")
                }
            }
        }
    }

    private fun startWatchDurationTicker(view: View) {
        watchTickJob?.cancel()
        watchTickJob = scope.launch {
            while (lockContentView === view) {
                delay(30_000L)
                mainHandler.post {
                    if (lockContentView === view && !_isBlackout.value) {
                        updateWatchDurationText(view)
                    }
                }
            }
        }
    }

    private fun onDigitPressed(digit: String) {
        val view = lockContentView ?: return
        if (isStandbyOnlyMode || _isBlackout.value) return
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
        val view = lockContentView ?: return
        if (currentPinBuffer.isNotEmpty()) {
            currentPinBuffer.deleteCharAt(currentPinBuffer.length - 1)
            updatePinDots(view)
        }
        if (!isInCooldown()) {
            view.findViewById<TextView>(R.id.lock_pin_error)?.text = ""
        }
    }

    private fun verifyCurrentPin() {
        val view = lockContentView ?: return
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

    private fun showRecoveryInputDialog(dialog: AlertDialog) {
        recoveryInputDialog?.takeIf { it.isShowing }?.dismiss()
        recoveryInputDialog = dialog
        dialog.setOnDismissListener {
            if (recoveryInputDialog === dialog) recoveryInputDialog = null
        }
        showOverlayDialog(dialog)
    }

    private fun showOverlayDialog(dialog: AlertDialog) {
        dialog.window?.setType(if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY else WindowManager.LayoutParams.TYPE_SYSTEM_ALERT)
        dialog.show()
    }

    fun showRecoveryCodeOnce(code: String) {
        if (code.isBlank()) return
        mainHandler.post {
            AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
                .setTitle("Lưu mã khôi phục PIN")
                .setMessage("MÃ RIÊNG CỦA TV NÀY\n\n$code\n\nHãy ghi lại và cất an toàn. Mã chỉ hiển thị một lần và chỉ dùng một lần. Không gửi mã vào nhóm chat.")
                .setPositiveButton("Đã lưu") { dialog, _ -> dialog.dismiss() }
                .setCancelable(false)
                .create().also { showOverlayDialog(it) }
        }
    }

    private fun showRecoveryOptions() {
        recoveryOptionsDialog?.dismiss()
        selectedRecoveryOption = 0
        val dialog = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
            .setTitle("Quên mã PIN")
            .setSingleChoiceItems(arrayOf("Khôi phục ngoại tuyến bằng mã riêng", "Xin mở khóa/đặt lại PIN qua Telegram"), 0) { dialogInterface, which ->
                // Close the recovery-options tab before opening the selected flow.
                // If the online request is later cancelled, the original TV lock screen
                // is therefore the visible screen underneath the waiting dialog.
                recoveryOptionsDialog = null
                dialogInterface.dismiss()
                if (which == 0) showOfflineRecoveryDialog() else promptOnlinePinReset()
            }
            .setNegativeButton("Đóng", null)
            .create()
        recoveryOptionsDialog = dialog
        dialog.setOnDismissListener {
            if (recoveryOptionsDialog === dialog) recoveryOptionsDialog = null
            selectedRecoveryOption = 0
        }
        dialog.setOnShowListener {
            dialog.listView.apply {
                isFocusable = true
                isFocusableInTouchMode = true
                choiceMode = android.widget.AbsListView.CHOICE_MODE_SINGLE
                selectedRecoveryOption = 0
                setItemChecked(selectedRecoveryOption, true)
                setSelection(selectedRecoveryOption)
                requestFocus()
            }
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                isFocusable = true
                isFocusableInTouchMode = true
                setOnClickListener { dialog.dismiss() }
            }
        }
        showOverlayDialog(dialog)
    }

    private fun promptOnlinePinReset() {
        val waiting = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
            .setTitle("Xin duyệt qua Telegram")
            .setMessage("Đang gửi yêu cầu đến nhóm gia đình. Sau khi được duyệt, TV sẽ mở giao diện nhập PIN mới. PIN chỉ nhập trên TV.")
            .setNegativeButton("Hủy", null)
            .setCancelable(true)
            .create()
        var approvalJob: Job? = null
        var cancellationSent = false
        var approvalResolved = false
        onlineApprovalDialog = waiting
        fun cancelApprovalRequest() {
            if (cancellationSent || approvalResolved) return
            cancellationSent = true
            approvalJob?.cancel()
            logger.info(tag, "Đã hủy yêu cầu chờ duyệt PIN qua Telegram trên TV.")
            scope.launch {
                runCatching { onOnlinePinResetCancelled() }
                    .onFailure { logger.warn(tag, "Không gửi được thông báo hủy yêu cầu lên Telegram: ${it.message}") }
            }
        }
        waiting.setOnCancelListener { cancelApprovalRequest() }
        waiting.setOnDismissListener {
            // Also cancel if the dialog is dismissed by any route other than Back/button.
            cancelApprovalRequest()
            if (onlineApprovalDialog === waiting) onlineApprovalDialog = null
        }
        waiting.setCanceledOnTouchOutside(false)
        waiting.setOnShowListener {
            waiting.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                isFocusable = true
                isFocusableInTouchMode = true
                requestFocus()
                setOnClickListener {
                    cancelApprovalRequest()
                    waiting.dismiss()
                }
            }
        }
        showOverlayDialog(waiting)
        approvalJob = scope.launch {
            val approval = onOnlinePinResetApproval()
            mainHandler.post {
                if (!waiting.isShowing) return@post
                if (!approval.isSuccess) {
                    approvalResolved = true
                    waiting.setTitle("Không thể hoàn tất yêu cầu")
                    waiting.setMessage(approval.exceptionOrNull()?.message ?: "Không gửi được yêu cầu khôi phục PIN.")
                    waiting.getButton(AlertDialog.BUTTON_NEGATIVE)?.text = "Đóng"
                    waiting.getButton(AlertDialog.BUTTON_NEGATIVE)?.setOnClickListener { waiting.dismiss() }
                    waiting.setOnCancelListener(null)
                    // A status/notification dialog must never remain stuck over the lock screen.
                    mainHandler.postDelayed({ if (waiting.isShowing) waiting.dismiss() }, STATUS_DIALOG_AUTO_DISMISS_MS)
                    return@post
                }
                approvalResolved = true
                waiting.dismiss()
                if (!hasPinCached) {
                    // Telegram approval is sufficient when this TV has no local PIN configured.
                    // Do not force the family to create a PIN just to dismiss a phone-only lock.
                    logger.info(tag, "Telegram đã duyệt mở khóa TV chưa cài PIN; gỡ màn hình khóa.")
                    hide()
                    onUnlockedByPin()
                    return@post
                }
                showDirectPinRequest(recovery = true) { pin, result ->
                    if (result != "SUCCESS") {
                        showRecoveryError(
                            when (result) {
                                "EXPIRED" -> "Yêu cầu nhập PIN đã hết hạn."
                                "REPLACED" -> "Yêu cầu nhập PIN đã bị thay thế."
                                else -> "Đã hủy nhập PIN mới."
                            }
                        )
                    } else {
                        scope.launch {
                            val saved = onOnlinePinReset(pin.orEmpty())
                            mainHandler.post {
                                val message = saved.exceptionOrNull()?.message
                                    ?: "PIN mới đã được lưu trực tiếp trên TV."
                                val resultDialog = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
                                    .setTitle(if (saved.isSuccess) "Khôi phục PIN thành công" else "Không lưu được PIN")
                                    .setMessage(message)
                                    .setPositiveButton("Đóng", null)
                                    .create()
                                showOverlayDialog(resultDialog)
                                mainHandler.postDelayed(
                                    { if (resultDialog.isShowing) resultDialog.dismiss() },
                                    STATUS_DIALOG_AUTO_DISMISS_MS
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    /**
     * Shows a one-shot PIN change/recovery request initiated by an authorized Telegram user.
     * The PIN is entered and confirmed only on the TV; it is never sent to Telegram.
     */
    fun showDirectPinRequest(recovery: Boolean, onResult: (String?, String) -> Unit) {
        mainHandler.post {
            directPinCancel?.invoke()
            activePinPadDialog?.takeIf { it.isShowing }?.dismiss()
            var completed = false
            fun finish(pin: String?, result: String) {
                if (completed) return
                completed = true
                directPinTimeout?.let(mainHandler::removeCallbacks)
                directPinTimeout = null
                directPinCancel = null
                if (directPinDialog?.isShowing == true) directPinDialog = null
                onResult(pin, result)
            }
            directPinCancel = { finish(null, "REPLACED") }
            showPinSetupKeypad(
                title = if (recovery) "Khôi phục PIN qua Telegram" else "Đổi PIN qua Telegram",
                description = "Dùng remote chọn 4 số, nhấn OK rồi nhập lại để xác nhận. PIN chỉ được lưu trên TV."
            ) { pin -> finish(pin, if (pin == null) "CANCELLED" else "SUCCESS") }
            val dialog = activePinPadDialog ?: run {
                finish(null, "CANCELLED")
                return@post
            }
            directPinDialog = dialog
            val timeout = Runnable {
                if (dialog.isShowing) {
                    finish(null, "EXPIRED")
                    dialog.dismiss()
                }
            }
            directPinTimeout = timeout
            mainHandler.postDelayed(timeout, 5 * 60_000L)
        }
    }

    private fun showOfflineRecoveryDialog() {
        val codeInput = EditText(context).apply {
            hint = "Mã khôi phục 32 ký tự"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
            isSingleLine = true
        }
        val dialog = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
            .setTitle("Khôi phục PIN ngoại tuyến")
            .setMessage("Nhập mã khôi phục riêng đã lưu cho TV này.")
            .setView(codeInput).setNegativeButton("Hủy", null).setPositiveButton("Xác minh", null).create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val code = codeInput.text?.toString().orEmpty().trim().uppercase()
                scope.launch {
                    val valid = verifyRecoveryCode(code)
                    mainHandler.post {
                        if (!valid) codeInput.error = "Mã sai hoặc đang tạm khóa."
                        else { dialog.dismiss(); promptNewPinAfterRecovery(code) }
                    }
                }
            }
        }
        showRecoveryInputDialog(dialog)
    }

    private fun promptNewPinAfterRecovery(code: String) {
        showPinSetupKeypad(
            title = "Đặt PIN mới",
            description = "Chọn 4 chữ số bằng remote, nhấn OK rồi nhập lại PIN để xác nhận."
        ) { pin ->
            if (pin != null) scope.launch { onPinRecovered(code, pin) }
        }
    }

    /** Shared 3x4 virtual keypad matching the main TV lock screen. */
    private fun showPinSetupKeypad(
        title: String,
        description: String,
        onComplete: (String?) -> Unit
    ) {
            activePinPadDialog?.takeIf { it.isShowing }?.dismiss()
            activePinPadBuffer.clear()
            activePinPadFirstValue = ""
            activePinPadConfirming = false
            activePinPadIndex = 0
            activePinPadOnComplete = onComplete

            val density = context.resources.displayMetrics.density
            fun dp(v: Int) = (v * density + 0.5f).toInt()
            val mainFont = runCatching { ResourcesCompat.getFont(context, R.font.be_vietnam_pro) }.getOrNull()
            val monoFont = runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()
            val root = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding(dp(20), dp(8), dp(20), dp(8))
            }
            val step = TextView(context).apply {
                text = "PIN MỚI"
                textSize = 16f
                gravity = Gravity.CENTER
                setTextColor(Color.rgb(56, 189, 248))
                mainFont?.let { typeface = it }
            }
            val dotsRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                setPadding(0, dp(14), 0, dp(8))
            }
            val dots = (0 until 4).map {
                View(context).apply {
                    setBackgroundResource(R.drawable.bg_pin_dot_empty)
                    layoutParams = LinearLayout.LayoutParams(dp(20), dp(20)).apply {
                        marginStart = dp(10); marginEnd = dp(10)
                    }
                }.also(dotsRow::addView)
            }
            val error = TextView(context).apply {
                gravity = Gravity.CENTER
                textSize = 13f
                minHeight = dp(24)
                setTextColor(Color.rgb(252, 165, 165))
                mainFont?.let { typeface = it }
            }
            val grid = android.widget.GridLayout(context).apply {
                columnCount = 3
                rowCount = 4
                useDefaultMargins = false
            }
            val labels = listOf("1","2","3","4","5","6","7","8","9","Xóa","0","OK")
            val buttons = labels.mapIndexed { index, label ->
                Button(context).apply {
                    text = label
                    isAllCaps = false
                    isFocusable = true
                    isFocusableInTouchMode = true
                    textSize = if (index in 0..8 || index == 10) 21f else 15f
                    setTextColor(when (index) {
                        9 -> Color.rgb(252, 165, 165)
                        11 -> Color.rgb(56, 189, 248)
                        else -> Color.rgb(248, 250, 252)
                    })
                    setBackgroundResource(
                        if (index == 9 || index == 11) R.drawable.bg_pin_key_action else R.drawable.bg_pin_key
                    )
                    typeface = if (index in 0..8 || index == 10) monoFont ?: typeface else mainFont ?: typeface
                    layoutParams = android.widget.GridLayout.LayoutParams().apply {
                        width = dp(82); height = dp(56)
                        setMargins(dp(5), dp(5), dp(5), dp(5))
                        rowSpec = android.widget.GridLayout.spec(index / 3)
                        columnSpec = android.widget.GridLayout.spec(index % 3)
                    }
                    setOnClickListener {
                        activePinPadIndex = index
                        selectPinPadButtonLocked(index)
                        activatePinPadKeyLocked()
                    }
                }.also(grid::addView)
            }
            root.addView(step)
            root.addView(dotsRow)
            root.addView(error, LinearLayout.LayoutParams(dp(280), LinearLayout.LayoutParams.WRAP_CONTENT))
            root.addView(grid)

            val dialog = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
                .setTitle(title)
                .setMessage(description)
                .setView(root)
                .setNegativeButton("Hủy", null)
                .create()
            activePinPadDialog = dialog
            activePinPadButtons = buttons
            activePinPadDots = dots
            activePinPadError = error
            activePinPadStep = step
            dialog.setOnShowListener {
                dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
                    isFocusable = true
                    isFocusableInTouchMode = true
                    setOnClickListener { dialog.cancel() }
                }
                selectPinPadButtonLocked(0)
            }
            dialog.setOnCancelListener {
                if (activePinPadDialog === dialog) clearPinPadStateLocked()
                onComplete(null)
            }
            dialog.setOnDismissListener {
                if (directPinDialog === dialog) directPinDialog = null
                if (activePinPadDialog === dialog) clearPinPadStateLocked()
            }
            showOverlayDialog(dialog)
    }

    private fun clearPinPadStateLocked() {
        activePinPadDialog = null
        activePinPadButtons = emptyList()
        activePinPadDots = emptyList()
        activePinPadError = null
        activePinPadStep = null
        activePinPadOnComplete = null
        activePinPadBuffer.clear()
        activePinPadFirstValue = ""
        activePinPadConfirming = false
    }

    private fun selectPinPadButtonLocked(index: Int) {
        if (activePinPadButtons.isEmpty()) return
        activePinPadIndex = index.coerceIn(0, 11)
        activePinPadButtons.forEachIndexed { i, button -> button.isSelected = i == activePinPadIndex }
        activePinPadButtons.getOrNull(activePinPadIndex)?.requestFocus()
    }

    private fun handlePinPadKeyLocked(keyCode: Int, repeatCount: Int) {
        when (keyCode) {
            KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_ESCAPE -> activePinPadDialog?.cancel()
            KeyEvent.KEYCODE_DPAD_LEFT -> if (activePinPadIndex % 3 > 0) selectPinPadButtonLocked(activePinPadIndex - 1)
            KeyEvent.KEYCODE_DPAD_RIGHT -> if (activePinPadIndex % 3 < 2) selectPinPadButtonLocked(activePinPadIndex + 1)
            KeyEvent.KEYCODE_DPAD_UP -> if (activePinPadIndex >= 3) selectPinPadButtonLocked(activePinPadIndex - 3)
            KeyEvent.KEYCODE_DPAD_DOWN -> if (activePinPadIndex < 9) selectPinPadButtonLocked(activePinPadIndex + 3)
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER ->
                if (repeatCount == 0) activatePinPadKeyLocked()
        }
    }

    private fun activatePinPadKeyLocked() {
        val error = activePinPadError ?: return
        val step = activePinPadStep ?: return
        when (activePinPadIndex) {
            in 0..8 -> if (activePinPadBuffer.length < 4) activePinPadBuffer.append(('1'.code + activePinPadIndex).toChar())
            9 -> if (activePinPadBuffer.isNotEmpty()) activePinPadBuffer.deleteCharAt(activePinPadBuffer.lastIndex)
            10 -> if (activePinPadBuffer.length < 4) activePinPadBuffer.append('0')
            11 -> {
                if (activePinPadBuffer.length != 4) {
                    error.text = "Vui lòng nhập đủ 4 chữ số."
                    return
                }
                if (!activePinPadConfirming) {
                    activePinPadFirstValue = activePinPadBuffer.toString()
                    activePinPadBuffer.clear()
                    activePinPadConfirming = true
                    step.text = "XÁC NHẬN PIN"
                    error.text = ""
                    updatePinPadDots()
                    return
                }
                if (activePinPadBuffer.toString() != activePinPadFirstValue) {
                    activePinPadBuffer.clear()
                    activePinPadFirstValue = ""
                    activePinPadConfirming = false
                    step.text = "PIN MỚI"
                    error.text = "Hai lần nhập PIN không trùng nhau. Hãy nhập lại."
                    updatePinPadDots()
                    return
                }
                val pin = activePinPadFirstValue
                val callback = activePinPadOnComplete
                activePinPadOnComplete = null
                callback?.invoke(pin)
                activePinPadDialog?.dismiss()
                return
            }
        }
        error.text = ""
        updatePinPadDots()
    }

    private fun updatePinPadDots() {
        activePinPadDots.forEachIndexed { index, dot ->
            dot.setBackgroundResource(
                if (index < activePinPadBuffer.length) R.drawable.bg_pin_dot_filled
                else R.drawable.bg_pin_dot_empty
            )
        }
    }

    private fun showRecoveryError(message: String) {
        mainHandler.post {
            val dialog = AlertDialog.Builder(ContextThemeWrapper(context, android.R.style.Theme_Material_Dialog_Alert))
                .setMessage(message).setPositiveButton("Đóng", null).create()
            showOverlayDialog(dialog)
            mainHandler.postDelayed(
                { if (dialog.isShowing) dialog.dismiss() },
                STATUS_DIALOG_AUTO_DISMISS_MS
            )
        }
    }

    private fun isInCooldown(): Boolean = SystemClock.elapsedRealtime() < cooldownUntilElapsedMs

    private fun startCooldown(view: View) {
        cooldownUntilElapsedMs = SystemClock.elapsedRealtime() + COOLDOWN_SECONDS * 1000L
        cooldownJob?.cancel()
        cooldownJob = scope.launch {
            for (sec in COOLDOWN_SECONDS downTo 1) {
                mainHandler.post {
                    if (lockContentView === view) {
                        view.findViewById<TextView>(R.id.lock_pin_error)?.text =
                            context.getString(R.string.tv_lock_cooldown, sec)
                    }
                }
                delay(1000L)
            }
            mainHandler.post {
                wrongAttempts = 0
                cooldownUntilElapsedMs = 0L
                if (lockContentView === view) {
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
        private const val LOCK_IDLE_STANDBY_MS = 5 * 60_000L
        private const val MAX_ATTEMPTS = 5
        private const val COOLDOWN_SECONDS = 30
        private const val STATUS_DIALOG_AUTO_DISMISS_MS = 4_000L
    }
}
