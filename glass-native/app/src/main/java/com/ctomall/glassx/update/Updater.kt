package com.ctomall.glassx.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.ctomall.glassx.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * GitHub-hosted OTA: a small JSON manifest next to the APK on a GitHub Release.
 *
 * manifest: https://github.com/<owner>/<repo>/releases/latest/download/update.json
 * { versionCode, versionName, size, sha256, apkUrl, notes, publishedAt }
 *
 * The manifest only ships over HTTPS, and the APK must hash to the published
 * sha256 before it is handed to the system installer, which in turn rejects it
 * unless it is signed with the same key as the installed app.
 */
object Updater {

    data class Info(
        val versionCode: Int,
        val versionName: String,
        val size: Long,
        val sha256: String,
        val apkUrl: String,
        val notes: String,
        val publishedAt: String,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .callTimeout(10, TimeUnit.MINUTES)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val manifestUrl: String get() = BuildConfig.OTA_MANIFEST_URL

    fun currentVersionCode(context: Context): Int = try {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        if (Build.VERSION.SDK_INT >= 33) {
            info.longVersionCode.toInt()
        } else {
            @Suppress("DEPRECATION")
            info.versionCode
        }
    } catch (error: android.content.pm.PackageManager.NameNotFoundException) {
        BuildConfig.VERSION_CODE
    }

    /** Returns the newer release, or null when this build is already the newest. */
    @Throws(IOException::class)
    fun check(context: Context): Info? {
        val body = fetchJson(manifestUrl)
        val apkUrl = body.optString("apkUrl")
        if (!apkUrl.startsWith("https://")) throw IOException("更新清单里的安装包地址不是 HTTPS")
        val info = Info(
            versionCode = body.optInt("versionCode"),
            versionName = body.optString("versionName"),
            size = body.optLong("size"),
            sha256 = body.optString("sha256").lowercase(),
            apkUrl = apkUrl,
            notes = body.optString("notes"),
            publishedAt = body.optString("publishedAt"),
        )
        if (info.versionCode <= 0 || info.sha256.length != 64) throw IOException("更新清单格式不对")
        return if (info.versionCode > currentVersionCode(context)) info else null
    }

    /** Downloads into the app's files dir, streaming through sha256. Blocking. */
    @Throws(IOException::class)
    fun download(context: Context, info: Info, onProgress: (Long, Long) -> Unit): File {
        val dir = File(context.filesDir, "updates").apply { mkdirs() }
        val part = File(dir, "update.apk.part")
        val done = File(dir, "update.apk")
        val digest = MessageDigest.getInstance("SHA-256")
        var received = 0L
        client.newCall(Request.Builder().url(info.apkUrl).get().build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("下载失败 HTTP ${response.code}")
            val total = response.body.contentLength().takeIf { it > 0 } ?: info.size
            part.outputStream().use { out ->
                val buffer = ByteArray(256 * 1024)
                val input = response.body.byteStream()
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    out.write(buffer, 0, read)
                    digest.update(buffer, 0, read)
                    received += read
                    onProgress(received, total)
                }
            }
        }
        val actual = digest.digest().joinToString("") { "%02x".format(it) }
        if (actual != info.sha256) {
            part.delete()
            throw IOException("校验失败，安装包可能被替换")
        }
        if (done.exists()) done.delete()
        if (!part.renameTo(done)) throw IOException("无法保存安装包")
        return done
    }

    fun canInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()

    fun requestInstallPermission(context: Context) {
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}")),
        )
    }

    fun install(context: Context, file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    @Throws(IOException::class)
    private fun fetchJson(url: String): JSONObject {
        val request = Request.Builder().url(url).get().header("Accept", "application/json").build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("HTTP ${response.code}")
            return JSONObject(response.body.string())
        }
    }

    suspend fun checkAsync(context: Context): Result<Info?> = withContext(Dispatchers.IO) {
        runCatching { check(context) }
    }

    suspend fun downloadAsync(context: Context, info: Info, onProgress: (Long, Long) -> Unit): Result<File> =
        withContext(Dispatchers.IO) { runCatching { download(context, info, onProgress) } }
}
