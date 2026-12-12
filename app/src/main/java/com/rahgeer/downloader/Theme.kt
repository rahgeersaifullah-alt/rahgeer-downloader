package com.rahgeer.downloader

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp

val Navy = Color(0xFF0B0F2E)
val NavyLight = Color(0xFF151A45)
val Blue = Color(0xFF2D7BFF)
val Purple = Color(0xFF8A3FFC)
val Magenta = Color(0xFFD63AF9)
val Gold = Color(0xFFFFC21A)
val BrandBrush = Brush.horizontalGradient(listOf(Blue, Purple, Magenta))

@Composable
fun RahgeerTheme(dark: Boolean, content: @Composable () -> Unit) {
    val scheme = if (dark) darkColorScheme(
        primary = Blue, secondary = Purple, tertiary = Gold,
        background = Navy, surface = NavyLight,
        onBackground = Color.White, onSurface = Color.White
    ) else lightColorScheme(
        primary = Blue, secondary = Purple, tertiary = Gold,
        background = Color(0xFFF3F5FF), surface = Color.White,
        onBackground = Navy, onSurface = Navy
    )
    MaterialTheme(colorScheme = scheme, content = content)
}

@Composable
fun AppBackground(dark: Boolean, content: @Composable BoxScope.() -> Unit) {
    val brush = if (dark) Brush.verticalGradient(listOf(Navy, Color(0xFF14104A), Navy))
    else Brush.verticalGradient(listOf(Color(0xFFF3F5FF), Color(0xFFE6E8FF)))
    Box(Modifier.fillMaxSize().background(brush), content = content)
}

@Composable
fun GlassCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val dark = MaterialTheme.colorScheme.background == Navy
    val shape = RoundedCornerShape(20.dp)
    var m = modifier
        .clip(shape)
        .background(if (dark) Color.White.copy(alpha = 0.07f) else Color.White.copy(alpha = 0.85f))
        .border(1.dp, if (dark) Color.White.copy(alpha = 0.14f) else Color(0x22000000), shape)
    if (onClick != null) m = m.clickable(onClick = onClick)
    Column(m, content = content)
}

@Composable
fun GradientButton(
    text: String,
    icon: ImageVector,
    loading: Boolean = false,
    onClick: () -> Unit
) {
    Box(
        Modifier.fillMaxWidth().height(56.dp)
            .clip(RoundedCornerShape(28.dp))
            .background(BrandBrush)
            .clickable(enabled = !loading, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(22.dp), color = Color.White, strokeWidth = 2.dp)
            } else {
                Icon(icon, null, tint = Color.White)
                Spacer(Modifier.width(10.dp))
                Text(text, color = Color.White, fontWeight = FontWeight.Bold)
            }
        }
    }
}

fun Modifier.clickableNoRipple(onClick: () -> Unit): Modifier = this.clickable(onClick = onClick)
