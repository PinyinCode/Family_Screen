package com.example.reply

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.example.FamilyScreenApp
import com.example.ui.theme.FamilyScreenTheme
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Màn hình trả lời Telegram bằng bàn phím TV và micro tích hợp trong bàn phím (nếu có). */
class ReplyActivity : ComponentActivity() {
    private enum class Step { Type, Sending }

    private var step by mutableStateOf(Step.Type)
    private var notice by mutableStateOf("")
    private var original by mutableStateOf("")
    private var replyText by mutableStateOf("")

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
        restartIdleTimer()
    }

    private fun restartIdleTimer() {
        idleJob?.cancel()
        idleJob = lifecycleScope.launch {
            delay(IDLE_TIMEOUT_MS)
            if (step != Step.Sending) finish()
        }
    }

    override fun onStop() {
        super.onStop()
        finish()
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
        val density = LocalDensity.current
        val imeInsets = WindowInsets.ime
        val textFocus = remember { FocusRequester() }
        val sendFocus = remember { FocusRequester() }
        val sendInteraction = remember { MutableInteractionSource() }
        val sendFocused by sendInteraction.collectIsFocusedAsState()
        BackHandler(enabled = step != Step.Sending) { finish() }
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
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (notice.isNotBlank()) {
                        Text(notice, color = MaterialTheme.colorScheme.error)
                    }
                    when (step) {
                        Step.Type -> {
                            Text("Nhập câu trả lời", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Nếu bàn phím có biểu tượng micro, con có thể chọn để đọc lời nói thành chữ.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            OutlinedTextField(
                                value = replyText,
                                onValueChange = { replyText = it.take(500) },
                                modifier = Modifier.fillMaxWidth().focusRequester(textFocus),
                                label = { Text("Nội dung") },
                                placeholder = { Text("Nhập hoặc dùng micro trên bàn phím…") },
                                singleLine = false,
                                minLines = 2,
                                maxLines = 4,
                                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                                keyboardActions = KeyboardActions(onDone = { keyboard?.hide() })
                            )
                            Button(
                                onClick = { send(replyText) },
                                enabled = replyText.isNotBlank(),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .focusRequester(sendFocus)
                                    .border(
                                        width = if (sendFocused) 2.dp else 0.dp,
                                        color = Color.Red,
                                        shape = MaterialTheme.shapes.small
                                    ),
                                interactionSource = sendInteraction
                            ) {
                                Text("Gửi", style = MaterialTheme.typography.titleMedium)
                            }
                            LaunchedEffect(step) {
                                textFocus.requestFocus()
                                keyboard?.show()
                                var keyboardWasVisible = false
                                snapshotFlow { imeInsets.getBottom(density) }
                                    .collect { imeBottom ->
                                        if (imeBottom > 0) {
                                            keyboardWasVisible = true
                                        } else if (keyboardWasVisible) {
                                            sendFocus.requestFocus()
                                        }
                                    }
                            }
                        }
                        Step.Sending -> Text("Đang gửi…", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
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