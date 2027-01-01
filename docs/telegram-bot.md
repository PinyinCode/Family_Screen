# Telegram Bot – Family Screen

Telegram is an optional control channel. It does not replace the Family Screen web sender, TV app, or existing APIs. When Telegram is not configured or unavailable, the original Family Screen continues to work normally.

## Supported in the first integration

- Inline-button menu and text commands.
- Send a text message to the paired TV; ordinary text messages are treated as messages for the TV.
- Show TV online/offline, lock state, PIN configured state, standby capability, and last activity.
- Request lock, unlock, lock + standby, or standby. Each control action requires a confirmation tap.
- View the latest 10 messages and latest audit entries.
- Restrict bot use to explicitly allowed Telegram numeric user IDs and explicitly allowlisted family group IDs.
- Webhook update deduplication is stored with the existing Family Screen state.

The Telegram bot currently sends text messages only. Existing image sending, message display duration/priority options, per-message dismissal/deletion, PIN management, and device unpairing remain available in the original Family Screen interface and are not removed or changed by this integration.

## Telegram Redirect Gateway độc lập Render

Chế độ Redirect chạy trực tiếp trên TV Gateway bằng Telegram Bot API long polling. Khi Redirect đang hoạt động, Gateway không gọi Render để lấy danh sách TV, xin lease, heartbeat hoặc chuyển tiếp lệnh.

- Gateway tự xác minh Bot Token bằng Telegram `getMe`, xóa webhook Bot hiện tại rồi nhận cập nhật bằng `getUpdates`.
- Danh sách TV đích được lưu cục bộ trên Gateway. Dùng `/tv TV-XXXXXXXX` để thêm/chọn một TV; dùng `/tv` để mở danh sách đã lưu.
- Lệnh được Bot gửi vào nhóm Telegram; các TV đích nhận lệnh qua phiên Telegram Direct/TDLib và tự thực thi tại chỗ.
- Mỗi TV đích phải được đăng nhập Telegram Direct, cấu hình cùng Group ID, cho phép Telegram User ID của người điều khiển và Bot ID đã được Gateway thông báo.
- Các lệnh điều khiển cốt lõi `/status`, `/send`, `/lock`, `/unlock`, `/standby`, `/lockstandby` không cần Render.
- `/history` và `/audit` vẫn là dữ liệu cloud của chế độ Server, không khả dụng khi chỉ chạy Redirect.
- Chỉ một thiết bị được polling một Bot Token tại một thời điểm. Để đổi Gateway, bật Gateway trên TV mới bằng cùng Bot Token; khi TV mới đã nhận polling, tắt Gateway cũ.
- Chuyển lại chế độ Render sẽ đăng ký lại webhook và do đó cần Render đang truy cập được.

Redirect cần Internet để kết nối Telegram, nhưng không cần Render làm máy chủ trung gian. Nếu Render tắt hoàn toàn, Gateway vẫn có thể nhận Bot command và chuyển tiếp đến các TV đã cấu hình.

## Render environment variables

Add these variables to the existing Render Web Service. Do not paste bot tokens or webhook secrets into source files or commit them to GitHub.

| Variable | Required | Description |
| --- | --- | --- |
| `TELEGRAM_BOT_TOKEN` | Yes | Token issued for your Telegram bot. |
| `TELEGRAM_WEBHOOK_SECRET` | Yes | Random secret containing only letters, digits, underscore, and hyphen; use at least 32 characters. |
| `TELEGRAM_ALLOWED_USER_IDS` | Yes for control | Comma-separated numeric Telegram user IDs allowed to use the bot. Only these people can send messages or run controls. |
| `TELEGRAM_ALLOWED_CHAT_IDS` | Yes for groups | Comma-separated numeric Telegram group/supergroup IDs allowed to use the bot. Leave empty to disable group use. |
| `TELEGRAM_FAMILY_SCREEN_DEVICE_ID` | No | Device ID to target when more than one paired TV/sender exists. If omitted, the first active paired sender is used. |

Render provides `RENDER_EXTERNAL_URL`; the bot uses it to register its HTTPS webhook automatically on startup. If you use a custom public domain, set `PUBLIC_BASE_URL` to that HTTPS origin.

## Setup

1. Create a Telegram bot and copy its token into the Render environment variable `TELEGRAM_BOT_TOKEN`.
2. Add the numeric Telegram user IDs of all family members who may use the bot to `TELEGRAM_ALLOWED_USER_IDS`, separated by commas. Each person can obtain their ID by opening a private chat with the bot and sending `/start`; an unapproved person only receives their own ID and cannot use the bot.
3. Add the bot to the family group. An already-authorized admin sends `/start` in that group; the bot replies with its numeric Group ID. Add that ID to `TELEGRAM_ALLOWED_CHAT_IDS` on Render. You can list more than one approved family group, separated by commas.
4. Generate a long random value for `TELEGRAM_WEBHOOK_SECRET`. Use only A–Z, a–z, 0–9, underscore, and hyphen.
5. If the account has more than one active TV, set `TELEGRAM_FAMILY_SCREEN_DEVICE_ID` to the intended TV's device ID. For a single TV, leave it blank.
6. Save the Render environment changes and redeploy. On startup, the server restores its database first, finds the existing paired sender, then registers the Telegram webhook.
7. Open the bot in a private Telegram chat and send `/start`.

## Commands

- `/start` or `/menu`: show the button menu.
- `/status`: show TV status.
- `/history`: show recent messages.
- `/audit`: show recent activity.
- `/send your message`: send a text message to the TV.
- `/lock`, `/unlock`, `/standby`, `/lockstandby`: ask for confirmation before executing.
- Any ordinary text message in an approved chat is also sent to the TV.
- Group commands work both as `/status` and `/status@BotUsername`.
- `/help`: show command help.

## Group privacy

- Add only family members to the Telegram group, and add only trusted numeric user IDs to `TELEGRAM_ALLOWED_USER_IDS`.
- The group must also be explicitly allowlisted with `TELEGRAM_ALLOWED_CHAT_IDS`; being in the group alone does not grant bot access.
- Telegram BotFather privacy mode can remain enabled if members use commands addressed to the bot (for example `/status@BotUsername`) or reply/mention the bot. If you want ordinary unaddressed text messages to be forwarded to the TV, disable Group Privacy with BotFather `/setprivacy` and, if Telegram requests it, remove and re-add the bot to the group. The server still processes messages only from allowlisted user IDs.

## Safety and behavior

- Only numeric user IDs in `TELEGRAM_ALLOWED_USER_IDS` can use the bot. Group and supergroup messages are accepted only when their chat ID is also listed in `TELEGRAM_ALLOWED_CHAT_IDS`. Private chats remain supported as a fallback.
- The webhook validates Telegram's secret-token header.
- The bot reuses the paired TV's existing Family Screen sender identity and WebSocket command channel; it does not create a second TV-control protocol.
- The bot never reports a control command as delivered unless a TV WebSocket accepted the command. If the TV is offline, it reports that the state is stored and will synchronize when the TV reconnects.
- If Telegram credentials are missing, the bot remains disabled and the original Family Screen service starts normally.
