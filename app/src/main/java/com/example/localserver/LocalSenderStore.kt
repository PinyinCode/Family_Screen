package com.example.localserver

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.SecureRandom

data class LocalSender(
    val senderId: String,
    val senderName: String,
    val senderToken: String,
    val createdAtMs: Long,
    val clientLabel: String = "",
    val lastSeenMs: Long = 0L
)

/**
 * Stores paired home Wi-Fi phone tokens and uploaded local images inside internal app storage.
 * Zero external permissions required and persists across TV reboots.
 */
class LocalSenderStore(context: Context) {
    private val random = SecureRandom()
    private val lock = Any()
    private val sendersFile = File(context.filesDir, "local_senders.json")
    private val secretFile = File(context.filesDir, "local_media_secret.txt")
    val mediaDir: File = File(context.filesDir, "local_media").apply { mkdirs() }

    private val senders = mutableListOf<LocalSender>()
    val mediaAccessToken: String

    init {
        mediaAccessToken = loadOrCreateMediaSecret()
        loadSenders()
    }

    private fun loadOrCreateMediaSecret(): String {
        val existing = runCatching { secretFile.readText().trim() }.getOrNull()
        if (!existing.isNullOrBlank() && existing.length >= 24) return existing
        val created = randomHex(20)
        runCatching { secretFile.writeText(created) }
        return created
    }

    private fun randomHex(bytes: Int): String {
        val buf = ByteArray(bytes)
        random.nextBytes(buf)
        return buf.joinToString("") { "%02x".format(it) }
    }

    private fun loadSenders() {
        synchronized(lock) {
            senders.clear()
            if (!sendersFile.exists()) return
            runCatching {
                val arr = JSONArray(sendersFile.readText())
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val token = obj.optString("senderToken")
                    if (token.isBlank()) continue
                    senders += LocalSender(
                        senderId = obj.optString("senderId", "LOC-$i"),
                        senderName = obj.optString("senderName", "Bố mẹ").ifBlank { "Bố mẹ" },
                        senderToken = token,
                        createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                        clientLabel = obj.optString("clientLabel"),
                        lastSeenMs = obj.optLong("lastSeenMs", 0L)
                    )
                }
            }
        }
    }

    private fun saveSendersLocked() {
        runCatching {
            val arr = JSONArray()
            for (s in senders) {
                arr.put(
                    JSONObject()
                        .put("senderId", s.senderId)
                        .put("senderName", s.senderName)
                        .put("senderToken", s.senderToken)
                        .put("createdAtMs", s.createdAtMs)
                        .put("clientLabel", s.clientLabel)
                        .put("lastSeenMs", s.lastSeenMs)
                )
            }
            val tmp = File(sendersFile.parentFile, "${sendersFile.name}.tmp")
            tmp.writeText(arr.toString())
            if (!tmp.renameTo(sendersFile)) {
                sendersFile.writeText(arr.toString())
                tmp.delete()
            }
        }
    }

    fun countSenders(): Int = synchronized(lock) { senders.size }

    fun hasPairedSender(): Boolean = synchronized(lock) { senders.isNotEmpty() }

    fun findByToken(token: String?): LocalSender? {
        if (token.isNullOrBlank()) return null
        return synchronized(lock) {
            val index = senders.indexOfFirst { it.senderToken == token }
            if (index < 0) return@synchronized null
            val now = System.currentTimeMillis()
            // Trang web hỏi liên tục: chỉ ghi lại lần dùng cuối tối đa 10 phút một lần.
            if (now - senders[index].lastSeenMs > 600_000L) {
                senders[index] = senders[index].copy(lastSeenMs = now)
                saveSendersLocked()
            }
            senders[index]
        }
    }

    fun list(): List<LocalSender> = synchronized(lock) { senders.toList() }

    fun revoke(senderId: String) = synchronized(lock) {
        if (senders.removeAll { it.senderId == senderId }) saveSendersLocked()
    }

    fun registerSender(senderName: String, clientLabel: String = ""): LocalSender = synchronized(lock) {
        val cleanName = senderName.trim().take(40).ifBlank { "Bố mẹ" }
        val sender = LocalSender(
            senderId = "LOC-${randomHex(4).uppercase()}",
            senderName = cleanName,
            senderToken = randomHex(24),
            createdAtMs = System.currentTimeMillis(),
            clientLabel = clientLabel,
            lastSeenMs = System.currentTimeMillis()
        )
        senders += sender
        // Keep up to 20 paired family phones
        if (senders.size > 20) {
            senders.removeAt(0)
        }
        saveSendersLocked()
        sender
    }

    fun revokeAll() = synchronized(lock) {
        senders.clear()
        saveSendersLocked()
    }

    fun saveMedia(bytes: ByteArray, extension: String = "jpg"): Pair<String, File> {
        val safeExt = when (extension.lowercase()) {
            "png" -> "png"
            "webp" -> "webp"
            else -> "jpg"
        }
        val mediaId = "lm_${System.currentTimeMillis()}_${randomHex(4)}"
        val file = File(mediaDir, "$mediaId.$safeExt")
        file.writeBytes(bytes)
        cleanupOldMedia()
        return mediaId to file
    }

    fun findMediaFile(mediaId: String): File? {
        if (!SAFE_ID_REGEX.matches(mediaId)) return null
        val candidates = mediaDir.listFiles { f -> f.isFile && f.nameWithoutExtension == mediaId }
        return candidates?.firstOrNull()
    }

    fun deleteMediaById(mediaId: String) {
        findMediaFile(mediaId)?.let { runCatching { it.delete() } }
    }

    fun clearAllMedia() {
        mediaDir.listFiles()?.forEach { f ->
            if (f.isFile) runCatching { f.delete() }
        }
    }

    /** Keeps only a bounded rolling set of app-uploaded TV media. Safe to call at startup. */
    fun cleanupOldMedia() {
        val files = mediaDir.listFiles()?.filter { it.isFile }?.sortedByDescending { it.lastModified() } ?: return
        val cutoff = System.currentTimeMillis() - MAX_MEDIA_AGE_MS
        var keptCount = 0
        var keptBytes = 0L
        files.forEach { file ->
            val size = file.length()
            val keep = file.lastModified() >= cutoff &&
                keptCount < MAX_MEDIA_FILES &&
                keptBytes + size <= MAX_MEDIA_TOTAL_BYTES
            if (keep) {
                keptCount++
                keptBytes += size
            } else {
                runCatching { file.delete() }
            }
        }
    }

    companion object {
        private const val MAX_MEDIA_FILES = 50
        private const val MAX_MEDIA_AGE_MS = 14L * 24 * 60 * 60 * 1000
        private const val MAX_MEDIA_TOTAL_BYTES = 40L * 1024 * 1024
        private val SAFE_ID_REGEX = Regex("^[a-zA-Z0-9_-]{4,80}$")
    }
}
