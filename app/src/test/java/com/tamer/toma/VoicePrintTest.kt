package com.tamer.toma

import com.tamer.toma.voice.VoicePrint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** بصمة الصوت: الحساب نفسه، والقرار المحافظ. */
class VoicePrintTest {

    /** موجة بسيطة بتردد معيّن — بتقف مكان «نفس الشخص». */
    private fun tone(freq: Double, seconds: Double = 0.5, amp: Double = 8000.0): ShortArray {
        val n = (VoicePrint.RATE * seconds).toInt()
        val out = ShortArray(n)
        for (i in 0 until n) {
            out[i] = (amp * Math.sin(2 * Math.PI * freq * i / VoicePrint.RATE)).toInt().toShort()
        }
        return out
    }

    private fun profileOf(freq: Double, amp: Double = 8000.0): VoicePrint.Profile {
        val s = tone(freq, amp = amp)
        val frames = ArrayList<VoicePrint.Frame>()
        var i = 0
        while (i + 512 <= s.size) {
            VoicePrint.frame(s, i, 512)?.let { frames.add(it) }
            i += 512
        }
        return VoicePrint.profile(frames)!!
    }

    @Test
    fun sameVoiceScoresHigh() {
        val a = profileOf(180.0)
        val b = profileOf(180.0)
        assertTrue(VoicePrint.similarity(a, b) > 0.95f)
    }

    @Test
    fun differentPitchScoresLower() {
        val same = VoicePrint.similarity(profileOf(180.0), profileOf(180.0))
        val diff = VoicePrint.similarity(profileOf(120.0), profileOf(300.0))
        assertTrue("diff=$diff same=$same", diff < same)
        assertTrue("diff=$diff", diff < 0.95f)
    }

    @Test
    fun silenceIsNotAFrame() {
        assertEquals(null, VoicePrint.frame(ShortArray(512), 0, 512))
    }

    @Test
    fun shortUtteranceIsNeverRefused() {
        assertEquals("unsure", VoicePrint.verdict(score = 0.01f, frames = 4))
    }

    @Test
    fun clearMismatchIsRefused() {
        assertEquals("refuse", VoicePrint.verdict(score = 0.10f, frames = 30))
    }

    @Test
    fun borderlineIsUnsureNotRefused() {
        assertEquals("unsure", VoicePrint.verdict(score = 0.40f, frames = 30))
        assertEquals("accept", VoicePrint.verdict(score = 0.80f, frames = 30))
    }

    @Test
    fun profileRoundTripsThroughText() {
        val p = profileOf(200.0)
        val back = VoicePrint.Profile.from(p.json())
        assertNotNull(back)
        assertEquals(VoicePrint.Profile.SIZE, back!!.v.size)
    }
}
