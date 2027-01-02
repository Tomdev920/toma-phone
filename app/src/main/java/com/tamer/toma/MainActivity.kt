package com.tamer.toma

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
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
import com.tamer.toma.access.TomaAccessibilityService
import com.tamer.toma.data.CommandLog
import com.tamer.toma.data.Planner
import com.tamer.toma.data.TomaLog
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handlePermIntent(intent)
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Surface(color = Bg, modifier = Modifier.fillMaxSize()) {
                        TomaRoot()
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
    }
}

private val a11yTick = mutableStateOf(0)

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

    if (showSettings) {
        SettingsScreen(onBack = { showSettings = false })
    } else {
        TomaHomeScreen(
            mood = mood,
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
            onModeChange = { on ->
                fullControl = on
                Prefs.setContinuous(ctx, on)
            },
            onSettings = { showSettings = true }
        )
    }
}

@Composable
private fun SettingsScreen(onBack: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val tick by a11yTick

    var geminiKey by remember { mutableStateOf("") }
    var keySet by remember { mutableStateOf(Prefs.hasKey(ctx)) }
    var bubbleOn by remember { mutableStateOf(Prefs.bubbleOn(ctx)) }

    var command by remember { mutableStateOf("") }
    var lastResult by remember { mutableStateOf("") }
    var selfTestBusy by remember { mutableStateOf(false) }
    var selfTestFile by remember { mutableStateOf<java.io.File?>(null) }
    var commands by remember { mutableStateOf(CommandLog.load(ctx)) }
    var logOpen by remember { mutableStateOf(false) }
    var logText by remember { mutableStateOf("") }

    val a11yOn = remember(tick) { TomaAccessibilityService.isConnected() }
    val vstate = VoiceRunner.state.value
    val busy = vstate.busy
    val listening = vstate.listening
    val heard = vstate.heard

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

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { onBack() }) { Text("رجوع", color = AccentDeep, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.weight(1f))
            Text("الإعدادات", fontSize = 16.sp, fontWeight = FontWeight.Bold, color = Ink)
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(56.dp))
        }
        Spacer(Modifier.height(10.dp))
        Text("تومة", fontSize = 34.sp, fontWeight = FontWeight.Bold, color = Ink)
        Text(
            "بتشوف الشاشة وتنفّذ طلبك — مش بتخمّن",
            fontSize = 14.sp, color = Soft, textAlign = TextAlign.Center
        )
        Spacer(Modifier.height(20.dp))

        // ---- حالة خدمة الوصول ----
        A11yCard()
        Spacer(Modifier.height(14.dp))

        // ---- المفتاح: أول حاجة وأهم حاجة ----
        SectionCard(if (keySet) "المفتاح" else "حط مفتاح Gemini عشان نبدأ") {
            OutlinedTextField(
                value = geminiKey,
                onValueChange = { geminiKey = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(if (keySet) "مفتاح جديد (لو عايز تغيّره)" else "Gemini API key") },
                singleLine = true,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(8.dp))
            Button(
                onClick = {
                    if (geminiKey.isBlank()) {
                        lastResult = "اكتب المفتاح الأول"
                    } else {
                        Prefs.setGeminiKey(ctx, geminiKey)
                        geminiKey = ""
                        keySet = Prefs.hasKey(ctx)
                        lastResult = "المفتاح اتحفظ مشفّر ✓"
                    }
                },
                modifier = Modifier.fillMaxWidth().height(50.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = AccentDeep, contentColor = Color.White)
            ) { Text(if (keySet) "تغيير المفتاح" else "حفظ المفتاح", fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(6.dp))
            Text(
                if (keySet) "مفتاح محفوظ ✓ (مشفّر على الجهاز)" else "لسه مفيش مفتاح محفوظ",
                color = if (keySet) Good else Bad,
                fontSize = 12.sp
            )
            val modelName = Planner.modelLabel.value
            Text(
                if (modelName.isBlank()) "الموديل: بيتحدد أول أمر" else "الموديل: $modelName",
                color = Soft,
                fontSize = 12.sp
            )
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = {
                    lastResult = "بفحص المفتاح..."
                    scope.launch {
                        val r = withContext(kotlinx.coroutines.Dispatchers.IO) { Planner.checkKey(ctx) }
                        lastResult = r
                    }
                },
                modifier = Modifier.fillMaxWidth().height(46.dp),
                shape = RoundedCornerShape(14.dp)
            ) { Text("افحص المفتاح", color = AccentDeep, fontWeight = FontWeight.Bold) }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("الفقاعة العايمة", color = Ink, modifier = Modifier.weight(1f))
                Switch(
                    checked = bubbleOn,
                    onCheckedChange = { on ->
                        bubbleOn = on
                        Prefs.setBubble(ctx, on)
                        val svc = TomaAccessibilityService.instance
                        if (svc != null) {
                            if (on) com.tamer.toma.access.BubbleController.show(svc)
                            else com.tamer.toma.access.BubbleController.hide(svc)
                        }
                    }
                )
            }
        }

        Spacer(Modifier.height(14.dp))

        // ---- الأمر ----
        SectionCard("قولّها تعمل إيه") {
            // الزرار الصوتي: بيسمع بالمصري، بيعرض اللي سمعه، وبعدها ينفّذ.
            Button(
                onClick = { startListen() },
                modifier = Modifier.fillMaxWidth().height(52.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (listening) Bad else AccentDeep,
                    contentColor = Color.White
                )
            ) {
                Text(
                    if (listening) "بسمع... دوس توقف" else "اتكلم — وبعدها يفضل سامع",
                    fontWeight = FontWeight.Bold
                )
            }
            if (heard.isNotBlank()) {
                Spacer(Modifier.height(6.dp))
                Text("سمعت: «$heard»", color = Soft, fontSize = 13.sp)
            }
            Spacer(Modifier.height(8.dp))
            // اختبار المايك: ٥ ثواني تتسجل في ملف يتسمع — يفرّق بين مايك ميت وجلسة ميتة
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        if (selfTestBusy) return@OutlinedButton
                        selfTestBusy = true
                        lastResult = "بسجّل ٥ ثواني…"
                        Thread {
                            val f = com.tamer.toma.voice.MicSelfTest.record(ctx)
                            selfTestFile = f
                            selfTestBusy = false
                            lastResult = if (f == null) "الاختبار فشل — شوف اللوج"
                            else "التسجيل جاهز: ${f.name}"
                        }.start()
                    },
                    modifier = Modifier.weight(1f)
                ) { Text(if (selfTestBusy) "بسجّل…" else "اختبر المايك") }
                selfTestFile?.let { f ->
                    OutlinedButton(
                        onClick = { com.tamer.toma.voice.MicSelfTest.play(ctx, f) },
                        modifier = Modifier.weight(1f)
                    ) { Text("اسمّعه") }
                    OutlinedButton(
                        onClick = { com.tamer.toma.voice.MicSelfTest.share(ctx, f) },
                        modifier = Modifier.weight(1f)
                    ) { Text("ابعته") }
                }
            }
            Spacer(Modifier.height(10.dp))
            OutlinedTextField(
                value = command,
                onValueChange = { command = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("مثال: افتح يوتيوب واعمل سكرول تحت") },
                minLines = 2,
                shape = RoundedCornerShape(14.dp)
            )
            Spacer(Modifier.height(10.dp))
            Button(
                onClick = {
                    if (command.isBlank() || busy) return@Button
                    // لو كتب مفتاح في الخانة ونسي يحفظه، بنحفظه هنا بدل ما نفشل بعدين
                    if (geminiKey.isNotBlank()) {
                        Prefs.setGeminiKey(ctx, geminiKey)
                        geminiKey = ""
                        keySet = Prefs.hasKey(ctx)
                    }
                    if (!keySet) {
                        lastResult = "مفيش مفتاح Gemini — اكتبه فوق واضغط «حفظ المفتاح»"
                        return@Button
                    }
                    if (!TomaAccessibilityService.isConnected()) {
                        lastResult = "خدمة الوصول مقفولة — دوس «فعّل خدمة تومة» فوق وفعّلها من إعدادات أندرويد"
                        return@Button
                    }
                    VoiceRunner.run(ctx, command.trim())
                    command = ""
                },
                enabled = !busy,
                modifier = Modifier.fillMaxWidth().height(54.dp),
                shape = RoundedCornerShape(14.dp),
                colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color.White)
            ) {
                if (busy) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp
                    )
                    Spacer(Modifier.width(10.dp))
                }
                Text(if (busy) "بتنفّذ..." else "نفّذ", fontWeight = FontWeight.Bold)
            }
            if (lastResult.isNotBlank()) {
                Spacer(Modifier.height(10.dp))
                Text(lastResult, color = Ink, fontSize = 14.sp)
            }
        }

        Spacer(Modifier.height(14.dp))

        // ---- آخر الأوامر ----
        SectionCard("آخر الأوامر") {
            if (commands.isEmpty()) {
                Text("لسه مفيش أوامر.", color = Soft, fontSize = 13.sp)
            } else {
                commands.take(10).forEach { c ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
                        Text(c.request, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${time(c.ts)} · ${c.result}",
                            color = if (c.ok) Good else Bad,
                            fontSize = 12.sp
                        )
                        HorizontalDivider(color = Line, modifier = Modifier.padding(top = 6.dp))
                    }
                }
            }
        }

        Spacer(Modifier.height(10.dp))

        // ---- لوج التطوير (مؤقت) ----
        OutlinedButton(
            onClick = {
                logText = TomaLog.dump(ctx).ifBlank { "(اللوج فاضي — نفّذ أمر الأول)" }
                logOpen = true
            },
            modifier = Modifier.fillMaxWidth().height(48.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("لوج التطوير (مؤقت)", color = Soft, fontWeight = FontWeight.Bold) }

        Spacer(Modifier.height(8.dp))
        OutlinedButton(
            onClick = {
                runCatching {
                    ctx.startActivity(Intent(ctx, TestActivity::class.java))
                }.onFailure { lastResult = "مقدرتش أفتح شاشة الاختبار" }
            },
            modifier = Modifier.fillMaxWidth().height(44.dp),
            shape = RoundedCornerShape(14.dp)
        ) { Text("اختبار الحركة", color = Soft, fontSize = 12.sp) }

        Spacer(Modifier.height(24.dp))
    }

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
                TextButton(onClick = {
                    TomaLog.share(ctx)
                }) { Text("مشاركة") }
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

@Composable
private fun A11yCard() {
    val ctx = LocalContext.current
    val on = TomaAccessibilityService.isConnected()
    Surface(
        color = Card,
        shape = RoundedCornerShape(20.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(10.dp)
                        .background(if (on) Good else Bad, RoundedCornerShape(999.dp))
                )
                Spacer(Modifier.width(8.dp))
                Text(
                    if (on) "خدمة الوصول شغالة" else "خدمة الوصول مقفولة",
                    color = Ink, fontWeight = FontWeight.Bold, fontSize = 15.sp
                )
            }
            Spacer(Modifier.height(6.dp))
            Text(
                if (on) "تومة تقدر تقرا الشاشة وتلمس بدالك."
                else "من غيرها تومة مش هتقدر تشوف الشاشة ولا تدوس. فعّلها من إعدادات أندرويد.",
                color = Soft, fontSize = 13.sp
            )
            Spacer(Modifier.height(10.dp))
            OutlinedButton(
                onClick = {
                    runCatching {
                        ctx.startActivity(
                            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                },
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp)
            ) { Text(if (on) "إعدادات الوصول" else "فعّل خدمة تومة", color = AccentDeep, fontWeight = FontWeight.Bold) }
        }
    }
}

@Composable
private fun SectionCard(title: String, content: @Composable ColumnScope.() -> Unit) {
    Surface(
        color = Card,
        shape = RoundedCornerShape(20.dp),
        border = androidx.compose.foundation.BorderStroke(1.dp, Line),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(title, color = Ink, fontWeight = FontWeight.Bold, fontSize = 16.sp)
            Spacer(Modifier.height(10.dp))
            content()
        }
    }
}

@Composable
private fun Field(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        modifier = Modifier.fillMaxWidth(),
        label = { Text(label) },
        singleLine = true,
        shape = RoundedCornerShape(14.dp)
    )
    Spacer(Modifier.height(8.dp))
}

private fun time(ts: Long): String =
    SimpleDateFormat("HH:mm", Locale.US).format(Date(ts))
