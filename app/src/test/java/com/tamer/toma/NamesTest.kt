package com.tamer.toma

import com.tamer.toma.data.TomaNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** مطابقة الأسماء العربية/اللاتينية — من غير أندرويد ومن غير موديل. */
class NamesTest {

    private fun p(name: String, number: String) = TomaNames.Person(name, number)

    @Test
    fun tashkeelIsStrippedBeforeMatching() {
        assertEquals("احمد", TomaNames.normalize("أَحْمَد"))
        val m = TomaNames.instant("أَحْمَد", listOf(p("احمد", "0100")))
        assertTrue(m is TomaNames.Match.One)
        assertEquals("exact", (m as TomaNames.Match.One).tier)
        assertEquals("0100", m.number)
    }

    @Test
    fun taaMarbutaAndAlefMaqsuraAreEqual() {
        assertEquals(TomaNames.normalize("فاطمة"), TomaNames.normalize("فاطمه"))
        assertEquals(TomaNames.normalize("منى"), TomaNames.normalize("مني"))
        val m = TomaNames.instant("منى", listOf(p("مني", "0111")))
        assertTrue(m is TomaNames.Match.One)
    }

    @Test
    fun arabicNameSpokenInLatinLetters() {
        val people = listOf(p("أحمد", "0122"))
        assertEquals(TomaNames.skeleton("Ahmed"), TomaNames.skeleton("أحمد"))
        val m = TomaNames.resolve("Ahmed", people)
        assertTrue("expected a hit, got $m", m is TomaNames.Match.One)
        assertEquals("skeleton", (m as TomaNames.Match.One).tier)
        assertEquals("0122", m.number)
    }

    @Test
    fun latinNameSpokenInArabicLetters() {
        val people = listOf(p("Mohamed Ali", "0133"))
        val m = TomaNames.resolve("محمد علي", people)
        assertTrue("expected a hit, got $m", m is TomaNames.Match.One)
        assertEquals("0133", (m as TomaNames.Match.One).number)
    }

    @Test
    fun kinWordInLatinMatchesArabicContact() {
        val people = listOf(p("ماما", "0144"))
        val m = TomaNames.instant("mama", people)
        assertTrue("expected instant kin hit, got $m", m is TomaNames.Match.One)
        assertEquals("kin", (m as TomaNames.Match.One).tier)
    }

    @Test
    fun ambiguousTwoContactsIsNeverGuessed() {
        // الاتنين بنفس الطبقة (تطابق تام بعد التطبيع) وبرقمين مختلفين
        val people = listOf(p("ماما", "0155"), p("مَامَا", "0166"))
        val m = TomaNames.instant("ماما", people)
        assertTrue("expected ambiguity, got $m", m is TomaNames.Match.Many)
        assertEquals(2, (m as TomaNames.Match.Many).names.size)
    }

    @Test
    fun emojiAndSpacesDoNotBreakTheExactMatch() {
        val m = TomaNames.instant("mama", listOf(p("Mama ❤️", "0177")))
        assertTrue("expected exact hit, got $m", m is TomaNames.Match.One)
        assertEquals("exact", (m as TomaNames.Match.One).tier)
        assertEquals("0177", (m as TomaNames.Match.One).number)
    }

    @Test
    fun nothingMatchingReturnsNone() {
        assertTrue(TomaNames.resolve("زمالك", listOf(p("أحمد", "0188"))) is TomaNames.Match.None)
    }

    @Test
    fun commandSynonymsMapToTheSameVerb() {
        assertEquals("call", TomaNames.verb("اتصل"))
        assertEquals("call", TomaNames.verb("كلم"))
        assertEquals("call", TomaNames.verb("رن"))
        assertEquals("close", TomaNames.verb("اقفل"))
        assertEquals("close", TomaNames.verb("سكر"))
    }
}
