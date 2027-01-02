package com.tamer.toma

import com.tamer.toma.access.BubbleLabel
import org.junit.Assert.assertEquals
import org.junit.Test

/** سطر الفقاعة: التنفيذ بيغلب السكوت — ده العيب اللي كان بيقول «مش سامعك» وهو بينفّذ. */
class BubbleLabelTest {

    private fun label(
        reconnecting: Boolean = false,
        busy: Boolean = false,
        phase: String = "",
        step: String = "",
        speaking: Boolean = false,
        live: Boolean = true,
        silentMs: Long = 0L
    ) = BubbleLabel.label(reconnecting, busy, phase, step, speaking, live, silentMs)

    @Test
    fun busyExecutingWinsOverLongSilence() {
        assertEquals("بنفذ", label(busy = true, phase = "act", silentMs = 30_000L))
    }

    @Test
    fun busyExecutingShowsTheStep() {
        assertEquals("بنفذ: ضغط", label(busy = true, phase = "act", step = "tap", silentMs = 30_000L))
    }

    @Test
    fun thinkingWinsOverLongSilence() {
        assertEquals("بفكر", label(busy = true, phase = "think", silentMs = 30_000L))
    }

    @Test
    fun speakingWinsOverLongSilence() {
        assertEquals("برد", label(speaking = true, silentMs = 30_000L))
    }

    @Test
    fun silenceStillShowsWhenNothingIsRunning() {
        assertEquals("مش سامعك", label(silentMs = 30_000L))
    }

    @Test
    fun listeningWhenNothingElse() {
        assertEquals("بسمع", label(silentMs = 1_000L))
    }

    @Test
    fun reconnectingComesFirst() {
        assertEquals("مستني النت", label(reconnecting = true, busy = true, phase = "act", silentMs = 30_000L))
    }
}
