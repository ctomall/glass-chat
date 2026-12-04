package com.ctomall.glassx.ui

import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.ManagedActivityResultLauncher
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.BridgeApi
import com.ctomall.glassx.data.GroupMember
import com.ctomall.glassx.data.Message
import com.ctomall.glassx.media.VoiceRecorder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Activity-result hooks owned by MainActivity; the composer only triggers them. */
class Launchers(
    val pick: (String) -> Unit,
    val requestRecordPermission: () -> Unit,
) {
    lateinit var hasPermission: (String) -> Boolean
    /** Chat that the next picked attachment belongs to. */
    lateinit var setChat: (String) -> Unit
}

private val MentionTail = Regex("@([^\\s@]{1,20})$")

@Composable
fun Composer(
    app: GlassApp,
    jid: String,
    isGroup: Boolean,
    members: List<GroupMember>,
    quote: Message?,
    onQuoteClear: () -> Unit,
    launchers: Launchers,
) {
    val repo = app.repo
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    var text by rememberSaveable(jid) { mutableStateOf("") }
    var attachMenu by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf(false) }
    var secs by remember { mutableIntStateOf(0) }
    var lastTyping by remember { mutableLongStateOf(0L) }
    val recorder = remember { VoiceRecorder(context) }
    val busy by app.busy.collectAsStateWithLifecycle()
    LaunchedEffect(recording) {
        while (recording) {
            delay(1_000)
            secs++
        }
    }

    val mention = MentionTail.find(text)?.groupValues?.get(1)
    val suggestions = if (isGroup && mention != null) {
        members.filter { it.label != mention && it.label.contains(mention, ignoreCase = true) }.distinctBy { it.label }.take(4)
    } else {
        emptyList()
    }

    fun send() {
        val body = text.trim()
        if (body.isEmpty()) return
        text = ""
        val quoted = quote
        onQuoteClear()
        if (quoted != null) repo.sendQuote(jid, body, quoted) else repo.sendText(jid, body)
    }

    Column(Modifier.fillMaxWidth()) {
        busy?.let { label ->
            Text(
                label,
                color = Glass.muted,
                fontSize = 12.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(vertical = 4.dp),
            )
        }
        AnimatedVisibility(visible = suggestions.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                suggestions.forEach { member ->
                    Pill(
                        "@${member.label}",
                        primary = false,
                        onClick = {
                            text = text.removeSuffix("@$mention") + "@${member.label} "
                        },
                    )
                }
            }
        }
        AnimatedVisibility(visible = quote != null) {
            quote?.let { QuoteBar(it, onQuoteClear) }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.Bottom,
        ) {
            GlassCard(Modifier.weight(1f), radius = 26.dp) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconBtn(Icons.Default.Add, "附件", onClick = { attachMenu = true })
                    BasicTextField(
                        value = text,
                        onValueChange = {
                            text = it
                            val now = System.currentTimeMillis()
                            if (now - lastTyping > 2_500) {
                                lastTyping = now
                                repo.sendTyping(jid)
                            }
                        },
                        modifier = Modifier.weight(1f),
                        textStyle = TextStyle(color = Glass.ink, fontSize = 16.sp),
                        cursorBrush = SolidColor(Glass.accentB),
                        maxLines = 5,
                        keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Send, keyboardType = KeyboardType.Text),
                        keyboardActions = KeyboardActions(onSend = { send() }),
                        decorationBox = { inner ->
                            Box(Modifier.padding(vertical = 10.dp)) {
                                if (text.isEmpty()) Text("输入消息…", color = Glass.faint, fontSize = 16.sp)
                                inner()
                            }
                        },
                    )
                }
            }
            Spacer(Modifier.width(8.dp))
            Box {
                if (text.isNotEmpty()) {
                    RoundButton(Glass.accent, "发送") { send() }
                } else {
                    val allowed = { launchers.hasPermission(android.Manifest.permission.RECORD_AUDIO) }
                    Box(
                        Modifier
                            .size(50.dp)
                            .clip(CircleShape)
                            .background(if (recording) Glass.red else Glass.accent)
                            .pointerInput(jid) {
                                detectTapGestures(
                                    onPress = {
                                        if (recording) return@detectTapGestures
                                        if (!VoiceRecorder.supported()) {
                                            repo.events.tryEmit("系统版本太低，不支持录音")
                                            return@detectTapGestures
                                        }
                                        if (!allowed()) {
                                            launchers.requestRecordPermission()
                                            return@detectTapGestures
                                        }
                                        if (recorder.start() != "ok") {
                                            repo.events.tryEmit("录音启动失败，请重试")
                                            return@detectTapGestures
                                        }
                                        recording = true
                                        secs = 0
                                        val released = tryAwaitRelease()
                                        val result = if (!released) {
                                            recorder.cancel()
                                            "cancelled"
                                        } else {
                                            withContext(Dispatchers.IO) {
                                                if (recorder.elapsedSeconds < 1) {
                                                    recorder.cancel()
                                                    "too-short"
                                                } else {
                                                    recorder.stopAndSend(jid, BridgeApi())
                                                }
                                            }
                                        }
                                        recording = false
                                        repo.events.tryEmit(
                                            when {
                                                result == "cancelled" -> "已取消录音"
                                                result == "too-short" -> "太短了，按住多说一会儿"
                                                result.startsWith("sent:") -> "语音已发送，${result.substringAfter(':')} 秒"
                                                else -> "语音发送失败：$result"
                                            },
                                        )
                                        repo.refresh()
                                    },
                                )
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        if (recording) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(GlassIcons.Mic, null, tint = Color.White, modifier = Modifier.size(16.dp))
                                Text(VoiceRecorder.label(secs), color = Color.White, fontSize = 10.sp, fontWeight = FontWeight.Bold)
                            }
                        } else {
                            Icon(GlassIcons.Mic, "按住说话", tint = Color.White, modifier = Modifier.size(24.dp))
                        }
                    }
                }
                if (attachMenu) {
                    Popup(
                        alignment = Alignment.BottomEnd,
                        offset = IntOffset(-30, -320),
                        onDismissRequest = { attachMenu = false },
                        properties = PopupProperties(focusable = true),
                    ) {
                        GlassCard(Modifier.width(170.dp), radius = Glass.rM, fill = Color(0xF5252136)) {
                            AttachLine("图片") { launchers.setChat(jid); launchers.pick("image/*") }
                            AttachLine("视频") { launchers.setChat(jid); launchers.pick("video/*") }
                            AttachLine("文件") { launchers.setChat(jid); launchers.pick("*/*") }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun AttachLine(label: String, onClick: () -> Unit) {
    Text(
        label,
        color = Glass.ink,
        fontSize = 15.sp,
        modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable { onClick() }.padding(horizontal = 8.dp, vertical = 9.dp),
    )
}

@Composable
private fun RoundButton(brush: androidx.compose.ui.graphics.Brush, label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(50.dp).clip(CircleShape).background(brush).clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(Icons.AutoMirrored.Filled.Send, label, tint = Color.White, modifier = Modifier.size(22.dp))
    }
}

@Composable
private fun QuoteBar(quoted: Message, onClear: () -> Unit) {
    val shape = RoundedCornerShape(Glass.rS)
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(shape).background(Glass.card).border(1.dp, Glass.hairline, shape).padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(3.dp).height(34.dp).background(Glass.accentB, CircleShape))
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text("回复 ${if (quoted.fromMe) "自己" else quoted.senderLabel}", color = Glass.accentB, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
            Trunc(quoted.text.ifEmpty { "附件" }, size = 12, color = Glass.muted)
        }
        IconBtn(Icons.Default.Clear, "取消引用", onClick = onClear)
    }
}

/** Mic glyph kept as a hand-written vector: the core icon set has none. */
object GlassIcons {
    val Mic: ImageVector = ImageVector.Builder(
        name = "Mic",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f,
        autoMirror = false,
    ).apply {
        path(
            fill = true,
            pathData = androidx.compose.ui.graphics.vector.addPathNodes(
                "M12,14c1.66,0 2.99,-1.34 2.99,-3L15,5c0,-1.66 -1.34,-3 -3,-3S9,3.34 9,5v6c0,1.66 1.34,3 3,3z " +
                    "M17.3,11c0,3 -2.54,5.1 -5.3,5.1S6.7,14 6.7,11H5c0,3.41 2.72,6.23 6,6.72V21h2v-3.28c3.28,-0.48 6,-3.3 6,-6.72h-1.7z",
            ),
        )
    }.build()
}
