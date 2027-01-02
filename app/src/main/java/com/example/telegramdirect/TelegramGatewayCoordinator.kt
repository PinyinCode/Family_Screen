package com.example.telegramdirect

import android.content.Context
import com.example.FamilyScreenApp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.drinkless.tdlib.TdApi
import java.util.concurrent.ConcurrentHashMap

/**
 * Render-free Gateway election shared through the configured Telegram group.
 *
 * Every eligible TV needs its own Telegram Direct session and the same Bot API token.
 * TDLib heartbeats advertise candidates; only the first online candidate in the shared
 * priority list is allowed to run Bot API getUpdates.
 */
class TelegramGatewayCoordinator(
    context: Context,
    private val app: FamilyScreenApp,
    private val scope: CoroutineScope
) {
    private val prefs = context.getSharedPreferences("telegram_gateway_coordinator", Context.MODE_PRIVATE)
    private val lastSeen = ConcurrentHashMap<String, Long>()
    private val tokenReady = ConcurrentHashMap<String, Boolean>()
    private val pollerReady = ConcurrentHashMap<String, Boolean>()
    @Volatile private var job: Job? = null
    @Volatile private var lastHeartbeatSent = 0L
    @Volatile private var startupDiscoverySent = false
    @Volatile private var lastHelloSent = 0L
    @Volatile private var discoveryStartedAt = 0L
    @Volatile private var lastActiveGatewaySeenAt = 0L
    @Volatile private var activeGatewayId = ""
    @Volatile private var highestBotUpdateOffset = prefs.getLong("highest_bot_update_offset", 0L)
    @Volatile private var conflictYieldUntilMs = 0L

    fun start() {
        if (job?.isActive == true) return
        discoveryStartedAt = System.currentTimeMillis()
        startupDiscoverySent = false
        job = scope.launch {
            while (isActive) {
                runCatching { tick() }.onFailure {
                    app.logger.warn("FS_TG_ELECTION", "Gateway election: ${it.message}")
                }
                delay(5_000L)
            }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        app.telegramGatewayPoller.pauseForElection()
    }

    fun onBotTokenConfigured() {
        start()
    }

    /** A Telegram 409 means another poller currently owns this bot token. Yield instead of fighting it. */
    fun onPollConflict() {
        conflictYieldUntilMs = System.currentTimeMillis() + CONFLICT_YIELD_MS
        app.logger.warn("FS_TG_ELECTION", "Telegram báo 409 Conflict; TV này nhường quyền polling để Gateway đang hoạt động ổn định.")
        app.telegramGatewayPoller.pauseForElection()
    }

    fun onIncomingMessage(message: TdApi.Message) {
        if (message.sendingState != null || message.forwardInfo != null || message.editDate != 0) return
        val content = message.content as? TdApi.MessageText ?: return
        val text = content.text.text.trim()
        if (!text.startsWith("FS_GW_")) return
        scope.launch {
            val settings = app.settingsStore.getSnapshot()
            val groupId = settings.telegramDirectGroupId.toLongOrNull() ?: return@launch
            if (message.chatId != groupId) return@launch
            val sender = (message.senderId as? TdApi.MessageSenderUser)?.userId ?: return@launch
            val allowed = settings.telegramDirectAllowedUserIds.split(",")
                .mapNotNull { it.trim().toLongOrNull() }.toSet()
            if (sender !in allowed) return@launch

            when {
                text.startsWith("FS_GW_HB|") -> receiveHeartbeat(text)
                text.startsWith("FS_GW_CFG|") -> receiveConfig(text)
                text.startsWith("FS_GW_HELLO|") -> {
                    val ownId = settings.deviceId
                    if (isCurrentLeader(ownId)) broadcastConfig()
                }
            }
        }
    }

    fun setPreferredGateway(deviceId: String) {
        if (!DEVICE_ID.matches(deviceId)) return
        scope.launch {
            val current = priorityList().toMutableList()
            val candidates = knownDeviceIds()
            val next = (listOf(deviceId) + current.filter { it != deviceId } +
                candidates.filter { it != deviceId && it !in current }).distinct()
            saveConfig(next, System.currentTimeMillis())
            if (next.firstOrNull() != activeGatewayId) {
                activeGatewayId = ""
                lastActiveGatewaySeenAt = 0L
            }
            broadcastConfig()
            reconcile()
        }
    }

    fun knownDeviceIds(): List<String> = lastSeen.keys
        .filter { System.currentTimeMillis() - (lastSeen[it] ?: 0L) <= ONLINE_WINDOW_MS }
        .sorted()

    fun currentPriority(): List<String> = priorityList()

    private suspend fun tick() {
        if (app.telegramDirectClient.state.value !is TelegramDirectClient.State.Connected) {
            app.telegramGatewayPoller.pauseForElection()
            return
        }
        val settings = app.settingsStore.getSnapshot()
        val ownId = settings.deviceId
        val now = System.currentTimeMillis()
        val hasToken = app.telegramDirectSecretStore.hasBotToken()
        lastSeen[ownId] = now
        tokenReady[ownId] = hasToken
        pollerReady[ownId] = app.telegramGatewayPoller.isRunning()
        val localOffset = app.telegramGatewayPoller.currentUpdateOffset()
        if (localOffset > highestBotUpdateOffset) {
            highestBotUpdateOffset = localOffset
            prefs.edit().putLong("highest_bot_update_offset", highestBotUpdateOffset).apply()
        }

        val multipleCandidates = priorityList().size > 1
        // One startup announcement discovers another TV; a lone Gateway then stays quiet.
        // Periodic heartbeats are only needed for multi-TV election and failover.
        if (hasToken && (!startupDiscoverySent || multipleCandidates &&
                now - lastHeartbeatSent >= HEARTBEAT_INTERVAL_MS
            )
        ) {
            startupDiscoverySent = true
            lastHeartbeatSent = now
            app.telegramDirectClient.sendCoordinatorSignal(
                "FS_GW_HB|$ownId|1|${if (app.telegramGatewayPoller.isRunning()) 1 else 0}|" +
                    "${configVersion()}|${priorityList().joinToString(",")}|" +
                    "${app.telegramGatewayPoller.currentUpdateOffset()}|$now"
            )
        }
        if (hasToken && priorityList().isEmpty() && now - discoveryStartedAt >= DISCOVERY_WINDOW_MS) {
            val candidates = (knownDeviceIds() + ownId).distinct()
                .filter { tokenReady[it] == true || it == ownId && hasToken }.sorted()
            if (candidates.firstOrNull() == ownId) {
                saveConfig(candidates, now)
                broadcastConfig()
            }
        }
        if (hasToken && priorityList().size > 1 && now - lastHelloSent >= HELLO_INTERVAL_MS) {
            lastHelloSent = now
            app.telegramDirectClient.sendCoordinatorSignal("FS_GW_HELLO|$ownId")
        }

        // A newly configured TV joins the end of the existing priority list.
        if (hasToken && isCurrentLeader(ownId)) {
            val missing = knownDeviceIds().filter { tokenReady[it] == true && it !in priorityList() }
            if (missing.isNotEmpty()) {
                saveConfig(priorityList() + missing, now)
                broadcastConfig()
            }
        }
        reconcile()
    }

    private fun receiveHeartbeat(text: String) {
        val p = text.split("|")
        if (p.size < 8 || !DEVICE_ID.matches(p[1])) return
        val id = p[1]
        val now = System.currentTimeMillis()
        val sentAt = p[7].toLongOrNull() ?: return
        if (sentAt > now + 30_000L || now - sentAt > ONLINE_WINDOW_MS) return
        lastSeen[id] = sentAt
        tokenReady[id] = p[2] == "1"
        pollerReady[id] = p[3] == "1"
        val version = p[4].toLongOrNull() ?: 0L
        val incoming = p[5].split(",").filter { DEVICE_ID.matches(it) }
        highestBotUpdateOffset = maxOf(highestBotUpdateOffset, p[6].toLongOrNull() ?: 0L)
        prefs.edit().putLong("highest_bot_update_offset", highestBotUpdateOffset).apply()
        if (version > configVersion() && incoming.isNotEmpty()) {
            saveConfig(incoming, version)
            if (incoming.firstOrNull() != activeGatewayId) {
                activeGatewayId = ""
                lastActiveGatewaySeenAt = 0L
            }
        }
        // Ignore an old leader's delayed heartbeat after a newer priority change.
        if (p[3] == "1" && id in incoming && version >= configVersion()) {
            activeGatewayId = id
            lastActiveGatewaySeenAt = sentAt
        }
    }

    private fun receiveConfig(text: String) {
        val p = text.split("|")
        if (p.size !in 3..4) return
        val version = p[1].toLongOrNull() ?: return
        val list = p[2].split(",").filter { DEVICE_ID.matches(it) }.distinct()
        if (list.isEmpty() || version < configVersion()) return
        highestBotUpdateOffset = maxOf(highestBotUpdateOffset, p.getOrNull(3)?.toLongOrNull() ?: 0L)
        prefs.edit().putLong("highest_bot_update_offset", highestBotUpdateOffset).apply()
        saveConfig(list, version)
        if (list.firstOrNull() != activeGatewayId) {
            activeGatewayId = ""
            lastActiveGatewaySeenAt = 0L
        }
        scope.launch { reconcile() }
    }

    private suspend fun reconcile() {
        val ownId = app.settingsStore.getSnapshot().deviceId
        val now = System.currentTimeMillis()
        val priority = priorityList()
        if (now < conflictYieldUntilMs) {
            app.telegramGatewayPoller.pauseForElection()
            return
        }
        if (priority.isEmpty()) {
            app.telegramGatewayPoller.pauseForElection()
            return
        }

        val activeFresh = activeGatewayId.isNotBlank() &&
            now - lastActiveGatewaySeenAt <= ACTIVE_GATEWAY_TIMEOUT_MS &&
            lastSeen[activeGatewayId]?.let { now - it <= ONLINE_WINDOW_MS } == true

        // A TV rebooting after a power cut waits briefly for the already-elected
        // backup to announce itself before attempting Bot API polling.
        if (!activeFresh && activeGatewayId.isBlank() &&
            now - discoveryStartedAt < STARTUP_ELECTION_GRACE_MS
        ) {
            app.telegramGatewayPoller.pauseForElection()
            return
        }

        val preferredOnline = priority.firstOrNull { id ->
            val seen = lastSeen[id] ?: 0L
            now - seen <= ONLINE_WINDOW_MS && tokenReady[id] == true
        }
        val preferredRank = priority.indexOf(preferredOnline)
        val activeRank = priority.indexOf(activeGatewayId)
        val preferredIsHigher = preferredOnline != null && preferredRank >= 0 &&
            activeRank >= 0 && preferredRank < activeRank
        val elected = if (activeFresh) {
            if (!preferredIsHigher) {
                activeGatewayId
            } else if (preferredOnline == ownId &&
                now - discoveryStartedAt < STARTUP_ELECTION_GRACE_MS
            ) {
                // Let the running backup keep polling until the preferred TV has
                // had time to reconnect and announce that its own poller is ready.
                activeGatewayId
            } else if (preferredOnline != ownId && pollerReady[preferredOnline] != true) {
                activeGatewayId
            } else {
                preferredOnline.orEmpty()
            }
        } else {
            preferredOnline.orEmpty()
        }

        if (elected == ownId && app.telegramDirectSecretStore.hasBotToken()) {
            app.telegramGatewayPoller.advanceUpdateOffset(highestBotUpdateOffset)
            if (!app.telegramGatewayPoller.isRunning()) {
                app.logger.info("FS_TG_ELECTION", "TV $ownId được chọn làm Gateway theo thứ tự ưu tiên.")
                app.telegramGatewayPoller.startElected()
                lastHeartbeatSent = 0L
            }
        } else {
            if (app.telegramGatewayPoller.isRunning()) {
                app.logger.info("FS_TG_ELECTION", "TV $ownId nhường quyền Gateway cho ${elected.ifBlank { "thiết bị khác" }}.")
            }
            app.telegramGatewayPoller.pauseForElection()
        }
    }

    private fun isCurrentLeader(ownId: String): Boolean {
        val now = System.currentTimeMillis()
        val activeFresh = activeGatewayId.isNotBlank() &&
            now - lastActiveGatewaySeenAt <= ACTIVE_GATEWAY_TIMEOUT_MS
        val priority = priorityList()
        val preferredOnline = priority.firstOrNull { id ->
            now - (lastSeen[id] ?: 0L) <= ONLINE_WINDOW_MS && tokenReady[id] == true
        }
        if (activeFresh) {
            val preferredRank = priority.indexOf(preferredOnline)
            val activeRank = priority.indexOf(activeGatewayId)
            val elected = if (preferredOnline != null && preferredRank >= 0 &&
                activeRank >= 0 && preferredRank < activeRank
            ) preferredOnline else activeGatewayId
            return elected == ownId
        }
        return preferredOnline == ownId
    }

    private fun broadcastConfig() {
        val list = priorityList()
        if (list.isEmpty()) return
        app.telegramDirectClient.sendCoordinatorSignal(
            "FS_GW_CFG|${configVersion()}|${list.joinToString(",")}|${app.telegramGatewayPoller.currentUpdateOffset()}"
        )
    }

    private fun priorityList(): List<String> = prefs.getString("priority", "").orEmpty()
        .split(",").filter { DEVICE_ID.matches(it) }.distinct()

    private fun configVersion(): Long = prefs.getLong("config_version", 0L)

    private fun saveConfig(list: List<String>, version: Long) {
        val valid = list.filter { DEVICE_ID.matches(it) }.distinct()
        if (valid.isEmpty()) return
        prefs.edit().putString("priority", valid.joinToString(","))
            .putLong("config_version", maxOf(version, configVersion())).apply()
    }

    companion object {
        private val DEVICE_ID = Regex("TV-[A-Z0-9]{8}")
        private const val HEARTBEAT_INTERVAL_MS = 20_000L
        private const val HELLO_INTERVAL_MS = 60_000L
        private const val DISCOVERY_WINDOW_MS = 40_000L
        private const val STARTUP_ELECTION_GRACE_MS = 30_000L
        private const val CONFLICT_YIELD_MS = 90_000L
        private const val ONLINE_WINDOW_MS = 75_000L
        private const val ACTIVE_GATEWAY_TIMEOUT_MS = 65_000L
    }
}
