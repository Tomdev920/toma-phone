package com.tamer.toma.ui

// تصميم الشاشة الرئيسية فقط — لا منطق هنا.
// الحالات تأتي من الخارج، والضغطات تخرج كأحداث.

import androidx.compose.animation.core.*
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamer.toma.R
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class TomaMood { SLEEPING, WAKING, LISTENING, THINKING, EXECUTING }

object TomaDesign {
    val Bg = Color(0xFF000000)
    val Ink = Color(0xFFFFFFFF)
    val Soft = Color(0xFF9A9A9A)
    val Orange = Color(0xFFF26B1D)
    val OrangeLight = Color(0xFFFF9A3D)
    val Glass = Color(0xFF1A1A1A)
    // Changa ExtraBold 800 لكلمة «تومة» فقط
    val Wordmark: FontFamily = FontFamily(Font(R.font.changa_extrabold, FontWeight(800)))
    // باقي النصوص IBM Plex Sans Arabic
    val Body: FontFamily = FontFamily(
        Font(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
        Font(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    )
}

@Composable
fun TomaHomeScreen(
    mood: TomaMood,
    fullControl: Boolean,
    onBubbleTap: () -> Unit,
    onModeChange: (Boolean) -> Unit,
    onSettings: () -> Unit,
) {
    Column(
        Modifier.fillMaxSize().background(TomaDesign.Bg).padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("تومة", color = TomaDesign.Ink, fontSize = 26.sp,
                fontFamily = TomaDesign.Wordmark, fontWeight = FontWeight(800))
            Text("الإعدادات", color = TomaDesign.Soft, fontSize = 15.sp,
                fontFamily = TomaDesign.Body,
                modifier = Modifier.clickable { onSettings() })
        }
        Spacer(Modifier.weight(1f))
        DropletHero(mood, onBubbleTap)
        Spacer(Modifier.height(28.dp))
        Text("قل مثلًا", color = TomaDesign.Soft, fontSize = 14.sp,
            fontFamily = TomaDesign.Body)
        Text("نبّهني بكرة الساعة سبعة", color = TomaDesign.Ink, fontSize = 20.sp,
            fontFamily = TomaDesign.Body)
        Spacer(Modifier.weight(1f))
        ModeBar(fullControl, onModeChange)
    }
}

@Composable
private fun DropletHero(mood: TomaMood, onTap: () -> Unit) {
    val t = rememberInfiniteTransition(label = "hero")
    val breathe by t.animateFloat(0.97f, 1.03f,
        infiniteRepeatable(tween(1600, easing = FastOutSlowInEasing),
            RepeatMode.Reverse), label = "breathe")
    val spin by t.animateFloat(0f, 360f,
        infiniteRepeatable(tween(2400, easing = LinearEasing)), label = "spin")
    Canvas(Modifier.size(220.dp).clickable { onTap() }) {
        val c = center; val r = size.minDimension / 2.6f
        val tilt = if (mood == TomaMood.SLEEPING) -18f else 0f
        val angle = if (mood == TomaMood.THINKING) spin else tilt
        rotate(angle, c) {
            scale(breathe, breathe, c) {
                val p = Path()
                for (i in 0..71) {
                    val a = i / 72f * 2f * PI.toFloat()
                    val wob = 1f + 0.06f * sin(a * 3f + spin / 40f)
                    val tail = if (sin(a) < -0.92f) 1.35f else 1f
                    val x = c.x + cos(a) * r * wob
                    val y = c.y + sin(a) * r * wob * tail
                    if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
                }
                p.close()
                drawPath(p, Brush.radialGradient(
                    listOf(TomaDesign.OrangeLight, TomaDesign.Orange),
                    center = Offset(c.x - r / 3, c.y - r / 3), radius = r * 1.8f))
                // خطوط الصوت
                val bars = if (mood == TomaMood.LISTENING) 5 else 3
                for (i in 0 until bars) {
                    val x = c.x + (i - bars / 2) * r / 4.5f
                    val h = r * (0.35f + 0.25f * sin(spin / 30f + i))
                    drawLine(Color.White, Offset(x, c.y - h / 2),
                        Offset(x, c.y + h / 2), strokeWidth = r / 9f)
                }
            }
        }
        if (mood == TomaMood.SLEEPING)
            drawCircle(TomaDesign.Soft, r / 14f,
                Offset(c.x + r * 1.15f, c.y - r * 1.1f), style = Stroke(2f))
    }
}

@Composable
private fun ModeBar(fullControl: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
            .background(TomaDesign.Glass).padding(6.dp)
    ) {
        ModeItem("تحكّم كامل", fullControl, Modifier.weight(1f)) { onChange(true) }
        ModeItem("يسألني أولًا", !fullControl, Modifier.weight(1f)) { onChange(false) }
    }
}

@Composable
private fun ModeItem(label: String, active: Boolean, m: Modifier, onTap: () -> Unit) {
    Box(m.clip(RoundedCornerShape(50))
        .background(if (active) Color.White else Color.Transparent)
        .clickable { onTap() }.padding(vertical = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(label, color = if (active) Color.Black else TomaDesign.Soft,
            fontFamily = TomaDesign.Body, fontSize = 16.sp)
    }
}
