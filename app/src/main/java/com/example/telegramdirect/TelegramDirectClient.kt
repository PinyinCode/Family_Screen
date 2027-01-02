package com.example.telegramdirect

import android.content.Context
import com.example.FamilyScreenApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import org.drinkless.tdlib.Client
import org.drinkless.tdlib.TdApi
import java.io.File

/**
 * Direct MTProto user session for the TV. This client is independent of the Render bot and
 * uses its own TDLib database; it never imports or copies the Smart Học Tập Telethon session.
 */
class TelegramDirectClient(
    private val context: Context,
    private val app: FamilyScreenApp,
    private val scope: CoroutineScope
) {
    sealed interface State {
        data object Stopped : State
        data object NeedsApiCredentials : State
        data object WaitingForPhone : State
        data object WaitingForCode : State
        data object WaitingForPassword : State
        data object WaitingForEmail : State
        data object WaitingForEmailCode : State
        data object WaitingForRegistration : State
        data object Connected : State
        data class WaitingForOtherDevice(val link: String) : State
        data class Error(val message: String) : State
    }

    private val mutableState = MutableStateFlow<State>(State.Stopped)
    val state: StateFlow<State> = mutableState.asStateFlow()
    @Volatile private var client: Client? = null
    @Volatile private var clientGeneration = 0
    @Volatile private var lastAuthState: State = State.WaitingForPhone

    @Synchronized
    fun start() {
        if (client != null) {
            if (mutableState.value is State.Error) mutableState.value = lastAuthState
            return
        }
        if (android.os.Build.VERSION.SDK_INT < 26) {
            mutableState.value = State.Error("Telegram Direct cần Android 8.0 trở lên; Wi-Fi và Render vẫn dùng bình thường.")
            return
        }
        val supportedAbis = android.os.Build.SUPPORTED_ABIS.toSet()
        if (supportedAbis.none { it in setOf("arm64-v8a", "armeabi-v7a", "x86_64") }) {
            mutableState.value = State.Error("Thiết bị không có ABI được hỗ trợ bởi TDLib.")
            return
        }
        val credentials = app.telegramDirectSecretStore.getApiCredentials()
        if (credentials == null) {
            mutableState.value = State.NeedsApiCredentials
            return
        }
        val settings = runCatching { kotlinx.coroutines.runBlocking { app.settingsStore.getSnapshot() } }
            .getOrElse {
                mutableState.value = State.Error("Không đọc được cấu hình TV.")
                return
            }
        if (settings.telegramDirectGroupId.toLongOrNull() == null ||
            settings.telegramDirectAllowedUserIds.split(",").mapNotNull { it.trim().toLongOrNull() }.isEmpty()
        ) {
            mutableState.value = State.Error("Hãy cấu hình Group ID và danh sách User ID được phép.")
            return
        }

        runCatching {
            val databaseDir = File(context.filesDir, "telegram-direct/tdlib")
            val filesDir = File(context.filesDir, "telegram-direct/files")
            databaseDir.mkdirs()
            filesDir.mkdirs()
            val generation = ++clientGeneration
            client = Client.create({ update -> if (generation == clientGeneration) handleUpdate(update) }, { error ->
                app.logger.error("FS_TG_DIRECT", "TDLib update error: ${error.message}")
            }, { error ->
                app.logger.error("FS_TG_DIRECT", "TDLib callback error: ${error.message}")
            })
            val parameters = TdApi.SetTdlibParameters()
            parameters.useTestDc = false
            parameters.databaseDirectory = databaseDir.absolutePath
            parameters.filesDirectory = filesDir.absolutePath
            parameters.databaseEncryptionKey = app.telegramDirectSecretStore.getOrCreateDatabaseKey()
            parameters.useFileDatabase = true
            parameters.useChatInfoDatabase = true
            parameters.useMessageDatabase = true
            parameters.useSecretChats = false
            parameters.apiId = credentials.apiId
            parameters.apiHash = credentials.apiHash
            parameters.systemLanguageCode = "vi"
            parameters.deviceModel = "Family Screen TV"
            parameters.systemVersion = android.os.Build.VERSION.RELEASE.orEmpty()
            parameters.applicationVersion = "Family Screen"
            send(parameters)
            lastAuthState = State.WaitingForPhone
            mutableState.value = State.WaitingForPhone
        }.onFailure {
            mutableState.value = State.Error(it.message ?: "Không khởi động được Telegram Direct.")
            app.logger.error("FS_TG_DIRECT", "TDLib start failed: ${it.message}")
        }
    }

    fun submitPhoneNumber(phone: String) {
        val value = phone.trim()
        if (!value.matches(Regex("^\\+[1-9][0-9]{6,14}$"))) {
            mutableState.value = State.Error("Số điện thoại cần có mã quốc gia, ví dụ +84.")
            return
        }
        send(TdApi.SetAuthenticationPhoneNumber(value, null))
    }

    fun submitCode(code: String) {
        val value = code.trim().replace(" ", "")
        if (!value.matches(Regex("^[0-9]{4,8}$"))) {
            mutableState.value = State.Error("Mã xác minh không hợp lệ.")
            return
        }
        send(TdApi.CheckAuthenticationCode(value))
    }

    fun submitPassword(password: String) {
        if (password.isBlank()) {
            mutableState.value = State.Error("Hãy nhập mật khẩu xác minh hai bước.")
            return
        }
        send(TdApi.CheckAuthenticationPassword(password))
    }

    fun submitEmail(email: String) {
        val value = email.trim()
        if (!android.util.Patterns.EMAIL_ADDRESS.matcher(value).matches()) {
            mutableState.value = State.Error("Địa chỉ email không hợp lệ.")
            return
        }
        send(TdApi.SetAuthenticationEmailAddress(value))
    }

    fun submitEmailCode(code: String) {
        val value = code.trim().replace(" ", "")
        if (value.isBlank()) {
            mutableState.value = State.Error("Mã email không hợp lệ.")
            return
        }
        send(TdApi.CheckAuthenticationEmailCode(TdApi.EmailAddressAuthenticationCode(value)))
    }

    @Synchronized
    fun disconnect(logOut: Boolean = false) {
        app.telegramGatewayCoordinator.stop()
        val active = client ?: run {
            lastAuthState = State.Stopped
            mutableState.value = State.Stopped
            return
        }
        if (logOut) active.send(TdApi.LogOut(), null)
        else active.send(TdApi.Close(), null)
        client = null
        lastAuthState = State.Stopped
        mutableState.value = State.Stopped
    }

    private fun send(function: TdApi.Function<*>) {
        val active = client
        if (active == null) {
            mutableState.value = State.Error("Telegram Direct chưa khởi động.")
            return
        }
        active.send(function, Client.ResultHandler { result ->
            if (result is TdApi.Error) {
                mutableState.value = State.Error("Telegram: ${result.message}")
                app.logger.warn("FS_TG_DIRECT", "TDLib request failed: ${result.code} ${result.message}")
            }
        })
    }

    private fun handleUpdate(update: TdApi.Object) {
        when (update) {
            is TdApi.UpdateAuthorizationState -> handleAuthorizationState(update.authorizationState)
            is TdApi.UpdateNewMessage -> handleNewMessage(update.message)
        }
    }

    private fun handleAuthorizationState(auth: TdApi.AuthorizationState) {
        when (auth) {
            is TdApi.AuthorizationStateWaitTdlibParameters -> {
                // Parameters are sent immediately after Client creation.
            }
            is TdApi.AuthorizationStateWaitPhoneNumber -> setAuthState(State.WaitingForPhone)
            is TdApi.AuthorizationStateWaitCode -> setAuthState(State.WaitingForCode)
            is TdApi.AuthorizationStateWaitPassword -> setAuthState(State.WaitingForPassword)
            is TdApi.AuthorizationStateWaitEmailAddress -> setAuthState(State.WaitingForEmail)
            is TdApi.AuthorizationStateWaitEmailCode -> setAuthState(State.WaitingForEmailCode)
            is TdApi.AuthorizationStateWaitRegistration -> setAuthState(State.WaitingForRegistration)
            is TdApi.AuthorizationStateWaitOtherDeviceConfirmation ->
                setAuthState(State.WaitingForOtherDevice(auth.link))
            is TdApi.AuthorizationStateReady -> {
                setAuthState(State.Connected)
                app.telegramGatewayCoordinator.start()
                app.logger.info(
                    "FS_TG_DIRECT",
                    "TDLib xác nhận AuthorizationStateReady; đang kiểm tra phiên Telegram trên máy chủ."
                )
                requestActiveSessions()
            }
            is TdApi.AuthorizationStateLoggingOut,
            is TdApi.AuthorizationStateClosing,
            is TdApi.AuthorizationStateClosed -> {
                setAuthState(State.Stopped)
                if (auth is TdApi.AuthorizationStateClosed) releaseClient()
            }
        }
    }

    /**
     * AuthorizationStateReady chỉ xác nhận TDLib đã xác thực cục bộ.
     * Đọc danh sách phiên từ Telegram để xác minh phiên TV có thực sự được máy chủ ghi nhận.
     */
    private fun requestActiveSessions() {
        val active = client ?: return
        active.send(TdApi.GetActiveSessions(), Client.ResultHandler { result ->
            when (result) {
                is TdApi.Sessions -> {
                    val sessions = result.sessions.orEmpty()
                    val current = sessions.firstOrNull { it.isCurrent }
                    val sessionSummary = sessions.mapIndexed { index, session ->
                        "#${index + 1} current=${session.isCurrent}, " +
                            "app='${session.applicationName}', version='${session.applicationVersion}', " +
                            "device='${session.deviceModel}', platform='${session.platform}', " +
                            "system='${session.systemVersion}', location='${session.location}', " +
                            "lastActive=${session.lastActiveDate}"
                    }.joinToString(" | ")

                    if (current == null) {
                        app.logger.warn(
                            "FS_TG_DIRECT",
                            "GetActiveSessions thành công nhưng không tìm thấy phiên current=true. " +
                                "Số phiên=${sessions.size}. $sessionSummary"
                        )
                    } else {
                        app.logger.info(
                            "FS_TG_DIRECT",
                            "Telegram xác nhận phiên hiện tại: app='${current.applicationName}', " +
                                "version='${current.applicationVersion}', device='${current.deviceModel}', " +
                                "platform='${current.platform}', system='${current.systemVersion}'. " +
                                "Tổng phiên=${sessions.size}. $sessionSummary"
                        )
                    }
                }
                is TdApi.Error -> {
                    app.logger.error(
                        "FS_TG_DIRECT",
                        "Không truy vấn được GetActiveSessions: ${result.code} ${result.message}"
                    )
                }
                else -> app.logger.warn(
                    "FS_TG_DIRECT",
                    "GetActiveSessions trả về kiểu không mong đợi: ${result.javaClass.simpleName}"
                )
            }
        })
    }

    /** Client đã đóng không dùng lại được; bỏ tham chiếu để lần kết nối sau tạo client mới. */
    @Synchronized
    private fun releaseClient() {
        client = null
    }

    private fun setAuthState(state: State) {
        lastAuthState = state
        mutableState.value = state
    }

    // Cho phép tin cùng tài khoản gửi từ máy khác; tin TV đang tự gửi còn sendingState nên bị bỏ qua.
    private fun handleNewMessage(message: TdApi.Message) {
        app.telegramGatewayCoordinator.onIncomingMessage(message)
        if (message.sendingState != null || message.forwardInfo != null || message.editDate != 0) return
        val text = (message.content as? TdApi.MessageText)?.text?.text?.trim().orEmpty()
        if (text.isEmpty()) return
        val sender = (message.senderId as? TdApi.MessageSenderUser)?.userId ?: return

        scope.launch {
            val settings = app.settingsStore.getSnapshot()
            val allowedGroup = settings.telegramDirectGroupId.toLongOrNull() ?: return@launch
            val allowedUsers = settings.telegramDirectAllowedUserIds
                .split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
            if (message.chatId != allowedGroup || sender !in allowedUsers) return@launch
            // Tin trò chuyện thường trong nhóm không phải lệnh thì bỏ qua, không trả lời.
            if (!TelegramDirectCommandParser.looksLikeCommand(text, settings.deviceName)) return@launch

            val response = app.handleTelegramDirectCommand(
                text = text,
                chatId = message.chatId,
                senderUserId = sender,
                telegramMessageId = message.id,
                messageDateSeconds = message.date.toLong(),
                isForwarded = message.forwardInfo != null,
                isEdited = message.editDate != 0
            )
            if (response.startsWith("Lệnh không hợp lệ") || response.startsWith("Telegram Direct chưa")) return@launch
            sendReply(message.chatId, response)
        }
    }

    /**
     * Sends a TV-originated event to the configured family group.
     * This uses the already-authorized TV MTProto session and does not call Render.
     */
    fun notifyConfiguredGroup(text: String) {
        if (mutableState.value !is State.Connected) {
            app.logger.warn("FS_TG_DIRECT", "Bỏ qua thông báo Telegram Direct: phiên TV chưa kết nối.")
            return
        }
        scope.launch {
            val settings = app.settingsStore.getSnapshot()
            val chatId = settings.telegramDirectGroupId.toLongOrNull()
            if (chatId == null) {
                app.logger.warn("FS_TG_DIRECT", "Không gửi được thông báo: Group ID chưa hợp lệ.")
                return@launch
            }
            val content = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, true)
            val active = client
            if (active == null) {
                app.logger.warn("FS_TG_DIRECT", "Không gửi được thông báo: Telegram Direct client đã đóng.")
                return@launch
            }
            active.send(TdApi.SendMessage(chatId, null, null, null, null, content), Client.ResultHandler { result ->
                when (result) {
                    is TdApi.Message -> app.logger.info("FS_TG_DIRECT", "Đã gửi xác nhận trạng thái TV vào Telegram.")
                    is TdApi.Error -> app.logger.warn("FS_TG_DIRECT", "Gửi xác nhận Telegram thất bại: ${result.code} ${result.message}")
                    else -> app.logger.warn("FS_TG_DIRECT", "Telegram trả về kết quả gửi không xác định: ${result.javaClass.simpleName}")
                }
            })
        }
    }


    /** Sends a message and waits for Telegram's MTProto result so callers can report real delivery failures. */
    suspend fun sendConfiguredGroupMessage(text: String): Result<Unit> {
        if (mutableState.value !is State.Connected) {
            return Result.failure(IllegalStateException("Telegram Direct chưa kết nối."))
        }
        val settings = app.settingsStore.getSnapshot()
        val chatId = settings.telegramDirectGroupId.toLongOrNull()
            ?: return Result.failure(IllegalStateException("Group ID Telegram chưa hợp lệ."))
        val active = client
            ?: return Result.failure(IllegalStateException("Telegram Direct client đã đóng."))
        val completion = kotlinx.coroutines.CompletableDeferred<Result<Unit>>()
        val content = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, true)
        active.send(TdApi.SendMessage(chatId, null, null, null, null, content), Client.ResultHandler { result ->
            when (result) {
                is TdApi.Message -> completion.complete(Result.success(Unit))
                is TdApi.Error -> completion.complete(Result.failure(
                    IllegalStateException("Telegram không gửi được tin nhắn: ${result.code} ${result.message}")
                ))
                else -> completion.complete(Result.failure(
                    IllegalStateException("Telegram trả về kết quả gửi không xác định.")
                ))
            }
        })
        return kotlinx.coroutines.withTimeoutOrNull(20_000L) { completion.await() }
            ?: Result.failure(IllegalStateException("Telegram không xác nhận gửi tin nhắn trong 20 giây."))
    }

    /** Sends short-lived coordination signals to the family group; messages are deleted after delivery. */
    fun sendCoordinatorSignal(text: String) {
        if (mutableState.value !is State.Connected) return
        scope.launch {
            val settings = app.settingsStore.getSnapshot()
            val chatId = settings.telegramDirectGroupId.toLongOrNull() ?: return@launch
            val active = client ?: return@launch
            val content = TdApi.InputMessageText(TdApi.FormattedText(text.take(900), emptyArray()), null, true)
            val options = TdApi.MessageSendOptions().apply { disableNotification = true }
            active.send(TdApi.SendMessage(chatId, null, null, options, null, content), Client.ResultHandler { result ->
                if (result is TdApi.Message) {
                    // Coordination packets are transport-only. Keep the delivery window
                    // just long enough for the other TV sessions to receive the update,
                    // then revoke the message for every group member.
                    scope.launch {
                        kotlinx.coroutines.delay(500L)
                        active.send(
                            TdApi.DeleteMessages(chatId, longArrayOf(result.id), true),
                            Client.ResultHandler { deleteResult ->
                                if (deleteResult is TdApi.Error) {
                                    app.logger.warn(
                                        "FS_TG_ELECTION",
                                        "Không xóa được tín hiệu Gateway khỏi nhóm: ${deleteResult.code} ${deleteResult.message}"
                                    )
                                }
                            }
                        )
                    }
                } else if (result is TdApi.Error) {
                    app.logger.warn("FS_TG_ELECTION", "Không gửi được tín hiệu Gateway: ${result.code} ${result.message}")
                }
            })
        }
    }

    /** Gửi câu trả lời của con vào nhóm gia đình bằng phiên Telegram của TV. */
    fun sendToGroup(chatId: Long, content: TdApi.InputMessageContent, onResult: (String?) -> Unit) {
        val active = client
        if (active == null || mutableState.value !is State.Connected) {
            onResult("Telegram trên TV chưa kết nối.")
            return
        }
        active.send(TdApi.SendMessage(chatId, null, null, null, null, content), Client.ResultHandler { result ->
            onResult((result as? TdApi.Error)?.message)
        })
    }

    private fun sendReply(chatId: Long, text: String) {
        val content = TdApi.InputMessageText(TdApi.FormattedText(text, emptyArray()), null, true)
        send(TdApi.SendMessage(chatId, null, null, null, null, content))
    }
}
