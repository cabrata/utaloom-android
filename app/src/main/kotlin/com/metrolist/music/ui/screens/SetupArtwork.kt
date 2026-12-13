package com.metrolist.music.ui.screens

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.metrolist.music.R
import kotlin.math.sin

private val Coral = Color(0xFFF47757)
private val Peach = Color(0xFFFFC6A3)
private val Ink = Color(0xFF241F2A)

@Composable
internal fun SetupArtwork(account: Boolean, nickname: String, modifier: Modifier) {
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        val side = minOf(maxHeight, maxWidth * 0.62f)
        if (account) {
            val sleeve = side * 0.78f
            Canvas(Modifier.offset(x = sleeve * 0.32f).size(sleeve)) {
                drawCircle(Brush.sweepGradient(listOf(Ink, Color.DarkGray, Ink, Color.DarkGray, Ink)))
                for (i in 6..12) {
                    drawCircle(Color.White.copy(alpha = 0.12f), size.width * i / 26, style = Stroke(1.dp.toPx()))
                }
                drawCircle(Peach, size.width * 0.19f)
                drawCircle(Ink, size.width * 0.04f)
            }
            Box(
                Modifier.offset(x = -sleeve * 0.26f).rotate(-10f).size(sleeve)
                    .background(Brush.linearGradient(listOf(Coral, Color(0xFFE72A54))), RoundedCornerShape(sleeve * 0.15f)),
                contentAlignment = Alignment.Center,
            ) {
                Image(painterResource(R.drawable.quality_youtube_music), null, Modifier.size(sleeve * 0.7f))
            }
        } else {
            val name = nickname.trim()
            val phase by animateFloatAsState(name.length.toFloat(), spring(stiffness = 380f), label = "Name waveform")
            Canvas(Modifier.fillMaxSize()) {
                val unit = side.toPx() / 200
                for (i in 0..8) {
                    val x = (96 + i * 7) * unit
                    val height = (6 + (8 - i) * (2.6f + 1.8f * sin(1.7f * i + phase))) * unit
                    for (sign in -1..1 step 2) {
                        val bar = Offset(center.x + sign * x, center.y + 9 * unit)
                        val color = if (i % 3 == 1) Peach else Coral
                        drawLine(color, bar.copy(y = bar.y - height), bar.copy(y = bar.y + height), 4 * unit, StrokeCap.Round)
                    }
                }
                val radius = 75 * unit
                drawArc(
                    Coral, 180f, 180f, false, center - Offset(radius, radius + 6 * unit),
                    Size(radius * 2, radius * 2), style = Stroke(9 * unit, cap = StrokeCap.Round),
                )
                for (sign in -1..1 step 2) {
                    drawRoundRect(
                        Coral, center + Offset((sign * 73 - 11) * unit, -17 * unit),
                        Size(22 * unit, 59 * unit), CornerRadius(11 * unit),
                    )
                }
            }
            Box(
                Modifier.offset(y = side * 0.04f).size(side * 0.57f).background(Ink, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val initial = if (name.isEmpty()) "" else name.substring(0, name.offsetByCodePoints(0, 1)).uppercase()
                Crossfade(initial, label = "Listen Together initial") {
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (it.isEmpty()) {
                            Image(painterResource(R.drawable.app_logo), null, Modifier.fillMaxSize(0.9f))
                        } else {
                            Text(it, color = Peach, fontWeight = FontWeight.Bold, fontSize = 42.sp, maxLines = 1)
                        }
                    }
                }
            }
        }
    }
}
