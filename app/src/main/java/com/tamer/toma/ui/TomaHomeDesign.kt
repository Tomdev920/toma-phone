package com.tamer.toma.ui

// تصميم الشاشة الرئيسية فقط — لا منطق هنا.
// الحالات تأتي من الخارج، والضغطات تخرج كأحداث.

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamer.toma.R
import com.tamer.toma.access.BubbleState
import com.tamer.toma.access.DropletBubble
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.random.Random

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

/** أمثلة قصيرة بالعامية المصرية لحاجات تومة بتعملها فعلًا بأدواتها الحالية. عرض بس، مش زراير. */
private val SUGGESTIONS = listOf(
    "نبّهني بكرة الساعة سبعة",
    "افتح يوتيوب",
    "كلّم أحمد",
    "ابعت رسالة لأمي إني جاي",
    "اعمل سكرول تحت",
    "دوس على زرار الإرسال",
)

@Composable
fun TomaHomeScreen(
    mood: TomaMood,
    amp: Float,
    fullControl: Boolean,
    onBubbleTap: () -> Unit,
    onBubbleCenter: (Float, Float) -> Unit,
    onLeave: () -> Unit,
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
        HeroBubble(mood, amp, onBubbleTap, onBubbleCenter, onLeave)
        Spacer(Modifier.height(28.dp))
        Text("قل مثلًا", color = TomaDesign.Soft, fontSize = 14.sp,
            fontFamily = TomaDesign.Body)
        SuggestionLine()
        Spacer(Modifier.weight(1f))
        ModeBar(fullControl, onModeChange)
    }
}

/**
 * الفقاعة هي نفس DropletBubble بتاعة التحكم — مش رسمة جديدة.
 * بتتكبر بحجم البطل بتغيير الكثافة (فبترسم فيكتور بحجمها الكامل، مش تكبير صورة).
 * الضغط: بيبدأ/يوقف الجلسة، وبعدها الفقاعة بتصغر لحد حجم الفقاعة العايمة والتطبيق بيخرج،
 * عشان تبان فقاعة واحدة طالعة من التطبيق مش فقاعتين.
 */
@Composable
private fun HeroBubble(
    mood: TomaMood,
    amp: Float,
    onTap: () -> Unit,
    onCenter: (Float, Float) -> Unit,
    onLeave: () -> Unit,
) {
    val k = 2.6f
    val baseDensity = LocalDensity.current
    val interaction = remember { MutableInteractionSource() }
    val scale = remember { Animatable(1f) }
    val scope = rememberCoroutineScope()
    // حجم الفقاعة العايمة بالنسبة لحجم البطل: ٨٤ / (٨٤ × ٢٫٦)
    val floatingScale = 1f / k

    Box(
        Modifier
            .size((84f * k).dp, (64f * k).dp)
            .clickable(
                interactionSource = interaction,
                indication = null
            ) {
                onTap()
                scope.launch {
                    scale.animateTo(floatingScale, tween(320, easing = FastOutSlowInEasing))
                    onLeave()
                    scale.snapTo(1f)
                }
            }
            .onGloballyPositioned { coords ->
                // مركز الفقاعة في إحداثيات النافذة (بكسل) — بيتسلّم للأوفرلاي وقت الخروج
                val c = coords.localToWindow(
                    androidx.compose.ui.geometry.Offset(
                        coords.size.width / 2f,
                        coords.size.height / 2f
                    )
                )
                onCenter(c.x, c.y)
            }
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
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

/** اقتراح واحد كل شوية، والحالي بيطلع لفوق والجديد بيطلع من تحت مكانه. */
@Composable
private fun SuggestionLine() {
    var index by remember { mutableIntStateOf(Random.nextInt(SUGGESTIONS.size)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(4500)
            index = (index + 1) % SUGGESTIONS.size
        }
    }
    Box(Modifier.fillMaxWidth().height(32.dp), contentAlignment = Alignment.Center) {
        AnimatedContent(
            targetState = index,
            transitionSpec = {
                (slideInVertically(tween(340, easing = FastOutSlowInEasing)) { it } +
                    fadeIn(tween(340))) togetherWith
                    (slideOutVertically(tween(340, easing = FastOutSlowInEasing)) { -it } +
                        fadeOut(tween(220)))
            },
            label = "suggestion"
        ) { i ->
            Text(
                SUGGESTIONS[i], color = TomaDesign.Ink, fontSize = 20.sp,
                fontFamily = TomaDesign.Body, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** الشريط الأبيض بيتزحلق بين الوضعين بدل ما ينط، ولون النص بيتدرّج مع الحركة. */
@Composable
private fun ModeBar(fullControl: Boolean, onChange: (Boolean) -> Unit) {
    val slot = HomeMath.modeSlot(fullControl)
    val f by animateFloatAsState(
        targetValue = HomeMath.pillFraction(slot),
        animationSpec = tween(300, easing = FastOutSlowInEasing),
        label = "mode"
    )
    BoxWithConstraints(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
            .background(TomaDesign.Glass).padding(6.dp)
    ) {
        val half = maxWidth / 2
        // absoluteOffset مش offset: offset بيتعكس في RTL فكان بيودّي الشريط للجهة الغلط.
        // هنا ١ = يمين دايمًا، والعنصر الأول («تحكّم كامل») هو اللي على اليمين في RTL.
        Box(
            Modifier
                .absoluteOffset(x = half * f)
                .width(half)
                .height(50.dp)
                .clip(RoundedCornerShape(50))
                .background(Color.White)
        )
        Row(Modifier.fillMaxWidth()) {
            ModeItem(HomeMath.MODE_LABELS[0], slot == 0, Modifier.weight(1f)) { onChange(true) }
            ModeItem(HomeMath.MODE_LABELS[1], slot == 1, Modifier.weight(1f)) { onChange(false) }
        }
    }
}

@Composable
private fun ModeItem(label: String, active: Boolean, m: Modifier, onTap: () -> Unit) {
    val color by animateColorAsState(
        targetValue = if (active) Color.Black else TomaDesign.Soft,
        animationSpec = tween(300),
        label = "modeText"
    )
    Box(m.height(50.dp).clip(RoundedCornerShape(50)).clickable { onTap() },
        contentAlignment = Alignment.Center) {
        Text(label, color = color, fontFamily = TomaDesign.Body, fontSize = 16.sp)
    }
}
