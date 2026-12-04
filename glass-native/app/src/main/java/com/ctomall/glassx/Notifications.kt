package com.ctomall.glassx

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.ctomall.glassx.data.Chat
import com.ctomall.glassx.data.Message

object Notifications {
    private const val CHANNEL_ID = "messages"

    fun createChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, "新消息", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "新消息到达时的横幅提醒"
            },
        )
    }

    fun showMessage(context: Context, chat: Chat, message: Message) {
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return
        val intent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra("jid", chat.jid)
        }
        val pending = PendingIntent.getActivity(
            context, chat.jid.hashCode(), intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            android.app.Notification.Builder(context, CHANNEL_ID)
        } else {
            android.app.Notification.Builder()
        }
        val notification = builder
            .setContentTitle(chat.name ?: chat.number)
            .setContentText(message.text.ifBlank { "新消息" })
            .setStyle(android.app.Notification.BigTextStyle().bigText(message.text))
            .setSmallIcon(R.drawable.ic_stat_glass)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(android.app.Notification.CATEGORY_MESSAGE)
            .build()
        context.getSystemService(NotificationManager::class.java)?.notify(chat.jid.hashCode(), notification)
    }
}
