package com.ctomall.glassx

import android.app.Application
import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

class GlassApp : Application() {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    lateinit var repo: ChatRepository
        private set

    override fun onCreate() {
        super.onCreate()
        val prefs = getSharedPreferences("glassx", MODE_PRIVATE)
        repo = ChatRepository(scope, prefs)
        repo.onBackgroundMessage = { chat, message -> Notifications.showMessage(this, chat, message) }
        Notifications.createChannels(this)
        repo.start()
    }

    /** All preference values, re-emitted whenever one changes. */
    fun prefsFlow(): Flow<android.content.SharedPreferences> = callbackFlow {
        val listener = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> trySend(prefs()) }
        prefs().registerOnSharedPreferenceChangeListener(listener)
        trySend(prefs())
        awaitClose { prefs().unregisterOnSharedPreferenceChangeListener(listener) }
    }

    fun prefs(): android.content.SharedPreferences = getSharedPreferences("glassx", MODE_PRIVATE)

    companion object {
        fun get(context: Context): GlassApp = context.applicationContext as GlassApp
    }
}
