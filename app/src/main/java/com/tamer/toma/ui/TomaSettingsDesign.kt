package com.tamer.toma.ui

// تصميم صفحة الإعدادات فقط — لا منطق هنا.
// كل عنصر يخرج كحدث، والحالة تأتي من الخارج.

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
) {
    var newKey by remember { mutableStateOf("") }
    var command by remember { mutableStateOf("") }
    Column(
        Modifier.fillMaxSize().background(TomaSettingsTokens.Bg)
            .verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween) {
            Text("الإعدادات", color = TomaSettingsTokens.Ink, fontSize = 24.sp,
                fontFamily = TomaSettingsTokens.Wordmark, fontWeight = FontWeight(800))
            Text("رجوع", color = TomaSettingsTokens.Soft, fontSize = 15.sp,
                fontFamily = TomaSettingsTokens.Body,
                modifier = Modifier.clickable { onBack() })
        }
        // خدمة الوصول
        SectionLabel("خدمة الوصول")
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp))
            .background(TomaSettingsTokens.Row).padding(16.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).clip(CircleShape)
                .background(if (accessibilityOn) TomaSettingsTokens.Good
                            else TomaSettingsTokens.Bad))
            Spacer(Modifier.width(10.dp))
            Text(if (accessibilityOn) "خدمة الوصول شغالة" else "خدمة الوصول واقفة",
                color = TomaSettingsTokens.Ink, fontSize = 16.sp,
                fontFamily = TomaSettingsTokens.Body)
        }
        if (accessibilityHint.isNotBlank())
            Text(accessibilityHint, color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                fontFamily = TomaSettingsTokens.Body)
        PillButton("إعدادات الوصول", false, onAccessibilitySettings)
        // المفتاح
        SectionLabel("المفتاح")
        Field(newKey, "مفتاح جديد (لو عايز تغيّره)") { newKey = it; onKeyEdit(it) }
        PillButton("تغيير المفتاح", true, { onChangeKey(newKey) })
        if (keySaved) Text("مفتاح محفوظ ✓ (مشفّر على الجهاز)",
            color = TomaSettingsTokens.Good, fontSize = 14.sp,
            fontFamily = TomaSettingsTokens.Body)
        Text("الموديل: $modelLabel", color = TomaSettingsTokens.Soft, fontSize = 14.sp,
            fontFamily = TomaSettingsTokens.Body)
        PillButton("افحص المفتاح", false, onCheckKey)
        Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween,
            Alignment.CenterVertically) {
            Text("الفقاعة العايمة", color = TomaSettingsTokens.Ink, fontSize = 16.sp,
                fontFamily = TomaSettingsTokens.Body)
            Switch(bubbleOn, onBubbleToggle,
                colors = SwitchDefaults.colors(
                    checkedThumbColor = Color.White,
                    checkedTrackColor = TomaSettingsTokens.Amber))
        }
        // قولها تعمل إيه
        SectionLabel("قولها تعمل إيه")
        PillButton(if (listening) "بسمع... دوس توقف" else "دوس واتكلم",
            listening, onListenToggle, danger = listening)
        if (heard.isNotEmpty()) Text("سمعت: «$heard»",
            color = TomaSettingsTokens.Soft, fontSize = 14.sp,
            fontFamily = TomaSettingsTokens.Body)
        PillButton(if (selfTestBusy) "بسجّل…" else "اختبر المايك", false, onTestMic)
        if (selfTestReady) {
            Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                Box(Modifier.weight(1f)) { PillButton("اسمّعه", false, onPlaySelfTest) }
                Box(Modifier.weight(1f)) { PillButton("ابعته", false, onShareSelfTest) }
            }
        }
        Field(command, "مثال: افتح يوتيوب واعمل سكرول تحت") { command = it }
        PillButton("نفّذ", true, { if (onRunCommand(command)) command = "" })
        // آخر الأوامر
        SectionLabel("آخر الأوامر")
        if (commands.isEmpty()) {
            Text("لسه مفيش أوامر.", color = TomaSettingsTokens.Soft, fontSize = 14.sp,
                fontFamily = TomaSettingsTokens.Body)
        } else {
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
        if (lastResult.isNotBlank())
            Text(lastResult, color = TomaSettingsTokens.Ink, fontSize = 14.sp,
                fontFamily = TomaSettingsTokens.Body)
        PillButton("لوج التطوير (مؤقت)", false, onOpenLog)
        PillButton("اختبار الحركة", false, onTestMotion)
    }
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
