package com.example.telegramdirect

import android.content.Context
import com.example.FamilyScreenApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Bot API callback receiver for the selected Gateway TV.
 *
 * The TV's existing TDLib session remains the command receiver. This poller only turns
 * authorized Bot callback presses into signed-by-Telegram bot messages in the family group.
 */
class TelegramGatewayPoller(
    context: Context,
    private val app: FamilyScreenApp,
    private val scope: CoroutineScope
) {
    private val prefs = context.getSharedPreferences("telegram_gateway_poller", Context.MODE_PRIVATE)
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(40, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
    private val jsonType = "application/json; charset=utf-8".toMediaType()
    @Volatile private var job: Job? = null
    @Volatile private var stopping = false
    @Volatile private var botId = 0L
    @Volatile private var botToken = ""

    fun start() {
        prefs.edit().putBoolean("enabled", true).apply()
        startInternal()
    }

    fun startIfEnabled() {
        if (prefs.getBoolean("enabled", false)) startInternal()
    }

    private fun startInternal() {
        if (job?.isActive == true) return
        stopping = false
        job = scope.launch {
            while (isActive && !stopping && prefs.getBoolean("enabled", false)) {
                try {
                    pollLoop()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    app.logger.warn("FS_TG_GATEWAY", "Gateway gặp lỗi, sẽ tự thử kết nối lại: ${error.message}")
                    delay(10_000L)
                }
            }
        }
    }

    fun stop() {
        prefs.edit().putBoolean("enabled", false).apply()
        stopping = true
        job?.cancel()
        job = null
    }

    fun isRunning(): Boolean = job?.isActive == true

    private suspend fun pollLoop() {
        botToken = app.telegramDirectSecretStore.getBotToken().orEmpty()
        require(botToken.isNotBlank()) { "Chưa lưu Bot API Token trên TV Gateway." }
        val settings = app.settingsStore.getSnapshot()
        val groupId = settings.telegramDirectGroupId.toLongOrNull()
            ?: error("Chưa cấu hình Group ID Telegram trên TV Gateway.")
        val allowedUsers = settings.telegramDirectAllowedUserIds.split(",")
            .mapNotNull { it.trim().toLongOrNull() }.toSet()
        require(allowedUsers.isNotEmpty()) { "Chưa cấu hình Telegram User ID được phép." }

        val me = api("getMe", JSONObject()) as? JSONObject ?: error("Telegram không trả thông tin Bot.")
        botId = me.optLong("id")
        require(botId > 0L && me.optBoolean("is_bot")) { "Không xác minh được Bot ID." }
        app.settingsStore.updateTelegramDirectAuthorization(
            settings.telegramDirectGroupId,
            (allowedUsers + botId).joinToString(",")
        )
        app.logger.info("FS_TG_GATEWAY", "Gateway đã xác minh Bot ID $botId (@${me.optString("username")}).")
        val lastAnnounced = prefs.getLong("announced_bot_id", 0L)
        if (lastAnnounced != botId) {
            sendMessage(groupId, "Family Screen Gateway Bot ID: $botId\nHãy thêm ID này vào danh sách Telegram User ID được phép trên TẤT CẢ TV cần nhận lệnh Bot.")
            prefs.edit().putLong("announced_bot_id", botId).apply()
        }

        // Cache each authorized user's Render TV selection before Render can go offline.
        for (userId in allowedUsers) {
            val devices = fetchDevices(settings.serverUrl, userId) ?: continue
            for (i in 0 until devices.length()) {
                val device = devices.optJSONObject(i) ?: continue
                if (device.optBoolean("selected")) {
                    val selectedId = device.optString("deviceId")
                    if (selectedId.matches(Regex("TV-[A-Z0-9]{8}"))) {
                        prefs.edit().putString("target_$userId", selectedId).apply()
                    }
                    break
                }
            }
        }

        // Delete the Render webhook before long polling. Render observes the lease below
        // and will not reclaim it while this Gateway is alive.
        lease(settings.serverUrl, "acquire", botToken)
        api("deleteWebhook", JSONObject().put("drop_pending_updates", false))
        var offset = prefs.getLong("update_offset", 0L)
        var lastHeartbeat = 0L

        while (scope.isActive && !stopping) {
            val now = System.currentTimeMillis()
            if (now - lastHeartbeat > 25_000L) {
                runCatching { lease(settings.serverUrl, "heartbeat", botToken) }
                lastHeartbeat = now
            }
            val updates = try {
                api("getUpdates", JSONObject()
                    .put("offset", offset)
                    .put("timeout", 25)
                    .put("allowed_updates", JSONArray().put("message").put("callback_query")))
            } catch (error: Exception) {
                app.logger.warn("FS_TG_GATEWAY", "Polling lỗi, sẽ thử nhận lại webhook: ${error.message}")
                delay(5_000L)
                runCatching { lease(settings.serverUrl, "acquire", botToken) }
                runCatching { api("deleteWebhook", JSONObject().put("drop_pending_updates", false)) }
                continue
            }
            val array = updates as? JSONArray ?: JSONArray()
            for (i in 0 until array.length()) {
                val update = array.optJSONObject(i) ?: continue
                val updateId = update.optLong("update_id", -1L)
                if (updateId >= 0L) offset = updateId + 1L
                val callback = update.optJSONObject("callback_query")
                if (callback != null) {
                    handleCallback(callback, groupId, allowedUsers, settings.serverUrl)
                } else {
                    val message = update.optJSONObject("message")
                    if (message != null) handleMessage(message, groupId, allowedUsers, settings.serverUrl)
                }
                if (updateId >= 0L) prefs.edit().putLong("update_offset", offset).apply()
                if (stopping) break
            }
        }
    }

    private suspend fun handleMessage(message: JSONObject, groupId: Long, allowedUsers: Set<Long>, serverUrl: String) {
        val userId = message.optJSONObject("from")?.optLong("id") ?: return
        val chat = message.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id")
        val type = chat.optString("type")
        if (type != "private" && chatId != groupId) return
        // The TV's TDLib account replies in the family group. Forward a matching
        // pending status reply to the Bot chat that initiated the request.
        if (userId !in allowedUsers) {
            if (type == "group" || type == "supergroup") relayTvStatusReply(message, groupId)
            return
        }
        val messageDate = message.optLong("date", 0L)
        val nowSeconds = System.currentTimeMillis() / 1000L
        if (messageDate <= 0L || messageDate > nowSeconds + 30L || nowSeconds - messageDate > 120L) return
        val raw = message.optString("text").trim()
        if (raw.isBlank()) return
        val targetId = prefs.getString("target_$userId", null) ?: app.settingsStore.getSnapshot().deviceId
        val command = raw.replace(Regex("^/([a-zA-Z0-9_]+)@[^\\s]+"), "/$1")
        when {
            command == "/status" -> relayAction("status", targetId, groupId, chatId, "")
            command == "/tv" -> showDevicePicker(chatId, userId, serverUrl)
            command == "/settings" -> showSettings(chatId)
            command == "/mode" -> showMode(chatId)
            command == "/menu" || command == "/start" -> showMainMenu(chatId)
            command == "/history" || command == "/audit" -> sendMessage(chatId, "Lịch sử và nhật ký cần Render Server. Hãy chuyển về Render để xem.", renderKeyboard())
            command == "/lock" -> sendActionConfirmation(chatId, "lock", targetId)
            command == "/unlock" -> sendActionConfirmation(chatId, "unlock", targetId)
            command == "/standby" -> sendActionConfirmation(chatId, "standby", targetId)
            command == "/lockstandby" -> sendActionConfirmation(chatId, "lockstandby", targetId)
            command.startsWith("/send ") -> relayMessage(command.removePrefix("/send ").trim(), targetId, groupId, chatId)
            command.startsWith("/") && type != "private" -> Unit
            command.startsWith("/") -> sendMessage(chatId, "Lệnh hỗ trợ: /status, /lock, /unlock, /standby, /lockstandby, /send nội dung.")
            type == "private" -> relayMessage(command, targetId, groupId, chatId)
        }
    }

    private suspend fun sendActionConfirmation(chatId: Long, action: String, targetId: String) {
        if (!targetId.matches(Regex("TV-[A-Z0-9]{8}"))) {
            sendMessage(chatId, "Hãy chọn TV trước bằng menu Đổi TV.")
            return
        }
        sendMessage(chatId, "Xác nhận ${actionLabel(action)} trên TV $targetId?", JSONObject()
            .put("inline_keyboard", JSONArray().put(JSONArray()
                .put(JSONObject().put("text", "Xác nhận").put("callback_data", "fsconfirm:$action:$targetId"))
                .put(JSONObject().put("text", "Hủy").put("callback_data", "fscancel")))))
    }

    private suspend fun relayMessage(text: String, targetId: String, groupId: Long, replyChat: Long) {
        if (text.isBlank() || text.length > 500 || !targetId.matches(Regex("TV-[A-Z0-9]{8}"))) {
            sendMessage(replyChat, "Tin nhắn trống, quá dài hoặc chưa chọn TV.")
            return
        }
        runCatching { sendMessage(groupId, "/fs message $targetId $text") }
            .onSuccess { sendMessage(replyChat, "Đã chuyển tin nhắn đến $targetId.") }
            .onFailure { sendMessage(replyChat, "Không gửi được tin nhắn: ${it.message}") }
    }

    private suspend fun showDevicePicker(chatId: Long, userId: Long, serverUrl: String) {
        val devices = fetchDevices(serverUrl, userId)
        val rows = JSONArray()
        if (devices != null) {
            for (i in 0 until devices.length()) {
                val device = devices.optJSONObject(i) ?: continue
                val id = device.optString("deviceId")
                if (!id.matches(Regex("TV-[A-Z0-9]{8}"))) continue
                if (device.optBoolean("selected")) prefs.edit().putString("target_$userId", id).apply()
                val name = device.optString("deviceName", id)
                val state = if (device.optBoolean("online")) " · Online" else " · Offline"
                val selected = if (device.optBoolean("selected")) " ✓" else ""
                rows.put(JSONArray().put(JSONObject().put("text", (name + state + selected).take(60)).put("callback_data", "tv:$id")))
            }
        }
        if (rows.length() == 0) {
            val ownId = app.settingsStore.getSnapshot().deviceId
            rows.put(JSONArray().put(JSONObject().put("text", "Gateway hiện tại · $ownId").put("callback_data", "tv:$ownId")))
        }
        sendMessage(chatId, "Chọn TV đích cho các nút điều khiển Telegram:", JSONObject().put("inline_keyboard", rows))
    }

    private suspend fun fetchDevices(serverUrl: String, userId: Long): JSONArray? {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) return null
        val body = JSONObject().put("userId", userId.toString()).toString().toRequestBody(jsonType)
        val request = Request.Builder()
            .url("$base/api/telegram/gateway/devices")
            .header("X-FS-Gateway-Secret", sha256(botToken))
            .post(body)
            .build()
        return runCatching {
            http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use null
                JSONObject(response.body?.string().orEmpty()).optJSONArray("devices")
            }
        }.getOrNull()
    }

    private suspend fun showMainMenu(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "💬 Nhắn tin").put("callback_data", "compose")))
            .put(JSONArray().put(JSONObject().put("text", "📺 Trạng thái").put("callback_data", "status")))
            .put(JSONArray().put(JSONObject().put("text", "⚙️ Cài đặt").put("callback_data", "settings"))))
        sendMessage(chatId, "Family Screen · Telegram Redirect", keyboard)
    }

    private suspend fun showSettings(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "🔒 Khóa TV").put("callback_data", "ask:lock"))
                .put(JSONObject().put("text", "🔓 Mở khóa").put("callback_data", "ask:unlock")))
            .put(JSONArray().put(JSONObject().put("text", "🌙 Standby").put("callback_data", "ask:standby"))
                .put(JSONObject().put("text", "🔒 + Standby").put("callback_data", "ask:lockstandby")))
            .put(JSONArray().put(JSONObject().put("text", "📺 Đổi TV đích").put("callback_data", "picktv")))
            .put(JSONArray().put(JSONObject().put("text", "🔀 Chế độ điều khiển").put("callback_data", "controlmode")))
            .put(JSONArray().put(JSONObject().put("text", "⬅️ Menu chính").put("callback_data", "mainmenu"))))
        sendMessage(chatId, "Cài đặt Telegram Redirect:", keyboard)
    }

    private suspend fun showMode(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "↩️ Render Server").put("callback_data", "mode:render")))
            .put(JSONArray().put(JSONObject().put("text", "✓ Telegram Direct").put("callback_data", "mode:direct")))
            .put(JSONArray().put(JSONObject().put("text", "📡 Đổi Gateway (cần Render)").put("callback_data", "gatewaypick"))))
        sendMessage(chatId, "Chọn chế độ điều khiển:", keyboard)
    }

    private fun renderKeyboard(): JSONObject =
        JSONObject().put("inline_keyboard", JSONArray().put(JSONArray()
            .put(JSONObject().put("text", "Chuyển về Render").put("callback_data", "mode:render"))))

    private suspend fun handleCallback(
        callback: JSONObject,
        groupId: Long,
        allowedUsers: Set<Long>,
        serverUrl: String
    ) {
        val userId = callback.optJSONObject("from")?.optLong("id") ?: return
        val callbackId = callback.optString("id")
        val message = callback.optJSONObject("message")
        val chat = message?.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id")
        val chatType = chat.optString("type")
        if (userId !in allowedUsers || (chatType != "private" && chatId != groupId)) {
            answerCallback(callbackId, "Tài khoản hoặc nhóm chưa được cấp quyền.")
            return
        }
        // Telegram callback queries expire after a short time. Acknowledge before
        // any Render lookup or group relay so slow work cannot leave the button spinning.
        answerCallback(callbackId, "Đang xử lý…")
        val data = callback.optString("data")
        val targetKey = "target_$userId"
        val targetId = prefs.getString(targetKey, null) ?: app.settingsStore.getSnapshot().deviceId

        when {
            data.startsWith("tv:") -> {
                val selected = data.removePrefix("tv:")
                if (!selected.matches(Regex("TV-[A-Z0-9]{8}"))) {
                    answerCallback(callbackId, "TV không hợp lệ.")
                } else {
                    prefs.edit().putString(targetKey, selected).apply()
                    answerCallback(callbackId, "Đã chọn $selected.")
                }
            }
            data.startsWith("ask:") -> {
                val action = data.removePrefix("ask:")
                if (action !in setOf("lock", "unlock", "standby", "lockstandby")) {
                    answerCallback(callbackId, "Thao tác không hỗ trợ.")
                    return
                }
                answerCallback(callbackId, "Xác nhận thao tác")
                sendMessage(chatId, "Xác nhận ${actionLabel(action)} trên TV $targetId?", JSONObject()
                    .put("inline_keyboard", JSONArray().put(JSONArray()
                        .put(JSONObject().put("text", "Xác nhận").put("callback_data", "fsconfirm:$action:$targetId"))
                        .put(JSONObject().put("text", "Hủy").put("callback_data", "fscancel")))))
            }
            data.startsWith("confirm:") -> {
                val action = data.removePrefix("confirm:")
                relayAction(action, targetId, groupId, chatId, callbackId)
            }
            data.startsWith("fsconfirm:") -> {
                val parts = data.split(":")
                if (parts.size != 3 || parts[2] != targetId && !parts[2].matches(Regex("TV-[A-Z0-9]{8}"))) {
                    answerCallback(callbackId, "TV đích không hợp lệ.")
                } else {
                    relayAction(parts[1], parts[2], groupId, chatId, callbackId)
                }
            }
            data == "fscancel" || data == "cancel" -> answerCallback(callbackId, "Đã hủy.")
            data == "status" -> relayAction("status", targetId, groupId, chatId, callbackId)
            data == "compose" -> {
                answerCallback(callbackId, "Gửi nội dung tin nhắn cho Bot.")
                sendMessage(chatId, "Hãy gửi nội dung cần hiển thị trên TV tại đây, hoặc dùng /send nội dung.")
            }
            data == "settings" -> { answerCallback(callbackId, "Cài đặt"); showSettings(chatId) }
            data == "controlmode" -> { answerCallback(callbackId, "Chế độ điều khiển"); showMode(chatId) }
            data == "mainmenu" -> { answerCallback(callbackId, "Menu chính"); showMainMenu(chatId) }
            data == "picktv" -> { answerCallback(callbackId, "Danh sách TV"); showDevicePicker(chatId, userId, serverUrl) }
            data == "gatewaypick" -> {
                answerCallback(callbackId, "Đổi Gateway cần Render")
                sendMessage(chatId, "Để đổi Gateway, chuyển về Render trước. Sau đó chọn Gateway mới trong Cài đặt → Chế độ điều khiển.", renderKeyboard())
            }
            data == "history" || data == "audit" -> {
                answerCallback(callbackId, "Cần Render")
                sendMessage(chatId, "Lịch sử và nhật ký cần Render Server.", renderKeyboard())
            }
            data.startsWith("gateway:") -> {
                answerCallback(callbackId, "Hãy chuyển về Render để đổi Gateway.")
                sendMessage(chatId, "Để chuyển Gateway sang TV khác, hãy chuyển về Render trước, chọn TV Gateway mới rồi nhập Bot Token trên TV đó.", renderKeyboard())
            }
            data == "mode:render" -> {
                answerCallback(callbackId, "Đang chuyển về Render…")
                restoreWebhook(serverUrl)
                runCatching { lease(serverUrl, "release", botToken) }
                prefs.edit().putBoolean("enabled", false).apply()
                stopping = true
                app.logger.info("FS_TG_GATEWAY", "Đã nhường quyền nhận callback về Render.")
            }
            data == "mode:direct" -> {
                answerCallback(callbackId, "Direct đang hoạt động qua Gateway này.")
                sendMessage(chatId, "Telegram Direct đang hoạt động. Chọn TV bằng nút Đổi TV trước khi bấm điều khiển.")
            }
            else -> answerCallback(callbackId, "Mục này cần Render hoặc chưa hỗ trợ trong Redirect.")
        }
    }

    private suspend fun relayAction(action: String, targetId: String, groupId: Long, replyChat: Long, callbackId: String) {
        if (!targetId.matches(Regex("TV-[A-Z0-9]{8}"))) {
            answerCallback(callbackId, "Hãy chọn TV trước.")
            return
        }
        val commands = when (action) {
            "lock" -> listOf("lock")
            "unlock" -> listOf("unlock")
            "standby" -> listOf("off", "confirm-off")
            "lockstandby" -> listOf("lock", "off", "confirm-off")
            "status" -> listOf("status")
            else -> {
                answerCallback(callbackId, "Thao tác không hỗ trợ.")
                return
            }
        }
        runCatching {
            if (action == "status") {
                prefs.edit()
                    .putLong("status_chat_$targetId", replyChat)
                    .putLong("status_requested_$targetId", System.currentTimeMillis())
                    .apply()
            }
            commands.forEach { command ->
                sendMessage(groupId, "/fs $command $targetId")
                if (command == "off") delay(1_200L)
            }
        }.onSuccess {
            answerCallback(callbackId, if (action == "status") "Đã hỏi trực tiếp TV $targetId." else "Đã chuyển lệnh đến $targetId.")
            if (action == "status") sendMessage(replyChat, "Đã gửi yêu cầu đến TV $targetId. Đang chờ chính TV phản hồi trạng thái…")
            if (action == "lockstandby") sendMessage(replyChat, "Đã gửi lệnh khóa. Muốn tắt màn hình, gửi tiếp lệnh Standby.")
        }.onFailure {
            answerCallback(callbackId, "Không gửi được lệnh: ${it.message}")
        }
    }

    private suspend fun relayTvStatusReply(message: JSONObject, groupId: Long) {
        val chat = message.optJSONObject("chat") ?: return
        if (chat.optLong("id") != groupId) return
        val text = message.optString("text").trim()
        if (!text.startsWith("TV:")) return
        val targetId = Regex("\\((TV-[A-Z0-9]{8})\\)").find(text)?.groupValues?.getOrNull(1) ?: return
        val requestedAt = prefs.getLong("status_requested_$targetId", 0L)
        val replyChat = prefs.getLong("status_chat_$targetId", 0L)
        val now = System.currentTimeMillis()
        val messageAt = message.optLong("date", 0L) * 1000L
        if (requestedAt <= 0L || replyChat == 0L || now - requestedAt > 45_000L ||
            messageAt < requestedAt - 2_000L || messageAt > now + 30_000L) return
        prefs.edit()
            .remove("status_requested_$targetId")
            .remove("status_chat_$targetId")
            .apply()
        sendMessage(replyChat, "📺 Trạng thái phản hồi trực tiếp từ TV $targetId:\\n$text")
    }

    private fun actionLabel(action: String) = when (action) {
        "lock" -> "khóa TV"
        "unlock" -> "mở khóa TV"
        "standby" -> "Standby TV"
        "lockstandby" -> "khóa TV"
        else -> action
    }

    private val acknowledgedCallbacks = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private suspend fun answerCallback(id: String, text: String) {
        if (id.isBlank() || !acknowledgedCallbacks.add(id)) return
        if (acknowledgedCallbacks.size > 1000) acknowledgedCallbacks.clear()
        runCatching {
            api("answerCallbackQuery", JSONObject().put("callback_query_id", id).put("text", text.take(180)))
        }.onFailure { error ->
            val message = error.message.orEmpty()
            if (!message.contains("query is too old", ignoreCase = true) &&
                !message.contains("query ID is invalid", ignoreCase = true) &&
                !message.contains("response timeout expired", ignoreCase = true)) {
                app.logger.warn("FS_TG_GATEWAY", "Không xác nhận được callback Telegram: $message")
            }
        }
    }

    private suspend fun sendMessage(chatId: Long, text: String, markup: JSONObject? = null) {
        val body = JSONObject().put("chat_id", chatId).put("text", text.take(3900))
        if (markup != null) body.put("reply_markup", markup)
        api("sendMessage", body)
    }

    private suspend fun restoreWebhook(serverUrl: String) {
        val base = serverUrl.trim().trimEnd('/')
        require(base.startsWith("https://")) { "Server URL cần HTTPS để khôi phục webhook." }
        val secret = sha256(botToken)
        api("setWebhook", JSONObject()
            .put("url", "$base/api/telegram/webhook")
            .put("secret_token", secret)
            .put("allowed_updates", JSONArray().put("message").put("callback_query"))
            .put("drop_pending_updates", false))
    }

    private suspend fun lease(serverUrl: String, action: String, token: String) {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://")) return
        val body = JSONObject().put("action", action)
        val request = Request.Builder()
            .url("$base/api/telegram/gateway/lease")
            .header("X-FS-Gateway-Secret", sha256(token))
            .post(body.toString().toRequestBody(jsonType))
            .build()
        http.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("Gateway lease HTTP ${response.code}")
        }
    }

    private suspend fun api(method: String, body: JSONObject): Any {
        val request = Request.Builder()
            .url("https://api.telegram.org/bot$botToken/$method")
            .post(body.toString().toRequestBody(jsonType))
            .build()
        return http.newCall(request).execute().use { response ->
            val raw = response.body?.string().orEmpty()
            val data = JSONObject(raw)
            if (!response.isSuccessful || !data.optBoolean("ok")) {
                throw IllegalStateException(data.optString("description", "Telegram $method failed"))
            }
            data.opt("result") ?: JSONObject.NULL
        }
    }

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
            .joinToString("") { "%02x".format(it) }
}
