package com.example.service

/** One continuous period with the TV screen on. [offAtMs] is null while it is still on. */
data class TvUsageSession(
    val id: Long,
    val onAtMs: Long,
    val offAtMs: Long?,
    val lastSeenAtMs: Long
)

/**
 * Keeps the TV on/off history. Pure Kotlin (no Android types) so it can be unit tested.
 * Gaps are measured with elapsedRealtime, so wall clock corrections do not break sessions.
 * Not thread-safe: [WatchSessionTracker] calls it while holding its own lock.
 */
class TvUsageLog(private val maxSessions: Int = 300) {
    private val items = mutableListOf<TvUsageSession>()
    private var startElapsedMs = 0L
    private var lastElapsedMs = 0L
    private var bootCount = -1

    fun sessions(): List<TvUsageSession> = items.toList()

    fun observe(screenOn: Boolean, nowElapsedMs: Long, nowWallMs: Long, boot: Int) {
        val open = items.lastOrNull()?.takeIf { it.offAtMs == null }
        if (open != null) {
            // Reboot, unplug or deep sleep: the TV was off since the last heartbeat.
            val interrupted = boot != bootCount ||
                nowElapsedMs < lastElapsedMs ||
                nowElapsedMs - lastElapsedMs >= MAX_HEARTBEAT_GAP_MS
            if (interrupted) {
                close(open, open.lastSeenAtMs, lastElapsedMs - startElapsedMs)
            } else {
                lastElapsedMs = nowElapsedMs
                // Recompute the start so it self-corrects once the TV clock syncs after boot.
                val updated = open.copy(
                    onAtMs = nowWallMs - (nowElapsedMs - startElapsedMs),
                    lastSeenAtMs = nowWallMs
                )
                items[items.lastIndex] = updated
                if (!screenOn) close(updated, nowWallMs, nowElapsedMs - startElapsedMs)
                return
            }
        }
        if (!screenOn || nowWallMs < MIN_VALID_WALL_MS) return
        items.add(TvUsageSession(nowWallMs, nowWallMs, null, nowWallMs))
        startElapsedMs = nowElapsedMs
        lastElapsedMs = nowElapsedMs
        bootCount = boot
        while (items.size > maxSessions) items.removeAt(0)
    }

    private fun close(session: TvUsageSession, offAtMs: Long, durationMs: Long) {
        if (durationMs < MIN_SESSION_MS) {
            items.removeAt(items.lastIndex) // ignore wake-up blips
        } else {
            items[items.lastIndex] = session.copy(offAtMs = offAtMs)
        }
    }

    fun encode(): String = buildString {
        append("$startElapsedMs,$lastElapsedMs,$bootCount")
        items.forEach { append("\n${it.id},${it.onAtMs},${it.offAtMs ?: -1},${it.lastSeenAtMs}") }
    }

    fun decode(raw: String) {
        items.clear()
        val lines = raw.split('\n')
        val head = lines.first().split(',')
        startElapsedMs = head.getOrNull(0)?.toLongOrNull() ?: 0L
        lastElapsedMs = head.getOrNull(1)?.toLongOrNull() ?: 0L
        bootCount = head.getOrNull(2)?.toIntOrNull() ?: -1
        lines.drop(1).forEach { line ->
            val p = line.split(',').mapNotNull { it.toLongOrNull() }
            if (p.size == 4) items.add(TvUsageSession(p[0], p[1], p[2].takeIf { it >= 0 }, p[3]))
        }
        while (items.size > maxSessions) items.removeAt(0)
    }

    companion object {
        // Above the 8s service heartbeat plus slow network calls in the same loop.
        const val MAX_HEARTBEAT_GAP_MS = 60_000L
        const val MIN_SESSION_MS = 5_000L
        private const val MIN_VALID_WALL_MS = 1_577_836_800_000L // 2020-01-01
    }
}
