package com.tamer.toma.data

import android.content.Intent
import android.content.pm.PackageManager

/**
 * فهرس التطبيقات اللي ليها أيقونة على الجهاز.
 * التطبيق **مش بيطابق أسماء** — بيبعت القايمة للموديل والموديل هو اللي يختار
 * الباكدج، وإحنا بنفتح اللي هو قال عليه بس.
 */
object AppIndex {

    data class App(val pkg: String, val label: String)

    @Volatile
    private var cache: List<App>? = null
    @Volatile
    private var cacheAt = 0L

    private const val COMPACT_LIMIT = 40

    fun all(pm: PackageManager): List<App> {
        val now = System.currentTimeMillis()
        val cached = cache
        if (cached != null && now - cacheAt < 5 * 60_000L) return cached
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = ArrayList<App>()
        runCatching {
            for (r in pm.queryIntentActivities(intent, 0)) {
                val pkg = r.activityInfo.packageName
                val label = runCatching { r.loadLabel(pm).toString() }.getOrDefault(pkg)
                list.add(App(pkg, label.ifBlank { pkg }))
            }
        }
        val unique = list.distinctBy { it.pkg }.sortedBy { it.label }
        cache = unique
        cacheAt = now
        TomaLog.line("APPS", "index", "count=${unique.size}")
        return unique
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
