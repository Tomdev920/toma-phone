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
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.unit.Density
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamer.toma.R
import com.tamer.toma.access.BubbleState
import com.tamer.toma.access.DropletBubble
import kotlinx.coroutines.launch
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
    amp: Float,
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
        HeroBubble(mood, amp, onBubbleTap)
        Spacer(Modifier.height(28.dp))
        Text("قل مثلًا", color = TomaDesign.Soft, fontSize = 14.sp,
            fontFamily = TomaDesign.Body)
        Text("نبّهني بكرة الساعة سبعة", color = TomaDesign.Ink, fontSize = 20.sp,
            fontFamily = TomaDesign.Body)
        Spacer(Modifier.weight(1f))
        ModeBar(fullControl, onModeChange)
    }
}

/**
 * الفقاعة هي نفس DropletBubble بتاعة التطبيق — مش رسمة جديدة.
 * بتتكبر بحجم البطل بتغيير الكثافة (فبترسم فيكتور بحجمها الكامل، مش تكبير صورة)،
 * وتسلسل الصحوة بيلفها: لفة + تطلع بره + ترجع تتسنتر، والفقاعة نفسها ما اتغيرش شكلها ولا حركتها.
 */
@Composable
private fun HeroBubble(mood: TomaMood, amp: Float, onTap: () -> Unit) {
    val scope = rememberCoroutineScope()
    val spin = remember { Animatable(0f) }
    val dx = remember { Animatable(0f) }
    val dy = remember { Animatable(0f) }
    var waking by remember { mutableStateOf(false) }
    val k = 2.6f
    val baseDensity = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }

    Box(
        Modifier
            .size((84f * k).dp, (64f * k).dp)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = !waking
            ) {
                waking = true
                onTap()
                scope.launch {
                    launch {
                        spin.animateTo(
                            spin.value + 720f,
                            tween(900, easing = FastOutSlowInEasing)
                        )
                    }
                    dx.animateTo(170f, tween(300, easing = FastOutSlowInEasing))
                    dy.animateTo(-70f, tween(300, easing = FastOutSlowInEasing))
                    dx.animateTo(0f, tween(520, easing = FastOutSlowInEasing))
                    dy.animateTo(0f, tween(520, easing = FastOutSlowInEasing))
                    spin.snapTo(spin.value % 360f)
                    waking = false
                }
            }
            .graphicsLayer {
                translationX = dx.value.dp.toPx()
                translationY = dy.value.dp.toPx()
                rotationZ = spin.value
            }
    ) {
        CompositionLocalProvider(
            LocalDensity provides Density(baseDensity.density * k, baseDensity.fontScale)
        ) {
            DropletBubble(
                state = when (mood) {
                    TomaMood.LISTENING -> BubbleState.LISTENING
                    TomaMood.THINKING -> BubbleState.THINKING
                    TomaMood.EXECUTING -> BubbleState.EXECUTING
                    TomaMood.WAKING -> BubbleState.IDLE
                    TomaMood.SLEEPING -> BubbleState.IDLE
                },
                voiceAmp = amp,
                flipped = false
            )
        }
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
