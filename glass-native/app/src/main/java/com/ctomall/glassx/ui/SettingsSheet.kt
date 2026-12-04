package com.ctomall.glassx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.BuildConfig
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.Privacy

@Composable
fun SettingsSheet(app: GlassApp, onDismiss: () -> Unit, onOpen: (Sheet) -> Unit) {
    val prefs by app.prefsFlow().collectAsStateWithLifecycle(initialValue = emptyMap())
    val privacy by app.repo.privacy.collectAsStateWithLifecycle()
    val amoled by app.repo.amoled.collectAsStateWithLifecycle()
    var editAi by rememberSaveable { mutableStateOf(false) }
    var base by rememberSaveable { mutableStateOf<String?>(null) }
    var key by rememberSaveable { mutableStateOf<String?>(null) }
    var model by rememberSaveable { mutableStateOf<String?>(null) }

    fun save() {
        app.prefs().edit()
            .putString("ai_base", base ?: "")
            .putString("ai_key", key ?: "")
            .putString("ai_model", model ?: "")
            .apply()
        editAi = false
    }

    GlassSheet(onDismiss, title = "设置") {
        SectionLabel("隐私")
        SettingRow("幽灵模式", "对联系人显示为离线") { Toggle(privacy.ghost) { app.repo.setPrivacy(privacy.copy(ghost = it)) } }
        SettingRow("隐藏已读回执", "不发送已读，对方看不到蓝勾") { Toggle(privacy.hideTicks) { app.repo.setPrivacy(privacy.copy(hideTicks = it)) } }
        SettingRow("隐藏输入中", "对方看不到你正在输入") { Toggle(privacy.hideTyping) { app.repo.setPrivacy(privacy.copy(hideTyping = it)) } }

        Hairline()
        SectionLabel("外观")
        SettingRow("纯黑背景", "OLED 屏幕更省电") { Toggle(amoled) { app.repo.setAmoled(it) } }

        Hairline()
        SectionLabel("AI 助手")
        SettingRow("接口配置", "OpenAI 兼容接口，留空则用本地规则", onClick = { editAi = !editAi }) {}
        if (editAi) {
            Column(Modifier.padding(top = 4.dp)) {
                Field("接口地址", prefs["ai_base"] as? String ?: "", base ?: "", { base = it })
                Field("密钥", prefs["ai_key"] as? String ?: "", key ?: "", { key = it })
                Field("模型", prefs["ai_model"] as? String ?: "gpt-4o-mini", model ?: "", { model = it })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Hint("地址填到域名一级即可，例如 https://api.openai.com", Modifier.weight(1f))
                    Spacer(Modifier.width(12.dp))
                    Pill("保存", onClick = { save() })
                }
            }
        }

        Hairline()
        SectionLabel("更新")
        SettingRow("启动时自动检查", "已登录时每 6 小时最多一次") {
            Toggle(prefs["ota_auto"].let { it != false }) { app.prefs().edit().putBoolean("ota_auto", it).apply() }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("GlassX ${BuildConfig.VERSION_NAME}（${BuildConfig.VERSION_CODE}）", color = Glass.ink, fontSize = 14.sp)
                Hint("协议桥 ${com.glass.chat.WaNative.version()}")
            }
            Pill("检查更新", primary = false, onClick = { onOpen(Sheet.Update(null)) })
        }

        Hairline()
        SectionLabel("诊断")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Hint("协议桥的最近日志，排查连不上、收不到消息时用。", Modifier.weight(1f))
            Spacer(Modifier.width(12.dp))
            Pill("查看日志", primary = false, onClick = { onOpen(Sheet.Logs) })
        }
    }
}

@Composable
private fun SettingRow(title: String, hint: String, onClick: (() -> Unit)? = null, trailing: @Composable () -> Unit) {
    val row: @Composable androidx.compose.foundation.layout.RowScope.() -> Unit = {
        Column(Modifier.weight(1f).padding(end = 14.dp)) {
            Text(title, color = Glass.ink, fontSize = 15.sp)
            Text(hint, color = Glass.faint, fontSize = 12.sp, lineHeight = 16.sp)
        }
        trailing()
    }
    val modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp)
    if (onClick != null) {
        Row(modifier.clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically, content = row)
    } else {
        Row(modifier, verticalAlignment = Alignment.CenterVertically, content = row)
    }
}

@Composable
private fun Hint(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, color = Glass.faint, fontSize = 11.sp, lineHeight = 15.sp)
}

/** Editable field with a label above; keeps its own draft until saved. */
@Composable
private fun Field(label: String, stored: String, draft: String?, onChange: (String) -> Unit) {
    val value = draft ?: stored
    Column(Modifier.padding(vertical = 6.dp)) {
        Text(label, color = Glass.muted, fontSize = 12.sp)
        androidx.compose.foundation.text.BasicTextField(
            value = value,
            onValueChange = onChange,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            textStyle = androidx.compose.ui.text.TextStyle(color = Glass.ink, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Glass.accentB),
            singleLine = true,
            keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                autoCorrect = false,
                keyboardType = androidx.compose.ui.text.input.KeyboardType.Uri,
            ),
            decorationBox = { inner ->
                androidx.compose.foundation.layout.Box(
                    Modifier
                        .fillMaxWidth()
                        .background(Glass.card, RoundedCornerShape(Glass.rS))
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                ) { inner() }
            },
        )
    }
}
