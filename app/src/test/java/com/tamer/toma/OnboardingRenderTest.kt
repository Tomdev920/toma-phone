package com.tamer.toma

import android.graphics.Bitmap
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import com.tamer.toma.access.BubbleState
import com.tamer.toma.access.DropletBubble
import com.tamer.toma.ui.TomaOnboardingScreen
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * بيصوّر شاشة البداية خطوة خطوة على مقاس شاشته (720×1600، ~280dpi = 360×800dp @2x)
 * وبيحفظ PNG لكل خطوة عشان تتراجع بالعين قبل ما تتسلّم.
 * مش اختبار سلوك — أدوات القياس هنا هي حدود العناصر في الاختبارات التانية.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "ar-rEG-ldrtl-w360dp-h800dp-xhdpi")
class OnboardingRenderTest {

    @get:Rule
    val compose = createComposeRule()

    private fun shot(name: String) {
        val bmp = compose.onRoot().captureToImage().asAndroidBitmap()
        val dir = File("build/onboarding-render").apply { mkdirs() }
        File(dir, "$name.png").outputStream().use { out ->
            bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
        }
        println("RENDER | $name | ${bmp.width}x${bmp.height}")
    }

    @Test
    fun renderEveryStep() {
        val mic = mutableStateOf(false)
        val a11y = mutableStateOf(false)
        val key = mutableStateOf(false)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                MaterialTheme {
                    TomaOnboardingScreen(
                        micGranted = mic.value,
                        accessibilityOn = a11y.value,
                        keySaved = key.value,
                        keyChecking = false,
                        keyMessage = null,
                        onRequestMic = { mic.value = true },
                        onAccessibilitySettings = { a11y.value = true },
                        onSaveKey = { key.value = true },
                        onDone = {},
                        bubble = {
                            DropletBubble(state = BubbleState.LISTENING, voiceAmp = 0.4f, flipped = false)
                        }
                    )
                }
            }
        }
        compose.waitForIdle()
        shot("1-welcome")

        compose.onNodeWithText("يلا نبدأ").performClick()
        compose.waitForIdle()
        shot("2-mic")

        mic.value = true
        compose.waitForIdle()
        shot("3-accessibility")

        a11y.value = true
        compose.waitForIdle()
        // خطوة المفتاح بتتخطى لو المفتاح محفوظ — بنصوّرها الأول قبل ما نحفظه
        shot("4-key")

        key.value = true
        compose.waitForIdle()
        shot("5-ready")
    }
}
