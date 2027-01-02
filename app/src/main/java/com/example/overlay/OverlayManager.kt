package com.example.overlay

import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.TypedValue
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.res.ResourcesCompat
import coil.ImageLoader
import coil.request.ImageRequest
import com.example.R
import com.example.data.local.DiagnosticLogBuffer
import com.example.data.model.FamilyMessage
import com.example.data.model.MessagePriority
import com.example.data.model.OverlayPosition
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
import java.util.ArrayDeque
import java.util.Locale

data class OverlayDisplayOptions(
    val durationSeconds: Int = 30,
    val position: OverlayPosition = OverlayPosition.CENTER,
    val allowFocusForImportant: Boolean = false,
    val turnOffTvAfter: Boolean = false,
    val lockTvAfter: Boolean = false
)

class OverlayManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogBuffer,
    private val imageLoader: ImageLoader,
    private val onMessageDisplayed: (FamilyMessage) -> Unit,
    private val onClosedByRemote: (FamilyMessage) -> Unit = {},
    private val onLockRequestedAfterCountdown: (standby: Boolean) -> Unit = {},
    private val onStandbyRequestedAfterCountdown: () -> Unit = {
        TvPowerAccessibilityService.stopTvOrGoHome(context)
    },
    private val onReplyRequested: (FamilyMessage) -> Unit = {}
) {
    private val tag = "FS_OVERLAY"
    private val MIN_VISIBLE_MS = 2_000L
    private val mainHandler = Handler(Looper.getMainLooper())
    private val windowManager = context.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val queue = ArrayDeque<Pair<FamilyMessage, OverlayDisplayOptions>>()

    private val _isShowing = MutableStateFlow(false)
    val isShowing: StateFlow<Boolean> = _isShowing.asStateFlow()

    private var currentView: View? = null
    private var currentMessageId: String? = null
    private var autoDismissJob: Job? = null

    // Set only while the message on screen may be closed with the TV remote.
    @Volatile
    private var remoteClosable: FamilyMessage? = null

    @Volatile
    private var shownAtElapsedMs = 0L

    fun isRemoteClosable(): Boolean = remoteClosable != null

    // Đang mở màn hình trả lời: giữ tin kế tiếp trong hàng đợi để không đè lên.
    private var replyOpen = false

    fun onReplyScreenClosed() {
        mainHandler.post {
            replyOpen = false
            if (currentView == null && queue.isNotEmpty()) showNextLocked()
        }
    }

    fun closeByRemote(wantsReply: Boolean = false) {
        mainHandler.post {
            val message = remoteClosable ?: return@post
            // Ignore presses meant for the app underneath, made just as the message appeared.
            if (SystemClock.elapsedRealtime() - shownAtElapsedMs < MIN_VISIBLE_MS) return@post
            autoDismissJob?.cancel()
            removeCurrentViewLocked()
            onClosedByRemote(message)
            if (wantsReply && isReplyable(message)) {
                replyOpen = true
                onReplyRequested(message)
            } else if (queue.isNotEmpty()) {
                showNextLocked()
            }
        }
    }

    fun enqueue(message: FamilyMessage, options: OverlayDisplayOptions) {
        if (!PermissionHelper.canDrawOverlays(context)) {
            logger.warn(tag, "Không thể hiện overlay: thiếu quyền SYSTEM_ALERT_WINDOW — dùng Toast dự phòng")
            mainHandler.post {
                val preview = "${message.senderName}: ${message.body}".take(160)
                runCatching { Toast.makeText(context, preview, Toast.LENGTH_LONG).show() }
            }
            return
        }
        mainHandler.post {
            queue.addLast(message to options)
            logger.info(tag, "Xếp hàng overlay id=${message.id} (hàng đợi=${queue.size})")
            if (currentView == null && !replyOpen) {
                showNextLocked()
            }
        }
    }

    fun dismissCurrent(matchingId: String? = null) {
        mainHandler.post {
            if (matchingId != null && matchingId != currentMessageId) return@post
            autoDismissJob?.cancel()
            removeCurrentViewLocked()
            if (queue.isNotEmpty()) {
                showNextLocked()
            }
        }
    }

    fun clearAll() {
        mainHandler.post {
            queue.clear()
            autoDismissJob?.cancel()
            removeCurrentViewLocked()
        }
    }

    private fun isReplyable(message: FamilyMessage) = message.id.startsWith("tg-direct-")

    private fun showNextLocked() {
        val next = queue.pollFirst() ?: run {
            _isShowing.value = false
            return
        }
        val (message, options) = next
        if (!PermissionHelper.canDrawOverlays(context)) {
            logger.warn(tag, "Mất quyền overlay khi chuẩn bị hiển thị")
            _isShowing.value = false
            return
        }

        val safeDuration = options.durationSeconds.coerceIn(5, 3600)
        val themedContext = ContextThemeWrapper(context, R.style.Theme_MyApplication)
        val view = LayoutInflater.from(themedContext).inflate(R.layout.view_overlay_banner, null)
        bindView(view, message, safeDuration, options.turnOffTvAfter, options.lockTvAfter)

        val windowType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        } else {
            @Suppress("DEPRECATION")
            WindowManager.LayoutParams.TYPE_PHONE
        }

        // Full-screen non-focusable overlay: covers the TV screen for the parent-chosen duration
        // without hijacking or blocking the TV remote Back key.
        val flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            windowType,
            flags,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER
            windowAnimations = android.R.style.Animation_Dialog
        }

        try {
            view.alpha = 0f
            windowManager.addView(view, params)
            view.animate().alpha(1f).setDuration(240L).start()
            currentView = view
            currentMessageId = message.id
            _isShowing.value = true
            logger.info(
                tag,
                "Đã hiển thị overlay toàn màn hình id=${message.id} (${safeDuration}s, turnOff=${options.turnOffTvAfter}, lock=${options.lockTvAfter})"
            )
            // Important messages and ones that lock or turn off the TV stay until the timer ends.
            val closable = message.priority != MessagePriority.IMPORTANT &&
                !options.turnOffTvAfter && !options.lockTvAfter &&
                TvPowerAccessibilityService.isConnected()
            remoteClosable = message.takeIf { closable }
            shownAtElapsedMs = SystemClock.elapsedRealtime()
            if (closable) {
                view.findViewById<TextView>(R.id.overlay_turn_off_notice).apply {
                    text = if (isReplyable(message)) "Bấm OK để trả lời • Back để đóng"
                    else "Bấm OK hoặc Back trên điều khiển để đóng"
                    setTextColor(0xFFCBD5E1.toInt())
                    visibility = View.VISIBLE
                }
            }
            onMessageDisplayed(message)
            startCountdown(view, safeDuration, options.turnOffTvAfter, options.lockTvAfter)
        } catch (e: WindowManager.BadTokenException) {
            logger.error(tag, "Thiết bị từ chối cửa sổ overlay (BadTokenException)", e)
            currentView = null
            currentMessageId = null
            _isShowing.value = false
        } catch (e: SecurityException) {
            logger.error(tag, "Thiếu quyền hiển thị nổi từ hệ thống (SecurityException)", e)
            currentView = null
            currentMessageId = null
            _isShowing.value = false
        } catch (e: Exception) {
            logger.error(tag, "WindowManager.addView thất bại trên thiết bị này", e)
            currentView = null
            currentMessageId = null
            _isShowing.value = false
        }
    }

    private fun bindView(
        view: View,
        message: FamilyMessage,
        durationSeconds: Int,
        turnOffTvAfter: Boolean,
        lockTvAfter: Boolean
    ) {
        val cardView = view.findViewById<LinearLayout>(R.id.overlay_card)
        val senderText = view.findViewById<TextView>(R.id.overlay_sender)
        val watchDurationText = view.findViewById<TextView>(R.id.overlay_watch_duration)
        val bodyText = view.findViewById<TextView>(R.id.overlay_body)
        val badgeText = view.findViewById<TextView>(R.id.overlay_important_badge)
        val countdownText = view.findViewById<TextView>(R.id.overlay_countdown)
        val turnOffNotice = view.findViewById<TextView>(R.id.overlay_turn_off_notice)
        val imageView = view.findViewById<ImageView>(R.id.overlay_image)

        cardView.setBackgroundResource(
            if (message.priority == MessagePriority.IMPORTANT || turnOffTvAfter || lockTvAfter) {
                R.drawable.bg_overlay_card_important
            } else {
                R.drawable.bg_overlay_card
            }
        )

        runCatching { ResourcesCompat.getFont(context, R.font.be_vietnam_pro) }.getOrNull()?.let { tf ->
            senderText.typeface = tf
            watchDurationText.typeface = tf
            bodyText.typeface = tf
            badgeText.typeface = tf
            turnOffNotice.typeface = tf
        }
        runCatching { ResourcesCompat.getFont(context, R.font.jetbrains_mono) }.getOrNull()?.let { tf ->
            countdownText.typeface = tf
        }

        senderText.text = message.senderName
        val formattedWatch = WatchSessionTracker.formatDurationVi(WatchSessionTracker.getCurrentSessionDurationMs())
        watchDurationText.text = context.getString(R.string.overlay_watch_duration_format, formattedWatch)
        bodyText.text = message.body
        badgeText.visibility = if (message.priority == MessagePriority.IMPORTANT) View.VISIBLE else View.GONE
        when {
            lockTvAfter && turnOffTvAfter -> {
                turnOffNotice.text = context.getString(R.string.overlay_lock_and_off_notice)
                turnOffNotice.visibility = View.VISIBLE
            }
            lockTvAfter -> {
                turnOffNotice.text = context.getString(R.string.overlay_lock_notice)
                turnOffNotice.visibility = View.VISIBLE
            }
            turnOffTvAfter -> {
                turnOffNotice.text = context.getString(R.string.overlay_turn_off_notice)
                turnOffNotice.visibility = View.VISIBLE
            }
            else -> turnOffNotice.visibility = View.GONE
        }
        countdownText.text = formatCountdown(durationSeconds)

        val imageModel: Any? = message.localDrawableRes ?: message.imageUrl
        if (imageModel != null) {
            bodyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 30f)
            bodyText.maxLines = 4
            imageView.visibility = View.VISIBLE
            val request = ImageRequest.Builder(context)
                .data(imageModel)
                .size(1280, 960)
                .crossfade(true)
                .target(
                    onSuccess = { drawable -> imageView.setImageDrawable(drawable) },
                    onError = {
                        logger.warn(tag, "Không tải được ảnh overlay: $imageModel")
                        imageView.visibility = View.GONE
                        bodyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42f)
                        bodyText.maxLines = 6
                    }
                )
                .build()
            imageLoader.enqueue(request)
        } else {
            bodyText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 42f)
            bodyText.maxLines = 6
            imageView.visibility = View.GONE
        }
    }

    private fun formatCountdown(remainingSeconds: Int): String {
        return if (remainingSeconds >= 60) {
            val mins = remainingSeconds / 60
            val secs = remainingSeconds % 60
            val clock = String.format(Locale.US, "%02d:%02d", mins, secs)
            context.getString(R.string.overlay_countdown_clock_format, clock)
        } else {
            context.getString(R.string.overlay_countdown_format, remainingSeconds)
        }
    }

    private fun startCountdown(view: View, durationSeconds: Int, turnOffTvAfter: Boolean, lockTvAfter: Boolean) {
        val countdownText = view.findViewById<TextView>(R.id.overlay_countdown)
        autoDismissJob?.cancel()
        autoDismissJob = scope.launch {
            for (remaining in durationSeconds downTo 1) {
                mainHandler.post {
                    if (view === currentView) {
                        countdownText.text = formatCountdown(remaining)
                    }
                }
                delay(1000L)
            }
            mainHandler.post {
                if (view === currentView) {
                    removeCurrentViewLocked()
                    if (lockTvAfter) {
                        onLockRequestedAfterCountdown(turnOffTvAfter)
                    } else if (turnOffTvAfter) {
                        onStandbyRequestedAfterCountdown()
                        logger.info(tag, "Đã hết giờ thông báo — gửi lệnh tắt màn hình TV (Standby)")
                    } else {
                        showNextLocked()
                    }
                }
            }
        }
    }

    private fun removeCurrentViewLocked() {
        val view = currentView ?: return
        currentView = null
        currentMessageId = null
        remoteClosable = null
        _isShowing.value = false
        runCatching {
            windowManager.removeViewImmediate(view)
            logger.info(tag, "Đã đóng overlay")
        }.onFailure { err ->
            logger.warn(tag, "Lỗi gỡ overlay: ${err.message}")
        }
    }
}
