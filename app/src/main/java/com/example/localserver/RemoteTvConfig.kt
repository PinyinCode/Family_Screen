package com.example.localserver

import com.example.FamilyScreenApp
import com.example.data.local.PinSecurity
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject

/**
 * Cho bố mẹ nhập cấu hình dài (máy chủ, Telegram) trên điện thoại cùng Wi-Fi.
 * Luôn đòi PIN bố mẹ; API Hash và Bot Token chỉ ghi vào TV, không bao giờ trả ra ngoài.
 */
class RemoteTvConfig(private val app: FamilyScreenApp) {
    data class Reply(val status: Int, val body: JSONObject)

    private var wrongPinCount = 0
    private var blockedUntilMs = 0L

    /** Trả null nếu PIN đúng; sai 5 lần thì khóa 60 giây. */
    @Synchronized
    private fun checkPin(pin: String): Reply? {
        val settings = kotlinx.coroutines.runBlocking { app.settingsStore.getSnapshot() }
        if (!settings.hasLockPin) {
            return error(403, "Hãy đặt mã PIN 4 số trên TV trước (Cài đặt → Khóa trẻ em).")
        }
        if (System.currentTimeMillis() < blockedUntilMs) {
            return error(429, "Nhập sai PIN nhiều lần. Thử lại sau 1 phút.")
        }
        if (!PinSecurity.verifyPin(pin, settings.tvLockPinSalt, settings.tvLockPinHash)) {
            if (++wrongPinCount >= 5) {
                wrongPinCount = 0
                blockedUntilMs = System.currentTimeMillis() + 60_000L
            }
            return error(403, "Mã PIN chưa đúng.")
        }
        wrongPinCount = 0
        return null
    }

    fun read(request: JSONObject): Reply {
        checkPin(request.optString("pin"))?.let { return it }
        val settings = kotlinx.coroutines.runBlocking { app.settingsStore.getSnapshot() }
        return Reply(
            200,
            JSONObject()
                .put("serverUrl", settings.serverUrl)
                .put("groupId", settings.telegramDirectGroupId)
                .put("userIds", settings.telegramDirectAllowedUserIds)
                .put("apiConfigured", settings.telegramDirectApiConfigured)
                .put("botTokenConfigured", app.telegramDirectSecretStore.hasBotToken())
        )
    }

    /** Chỉ lưu những mục được gửi lên; mục nào lỗi thì báo riêng, các mục khác vẫn lưu. */
    fun save(request: JSONObject): Reply {
        checkPin(request.optString("pin"))?.let { return it }
        val saved = JSONArray()
        val errors = JSONArray()
        fun attempt(label: String, block: suspend () -> Unit) {
            runCatching { kotlinx.coroutines.runBlocking { block() } }
                .onSuccess { saved.put(label) }
                .onFailure { errors.put("$label: ${it.message ?: "không lưu được"}") }
        }

        if (request.has("serverUrl")) attempt("Địa chỉ máy chủ") {
            val url = request.optString("serverUrl").trim()
            require(url.isEmpty() || url.matches(Regex("https?://\\S+"))) { "phải bắt đầu bằng https://" }
            app.settingsStore.updateServerUrl(url)
        }
        if (request.has("apiId") || request.has("apiHash")) attempt("API ID và API Hash") {
            app.telegramDirectSecretStore.saveApiCredentials(
                request.optString("apiId"),
                request.optString("apiHash")
            )
            app.settingsStore.setTelegramDirectApiConfigured(true)
        }
        if (request.has("groupId") || request.has("userIds")) attempt("Quyền Telegram") {
            val current = app.settingsStore.getSnapshot()
            app.settingsStore.updateTelegramDirectAuthorization(
                if (request.has("groupId")) request.optString("groupId") else current.telegramDirectGroupId,
                if (request.has("userIds")) request.optString("userIds") else current.telegramDirectAllowedUserIds
            )
        }
        if (request.has("botToken")) attempt("Bot Token") {
            val token = request.optString("botToken").trim()
            require(token.matches(Regex("[0-9]{5,15}:[A-Za-z0-9_-]{20,}"))) { "không đúng định dạng" }
            verifyBot(token)
            app.telegramDirectSecretStore.saveBotToken(token)
            app.telegramGatewayCoordinator.onBotTokenConfigured()
        }
        return Reply(200, JSONObject().put("saved", saved).put("errors", errors))
    }

    private fun verifyBot(token: String) {
        val request = Request.Builder().url("https://api.telegram.org/bot$token/getMe").get().build()
        // Không đưa lỗi mạng gốc ra ngoài vì có thể chứa token trong đường dẫn.
        val body = runCatching {
            OkHttpClient().newCall(request).execute().use { it.body?.string().orEmpty() }
        }.getOrElse { error("TV không kết nối được Telegram") }
        val json = JSONObject(body)
        check(json.optBoolean("ok") && json.optJSONObject("result")?.optBoolean("is_bot") == true) {
            "Telegram không xác thực được token này"
        }
    }

    private fun error(status: Int, message: String) = Reply(status, JSONObject().put("error", message))
}
