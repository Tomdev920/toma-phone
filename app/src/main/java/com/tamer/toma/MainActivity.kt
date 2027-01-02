package com.tamer.toma

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import com.tamer.toma.access.AgentLoop
import com.tamer.toma.ui.TomaOnboardingScreen
import com.tamer.toma.access.TomaAccessibilityService
import com.tamer.toma.data.CommandLog
import com.tamer.toma.data.Planner
import com.tamer.toma.data.TomaLog
import com.tamer.toma.ui.HomeMath
import com.tamer.toma.ui.TomaHomeScreen
import com.tamer.toma.ui.TomaMood
import com.tamer.toma.voice.VoiceController
import com.tamer.toma.voice.VoiceRunner
import com.tamer.toma.data.Prefs
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val Bg = Color(0xFFFDF7F0)
private val Card = Color(0xFFFFFFFF)
private val Line = Color(0xFFEFE3D6)
private val Ink = Color(0xFF2A2320)
private val Soft = Color(0xFF7A6A60)
private val Accent = Color(0xFFE07A3F)
private val AccentDeep = Color(0xFFB4531F)
private val Good = Color(0xFF2E7D4F)
private val Bad = Color(0xFFB3261E)

class MainActivity : ComponentActivity() {

    /** لغة الواجهة من الإعدادات: عربي افتراضي، وإنجليزي لو اختارها. */
    override fun attachBaseContext(newBase: Context) {
        val code = Prefs.language(newBase)
        val locale = Locale(code)
        val cfg = android.content.res.Configuration(newBase.resources.configuration)
        cfg.setLocale(locale)
        cfg.setLayoutDirection(locale)
        super.attachBaseContext(newBase.createConfigurationContext(cfg))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // إيدج-تو-إيدج: الشاشة السودة بتمتد ورا شريط الحالة وشريط التنقل،
        // والأيقونات بيضاء عشان تبان على السواد، والمحتوى بيتزحزح بعيد عن الكاميرا/الشريط.
        runCatching {
            androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window, false)
            window.decorView.setBackgroundColor(android.graphics.Color.BLACK)
            val c = androidx.core.view.WindowCompat.getInsetsController(window, window.decorView)
            c.isAppearanceLightStatusBars = false
            c.isAppearanceLightNavigationBars = false
        }
        handlePermIntent(intent)
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(color = Color.Black, modifier = Modifier.fillMaxSize()) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .background(Color.Black)
                                .windowInsetsPadding(WindowInsets.safeDrawing)
                        ) {
                            TomaAppRoot()
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handlePermIntent(intent)
    }

    /** طلب إذن جاي من أكشن مباشر: بنطلبه هنا لأن أندرويد مايفتحش طلب إذن من خدمة. */
    private fun handlePermIntent(i: Intent?) {
        val perm = i?.getStringExtra("perm") ?: return
        i.removeExtra("perm")
        if (android.os.Build.VERSION.SDK_INT < 23) return
        if (checkSelfPermission(perm) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            TomaLog.line("PERM", "already", perm)
            return
        }
        TomaLog.line("PERM", "request", perm)
        runCatching { requestPermissions(arrayOf(perm), 71) }
            .onFailure { TomaLog.line("PERM", "request-failed", "${it.message ?: ""}") }
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 71) return
        val p = permissions.firstOrNull() ?: return
        val ok = grantResults.firstOrNull() == android.content.pm.PackageManager.PERMISSION_GRANTED
        TomaLog.line("PERM", if (ok) "granted" else "denied", p)
    }

    override fun onDestroy() {
        // singleTask: الرجوع من الإعدادات بيدمّر الشاشة — مش بنقفل المايك غير لو التطبيق بيتقفل فعلًا
        if (isFinishing) {
            com.tamer.toma.voice.VoiceLoop.stop("التطبيق اتقفل")
            VoiceController.shutdown()
        }
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // الحالة بتتقرا كل مرة ترجع للتطبيق — مفيش طريقة نعرف بيها غير كده.
        a11yTick.value = a11yTick.value + 1
        // شاشة البداية: خدمة الوصول بتتفعل من برّه التطبيق، فلازم نقراها كل رجوع
        onboardTick.value = onboardTick.value + 1
        // كيبورد تومة: لو متفعّل بس مش مختار بنختاره، والحالة بتتسجّل لو اتغيّرت.
        // من غيره الكتابة في WebView وCompose مش بتشتغل (ACTION_SET_TEXT بيرجّع true وكذب).
        runCatching { com.tamer.toma.input.TomaIme.prepare(this) }
            .onFailure { TomaLog.line("IME", "prepare-failed", (it.message ?: it.javaClass.simpleName).take(80)) }
        // pre-open: الجلسة بتفتح والتطبيق جه قدام، عشان الدوسة تسمع على طول.
        // المايك بيفضل مقفول لحد الدوسة، والجلسة المفتوحة من غير استخدام بتتقفل بحارس السكوت.
        com.tamer.toma.live.LiveSession.prewarm(this)
        // الفقاعة العايمة بتختفي والتطبيق في المقدمة: فقاعة الشاشة الرئيسية هي اللي بتظهر
        // فقاعة واحدة: نفس فقاعة الأوفرلاي هي فقاعة الشاشة الرئيسية، بتكبر لحجم البطل
        if (TomaAccessibilityService.instance == null) {
            TomaLog.line("BUBBLE", "fallback-in-app", "الأوفرلاي مش متصل — الفقاعة جوّه التطبيق")
        }
        if (Prefs.bubbleOn(this)) {
            TomaAccessibilityService.instance?.let {
                runCatching {
                    if (!com.tamer.toma.ui.OnboardingFlow.done.value) {
                        // شاشة البداية قدام: مفيش فقاعة عايمة فوقها
                        com.tamer.toma.access.BubbleController.setVisible(it, false)
                    } else if (com.tamer.toma.voice.VoiceRunner.state.value.let { s -> s.busy || s.phase == "act" }) {
                        // وقت التنفيذ الفقاعة بتظهر فوق التطبيق نفسه كمان — عشان يشوف «بنفذ» والرد
                        com.tamer.toma.access.BubbleController.setVisible(it, true)
                        com.tamer.toma.access.BubbleController.setHero(it, true)
                    } else if (settingsVisible.value) {
                        // الإعدادات قدام: مفيش فقاعة بطل فوق الصفحة
                        com.tamer.toma.access.BubbleController.setVisible(it, false)
                    } else {
                        com.tamer.toma.access.BubbleController.setVisible(it, true)
                        com.tamer.toma.access.BubbleController.setHero(it, true)
                    }
                }
            }
        }
    }

    override fun onStop() {
        // شبكة أمان: لو onPause اتأخر أو اتخطى، الفقاعة ترجع برضه
        if (Prefs.bubbleOn(this) && !isFinishing) {
            TomaAccessibilityService.instance?.let {
                runCatching {
                    com.tamer.toma.access.BubbleController.setHero(it, false)
                    com.tamer.toma.access.BubbleController.setVisible(it, true)
                }
            }
        }
        super.onStop()
    }

    override fun onPause() {
        // التطبيق راح ورا: الفقاعة العايمة بترجع زي ما كانت
        if (Prefs.bubbleOn(this)) {
            TomaAccessibilityService.instance?.let {
                runCatching {
                    com.tamer.toma.access.BubbleController.setHero(it, false)
                    com.tamer.toma.access.BubbleController.setVisible(it, true)
                }
            }
        }
        super.onPause()
    }
}

private val a11yTick = mutableStateOf(0)

/** بيتزوّد كل رجوع للتطبيق عشان شاشة البداية تقرا الصلاحيات من جديد. */
private val onboardTick = mutableStateOf(0)

/**
 * شاشة البداية أول مرة بس، وبعدها الرئيسية على طول.
 * «أعد الإعداد» من الإعدادات بيرجّعها تاني.
 */
@Composable
private fun TomaAppRoot() {
    val ctx = LocalContext.current
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        if (!loaded) {
            com.tamer.toma.ui.OnboardingFlow.load(ctx)
            loaded = true
        }
    }
    // البوابة على الحالة الحقيقية مش على علم «شوفتها مرة»: لو المايك وخدمة الوصول
    // والمفتاح موجودين، الرئيسية على طول. العلم بيمنع التكرار بس لما الحالة ناقصة فعلًا.
    val tick by onboardTick
    val ready = remember(tick, loaded) {
        val mic = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        val a11y = TomaAccessibilityService.isConnected()
        val key = Prefs.hasKey(ctx)
        mic && a11y && key
    }
    if (!ready) {
        OnboardingHost()
    } else {
        if (!com.tamer.toma.ui.OnboardingFlow.done.value) {
            LaunchedEffect(Unit) { com.tamer.toma.ui.OnboardingFlow.finish(ctx) }
        }
        TomaRoot()
    }
}

/** ربط شاشة البداية بالمنطق الموجود: المايك، خدمة الوصول، مفتاح جيمناي. */
@Composable
private fun OnboardingHost() {
    val ctx = LocalContext.current
    val tick by onboardTick
    val scope = rememberCoroutineScope()
    var keyChecking by remember { mutableStateOf(false) }
    var keyMessage by remember { mutableStateOf<String?>(null) }

    val micLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        TomaLog.line("ONBOARD", "mic", "granted=$granted")
        onboardTick.value = onboardTick.value + 1
    }

    // الفقاعة العايمة بتختفي طول ما شاشة البداية قدام: القطرة اللي في الشاشة هي الوحيدة
    LaunchedEffect(Unit) {
        TomaAccessibilityService.instance?.let {
            runCatching { com.tamer.toma.access.BubbleController.setVisible(it, false) }
        }
    }
    DisposableEffect(Unit) {
        onDispose {
            TomaAccessibilityService.instance?.let {
                runCatching {
                    if (Prefs.bubbleOn(ctx)) {
                        com.tamer.toma.access.BubbleController.setVisible(it, true)
                    }
                }
            }
        }
    }

    val micGranted = remember(tick) {
        ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
    }
    val a11yOn = remember(tick) { TomaAccessibilityService.isConnected() }
    val keySaved = remember(tick) { Prefs.hasKey(ctx) }

    TomaOnboardingScreen(
        micGranted = micGranted,
        accessibilityOn = a11yOn,
        keySaved = keySaved,
        keyChecking = keyChecking,
        keyMessage = keyMessage,
        onRequestMic = { micLauncher.launch(android.Manifest.permission.RECORD_AUDIO) },
        onAccessibilitySettings = {
            runCatching {
                ctx.startActivity(
                    Intent(android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        },
        onSaveKey = { typed ->
            if (!keyChecking) {
            keyChecking = true
            keyMessage = null
            scope.launch {
                when (val r = com.tamer.toma.ui.OnboardingFlow.checkKey(typed)) {
                    is com.tamer.toma.ui.OnboardingFlow.KeyCheck.Ok -> {
                        Prefs.setGeminiKey(ctx, typed)
                        keyMessage = null
                        TomaLog.line("ONBOARD", "key", "saved | ok")
                    }
                    is com.tamer.toma.ui.OnboardingFlow.KeyCheck.Rejected -> {
                        keyMessage = r.message
                        TomaLog.line("ONBOARD", "key", "rejected | ${r.message}")
                    }
                    is com.tamer.toma.ui.OnboardingFlow.KeyCheck.Unknown -> {
                        // مفيش نت: بنحفظه ومابنحبسوش في شاشة مالهاش مخرج، وبنقول له
                        Prefs.setGeminiKey(ctx, typed)
                        keyMessage = r.message
                        TomaLog.line("ONBOARD", "key", "saved-unverified | ${r.message}")
                    }
                }
                keyChecking = false
                onboardTick.value = onboardTick.value + 1
            }
            }
        },
        onDone = { com.tamer.toma.ui.OnboardingFlow.finish(ctx) },
        bubble = {
            com.tamer.toma.access.DropletBubble(
                state = com.tamer.toma.access.BubbleState.LISTENING,
                voiceAmp = 0.4f,
                flipped = false
            )
        }
    )
}

/** الشاشة اللي قدام دلوقتي: الرئيسية ولا الإعدادات. الفقاعة البطل للرئيسية بس. */
private val settingsVisible = mutableStateOf(false)

/**
 * الشاشة الرئيسية الجديدة (تصميم تومة) والإعدادات ورا زر «الإعدادات».
 * مفيش منطق هنا: نفس استدعاءات الجلسة والإعدادات اللي كانت في الشاشة القديمة.
 */
@Composable
private fun TomaRoot() {
    val ctx = LocalContext.current
    var showSettings by remember { mutableStateOf(false) }
    val vstate = VoiceRunner.state.value

    // ضغطة الفقاعة = نفس مسار التشغيل القديم بالحرف: إذن المايك وبعدها تبديل الجلسة
    val micPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) com.tamer.toma.voice.VoiceLoop.toggle(ctx)
    }

    // مركز فقاعة الشاشة الرئيسية في إحداثيات النافذة — بيتحدّث مع كل رسم
    var bubbleCenter by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    // وضع التحكم: نفس الإعداد المخزّن (Prefs.continuous) — مفيش حالة جديدة مخترعة
    var fullControl by remember { mutableStateOf(Prefs.continuous(ctx)) }

    // الحالة بتتقرا من حالة الجلسة الحالية نفسها
    val mood = when {
        vstate.busy || vstate.phase == "act" -> TomaMood.EXECUTING
        vstate.phase == "think" -> TomaMood.THINKING
        vstate.listening -> TomaMood.LISTENING
        else -> TomaMood.SLEEPING
    }

    BackHandler(enabled = showSettings) { showSettings = false }

    // الفقاعة البطل بتخص الشاشة الرئيسية بس. الإعدادات مفتوحة = الفقاعة تختفي،
    // وأول ما يرجع للرئيسية ترجع بحجم البطل — نفس النافذة، تغيير حالة بس.
    LaunchedEffect(showSettings) {
        settingsVisible.value = showSettings
        val svc = TomaAccessibilityService.instance ?: return@LaunchedEffect
        if (!Prefs.bubbleOn(ctx)) return@LaunchedEffect
        runCatching {
            if (showSettings) {
                com.tamer.toma.access.BubbleController.setVisible(svc, false)
            } else {
                com.tamer.toma.access.BubbleController.setVisible(svc, true)
                com.tamer.toma.access.BubbleController.setHero(svc, true)
            }
        }
    }

    // دخول الإعدادات: سلايد قصير + فيد. والرجوع عكسها بالظبط، مش قطع
    AnimatedContent(
        targetState = showSettings,
        modifier = Modifier.fillMaxSize(),
        transitionSpec = {
            val settingsIn = targetState
            val enter = slideInHorizontally(tween(280, easing = FastOutSlowInEasing)) {
                if (settingsIn) it else -it / 3
            } + fadeIn(tween(280))
            val exit = slideOutHorizontally(tween(280, easing = FastOutSlowInEasing)) {
                if (settingsIn) -it / 3 else it
            } + fadeOut(tween(200))
            enter togetherWith exit
        },
        label = "settings"
    ) { settings ->
    if (settings) {
        SettingsRoute(onBack = { showSettings = false })
    } else {
        TomaHomeScreen(
            mood = mood,
            amp = vstate.amp,
            overlayBubble = TomaAccessibilityService.instance != null,
            fullControl = fullControl,
            onBubbleTap = {
                val ok = androidx.core.content.ContextCompat.checkSelfPermission(
                    ctx, android.Manifest.permission.RECORD_AUDIO
                ) == android.content.pm.PackageManager.PERMISSION_GRANTED
                if (!ok) {
                    micPermLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
                } else {
                    com.tamer.toma.voice.VoiceLoop.toggle(ctx)
                }
            },
            onBubbleCenter = { x, y -> bubbleCenter = x.toInt() to y.toInt() },
            // الضغط على الفقاعة: نفس تبديل الجلسة، وبعد ما تصغر الفقاعة التطبيق بيخرج،
            // والفقاعة العايمة بتظهر في نفس النقطة اللي صغرت عندها
            onLeave = {
                val c = bubbleCenter
                val svc = TomaAccessibilityService.instance
                if (c != null && svc != null) {
                    runCatching { com.tamer.toma.access.BubbleController.placeAt(svc, c.first, c.second) }
                }
                (ctx as? android.app.Activity)?.moveTaskToBack(true)
            },
            onModeChange = { on ->
                fullControl = on
                Prefs.setContinuous(ctx, on)
            },
            onSettings = { showSettings = true }
        )
    }
    }
}

@Composable
private fun SettingsRoute(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick by a11yTick

    var geminiKey by remember { mutableStateOf("") }
    var keySet by remember { mutableStateOf(Prefs.hasKey(ctx)) }
    var bubbleOn by remember { mutableStateOf(Prefs.bubbleOn(ctx)) }
    var lastResult by remember { mutableStateOf("") }
    var selfTestBusy by remember { mutableStateOf(false) }
    var selfTestFile by remember { mutableStateOf<java.io.File?>(null) }
    // بصمة الصوت
    var voicePrintOn by remember { mutableStateOf(com.tamer.toma.voice.VoiceGate.isOn(ctx)) }
    var voiceEnrolled by remember { mutableStateOf(com.tamer.toma.voice.VoiceGate.hasProfile(ctx)) }
    var silentOut by remember { mutableStateOf(Prefs.silent(ctx)) }
    var flyingCursor by remember { mutableStateOf(Prefs.flyingCursor(ctx)) }
    var commands by remember { mutableStateOf(CommandLog.load(ctx)) }
    var logOpen by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }

    // تصميم بس (مش بيتخزن ومش بيغيّر حاجة): اللغة والصوت ويرد على النداء
    var language by remember { mutableStateOf(if (Prefs.language(ctx) == "en") 1 else 0) }
    var voiceTone by remember {
        mutableStateOf(
            com.tamer.toma.ui.TOMA_VOICES
                .indexOfFirst { it.name == Prefs.voice(ctx) }.coerceAtLeast(0)
        )
    }
    var wakeAnswer by remember { mutableStateOf(0) }

    val a11yOn = remember(tick) { TomaAccessibilityService.isConnected() }
    val vstate = VoiceRunner.state.value

    val micPermLauncher = androidx.activity.compose.rememberLauncherForActivityResult(
        contract = androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) com.tamer.toma.voice.VoiceLoop.toggle(ctx)
        else lastResult = "لازم إذن المايك عشان تكلّمني"
    }

    fun startListen() {
        if (androidx.core.content.ContextCompat.checkSelfPermission(
                ctx, android.Manifest.permission.RECORD_AUDIO
            ) != android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            micPermLauncher.launch(android.Manifest.permission.RECORD_AUDIO)
            return
        }
        com.tamer.toma.voice.VoiceLoop.toggle(ctx)
    }

    // نتيجة الأمر وقائمة آخر الأوامر تتحدّث من المسار الواحد
    androidx.compose.runtime.LaunchedEffect(vstate.lastSay) {
        if (vstate.lastSay.isNotBlank()) lastResult = vstate.lastSay
    }
    androidx.compose.runtime.LaunchedEffect(vstate.lastAt) {
        commands = CommandLog.load(ctx)
    }

    com.tamer.toma.ui.TomaSettingsScreen(
        accessibilityOn = a11yOn,
        controlMode = HomeMath.modeSlot(Prefs.continuous(ctx)),
        wakeAnswer = wakeAnswer,
        voiceTone = voiceTone,
        language = language,
        onControlMode = { Prefs.setContinuous(ctx, it == 0) },
        onWakeAnswer = { wakeAnswer = it },
        onVoiceTone = {
            voiceTone = it
            Prefs.setVoice(ctx, com.tamer.toma.ui.TOMA_VOICES[it.coerceIn(0, 3)].name)
        },
        onLanguage = {
            language = it
            Prefs.setLanguage(ctx, if (it == 0) "ar" else "en")
            // بيتطبق فورًا: إعادة إنشاء الشاشة باللغة الجديدة من غير ما التطبيق يتقفل
            (ctx as? android.app.Activity)?.recreate()
        },
        onSwapModel = { TomaLog.line("UI", "model-swap", "تصميم بس — مفيش تبديل موديل") },
        onResetOnboarding = { com.tamer.toma.ui.OnboardingFlow.reset(ctx) },
        voicePrintOn = voicePrintOn,
        voiceEnrolled = voiceEnrolled,
        onVoicePrintToggle = {
            com.tamer.toma.voice.VoiceGate.setOn(ctx, it)
            voicePrintOn = it
        },
        silentOut = silentOut,
        onSilentToggle = {
            Prefs.setSilent(ctx, it)
            silentOut = it
            TomaLog.line("UI", "silent-toggle", "on=$it")
        },
        flyingCursor = flyingCursor,
        onCursorToggle = {
            Prefs.setFlyingCursor(ctx, it)
            flyingCursor = it
            // النافذة بتتضاف/بتتشال على طول — من غير ما الخدمة تتفصل
            com.tamer.toma.access.FlyingDropletCursor.sync(ctx)
            TomaLog.line("CURSOR", "toggle", "on=$it")
        },
        onEnrolVoice = {
            scope.launch {
                TomaLog.line("VOICE", "enrol-start", "")
                com.tamer.toma.voice.VoiceGate.enrol(ctx)
                voiceEnrolled = com.tamer.toma.voice.VoiceGate.hasProfile(ctx)
                voicePrintOn = com.tamer.toma.voice.VoiceGate.isOn(ctx)
            }
        },
        accessibilityHint = if (a11yOn) "تومة تقدر تقرا الشاشة وتلمس بدالك."
        else "من غيرها تومة مش هتقدر تشوف الشاشة ولا تدوس. فعّلها من إعدادات أندرويد.",
        keySaved = keySet,
        modelLabel = Planner.modelLabel.value.ifBlank { "بيتحدد أول أمر" },
        bubbleOn = bubbleOn,
        listening = vstate.listening,
        heard = vstate.heard,
        lastResult = lastResult,
        commands = commands.map {
            com.tamer.toma.ui.TomaCommandRow(it.request, "${time(it.ts)} · ${it.result}", it.ok)
        },
        selfTestBusy = selfTestBusy,
        selfTestReady = selfTestFile != null,
        onBack = onBack,
        imeOn = runCatching { com.tamer.toma.input.TomaIme.isEnabled(ctx) }.getOrDefault(false),
        onAccessibilitySettings = {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        },
        onImeSettings = {
            runCatching {
                ctx.startActivity(
                    Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        },
        onChangeKey = { k ->
            if (k.isBlank()) {
                lastResult = "اكتب المفتاح الأول"
            } else {
                Prefs.setGeminiKey(ctx, k)
                geminiKey = ""
                keySet = Prefs.hasKey(ctx)
                lastResult = "المفتاح اتحفظ مشفّر ✓"
            }
        },
        onKeyEdit = { geminiKey = it },
        onCheckKey = {
            lastResult = "بفحص المفتاح..."
            scope.launch {
                val r = withContext(kotlinx.coroutines.Dispatchers.IO) { Planner.checkKey(ctx) }
                lastResult = r
            }
        },
        onBubbleToggle = { on ->
            bubbleOn = on
            Prefs.setBubble(ctx, on)
            val svc = TomaAccessibilityService.instance
            if (svc != null) {
                // وهي في المقدمة مش بنعرضها: بتظهر لوحدها لما التطبيق يروح ورا (onPause)
                if (!on) com.tamer.toma.access.BubbleController.hide(svc)
            }
        },
        onListenToggle = { startListen() },
        onTestMic = {
            if (!selfTestBusy) {
                selfTestBusy = true
                lastResult = "بسجّل ٥ ثواني…"
                Thread {
                    val f = com.tamer.toma.voice.MicSelfTest.record(ctx)
                    selfTestFile = f
                    selfTestBusy = false
                    lastResult = if (f == null) "الاختبار فشل — شوف اللوج"
                    else "التسجيل جاهز: ${f.name}"
                }.start()
            }
        },
        onPlaySelfTest = { selfTestFile?.let { com.tamer.toma.voice.MicSelfTest.play(ctx, it) } },
        onShareSelfTest = { selfTestFile?.let { com.tamer.toma.voice.MicSelfTest.share(ctx, it) } },
        onRunCommand = { text ->
            var ran = false
            if (text.isNotBlank() && !vstate.busy) {
                // لو كتب مفتاح في الخانة ونسي يحفظه، بنحفظه هنا بدل ما نفشل بعدين
                if (geminiKey.isNotBlank()) {
                    Prefs.setGeminiKey(ctx, geminiKey)
                    geminiKey = ""
                    keySet = Prefs.hasKey(ctx)
                }
                when {
                    !keySet -> lastResult = "مفيش مفتاح Gemini — اكتبه فوق واضغط «تغيير المفتاح»"
                    !TomaAccessibilityService.isConnected() ->
                        lastResult = "خدمة الوصول مقفولة — دوس «إعدادات الوصول» وفعّلها من إعدادات أندرويد"
                    else -> {
                        VoiceRunner.run(ctx, text.trim())
                        ran = true
                    }
                }
            }
            ran
        },
        onOpenLog = {
            logText = TomaLog.dump(ctx).ifBlank { "(اللوج فاضي — نفّذ أمر الأول)" }
            logOpen = true
        },
        onTestMotion = {
            runCatching { ctx.startActivity(Intent(ctx, TestActivity::class.java)) }
                .onFailure { lastResult = "مقدرتش أفتح شاشة الاختبار" }
        },
    )

    if (logOpen) {
        AlertDialog(
            onDismissRequest = { logOpen = false },
            title = { Text("لوج التطوير — مؤقت", fontSize = 16.sp) },
            text = {
                Column {
                    Text(
                        "ده لوج مؤقت للتطوير وهيتشال قبل النسخة النهائية. مفيش مفتاح متسجّل فيه.",
                        fontSize = 11.sp, color = Soft
                    )
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth().height(380.dp)) {
                        SelectionContainer {
                            Text(
                                logText,
                                fontSize = 10.sp,
                                fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace,
                                modifier = Modifier.verticalScroll(rememberScrollState())
                            )
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { TomaLog.share(ctx) }) { Text("مشاركة") }
            },
            dismissButton = {
                Row {
                    TextButton(onClick = {
                        val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                        cm?.setPrimaryClip(android.content.ClipData.newPlainText("toma-log", logText))
                    }) { Text("نسخ") }
                    TextButton(onClick = {
                        TomaLog.clear()
                        com.tamer.toma.data.CrashStore.clear(ctx)
                        logText = ""
                        logOpen = false
                    }) { Text("مسح", color = Bad) }
                    TextButton(onClick = { logOpen = false }) { Text("قفل") }
                }
            }
        )
    }
}

private fun time(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))
