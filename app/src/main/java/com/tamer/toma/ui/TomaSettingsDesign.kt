package com.tamer.toma.ui

// تصميم صفحة الإعدادات فقط — لا منطق هنا.
// كل عنصر يخرج كحدث، والحالة تأتي من الخارج.

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.tamer.toma.R

object TomaSettingsTokens {
    val Bg = Color(0xFF000000)
    val Row = Color(0xFF1A1A1A)
    val Ink = Color(0xFFFFFFFF)
    val Soft = Color(0xFF9A9A9A)
    val Amber = Color(0xFFB4622D)      // برتقالي عنبري هادي
    val AmberText = Color(0xFFD9824A)
    val Good = Color(0xFF2E7D4F)
    val Bad = Color(0xFFB3261E)
    // نفس خطوط الشاشة الرئيسية: Changa ExtraBold للعناوين، IBM Plex Sans Arabic للباقي
    val Wordmark: FontFamily = FontFamily(Font(R.font.changa_extrabold, FontWeight(800)))
    val Body: FontFamily = FontFamily(
        Font(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
        Font(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    )
}

/** سطر في «آخر الأوامر» — جاهز للعرض، مفيش منطق هنا. */
data class TomaCommandRow(val title: String, val meta: String, val ok: Boolean)

/** الأصوات الأربعة: اسم الشخصية ووصفها بكلمة. عرض بس — مفيش تشغيل ولا تغيير للجلسة. */
data class TomaVoice(val name: String, val hint: String)

val TOMA_VOICES = listOf(
    TomaVoice("Leda", "شبابية"),
    TomaVoice("Kore", "حازمة"),
    TomaVoice("Sulafat", "دافية"),
    TomaVoice("Achird", "ودود"),
)

val TOMA_LANGUAGES = listOf("عربي", "إنجليزي")

@Composable
fun TomaSettingsScreen(
    accessibilityOn: Boolean,
    accessibilityHint: String,
    keySaved: Boolean,
    modelLabel: String,
    bubbleOn: Boolean,
    listening: Boolean,
    heard: String,
    lastResult: String,
    commands: List<TomaCommandRow>,
    selfTestBusy: Boolean,
    selfTestReady: Boolean,
    fullControl: Boolean,
    language: Int,
    voice: Int,
    respondOn: Boolean,
    onBack: () -> Unit,
    onAccessibilitySettings: () -> Unit,
    onChangeKey: (String) -> Unit,
    onKeyEdit: (String) -> Unit,
    onCheckKey: () -> Unit,
    onBubbleToggle: (Boolean) -> Unit,
    onListenToggle: () -> Unit,
    onTestMic: () -> Unit,
    onPlaySelfTest: () -> Unit,
    onShareSelfTest: () -> Unit,
    onRunCommand: (String) -> Boolean,
    onOpenLog: () -> Unit,
    onTestMotion: () -> Unit,
    onModeChange: (Boolean) -> Unit,
    onLanguage: (Int) -> Unit,
    onVoice: (Int) -> Unit,
    onRespondToggle: (Boolean) -> Unit,
) {
    var newKey by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    var tab by remember { mutableIntStateOf(0) }   // ٠ = شخصيتها، ١ = صلاحياتها

    Column(
        Modifier.fillMaxSize().background(TomaSettingsTokens.Bg).padding(20.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("الإعدادات", color = TomaSettingsTokens.Ink, fontSize = 24.sp,
                fontFamily = TomaSettingsTokens.Wordmark, fontWeight = FontWeight(800))
            Text("رجوع", color = TomaSettingsTokens.Soft, fontSize = 15.sp,
                fontFamily = TomaSettingsTokens.Body,
                modifier = Modifier.clickable { onBack() })
        }
        Spacer(Modifier.height(18.dp))
        // التبويبين
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(20.dp)) {
            TabTitle("شخصيتها", tab == 0) { tab = 0 }
            TabTitle("صلاحياتها", tab == 1) { tab = 1 }
        }
        Spacer(Modifier.height(6.dp))
        Box(Modifier.fillMaxWidth().height(2.dp).clip(RoundedCornerShape(2.dp))
            .background(TomaSettingsTokens.Row)) {
            val f by androidx.compose.animation.core.animateFloatAsState(
                targetValue = if (tab == 0) 1f else 0f,
                animationSpec = tween(240, easing = FastOutSlowInEasing),
                label = "tabline"
            )
            Box(
                Modifier.fillMaxHeight().fillMaxWidth(0.5f)
                    .offset(x = if (tab == 0) 0.dp else 0.dp)
                    .background(TomaSettingsTokens.Amber)
            )
        }
        Spacer(Modifier.height(14.dp))

        AnimatedContent(
            targetState = tab,
            modifier = Modifier.fillMaxSize(),
            transitionSpec = { fadeIn(tween(180)) togetherWith fadeOut(tween(120)) },
            label = "tab"
        ) { which ->
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                if (which == 0) {
                    PersonalityTab(
                        modelLabel = modelLabel,
                        fullControl = fullControl,
                        respondOn = respondOn,
                        voice = voice,
                        bubbleOn = bubbleOn,
                        language = language,
                        onModeChange = onModeChange,
                        onRespondToggle = onRespondToggle,
                        onVoice = onVoice,
                        onBubbleToggle = onBubbleToggle,
                        onLanguage = onLanguage,
                    )
                } else {
                    PermissionsTab(
                        accessibilityOn = accessibilityOn,
                        accessibilityHint = accessibilityHint,
                        keySaved = keySaved,
                        modelLabel = modelLabel,
                        listening = listening,
                        heard = heard,
                        lastResult = lastResult,
                        commands = commands,
                        selfTestBusy = selfTestBusy,
                        selfTestReady = selfTestReady,
                        newKey = newKey,
                        command = command,
                        onNewKey = { newKey = it; onKeyEdit(it) },
                        onCommand = { command = it },
                        onAccessibilitySettings = onAccessibilitySettings,
                        onChangeKey = { onChangeKey(newKey) },
                        onCheckKey = onCheckKey,
                        onListenToggle = onListenToggle,
                        onTestMic = onTestMic,
                        onPlaySelfTest = onPlaySelfTest,
                        onShareSelfTest = onShareSelfTest,
                        onRunCommand = { if (onRunCommand(command)) command = "" },
                        onOpenLog = onOpenLog,
                        onTestMotion = onTestMotion,
                    )
                }
            }
        }
    }
}

// ---------- التبويبات ----------

@Composable
private fun TabTitle(label: String, active: Boolean, onTap: () -> Unit) {
    val color by animateColorAsState(
        targetValue = if (active) TomaSettingsTokens.Ink else TomaSettingsTokens.Soft,
        animationSpec = tween(200),
        label = "tabcolor"
    )
    Text(
        label, color = color, fontSize = 26.sp,
        fontFamily = TomaSettingsTokens.Wordmark, fontWeight = FontWeight(800),
        modifier = Modifier.clickable { onTap() }
    )
}

// ---------- شخصيتها ----------

@Composable
private fun PersonalityTab(
    modelLabel: String,
    fullControl: Boolean,
    respondOn: Boolean,
    voice: Int,
    bubbleOn: Boolean,
    language: Int,
    onModeChange: (Boolean) -> Unit,
    onRespondToggle: (Boolean) -> Unit,
    onVoice: (Int) -> Unit,
    onBubbleToggle: (Boolean) -> Unit,
    onLanguage: (Int) -> Unit,
) {
    // العقل
    SectionLabel("العقل")
    Card {
        Text("الموديل: $modelLabel", color = TomaSettingsTokens.Ink, fontSize = 16.sp,
            fontFamily = TomaSettingsTokens.Body)
    }

    // التحكم
    SectionLabel("التحكم")
    TomaSegmented(
        options = HomeMath.MODE_LABELS,
        selected = HomeMath.modeSlot(fullControl),
        onSelect = { onModeChange(it == 0) },
        fontFamily = TomaSettingsTokens.Body,
        track = TomaSettingsTokens.Row
    )

    // يرد على النداء
    SectionLabel("يرد على النداء")
    TomaSegmented(
        options = listOf("مفعّل", "مقفول"),
        selected = if (respondOn) 0 else 1,
        onSelect = { onRespondToggle(it == 0) },
        fontFamily = TomaSettingsTokens.Body,
        track = TomaSettingsTokens.Row
    )

    // الصوت
    SectionLabel("الصوت")
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TOMA_VOICES.forEachIndexed { i, v ->
            VoiceRow(v, i == voice) { onVoice(i) }
        }
    }

    // الفقاعة العايمة
    SectionLabel("الفقاعة العايمة")
    Card {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween,
            Alignment.CenterVertically) {
            Text("تظهر فوق أي تطبيق", color = TomaSettingsTokens.Ink, fontSize = 16.sp,
                fontFamily = TomaSettingsTokens.Body)
            Switch(bubbleOn, onBubbleToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = TomaSettingsTokens.Amber))
        }
    }

    // اللغة (آخر واحد)
    SectionLabel("اللغة")
    TomaSegmented(
        options = TOMA_LANGUAGES,
        selected = language,
        onSelect = onLanguage,
        fontFamily = TomaSettingsTokens.Body,
        track = TomaSettingsTokens.Row
    )
}

@Composable
private fun VoiceRow(v: TomaVoice, active: Boolean, onTap: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(TomaSettingsTokens.Row).clickable { onTap() }
            .padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            Modifier.size(18.dp).clip(CircleShape)
                .background(
                    if (active) TomaSettingsTokens.Amber
                    else Color.Transparent
                )
        ) {
            if (active) {
                Box(
                    Modifier.fillMaxSize().padding(5.dp).clip(CircleShape)
                        .background(Color.White)
                )
            }
        }
        Spacer(Modifier.width(12.dp))
        Text(v.name, color = TomaSettingsTokens.Ink, fontSize = 16.sp,
            fontFamily = TomaSettingsTokens.Body)
        Spacer(Modifier.width(8.dp))
        Text(v.hint, color = TomaSettingsTokens.Soft, fontSize = 14.sp,
            fontFamily = TomaSettingsTokens.Body)
    }
}

// ---------- صلاحياتها ----------

@Composable
private fun PermissionsTab(
    accessibilityOn: Boolean,
    accessibilityHint: String,
    keySaved: Boolean,
    modelLabel: String,
    listening: Boolean,
    heard: String,
    lastResult: String,
    commands: List<TomaCommandRow>,
    selfTestBusy: Boolean,
    selfTestReady: Boolean,
    newKey: String,
    command: String,
    onNewKey: (String) -> Unit,
    onCommand: (String) -> Unit,
    onAccessibilitySettings: () -> Unit,
    onChangeKey: () -> Unit,
    onCheckKey: () -> Unit,
    onListenToggle: () -> Unit,
    onTestMic: () -> Unit,
    onPlaySelfTest: () -> Unit,
    onShareSelfTest: () -> Unit,
    onRunCommand: () -> Unit,
    onOpenLog: () -> Unit,
    onTestMotion: () -> Unit,
) {
    // خدمة الوصول
    PermissionRow(
        title = "خدمة الوصول",
        desc = accessibilityHint.ifBlank {
            if (accessibilityOn) "شغالة" else "واقفة"
        },
        action = "افتح",
        onAction = onAccessibilitySettings,
        status = if (accessibilityOn) TomaSettingsTokens.Good else TomaSettingsTokens.Bad
    )

    // المفتاح
    PermissionRow(
        title = "المفتاح",
        desc = (if (keySaved) "مفتاح محفوظ ✓ (مشفّر على الجهاز)" else "لسه مفيش مفتاح محفوظ") +
            " · الموديل: $modelLabel",
        action = "افحص",
        onAction = onCheckKey
    )
    Field(newKey, "مفتاح جديد (لو عايز تغيّره)", onNewKey)
    PillButton("تغيير المفتاح", true, onChangeKey)

    // قولها تعمل إيه
    PermissionRow(
        title = "قولها تعمل إيه",
        desc = if (heard.isNotBlank()) "سمعت: «$heard»" else "اتكلم وهي تنفّذ",
        action = if (listening) "توقف" else "اتكلم",
        onAction = onListenToggle
    )
    PillButton(if (selfTestBusy) "بسجّل…" else "اختبر المايك", false, onTestMic)
    if (selfTestReady) {
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
            Box(Modifier.weight(1f)) { PillButton("اسمّعه", false, onPlaySelfTest) }
            Box(Modifier.weight(1f)) { PillButton("ابعته", false, onShareSelfTest) }
        }
    }
    Field(command, "مثال: افتح يوتيوب واعمل سكرول تحت", onCommand)
    PillButton("نفّذ", true, onRunCommand)

    // آخر الأوامر
    PermissionRow(
        title = "آخر الأوامر",
        desc = lastResult.ifBlank { "لسه مفيش أوامر." },
        action = null,
        onAction = {}
    )
    if (commands.isNotEmpty()) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            commands.forEach { c ->
                Column(Modifier.fillMaxWidth()) {
                    Text(c.title, color = TomaSettingsTokens.Ink, fontSize = 16.sp,
                        fontFamily = TomaSettingsTokens.Body)
                    Text(c.meta,
                        color = if (c.ok) TomaSettingsTokens.Good else TomaSettingsTokens.Bad,
                        fontSize = 14.sp, fontFamily = TomaSettingsTokens.Body)
                }
            }
        }
    }

    // لوج التطوير
    PermissionRow(
        title = "لوج التطوير",
        desc = "مؤقت — بيتشال قبل النسخة النهائية",
        action = "افتح",
        onAction = onOpenLog
    )

    // اختبار الحركة
    PermissionRow(
        title = "اختبار الحركة",
        desc = "شاشة تجربة التنفيذ",
        action = "شغّل",
        onAction = onTestMotion
    )
}

@Composable
private fun PermissionRow(
    title: String,
    desc: String,
    action: String?,
    onAction: () -> Unit,
    status: Color? = null,
) {
    Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween,
        Alignment.CenterVertically) {
        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
            if (status != null) {
                Box(Modifier.size(8.dp).clip(CircleShape).background(status))
                Spacer(Modifier.width(8.dp))
            }
            Column {
                Text(title, color = TomaSettingsTokens.Ink, fontSize = 16.sp,
                    fontFamily = TomaSettingsTokens.Body)
                if (desc.isNotBlank()) {
                    Text(desc, color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                        fontFamily = TomaSettingsTokens.Body)
                }
            }
        }
        if (action != null) {
            Spacer(Modifier.width(10.dp))
            Text(action, color = TomaSettingsTokens.AmberText, fontSize = 15.sp,
                fontFamily = TomaSettingsTokens.Body,
                modifier = Modifier.clickable { onAction() })
        }
    }
}

// ---------- عناصر مشتركة ----------

@Composable
private fun Card(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(TomaSettingsTokens.Row).padding(16.dp)
    ) { content() }
}

@Composable
private fun SectionLabel(t: String) =
    Text(t, color = TomaSettingsTokens.Soft, fontSize = 14.sp,
        fontFamily = TomaSettingsTokens.Body)

@Composable
private fun Field(v: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(v, onChange, Modifier.fillMaxWidth(),
        placeholder = { Text(hint, color = TomaSettingsTokens.Soft,
            fontFamily = TomaSettingsTokens.Body) },
        shape = RoundedCornerShape(20.dp),
        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = TomaSettingsTokens.Body),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TomaSettingsTokens.Ink,
            unfocusedTextColor = TomaSettingsTokens.Ink,
            focusedBorderColor = TomaSettingsTokens.AmberText,
            unfocusedBorderColor = TomaSettingsTokens.Row,
            focusedContainerColor = TomaSettingsTokens.Row,
            unfocusedContainerColor = TomaSettingsTokens.Row))
}

@Composable
private fun PillButton(label: String, filled: Boolean,
                       onTap: () -> Unit, danger: Boolean = false) {
    Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
        .background(when {
            danger -> TomaSettingsTokens.Bad
            filled -> TomaSettingsTokens.Amber
            else -> TomaSettingsTokens.Row })
        .clickable { onTap() }.padding(vertical = 14.dp),
        contentAlignment = Alignment.Center) {
        Text(label, fontSize = 16.sp, fontFamily = TomaSettingsTokens.Body,
            color = if (filled || danger) Color.White
                    else TomaSettingsTokens.AmberText)
    }
}
