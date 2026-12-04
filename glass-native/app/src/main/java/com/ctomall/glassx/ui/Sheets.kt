package com.ctomall.glassx.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ctomall.glassx.GlassApp
import com.ctomall.glassx.data.Chat
import com.ctomall.glassx.update.Updater

/** Anything drawn as a panel on top of the current screen. */
sealed interface Sheet {
    data object Settings : Sheet
    data class NewChat(val forwardText: String? = null) : Sheet
    data class Group(val jid: String) : Sheet
    data class Ai(val jid: String) : Sheet
    data object Logs : Sheet
    data class Update(val info: Updater.Info?) : Sheet
}

fun isGroup(jid: String): Boolean = jid.endsWith("@g.us")

/** One row in a chat picker (new chat, forward, mentions). */
@Composable
fun ChatRow(chat: Chat, onClick: () -> Unit, subtitle: String? = null) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Glass.rS))
            .clickable(onClick = onClick)
            .padding(horizontal = 6.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Avatar(chat, 46.dp)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Trunc(chat.label, size = 16, color = Glass.ink)
            Trunc(subtitle ?: chat.number, size = 12, color = Glass.muted)
        }
        if (chat.unread > 0) Badge(chat.unread)
    }
}

@Composable
fun SearchField(query: String, onChange: (String) -> Unit, hint: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(Glass.rS))
            .background(Glass.card)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        androidx.compose.material3.Icon(
            androidx.compose.material.icons.Icons.Default.Search, null, tint = Glass.faint, modifier = Modifier.size(18.dp),
        )
        Spacer(Modifier.width(8.dp))
        androidx.compose.foundation.text.BasicTextField(
            value = query,
            onValueChange = onChange,
            modifier = Modifier.weight(1f),
            textStyle = androidx.compose.ui.text.TextStyle(color = Glass.ink, fontSize = 15.sp),
            cursorBrush = androidx.compose.ui.graphics.SolidColor(Glass.accentB),
            singleLine = true,
            decorationBox = { inner ->
                androidx.compose.foundation.layout.Box {
                    if (query.isEmpty()) Text(hint, color = Glass.faint, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    inner()
                }
            },
        )
    }
}
