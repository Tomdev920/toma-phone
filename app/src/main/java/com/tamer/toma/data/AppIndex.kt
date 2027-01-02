package com.tamer.toma.data

import android.content.Intent
import android.content.pm.PackageManager

/**
 * فهرس التطبيقات اللي ليها أيقونة على الجهاز.
 * التطبيق **مش بيطابق أسماء** — بيبعت القايمة للموديل والموديل هو اللي يختار
 * الباكدج، وإحنا بنفتح اللي هو قال عليه بس.
 */
object AppIndex {

    private const val FILE = "apps.json"
    private const val TTL_MS = 12 * 60 * 60_000L

    data class App(val pkg: String, val label: String)

    @Volatile
    private var cache: List<App>? = null
    @Volatile
    private var cacheAt = 0L

    private const val COMPACT_LIMIT = 40

    /** من الذاكرة أو القرص — من غير أي مسح، عشان أول أمر مايستناش ٥ ثواني. */
    fun cached(ctx: android.content.Context): List<App> {
        cache?.let { return it }
        val f = ctx.filesDir.resolve(FILE)
        if (!f.exists()) return emptyList()
        val list = runCatching {
            val arr = org.json.JSONArray(f.readText())
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                App(o.optString("pkg"), o.optString("label"))
            }
        }.getOrDefault(emptyList())
        if (list.isNotEmpty()) cache = list
        return list
    }

    /** مسح القايمة في الخلفية وكتابتها على القرص — مش بيعطّل أي أمر. */
    fun refreshAsync(ctx: android.content.Context) {
        val app = ctx.applicationContext
        Thread {
            val started = System.currentTimeMillis()
            val f = app.filesDir.resolve(FILE)
            val known = cached(app)
            val age = if (f.exists()) System.currentTimeMillis() - f.lastModified() else Long.MAX_VALUE
            if (known.isNotEmpty() && age < TTL_MS) {
                TomaLog.line("APPS", "refresh-skip", "من الملف | age=${age / 60_000}min | count=${known.size}")
                return@Thread
            }
            // بنعيد المسح بس، والأسماء المعروفة بنستخدمها زي ما هي
            val list = scan(app.packageManager, known.associateBy { it.pkg })
            val took = System.currentTimeMillis() - started
            runCatching {
                val arr = org.json.JSONArray()
                list.forEach { arr.put(org.json.JSONObject().put("pkg", it.pkg).put("label", it.label)) }
                app.filesDir.resolve(FILE).writeText(arr.toString())
            }.onFailure { TomaLog.line("APPS", "cache-fail", "${it.message ?: ""}") }
            TomaLog.line("APPS", "refresh", "count=${list.size} | ${took}ms | disk=ok")
        }.start()
    }

    private fun scan(pm: PackageManager, known: Map<String, App> = emptyMap()): List<App> {
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = ArrayList<App>()
        runCatching {
            for (r in pm.queryIntentActivities(intent, 0)) {
                val pkg = r.activityInfo.packageName
                // loadLabel نداء غالي — بنستخدم الاسم المحفوظ لو عندنا
                val label = known[pkg]?.label
                    ?: runCatching { r.loadLabel(pm).toString() }.getOrDefault(pkg)
                list.add(App(pkg, label.ifBlank { pkg }))
            }
        }
        return list.distinctBy { it.pkg }.sortedBy { it.label }
    }

    fun all(pm: PackageManager): List<App> {
        val now = System.currentTimeMillis()
        val cached = cache
        // قايمة فاضية مش إجابة: كانت بتتخزن ٥ دقايق وبتخلي مطابقة الباكدج تفشل بعدها
        if (cached != null && cached.isNotEmpty() && now - cacheAt < 5 * 60_000L) return cached
        val unique = scan(pm)
        if (unique.isNotEmpty()) {
            cache = unique
            cacheAt = now
        }
        TomaLog.line("APPS", "index", "count=${unique.size}")
        return unique
    }

    /** مسح فوري متزامن — بيتنادى لما مطابقة تطبيق تفشل، عشان تطبيق لسه متثبت يبان. */
    fun rescanNow(pm: PackageManager): List<App> {
        val fresh = scan(pm)
        if (fresh.isNotEmpty()) {
            cache = fresh
            cacheAt = System.currentTimeMillis()
        }
        TomaLog.line("APPS", "rescan", "count=${fresh.size}")
        return fresh
    }

    /** القايمة كاملة، سطر لكل تطبيق: اسم — باكدج. ١٠٠ تطبيق عادي في طلب واحد. */
    /** اسم التطبيق اللي قدامنا بالعربي/الإنجليزي — عشان الموديل مايخمّنش. */
    fun labelOf(pm: PackageManager, pkg: String): String {
        if (pkg.isBlank()) return ""
        return runCatching {
            val info = pm.getApplicationInfo(pkg, 0)
            pm.getApplicationLabel(info).toString()
        }.getOrDefault(pkg)
    }

    fun renderCompact(apps: List<App>): String {
        if (apps.isEmpty()) return "(مفيش تطبيقات ظاهرة)"
        return apps.joinToString("\n") { "${it.label} — ${it.pkg}" }
    }

    fun renderFull(apps: List<App>): String =
        if (apps.isEmpty()) "(مفيش تطبيقات ظاهرة)"
        else apps.joinToString("\n") { "${it.label} — ${it.pkg}" }
}
