package com.ctomall.glassx

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.ActivityResultContracts
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.ctomall.glassx.bridge.BridgeService
import com.ctomall.glassx.media.Attachments
import com.ctomall.glassx.ui.AiSheet
import com.ctomall.glassx.ui.ChatsScreen
import com.ctomall.glassx.ui.GlassBackdrop
import com.ctomall.glassx.ui.GlassSheet
import com.ctomall.glassx.ui.GlassTheme
import com.ctomall.glassx.ui.Glass
import com.ctomall.glassx.ui.GroupSheet
import com.ctomall.glassx.ui.Launchers
import com.ctomall.glassx.ui.LogsSheet
import com.ctomall.glassx.ui.NewChatSheet
import com.ctomall.glassx.ui.PairingScreen
import com.ctomall.glassx.ui.SettingsSheet
import com.ctomall.glassx.ui.Sheet
import com.ctomall.glassx.ui.ThreadScreen
import com.ctomall.glassx.ui.UpdateSheet
import com.ctomall.glassx.update.Updater
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {

    private val openJid = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        openJid.value = intent?.getStringExtra("jid")
        BridgeService.start(this)
        setContent { GlassTheme { Root(openJid) } }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        openJid.value = intent.getStringExtra("jid")
    }

    override fun onStart() {
        super.onStart()
        GlassApp.get(this).repo.setForeground(true)
    }

    override fun onStop() {
        GlassApp.get(this).repo.setForeground(false)
        super.onStop()
    }
}

@Composable
private fun Root(openJid: mutableStateOf<String?>) {
    val app = GlassApp.get(androidx.compose.ui.platform.LocalContext.current)
    val repo = app.repo
    val scope = rememberCoroutineScope()
    val nav = rememberNavController()
    val session by repo.session.collectAsStateWithLifecycle()
    val up by repo.bridgeUp.collectAsStateWithLifecycle()
    val amoled by repo.amoled.collectAsStateWithLifecycle()
    val prefs by app.prefsFlow().collectAsStateWithLifecycle(initialValue = emptyMap())
    val linked by remember { derivedStateOf { session?.linked == true && session?.hasQr != true } }
    var sheet by remember { mutableStateOf<Sheet?>(null) }
    var toast by remember { mutableStateOf<String?>(null) }
    val launchers = rememberLaunchers(app)

    // One short notice at a time, for any screen.
    LaunchedEffect(Unit) {
        repo.events.collect {
            toast = it
            delay(2_400)
            toast = null
        }
    }
    // Notification banner permission, asked once, right after pairing.
    val notifAsk = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    LaunchedEffect(linked) {
        val asked = prefs["notif_asked"] == true
        if (linked && !asked && Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(app, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            app.prefs().edit().putBoolean("notif_asked", true).apply()
            notifAsk.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    // GitHub OTA: on first launch after pairing and then at most every 6 hours.
    LaunchedEffect(linked) {
        if (!linked || prefs["ota_auto"] == false) return@LaunchedEffect
        val last = prefs["ota_last_check"] as? Long ?: 0L
        if (System.currentTimeMillis() - last < 6 * 3_600_000L) return@LaunchedEffect
        app.prefs().edit().putLong("ota_last_check", System.currentTimeMillis()).apply()
        val info = Updater.checkAsync(app).getOrNull() ?: return@LaunchedEffect
        sheet = Sheet.Update(info)
    }
    LaunchedEffect(openJid.value) {
        val jid = openJid.value ?: return@LaunchedEffect
        if (linked && jid.isNotBlank()) {
            nav.navigate("thread/$jid")
            openJid.value = null
        }
    }
    // Pairing finished (or the phone unlinked): swap the start screen.
    var wasLinked by remember { mutableStateOf(linked) }
    LaunchedEffect(linked) {
        if (linked == wasLinked) return@LaunchedEffect
        wasLinked = linked
        if (linked) nav.navigate("chats") { popUpTo(0) { inclusive = true } }
        else nav.navigate("pair") { popUpTo(0) { inclusive = true } }
    }

    Box(Modifier.fillMaxSize()) {
        GlassBackdrop(amoled)
        NavHost(
            navController = nav,
            startDestination = if (linked) "chats" else "pair",
            modifier = Modifier.fillMaxSize(),
            enterTransition = { slideInHorizontally(tween(340, easing = Glass.move)) { it / 4 } + fadeIn(tween(240)) },
            exitTransition = { fadeOut(tween(200)) },
            popEnterTransition = { fadeIn(tween(220)) },
            popExitTransition = { slideOutHorizontally(tween(300, easing = Glass.move)) { it / 4 } + fadeOut(tween(240)) },
        ) {
            composable("pair") { PairingScreen(app) { sheet = it } }
            composable("chats") {
                ChatsScreen(
                    app,
                    onOpenThread = { nav.navigate("thread/$it") },
                    onOpen = { sheet = it },
                )
            }
            composable(
                "thread/{jid}",
                arguments = listOf(navArgument("jid") { type = NavType.StringType }),
            ) { entry ->
                val jid = entry.arguments?.getString("jid").orEmpty()
                ThreadScreen(app, jid, onBack = { nav.popBackStack() }, onOpen = { sheet = it }, launchers = launchers)
            }
        }

        if (up.not()) {
            Text(
                "协议桥没有响应，正在重试…",
                color = Color.White,
                fontSize = 12.sp,
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 6.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xCCB3261E))
                    .padding(horizontal = 14.dp, vertical = 5.dp),
            )
        }
        toast?.let {
            Text(
                it,
                color = Glass.ink,
                fontSize = 13.sp,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 96.dp)
                    .clip(RoundedCornerShape(50))
                    .background(Color(0xE6262238))
                    .padding(horizontal = 16.dp, vertical = 9.dp),
            )
        }

        when (val current = sheet) {
            null -> Unit
            Sheet.Settings -> SettingsSheet(app, onDismiss = { sheet = null }, onOpen = { sheet = it })
            is Sheet.NewChat -> NewChatSheet(
                app, current.forwardText,
                onDismiss = { sheet = null },
                onOpenThread = { jid ->
                    sheet = null
                    nav.navigate("thread/$jid")
                },
            )
            is Sheet.Group -> GroupSheet(app, current.jid, onDismiss = { sheet = null })
            is Sheet.Ai -> AiSheet(app, current.jid, onDismiss = { sheet = null })
            Sheet.Logs -> LogsSheet(app, onDismiss = { sheet = null })
            is Sheet.Update -> UpdateSheet(app, current.info, onDismiss = { sheet = null })
        }
        // Registered after the NavHost, so it wins over navigation's back handling.
        androidx.activity.compose.BackHandler(enabled = sheet != null) { sheet = null }
    }
}

@Composable
private fun rememberLaunchers(app: GlassApp): Launchers {
    val scope = rememberCoroutineScope()
    var pendingKind by remember { mutableStateOf("") }
    var pendingChat by remember { mutableStateOf("") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val chat = pendingChat
        val kind = pendingKind
        if (uri != null && chat.isNotBlank()) {
            app.busy.value = "正在发送附件…"
            scope.launch {
                val error = Attachments.send(app, chat, kind, uri)
                app.busy.value = null
                app.repo.events.tryEmit(error?.let { "发送失败：$it" } ?: "已发送附件")
                app.repo.refresh()
            }
        }
    }
    val requestRecord = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (!granted) app.repo.events.tryEmit("没有录音权限，无法发语音")
    }
    return Launchers(
        pick = { pendingKind = it; pick.launch(it) },
        requestRecordPermission = { requestRecord.launch(Manifest.permission.RECORD_AUDIO) },
    ).also { launchers ->
        launchers.hasPermission = { ContextCompat.checkSelfPermission(app, it) == PackageManager.PERMISSION_GRANTED }
        launchers.setChat = { pendingChat = it }
    }
}
