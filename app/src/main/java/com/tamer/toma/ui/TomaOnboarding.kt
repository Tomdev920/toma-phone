package com.tamer.toma.ui

// تصميم شاشة بداية التطبيق كامل — لا منطق هنا.
// القطرة نايمة وبتصحى، وبعدها خطوات إجبارية من غير تخطي:
// الترحيب، المايك، خدمة الوصول، مفتاح جيمناي، جاهزة.
// القطرة من غير عيون ولا فم: موجات الصوت البيضاء هي تعبيرها الوحيد.
// كل عنصر يخرج كحدث، والحالة تأتي من الخارج.

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

object TomaOnboardingTokens {
    val Bg = Color(0xFF000000)
    val Bar = Color(0xFF1C1C1E)
    val Ink = Color(0xFFFFFFFF)
    val Soft = Color(0xFF9A9A9A)
    val Amber = Color(0xFFB4622D)
    val AmberText = Color(0xFFD9824A)
    val Good = Color(0xFF2E7D4F)
    val Bad = Color(0xFFB3261E)
}

enum class OnboardingStep { Welcome, Mic, Accessibility, Key, Ready }

/** الخطوات المطلوبة فعلًا: الناقص بس، والترحيب أول و«جاهزة» آخر خطوة. */
fun requiredOnboardingSteps(mic: Boolean, accessibility: Boolean, key: Boolean): List<OnboardingStep> =
    buildList {
        add(OnboardingStep.Welcome)
        if (!mic) add(OnboardingStep.Mic)
        if (!accessibility) add(OnboardingStep.Accessibility)
        if (!key) add(OnboardingStep.Key)
        add(OnboardingStep.Ready)
    }

/** الخطوة اللي بعد الحالية في قايمة الناقص — مش في الترتيب الثابت. */
private fun nextOnboardingStep(
    from: OnboardingStep,
    mic: Boolean,
    accessibility: Boolean,
    key: Boolean
): OnboardingStep {
    val order = requiredOnboardingSteps(mic, accessibility, key)
    val i = order.indexOf(from)
    return order.getOrNull(i + 1) ?: OnboardingStep.Ready
}

@Composable
fun TomaOnboardingScreen(
    micGranted: Boolean,
    accessibilityOn: Boolean,
    keySaved: Boolean,
    keyChecking: Boolean,
    keyMessage: String?,
    onRequestMic: () -> Unit,
    onAccessibilitySettings: () -> Unit,
    onSaveKey: (String) -> Unit,
    onDone: () -> Unit,
    bubble: @Composable () -> Unit, // DropletBubble الحالية بالظبط
) {
    var step by remember { mutableStateOf(OnboardingStep.Welcome) }
    var key by remember { mutableStateOf("") }
    var keyError by remember { mutableStateOf(false) }
    // المفتاح مش بيتعرض كامل أبدًا: أول كام حرف بس وعدد الحروف
    var pastedHint by remember { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current

    // الصلاحيات إجبارية: أول ما تتفعل تنتقل للخطوة اللي بعدها
    LaunchedEffect(micGranted) {
        if (step == OnboardingStep.Mic && micGranted)
            step = nextOnboardingStep(OnboardingStep.Mic, micGranted, accessibilityOn, keySaved)
    }
    LaunchedEffect(accessibilityOn) {
        if (step == OnboardingStep.Accessibility && accessibilityOn)
            step = nextOnboardingStep(OnboardingStep.Accessibility, micGranted, accessibilityOn, keySaved)
    }
    // step في المفتاح: لو فيه مفتاح محفوظ من الأول، الخطوة بتتخطى أول ما نوصلها
    LaunchedEffect(step, keySaved) {
        if (step == OnboardingStep.Key && keySaved)
            step = OnboardingStep.Ready
    }

    Column(
        Modifier.fillMaxSize().background(TomaOnboardingTokens.Bg)
            .padding(horizontal = 28.dp, vertical = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        StepDots(step, requiredOnboardingSteps(micGranted, accessibilityOn, keySaved))
        Spacer(Modifier.weight(1f))

        // القطرة: نايمة في الترحيب وبتصحى، وبتتغير حالتها كل خطوة
        // النوم موجات قصيرة، السماع موجات بتتحرك، الوصول موجة مسح،
        // المفتاح فقاعات تفكير، جاهزة نطة وموجات عالية.
        // في الآخر القطرة بتكبر لحجم البطل بحركة، مش نقلة — وبعدها بترجع لمكانها في الرئيسية
        val scale by animateFloatAsState(
            if (step == OnboardingStep.Ready) 1.7f else 1f,
            tween(durationMillis = 420, easing = FastOutSlowInEasing), label = "bubble"
        )
        // مساحة محفوظة للقطرة: العنوان بينزل تحتها ومابيتغطاش
        Box(
            Modifier.fillMaxWidth().height(150.dp),
            contentAlignment = Alignment.Center
        ) {
            Box(Modifier.scale(scale)) { bubble() }
        }
        if (step == OnboardingStep.Key) ThinkingDots()

        Spacer(Modifier.height(36.dp))

        when (step) {
            OnboardingStep.Welcome -> {
                Title("تومة")
                Sub("مساعدك اللي يسمعك وينفذ")
                Spacer(Modifier.height(40.dp))
                MainButton("يلا نبدأ") {
                    step = nextOnboardingStep(
                        OnboardingStep.Welcome, micGranted, accessibilityOn, keySaved
                    )
                }
            }
            OnboardingStep.Mic -> {
                Title("خليني أسمعك")
                Sub("المايك عشان أفهم أوامرك بصوتك")
                Spacer(Modifier.height(40.dp))
                MainButton(
                    if (micGranted) "اتفعّل المايك ✓" else "فعّل المايك",
                    done = micGranted
                ) { onRequestMic() }
                MandatoryNote()
            }
            OnboardingStep.Accessibility -> {
                Title("خليني أشوف الشاشة")
                Sub("خدمة الوصول عشان أقرا الشاشة وألمس بدالك")
                Spacer(Modifier.height(40.dp))
                MainButton(
                    if (accessibilityOn) "اتفعّلت خدمة الوصول ✓"
                    else "فعّل خدمة الوصول",
                    done = accessibilityOn
                ) { onAccessibilitySettings() }
                MandatoryNote()
            }
            OnboardingStep.Key -> {
                // الكيبورد بيغطي الزرار على شاشته: المحتوى بيتسكرول والزرار فوق الكيبورد
                Column(
                    Modifier.fillMaxWidth()
                        .verticalScroll(rememberScrollState())
                        .imePadding()
                ) {
                Title("عقلي محتاج مفتاح")
                Sub("حط مفتاح جيمناي، بيتحفظ مشفّر على جهازك")
                Spacer(Modifier.height(24.dp))
                OutlinedTextField(
                    key, { key = it; keyError = false },
                    Modifier.fillMaxWidth(),
                    placeholder = {
                        Text("مفتاح جيمناي", color = TomaOnboardingTokens.Soft)
                    },
                    shape = RoundedCornerShape(20.dp),
                    colors = OutlinedTextFieldDefaults.colors(
                        focusedTextColor = TomaOnboardingTokens.Ink,
                        unfocusedTextColor = TomaOnboardingTokens.Ink,
                        focusedBorderColor = TomaOnboardingTokens.AmberText,
                        unfocusedBorderColor = TomaOnboardingTokens.Bar,
                        focusedContainerColor = TomaOnboardingTokens.Bar,
                        unfocusedContainerColor = TomaOnboardingTokens.Bar
                    )
                )
                // لصق بضغطة واحدة بدل كتابة المفتاح الطويل على الكيبورد
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        pastedHint ?: "الصق المفتاح بدل ما تكتبه",
                        color = TomaOnboardingTokens.Soft, fontSize = 12.sp,
                        fontFamily = TomaSettingsTokens.Body
                    )
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(TomaOnboardingTokens.Bar)
                            .clickable {
                                val clip = runCatching {
                                    clipboard.getText()?.text.orEmpty().trim()
                                }.getOrDefault("")
                                if (clip.isEmpty()) {
                                    pastedHint = "الحافظة فاضية"
                                } else {
                                    key = clip
                                    keyError = false
                                    pastedHint = "لصقت: ${clip.take(6)}… (${clip.length} حرف)"
                                }
                            }
                            .padding(horizontal = 16.dp, vertical = 9.dp)
                    ) {
                        Text(
                            "الصق", color = TomaOnboardingTokens.Ink, fontSize = 13.sp,
                            fontWeight = FontWeight(700), fontFamily = TomaSettingsTokens.Body
                        )
                    }
                }
                if (keyError) Text(
                    "لازم تحط المفتاح عشان نكمل",
                    color = TomaOnboardingTokens.Bad, fontSize = 13.sp
                )
                if (keyMessage != null) Text(
                    keyMessage, color = TomaOnboardingTokens.AmberText, fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp)
                )
                Spacer(Modifier.height(24.dp))
                MainButton(
                    if (keySaved) "اتحفظ المفتاح ✓"
                    else if (keyChecking) "بتأكد من المفتاح…"
                    else "احفظ وكمّل",
                    done = keySaved
                ) {
                    if (keyChecking || keySaved) return@MainButton
                    if (key.isBlank()) keyError = true
                    else onSaveKey(key)
                }
                Spacer(Modifier.height(12.dp))
                }
            }
            OnboardingStep.Ready -> {
                Title("جاهزة")
                Sub("قولّي أعمل إيه")
                Spacer(Modifier.height(40.dp))
                MainButton("ادخل الرئيسية") { onDone() }
            }
        }
        Spacer(Modifier.weight(1f))
    }
}

@Composable
private fun StepDots(step: OnboardingStep, steps: List<OnboardingStep>) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        steps.forEach { s ->
            Box(
                Modifier.size(if (s == step) 10.dp else 7.dp)
                    .clip(CircleShape)
                    .background(
                        if (s == step) TomaOnboardingTokens.AmberText
                        else TomaOnboardingTokens.Bar
                    )
            )
        }
    }
}

@Composable
private fun ThinkingDots() {
    // فقاعات تفكير صغيرة طالعة من القطرة وبتكبر
    var tick by remember { mutableStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) { delay(500); tick++ }
    }
    Row(
        Modifier.padding(top = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.Bottom
    ) {
        listOf(6.dp, 10.dp, 15.dp).forEachIndexed { i, size ->
            Box(
                Modifier.size(size).clip(CircleShape)
                    .background(
                        if (tick % 3 == i) TomaOnboardingTokens.AmberText
                        else TomaOnboardingTokens.Bar
                    )
            )
        }
    }
}

@Composable
private fun Title(t: String) = Text(
    t, color = TomaOnboardingTokens.Ink, fontSize = 34.sp,
    fontWeight = FontWeight(800),
    fontFamily = TomaSettingsTokens.Wordmark
)

@Composable
private fun Sub(t: String) = Text(
    t, color = TomaOnboardingTokens.Soft, fontSize = 15.sp,
    fontFamily = TomaSettingsTokens.Body,
    modifier = Modifier.padding(top = 8.dp)
)

@Composable
private fun MandatoryNote() = Text(
    "لازم يتفعّل عشان نكمل",
    color = TomaOnboardingTokens.Soft, fontSize = 12.sp,
    fontFamily = TomaSettingsTokens.Body,
    modifier = Modifier.padding(top = 14.dp)
)

@Composable
private fun MainButton(
    label: String,
    done: Boolean = false,
    onTap: () -> Unit,
) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
            .background(
                if (done) TomaOnboardingTokens.Good else Color.White
            )
            .clickable { onTap() }.padding(vertical = 16.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            label, fontSize = 16.sp, fontWeight = FontWeight(700),
            fontFamily = TomaSettingsTokens.Body,
            color = if (done) Color.White else Color.Black
        )
    }
}
