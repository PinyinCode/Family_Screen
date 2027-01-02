package com.example

import com.example.telegramdirect.TelegramDirectCommandParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TelegramDirectCommandParserTest {
    private fun parse(
        text: String = "/fs status TV-ABC12345",
        chatId: Long = -100123L,
        sender: Long = 42L,
        messageId: Long = 7L,
        date: Long = 1_000L,
        now: Long = 1_010L,
        seen: Set<String> = emptySet(),
        forwarded: Boolean = false,
        edited: Boolean = false
    ) = TelegramDirectCommandParser.parse(
        text = text,
        chatId = chatId,
        senderUserId = sender,
        targetDeviceId = "TV-ABC12345",
        targetDeviceName = "Phòng khách",
        telegramMessageId = messageId,
        messageDateSeconds = date,
        nowSeconds = now,
        allowedGroupId = -100123L,
        allowedSenderIds = setOf(42L, 84L),
        seenReplayKeys = seen,
        isForwarded = forwarded,
        isEdited = edited
    )

    @Test fun acceptsAuthorizedStatusCommand() {
        val result = parse()
        assertTrue(result is TelegramDirectCommandParser.Result.Accepted)
        val command = (result as TelegramDirectCommandParser.Result.Accepted).command
        assertEquals(TelegramDirectCommandParser.Action.STATUS, command.action)
        assertEquals("TV-ABC12345", command.targetDeviceId)
    }

    @Test fun acceptsMessageAndPreservesBody() {
        val result = parse(text = "/fs message TV-ABC12345 Nhắc con học bài nhé")
        val command = (result as TelegramDirectCommandParser.Result.Accepted).command
        assertEquals(TelegramDirectCommandParser.Action.MESSAGE, command.action)
        assertEquals("Nhắc con học bài nhé", command.message)
    }

    @Test fun acceptsDirectRenameUpdateAndDismissCommands() {
        val rename = parse(text = "/fs rename TV-ABC12345 Phòng học")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.RENAME, rename.command.action)
        assertEquals("Phòng học", rename.command.message)

        val update = parse(text = "/fs update TV-ABC12345")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.UPDATE, update.command.action)

        val history = parse(text = "/fs history TV-ABC12345")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.HISTORY, history.command.action)

        val dismiss = parse(text = "/fs dismiss TV-ABC12345")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.DISMISS, dismiss.command.action)
        val pin = parse(text = "/fs pin TV-ABC12345")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.SET_PIN, pin.command.action)

        val pinReset = parse(text = "/fs pinreset TV-ABC12345")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.RESET_PIN, pinReset.command.action)
    }

    @Test fun acceptsOneTimePinResetApprovalAndRejectionCommands() {
        val approve = parse(text = "/fs approve-pinreset TV-ABC12345 12345678")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.APPROVE_PIN_RESET, approve.command.action)
        assertEquals("12345678", approve.command.message)

        val reject = parse(text = "/fs reject-pinreset TV-ABC12345 12345678")
            as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.REJECT_PIN_RESET, reject.command.action)
        assertEquals("12345678", reject.command.message)

        assertEquals(TelegramDirectCommandParser.Rejection.MALFORMED_COMMAND,
            (parse(text = "/fs approve-pinreset TV-ABC12345 wrong") as TelegramDirectCommandParser.Result.Rejected).reason)
    }

    @Test fun rejectsWrongGroupAndUnknownSender() {
        assertEquals(TelegramDirectCommandParser.Rejection.WRONG_GROUP,
            (parse(chatId = -100999L) as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.UNKNOWN_SENDER,
            (parse(sender = 999L) as TelegramDirectCommandParser.Result.Rejected).reason)
    }

    @Test fun rejectsStaleFutureAndReplayedMessages() {
        assertEquals(TelegramDirectCommandParser.Rejection.STALE_MESSAGE,
            (parse(date = 800L) as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.FUTURE_MESSAGE,
            (parse(date = 1_100L) as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.REPLAYED_MESSAGE,
            (parse(seen = setOf("-100123:7")) as TelegramDirectCommandParser.Result.Rejected).reason)
    }

    @Test fun rejectsForwardedEditedAndWrongDeviceCommands() {
        assertEquals(TelegramDirectCommandParser.Rejection.FORWARDED_MESSAGE,
            (parse(forwarded = true) as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.EDITED_MESSAGE,
            (parse(edited = true) as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.WRONG_DEVICE,
            (parse(text = "/fs lock TV-12345678") as TelegramDirectCommandParser.Result.Rejected).reason)
    }


    @Test fun acceptsShortVietnameseCommandsByTvName() {
        val status = parse(text = "Phòng khách trạng thái") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.STATUS, status.command.action)
        val lock = parse(text = "Phòng khách khóa") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.LOCK, lock.command.action)
        val unlock = parse(text = "Phòng khách mở khóa") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.UNLOCK, unlock.command.action)
        val dismiss = parse(text = "Phòng khách đóng thông báo") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.DISMISS, dismiss.command.action)
        val standby = parse(text = "Phòng khách tắt TV") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.STANDBY, standby.command.action)
        val confirm = parse(text = "Phòng khách xác nhận tắt TV") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.CONFIRM_STANDBY, confirm.command.action)
        val legacyOff = parse(text = "/fs off TV-ABC12345") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.STANDBY, legacyOff.command.action)
    }

    @Test fun acceptsVietnameseMessageAndPreservesOriginalBody() {
        val result = parse(text = "Phòng khách nhắn Các con nhớ học bài nhé!") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.MESSAGE, result.command.action)
        assertEquals("Các con nhớ học bài nhé!", result.command.message)
    }

    @Test fun acceptsRenameCommandByCurrentTvName() {
        val result = parse(text = "Phòng khách đổi tên TV phòng học") as TelegramDirectCommandParser.Result.Accepted
        assertEquals(TelegramDirectCommandParser.Action.RENAME, result.command.action)
        assertEquals("TV phòng học", result.command.message)
    }

    @Test fun detectsCommandsByPrefixOrTvName() {
        assertTrue(TelegramDirectCommandParser.looksLikeCommand("phong khach khoa", "Phòng khách"))
        assertTrue(TelegramDirectCommandParser.looksLikeCommand("/fs status TV-ABC12345", "Phòng khách"))
        assertTrue(!TelegramDirectCommandParser.looksLikeCommand("Tối nay ăn gì?", "Phòng khách"))
    }

    @Test fun rejectsMalformedOrUnapprovedCommands() {
        assertEquals(TelegramDirectCommandParser.Rejection.UNSUPPORTED_COMMAND,
            (parse(text = "/fs reboot TV-ABC12345") as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.MALFORMED_COMMAND,
            (parse(text = "/fs message TV-ABC12345") as TelegramDirectCommandParser.Result.Rejected).reason)
        assertEquals(TelegramDirectCommandParser.Rejection.MALFORMED_COMMAND,
            (parse(text = "/fs lock TV-ABC12345 extra") as TelegramDirectCommandParser.Result.Rejected).reason)
    }
}