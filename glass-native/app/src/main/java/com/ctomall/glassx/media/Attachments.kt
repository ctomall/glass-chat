package com.ctomall.glassx.media

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.ctomall.glassx.data.BridgeApi
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Turns a content:// picker result into one `/api/upload` call. */
object Attachments {
    private const val LIMIT = 12 * 1024 * 1024

    suspend fun send(context: Context, chat: String, kindHint: String, uri: Uri): String? = withContext(Dispatchers.IO) {
        val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
        val kind = when {
            kindHint.startsWith("image") && mime.startsWith("image/") -> "image"
            kindHint.startsWith("video") && mime.startsWith("video/") -> "video"
            mime.startsWith("image/") -> "image"
            else -> "document"
        }
        val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() }
            ?: return@withContext "读不到这个文件"
        if (bytes.size > LIMIT) return@withContext "文件太大（上限 12 MB）"
        val name = displayName(context, uri) ?: "file"
        BridgeApi().upload(chat, kind, mime, name, "", 0, bytes)
    }

    private fun displayName(context: Context, uri: Uri): String? = runCatching {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0) else null
        }
    }.getOrNull() ?: uri.lastPathSegment
}
