package com.example.service

import android.app.PendingIntent
import android.widget.Toast
import android.os.Handler
import android.os.Looper
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings
import com.example.BuildConfig
import com.example.data.local.DiagnosticLogBuffer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Downloads the newest APK from GitHub Releases and hands it to the system installer. */
class UpdateManager(
    private val context: Context,
    private val scope: CoroutineScope,
    private val logger: DiagnosticLogBuffer
) {
    private val running = AtomicBoolean(false)
    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    @Volatile
    private var lastRequestAtMs = 0L

    /** Cloud requests are seen on every sync, so each one runs only once. */
    fun onRemoteRequest(requestedAtMs: Long, tvLocked: Boolean) {
        if (requestedAtMs <= lastRequestAtMs) return
        lastRequestAtMs = requestedAtMs
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context, "Đã nhận lệnh cập nhật từ Server. Đang kiểm tra phiên bản...", Toast.LENGTH_LONG).show()
        }
        checkAndInstall(tvLocked)
    }

    fun checkAndInstall(tvLocked: Boolean) {
        if (tvLocked) {
            status = "TV đang khóa. Hãy mở khóa rồi cập nhật."
            notifyStatus(status)
            return
        }
        if (!running.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                update()
            } catch (e: Exception) {
                status = "Cập nhật lỗi: ${e.message}"
                notifyStatus(status)
                logger.warn(TAG, status)
            } finally {
                running.set(false)
            }
        }
    }

    private fun update() {
        status = "Đang kiểm tra bản mới..."
        notifyStatus(status)
        val release = client.newCall(Request.Builder().url(LATEST_RELEASE_URL).build()).execute().use { res ->
            if (res.code == 404) error("Chưa có bản phát hành nào.")
            if (!res.isSuccessful) error("GitHub trả mã ${res.code}")
            JSONObject(res.body?.string().orEmpty())
        }
        val tag = release.getString("tag_name")
        // Tags look like v1.0.<versionCode>
        val latestCode = tag.substringAfterLast('.').toIntOrNull() ?: error("Tên bản phát hành lạ: $tag")
        if (latestCode <= BuildConfig.VERSION_CODE) {
            status = "TV đang dùng bản mới nhất."
            notifyStatus(status)
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            status = "Trên TV hãy cho phép Family Screen cài ứng dụng, rồi bấm Cập nhật lại."
            notifyStatus(status)
            context.startActivity(
                Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            return
        }
        val assets = release.getJSONArray("assets")
        val url = (0 until assets.length())
            .map { assets.getJSONObject(it) }
            .firstOrNull { it.getString("name").endsWith(".apk") }
            ?.getString("browser_download_url")
            ?: error("Bản $tag không có file APK.")

        status = "Đang tải bản $tag..."
        notifyStatus(status)
        val apk = File(context.cacheDir, "update.apk")
        client.newCall(Request.Builder().url(url).build()).execute().use { res ->
            if (!res.isSuccessful) error("Tải APK lỗi mã ${res.code}")
            val body = res.body ?: error("File tải về trống.")
            apk.outputStream().use { out -> body.byteStream().copyTo(out) }
        }
        val info = context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
        if (info?.packageName != context.packageName) error("File APK không đúng ứng dụng.")
        install(apk)
    }

    private fun notifyStatus(message: String) {
        Handler(Looper.getMainLooper()).post {
            Toast.makeText(context.applicationContext, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun install(apk: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            session.openWrite("update.apk", 0, apk.length()).use { out ->
                apk.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
            val callback = PendingIntent.getBroadcast(
                context,
                sessionId,
                Intent(context, UpdateInstallReceiver::class.java),
                flags
            )
            status = "Đang cài đặt..."
            notifyStatus(status)
            session.commit(callback.intentSender)
        }
    }

    companion object {
        private const val TAG = "FS_UPDATE"
        private const val LATEST_RELEASE_URL =
            "https://api.github.com/repos/PinyinCode/Family_Screen/releases/latest"

        @Volatile
        var status: String = ""
    }
}

class UpdateInstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
                UpdateManager.status = "Hãy bấm Cài đặt trên màn hình TV."
                if (confirm != null) {
                    runCatching { context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                }
            }
            PackageInstaller.STATUS_SUCCESS -> UpdateManager.status = "Đã cập nhật xong."
            else -> UpdateManager.status = "Cài không thành công: " +
                intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        }
    }
}
