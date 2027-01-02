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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.res.stringResource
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
data class TomaVoice(val toneRes: Int, val name: String, val hintRes: Int)

val TOMA_VOICES = listOf(
    TomaVoice(R.string.tone_deep, "Charon", R.string.hint_deep),
    TomaVoice(R.string.tone_steady, "Kore", R.string.hint_steady),
    TomaVoice(R.string.tone_confident, "Sulafat", R.string.hint_confident),
    TomaVoice(R.string.tone_light, "Leda", R.string.hint_light),
)

val TOMA_LANGUAGE_RES = listOf(R.string.lang_ar, R.string.lang_en)

@Composable
fun TomaSettingsScreen(
    accessibilityOn: Boolean,
    accessibilityHint: String,
    imeOn: Boolean,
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
    onImeSettings: () -> Unit,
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
    onResetOnboarding: () -> Unit,
    voicePrintOn: Boolean = true,
    voiceEnrolled: Boolean = false,
    onVoicePrintToggle: (Boolean) -> Unit = {},
    onEnrolVoice: () -> Unit = {},
    silentOut: Boolean = true,
    onSilentToggle: (Boolean) -> Unit = {},
    flyingCursor: Boolean = true,
    onCursorToggle: (Boolean) -> Unit = {},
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
                TabWord(stringResource(R.string.tab_personality), tab == 0) { tab = 0 }
                TabWord(stringResource(R.string.tab_permissions), tab == 1) { tab = 1 }
            }
            Text(
                stringResource(R.string.set_back), color = TomaSettingsTokens.Soft, fontSize = 15.sp,
                fontFamily = TomaSettingsTokens.Body,
                modifier = Modifier.clickable { onBack() }
            )
        }

        if (tab == 0) {
            // العقل
            SegmentBlock(stringResource(R.string.sec_mind)) {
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
                        Text(stringResource(R.string.mind_swap), color = Color.White, fontSize = 14.sp,
                            fontFamily = TomaSettingsTokens.Body)
                    }
                }
            }
            // التحكم
            SegmentBlock(stringResource(R.string.sec_control)) {
                TomaSegmented(
                    options = listOf(
                        stringResource(R.string.mode_full),
                        stringResource(R.string.mode_ask)
                    ),
                    selected = controlMode,
                    onSelect = onControlMode,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "control"
                )
            }
            // يرد على النداء
            SegmentBlock(stringResource(R.string.sec_wake)) {
                TomaSegmented(
                    options = listOf(stringResource(R.string.wake_mine), stringResource(R.string.wake_any), stringResource(R.string.wake_no)),
                    selected = wakeAnswer,
                    onSelect = onWakeAnswer,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "wake"
                )
            }
            // الصوت
            SegmentBlock(stringResource(R.string.sec_voice)) {
                TomaSegmented(
                    options = TOMA_VOICES.map { stringResource(it.toneRes) },
                    selected = voiceTone,
                    onSelect = onVoiceTone,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "voice"
                )
                val v = TOMA_VOICES[voiceTone.coerceIn(0, TOMA_VOICES.size - 1)]
                Text(
                    "${v.name} — ${stringResource(v.hintRes)}",
                    color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                    fontFamily = TomaSettingsTokens.Body
                )
            }
            // الفقاعة العايمة
            SegmentBlock(stringResource(R.string.sec_bubble)) {
                TomaSegmented(
                    options = listOf(stringResource(R.string.bubble_on), stringResource(R.string.bubble_off)),
                    selected = if (bubbleOn) 0 else 1,
                    onSelect = { onBubbleToggle(it == 0) },
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "bubble"
                )
                Text(
                    stringResource(R.string.bubble_hint),
                    color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                    fontFamily = TomaSettingsTokens.Body
                )
            }
            // القطرة الطائرة: مؤشر بيدوس بدالها ويطير لمكان الدوسة
            SegmentBlock(stringResource(R.string.sec_cursor)) {
                TomaSegmented(
                    options = listOf(stringResource(R.string.bubble_on), stringResource(R.string.bubble_off)),
                    selected = if (flyingCursor) 0 else 1,
                    onSelect = { onCursorToggle(it == 0) },
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "cursor"
                )
                Text(
                    stringResource(R.string.cursor_hint),
                    color = TomaSettingsTokens.Soft, fontSize = 13.sp,
                    fontFamily = TomaSettingsTokens.Body
                )
            }
            // اللغة آخر واحد
            SegmentBlock(stringResource(R.string.sec_language)) {
                TomaSegmented(
                    options = TOMA_LANGUAGE_RES.map { stringResource(it) },
                    selected = language,
                    onSelect = onLanguage,
                    fontFamily = TomaSettingsTokens.Body,
                    track = TomaSettingsTokens.Bar,
                    tag = "language"
                )
            }
        } else {
            // صلاحياتها: قائمة هادية، عنوان ووصف وزر نصي عنبري
            PermissionRow(
                stringResource(R.string.perm_access),
                if (accessibilityOn) stringResource(R.string.perm_access_on)
                else accessibilityHint.ifBlank { stringResource(R.string.perm_access_off) },
                stringResource(R.string.act_open_access), onAccessibilitySettings
            )
            PermissionRow(
                "كيبورد تومة",
                if (imeOn) "مفعّل — تومة تكتب في أي خانة، حتى اللي مش بتقبل كتابة عادية."
                else "مقفول. من غيره تومة مش بتعرف تكتب في خانات زي «مراسلة...» في هونستا.",
                "افتح الإعدادات", onImeSettings
            )
            PermissionRow(
                stringResource(R.string.perm_key),
                if (keySaved) stringResource(R.string.key_saved)
                else stringResource(R.string.key_missing),
                stringResource(R.string.act_change)
            ) { onChangeKey(newKey) }
            Field(newKey, stringResource(R.string.key_hint)) { newKey = it; onKeyEdit(it) }
            PermissionRow(
                stringResource(R.string.perm_check),
                "الموديل: $modelLabel — بيتحدد أول أمر",
                stringResource(R.string.act_check), onCheckKey
            )
            // صامت أو صوت: الصامت بيشيل الكلام بس مش أسرع
            PermissionRow(
                "وضع صامت",
                if (silentOut) "الرد بيتكتب في الفقاعة بس — مش أسرع، الصوت بيتولد وبيترمي"
                else "الرد بيتقال بصوت تومة",
                if (silentOut) "شغّل الصوت" else "اسكته"
            ) { onSilentToggle(!silentOut) }
            // بصمة الصوت: محافظة — الرفض بس لما تكون متأكدة
            PermissionRow(
                "بصمة صوتك",
                if (!voiceEnrolled) "مش مسجلة — التطبيق شغال عادي من غيرها"
                else if (voicePrintOn) "مسجلة وشغالة — بيسمعك إنت بس"
                else "مسجلة ومقفولة",
                if (voiceEnrolled) (if (voicePrintOn) "اقفل" else "شغّل") else "سجّل"
            ) {
                if (!voiceEnrolled) onEnrolVoice() else onVoicePrintToggle(!voicePrintOn)
            }
            // مخرج من أي طريق مسدود: شاشة البداية تفتح من الأول تاني
            PermissionRow(
                "أعد الإعداد",
                "يرجّعك لشاشة البداية من الأول",
                "ابدأ", onResetOnboarding
            )
            PermissionRow(
                stringResource(R.string.perm_say),
                if (listening) stringResource(R.string.say_listening)
                else stringResource(R.string.say_idle),
                if (listening) stringResource(R.string.act_stop) else stringResource(R.string.act_listen),
                onListenToggle
            )
            if (heard.isNotEmpty()) Text(
                stringResource(R.string.heard, heard),
                color = TomaSettingsTokens.Soft, fontSize = 14.sp,
                fontFamily = TomaSettingsTokens.Body
            )
            PermissionRow(
                stringResource(R.string.perm_mic), stringResource(R.string.mic_desc),
                if (selfTestBusy) stringResource(R.string.mic_recording) else stringResource(R.string.act_test), onTestMic
            )
            if (selfTestReady) {
                Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(10.dp)) {
                    Box(Modifier.weight(1f)) { SmallButton(stringResource(R.string.act_play), onPlaySelfTest) }
                    Box(Modifier.weight(1f)) { SmallButton(stringResource(R.string.act_share), onShareSelfTest) }
                }
            }
            Field(command, stringResource(R.string.cmd_hint)) {
                command = it
            }
            PermissionRow(
                stringResource(R.string.perm_run), stringResource(R.string.run_desc),
                stringResource(R.string.act_run)
            ) { if (onRunCommand(command)) command = "" }
            PermissionRow(
                stringResource(R.string.perm_last),
                lastResult.ifBlank {
                    if (commands.isEmpty()) stringResource(R.string.last_empty)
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
                stringResource(R.string.perm_log), stringResource(R.string.log_desc),
                stringResource(R.string.act_open_log), onOpenLog
            )
            PermissionRow(
                stringResource(R.string.perm_motion), stringResource(R.string.motion_desc),
                stringResource(R.string.act_try), onTestMotion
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
