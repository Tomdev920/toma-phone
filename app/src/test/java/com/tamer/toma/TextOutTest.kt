package com.tamer.toma

import com.tamer.toma.data.TextOut
import org.junit.Assert.assertEquals
import org.junit.Test

/** دمج نص الموديل: تراكمي → استبدال، أجزاء → جمع. */
class TextOutTest {

    @Test
    fun cumulativeReplacesInsteadOfDuplicating() {
        val a = "بما إنك على"
        val b = "بما إنك على يوتيوب مش إنستجرام"
        assertEquals(b, TextOut.merge(a, b))
    }

    @Test
    fun deltaAppends() {
        assertEquals("أهلا بك", TextOut.merge("أهلا", " بك"))
    }

    @Test
    fun equalKeepsOne() {
        assertEquals("تمام", TextOut.merge("تمام", "تمام"))
    }

    @Test
    fun emptyNextKeepsPrevious() {
        assertEquals("تمام", TextOut.merge("تمام", ""))
    }

    @Test
    fun emptyPreviousTakesNext() {
        assertEquals("تمام", TextOut.merge("", "تمام"))
    }

    @Test
    fun cumulativeOfThreeFramesNeverRepeats() {
        var t = ""
        for (frame in listOf("أ", "أه", "أهلا")) t = TextOut.merge(t, frame)
        assertEquals("أهلا", t)
    }
}
