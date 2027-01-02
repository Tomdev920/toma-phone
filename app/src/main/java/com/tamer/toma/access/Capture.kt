package com.tamer.toma.access

import android.content.Context
import com.tamer.toma.data.RecipeStore
import com.tamer.toma.data.TomaLog

/**
 * وضع التسجيل: المستخدم بيقول «سجّل حركة كذا»، وبعدها بيعملها بإيده مرة واحدة.
 * إحنا بنلقط كل دوسة مع اسم العنصر اللي اتلمس، وبنحفظها كوصفة تتكرر بعد كده
 * بنفس أسماء العناصر — من غير إحداثيات.
 */
object Capture {

    @Volatile private var active = false
    @Volatile private var name = ""
    @Volatile private var startPkg = ""
    @Volatile private var startAt = 0L

    private val steps = java.util.Collections.synchronizedList(ArrayList<RecipeStore.Step>())

    fun recording(): Boolean = active
    fun name(): String = name

    fun start(ctx: Context, recipeName: String): String {
        RecipeStore.init(ctx)
        val id = idOf(recipeName)
        if (id.isEmpty()) return "محتاج اسم للحركة اللي هسجّلها"
        name = id
        startPkg = runCatching { TomaAccessibilityService.instance?.currentPackage().orEmpty() }
            .getOrDefault("")
        startAt = System.currentTimeMillis()
        synchronized(steps) { steps.clear() }
        active = true
        TomaLog.line("CAPTURE", "start", "id=$id | from=$startPkg")
        return "سجّل: اعمل الحركة على الشاشة وبعدها قول «خلص التسجيل»"
    }

    /** بينادي من حدث الدوس في خدمة الوصول. */
    fun noteClick(pkg: String, label: String) {
        if (!active) return
        val clean = label.trim()
        if (clean.isEmpty()) return
        synchronized(steps) {
            if (steps.size >= 30) return
            val last = steps.lastOrNull()
            if (last != null && last.move == "tap" && last.arg == clean) return
            steps.add(RecipeStore.Step("tap", clean))
        }
        TomaLog.line("CAPTURE", "click", "$pkg | $clean")
    }

    fun stop(ctx: Context): String {
        if (!active) return "مفيش تسجيل شغال"
        active = false
        val list = synchronized(steps) { ArrayList(steps) }
        if (list.isEmpty()) {
            TomaLog.line("CAPTURE", "empty", "id=$name")
            return "مفيش أي دوسة اتسجلت — جرّب تاني واعمل الحركة على الشاشة"
        }
        // لو الحركة بتبدأ من تطبيق تاني، أول خطوة تفتحه
        val out = ArrayList<RecipeStore.Step>()
        val pkgNow = runCatching { TomaAccessibilityService.instance?.currentPackage().orEmpty() }
            .getOrDefault("")
        if (startPkg.isNotEmpty() && pkgNow.isNotEmpty() && startPkg != pkgNow) {
            out.add(RecipeStore.Step("open_app", startPkg))
        }
        out.addAll(list)
        RecipeStore.save(name, out)
        TomaLog.line(
            "CAPTURE", "stop",
            "id=$name | steps=${out.size} | ${(System.currentTimeMillis() - startAt)}ms"
        )
        return "سجّلت «$name» — ${out.size} خطوة. جرّبها بقول «نفّذ $name»"
    }

    private fun idOf(raw: String): String = raw.trim().lowercase()
        .replace(' ', '_')
        .replace(Regex("[^\\p{L}\\p{N}_]"), "")
        .take(40)
}
