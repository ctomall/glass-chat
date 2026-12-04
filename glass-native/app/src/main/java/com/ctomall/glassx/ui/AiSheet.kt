package com.ctomall.glassx.ui

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.ai.Assistant
import kotlinx.coroutines.launch

private enum class AiMode(val label: String) { Summary("总结对话"), Replies("回复建议"), Translate("翻译") }

@Composable
fun AiSheet(app: GlassApp, jid: String, onDismiss: () -> Unit) {
    val prefs by app.prefsFlow().collectAsStateWithLifecycle(initialValue = emptyMap())
    val messages by remember(jid) { app.repo.thread(jid) }.collectAsStateWithLifecycle(initialValue = emptyList())
    val assistant = remember(prefs["ai_base"], prefs["ai_key"], prefs["ai_model"]) { Assistant(prefs) }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf<AiMode?>(null) }
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<List<String>>(emptyList()) }
    var error by remember { mutableStateOf<String?>(null) }

    fun run(target: AiMode) {
        mode = target
        busy = true
        error = null
        scope.launch {
            result = try {
                when (target) {
                    AiMode.Summary -> listOf(assistant.summarize(messages))
                    AiMode.Replies -> assistant.replies(messages)
                    AiMode.Translate -> {
                        val source = messages.lastOrNull { it.text.isNotBlank() }?.text ?: ""
                        listOf(assistant.translate(source))
                    }
                }
            } catch (e: Exception) {
                error = e.message ?: "调用失败"
                emptyList()
            }
            busy = false
        }
    }

    GlassSheet(onDismiss, title = "AI 助手") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${messages.size} 条消息", color = Glass.muted, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Pill(assistant.engine, primary = false, onClick = {})
        }
        Spacer(Modifier.height(12.dp))
        Row {
            AiMode.entries.forEach { target ->
                Pill(
                    target.label,
                    Modifier.padding(end = 8.dp),
                    primary = mode == target,
                    onClick = { if (!busy) run(target) },
                )
            }
        }
        Spacer(Modifier.height(14.dp))
        when {
            busy -> Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(Modifier.width(18.dp).height(18.dp), color = Glass.accentB, strokeWidth = 2.dp)
                Spacer(Modifier.width(12.dp))
                Text("正在生成…", color = Glass.muted, fontSize = 14.sp)
            }
            error != null -> Text(error!!, color = Glass.red, fontSize = 14.sp)
            mode == null -> Hint("点上面的动作开始。没配置接口时，总结和回复建议用本地规则；翻译需要接口。")
            else -> Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                val last = messages.lastOrNull { it.text.isNotBlank() }
                if (mode == AiMode.Translate && last != null) {
                    Text("原文：${last.text}", color = Glass.faint, fontSize = 12.sp)
                    Spacer(Modifier.height(6.dp))
                }
                if (mode == AiMode.Replies) {
                    result.forEachIndexed { index, reply ->
                        Pill(
                            reply,
                            Modifier.fillMaxWidth().padding(vertical = 5.dp),
                            primary = index == 0,
                            enabled = true,
                            onClick = { app.repo.sendText(jid, reply); onDismiss() },
                        )
                    }
                } else {
                    result.forEach { line ->
                        Text(line, color = Glass.ink, fontSize = 15.sp, fontWeight = FontWeight.Normal, lineHeight = 22.sp)
                    }
                }
            }
        }
    }
}
