package com.ziquetic.zpixel.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale

val Night = Color(0xFF050509)
val Surface1 = Color(0xFF12111A)
val Surface2 = Color(0xFF1D1B29)
val Accent = Color(0xFF8B5CF6)
val Muted = Color(0xFF9A96AB)
val AccentBrush = Brush.horizontalGradient(listOf(Color(0xFF8E4CF5), Color(0xFF5A3DF8)))

@Composable
fun ZTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = darkColorScheme(
            primary = Accent, onPrimary = Color.White, secondary = Accent,
            secondaryContainer = Color(0xFF3A2A66), onSecondaryContainer = Color.White,
            background = Night, onBackground = Color.White, surface = Surface1, onSurface = Color.White,
            surfaceVariant = Surface2, onSurfaceVariant = Muted,
            surfaceContainer = Surface1, surfaceContainerHigh = Surface2, surfaceContainerHighest = Surface2,
        ),
        content = content,
    )
}

fun formatTime(ms: Long, tenths: Boolean = true): String {
    val s = ms / 1000
    val base = if (s >= 3600) String.format(Locale.US, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
    else String.format(Locale.US, "%02d:%02d", s / 60, s % 60)
    return if (tenths) "$base.${ms % 1000 / 100}" else base
}

@Composable
fun Chip(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(20.dp)
    Text(
        label,
        fontSize = 13.sp,
        color = if (selected) Color.White else Muted,
        modifier = modifier
            .clip(shape)
            .background(if (selected) Accent else Surface2)
            .border(1.dp, if (selected) Accent else Color(0x22FFFFFF), shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 7.dp),
    )
}

@Composable
fun ChipRow(content: @Composable () -> Unit) {
    Row(
        Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) { content() }
}
