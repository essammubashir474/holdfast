package com.essam.holdfast.ui

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * Deep water, foam, one living green and one coral. Green always means "running", coral always
 * means "was closed"; neither is used for decoration.
 */
@Immutable
class Tones(
    val ground: Color,
    val card: Color,
    val ink: Color,
    val soft: Color,
    val line: Color,
    val deep: Color,
    val onDeep: Color,
    val onDeepSoft: Color,
    val live: Color,
    val liveOnDeep: Color,
    val alarm: Color,
    val alarmOnDeep: Color,
    val alarmWash: Color,
    val action: Color,
    val onAction: Color,
)

private val Day = Tones(
    ground = Color(0xFFF1F5F3),
    card = Color(0xFFFFFFFF),
    ink = Color(0xFF10282C),
    soft = Color(0xFF566B6E),
    line = Color(0xFFDCE6E2),
    deep = Color(0xFF0E3B43),
    onDeep = Color(0xFFF1F7F4),
    onDeepSoft = Color(0xFFA9C6C3),
    live = Color(0xFF12875C),
    liveOnDeep = Color(0xFF5CE0A8),
    alarm = Color(0xFFC5421D),
    alarmOnDeep = Color(0xFFFF9A78),
    alarmWash = Color(0xFFFBE9E2),
    action = Color(0xFF0E3B43),
    onAction = Color(0xFFF1F7F4),
)

private val Night = Tones(
    ground = Color(0xFF081315),
    card = Color(0xFF102225),
    ink = Color(0xFFE6F0ED),
    soft = Color(0xFF97AEAC),
    line = Color(0xFF21393D),
    deep = Color(0xFF12383E),
    onDeep = Color(0xFFF1F7F4),
    onDeepSoft = Color(0xFFA9C6C3),
    live = Color(0xFF5CE0A8),
    liveOnDeep = Color(0xFF5CE0A8),
    alarm = Color(0xFFFF9A78),
    alarmOnDeep = Color(0xFFFF9A78),
    alarmWash = Color(0xFF33201A),
    action = Color(0xFF5CE0A8),
    onAction = Color(0xFF05201A),
)

private val LocalTones = staticCompositionLocalOf { Day }

val tones: Tones
    @Composable @ReadOnlyComposable
    get() = LocalTones.current

object Type {
    val hero = TextStyle(fontSize = 28.sp, lineHeight = 34.sp, fontWeight = FontWeight.SemiBold)
    val title = TextStyle(fontSize = 20.sp, lineHeight = 26.sp, fontWeight = FontWeight.SemiBold)
    val name = TextStyle(fontSize = 16.sp, lineHeight = 22.sp, fontWeight = FontWeight.Medium)
    val body = TextStyle(fontSize = 15.sp, lineHeight = 22.sp)
    val small = TextStyle(fontSize = 13.sp, lineHeight = 18.sp)
    val number = TextStyle(fontSize = 22.sp, lineHeight = 28.sp, fontWeight = FontWeight.SemiBold, fontFeatureSettings = "tnum")
    val code = TextStyle(fontSize = 13.sp, lineHeight = 19.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace)
}

@Composable
fun HoldfastTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    val t = if (dark) Night else Day
    val scheme = if (dark) {
        darkColorScheme(
            primary = t.action, onPrimary = t.onAction, background = t.ground, onBackground = t.ink,
            surface = t.ground, onSurface = t.ink, surfaceVariant = t.card, onSurfaceVariant = t.soft,
            surfaceContainer = t.card, surfaceContainerHigh = t.card, outline = t.line, outlineVariant = t.line,
            error = t.alarm,
        )
    } else {
        lightColorScheme(
            primary = t.action, onPrimary = t.onAction, background = t.ground, onBackground = t.ink,
            surface = t.ground, onSurface = t.ink, surfaceVariant = t.card, onSurfaceVariant = t.soft,
            surfaceContainer = t.card, surfaceContainerHigh = t.card, outline = t.line, outlineVariant = t.line,
            error = t.alarm,
        )
    }
    CompositionLocalProvider(LocalTones provides t) {
        MaterialTheme(colorScheme = scheme, content = content)
    }
}
