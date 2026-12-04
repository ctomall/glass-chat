package com.ctomall.glassx.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.combinedClickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Info
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.Chat
import com.ctomall.glassx.data.ChatRepository
import com.ctomall.glassx.data.Message
import com.ctomall.glassx.media.MediaStore
import com.ctomall.glassx.media.VoiceRecorder
import java.util.Calendar
import kotlin.math.roundToInt

private val QuickEmoji = listOf("👍", "❤️", "😂", "😮", "😢", "🙏")

private fun dayKey(ts: Long): Int {
    val cal = Calendar.getInstance().apply { timeInMillis = ts }
    return cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
}

@Composable
fun ThreadScreen(
    app: GlassApp,
    jid: String,
    onBack: () -> Unit,
    onOpen: (Sheet) -> Unit,
    launchers: Launchers,
) {
    val repo = app.repo
    val msgs by remember(jid) { repo.thread(jid) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val chats by repo.chatList.collectAsStateWithLifecycle()
    val group by remember(jid) { repo.group(jid) }.collectAsStateWithLifecycle(initialValue = null)
    val up by repo.bridgeUp.collectAsStateWithLifecycle()
    val chat = chats.firstOrNull { it.jid == jid } ?: Chat(jid, null, 0, "", 0, 0, false, "")
    val isGroup = isGroup(jid)
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current

    var quote by remember(jid) { mutableStateOf<Message?>(null) }
    var menuFor by remember(jid) { mutableStateOf<String?>(null) }
    var detail by remember { mutableStateOf<Message?>(null) }
    val bounds = remember(jid) { mutableStateMapOf<String, Rect>() }
    val listState = rememberLazyListState()
    LaunchedEffect(jid) { repo.markSeen(jid); repo.loadGroup(jid) }
    LaunchedEffect(msgs.isEmpty()) { if (msgs.isNotEmpty()) listState.scrollToItem(0) }
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress && menuFor != null) menuFor = null }
    LaunchedEffect(up) { if (up) repo.markSeen(jid) }
    LaunchedEffect(msgs.size) { if (listState.firstVisibleItemIndex < 3) repo.markSeen(jid) }

    val reversed = remember(msgs) { msgs.asReversed() }
    val title = chat.name ?: msgs.firstOrNull { it.name != null }?.name ?: chat.number
    val members = group?.members.orEmpty()

    Column(Modifier.fillMaxSize().statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().height(56.dp), verticalAlignment = Alignment.CenterVertically) {
            IconBtn(Icons.AutoMirrored.Filled.ArrowBack, "返回", onClick = onBack)
            Box(Modifier.size(38.dp)) { if (chat.jid.isNotEmpty()) Avatar(chat, 38.dp) }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Trunc(title, size = 17)
                Text(
                    when {
                        !up -> "连接中断，正在重试…"
                        isGroup -> "${members.size} 位成员"
                        else -> "端到端加密"
                    },
                    color = if (up) Glass.muted else Glass.amber,
                    fontSize = 12.sp,
                )
            }
            Pill("AI", Modifier.padding(end = 6.dp), primary = false, onClick = { onOpen(Sheet.Ai(jid)) })
            if (isGroup) IconBtn(Icons.Default.Info, "群信息", onClick = { onOpen(Sheet.Group(jid)) })
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(
                state = listState,
                reverseLayout = true,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
            ) {
                itemsIndexed(reversed, key = { _, m -> m.id }) { index, m ->
                    val older = reversed.getOrNull(index + 1)
                    val dayChange = older == null || dayKey(older.ts) != dayKey(m.ts)
                    Bubble(
                        message = m,
                        mine = m.fromMe,
                        showSender = isGroup && !m.fromMe,
                        onBounds = { bounds[m.id] = it },
                        onDetail = { detail = m },
                        onMenu = { menuFor = m.id },
                        onReply = { quote = m },
                    )
                    if (dayChange) {
                        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp), contentAlignment = Alignment.Center) {
                            Text(
                                ChatRepository.formatDay(m.ts),
                                color = Glass.faint,
                                fontSize = 11.sp,
                                modifier = Modifier
                                    .clip(RoundedCornerShape(50))
                                    .background(Glass.card)
                                    .padding(horizontal = 10.dp, vertical = 3.dp),
                            )
                        }
                    }
                }
            }
            if (!up) {
                Text(
                    "连接中断，正在重试…",
                    color = Glass.amber,
                    fontSize = 12.sp,
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 6.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color(0xE6221E33))
                        .border(1.dp, Glass.hairline, RoundedCornerShape(50))
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                )
            }
            menuFor?.let { id ->
                val m = msgs.firstOrNull { it.id == id }
                val rect = bounds[id]
                if (m != null && rect != null) {
                    MessageMenu(
                        center = rect.center,
                        onClose = { menuFor = null },
                        onReact = { emoji ->
                            menuFor = null
                            repo.setReaction(jid, m, if (emoji.isEmpty()) "" else emoji)
                        },
                        onReply = { menuFor = null; quote = m },
                        onCopy = { menuFor = null; clipboard.setText(AnnotatedString(m.text)); repo.events.tryEmit("已复制") },
                        onForward = { menuFor = null; onOpen(Sheet.NewChat(m.text)) },
                        onDetail = { menuFor = null; detail = m },
                    )
                }
            }
        }

        Composer(
            app = app,
            jid = jid,
            isGroup = isGroup,
            members = members,
            quote = quote,
            onQuoteClear = { quote = null },
            onOpen = onOpen,
            launchers = launchers,
        )
    }

    detail?.let { m ->
        CenterCard(onDismiss = { detail = null }) {
            Text("消息详情", color = Glass.ink, fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(10.dp))
            Fact("发送者", if (m.fromMe) "我" else m.senderLabel)
            Fact("时间", ChatRepository.formatClock(m.ts))
            Fact("状态", if (m.fromMe) statusLabel(m.status) else "已接收")
            Fact("回应", m.reactions.joinToString(" ").ifEmpty { "无" })
            Fact("消息 ID", m.id)
            Spacer(Modifier.height(14.dp))
            Pill("关闭", primary = false, onClick = { detail = null }, modifier = Modifier.align(Alignment.CenterHorizontally))
        }
    }
}

private fun statusLabel(status: String): String = when (status) {
    "read", "played" -> "已读"
    "delivered" -> "已送达"
    "pending" -> "发送中"
    else -> "已发送"
}

@Composable
private fun Fact(label: String, value: String) {
    Text(label, color = Glass.faint, fontSize = 11.sp)
    Text(value, color = Glass.ink, fontSize = 14.sp, modifier = Modifier.padding(bottom = 8.dp))
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun Bubble(
    message: Message,
    mine: Boolean,
    showSender: Boolean,
    onBounds: (Rect) -> Unit,
    onDetail: () -> Unit,
    onMenu: () -> Unit,
    onReply: () -> Unit,
) {
    val radius = 20.dp
    val shape = RoundedCornerShape(
        topStart = radius, topEnd = radius,
        bottomStart = if (mine) radius else 6.dp,
        bottomEnd = if (mine) 6.dp else radius,
    )
    var shift by remember { mutableStateOf(0f) }
    val maxBubble = 300.dp
    Box(Modifier.fillMaxWidth()) {
        Column(
            Modifier
                .align(if (mine) Alignment.CenterEnd else Alignment.CenterStart)
                .widthIn(max = maxBubble)
                .padding(vertical = 3.dp)
                .onGloballyPositioned { onBounds(it.boundsInRoot()) }
                .offset { IntOffset(shift.roundToInt(), 0) },
        ) {
            Box(
                Modifier
                    .clip(shape)
                    .background(if (mine) Glass.accent else Glass.card)
                    .then(if (mine) Modifier else Modifier.border(1.dp, Glass.hairline, shape))
                    .combinedClickable(onClick = onDetail, onLongClick = onMenu)
                    .pointerInput(message.id) {
                        detectHorizontalDragGestures(
                            onDragEnd = {
                                if (kotlin.math.abs(shift) > 90f) onReply()
                                shift = 0f
                            },
                            onDragCancel = { shift = 0f },
                        ) { _, dx -> shift = (shift + dx / 3f).coerceIn(-40f, 40f) }
                    }
                    .padding(horizontal = 12.dp, vertical = 7.dp),
            ) {
                Column {
                    if (message.isImage) RemoteImage(message.mediaUrl!!)
                    if (message.text.isNotBlank()) {
                        Text(
                            message.text,
                            color = if (mine) Color.White else Glass.ink,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                        )
                    }
                    Row(Modifier.align(Alignment.End), verticalAlignment = Alignment.CenterVertically) {
                        if (mine) {
                            Ticks(message.status)
                            Spacer(Modifier.width(4.dp))
                        }
                        Text(ChatRepository.formatTime(message.ts), color = if (mine) Color(0xB3FFFFFF) else Glass.faint, fontSize = 10.sp)
                    }
                }
            }
            if (showSender) {
                Text(
                    message.senderLabel,
                    color = senderColor(message.from),
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(start = 10.dp, top = 3.dp),
                )
            }
            if (message.reactions.isNotEmpty()) {
                Spacer(Modifier.height(4.dp))
                Row(Modifier.padding(start = if (mine) 0.dp else 10.dp)) {
                    message.reactions.forEach { emoji ->
                        Text(
                            emoji,
                            fontSize = 13.sp,
                            modifier = Modifier
                                .clip(RoundedCornerShape(50))
                                .background(Glass.cardStrong)
                                .border(1.dp, Glass.hairline, RoundedCornerShape(50))
                                .clickable { onMenu() }
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RemoteImage(url: String) {
    var bitmap by remember(url) { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    LaunchedEffect(url) { bitmap = MediaStore.instance.image(url, 1100) }
    val bmp = bitmap
    if (bmp == null) {
        Box(
            Modifier.size(220.dp, 150.dp).clip(RoundedCornerShape(12.dp)).background(Glass.cardStrong),
            contentAlignment = Alignment.Center,
        ) {
            androidx.compose.material3.CircularProgressIndicator(Modifier.size(22.dp), color = Glass.accentB, strokeWidth = 2.dp)
        }
    } else {
        val ratio = (bmp.width.toFloat() / bmp.height).coerceIn(0.5f, 2f)
        androidx.compose.foundation.Image(
            bmp,
            "图片",
            Modifier.width(240.dp).aspectRatio(ratio).clip(RoundedCornerShape(12.dp)),
            contentScale = androidx.compose.ui.layout.ContentScale.FillWidth,
        )
    }
}

/** Floats centred on the selected bubble. */
@Composable
private fun MessageMenu(
    center: Offset,
    onClose: () -> Unit,
    onReact: (String) -> Unit,
    onReply: () -> Unit,
    onCopy: () -> Unit,
    onForward: () -> Unit,
    onDetail: () -> Unit,
) {
    val density = LocalDensity.current
    val config = LocalConfiguration.current
    val window = IntOffset((config.screenWidthDp * density.density).roundToInt(), (config.screenHeightDp * density.density).roundToInt())
    Popup(
        alignment = Alignment.Center,
        offset = IntOffset(center.x.roundToInt() - window.x / 2, center.y.roundToInt() - window.y / 2),
        onDismissRequest = onClose,
        properties = PopupProperties(focusable = true, dismissOnClickOutside = true, dismissOnBackPress = true),
    ) {
        GlassCard(Modifier.width(232.dp), radius = Glass.rM, fill = Color(0xF5252136)) {
            Row {
                QuickEmoji.forEach { emoji ->
                    Text(
                        emoji,
                        fontSize = 22.sp,
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable { onReact(emoji) }
                            .padding(horizontal = 6.dp, vertical = 4.dp),
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
            MenuLine("回复引用", onReply)
            MenuLine("复制", onCopy)
            MenuLine("转发", onForward)
            MenuLine("详情", onDetail)
        }
    }
}

@Composable
private fun MenuLine(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Glass.ink,
        fontSize = 15.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick).padding(horizontal = 8.dp, vertical = 8.dp),
    )
}
