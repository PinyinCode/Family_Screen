# Telegram Direct Mode (TV) — implementation plan

## Goal

Add a third, independent connection path to the Family Screen TV APK:
1. Local Wi-Fi remains unchanged.
2. Render/Cloud remains unchanged.
3. Telegram Direct connects from the TV to Telegram using the same family Telegram user account already used by Smart Học Tập, but as a separate device session. It must continue working when Render is unavailable, provided the TV has Internet access.

This document is a design checkpoint, not a claim that Telegram Direct is implemented.

## Existing code facts

- Android app is Kotlin + Jetpack Compose, minSdk 24, Java source/target 11.
- Existing network permissions and a foreground service are already present.
- ConnectionMode currently represents only LOCAL_WIFI and CLOUD_REMOTE. Telegram must not replace either mode; it is an additional transport and should be independently enabled/disabled.
- Settings are persisted through DataStore in SettingsStore.
- FamilyScreenApp owns the application scope, settings store, local HTTP server, cloud client, overlays and TV lock actions.
- Smart Học Tập uses Telethon with api_id/api_hash and a user login flow (phone, verification code, optional 2FA). Its telegram.session is a Telethon session and must not be copied into Android.

## Telegram client decision

Use Telegram's MTProto user-client protocol, not the Bot API. The TV must create its own Telegram device session using the family's account. The official TDLib project provides Android support and Java/JNI bindings, but the current Android app targets Java 11. Third-party TDLib Android artifacts found during research have different build/runtime requirements and are not yet approved for this project.

Do not add an unverified binary dependency or change the app's Java target merely to make a library compile. First verify the selected TDLib distribution against minSdk 24, supported TV ABIs, current AGP/Kotlin versions, Java bytecode level, and release APK size in CI.

## Login and session rules

- Reuse the family's Telegram account, not the Smart Học Tập session file.
- TV login must be an explicit user flow: API ID/hash, phone number, Telegram verification code, and optional 2FA password.
- Persist the TDLib database under app-private storage and encrypt it with a random key protected by Android Keystore.
- Never log or expose verification codes, 2FA passwords, session keys, or the TDLib database encryption key.
- Provide a clear Disconnect / Log out action. Logging out must revoke only this TV's Telegram session; it must not affect Smart Học Tập or other devices.
- API ID/hash are app configuration, not authentication proof. Sender identity must be checked using Telegram's authenticated update metadata.

## Group and device authorization

- The TV listens only to the explicitly selected family group.
- Each command must pass all checks: expected group ID, allowlisted sender Telegram user ID, exact target TV device ID, supported command name, freshness/expiry, and replay protection.
- Ignore forwarded messages, edited commands, unknown senders, unknown TV IDs, expired commands and duplicate Telegram message IDs.
- Keep a local audit record with command type, sender ID, Telegram message ID and result; do not record PINs or secrets.
- Use a narrow command allowlist. Never interpret arbitrary message text as code, shell commands, URLs to open, or unrestricted Android intents.

## Direct command format

The first direct implementation should use explicit text commands in the family group. Example command shapes:

- /fs status TV-XXXXXXXX
- /fs message TV-XXXXXXXX [message text]
- /fs lock TV-XXXXXXXX
- /fs unlock TV-XXXXXXXX
- /fs dismiss TV-XXXXXXXX

The parser must normalize the prefix and reject malformed or ambiguous commands. A command addressed to one TV must never affect another paired TV.

Existing Telegram bot inline buttons and callbacks remain Render-backed. They do not become direct commands automatically. Direct commands are a separate path until a deliberate UI/bot redesign is made.

## Command execution mapping

Route accepted commands into existing local app operations instead of duplicating their logic:
- status: reply with local lock state, connection state and device ID.
- message: insert a normal local message and pass it through PendingMessageGate/OverlayManager.
- lock/unlock: call FamilyScreenApp.lockTv / unlockTv with a monotonic version check.
- dismiss: dismiss the current overlay.
- unsupported actions: return a clear unsupported response; do not imply Android can perform arbitrary system control.

PIN reset, recovery secrets, and credential changes are excluded from the first direct-command scope. Keep the existing local PIN recovery path intact.

## Connection lifecycle

- Telegram Direct runs independently of CloudPairingClient and WebSocketManager.
- Use a foreground service only while the user has enabled Telegram Direct and completed login; show a persistent notification describing the active connection.
- Reconnect with bounded exponential backoff and observe Android network changes.
- On logout or disable, stop updates and release the TDLib client cleanly.
- If the Internet is unavailable, Telegram Direct is unavailable; Local Wi-Fi continues to work. When Render is unavailable but the TV has Internet, Telegram Direct can still receive group commands.
- Do not allow stale Render state to overwrite a newer local lock/PIN state. Keep the existing version checks and add source-aware ordering if any state is later synchronized.

## Delivery sequence

1. Select and CI-verify a TDLib Android distribution compatible with the app.
2. Implement the isolated Telegram client wrapper and secure session storage.
3. Add login, connection status, selected group and disconnect UI in TV Settings.
4. Implement authenticated update parsing, allowlist, TV targeting, expiry and replay protection.
5. Route the first safe commands (status, message, lock, unlock, dismiss) through existing local app functions.
6. Add tests for unauthorized senders, wrong group, wrong TV, expired/replayed messages, offline Render, reconnect and logout.
7. Verify existing Wi-Fi and Render flows and build a release APK before publishing.

## Non-regression requirements

Do not remove or alter the current Wi-Fi server, Render pairing, WebSocket, PIN/recovery, message history, overlay, lock screen, boot receiver, or self-update behavior as part of this work. Telegram Direct is additive and independently switchable.