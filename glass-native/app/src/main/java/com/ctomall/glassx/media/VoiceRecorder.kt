package com.ctomall.glassx.media

import android.content.Context
import android.media.MediaRecorder
import android.os.Build
import com.ctomall.glassx.data.BridgeApi
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Records a voice note with the platform encoder (OGG/Opus) and hands the bytes
 * to the bridge. Works per chat; `stopAndSend` is blocking, call it off the main thread.
 */
class VoiceRecorder(private val context: Context) {
    private var recorder: MediaRecorder? = null
    private var output: File? = null
    private var startedAt = 0L

    val active: Boolean get() = recorder != null
    val elapsedSeconds: Long get() = if (startedAt == 0L) 0 else (System.currentTimeMillis() - startedAt) / 1000

    fun start(): String {
        if (recorder != null) return "busy"
        return try {
            val file = File(context.cacheDir, "voice-${System.currentTimeMillis()}.ogg")
            val media = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                MediaRecorder(context)
            } else {
                MediaRecorder()
            }
            media.setAudioSource(MediaRecorder.AudioSource.MIC)
            media.setOutputFormat(MediaRecorder.OutputFormat.OGG)
            media.setAudioEncoder(MediaRecorder.AudioEncoder.OPUS)
            media.setAudioSamplingRate(48000)
            media.setAudioChannels(1)
            media.setAudioEncodingBitRate(32000)
            media.setOutputFile(file.absolutePath)
            media.prepare()
            media.start()
            recorder = media
            output = file
            startedAt = System.currentTimeMillis()
            "ok"
        } catch (error: Exception) {
            release()
            error.message ?: "error"
        }
    }

    /** Returns a short status string, e.g. "sent:7". */
    fun stopAndSend(chat: String, api: BridgeApi): String {
        val media = recorder ?: return "idle"
        val seconds = elapsedSeconds.coerceAtLeast(1)
        try {
            media.stop()
        } catch (_: Exception) {
            cancel()
            return "too-short"
        }
        release()
        val file = output
        val result = if (file == null || file.length() == 0L) {
            "empty"
        } else {
            api.upload(chat, "audio", MIME, file.name, "", seconds.toInt(), file.readBytes())
        }
        file?.delete()
        output = null
        startedAt = 0L
        return if (result == null) "sent:$seconds" else "error:${result.removePrefix("发送失败：")}"
    }

    fun cancel() {
        try {
            recorder?.stop()
        } catch (_: Exception) {
            // never started; nothing to flush
        }
        release()
        output?.delete()
        output = null
        startedAt = 0L
    }

    private fun release() {
        try {
            recorder?.release()
        } catch (_: Exception) {
            // best effort
        }
        recorder = null
    }

    companion object {
        const val MIME = "audio/ogg; codecs=opus"
        fun supported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q
        fun label(seconds: Long): String = SimpleDateFormat("m:ss", Locale.ROOT).format(Date(seconds * 1000))
    }
}
