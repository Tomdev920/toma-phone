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
import androidx.compose.ui.res.stringResource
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

/** أمثلة قصيرة لحاجات تومة بتعملها فعلًا بأدواتها الحالية. عرض بس، مش زراير. */
private val SUGGESTION_RES = listOf(
    R.string.sug_1, R.string.sug_2, R.string.sug_3,
    R.string.sug_4, R.string.sug_5, R.string.sug_6,
)

@Composable
fun TomaHomeScreen(
    mood: TomaMood,
    amp: Float,
    fullControl: Boolean,
    overlayBubble: Boolean,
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
            Text(stringResource(R.string.app_name), color = TomaDesign.Ink, fontSize = 26.sp,
                fontFamily = TomaDesign.Wordmark, fontWeight = FontWeight(800))
            Text(stringResource(R.string.home_settings), color = TomaDesign.Soft, fontSize = 15.sp,
                fontFamily = TomaDesign.Body,
                modifier = Modifier.clickable { onSettings() })
        }
        Spacer(Modifier.weight(1f))
        // فقاعة واحدة: لو الأوفرلاي شغال، الفقاعة اللي في النص هي نافذته هو (بحجم البطل)،
        // وهنا بنحجز مساحتها بس. لو الأوفرلاي مش متصل، بنرسمها جوه التطبيق كخطة بديلة.
        if (overlayBubble) {
            Spacer(Modifier.size((84f * 2.6f).dp, (64f * 2.6f).dp))
        } else {
            HeroBubble(mood, amp, onBubbleTap, onBubbleCenter, onLeave)
        }
        Spacer(Modifier.height(28.dp))
        Text(stringResource(R.string.home_hint), color = TomaDesign.Soft, fontSize = 14.sp,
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
    val suggestions = SUGGESTION_RES.map { stringResource(it) }
    var index by remember { mutableIntStateOf(Random.nextInt(SUGGESTION_RES.size)) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(4500)
            index = (index + 1) % SUGGESTION_RES.size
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
                suggestions[i], color = TomaDesign.Ink, fontSize = 20.sp,
                fontFamily = TomaDesign.Body, textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

/** نفس السلايدر المشترك اللي في الإعدادات — نسخة واحدة بس في الكود. */
@Composable
private fun ModeBar(fullControl: Boolean, onChange: (Boolean) -> Unit) {
    TomaSegmented(
        options = listOf(
            stringResource(R.string.mode_full),
            stringResource(R.string.mode_ask)
        ),
        selected = HomeMath.modeSlot(fullControl),
        onSelect = { onChange(it == 0) },
        fontFamily = TomaDesign.Body,
        tag = "mode"
    )
}
