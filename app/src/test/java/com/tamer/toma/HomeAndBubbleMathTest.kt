package com.tamer.toma

import com.tamer.toma.access.BubbleMath
import com.tamer.toma.ui.HomeMath
import org.junit.Assert.assertEquals
import org.junit.Test

/** اختبارات على الحسابات النقية اللي الشاشة والفقاعة بتستخدمها. */
class HomeAndBubbleMathTest {

    // ---------- شريط الوضعين ----------

    @Test
    fun fullControlSelectsFirstLabel() {
        val slot = HomeMath.modeSlot(fullControl = true)
        assertEquals(0, slot)
        assertEquals("تحكّم كامل", HomeMath.MODE_LABELS[slot])
    }

    @Test
    fun askFirstSelectsSecondLabel() {
        val slot = HomeMath.modeSlot(fullControl = false)
        assertEquals(1, slot)
        assertEquals("يسألني أولًا", HomeMath.MODE_LABELS[slot])
    }

    @Test
    fun pillSitsOnTheSelectedSide() {
        // RTL: العنصر الأول على اليمين. «تحكّم كامل» = يمين، «يسألني أولًا» = شمال.
        assertEquals(1f, HomeMath.pillFraction(HomeMath.modeSlot(true)), 0f)
        assertEquals(0f, HomeMath.pillFraction(HomeMath.modeSlot(false)), 0f)
    }

    // ---------- مكان الفقاعة ----------

    @Test
    fun offscreenSavedPositionIsClampedIntoTheScreen() {
        val (x, y) = BubbleMath.clamp(
            savedX = 5000, savedY = 9000,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60,
            defaultX = 800, defaultY = 1200
        )
        assertEquals(1080 - 220, x)
        assertEquals(2400 - 60 - 168, y)
    }

    @Test
    fun negativeSavedPositionFallsBackToTheDefaultAndStaysInside() {
        val (x, y) = BubbleMath.clamp(
            savedX = -1, savedY = -1,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60,
            defaultX = 1080 - 220 - 12, defaultY = (2400 * 0.55f).toInt()
        )
        assertEquals(848, x)
        assertEquals(1320, y)
    }

    @Test
    fun positionAboveTheStatusBarIsPushedDown() {
        val (_, y) = BubbleMath.clamp(
            savedX = 100, savedY = 5,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60,
            defaultX = 0, defaultY = 0
        )
        assertEquals(90, y)
    }

    @Test
    fun aValidPositionIsKeptAsIs() {
        val (x, y) = BubbleMath.clamp(
            savedX = 400, savedY = 900,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60,
            defaultX = 0, defaultY = 0
        )
        assertEquals(400, x)
        assertEquals(900, y)
    }

    // ---------- مكان الفقاعة عند مركز فقاعة الشاشة الرئيسية ----------

    @Test
    fun overlayLandsCentredOnTheHomeBubble() {
        val (x, y) = BubbleMath.clampCenter(
            centerX = 540, centerY = 1200,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60
        )
        assertEquals(540 - 110, x)
        assertEquals(1200 - 84, y)
    }

    @Test
    fun centreNearTheTopIsClampedBelowTheStatusBar() {
        val (_, y) = BubbleMath.clampCenter(
            centerX = 540, centerY = 100,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60
        )
        assertEquals(90, y)
    }

    @Test
    fun centreBeyondTheEdgeStaysOnScreen() {
        val (x, y) = BubbleMath.clampCenter(
            centerX = 5000, centerY = 5000,
            screenW = 1080, screenH = 2400,
            size = 220, sizeH = 168,
            topInset = 90, bottomInset = 60
        )
        assertEquals(1080 - 220, x)
        assertEquals(2400 - 60 - 168, y)
    }
}
