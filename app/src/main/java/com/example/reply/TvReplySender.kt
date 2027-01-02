package com.example.reply

import com.example.FamilyScreenApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.drinkless.tdlib.TdApi
import org.json.JSONObject
import kotlin.coroutines.resume

/** Gửi câu trả lời dạng văn bản vào nhóm Telegram. Ưu tiên Bot để bố mẹ nhận thông báo. */
class TvReplySender(private val app: FamilyScreenApp) {

    /** Trả null nếu gửi được, ngược lại là lời báo lỗi. */
    suspend fun sendText(text: String): String? {
        val (chatId, label) = target() ?: return "Chưa cấu hình Group ID Telegram."
        val full = "$label: $text"
        if (sendByBot(chatId, "sendMessage") { it.addFormDataPart("text", full) }) return null
        return sendBySession(chatId, TdApi.InputMessageText(TdApi.FormattedText(full, emptyArray()), null, true))
    }

    private suspend fun target(): Pair<Long, String>? {
        val settings = app.settingsStore.getSnapshot()
        val chatId = settings.telegramDirectGroupId.toLongOrNull() ?: return null
        return chatId to "📺 Trả lời từ \${settings.deviceName}"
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