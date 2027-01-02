package com.tamer.toma.ui

// تصميم صفحة الإعدادات كامل — لا منطق هنا.
// تبويبا «شخصيتها» و«صلاحياتها» فوق، سلايدر فخم، قائمة هادية.
// كل عنصر يخرج كحدث، والحالة تأتي من الخارج.

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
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
    val Bar = Color(0xFF1C1C1E)
    val Ink = Color(0xFFFFFFFF)
    val Soft = Color(0xFF9A9A9A)
    val Amber = Color(0xFFB4622D)
    val AmberText = Color(0xFFD9824A)
    val Good = Color(0xFF2E7D4F)
    val Bad = Color(0xFFB3261E)
    val TabSize = 26.sp
    val Wordmark: FontFamily = FontFamily(Font(R.font.changa_extrabold, FontWeight(800)))
    val Body: FontFamily = FontFamily(
        Font(R.font.ibm_plex_sans_arabic, FontWeight.Normal),
        Font(R.font.ibm_plex_sans_arabic_semibold, FontWeight.SemiBold),
    )
}

/** سطر في «آخر الأوامر» — جاهز للعرض، مفيش منطق هنا. */
data class TomaCommandRow(val title: String, val meta: String, val ok: Boolean)

/**
 * الأصوات الأربعة: كل نغمة باسم شخصية Gemini ووصفها.
 * ترتيب النغمات بتاعه: عميق، ثابت، واثق، خفيف. عرض بس — مفيش تشغيل ولا تغيير للجلسة.
 */
data class TomaVoice(val tone: String, val name: String, val hint: String)

val TOMA_VOICES = listOf(
    TomaVoice("عميق", "Charon", "صوت راجل غميق"),
    TomaVoice("ثابت", "Kore", "حازم وواضح"),
    TomaVoice("واثق", "Sulafat", "دافي ومطمّن"),
    TomaVoice("خفيف", "Leda", "شبابي وودود"),
)

val TOMA_LANGUAGES = listOf("العربية", "English")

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
    controlMode: Int,          // ٠ تحكّم كامل، ١ يسألني أولًا
    wakeAnswer: Int,           // ٠ بصوتي، ١ بأي صوت، ٢ لا
    voiceTone: Int,            // ٠ عميق، ١ ثابت، ٢ واثق، ٣ خفيف
    language: Int,             // ٠ العربية، ١ English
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
    onControlMode: (Int) -> Unit,
    onWakeAnswer: (Int) -> Unit,
    onVoiceTone: (Int) -> Unit,
    onLanguage: (Int) -> Unit,
    onSwapModel: () -> Unit,
) {
    var tab by remember { mutableStateOf(0) } // 0 شخصيتها، 1 صلاحياتها
    var newKey by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }

    Column(
        Modifier.fillMaxSize().background(TomaSettingsTokens.Bg)
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 20.dp),
        verticalArrangement = Arrangement.spacedBy(28.dp)
    ) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                TabWord("شخصيتها", tab == 0) { tab = 0 }
                TabWord("صلاحياتها", tab == 1) { tab = 1 }
            }
            Text(
                "رجوع", color = TomaSettingsTokens.Soft, fontSize = 15.sp,
                fontFamily = TomaSettingsTokens.Body,
                modifier = Modifier.clickable { onBack() }
            )
        }

        if (tab == 0) {
            // العقل
            SegmentBlock("العقل") {
                Row(
                    Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
                        .background(TomaSettingsTokens.Bar)
                        .padding(horizontal = 18.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        modelLabel, color = TomaSettingsTokens.Ink,
                        fontSize = 15.sp, fontFamily = TomaSettingsTokens.Body
                    )
                    Box(
                        Modifier.clip(RoundedCornerShape(50))
                            .background(TomaSettingsTokens.Amber)
                            .clickable { onSwapModel() }
                            .padding(horizontal = 16.dp, vertical = 8.dp)
                    ) {
                        Text("بدّله", color = Color.White, fontSize = 14.sp,
                            fontFamily = TomaSettingsTokens.Body)
                    }
                }
            }
            // التحكم
            SegmentBlock("التحكم") {
                TomaSegmented(
                    options = HomeMath.MODE_LABELS,
                    selected = controlMode,
                    onSelect = onControlMode,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar
                )
            }
            // يرد على النداء
            SegmentBlock("يرد على النداء") {
                TomaSegmented(
                    options = listOf("بصوتي", "بأي صوت", "لا"),
                    selected = wakeAnswer,
                    onSelect = onWakeAnswer,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar
                )
            }
            // الصوت
            SegmentBlock("الصوت") {
                TomaSegmented(
                    options = TOMA_VOICES.map { it.tone },
                    selected = voiceTone,
                    onSelect = onVoiceTone,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar
                )
                val v = TOMA_VOICES[voiceTone.coerceIn(0, TOMA_VOICES.size - 1)]
                Text(
                    "${v.name} — ${v.hint}",
                    color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                    fontFamily = TomaSettingsTokens.Body
                )
            }
            // الفقاعة العايمة
            SegmentBlock("الفقاعة العايمة") {
                TomaSegmented(
                    options = listOf("شغالة", "مقفولة"),
                    selected = if (bubbleOn) 0 else 1,
                    onSelect = { onBubbleToggle(it == 0) },
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar
                )
                Text(
                    "لمسة واحدة ويسمعك.",
                    color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                    fontFamily = TomaSettingsTokens.Body
                )
            }
            // اللغة آخر واحد
            SegmentBlock("اللغة") {
                TomaSegmented(
                    options = TOMA_LANGUAGES,
                    selected = language,
                    onSelect = onLanguage,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar
                )
            }
        } else {
            // صلاحياتها: قائمة هادية، عنوان ووصف وزر نصي عنبري
            PermissionRow(
                "خدمة الوصول",
                if (accessibilityOn) "شغالة، بتقرا الشاشة وتلمس بدالك"
                else accessibilityHint.ifBlank { "واقفة، شغّلها عشان تتحكم" },
                "الإعدادات", onAccessibilitySettings
            )
            PermissionRow(
                "المفتاح",
                if (keySaved) "محفوظ مشفّر على الجهاز"
                else "لسه ما اتحفظش مفتاح",
                "غيّره"
            ) { onChangeKey(newKey) }
            Field(newKey, "مفتاح جديد (لو عايز تغيّره)") { newKey = it; onKeyEdit(it) }
            PermissionRow(
                "فحص المفتاح",
                "الموديل: $modelLabel — بيتحدد أول أمر",
                "افحص", onCheckKey
            )
            PermissionRow(
                "قولها تعمل إيه",
                if (listening) "بسمع... دوس توقف"
                else "دوس واتكلم، أو اكتب الأمر تحت",
                if (listening) "توقف" else "اسمع",
                onListenToggle
            )
            if (heard.isNotEmpty()) Text(
                "سمعت: «$heard»",
                color = TomaSettingsTokens.Soft, fontSize = 14.sp,
                fontFamily = TomaSettingsTokens.Body
            )
            PermissionRow(
                "اختبار المايك", "اتأكد إن صوتك واصل",
                if (selfTestBusy) "بسجّل…" else "اختبر", onTestMic
            )
            if (selfTestReady) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { SmallButton("اسمّعه", onPlaySelfTest) }
                    Box(Modifier.weight(1f)) { SmallButton("ابعته", onShareSelfTest) }
                }
            }
            Field(command, "مثال: افتح يوتيوب واعمل سكرول تحت") {
                command = it
            }
            PermissionRow(
                "تنفيذ أمر مكتوب", "نفس اللي بتقوله بصوتك",
                "نفّذ"
            ) { if (onRunCommand(command)) command = "" }
            PermissionRow(
                "آخر الأوامر",
                lastResult.ifBlank {
                    if (commands.isEmpty()) "لسه مفيش أوامر."
                    else "${commands.first().title} — ${commands.first().meta}"
                },
                null, null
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
            PermissionRow(
                "لوج التطوير", "مؤقت، لتشخيص المشاكل",
                "افتح", onOpenLog
            )
            PermissionRow(
                "اختبار الحركة", "جرّب حركة الفقاعة",
                "جرّب", onTestMotion
            )
        }
    }
}

@Composable
private fun TabWord(word: String, active: Boolean, onTap: () -> Unit) {
    Text(
        word,
        fontSize = TomaSettingsTokens.TabSize,
        fontFamily = TomaSettingsTokens.Wordmark,
        fontWeight = FontWeight(800), // Changa ExtraBold
        color = if (active) TomaSettingsTokens.Ink
        else TomaSettingsTokens.Soft,
        modifier = Modifier.clickable { onTap() }
    )
}

@Composable
private fun SegmentBlock(label: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(label, color = TomaSettingsTokens.Soft, fontSize = 14.sp,
            fontFamily = TomaSettingsTokens.Body)
        content()
    }
}

@Composable
private fun PermissionRow(
    title: String,
    desc: String,
    action: String?,
    onAction: (() -> Unit)?,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Top
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title, color = TomaSettingsTokens.Ink, fontSize = 17.sp,
                fontFamily = TomaSettingsTokens.Body, fontWeight = FontWeight(600)
            )
            Spacer(Modifier.height(4.dp))
            Text(desc, color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                fontFamily = TomaSettingsTokens.Body)
        }
        if (action != null) Text(
            action, color = TomaSettingsTokens.AmberText, fontSize = 15.sp,
            fontFamily = TomaSettingsTokens.Body, fontWeight = FontWeight(700),
            modifier = Modifier.clickable { onAction?.invoke() }
        )
    }
}

@Composable
private fun SmallButton(label: String, onTap: () -> Unit) {
    Box(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(50))
            .background(TomaSettingsTokens.Bar).clickable { onTap() }
            .padding(vertical = 12.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = TomaSettingsTokens.AmberText, fontSize = 15.sp,
            fontFamily = TomaSettingsTokens.Body)
    }
}

@Composable
private fun Field(v: String, hint: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        v, onChange, Modifier.fillMaxWidth(),
        placeholder = { Text(hint, color = TomaSettingsTokens.Soft,
            fontFamily = TomaSettingsTokens.Body) },
        shape = RoundedCornerShape(20.dp),
        textStyle = androidx.compose.ui.text.TextStyle(fontFamily = TomaSettingsTokens.Body),
        colors = OutlinedTextFieldDefaults.colors(
            focusedTextColor = TomaSettingsTokens.Ink,
            unfocusedTextColor = TomaSettingsTokens.Ink,
            focusedBorderColor = TomaSettingsTokens.AmberText,
            unfocusedBorderColor = TomaSettingsTokens.Bar,
            focusedContainerColor = TomaSettingsTokens.Bar,
            unfocusedContainerColor = TomaSettingsTokens.Bar
        )
    )
}
