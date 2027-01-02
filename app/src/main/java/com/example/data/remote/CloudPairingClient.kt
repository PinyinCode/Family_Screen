package com.example.data.remote

import com.example.data.model.DEFAULT_TV_LOCK_MESSAGE
import com.example.data.model.FamilyMessage
import com.example.data.model.MessagePriority
import com.example.data.model.RemoteTvLockState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.ConnectionSpec
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

data class PairCreateResult(
    val pairCode: String,
    val pairToken: String,
    val pairUrl: String,
    val expiresAtMs: Long,
    val wsBaseUrl: String
)

data class PairPollResult(
    val status: String,
    val deviceId: String? = null,
    val deviceToken: String? = null
)

data class TvSyncResult(
    val messages: List<FamilyMessage>,
    val lockState: RemoteTvLockState? = null,
    val deviceName: String = "",
    val nameUpdatedAtMs: Long = 0L
)

data class PairedPhone(
    val senderId: String,
    val senderName: String,
    val clientLabel: String,
    val createdAtMs: Long,
    val lastSeenMs: Long,
    val isLocal: Boolean = false
)

object ServerUrlNormalizer {
    fun toHttpBaseUrl(raw: String): String {
        val trimmed = raw.trim().trimEnd('/')
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("wss://", ignoreCase = true) -> "https://" + trimmed.substring(6)
            trimmed.startsWith("ws://", ignoreCase = true) -> "http://" + trimmed.substring(5)
            trimmed.startsWith("https://", ignoreCase = true) ||
                trimmed.startsWith("http://", ignoreCase = true) -> trimmed
            else -> "https://$trimmed"
        }
    }

    fun toWsBaseUrl(raw: String): String {
        val http = toHttpBaseUrl(raw)
        if (http.isEmpty()) return ""
        return when {
            http.startsWith("https://", ignoreCase = true) -> "wss://" + http.substring(8)
            http.startsWith("http://", ignoreCase = true) -> "ws://" + http.substring(7)
            else -> http
        }
    }
}

class CloudPairingClient {
    private val client = OkHttpClient.Builder()
        .connectionSpecs(
            listOf(
                ConnectionSpec.MODERN_TLS,
                ConnectionSpec.COMPATIBLE_TLS,
                ConnectionSpec.CLEARTEXT
            )
        )
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()

    // Dedicated fast client for periodic background sync so one stalled request never blocks heartbeats > 12s
    private val syncClient = client.newBuilder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .build()

    suspend fun requestPairCode(
        rawServerUrl: String,
        deviceId: String,
        deviceName: String,
        deviceModel: String
    ): Result<PairCreateResult> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        val wsBase = ServerUrlNormalizer.toWsBaseUrl(rawServerUrl)
        if (httpBase.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Bạn hãy nhập địa chỉ máy chủ trước nhé."))
        }
        runCatching {
            val payload = JSONObject()
                .put("deviceId", deviceId)
                .put("deviceName", deviceName)
                .put("deviceModel", deviceModel)
                .toString()
            val req = Request.Builder()
                .url("$httpBase/api/pair/create")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { res ->
                val bodyStr = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val errMsg = runCatching { JSONObject(bodyStr).optString("error") }
                        .getOrNull()
                        .takeUnless { it.isNullOrBlank() }
                        ?: "Không kết nối được máy chủ (mã ${res.code})."
                    error(errMsg)
                }
                val json = JSONObject(bodyStr)
                PairCreateResult(
                    pairCode = json.getString("pairCode"),
                    pairToken = json.getString("pairToken"),
                    pairUrl = json.optString("pairUrl", "$httpBase/?code=${json.getString("pairCode")}"),
                    expiresAtMs = json.optLong("expiresAtMs", System.currentTimeMillis() + 5 * 60_000L),
                    wsBaseUrl = wsBase
                )
            }
        }
    }

    suspend fun pollPairStatus(
        rawServerUrl: String,
        pairToken: String
    ): Result<PairPollResult> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        if (httpBase.isBlank() || pairToken.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Thiếu thông tin"))
        }
        runCatching {
            val req = Request.Builder()
                .url("$httpBase/api/pair/status?pairToken=${java.net.URLEncoder.encode(pairToken, "UTF-8")}")
                .get()
                .build()
            client.newCall(req).execute().use { res ->
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                PairPollResult(
                    status = json.optString("status", "WAITING"),
                    deviceId = json.optString("deviceId").takeIf { it.isNotBlank() },
                    deviceToken = json.optString("deviceToken").takeIf { it.isNotBlank() }
                )
            }
        }
    }

    suspend fun requestPinReset(rawServerUrl: String, deviceToken: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
                val req = Request.Builder().url("$base/api/tv/pin-reset-request")
                    .addHeader("Authorization", "Bearer $deviceToken")
                    .post("{}".toRequestBody("application/json; charset=utf-8".toMediaType())).build()
                client.newCall(req).execute().use { res ->
                    val body = res.body?.string().orEmpty()
                    if (!res.isSuccessful) error(runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty().ifBlank { "Không gửi được yêu cầu Telegram (HTTP ${res.code})." })
                }
            }
        }

    data class PinResetStatus(val status: String, val resetToken: String = "")

    suspend fun getPinResetStatus(rawServerUrl: String, deviceToken: String): Result<PinResetStatus> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
                val req = Request.Builder().url("$base/api/tv/pin-reset-status")
                    .addHeader("Authorization", "Bearer $deviceToken").get().build()
                client.newCall(req).execute().use { res ->
                    val body = res.body?.string().orEmpty()
                    if (!res.isSuccessful) error("Không kiểm tra được duyệt Telegram (HTTP ${res.code}).")
                    val json = JSONObject(body)
                    PinResetStatus(json.optString("status", "PENDING"), json.optString("resetToken"))
                }
            }
        }

    suspend fun setPinWithReset(
        rawServerUrl: String, deviceToken: String, pin: String, resetToken: String
    ): Result<Triple<String, String, Long>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
            val payload = JSONObject().put("pin", pin).put("confirmPin", pin).put("resetToken", resetToken).toString()
            val req = Request.Builder().url("$base/api/tv/pin")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType())).build()
            client.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) error(runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty().ifBlank { "Không lưu được PIN mới (HTTP ${res.code})." })
                val json = JSONObject(body)
                Triple(json.getString("pinSalt"), json.getString("pinHash"), json.getLong("pinVersion"))
            }
        }
    }

    /** Reports a locally PIN-unlocked TV; the server forwards a notification to the family Telegram group. */
    suspend fun reportPinUnlock(
        rawServerUrl: String,
        deviceToken: String,
        eventId: Long
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        if (httpBase.isBlank() || deviceToken.isBlank() || eventId <= 0L) {
            return@withContext Result.failure(IllegalArgumentException("Thiếu thông tin máy chủ hoặc TV."))
        }
        runCatching {
            val payload = JSONObject().put("eventId", eventId).toString()
            val req = Request.Builder()
                .url("$httpBase/api/tv/pin-unlocked")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            syncClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
            }
        }
    }

    /** Uploads the TV on/off history so the phone can show it while away from home. */
    suspend fun reportUsage(
        rawServerUrl: String,
        deviceToken: String,
        sessions: org.json.JSONArray,
        appVersion: String,
        updateStatus: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        runCatching {
            val payload = JSONObject()
                .put("sessions", sessions)
                .put("appVersion", appVersion)
                .put("updateStatus", updateStatus)
                .toString()
            val req = Request.Builder()
                .url("$httpBase/api/tv/usage")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            syncClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
            }
        }
    }

    suspend fun fetchMissedMessages(
        rawServerUrl: String,
        deviceToken: String,
        sinceSeq: Long,
        sessionStartedAtMs: Long = 0L,
        canStandby: Boolean = false
    ): Result<TvSyncResult> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        if (httpBase.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.success(TvSyncResult(emptyList(), null))
        }
        runCatching {
            val sessionParam = if (sessionStartedAtMs > 0L) "&sessionStartedAtMs=$sessionStartedAtMs" else ""
            val standbyParam = "&canStandby=${if (canStandby) 1 else 0}"
            val req = Request.Builder()
                .url("$httpBase/api/messages?sinceSeq=$sinceSeq&token=${java.net.URLEncoder.encode(deviceToken, "UTF-8")}$sessionParam$standbyParam")
                .addHeader("Authorization", "Bearer $deviceToken")
                .get()
                .build()
            syncClient.newCall(req).execute().use { res ->
                if (!res.isSuccessful) error("HTTP ${res.code}")
                val json = JSONObject(res.body?.string().orEmpty().ifBlank { "{}" })
                val lockObj = json.optJSONObject("lockState")
                val lockState = lockObj?.let { obj ->
                    RemoteTvLockState(
                        locked = obj.optBoolean("locked", false),
                        lockMessage = obj.optString("lockMessage").ifBlank { DEFAULT_TV_LOCK_MESSAGE },
                        lockVersion = obj.optLong("lockVersion", 0L),
                        pinSalt = obj.optString("pinSalt").takeUnless { it == "null" }.orEmpty(),
                        pinHash = obj.optString("pinHash").takeUnless { it == "null" }.orEmpty(),
                        pinVersion = obj.optLong("pinVersion", 0L),
                        hasPin = obj.optBoolean("hasPin", false),
                        standbyRequestedAtMs = obj.optLong("standbyRequestedAtMs", 0L),
                        updateRequestedAtMs = obj.optLong("updateRequestedAtMs", 0L)
                    )
                }
                val arr = json.optJSONArray("messages")
                val list = if (arr == null) emptyList() else buildList {
                    for (i in 0 until arr.length()) {
                        val obj = arr.getJSONObject(i)
                        val priority = if (obj.optString("priority").equals("IMPORTANT", true)) {
                            MessagePriority.IMPORTANT
                        } else {
                            MessagePriority.NORMAL
                        }
                        val duration = obj.optInt("durationSeconds", 0)
                            .takeIf { it > 0 }
                            ?.coerceIn(5, 3600)
                        add(
                            FamilyMessage(
                                id = obj.getString("id"),
                                serverSeq = obj.optLong("seq", 0L),
                                senderName = obj.optString("senderName").ifBlank { "Bố mẹ" },
                                body = obj.optString("text").ifBlank { "Hình ảnh từ gia đình" },
                                imageUrl = obj.optString("imageUrl").takeIf { it.isNotBlank() && it != "null" },
                                priority = priority,
                                createdAtMs = obj.optLong("createdAtMs", System.currentTimeMillis()),
                                durationSeconds = duration,
                                turnOffTvAfter = obj.optBoolean("turnOffTvAfter", false),
                                lockTvAfter = obj.optBoolean("lockTvAfter", false)
                            )
                        )
                    }
                }
                TvSyncResult(
                    messages = list,
                    lockState = lockState,
                    deviceName = json.optString("deviceName").trim(),
                    nameUpdatedAtMs = json.optLong("nameUpdatedAtMs", 0L)
                )
            }
        }
    }

    suspend fun fetchPairedPhones(rawServerUrl: String, deviceToken: String): Result<List<PairedPhone>> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
                val req = Request.Builder().url("$base/api/tv/senders")
                    .addHeader("Authorization", "Bearer $deviceToken")
                    .build()
                syncClient.newCall(req).execute().use { res ->
                    val body = res.body?.string().orEmpty()
                    if (!res.isSuccessful) error("Không lấy được danh sách từ máy chủ (HTTP ${res.code}).")
                    val arr = JSONObject(body).getJSONArray("senders")
                    (0 until arr.length()).map { i ->
                        val o = arr.getJSONObject(i)
                        PairedPhone(
                            senderId = o.getString("senderId"),
                            senderName = o.optString("senderName"),
                            clientLabel = o.optString("clientLabel"),
                            createdAtMs = o.optLong("createdAtMs"),
                            lastSeenMs = o.optLong("lastSeenMs")
                        )
                    }
                }
            }
        }

    suspend fun removePairedPhone(rawServerUrl: String, deviceToken: String, senderId: String): Result<Unit> =
        withContext(Dispatchers.IO) {
            runCatching {
                val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
                val req = Request.Builder().url("$base/api/tv/senders/$senderId")
                    .addHeader("Authorization", "Bearer $deviceToken")
                    .delete()
                    .build()
                syncClient.newCall(req).execute().use { res ->
                    if (!res.isSuccessful) error("Không xóa được trên máy chủ (HTTP ${res.code}).")
                }
            }
        }

    suspend fun updateDeviceName(
        rawServerUrl: String,
        deviceToken: String,
        deviceName: String
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
            val payload = JSONObject().put("deviceName", deviceName.trim()).toString()
            val req = Request.Builder().url("$base/api/tv/name")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            syncClient.newCall(req).execute().use { res ->
                val body = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    error(runCatching { JSONObject(body).optString("error") }.getOrNull().orEmpty().ifBlank { "Không đồng bộ được tên TV (HTTP ${res.code})." })
                }
            }
        }
    }

    suspend fun postTvState(
        rawServerUrl: String,
        deviceToken: String,
        locked: Boolean,
        lockMessage: String,
        lockVersion: Long,
        hasPin: Boolean,
        pinSalt: String,
        pinHash: String,
        pinVersion: Long,
        canStandby: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        if (httpBase.isBlank() || deviceToken.isBlank()) {
            return@withContext Result.failure(IllegalArgumentException("Thiếu địa chỉ máy chủ hoặc mã ghép nối TV."))
        }
        runCatching {
            val payload = JSONObject()
                .put("locked", locked)
                .put("lockMessage", lockMessage)
                .put("lockVersion", lockVersion)
                .put("hasPin", hasPin)
                .put("pinSalt", pinSalt)
                .put("pinHash", pinHash)
                .put("pinVersion", pinVersion)
                .put("canStandby", canStandby)
                .toString()
            val req = Request.Builder()
                .url("$httpBase/api/tv/state")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            syncClient.newCall(req).execute().use { res ->
                val responseBody = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    val message = runCatching { JSONObject(responseBody).optString("error") }.getOrNull().orEmpty()
                    error(message.ifBlank { "Không đồng bộ được trạng thái/PIN lên Render (HTTP ${res.code})." })
                }
                val responseJson = JSONObject(responseBody.ifBlank { "{}" })
                if (responseJson.has("pinAccepted") && !responseJson.optBoolean("pinAccepted", false)) {
                    error("Render chưa xác nhận đúng phiên bản PIN của TV.")
                }
            }
        }
    }

    suspend fun sendMessageAck(
        rawServerUrl: String,
        deviceToken: String,
        messageId: String,
        state: String = "DISPLAYED"
    ) = withContext(Dispatchers.IO) {
        val httpBase = ServerUrlNormalizer.toHttpBaseUrl(rawServerUrl)
        if (httpBase.isBlank() || deviceToken.isBlank() || messageId.isBlank()) return@withContext
        runCatching {
            val payload = JSONObject().put("state", state).toString()
            val req = Request.Builder()
                .url("$httpBase/api/messages/$messageId/ack")
                .addHeader("Authorization", "Bearer $deviceToken")
                .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                .build()
            client.newCall(req).execute().use { _ -> }
        }
    }
}
