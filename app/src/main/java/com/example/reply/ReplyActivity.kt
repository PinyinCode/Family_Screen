package com.example.reply

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.MediaPlayer
import android.os.Bundle
import android.speech.RecognizerIntent
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.example.FamilyScreenApp
import com.example.ui.components.tvFocusRing
import com.example.ui.theme.FamilyScreenTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.File

/** Màn hình trả lời tin Telegram: câu có sẵn, ghi âm, hoặc nói thành chữ. */
class ReplyActivity : ComponentActivity() {
    private sealed interface Step {
        data object Choose : Step
        data class Recording(val secondsLeft: Int) : Step
        data class ReviewVoice(val file: File, val seconds: Int) : Step
        data class ReviewText(val text: String) : Step
        data object Sending : Step
    }

    private var step by mutableStateOf<Step>(Step.Choose)
    private var notice by mutableStateOf("")
    private var original by mutableStateOf("")

    private val app get() = application as FamilyScreenApp
    private val recorder by lazy { VoiceRecorder(this) }
    private var recordingJob: Job? = null
    private var idleJob: Job? = null
    private var player: MediaPlayer? = null
    private var stopRequested = false
    private var waitingForSystemScreen = false

    private val askMicrophone = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        waitingForSystemScreen = false
        if (granted) record() else notice = "Chưa được cấp quyền micro."
    }

    private val speechToText = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        waitingForSystemScreen = false
        val text = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.trim()
        if (text.isNullOrBlank()) notice = "Chưa nghe rõ, con thử lại nhé."
        else step = Step.ReviewText(text.take(500))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        original = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
        setContent { FamilyScreenTheme { Screen() } }
        restartIdleTimer()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        original = intent.getStringExtra(EXTRA_MESSAGE).orEmpty()
    }

    override fun onUserInteraction() {
        super.onUserInteraction()
        restartIdleTimer()
    }

    // Không ai bấm gì thì tự đóng để tivi xem tiếp.
    private fun restartIdleTimer() {
        idleJob?.cancel()
        idleJob = lifecycleScope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (step !is Step.Recording && step !is Step.Sending && !waitingForSystemScreen) finish()
        }
    }

    override fun onStop() {
        super.onStop()
        // Bấm Home hoặc TV bị khóa: đóng luôn, không ghi âm ngầm.
        if (!waitingForSystemScreen) finish()
    }

    override fun onDestroy() {
        recordingJob?.cancel()
        recorder.stop()
        player?.release()
        app.overlayManager.onReplyScreenClosed()
        super.onDestroy()
    }

    private fun startVoice() {
        notice = ""
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            record()
        } else {
            waitingForSystemScreen = true
            askMicrophone.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    private fun record() {
        if (!recorder.start()) {
            notice = "TV này không cho ứng dụng ghi âm."
            return
        }
        stopRequested = false
        recordingJob = lifecycleScope.launch {
            var loudest = 0
            var ticks = 0
            while (ticks < MAX_SECONDS * 5 && !stopRequested) {
                step = Step.Recording(MAX_SECONDS - ticks / 5)
                delay(200L)
                loudest = maxOf(loudest, recorder.amplitude())
                ticks++
            }
            val file = recorder.stop()
            if (file == null || loudest < SILENCE_LEVEL) {
                file?.delete()
                notice = "TV không thu được tiếng. Hãy thử nút nói thành chữ hoặc chọn câu có sẵn."
                step = Step.Choose
            } else {
                step = Step.ReviewVoice(file, maxOf(1, ticks / 5))
            }
            restartIdleTimer()
        }
    }

    private fun play(file: File) {
        player?.release()
        player = runCatching {
            MediaPlayer().apply {
                setDataSource(file.absolutePath)
                prepare()
                start()
            }
        }.getOrNull()
    }

    private fun dictate() {
        notice = ""
        val request = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
        try {
            waitingForSystemScreen = true
            speechToText.launch(request)
        } catch (e: ActivityNotFoundException) {
            waitingForSystemScreen = false
            notice = "TV này không hỗ trợ nói thành chữ."
        }
    }

    private fun send(action: suspend (TvReplySender) -> String?) {
        val previous = step
        step = Step.Sending
        notice = ""
        idleJob?.cancel()
        player?.release()
        player = null
        lifecycleScope.launch {
            val error = action(TvReplySender(app))
            if (error == null) {
                Toast.makeText(applicationContext, "Đã gửi cho bố mẹ", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                notice = "Chưa gửi được: $error"
                step = previous
                restartIdleTimer()
            }
        }
    }

    @Composable
    private fun Screen() {
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0xCC060B16)),
            contentAlignment = Alignment.Center
        ) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier.width(520.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text("Trả lời bố mẹ", style = MaterialTheme.typography.headlineMedium)
                    Text(
                        original,
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 3,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (notice.isNotBlank()) Text(notice, color = MaterialTheme.colorScheme.error)
                    when (val current = step) {
                        Step.Choose -> {
                            QUICK_REPLIES.forEachIndexed { index, reply ->
                                Choice(reply, focusFirst = index == 0) { send { it.sendText(reply) } }
                            }
                            Choice("🎤 Ghi âm giọng nói", filled = true) { startVoice() }
                            Choice("🗣 Nói thành chữ") { dictate() }
                            Choice("Đóng") { finish() }
                        }
                        is Step.Recording -> {
                            Text(
                                "Đang ghi âm… còn ${current.secondsLeft} giây. Con nói vào micro nhé.",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Choice("Xong", filled = true, focusFirst = true) { stopRequested = true }
                        }
                        is Step.ReviewVoice -> {
                            Text("Đã ghi ${current.seconds} giây.", style = MaterialTheme.typography.titleMedium)
                            Choice("Gửi cho bố mẹ", filled = true, focusFirst = true) {
                                send { it.sendVoice(current.file, current.seconds) }
                            }
                            Choice("Nghe lại") { play(current.file) }
                            Choice("Ghi lại") { startVoice() }
                            Choice("Đóng") { finish() }
                        }
                        is Step.ReviewText -> {
                            Text("“${current.text}”", style = MaterialTheme.typography.titleMedium)
                            Choice("Gửi cho bố mẹ", filled = true, focusFirst = true) {
                                send { it.sendText(current.text) }
                            }
                            Choice("Nói lại") { dictate() }
                            Choice("Đóng") { finish() }
                        }
                        Step.Sending -> Text("Đang gửi…", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }

    @Composable
    private fun Choice(label: String, filled: Boolean = false, focusFirst: Boolean = false, onClick: () -> Unit) {
        val requester = remember { FocusRequester() }
        val modifier = Modifier
            .focusRequester(requester)
            .tvFocusRing()
            .fillMaxWidth()
            .heightIn(min = 48.dp)
        if (filled) {
            Button(onClick = onClick, modifier = modifier) { Text(label, style = MaterialTheme.typography.titleMedium) }
        } else {
            OutlinedButton(onClick = onClick, modifier = modifier) { Text(label, style = MaterialTheme.typography.titleMedium) }
        }
        if (focusFirst) LaunchedEffect(label) { runCatching { requester.requestFocus() } }
    }

    companion object {
        private const val EXTRA_MESSAGE = "message"
        private const val MAX_SECONDS = 30
        private const val SILENCE_LEVEL = 200
        private const val IDLE_TIMEOUT_MS = 60_000L
        private val QUICK_REPLIES = listOf(
            "Con biết rồi ạ",
            "Cho con 5 phút nữa",
            "Con làm bài xong rồi",
            "Bố mẹ gọi cho con nhé"
        )

        fun intent(context: Context, message: String): Intent =
            Intent(context, ReplyActivity::class.java)
                .putExtra(EXTRA_MESSAGE, message)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
