package com.tamer.toma

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.ScrollView
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.tamer.toma.access.TomaAccessibilityService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * الاختبار الآلي اللي بيشتغل على جهاز حقيقي في Test Lab.
 * بيشغّل خدمة الوصول بنفسه من غير أي إعداد يدوي، وبعدين بيمرّر كل حركة
 * على محرّك الحركة الحقيقي ويتأكد من الأثر (عداد الضغط، موضع الليستة، نص الخانة، نهاية السحب)
 * — مش من قيمة dispatchGesture اللي معناها «اتقبل» بس.
 */
@RunWith(AndroidJUnit4::class)
class GestureEngineTest {

    private val auto get() = InstrumentationRegistry.getInstrumentation().uiAutomation
    private val ctx get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Before
    fun enableService() {
        auto.executeShellCommand(
            "settings put secure enabled_accessibility_services " +
                "com.tamer.toma/com.tamer.toma.access.TomaAccessibilityService"
        ).close()
        auto.executeShellCommand("settings put secure accessibility_enabled 1").close()
        val deadline = SystemClock.uptimeMillis() + 20_000
        while (TomaAccessibilityService.instance == null && SystemClock.uptimeMillis() < deadline) {
            SystemClock.sleep(300)
        }
        assertNotNull("خدمة الوصول مش اتوصلت", TomaAccessibilityService.instance)
    }

    private fun <T> onMain(s: ActivityScenario<TestActivity>, f: (TestActivity) -> T): T {
        var out: T? = null
        s.onActivity { out = f(it) }
        @Suppress("UNCHECKED_CAST")
        return out as T
    }

    private fun boundsOf(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun indexOf(svc: TomaAccessibilityService, v: View): Int {
        val b = boundsOf(v)
        return svc.dumpScreen().indexOfFirst { it.bounds.contains(b.centerX(), b.centerY()) }
    }

    private fun bringBack() {
        ctx.startActivity(
            Intent(ctx, TestActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        )
        SystemClock.sleep(1200)
    }

    @Test
    fun gesturesHaveEffect() {
        val svc = TomaAccessibilityService.instance!!
        ActivityScenario.launch(TestActivity::class.java).use { s ->
            SystemClock.sleep(800)

            // ١ ضغط على عنصر برقمه
            val clicks0 = onMain(s) { it.counters()[0] }
            val iBtn = onMain(s) { indexOf(svc, it.views()[0]) }
            assertTrue("زر الاختبار مش موجود في الشجرة", iBtn >= 0)
            svc.tapElement(iBtn)
            SystemClock.sleep(500)
            assertTrue("الضغط على العنصر ماغيّرش العداد", onMain(s) { it.counters()[0] } > clicks0)

            // ٢ ضغط بإحداثيات
            val clicks1 = onMain(s) { it.counters()[0] }
            val b2 = onMain(s) { boundsOf(it.views()[0]) }
            svc.tapAt(b2.centerX().toFloat(), b2.centerY().toFloat())
            SystemClock.sleep(500)
            assertTrue("الضغط بالإحداثيات ماغيّرش العداد", onMain(s) { it.counters()[0] } > clicks1)

            // ٣ ضغط طويل
            val long0 = onMain(s) { it.counters()[1] }
            val iLong = onMain(s) { indexOf(svc, it.views()[4]) }
            assertTrue("عنصر الضغط الطويل مش موجود", iLong >= 0)
            svc.longPressElement(iLong)
            SystemClock.sleep(900)
            assertTrue("الضغط الطويل ماسمعش", onMain(s) { it.counters()[1] } > long0)

            // ٤ سوايب رأسي
            val list0 = onMain(s) { (it.views()[7] as ScrollView).scrollY }
            val lb = onMain(s) { boundsOf(it.views()[7]) }
            svc.swipe(
                lb.centerX().toFloat(), lb.top + lb.height() * 0.8f,
                lb.centerX().toFloat(), lb.top + lb.height() * 0.2f, 300
            )
            SystemClock.sleep(700)
            assertTrue("السوايب الرأسي ماحركش الليستة", onMain(s) { (it.views()[7] as ScrollView).scrollY } > list0)

            // ٥ سوايب أفقي
            val h0 = onMain(s) { (it.views()[6] as HorizontalScrollView).scrollX }
            val hb = onMain(s) { boundsOf(it.views()[6]) }
            svc.swipe(
                hb.left + hb.width() * 0.8f, hb.centerY().toFloat(),
                hb.left + hb.width() * 0.2f, hb.centerY().toFloat(), 300
            )
            SystemClock.sleep(700)
            assertTrue("السوايب الأفقي ماحركش الشريط", onMain(s) { (it.views()[6] as HorizontalScrollView).scrollX } > h0)

            // ٦ دراج ماسك
            val drag0 = onMain(s) { it.counters()[2] }
            val db = onMain(s) { boundsOf(it.views()[5]) }
            svc.swipe(
                db.centerX().toFloat(), db.centerY().toFloat(),
                db.centerX() + 260f, db.centerY().toFloat(), 900
            )
            SystemClock.sleep(800)
            assertTrue("الدراج ماحركش العنصر", onMain(s) { it.counters()[3] } != drag0)

            // ٧ أمر السكرول
            val list1 = onMain(s) { (it.views()[7] as ScrollView).scrollY }
            svc.scroll("down")
            SystemClock.sleep(700)
            assertTrue("أمر السكرول ماحركش الليستة", onMain(s) { (it.views()[7] as ScrollView).scrollY } != list1)

            // ٨ كتابة في الخانة المختارة
            onMain(s) { a ->
                (a.views()[1] as EditText).setText("")
                (a.views()[2] as EditText).setText("")
            }
            val iA = onMain(s) { indexOf(svc, it.views()[1]) }
            assertTrue("خانة أ مش موجودة", iA >= 0)
            assertTrue("الكتابة في الخانة فشلت", svc.typeInto(iA, "مرحبا"))
            SystemClock.sleep(600)
            assertEquals("النص مش في الخانة أ", "مرحبا", onMain(s) { (it.views()[1] as EditText).text.toString() })
            assertEquals("النص اتكتب في الخانة الغلط", "", onMain(s) { (it.views()[2] as EditText).text.toString() })

            // ٩ الكتابة في عنصر مش خانة لازم تترفض
            val iPlain = onMain(s) { indexOf(svc, it.views()[3]) }
            assertTrue("النص العادي مش موجود", iPlain >= 0)
            assertFalse("الكتابة في عنصر مش خانة اتقبلت", svc.typeInto(iPlain, "لازم ترفض"))

            // ١٠ الرجوع
            onMain(s) { it.setScreenB(true) }
            SystemClock.sleep(400)
            assertTrue("زر الرجوع مارجعش", svc.goBack())
            SystemClock.sleep(700)
            assertFalse("شاشة ب لسه ظاهرة بعد الرجوع", onMain(s) { it.screenBVisible() })

            // ١١ الهوم — التطبيق لازم يخرج من المقدمة
            assertTrue("أمر الهوم فشل", svc.goHome())
            SystemClock.sleep(1500)
            assertFalse("الهوم ماخرجش التطبيق من المقدمة", onMain(s) { it.hasWindowFocus() })
            bringBack()

            // ١٢ التطبيقات الأخيرة
            assertTrue("أمر recents فشل", svc.recents())
            SystemClock.sleep(1500)
            assertFalse("recents ماخرجش التطبيق من المقدمة", onMain(s) { it.hasWindowFocus() })
            bringBack()
        }
    }
}
