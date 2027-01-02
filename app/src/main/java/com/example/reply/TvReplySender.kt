package com.example.reply

import com.example.FamilyScreenApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import java.io.File
import kotlin.coroutines.resume

/**
 * Gửi câu trả lời vào nhóm Telegram. Ưu tiên Bot (nếu TV có Bot Token) để điện thoại bố mẹ
 * có thông báo, vì tin gửi bằng chính tài khoản của bố mẹ thì Telegram không báo.
 */
class TvReplySender(private val app: FamilyScreenApp) {

    /** Trả null nếu gửi được, ngược lại là lời báo lỗi. */
    suspend fun sendText(text: String): String? {
        val (chatId, label) = target() ?: return "Chưa cấu hình Group ID Telegram."
        val full = "$label: $text"
        if (sendByBot(chatId, "sendMessage") { it.addFormDataPart("text", full) }) return null
        return sendBySession(chatId, TdApi.InputMessageText(TdApi.FormattedText(full, emptyArray()), null, true))
    }

    suspend fun sendVoice(file: File, seconds: Int): String? {
        val (chatId, label) = target() ?: return "Chưa cấu hình Group ID Telegram."
        // Opus/OGG hiện thành tin thoại; máy Android cũ chỉ ghi được AAC nên gửi dạng âm thanh.
        val isOgg = file.extension == "ogg"
        val method = if (isOgg) "sendVoice" else "sendAudio"
        val sentByBot = sendByBot(chatId, method) {
            it.addFormDataPart("caption", label)
            it.addFormDataPart("duration", seconds.toString())
            it.addFormDataPart(
                if (isOgg) "voice" else "audio",
                file.name,
                file.asRequestBody((if (isOgg) "audio/ogg" else "audio/mp4").toMediaType())
            )
        }
        if (sentByBot) return null
        val caption = TdApi.FormattedText(label, emptyArray())
        val input = TdApi.InputFileLocal(file.absolutePath)
        val content = if (isOgg) {
            TdApi.InputMessageVoiceNote(TdApi.InputVoiceNote(input, seconds, ByteArray(0)), caption, null)
        } else {
            TdApi.InputMessageAudio(TdApi.InputAudio(input, null, seconds, "Tin thoại từ TV", ""), caption)
        }
        return sendBySession(chatId, content)
    }

    private suspend fun target(): Pair<Long, String>? {
        val settings = app.settingsStore.getSnapshot()
        val chatId = settings.telegramDirectGroupId.toLongOrNull() ?: return null
        // Bắt đầu bằng biểu tượng để TV khác không hiểu nhầm là lệnh theo tên TV.
        return chatId to "📺 Trả lời từ ${settings.deviceName}"
    }

    private suspend fun sendByBot(
        chatId: Long,
        method: String,
        fill: (MultipartBody.Builder) -> Unit
    ): Boolean = withContext(Dispatchers.IO) {
        val token = app.telegramDirectSecretStore.getBotToken() ?: return@withContext false
        runCatching {
            val body = MultipartBody.Builder().setType(MultipartBody.FORM)
                .addFormDataPart("chat_id", chatId.toString())
                .also(fill)
                .build()
            val request = Request.Builder().url("https://api.telegram.org/bot$token/$method").post(body).build()
            OkHttpClient().newCall(request).execute().use {
                JSONObject(it.body?.string().orEmpty()).optBoolean("ok")
            }
        }.getOrDefault(false)
    }

    private suspend fun sendBySession(chatId: Long, content: TdApi.InputMessageContent): String? =
        withTimeoutOrNull(20_000L) {
            suspendCancellableCoroutine<Result<Unit>> { continuation ->
                app.telegramDirectClient.sendToGroup(chatId, content) { error ->
                    if (continuation.isActive) {
                        continuation.resume(
                            if (error == null) Result.success(Unit) else Result.failure(Exception(error))
                        )
                    }
                }
            }
        }.let { result ->
            if (result == null) "Telegram không phản hồi, hãy thử lại."
            else result.exceptionOrNull()?.message
        }
}
