package com.tamer.toma

import android.content.Intent
import android.graphics.Rect
import android.os.Bundle
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.tamer.toma.access.TomaAccessibilityService
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * شاشة الاختبار: بتحرّك محرّك الحركة الحقيقي (نفس الخدمة اللي بتشتغل على أي تطبيق)
 * على Views حقيقية، وكل اختبار بيتأكد من أثره بنفسه.
 * مفيش حاجة بتشتغل لوحدها — لازم حد يفتح الشاشة ويضغط «شغّل».
 */
class TestActivity : ComponentActivity() {

    /** الاختبار الآلي بيوصل للشاشة من هنا. */
    companion object {
        @Volatile
        var current: TestActivity? = null
    }

    internal fun counters(): IntArray = intArrayOf(clicks, longPresses, dragStartX, dragEndX)
    internal fun views() = arrayOf<View>(btn, fieldA, fieldB, plain, longTarget, dragView, hStrip, vList)
    internal fun setScreenB(on: Boolean) {
        screenB.visibility = if (on) View.VISIBLE else View.GONE
    }
    internal fun screenBVisible(): Boolean = screenB.visibility == View.VISIBLE

    private var clicks = 0
    private var longPresses = 0
    private var dragEndX = -1
    private var dragStartX = -1
    private var paused = false

    private lateinit var btn: Button
    private lateinit var fieldA: EditText
    private lateinit var fieldB: EditText
    private lateinit var plain: TextView
    private lateinit var longTarget: TextView
    private lateinit var dragView: TextView
    private lateinit var hStrip: HorizontalScrollView
    private lateinit var vList: ScrollView
    private lateinit var screenB: LinearLayout
    private lateinit var out: TextView
    private lateinit var root: LinearLayout
    private lateinit var outer: ScrollView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24, 24, 24, 24)
        }

        val title = TextView(this).apply {
            text = "اختبار الحركة — كل سطر بيتأكد من نتيجته"
            textSize = 16f
        }
        root.addView(title)

        btn = Button(this).apply { text = "زر الاختبار"; setOnClickListener { clicks += 1 } }
        root.addView(btn)

        fieldA = EditText(this).apply { hint = "خانة أ" }
        root.addView(fieldA)
        fieldB = EditText(this).apply { hint = "خانة ب" }
        root.addView(fieldB)

        plain = TextView(this).apply { text = "نص عادي مش خانة"; textSize = 15f }
        root.addView(plain)

        longTarget = TextView(this).apply {
            text = "اضغط طويل هنا"
            textSize = 15f
            setPadding(0, 24, 0, 24)
            isLongClickable = true
            setOnLongClickListener {
                longPresses += 1
                true
            }
        }
        root.addView(longTarget)

        dragView = TextView(this).apply {
            text = "اسحبني"
            textSize = 15f
            setPadding(30, 24, 30, 24)
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    MotionEvent.ACTION_DOWN -> {
                        dragStartX = v.x.toInt()
                        true
                    }
                    MotionEvent.ACTION_MOVE -> {
                        v.x = ev.rawX - v.width / 2f
                        true
                    }
                    MotionEvent.ACTION_UP -> {
                        dragEndX = v.x.toInt()
                        true
                    }
                    else -> false
                }
            }
        }
        root.addView(dragView)

        hStrip = HorizontalScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 140)
            isHorizontalScrollBarEnabled = true
        }
        val wide = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(4000, LinearLayout.LayoutParams.MATCH_PARENT)
            repeat(12) { i ->
                addView(TextView(this@TestActivity).apply {
                    text = "عنصر $i   "
                    textSize = 15f
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(24, 0, 24, 0)
                })
            }
        }
        hStrip.addView(wide)
        root.addView(hStrip)

        vList = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 300)
        }
        val column = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        repeat(40) { i ->
            column.addView(TextView(this@TestActivity).apply {
                text = "سطر رقم $i"
                textSize = 15f
                setPadding(0, 18, 0, 18)
            })
        }
        vList.addView(column)
        root.addView(vList)

        screenB = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            addView(TextView(this@TestActivity).apply { text = "شاشة تانية — زر الرجوع لازم يرجّع من هنا" })
        }
        root.addView(screenB)

        val run = Button(this).apply {
            text = "شغّل الاختبار"
            setOnClickListener { startSuite() }
        }
        root.addView(run)

        out = TextView(this).apply {
            textSize = 12f
            setPadding(0, 16, 0, 0)
        }
        root.addView(out)

        val scroller = ScrollView(this).apply { addView(root) }
        outer = scroller
        setContentView(scroller)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (screenB.visibility == View.VISIBLE) {
                    screenB.visibility = View.GONE
                } else {
                    finish()
                }
            }
        })
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        paused = true
    }

    override fun onResume() {
        super.onResume()
        paused = false
    }

    // ---------- الهارنس ----------

    private fun boundsOf(v: View): Rect {
        val loc = IntArray(2)
        v.getLocationOnScreen(loc)
        return Rect(loc[0], loc[1], loc[0] + v.width, loc[1] + v.height)
    }

    private fun startSuite() {
        out.text = "بيشتغل..."
        lifecycleScope.launch {
            val lines = ArrayList<String>()
            var pass = 0
            var fail = 0
            fun check(name: String, ok: Boolean, detail: String) {
                if (ok) pass++ else fail++
                val line = "${if (ok) "pass" else "fail"} | $name | $detail"
                TomaLog.line("TEST", if (ok) "pass" else "fail", "$name | $detail")
                lines.add(line)
                runOnUiThread { out.text = lines.joinToString("\n") }
            }

            withContext(Dispatchers.IO) {
                val svc = TomaAccessibilityService.instance
                if (svc == null) {
                    check("service", false, "خدمة الوصول مقفولة — الاختبار محتاجها")
                    return@withContext
                }
                check("service", true, "متوصلة")

                fun indexOf(v: View): Int {
                    val b = boundsOf(v)
                    val els = svc.dumpScreen()
                    return els.indexOfFirst { it.bounds.contains(b.centerX(), b.centerY()) }
                }

                // ١ ضغط على عنصر برقمه
                val before1 = clicks
                val iBtn = indexOf(btn)
                val t1 = iBtn >= 0 && svc.tapElement(iBtn)
                delay(400)
                check("tap-element", t1 && clicks > before1, "index=$iBtn | clicks=$clicks")

                // ٢ ضغط بإحداثيات
                val before2 = clicks
                val b2 = boundsOf(btn)
                val t2 = svc.tapAt(b2.centerX().toFloat(), b2.centerY().toFloat())
                delay(400)
                check("tap-coords", t2 && clicks > before2, "clicks=$clicks")

                // ٣ ضغط طويل
                val before3 = longPresses
                val iLong = indexOf(longTarget)
                val t3 = iLong >= 0 && svc.longPressElement(iLong)
                delay(700)
                check("long-press", t3 && longPresses > before3, "index=$iLong | longPresses=$longPresses")

                // ٤ سوايب رأسي على الليستة — بنقيس مين اللي تحت النقطة ومين اللي اتحرك فعلاً
                val before4 = vList.scrollY
                val outerBefore4 = outer.scrollY
                val lb = boundsOf(vList)
                TomaLog.line(
                    "TEST", "probe",
                    "v | ${svc.scrollProbe(lb.centerX().toFloat(), lb.top + lb.height() * 0.8f)}"
                )
                val t4 = svc.swipe(
                    lb.centerX().toFloat(), lb.top + lb.height() * 0.8f,
                    lb.centerX().toFloat(), lb.top + lb.height() * 0.2f, 300
                )
                delay(600)
                TomaLog.line(
                    "TEST", "after",
                    "v | list=$before4→${vList.scrollY} | outer=$outerBefore4→${outer.scrollY}"
                )
                check(
                    "swipe-vertical",
                    t4 && (vList.scrollY > before4 || outer.scrollY != outerBefore4),
                    "scrollY=$before4→${vList.scrollY} | outer=$outerBefore4→${outer.scrollY}"
                )

                // ٥ سوايب أفقي على الشريط — الواجهة RTL فبنقيس الاتجاهين
                val before5 = hStrip.scrollX
                val hb = boundsOf(hStrip)
                TomaLog.line(
                    "TEST", "probe",
                    "h | ${svc.scrollProbe(hb.left + hb.width() * 0.8f, hb.centerY().toFloat())}"
                )
                val t5a = svc.swipe(
                    hb.left + hb.width() * 0.8f, hb.centerY().toFloat(),
                    hb.left + hb.width() * 0.2f, hb.centerY().toFloat(), 300
                )
                delay(500)
                val after5a = hStrip.scrollX
                val t5b = if (after5a == before5) svc.swipe(
                    hb.left + hb.width() * 0.2f, hb.centerY().toFloat(),
                    hb.left + hb.width() * 0.8f, hb.centerY().toFloat(), 300
                ) else false
                delay(500)
                val after5 = hStrip.scrollX
                TomaLog.line(
                    "TEST", "after",
                    "h | $before5 → $after5a → $after5 | rev=${t5b}"
                )
                check(
                    "swipe-horizontal",
                    (t5a || t5b) && after5 != before5,
                    "scrollX=$before5→$after5a→$after5"
                )

                // ٦ دراج ماسك
                val db = boundsOf(dragView)
                val startX = dragView.x.toInt()
                val t6 = svc.swipe(
                    db.centerX().toFloat(), db.centerY().toFloat(),
                    db.centerX() + 260f, db.centerY().toFloat(), 900
                )
                delay(600)
                check("drag", t6 && dragEndX != startX, "left=$startX→$dragEndX")

                // ٧ أمر السكرول بتاعنا
                val before7 = vList.scrollY
                val t7 = svc.scroll("down")
                delay(600)
                check("scroll-action", t7 && vList.scrollY != before7, "scrollY=$before7→${vList.scrollY}")

                // ٨ كتابة في الخانة المختارة
                withContext(Dispatchers.Main) {
                    fieldA.setText("")
                    fieldB.setText("")
                }
                val iA = indexOf(fieldA)
                val t8 = iA >= 0 && svc.typeInto(iA, "مرحبا")
                delay(500)
                check("type-field", t8 && fieldA.text.toString() == "مرحبا" && fieldB.text.isEmpty(), "A='${fieldA.text}' B='${fieldB.text}'")

                // ٩ الكتابة في عنصر مش خانة لازم تترفض
                val iPlain = indexOf(plain)
                val t9 = iPlain >= 0 && svc.typeInto(iPlain, "لازم ترفض")
                delay(300)
                check("type-non-field", !t9, "index=$iPlain | refused=${!t9}")

                // ١٠ الرجوع
                withContext(Dispatchers.Main) { screenB.visibility = View.VISIBLE }
                delay(300)
                val t10 = svc.goBack()
                delay(600)
                check("back", t10 && screenB.visibility == View.GONE, "screenB=${screenB.visibility}")

                // ١١ الهوم — لازم الشاشة تخرج من المقدمة
                paused = false
                val t11 = svc.goHome()
                delay(1500)
                check("home", t11 && paused, "paused=$paused")
                withContext(Dispatchers.Main) {
                    startActivity(Intent(this@TestActivity, TestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                delay(1200)

                // ١٢ التطبيقات الأخيرة
                paused = false
                val t12 = svc.recents()
                delay(1500)
                check("recents", t12 && paused, "paused=$paused")
                withContext(Dispatchers.Main) {
                    startActivity(Intent(this@TestActivity, TestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                delay(800)

                TomaLog.line("TEST", "summary", "pass=$pass fail=$fail")
                lines.add("— النتيجة: $pass نجح، $fail فشل —")
            }
            out.text = lines.joinToString("\n")
        }
    }
}
