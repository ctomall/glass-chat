package com.ctomall.glassx.bridge

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import com.ctomall.glassx.MainActivity
import com.ctomall.glassx.R
import com.ctomall.glassx.data.BridgeApi
import com.glass.chat.WaNative

/**
 * Keeps the process alive while backgrounded so the WhatsApp socket survives.
 * The Rust bridge (and its local HTTP server) is started exactly once here.
 */
class BridgeService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannel()
        val open = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val content = PendingIntent.getActivity(this, 1, open, flags)
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, CHANNEL_ID)
        } else {
            Notification.Builder()
        }
        val notification = builder
            .setContentTitle("GlassX")
            .setContentText("WhatsApp 连接保持中")
            .setSmallIcon(R.drawable.ic_stat_glass)
            .setContentIntent(content)
            .setOngoing(true)
            .setSilent(true)
            .build()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, notification)
        }

        if (started) return
        started = true
        if (!WaNative.isLoaded()) {
            Log.e(TAG, "libglassbridge not loadable")
            return
        }
        Thread({
            Log.i(TAG, "bridge: ${WaNative.start(filesDir.absolutePath, BridgeApi.PORT)}")
        }, "bridge-start").start()
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = getSystemService(NotificationManager::class.java) ?: return
        val channel = NotificationChannel(CHANNEL_ID, "后台连接", NotificationManager.IMPORTANCE_LOW).apply {
            description = "保持 WhatsApp 连接，避免息屏掉线"
            setShowBadge(false)
        }
        manager.createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val TAG = "GlassX"
        private const val CHANNEL_ID = "bridge"
        private const val NOTIFICATION_ID = 41

        @Volatile
        private var started = false

        fun start(context: Context) {
            val intent = Intent(context, BridgeService::class.java)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }
    }
}
