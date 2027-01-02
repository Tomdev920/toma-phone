package com.tamer.toma

import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.printToString
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.width
import androidx.compose.ui.unit.height
import com.tamer.toma.ui.TOMA_VOICES
import com.tamer.toma.ui.TomaCommandRow
import com.tamer.toma.ui.TomaHomeScreen
import com.tamer.toma.ui.TomaMood
import com.tamer.toma.ui.TomaSegmented
import com.tamer.toma.ui.TomaSettingsScreen
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * اختبارات واجهة حقيقية على الـJVM (Robolectric + Compose UI test).
 * من غير جهاز ومن غير إيموليتور ومن غير شبكة.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "ar-rEG-ldrtl-w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SegmentedUiTest {

    @get:Rule
    val compose = createComposeRule()

    private fun assertCapsuleFollowsSelection(options: List<String>) {
        val sel = mutableIntStateOf(0)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    TomaSegmented(options = options, selected = sel.value, onSelect = {}, tag = "t")
                }
            }
        }
        for (i in options.indices) {
            compose.runOnIdle { sel.intValue = i }
            compose.waitForIdle()
            val cap = compose.onNodeWithTag("t-capsule").getUnclippedBoundsInRoot()
            val lab = compose.onNodeWithTag("t-label-$i").getUnclippedBoundsInRoot()
            // عرض الكبسولة = عرض الخانة، ومكانها = مكان النص المختار (فرق بكسل أو اتنين)
            assertEquals(
                "capsule width vs label width (n=${options.size}, i=$i)",
                lab.width.value, cap.width.value, 2f
            )
            assertEquals(
                "capsule left vs label left (n=${options.size}, i=$i)",
                lab.left.value, cap.left.value, 2f
            )
            assertTrue(
                "capsule must not collapse (n=${options.size}, i=$i)",
                cap.width.value > 1f
            )
        }
    }

    @Test
    fun capsuleFollowsSelectionForTwoOptions() {
        assertCapsuleFollowsSelection(listOf("أ", "ب"))
    }

    @Test
    fun capsuleFollowsSelectionForThreeOptions() {
        assertCapsuleFollowsSelection(listOf("أ", "ب", "ج"))
    }

    @Test
    fun capsuleFollowsSelectionForFourOptions() {
        assertCapsuleFollowsSelection(listOf("أ", "ب", "ج", "د"))
    }

    @Test
    fun homeModeBarCapsuleSitsOnTheSelectedMode() {
        val full = mutableStateOf(true)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    TomaHomeScreen(
                        mood = TomaMood.SLEEPING,
                        amp = 0f,
                        fullControl = full.value,
                        overlayBubble = true,
                        onBubbleTap = {},
                        onBubbleCenter = { _, _ -> },
                        onLeave = {},
                        onModeChange = { full.value = it },
                        onSettings = {}
                    )
                }
            }
        }
        for (state in listOf(true, false)) {
            compose.runOnIdle { full.value = state }
            compose.waitForIdle()
            val cap = compose.onNodeWithTag("mode-capsule").getUnclippedBoundsInRoot()
            val idx = if (state) 0 else 1
            val lab = compose.onNodeWithTag("mode-label-$idx").getUnclippedBoundsInRoot()
            assertEquals(lab.left.value, cap.left.value, 2f)
            assertEquals(lab.width.value, cap.width.value, 2f)
        }
    }

    private fun settings(
        language: Int = 0,
        voiceTone: Int = 0,
        controlMode: Int = 0,
    ) {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    TomaSettingsScreen(
                        accessibilityOn = true,
                        accessibilityHint = "",
                        keySaved = true,
                        modelLabel = "gemini-3.5-flash-lite",
                        bubbleOn = true,
                        listening = false,
                        heard = "",
                        lastResult = "",
                        commands = emptyList<TomaCommandRow>(),
                        selfTestBusy = false,
                        selfTestReady = false,
                        controlMode = controlMode,
                        wakeAnswer = 0,
                        voiceTone = voiceTone,
                        language = language,
                        onBack = {},
                        onAccessibilitySettings = {},
                        onChangeKey = {},
                        onKeyEdit = {},
                        onCheckKey = {},
                        onBubbleToggle = {},
                        onListenToggle = {},
                        onTestMic = {},
                        onPlaySelfTest = {},
                        onShareSelfTest = {},
                        onRunCommand = { true },
                        onOpenLog = {},
                        onTestMotion = {},
                        onControlMode = {},
                        onWakeAnswer = {},
                        onVoiceTone = {},
                        onLanguage = {},
                        onSwapModel = {},
                        onResetOnboarding = {}
                    )
                }
            }
        }
    }

    @Test
    fun settingsShowsEveryVoiceAndTheSelectedOneIsUnderTheCapsule() {
        settings(voiceTone = 2)
        compose.waitForIdle()
        // الأربع نغمات ظاهرة كاختيارات
        for (tone in listOf("عميق", "ثابت", "واثق", "خفيف")) {
            compose.onNodeWithText(tone).assertIsDisplayed()
        }
        // والاسم الحقيقي للصوت المختار ظاهر تحت السلايدر
        compose.onNodeWithText(TOMA_VOICES[2].name, substring = true).assertIsDisplayed()
        val cap = compose.onNodeWithTag("voice-capsule").getUnclippedBoundsInRoot()
        val lab = compose.onNodeWithTag("voice-label-2").getUnclippedBoundsInRoot()
        assertEquals(lab.left.value, cap.left.value, 2f)
        assertEquals(lab.width.value, cap.width.value, 2f)
    }

    @Test
    fun settingsLanguageRowShowsBothAndCapsuleFollowsIt() {
        settings(language = 1)
        compose.waitForIdle()
        // صفحة الإعدادات بقت أطول بسطر «القطرة الطائرة» — صف اللغة بيتزحلق له الأول
        compose.onNodeWithText("العربية").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("English").performScrollTo().assertIsDisplayed()
        val cap = compose.onNodeWithTag("language-capsule").getUnclippedBoundsInRoot()
        val lab = compose.onNodeWithTag("language-label-1").getUnclippedBoundsInRoot()
        assertEquals(lab.left.value, cap.left.value, 2f)
        assertEquals(lab.width.value, cap.width.value, 2f)
    }

    @Test
    @Config(sdk = [34], qualifiers = "en-rUS-w411dp-h891dp-xxhdpi")
    fun englishHomeHasNoArabicText() {
        compose.setContent {
            MaterialTheme {
                TomaHomeScreen(
                    mood = TomaMood.SLEEPING,
                    amp = 0f,
                    fullControl = false,
                    overlayBubble = true,
                    onBubbleTap = {},
                    onBubbleCenter = { _, _ -> },
                    onLeave = {},
                    onModeChange = {},
                    onSettings = {}
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText("Toma").assertIsDisplayed()
        compose.onNodeWithText("Settings").assertIsDisplayed()
        val tree = compose.onRoot().printToString()
        val arabic = Regex("[\\u0600-\\u06FF]")
        assertTrue(
            "English UI must not contain Arabic text:\n$tree",
            !arabic.containsMatchIn(tree)
        )
    }
}
