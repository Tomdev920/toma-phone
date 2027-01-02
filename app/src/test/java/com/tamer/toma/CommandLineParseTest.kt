package com.tamer.toma

import com.tamer.toma.data.CommandLine
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * التنقّل عمره ما ينط لفعل تاني. قبل كده enter/back/home/recents كانوا كلهم
 * بيرجعوا kind = "enter"، فـ«اخرج من الشات» كانت بتدوس Enter.
 */
class CommandLineParseTest {

    private fun kind(line: String): String? = CommandLine.parse(line)?.kind

    @Test
    fun backIsBack() {
        assertEquals("back", kind("back"))
    }

    @Test
    fun homeIsHome() {
        assertEquals("home", kind("home"))
    }

    @Test
    fun recentsIsRecents() {
        assertEquals("recents", kind("recents"))
    }

    @Test
    fun enterIsEnter() {
        assertEquals("enter", kind("enter"))
    }

    @Test
    fun closeAppCarriesThePackage() {
        val c = CommandLine.parse("close_app com.whatsapp")
        assertEquals("close_app", c?.kind)
        assertEquals("com.whatsapp", c?.text)
    }

    @Test
    fun closeAppWithoutPackageIsStillCloseApp() {
        assertEquals("close_app", kind("close_app"))
    }

    @Test
    fun unknownVerbIsAFailureNotEnter() {
        assertEquals("fail", kind("xyzzy شيء غريب"))
    }
}
