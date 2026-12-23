package com.essam.holdfast.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.essam.holdfast.R

val CardShape = RoundedCornerShape(20.dp)

/** Page frame: a title bar that never hides, and content that stays readable on a wide screen. */
@Composable
fun Page(
    title: String,
    onBack: (() -> Unit)?,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(tones.ground)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal)),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 60.dp)
                    .padding(start = if (onBack == null) 20.dp else 8.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (onBack != null) IconAction(R.drawable.ic_back, R.string.back, onBack)
                Text(
                    title, style = Type.title, color = tones.ink, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(horizontal = 4.dp).semantics { heading() },
                )
                actions()
            }
            content()
        }
    }
}

@Composable
fun IconAction(@DrawableRes icon: Int, @StringRes label: Int, onClick: () -> Unit) {
    Box(
        Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), stringResource(label), Modifier.size(24.dp), tint = tones.ink)
    }
}

@Composable
fun Card(modifier: Modifier = Modifier, color: Color = tones.card, pad: Dp = 20.dp, content: @Composable ColumnScope.() -> Unit) {
    Column(modifier.fillMaxWidth().clip(CardShape).background(color).padding(pad), content = content)
}

@Composable
fun SectionTitle(text: String, modifier: Modifier = Modifier, trailing: @Composable () -> Unit = {}) {
    Row(
        modifier.fillMaxWidth().padding(start = 4.dp, top = 24.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(text, style = Type.name, color = tones.soft, modifier = Modifier.weight(1f).semantics { heading() })
        trailing()
    }
}

@Composable
fun MainButton(
    text: String, onClick: () -> Unit, modifier: Modifier = Modifier,
    fill: Color = tones.action, ink: Color = tones.onAction,
) {
    Box(
        modifier.clip(CircleShape).background(fill).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 24.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.name, color = ink)
    }
}

@Composable
fun QuietButton(text: String, onClick: () -> Unit, modifier: Modifier = Modifier, ink: Color = tones.action) {
    Box(
        modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
            .heightIn(min = 48.dp).padding(horizontal = 16.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, style = Type.name, color = ink)
    }
}

/** A setting that is on or off. The whole row can be tapped. */
@Composable
fun SwitchRow(title: String, note: String?, on: Boolean, onChange: (Boolean) -> Unit, enabled: Boolean = true) {
    Row(
        Modifier.fillMaxWidth().toggleable(on, enabled, Role.Switch, onValueChange = onChange).heightIn(min = 56.dp)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(title, style = Type.name, color = if (enabled) tones.ink else tones.soft)
            if (note != null) Text(note, style = Type.small, color = tones.soft)
        }
        if (enabled) Switch(
            on, null,
            colors = SwitchDefaults.colors(
                checkedThumbColor = tones.card, checkedTrackColor = tones.live,
                uncheckedThumbColor = tones.soft, uncheckedTrackColor = tones.ground, uncheckedBorderColor = tones.soft,
            ),
        )
    }
}

@Composable
fun AppIcon(icon: ImageBitmap?, size: Dp = 44.dp, dimmed: Boolean = false) {
    if (icon == null) {
        Box(Modifier.size(size).clip(RoundedCornerShape(size / 4)).background(tones.line))
    } else {
        Image(icon, null, Modifier.size(size), alpha = if (dimmed) 0.45f else 1f)
    }
}

/**
 * The last 24 hours of one app, or of all of them, as a line that ends in a dot for "now".
 *
 * Drawn to scale: the line is missing exactly as long as the app was gone, so half a second does
 * not show, and an hour does. What always shows is a coral mark under every closing.
 */
@Composable
fun HoldLine(
    gaps: List<Gap>, now: Long, isUp: Boolean, modifier: Modifier = Modifier,
    live: Color = tones.live, mark: Color = tones.alarm, ground: Color = tones.card,
    thickness: Dp = 3.dp,
) {
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val words = stringResource(R.string.line_description, gaps.size)
    val dot = thickness * 1.5f
    Canvas(modifier.fillMaxWidth().height(dot * 2 + 8.dp).semantics { contentDescription = words }) {
        val window = GuardLink.WINDOW_MS.toFloat()
        val r = dot.toPx()
        val width = size.width - 2 * r
        // Time runs in reading direction, so "now" is always at the far end of the line.
        fun x(at: Long): Float {
            val part = 1f - ((now - at) / window).coerceIn(0f, 1f)
            return r + width * if (rtl) 1f - part else part
        }

        val line = thickness.toPx()
        drawLine(live, Offset(x(0), r), Offset(x(now), r), line, StrokeCap.Round)
        for (g in gaps) {
            drawLine(ground, Offset(x(g.from), r), Offset(x(g.until ?: now), r), line + 1.dp.toPx())
        }
        for (g in gaps) {
            drawCircle(mark, 2.dp.toPx(), Offset(x(g.from), 2 * r + 5.dp.toPx()))
        }
        val end = Offset(x(now), r)
        if (isUp) {
            drawCircle(live, r, end)
        } else {
            drawCircle(ground, r, end)
            drawCircle(mark, r - 1.dp.toPx(), end, style = Stroke(2.dp.toPx()))
        }
    }
}

/** A fact with its number on top. */
@Composable
fun Fact(value: String, label: String, modifier: Modifier = Modifier) {
    // Arabic letters stand taller than digits. One height for all keeps a row of facts level.
    val height = with(LocalDensity.current) { 40.sp.toDp() }
    Column(modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Box(Modifier.heightIn(min = height), contentAlignment = Alignment.BottomStart) {
            Text(value, style = Type.number, color = tones.ink)
        }
        Text(label, style = Type.small, color = tones.soft)
    }
}

@Composable
fun Space(height: Dp) = Spacer(Modifier.height(height))

/** Content padding of every scrolling page: room for the gesture bar and an easy last row. */
@Composable
fun pagePadding(): PaddingValues {
    val bottom = WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom)
    val density = LocalDensity.current
    return PaddingValues(start = 16.dp, end = 16.dp, bottom = with(density) { bottom.getBottom(this).toDp() } + 24.dp)
}
