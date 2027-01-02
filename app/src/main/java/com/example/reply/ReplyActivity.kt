package com.example.reply

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.FamilyScreenApp
import com.example.ui.components.tvFocusRing
import com.example.ui.theme.FamilyScreenTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Màn hình trả lời Telegram bằng câu xác nhận, giọng nói hoặc bàn phím TV. */
class ReplyActivity : ComponentActivity() {
    private enum class Step { Choose, Type, Sending }

    private var step by mutableStateOf(Step.Choose)
    private var notice by mutableStateOf("")
    private var original by mutableStateOf("")
    private var replyText by mutableStateOf("")
    private var waitingForSpeech = false

    private val speechLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        waitingForSpeech = false
        val spokenText = if (result.resultCode == RESULT_OK) {
            result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()?.trim().orEmpty()
        } else {
            ""
        }
        if (spokenText.isNotBlank()) {
            replyText = spokenText.take(500)
            notice = "Đã nhận dạng. Con có thể sửa nội dung trước khi gửi."
            step = Step.Type
        } else {
            notice = "Chưa nhận được nội dung giọng nói. Con có thể thử lại hoặc nhập bằng bàn phím."
            step = Step.Choose
        }
        restartIdleTimer()
    }

    private val app get() = application as FamilyScreenApp
    private var idleJob: Job? = null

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
        if (!waitingForSpeech) restartIdleTimer()
    }

    private fun restartIdleTimer() {
        idleJob?.cancel()
        if (waitingForSpeech) return
        idleJob = lifecycleScope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (step != Step.Sending) finish()
        }
    }

    private fun startVoiceInput() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_PREFERENCE, "vi-VN")
            putExtra(RecognizerIntent.EXTRA_ONLY_RETURN_LANGUAGE_PREFERENCE, false)
            putExtra(RecognizerIntent.EXTRA_PROMPT, "Hãy nói nội dung muốn gửi cho bố mẹ")
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        waitingForSpeech = true
        idleJob?.cancel()
        try {
            speechLauncher.launch(intent)
        } catch (_: ActivityNotFoundException) {
            waitingForSpeech = false
            notice = "TV không có dịch vụ nhận dạng giọng nói. Con hãy nhập bằng bàn phím."
            restartIdleTimer()
        } catch (_: Exception) {
            waitingForSpeech = false
            notice = "Không mở được nhận dạng giọng nói trên TV. Con hãy nhập bằng bàn phím."
            restartIdleTimer()
        }
    }

    override fun onStop() {
        super.onStop()
        if (!waitingForSpeech) finish()
    }

    override fun onDestroy() {
        idleJob?.cancel()
        app.overlayManager.onReplyScreenClosed()
        super.onDestroy()
    }

    private fun send(text: String) {
        val clean = text.trim()
        if (clean.isEmpty()) {
            notice = "Con hãy nhập nội dung trước khi gửi."
            return
        }
        step = Step.Sending
        notice = ""
        idleJob?.cancel()
        lifecycleScope.launch {
            val error = TvReplySender(app).sendText(clean)
            if (error == null) {
                Toast.makeText(applicationContext, "Đã gửi cho bố mẹ", Toast.LENGTH_SHORT).show()
                finish()
            } else {
                notice = "Chưa gửi được: $error"
                step = Step.Type
                restartIdleTimer()
            }
        }
    }

    @Composable
    private fun Screen() {
        val keyboard = LocalSoftwareKeyboardController.current
        val textFocus = remember { FocusRequester() }
        Box(
            modifier = Modifier.fillMaxSize().background(Color(0xCC060B16)),
            contentAlignment = Alignment.Center
        ) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface) {
                Column(
                    modifier = Modifier.width(520.dp).verticalScroll(rememberScrollState()).padding(24.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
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
                    when (step) {
                        Step.Choose -> {
                            Choice("Đã nhận được", filled = true, focusFirst = true) { send("Đã nhận được") }
                            Choice("Nhập bằng giọng nói") { startVoiceInput() }
                            Choice("Nhập bằng bàn phím") {
                                replyText = ""
                                step = Step.Type
                            }
                            Choice("Đóng") { finish() }
                        }
                        Step.Type -> {
                            Text("Nhập câu trả lời", style = MaterialTheme.typography.titleMedium)
                            OutlinedTextField(
                                value = replyText,
                                onValueChange = { replyText = it.take(500) },
                                modifier = Modifier.fillMaxWidth().focusRequester(textFocus),
                                label = { Text("Nội dung") },
                                placeholder = { Text("Dùng bàn phím TV để nhập…") },
                                singleLine = false,
                                minLines = 2,
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { send(replyText) })
                            )
                            Choice("Gửi cho bố mẹ", filled = true) { send(replyText) }
                            Choice("Quay lại") {
                                keyboard?.hide()
                                step = Step.Choose
                            }
                            LaunchedEffect(step) {
                                textFocus.requestFocus()
                                keyboard?.show()
                            }
                        }
                        Step.Sending -> Text("Đang gửi…", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }

    @Composable
    private fun Choice(
        label: String,
        filled: Boolean = false,
        focusFirst: Boolean = false,
        onClick: () -> Unit
    ) {
        val requester = remember { FocusRequester() }
        val modifier = Modifier
            .focusRequester(requester)
            .tvFocusRing()
            .fillMaxWidth()
            .heightIn(min = 48.dp)
        if (filled) {
            Button(onClick = onClick, modifier = modifier) {
                Text(label, style = MaterialTheme.typography.titleMedium)
            }
        } else {
            OutlinedButton(onClick = onClick, modifier = modifier) {
                Text(label, style = MaterialTheme.typography.titleMedium)
            }
        }
        if (focusFirst) LaunchedEffect(label) { runCatching { requester.requestFocus() } }
    }

    companion object {
        private const val EXTRA_MESSAGE = "message"
        private const val IDLE_TIMEOUT_MS = 60_000L

        fun intent(context: Context, message: String): Intent =
            Intent(context, ReplyActivity::class.java)
                .putExtra(EXTRA_MESSAGE, message)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}