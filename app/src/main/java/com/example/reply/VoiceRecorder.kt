package com.example.reply

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import java.io.File

/** Ghi một đoạn thoại ngắn vào bộ nhớ tạm của ứng dụng. */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var file: File? = null

    fun start(): Boolean {
        cancel()
        // Xóa bản ghi cũ; bản vừa gửi được giữ lại tới lần sau để Telegram kịp tải lên.
        context.cacheDir.listFiles { f -> f.name.startsWith("reply_") }?.forEach { it.delete() }
        val opus = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        val target = File(context.cacheDir, "reply_${System.currentTimeMillis()}.${if (opus) "ogg" else "m4a"}")
        @Suppress("DEPRECATION")
        val next = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) MediaRecorder(context) else MediaRecorder()
        return runCatching {
            next.setAudioSource(MediaRecorder.AudioSource.MIC)
            next.setOutputFormat(if (opus) MediaRecorder.OutputFormat.OGG else MediaRecorder.OutputFormat.MPEG_4)
            next.setAudioEncoder(if (opus) MediaRecorder.AudioEncoder.OPUS else MediaRecorder.AudioEncoder.AAC)
            next.setAudioSamplingRate(48_000)
            next.setAudioEncodingBitRate(32_000)
            next.setOutputFile(target.absolutePath)
            next.prepare()
            next.start()
            recorder = next
            file = target
        }.onFailure { next.release() }.isSuccess
    }

    /** Độ to lớn nhất từ lần hỏi trước; luôn bằng 0 nghĩa là TV không đưa tiếng cho ứng dụng. */
    fun amplitude(): Int = runCatching { recorder?.maxAmplitude ?: 0 }.getOrDefault(0)

    fun stop(): File? {
        val active = recorder ?: return null
        recorder = null
        val ok = runCatching { active.stop() }.isSuccess
        active.release()
        return file?.takeIf { ok && it.length() > 0 }
    }

    fun cancel() {
        stop()?.delete()
        file = null
    }
}
