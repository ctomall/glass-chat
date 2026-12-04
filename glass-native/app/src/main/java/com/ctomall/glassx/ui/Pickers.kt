package com.ctomall.glassx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.GroupInfo
import com.ctomall.glassx.data.GroupMember

private fun String.matches(query: String): Boolean =
    query.isBlank() || contains(query, ignoreCase = true)

/** Pick a chat: to open it, or to forward a message into it. */
@Composable
fun NewChatSheet(app: GlassApp, forwardText: String?, onDismiss: () -> Unit, onOpenThread: (String) -> Unit) {
    val chats by app.repo.chatList.collectAsStateWithLifecycle()
    var query by remember { mutableStateOf("") }
    val digits = query.filter { it.isDigit() }
    val direct = if (!forwardText.isNullOrEmpty()) null else "+${digits.removePrefix("0")}".takeIf { digits.length >= 6 }
    val shown = chats.filter { it.jid.matches(query) || it.label.contains(query, ignoreCase = true) }

    GlassSheet(onDismiss, title = if (forwardText == null) "新建聊天" else "转发到…") {
        Column(Modifier.height(6.dp))
        SearchField(query, { query = it }, "搜索或输入完整号码")
        if (direct != null) {
            Spacer(Modifier.height(10.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Trunc("和 $direct 开始聊天", Modifier.weight(1f), size = 15)
                Pill("打开", onClick = { onOpenThread("$digits@s.whatsapp.net") })
            }
        }
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            if (forwardText != null) {
                item {
                    Text("转发内容：$forwardText", color = Glass.faint, fontSize = 12.sp, maxLines = 2, modifier = Modifier.padding(bottom = 8.dp))
                }
            }
            items(shown, key = { it.jid }) { chat ->
                ChatRow(chat, onClick = {
                    if (forwardText != null) {
                        app.repo.sendText(chat.jid, forwardText)
                        app.repo.events.tryEmit("已转发给 ${chat.label}")
                    }
                    onOpenThread(chat.jid)
                })
            }
        }
    }
}

@Composable
fun GroupSheet(app: GlassApp, jid: String, onDismiss: () -> Unit) {
    val group by remember(jid) { app.repo.group(jid) }.collectAsStateWithLifecycle(initialValue = null)
    val up by app.repo.bridgeUp.collectAsStateWithLifecycle()
    LaunchedEffect(jid) { app.repo.loadGroup(jid) }
    val info: GroupInfo? = group
    GlassSheet(onDismiss, title = info?.subject ?: "群信息") {
        if (info == null) {
            if (!up) Text("桥没有响应，无法读取群信息", color = Glass.red, fontSize = 14.sp)
            else Text("正在读取群信息…", color = Glass.muted, fontSize = 14.sp)
            return@GlassSheet
        }
        if (info.description.isNotBlank()) {
            Text(info.description, color = Glass.muted, fontSize = 14.sp)
            Spacer(Modifier.height(4.dp))
        }
        SectionLabel("${info.members.size} 位成员")
        Spacer(Modifier.height(6.dp))
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            items(info.members, key = { it.jid }) { member -> MemberRow(member) }
        }
    }
}

@Composable
private fun MemberRow(member: GroupMember) {
    Row(
        Modifier.fillMaxWidth().height(48.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val dot = senderColor(member.jid)
        androidx.compose.foundation.layout.Box(
            Modifier.size(10.dp).background(dot, CircleShape),
        )
        Spacer(Modifier.width(12.dp))
        Trunc(member.label, Modifier.weight(1f), size = 15)
        if (member.admin) {
            Text("管理员", color = Glass.accentB, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
fun LogsSheet(app: GlassApp, onDismiss: () -> Unit) {
    var lines by remember { mutableStateOf<List<String>?>(null) }
    LaunchedEffect(Unit) { lines = runCatching { app.repo.logs() }.getOrElse { listOf("读取失败：${it.message}") } }
    GlassSheet(onDismiss, title = "诊断") {
        Text("来自协议桥的最近 80 行日志", color = Glass.faint, fontSize = 12.sp)
        Spacer(Modifier.height(8.dp))
        LazyColumn(
            Modifier.fillMaxWidth().weight(1f, fill = false),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            items(lines.orEmpty().asReversed()) { line ->
                Text(
                    line,
                    color = when {
                        line.contains("ERROR") || line.contains("failed") -> Glass.red
                        line.contains("WARN") -> Glass.amber
                        else -> Color(0xFFB8C4DA)
                    },
                    fontSize = 11.sp,
                    lineHeight = 15.sp,
                    fontFamily = FontFamily.Monospace,
                    modifier = Modifier.padding(vertical = 2.dp),
                )
            }
        }
    }
}
