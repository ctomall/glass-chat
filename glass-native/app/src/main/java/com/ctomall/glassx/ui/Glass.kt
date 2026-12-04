package com.ctomall.glassx.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.ctomall.glassx.data.Chat
import kotlin.math.roundToInt

/** Design tokens shared by every screen (same palette as the web client). */
object Glass {
    val bg = Color(0xFF08080E)
    val ink = Color(0xFFF5F5FA)
    val muted = Color(0x8FF5F5FA)
    val faint = Color(0x66F5F5FA)
    val hairline = Color(0x1AFFFFFF)
    val card = Color(0x0FFFFFFF)
    val cardStrong = Color(0x1FFFFFFF)
    val accentA = Color(0xFF7C5CFF)
    val accentB = Color(0xFFC86BFF)
    val amber = Color(0xFFF5B855)
    val green = Color(0xFF57D98B)
    val red = Color(0xFFFF6B6B)
    val blue = Color(0xFF7CC4FF)
    val sheetTop = Color(0xFF2A2540)
    val sheetBottom = Color(0xFF15121F)

    val rL = 28.dp
    val rM = 20.dp
    val rS = 14.dp

    val accent: Brush = Brush.linearGradient(listOf(accentA, accentB))
    val move = CubicBezierEasing(0.3f, 0f, 0f, 1f)
}

private val Dark: ColorScheme = darkColorScheme(
    primary = Glass.accentA,
    onPrimary = Color.White,
    background = Glass.bg,
    onBackground = Glass.ink,
    surface = Color(0xFF16141F),
    onSurface = Glass.ink,
    surfaceVariant = Glass.cardStrong,
    onSurfaceVariant = Glass.muted,
    error = Glass.red,
)

private val Types = Typography(
    // System sans everywhere; sizes are set per composable.
    defaultFontFamily = FontFamily.SansSerif,
)

@Composable
fun GlassTheme(content: @Composable () -> Unit) {
    // Glass is a dark-only design: the palette stays fixed in system light mode.
    MaterialTheme(colorScheme = Dark, typography = Types, content = content)
}

/** Dark base with two soft accent glows; glass cards sit on top of it. */
@Composable
fun GlassBackdrop(amoled: Boolean, modifier: Modifier = Modifier) {
    Box(modifier.fillMaxSize().background(if (amoled) Color.Black else Glass.bg)) {
        Box(
            Modifier
                .fillMaxWidth(0.9f)
                .fillMaxHeight(0.5f)
                .offset(x = (-90).dp, y = (-170).dp)
                .background(
                    Brush.radialGradient(
                        listOf(Glass.accentA.copy(alpha = if (amoled) 0.16f else 0.22f), Color.Transparent),
                    ),
                    CircleShape,
                ),
        )
        Box(
            Modifier
                .size(560.dp)
                .align(Alignment.BottomEnd)
                .offset(x = 150.dp, y = 150.dp)
                .background(
                    Brush.radialGradient(
                        listOf(Glass.accentB.copy(alpha = if (amoled) 0.08f else 0.13f), Color.Transparent),
                    ),
                    CircleShape,
                ),
        )
    }
}

/** Translucent rounded surface with a hairline. Optional gradient fill and click. */
@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    radius: Dp = Glass.rM,
    accent: Boolean = false,
    fill: Color = Glass.card,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(radius)
    val base: Brush = if (accent) {
        Glass.accent
    } else {
        Brush.verticalGradient(listOf(fill, fill.copy(alpha = fill.alpha * 0.55f)))
    }
    Column(
        modifier
            .then(if (onClick != null) Modifier.clip(shape).clickable(onClick = onClick) else Modifier)
            .background(base, shape)
            .border(1.dp, if (accent) Color.White.copy(alpha = 0.22f) else Glass.hairline, shape)
            .padding(16.dp),
        content = content,
    )
}

/** Rounded accent pill. */
@Composable
fun Pill(
    text: String,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    tint: Color = Glass.accentA,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(50)
    val alpha = if (enabled) 1f else 0.4f
    Box(
        modifier
            .clip(shape)
            .background(if (primary) tint else Glass.cardStrong, shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 18.dp, vertical = 11.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = if (primary) Color.White.copy(alpha = alpha) else Glass.ink.copy(alpha = alpha), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
fun Toggle(checked: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    val knob by androidx.compose.animation.core.animateDpAsState(if (checked) 21.dp else 3.dp, label = "toggle")
    Box(
        Modifier
            .size(46.dp, 27.dp)
            .clip(RoundedCornerShape(50))
            .background(if (checked) Glass.accentA else Glass.cardStrong, RoundedCornerShape(50))
            .border(1.dp, Glass.hairline, RoundedCornerShape(50))
            .clickable(enabled = enabled, indication = null) { onChange(!checked) },
    ) {
        Box(
            Modifier
                .offset(x = knob, y = 3.dp)
                .size(21.dp)
                .background(Color.White, CircleShape),
        )
    }
}

/** Initial-on-gradient avatar; colour derives from the jid so it is stable. */
private val AvatarTints = listOf(
    Color(0xFFFF9F6E), Color(0xFF6EE7F0), Color(0xFFFFC46B), Color(0xFF9DFF8F),
    Color(0xFFFF8FB1), Color(0xFF8FB8FF), Color(0xFFD59BFF), Color(0xFF7CF5C8),
)

fun senderColor(seed: String): Color = AvatarTints[(seed.hashCode() and Int.MAX_VALUE) % AvatarTints.size]

@Composable
fun Avatar(chat: Chat, size: Dp = 52.dp) {
    val tint = senderColor(chat.jid)
    Box(
        Modifier
            .size(size)
            .clip(CircleShape)
            .background(Brush.linearGradient(listOf(tint.copy(alpha = 0.85f), Glass.accentA.copy(alpha = 0.7f)))),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            chat.label.take(1).uppercase(),
            color = Color.White,
            fontSize = size.value * 0.4f.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

/** Unread counter on the accent gradient. */
@Composable
fun Badge(count: Int) {
    Box(
        Modifier
            .background(Glass.accent, RoundedCornerShape(50))
            .padding(horizontal = 8.dp, vertical = 3.dp),
    ) {
        Text(if (count > 99) "99+" else "$count", color = Color.White, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    }
}

/** One grey check (pending), one bright check (delivered), two blue (read/played). */
@Composable
fun Ticks(status: String) {
    val (color, double) = when (status) {
        "read", "played" -> Color(0xFF53BDEB) to true
        "delivered" -> Glass.ink.copy(alpha = 0.72f) to false
        else -> Glass.faint to false
    }
    Canvas(Modifier.size(18.dp, 10.dp)) {
        val u = size.width / 18f
        fun check(x: Float) {
            drawLine(color, Offset(x, 5f * u), Offset((x + 3.2f), 8.5f * u), 1.6f * u, StrokeCap.Round)
            drawLine(color, Offset((x + 3.2f), 8.5f * u), Offset((x + 9.5f), 1.5f * u), 1.6f * u, StrokeCap.Round)
        }
        if (double) check(7f * u)
        check(1f * u)
    }
}

@Composable
fun IconBtn(icon: ImageVector, label: String, tint: Color = Glass.ink, onClick: () -> Unit) {
    IconButton(onClick = onClick) {
        Icon(icon, label, tint = tint)
    }
}

@Composable
fun SectionLabel(text: String) {
    Text(text, color = Glass.faint, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
}

/** Bottom panel: scrim, slide-in, drag on the header to close, back to dismiss. */
@Composable
fun GlassSheet(onDismiss: () -> Unit, title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    val scrim = remember { Animatable(0f) }
    val slide = remember { Animatable(1f) }
    var drag by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) { scrim.animateTo(1f, tween(240)) }
    LaunchedEffect(Unit) { slide.animateTo(0f, tween(380, easing = Glass.move)) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val slidePx = with(density) { 420.dp.toPx() }
    val threshold = with(density) { 150.dp.toPx() }
    val top = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)

    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.56f * scrim.value))
                .pointerInput(Unit) { detectTapGestures { onDismiss() } },
        )
        Column(
            Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .offset { IntOffset(0, (slide.value * slidePx + drag).roundToInt().coerceAtLeast(0)) }
                .clip(top)
                .background(Brush.verticalGradient(listOf(Glass.sheetTop, Glass.sheetBottom)), top)
                .border(1.dp, Glass.hairline, top)
                .pointerInput(Unit) {
                    detectVerticalDragGestures(
                        onVerticalDrag = { _, dy -> drag = (drag + dy).coerceAtLeast(0f) },
                        onDragEnd = { if (drag > threshold) onDismiss() else drag = 0f },
                        onDragCancel = { drag = 0f },
                    )
                }
                .windowInsetsPadding(WindowInsets.navigationBars)
                .windowInsetsPadding(WindowInsets.ime)
                .padding(horizontal = 20.dp),
        ) {
            Box(Modifier.padding(top = 10.dp, bottom = 8.dp).align(Alignment.CenterHorizontally)) {
                Box(Modifier.size(38.dp, 5.dp).background(Glass.faint, RoundedCornerShape(50)))
            }
            if (title != null) {
                Text(title, color = Glass.ink, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(bottom = 6.dp))
            }
            content()
            Spacer(Modifier.height(12.dp))
        }
    }
}

/** Centre card for short facts (message details, update prompt). */
@Composable
fun CenterCard(onDismiss: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    BackHandler(onBack = onDismiss)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = 0.5f))
                .pointerInput(Unit) { detectTapGestures(onTap = { onDismiss() }) },
        )
        GlassCard(Modifier.padding(horizontal = 28.dp), radius = Glass.rL, fill = Color(0xE6221E33)) {
            content()
        }
    }
}

@Composable
fun Hint(text: String) {
    Text(text, color = Glass.muted, fontSize = 12.sp, lineHeight = 16.sp)
}

@Composable
fun Hairline() {
    Spacer(Modifier.fillMaxWidth().height(1.dp).background(Glass.hairline))
}

@Composable
fun Trunc(text: String, modifier: Modifier = Modifier, color: Color = Glass.ink, size: Int = 15) {
    Text(text, modifier, color = color, fontSize = size.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@Composable
fun EmptyHint(text: String, sub: String? = null) {
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 40.dp, vertical = 28.dp).height(160.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(text, color = Glass.muted, fontSize = 15.sp)
        if (sub != null) Text(sub, color = Glass.faint, fontSize = 12.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
