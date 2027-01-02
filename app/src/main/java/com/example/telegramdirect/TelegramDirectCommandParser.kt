package com.example.telegramdirect

import java.text.Normalizer
import java.util.Locale

/**
 * Parses a deliberately small set of Telegram group commands.
 * Authentication of chatId/senderId must come from the Telegram client update;
 * this class never treats message text or a hash as proof of identity.
 */
object TelegramDirectCommandParser {
    private const val MAX_AGE_SECONDS = 120L
    private const val MAX_FUTURE_SKEW_SECONDS = 30L
    private const val MAX_MESSAGE_LENGTH = 500
    private val deviceIdPattern = Regex("TV-[A-Z0-9]{8}")

    enum class Action { STATUS, HISTORY, MESSAGE, LOCK, LOCK_STANDBY, UNLOCK, DISMISS, RENAME, UPDATE, SET_PIN, RESET_PIN, APPROVE_PIN_RESET, REJECT_PIN_RESET, STANDBY, CONFIRM_STANDBY }

    data class Command(
        val action: Action,
        val targetDeviceId: String,
        val message: String? = null,
        val chatId: Long,
        val senderUserId: Long,
        val telegramMessageId: Long
    )

    enum class Rejection {
        WRONG_GROUP, UNKNOWN_SENDER, WRONG_DEVICE, INVALID_MESSAGE_ID,
        STALE_MESSAGE, FUTURE_MESSAGE, REPLAYED_MESSAGE, FORWARDED_MESSAGE,
        EDITED_MESSAGE, MALFORMED_COMMAND, UNSUPPORTED_COMMAND
    }

    sealed interface Result {
        data class Accepted(val command: Command, val replayKey: String) : Result
        data class Rejected(val reason: Rejection) : Result
    }

    fun parse(
        text: String,
        chatId: Long,
        senderUserId: Long,
        targetDeviceId: String,
        targetDeviceName: String = "",
        telegramMessageId: Long,
        messageDateSeconds: Long,
        nowSeconds: Long,
        allowedGroupId: Long,
        allowedSenderIds: Set<Long>,
        seenReplayKeys: Set<String> = emptySet(),
        isForwarded: Boolean = false,
        isEdited: Boolean = false
    ): Result {
        if (chatId != allowedGroupId) return reject(Rejection.WRONG_GROUP)
        if (senderUserId !in allowedSenderIds) return reject(Rejection.UNKNOWN_SENDER)
        if (!deviceIdPattern.matches(targetDeviceId)) return reject(Rejection.WRONG_DEVICE)
        if (telegramMessageId <= 0L) return reject(Rejection.INVALID_MESSAGE_ID)
        if (isForwarded) return reject(Rejection.FORWARDED_MESSAGE)
        if (isEdited) return reject(Rejection.EDITED_MESSAGE)
        if (messageDateSeconds > nowSeconds + MAX_FUTURE_SKEW_SECONDS) return reject(Rejection.FUTURE_MESSAGE)
        if (nowSeconds - messageDateSeconds > MAX_AGE_SECONDS) return reject(Rejection.STALE_MESSAGE)

        val replayKey = "$chatId:$telegramMessageId"
        if (replayKey in seenReplayKeys) return reject(Rejection.REPLAYED_MESSAGE)

        val normalized = text.trim()
        if (normalized.isEmpty() || normalized.length > MAX_MESSAGE_LENGTH + 64) {
            return reject(Rejection.MALFORMED_COMMAND)
        }
        val legacyMatch = Regex("^/fs\\s+(status|history|message|lock|lockstandby|unlock|dismiss|rename|update|pin|pinreset|approve-pinreset|reject-pinreset|off|confirm-off)\\s+(TV-[A-Z0-9]{8})(?:\\s+([\\s\\S]*))?$").matchEntire(normalized)
        val actionAndBody: Pair<Action, String?> = if (legacyMatch != null) {
            val legacyAction = when (legacyMatch.groupValues[1]) {
                "status" -> Action.STATUS
                "history" -> Action.HISTORY
                "message" -> Action.MESSAGE
                "lock" -> Action.LOCK
                "lockstandby" -> Action.LOCK_STANDBY
                "unlock" -> Action.UNLOCK
                "dismiss" -> Action.DISMISS
                "rename" -> Action.RENAME
                "update" -> Action.UPDATE
                "pin" -> Action.SET_PIN
                "pinreset" -> Action.RESET_PIN
                "approve-pinreset" -> Action.APPROVE_PIN_RESET
                "reject-pinreset" -> Action.REJECT_PIN_RESET
                "off" -> Action.STANDBY
                "confirm-off" -> Action.CONFIRM_STANDBY
                else -> return reject(Rejection.UNSUPPORTED_COMMAND)
            }
            if (legacyMatch.groupValues[2] != targetDeviceId) return reject(Rejection.WRONG_DEVICE)
            legacyAction to legacyMatch.groupValues.getOrNull(3)?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            val name = targetDeviceName.trim()
            if (name.isEmpty() || !normalizedStartsWithName(normalized, name)) return reject(Rejection.UNSUPPORTED_COMMAND)
            val remainder = normalized.substring(name.length).trim()
            parseVietnameseAction(remainder) ?: return reject(Rejection.UNSUPPORTED_COMMAND)
        }
        val action = actionAndBody.first
        val body = actionAndBody.second
        val parsedDeviceId = targetDeviceId
        if (action == Action.MESSAGE && (body.isNullOrBlank() || body.length > MAX_MESSAGE_LENGTH)) {
            return reject(Rejection.MALFORMED_COMMAND)
        }
        if (action == Action.RENAME && (body.isNullOrBlank() || body.length > 60)) {
            return reject(Rejection.MALFORMED_COMMAND)
        }
        if (action in setOf(Action.APPROVE_PIN_RESET, Action.REJECT_PIN_RESET) && (body.isNullOrBlank() || !body.matches(Regex("[A-Za-z0-9]{8}")))) return reject(Rejection.MALFORMED_COMMAND)
        if (action != Action.MESSAGE && action != Action.RENAME && action != Action.APPROVE_PIN_RESET && action != Action.REJECT_PIN_RESET && body != null) return reject(Rejection.MALFORMED_COMMAND)

        return Result.Accepted(
            Command(action, parsedDeviceId, body, chatId, senderUserId, telegramMessageId),
            replayKey
        )
    }


    /** "/fs ..." hoặc câu bắt đầu bằng tên TV, ví dụ "Phòng khách khóa". */
    fun looksLikeCommand(text: String, targetDeviceName: String): Boolean {
        val value = text.trim()
        val name = targetDeviceName.trim()
        return value.startsWith("/fs ") || (name.isNotEmpty() && normalizedStartsWithName(value, name))
    }

    private fun normalizeCommand(value: String): String {
        val decomposed = Normalizer.normalize(value, Normalizer.Form.NFD)
        return decomposed.replace("\\p{Mn}+".toRegex(), "")
            .replace('đ', 'd').replace('Đ', 'D')
            .lowercase(Locale.ROOT)
    }

    private fun normalizedStartsWithName(text: String, name: String): Boolean {
        val normalizedText = normalizeCommand(text)
        val normalizedName = normalizeCommand(name)
        return normalizedText.startsWith(normalizedName) &&
            normalizedText.length > normalizedName.length &&
            normalizedText[normalizedName.length].isWhitespace()
    }

    private fun parseVietnameseAction(remainder: String): Pair<Action, String?>? {
        val value = normalizeCommand(remainder).trim()
        val actions = listOf(
            "xac nhan tat tv" to Action.CONFIRM_STANDBY,
            "xac nhan tat man hinh" to Action.CONFIRM_STANDBY,
            "tat man hinh" to Action.STANDBY,
            "tat" to Action.STANDBY,
            "tat tv" to Action.STANDBY,
            "ngu" to Action.STANDBY,
            "dong thong bao" to Action.DISMISS,
            "mo khoa" to Action.UNLOCK,
            "trang thai" to Action.STATUS,
            "nhan tin" to Action.MESSAGE,
            "doi ten" to Action.RENAME,
            "doi pin" to Action.SET_PIN,
            "dat lai pin" to Action.RESET_PIN,
            "khoi phuc pin" to Action.RESET_PIN,
            "dong" to Action.DISMISS,
            "khoa" to Action.LOCK,
            "mo" to Action.UNLOCK,
            "xem" to Action.STATUS,
            "nhan" to Action.MESSAGE
        )
        for ((phrase, action) in actions) {
            if (value == phrase) return action to null
            if ((action == Action.MESSAGE || action == Action.RENAME) && value.startsWith("$phrase ")) {
                val body = remainder.trim().split(Regex("\\s+"))
                    .drop(phrase.split(" ").size).joinToString(" ").trim()
                if (body.isNotBlank()) return action to body
            }
        }
        return null
    }

    private fun reject(reason: Rejection) = Result.Rejected(reason)
}