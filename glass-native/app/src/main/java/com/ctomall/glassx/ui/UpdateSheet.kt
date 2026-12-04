package com.ctomall.glassx.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.Lifecycle
import com.ctomall.glassx.BuildConfig
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.ChatRepository
import com.ctomall.glassx.update.Updater
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

private sealed interface Ota {
    data object Checking : Ota
    data object Current : Ota
    data class Available(val info: Updater.Info) : Ota
    data class Downloading(val info: Updater.Info, val received: Long, val total: Long) : Ota
    data class Ready(val info: Updater.Info, val file: File) : Ota
    data class Failed(val info: Updater.Info?, val reason: String) : Ota
}

@Composable
fun UpdateSheet(app: GlassApp, preset: Updater.Info?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<Ota>(if (preset != null) Ota.Available(preset) else Ota.Checking) }
    var pendingInstall by remember { mutableStateOf<File?>(null) }

    LaunchedEffect(preset) {
        if (preset == null) {
            state = Updater.checkAsync(context).fold(
                { it?.let { info -> Ota.Available(info) } ?: Ota.Current },
                { Ota.Failed(null, "检查失败：${it.message ?: "网络不可用"}") },
            )
            app.prefs().edit().putLong("ota_last_check", System.currentTimeMillis()).apply()
        }
    }

    fun startDownload(info: Updater.Info) {
        scope.launch {
            val result = Updater.downloadAsync(context, info) { received, total ->
                scope.launch(Dispatchers.Main) { state = Ota.Downloading(info, received, total) }
            }
            state = result.fold({ Ota.Ready(info, it) }, { Ota.Failed(info, "下载失败：${it.message}") })
        }
    }

    fun install(file: File) {
        if (Updater.canInstall(context)) {
            Updater.install(context, file)
        } else {
            pendingInstall = file
            Updater.requestInstallPermission(context)
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val file = pendingInstall
        if (file != null && Updater.canInstall(context)) {
            pendingInstall = null
            Updater.install(context, file)
        }
    }

    GlassSheet(onDismiss, title = "更新") {
        val prefs by app.prefsFlow().collectAsStateWithLifecycle(initialValue = emptyMap())
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("GlassX ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", color = Glass.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                Hint("协议桥 ${com.glass.chat.WaNative.version()}")
            }
            Pill("重新检查", primary = false, enabled = state !is Ota.Downloading, onClick = {
                state = Ota.Checking
                scope.launch {
                    state = Updater.checkAsync(context).fold(
                        { it?.let { info -> Ota.Available(info) } ?: Ota.Current },
                        { Ota.Failed(null, "检查失败：${it.message ?: "网络不可用"}") },
                    )
                }
            })
        }
        Spacer(Modifier.height(14.dp))
        Hairline()
        Spacer(Modifier.height(14.dp))

        when (val current = state) {
            Ota.Checking -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Glass.accentB, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在检查 GitHub 上的新版本…", color = Glass.muted, fontSize = 14.sp)
            }
            Ota.Current -> Text("已是最新版本", color = Glass.ink, fontSize = 16.sp)
            is Ota.Available -> Body(current.info) { startDownload(current.info) }
            is Ota.Downloading -> Column {
                val percent = if (current.total > 0) (current.received * 100 / current.total).toInt() else 0
                Text("正在下载 ${current.info.versionName} · $percent%", color = Glass.ink, fontSize = 15.sp)
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(
                    { if (current.total > 0) current.received.toFloat() / current.total else null },
                    modifier = Modifier.fillMaxWidth(),
                    color = Glass.accentB,
                    trackColor = Glass.cardStrong,
                )
            }
            is Ota.Ready -> {
                Text("${current.info.versionName} 已下载，校验通过", color = Glass.green, fontSize = 15.sp)
                Spacer(Modifier.height(12.dp))
                Pill("安装", onClick = { install(current.file) })
            }
            is Ota.Failed -> Column {
                Text(current.reason, color = Glass.red, fontSize = 14.sp)
                Spacer(Modifier.height(8.dp))
                if (current.info != null) {
                    Pill("重试下载", onClick = { startDownload(current.info!!) })
                } else {
                    Pill("重试", onClick = { state = Ota.Checking })
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        Hairline()
        Spacer(Modifier.height(10.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("启动时自动检查更新", color = Glass.ink, fontSize = 14.sp)
                Hint("已登录时每 6 小时最多检查一次")
            }
            Toggle(prefs["ota_auto"].let { it != false }) {
                app.prefs().edit().putBoolean("ota_auto", it).apply()
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "更新清单：${Updater.manifestUrl}",
            color = Glass.faint, fontSize = 11.sp, lineHeight = 15.sp,
        )
        Box(Modifier.height(2.dp))
    }
}

@Composable
private fun Body(info: Updater.Info, onDownload: () -> Unit) {
    Text("发现新版本 ${info.versionName}（${info.versionCode}）", color = Glass.ink, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
    Spacer(Modifier.height(4.dp))
    Text(
        "${ChatRepository.bytes(info.size)} · ${info.publishedAt.take(10).replace('-', '.')}",
        color = Glass.muted, fontSize = 13.sp,
    )
    if (info.notes.isNotBlank()) {
        Spacer(Modifier.height(8.dp))
        Text(info.notes, color = Glass.muted, fontSize = 14.sp, lineHeight = 20.sp)
    }
    Spacer(Modifier.height(14.dp))
    Pill("下载更新", onClick = onDownload)
    Spacer(Modifier.height(6.dp))
    Text("安装包会先比对 SHA-256，再交给系统安装器。", color = Glass.faint, fontSize = 11.sp)
    if (!Updater.canInstall(LocalContext.current)) {
        Text("安装前需要允许 GlassX 安装未知应用，会在你点安装时询问。", color = Glass.amber, fontSize = 11.sp, lineHeight = 15.sp)
    }
    Box(Modifier.height(2.dp))
    Text("来源：${info.apkUrl}", color = Color(0x55FFFFFF), fontSize = 10.sp, maxLines = 2)
}
