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
    @Volatile private var groupIdleMenuJob: Job? = null
    @Volatile private var groupLastActivityAt = 0L

    private fun scheduleGroupIdleMenu(chatId: Long) {
        val activityAt = System.currentTimeMillis()
        groupLastActivityAt = activityAt
        groupIdleMenuJob?.cancel()
        groupIdleMenuJob = scope.launch {
            delay(30_000L)
            if (groupLastActivityAt == activityAt && !stopping && prefs.getBoolean("enabled", false)) {
                runCatching { showIdleMainMenu(chatId) }
                    .onFailure { app.logger.warn("FS_TG_GATEWAY", "Không thể tự quay về menu sau 30 giây: ${it.message}") }
            }
        }
    }

    fun start() {
        prefs.edit().putBoolean("enabled", true).apply()
        startInternal()
    }

    fun startIfEnabled() {
        if (prefs.getBoolean("enabled", false)) startInternal()
    }

    /** Starts polling only after the local Telegram election selects this TV. */
    fun startElected() {
        prefs.edit().putBoolean("enabled", true).apply()
        startInternal()
    }

    /** Temporarily yields the Bot API poller without removing this TV from the candidate list. */
    fun pauseForElection() {
        stopping = true
        job?.cancel()
        job = null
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

    fun currentUpdateOffset(): Long = prefs.getLong("update_offset", 0L)

    fun advanceUpdateOffset(minimum: Long) {
        if (minimum <= 0L) return
        val current = currentUpdateOffset()
        if (minimum > current) prefs.edit().putLong("update_offset", minimum).apply()
    }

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

        // Standalone Redirect: no Render device lookup, lease, or heartbeat.
        // The Gateway owns its target list locally and polls Telegram directly.
        api("deleteWebhook", JSONObject().put("drop_pending_updates", false))
        var offset = prefs.getLong("update_offset", 0L)

        while (scope.isActive && !stopping) {
            val updates = try {
                api("getUpdates", JSONObject()
                    .put("offset", offset)
                    .put("timeout", 25)
                    .put("allowed_updates", JSONArray().put("message").put("callback_query")))
            } catch (error: Exception) {
                val detail = error.message.orEmpty()
                app.logger.warn("FS_TG_GATEWAY", "Polling Telegram lỗi, sẽ tự kết nối lại: $detail")
                if (detail.contains("conflict", ignoreCase = true)) {
                    app.telegramGatewayCoordinator.onPollConflict()
                    return
                }
                delay(5_000L)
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
                    handleCallback(callback, groupId, allowedUsers)
                } else {
                    val message = update.optJSONObject("message")
                    if (message != null) handleMessage(message, groupId, allowedUsers)
                }
                if (updateId >= 0L) prefs.edit().putLong("update_offset", offset).apply()
                if (stopping) break
            }
        }
    }

    private suspend fun handleMessage(message: JSONObject, groupId: Long, allowedUsers: Set<Long>) {
        val userId = message.optJSONObject("from")?.optLong("id") ?: return
        val chat = message.optJSONObject("chat") ?: return
        val chatId = chat.optLong("id")
        val type = chat.optString("type")
        if (type != "private" && chatId != groupId) return
        // Relay expected TV responses before checking the human allowlist. A TV may
        // use the same Telegram account as a parent, so its replies can be allowlisted too.
        if (type == "group" || type == "supergroup") {
            if (relayTvReply(message, groupId)) return
        }
        if (userId !in allowedUsers) return
        val messageDate = message.optLong("date", 0L)
        val nowSeconds = System.currentTimeMillis() / 1000L
        if (messageDate <= 0L || messageDate > nowSeconds + 30L || nowSeconds - messageDate > 120L) return
        val raw = message.optString("text").trim()
        if (raw.isBlank()) return
        val targetId = prefs.getString("target_$userId", null) ?: app.settingsStore.getSnapshot().deviceId
        val command = raw.replace(Regex("^/([a-zA-Z0-9_]+)@[^\\s]+"), "/$1")
        val composeKey = "compose_until_$userId"
        val composeUntil = prefs.getLong(composeKey, 0L)
        if (!command.startsWith("/") && composeUntil >= System.currentTimeMillis()) {
            prefs.edit().remove(composeKey).apply()
            relayMessage(raw, targetId, groupId, chatId)
            return
        }
        if (composeUntil > 0L && composeUntil < System.currentTimeMillis()) {
            prefs.edit().remove(composeKey).apply()
        }
        when {
            command == "/status" -> relayAction("status", targetId, groupId, chatId, "")
            command == "/tv" -> showDevicePicker(chatId, userId)
            command.startsWith("/tv ") -> {
                val selected = command.removePrefix("/tv ").trim().uppercase()
                if (selected.matches(Regex("TV-[A-Z0-9]{8}"))) {
                    prefs.edit().putString("target_$userId", selected).apply()
                    rememberKnownTv(selected)
                    sendMessage(chatId, "Đã chọn TV $selected cho tài khoản này.")
                } else sendMessage(chatId, "Cú pháp: /tv TV-XXXXXXXX")
            }
            command == "/settings" -> showSettings(chatId)
            command == "/mode" -> showMode(chatId)
            command == "/menu" || command == "/start" -> showMainMenu(chatId)
            command == "/history" || command == "/audit" -> relayAction("history", targetId, groupId, chatId, "")
            command == "/pin" -> sendActionConfirmation(chatId, "pin", targetId)
            command == "/pinreset" -> sendActionConfirmation(chatId, "pinreset", targetId)
            command == "/lock" -> sendActionConfirmation(chatId, "lock", targetId)
            command == "/unlock" -> sendActionConfirmation(chatId, "unlock", targetId)
            command == "/standby" -> sendActionConfirmation(chatId, "standby", targetId)
            command == "/lockstandby" -> sendActionConfirmation(chatId, "lockstandby", targetId)
            command.startsWith("/send ") -> relayMessage(command.removePrefix("/send ").trim(), targetId, groupId, chatId)
            command.startsWith("/") && type != "private" -> Unit
            command.startsWith("/") -> sendMessage(chatId, "Lệnh hỗ trợ: /status, /history, /pin, /pinreset, /lock, /unlock, /standby, /lockstandby, /send nội dung.")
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

    private fun rememberKnownTv(deviceId: String) {
        if (!deviceId.matches(Regex("TV-[A-Z0-9]{8}"))) return
        val ids = prefs.getString("known_tv_ids", "").orEmpty()
            .split(",").filter { it.matches(Regex("TV-[A-Z0-9]{8}")) }.toMutableSet()
        ids.add(deviceId)
        prefs.edit().putString("known_tv_ids", ids.joinToString(",")).apply()
    }

    private suspend fun showDevicePicker(chatId: Long, userId: Long) {
        val ownId = app.settingsStore.getSnapshot().deviceId
        rememberKnownTv(ownId)
        val ids = (prefs.getString("known_tv_ids", "").orEmpty().split(",") +
            ownId + prefs.getString("target_$userId", "").orEmpty())
            .filter { it.matches(Regex("TV-[A-Z0-9]{8}")) }.distinct()
        val rows = JSONArray()
        for (id in ids) {
            val selected = if (prefs.getString("target_$userId", ownId) == id) " ✓" else ""
            val label = if (id == ownId) "Gateway · $id" else id
            rows.put(JSONArray().put(JSONObject()
                .put("text", (label + selected).take(60))
                .put("callback_data", "tv:$id")))
        }
        rows.put(JSONArray().put(JSONObject().put("text", "➕ Nhập mã TV").put("callback_data", "tvmanual")))
        sendMessage(chatId,
            "Chọn TV đã lưu hoặc gửi /tv TV-XXXXXXXX để thêm TV khác. Danh sách này được lưu ngay trên Gateway, không cần Render.",
            JSONObject().put("inline_keyboard", rows))
    }

    private suspend fun showMainMenu(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "💬 Nhắn tin").put("callback_data", "compose")))
            .put(JSONArray()
                .put(JSONObject().put("text", "📺 Trạng thái").put("callback_data", "status"))
                .put(JSONObject().put("text", "⚙️ Cài đặt").put("callback_data", "settings"))))
        sendMessage(chatId, "Family Screen · Telegram Redirect", keyboard)
    }
    /** Idle fallback: return to the three everyday actions without opening Settings. */
    private suspend fun showIdleMainMenu(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "💬 Nhắn tin").put("callback_data", "compose")))
            .put(JSONArray()
                .put(JSONObject().put("text", "📺 Trạng thái").put("callback_data", "status"))
                .put(JSONObject().put("text", "⚙️ Cài đặt").put("callback_data", "settings"))))
        sendMessage(chatId, "Family Screen · Chọn thao tác:", keyboard)
    }

    private suspend fun showSettings(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "🔒 Khóa TV").put("callback_data", "ask:lock"))
                .put(JSONObject().put("text", "🔓 Mở khóa").put("callback_data", "ask:unlock")))
            .put(JSONArray().put(JSONObject().put("text", "🔢 Đổi PIN").put("callback_data", "ask:pin"))
                .put(JSONObject().put("text", "♻️ Khôi phục PIN").put("callback_data", "ask:pinreset")))
            .put(JSONArray().put(JSONObject().put("text", "🌙 Standby").put("callback_data", "ask:standby"))
                .put(JSONObject().put("text", "🔒 + Standby").put("callback_data", "ask:lockstandby")))
            .put(JSONArray().put(JSONObject().put("text", "📺 Đổi TV đích").put("callback_data", "picktv")))
            .put(JSONArray().put(JSONObject().put("text", "🔀 Chế độ điều khiển").put("callback_data", "controlmode")))
            .put(JSONArray().put(JSONObject().put("text", "📚 Lịch sử TV").put("callback_data", "history")))
            .put(JSONArray().put(JSONObject().put("text", "📡 Quản lý Gateway").put("callback_data", "gatewaypick")))
            .put(JSONArray().put(JSONObject().put("text", "⬅️ Menu chính").put("callback_data", "mainmenu"))))
        sendMessage(chatId, "Cài đặt Telegram Redirect:", keyboard)
    }

    private suspend fun showMode(chatId: Long) {
        val keyboard = JSONObject().put("inline_keyboard", JSONArray()
            .put(JSONArray().put(JSONObject().put("text", "↩️ Render Server").put("callback_data", "mode:render")))
            .put(JSONArray().put(JSONObject().put("text", "✓ Telegram Direct").put("callback_data", "mode:direct")))
            .put(JSONArray().put(JSONObject().put("text", "📡 Đổi Gateway").put("callback_data", "gatewaypick"))))
        sendMessage(chatId, "Chọn chế độ điều khiển:", keyboard)
    }

    private fun renderKeyboard(): JSONObject =
        JSONObject().put("inline_keyboard", JSONArray().put(JSONArray()
            .put(JSONObject().put("text", "Chuyển về Render").put("callback_data", "mode:render"))))

    private suspend fun handleCallback(
        callback: JSONObject,
        groupId: Long,
        allowedUsers: Set<Long>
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
                    rememberKnownTv(selected)
                    answerCallback(callbackId, "Đã chọn $selected.")
                }
            }
            data.startsWith("ask:") -> {
                val action = data.removePrefix("ask:")
                if (action !in setOf("lock", "unlock", "standby", "lockstandby", "pin", "pinreset")) {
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
            data == "history" || data == "audit" -> relayAction("history", targetId, groupId, chatId, callbackId)
            data == "compose" -> {
                prefs.edit().putLong("compose_until_$userId", System.currentTimeMillis() + 5 * 60_000L).apply()
                answerCallback(callbackId, "Nhập nội dung tin nhắn.")
                sendMessage(chatId, "Nhập nội dung cần hiển thị trên TV rồi nhấn Gửi. Tin nhắn sẽ được chuyển đến $targetId.", JSONObject()
                    .put("force_reply", true)
                    .put("input_field_placeholder", "Nhập tin nhắn gửi đến TV…")
                    )
            }
            data == "settings" -> { answerCallback(callbackId, "Cài đặt"); showSettings(chatId) }
            data == "controlmode" -> { answerCallback(callbackId, "Chế độ điều khiển"); showMode(chatId) }
            data == "mainmenu" -> { answerCallback(callbackId, "Menu chính"); showMainMenu(chatId) }
            data == "picktv" -> { answerCallback(callbackId, "Danh sách TV"); showDevicePicker(chatId, userId) }
            data == "tvmanual" -> {
                answerCallback(callbackId, "Nhập mã TV")
                sendMessage(chatId, "Gửi /tv TV-XXXXXXXX để thêm/chọn TV. Mã TV xem trong Cài đặt trên TV.")
            }
            data == "gatewaypick" -> {
                answerCallback(callbackId, "Danh sách Gateway")
                showGatewayPicker(chatId)
            }
            data.startsWith("gateway:") -> {
                val selected = data.removePrefix("gateway:")
                if (!selected.matches(Regex("TV-[A-Z0-9]{8}")) ||
                    selected !in app.telegramGatewayCoordinator.knownDeviceIds()
                ) {
                    answerCallback(callbackId, "TV chưa online hoặc chưa đăng ký Gateway.")
                } else {
                    app.telegramGatewayCoordinator.setPreferredGateway(selected)
                    answerCallback(callbackId, "Đã đặt $selected làm Gateway ưu tiên. Các TV dự phòng sẽ tự xếp sau.")
                    sendMessage(chatId, "Đã cập nhật thứ tự Gateway: $selected được ưu tiên đầu tiên. Khi TV này offline, TV dự phòng online tiếp theo sẽ tiếp quản.")
                }
            }
            data == "mode:render" -> {
                answerCallback(callbackId, "Đang chuyển về Render…")
                val serverUrl = app.settingsStore.getSnapshot().serverUrl
                val released = runCatching { releaseRenderMode(serverUrl, userId) }.getOrDefault(false)
                if (!released) restoreWebhook(serverUrl)
                prefs.edit().putBoolean("enabled", false).apply()
                stopping = true
                app.logger.info("FS_TG_GATEWAY", "Đã chuyển Gateway sang chế độ Render.")
            }
            data == "mode:direct" -> {
                answerCallback(callbackId, "Direct đang hoạt động qua Gateway này.")
                sendMessage(chatId, "Telegram Direct đang hoạt động. Chọn TV bằng nút Đổi TV trước khi bấm điều khiển.")
            }
            else -> answerCallback(callbackId, "Mục này cần Render hoặc chưa hỗ trợ trong Redirect.")
        }
    }

    
    private suspend fun showGatewayPicker(chatId: Long) {
        val ids = app.telegramGatewayCoordinator.knownDeviceIds()
        if (ids.isEmpty()) {
            sendMessage(chatId, "Chưa phát hiện TV Gateway nào online. Các TV dự phòng cần đăng nhập Telegram Direct và lưu cùng Bot Token trước.")
            return
        }
        val priority = app.telegramGatewayCoordinator.currentPriority()
        val rows = JSONArray()
        ids.forEach { id ->
            val rank = priority.indexOf(id)
            val suffix = if (rank >= 0) " · Ưu tiên ${rank + 1}" else " · mới phát hiện"
            rows.put(JSONArray().put(JSONObject()
                .put("text", (id + suffix).take(60))
                .put("callback_data", "gateway:$id")))
        }
        sendMessage(chatId,
            "Chọn TV Gateway ưu tiên. Các TV khác sẽ tự làm dự phòng theo thứ tự. Mỗi TV dự phòng phải có Telegram Direct và cùng Bot Token.",
            JSONObject().put("inline_keyboard", rows))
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
            "history" -> listOf("history")
            "pin" -> listOf("pin")
            "pinreset" -> listOf("pinreset")
            else -> {
                answerCallback(callbackId, "Thao tác không hỗ trợ.")
                return
            }
        }
        runCatching {
            if (action == "status" || action == "history" || action == "pin" || action == "pinreset") {
                val key = if (action == "status") "status" else if (action == "history") "history" else "pin"
                prefs.edit()
                    .putLong("${key}_chat_$targetId", replyChat)
                    .putLong("${key}_requested_$targetId", System.currentTimeMillis())
                    .apply()
            }
            commands.forEach { command ->
                sendMessage(groupId, "/fs $command $targetId")
                if (command == "off") delay(1_200L)
            }
        }.onSuccess {
            answerCallback(callbackId, if (action == "status") "Đã hỏi trực tiếp TV $targetId." else "Đã chuyển lệnh đến $targetId.")
            if (action == "status") sendMessage(replyChat, "Đã hỏi trực tiếp TV $targetId. Đang chờ phản hồi trạng thái…")
            if (action == "history") sendMessage(replyChat, "Đã yêu cầu lịch sử trực tiếp từ TV $targetId. Đang chờ TV gửi dữ liệu…")
            if (action == "pin" || action == "pinreset") sendMessage(replyChat, "Đã chuyển yêu cầu ${if (action == "pin") "đổi PIN" else "khôi phục PIN"} đến TV $targetId. PIN chỉ nhập trên TV, không gửi qua Telegram.")
            if (action == "lockstandby") sendMessage(replyChat, "Đã gửi lệnh khóa. Muốn tắt màn hình, gửi tiếp lệnh Standby.")
        }.onFailure {
            answerCallback(callbackId, "Không gửi được lệnh: ${it.message}")
        }
    }

    private suspend fun relayTvReply(message: JSONObject, groupId: Long): Boolean {
        val chat = message.optJSONObject("chat") ?: return false
        if (chat.optLong("id") != groupId) return false
        val text = message.optString("text").trim()
        val isStatus = text.startsWith("TV:")
        val isHistory = text.startsWith("📺 LỊCH SỬ TV")
        val isPin = text.startsWith("🔐 PIN DIRECT TV")
        if (!isStatus && !isHistory && !isPin) return false
        val targetId = Regex("\\((TV-[A-Z0-9]{8})\\)").find(text)?.groupValues?.getOrNull(1) ?: return false
        val key = if (isStatus) "status" else if (isHistory) "history" else "pin"
        val requestedAt = prefs.getLong("${key}_requested_$targetId", 0L)
        val replyChat = prefs.getLong("${key}_chat_$targetId", 0L)
        val now = System.currentTimeMillis()
        val messageAt = message.optLong("date", 0L) * 1000L
        if (requestedAt <= 0L || replyChat == 0L || now - requestedAt > 90_000L ||
            messageAt < requestedAt - 2_000L || messageAt > now + 30_000L) return false
        prefs.edit()
            .remove("${key}_requested_$targetId")
            .remove("${key}_chat_$targetId")
            .apply()
        val heading = if (isStatus) "📺 Trạng thái" else if (isHistory) "📚 Lịch sử" else "🔐 PIN"
        sendMessage(replyChat, "$heading phản hồi trực tiếp từ TV $targetId:\n$text")
        return true
    }

    private fun actionLabel(action: String) = when (action) {
        "pin" -> "đổi PIN trên TV"
        "pinreset" -> "khôi phục PIN trên TV"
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
        val groupId = app.settingsStore.getSnapshot().telegramDirectGroupId.toLongOrNull()
        if (groupId == chatId) {
            if (markup != null) {
                // Keep inline selection screens available until the user chooses an option.
                groupIdleMenuJob?.cancel()
                groupLastActivityAt = System.currentTimeMillis()
            } else {
                scheduleGroupIdleMenu(chatId)
            }
        }
    }

    private suspend fun releaseRenderMode(serverUrl: String, userId: Long): Boolean {
        val base = serverUrl.trim().trimEnd('/')
        if (!base.startsWith("https://") || userId <= 0L) return false
        val request = Request.Builder()
            .url("$base/api/telegram/gateway/lease")
            .header("x-fs-gateway-secret", sha256(botToken))
            .post(JSONObject().put("action", "release").put("userId", userId.toString())
                .toString().toRequestBody(jsonType))
            .build()
        return runCatching {
            http.newCall(request).execute().use { response ->
                val data = JSONObject(response.body?.string().orEmpty())
                response.isSuccessful && data.optBoolean("ok")
            }
        }.getOrDefault(false)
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
