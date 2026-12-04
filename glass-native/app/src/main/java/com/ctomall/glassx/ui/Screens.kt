package com.ctomall.glassx.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Create
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.rotate
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.BuildConfig
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.Chat
import com.ctomall.glassx.data.ChatRepository
import com.ctomall.glassx.data.Session
import kotlinx.coroutines.delay

/** Shown until the bridge reports a linked session: QR code plus connection facts. */
@Composable
fun PairingScreen(app: GlassApp, onOpen: (Sheet) -> Unit) {
    val repo = app.repo
    val session by repo.session.collectAsStateWithLifecycle()
    val up by repo.bridgeUp.collectAsStateWithLifecycle()
    var qr by remember { mutableStateOf<ByteArray?>(null) }
    var diagnostics by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(up) {
        while (true) {
            if (up && session?.hasQr == true) qr = repo.qrPng() ?: qr
            delay(4_000)
        }
    }
    LaunchedEffect(diagnostics) { if (diagnostics) logs = runCatching { repo.logs() }.getOrElse { listOf("读取失败：${it.message}") } }
    val bitmap = remember(qr) { qr?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() } }

    Column(
        Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState()).padding(horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Spacer(Modifier.height(48.dp))
        Box(
            Modifier.size(72.dp).clip(RoundedCornerShape(22.dp)).background(Glass.accent),
            contentAlignment = Alignment.Center,
        ) {
            Text("G", color = Color.White, fontSize = 34.sp, fontWeight = FontWeight.Black)
        }
        Spacer(Modifier.height(18.dp))
        Text("GlassX", color = Glass.ink, fontSize = 34.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(6.dp))
        Text("用 WhatsApp 扫码，把这个设备关联上", color = Glass.muted, fontSize = 14.sp)

        Spacer(Modifier.height(28.dp))
        val current = session
        when {
            bitmap != null && current?.hasQr == true -> GlassCard(Modifier.padding(horizontal = 8.dp), radius = Glass.rL) {
                Box(Modifier.size(236.dp).clip(RoundedCornerShape(18.dp)).background(Color.White), contentAlignment = Alignment.Center) {
                    Image(bitmap, "WhatsApp 登录二维码", Modifier.fillMaxSize().padding(16.dp))
                }
                Spacer(Modifier.height(14.dp))
                Text("打开 WhatsApp → 设置 → 已关联的设备 → 关联设备", color = Glass.muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
            !up -> GlassCard(Modifier.fillMaxWidth(), radius = Glass.rL) {
                Text("协议桥没有响应", color = Glass.red, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(com.glass.chat.WaNative.version(), color = Glass.muted, fontSize = 13.sp, lineHeight = 19.sp)
                Spacer(Modifier.height(6.dp))
                Text("协议桥启动需要几秒钟；如果一直停在这里，展开下面的诊断看日志。", color = Glass.faint, fontSize = 12.sp, lineHeight = 17.sp)
            }
            current?.failed == true -> GlassCard(Modifier.fillMaxWidth(), radius = Glass.rL) {
                Text("连接失败", color = Glass.red, fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                Spacer(Modifier.height(6.dp))
                Text(current.status, color = Glass.muted, fontSize = 13.sp, lineHeight = 19.sp)
                Spacer(Modifier.height(6.dp))
                Text("检查网络能否访问 web.whatsapp.com，必要时换代理后重开应用。", color = Glass.faint, fontSize = 12.sp, lineHeight = 17.sp)
            }
            else -> GlassCard(Modifier.fillMaxWidth(), radius = Glass.rL) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = Glass.accentB, strokeWidth = 2.5.dp)
                    Spacer(Modifier.width(14.dp))
                    Text(
                        if (current?.hasQr == true) "正在取二维码…" else "正在连接 WhatsApp…",
                        color = Glass.ink, fontSize = 16.sp,
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text("网络探测：${current?.net.orEmpty()}", color = Glass.muted, fontSize = 13.sp)
            }
        }

        Spacer(Modifier.height(18.dp))
        GlassCard(Modifier.fillMaxWidth(), radius = Glass.rM) {
            Fact("本地存储", ChatRepository.bytes(current?.storeBytes ?: 0))
            Fact("协议桥", com.glass.chat.WaNative.version())
            Fact("应用版本", "GlassX ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）")
        }

        Spacer(Modifier.height(12.dp))
        Fold("诊断", diagnostics, { diagnostics = !diagnostics }) {
            if (logs == null) {
                Text("正在读取日志…", color = Glass.muted, fontSize = 12.sp)
            } else {
                logs.orEmpty().takeLast(30).forEach { line ->
                    Text(line, color = Glass.faint, fontSize = 10.5.sp, lineHeight = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        Spacer(Modifier.height(12.dp))
        Fold("关于与更新", false, { onOpen(Sheet.Update(null)) }) {}
        Spacer(Modifier.height(40.dp))
    }
}

@Composable
private fun Fact(label: String, value: String) {
    Row(Modifier.padding(vertical = 3.dp)) {
        Text(label, color = Glass.muted, fontSize = 13.sp, modifier = Modifier.width(84.dp))
        Text(value, color = Glass.ink, fontSize = 13.sp, modifier = Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A row that expands in place, or opens a panel when `onOpen` is given. */
@Composable
private fun Fold(title: String, open: Boolean, onToggle: () -> Unit, onOpen: (() -> Unit)? = null, content: @Composable () -> Unit) {
    GlassCard(Modifier.fillMaxWidth(), radius = Glass.rM, onClick = onToggle) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, color = Glass.ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = Glass.muted, modifier = Modifier.size(18.dp).rotate(if (open) 90f else 0f))
        }
        if (open) {
            Spacer(Modifier.height(8.dp))
            content()
        }
    }
}

@Composable
fun ChatsScreen(app: GlassApp, onOpenThread: (String) -> Unit, onOpen: (Sheet) -> Unit) {
    val chats by app.repo.chatList.collectAsStateWithLifecycle()
    val up by app.repo.bridgeUp.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val shown = chats.filter { query.isBlank() || it.label.contains(query, true) || it.number.contains(query) }

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 8.dp, top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("聊天", color = Glass.ink, fontSize = 28.sp, fontWeight = FontWeight.Bold)
                Text(
                    if (!up) "连接中断，正在重试…" else "${chats.size} 个会话 · 已连接",
                    color = if (up) Glass.muted else Glass.amber,
                    fontSize = 12.sp,
                )
            }
            IconBtn(Icons.Default.Create, "新建聊天", onClick = { onOpen(Sheet.NewChat()) })
            IconBtn(Icons.Default.Settings, "设置", onClick = { onOpen(Sheet.Settings) })
        }
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            SearchField(query, { query = it }, "搜索聊天")
        }
        if (shown.isEmpty()) {
            EmptyHint(
                if (chats.isEmpty()) "还没有会话" else "没有匹配的聊天",
                if (chats.isEmpty()) "登录后会自动同步历史，稍等一会儿" else null,
            )
        }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = androidx.compose.foundation.layout.PaddingValues(bottom = 12.dp)) {
            items(shown, key = { it.jid }) { chat -> LastRow(chat, onClick = { onOpenThread(chat.jid) }) }
        }
    }
}

/** List row with time, last message, ticks and unread count. */
@Composable
private fun LastRow(chat: Chat, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(chat, 52.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Trunc(chat.label, Modifier.weight(1f, fill = false), size = 16, color = Glass.ink)
                Spacer(Modifier.weight(1f))
                Text(
                    if (chat.lastAt == 0L) "" else ChatRepository.formatTime(chat.lastAt),
                    color = Glass.faint,
                    fontSize = 11.sp,
                )
            }
            Spacer(Modifier.height(3.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Trunc(
                    if (chat.lastText.isEmpty()) {
                        if (chat.isGroup) "群聊" else "点击开始聊天"
                    } else if (chat.lastFromMe) {
                        "我：${chat.lastText}"
                    } else {
                        chat.lastText
                    },
                    Modifier.weight(1f),
                    size = 13,
                    color = Glass.muted,
                )
                Spacer(Modifier.width(8.dp))
                if (chat.unread > 0) {
                    Badge(chat.unread)
                } else if (chat.lastFromMe) {
                    Ticks(chat.lastStatus)
                }
            }
        }
    }
}
