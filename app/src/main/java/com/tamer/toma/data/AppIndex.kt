package com.tamer.toma.data

import android.content.Intent
import android.content.pm.PackageManager

/**
 * فهرس التطبيقات اللي ليها أيقونة على الجهاز، بمطابقة عربية/إنجليزية بعد التطبيع.
 * الهدف: «يوتيوب» توصل لتطبيق YouTube الحقيقي مهما كان اسمه على الجهاز.
 */
object AppIndex {

    data class App(val pkg: String, val label: String, val normLabel: String, val normPkg: String)

    data class Match(val app: App?, val candidates: List<String>)

    @Volatile
    private var cache: List<App>? = null
    @Volatile
    private var cacheAt = 0L

    /** تطبيع: نشيل التشكيل، نوحّد الألف والتاء المربوطة والياء، ونشيل المسافات والرموز. */
    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            when (ch) {
                in '\u064B'..'\u0652' -> Unit          // تشكيل
                '\u0640' -> Unit                        // تطويل
                'أ', 'إ', 'آ', 'ٱ' -> sb.append('ا')
                'ة' -> sb.append('ه')
                'ى' -> sb.append('ي')
                'ؤ' -> sb.append('و')
                'ئ' -> sb.append('ي')
                else -> {
                    if (ch.isLetterOrDigit()) sb.append(ch.lowercaseChar())
                }
            }
        }
        return sb.toString()
    }

    fun all(pm: PackageManager): List<App> {
        val now = System.currentTimeMillis()
        val cached = cache
        if (cached != null && now - cacheAt < 60_000L) return cached
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = ArrayList<App>()
        runCatching {
            for (r in pm.queryIntentActivities(intent, 0)) {
                val pkg = r.activityInfo.packageName
                val label = runCatching { r.loadLabel(pm).toString() }.getOrDefault(pkg)
                if (label.isBlank()) continue
                list.add(App(pkg, label, normalize(label), normalize(pkg)))
            }
        }
        // شيل التكرار (نفس التطبيق ممكن يطلع بأكتر من نشاط)
        val unique = list.distinctBy { it.pkg }.sortedBy { it.label }
        cache = unique
        cacheAt = now
        TomaLog.line("APPS", "index", "count=${unique.size}")
        return unique
    }

    fun find(pm: PackageManager, query: String): Match {
        val apps = all(pm)
        val q = normalize(query)
        if (q.isEmpty()) return Match(null, emptyList())

        fun score(a: App): Int = when {
            a.normLabel == q -> 100
            a.normLabel.startsWith(q) -> 90
            a.normLabel.contains(q) -> 80
            a.normPkg == q -> 75
            a.normPkg.contains(q) -> 60
            q.contains(a.normLabel) && a.normLabel.length >= 3 -> 50
            else -> 0
        }

        val scored = apps.map { it to score(it) }.filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<App, Int>> { it.second }.thenBy { it.first.label.length })

        if (scored.isEmpty()) {
            // أقرب 4 أسماء عشان المستخدم يشوف إحنا شايفين إيه
            val near = apps.sortedBy { editDistance(it.normLabel, q) }.take(4).map { it.label }
            return Match(null, near)
        }
        return Match(scored.first().first, scored.drop(1).take(3).map { it.first.label })
    }

    private fun editDistance(a: String, b: String): Int {
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        val cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            prev = cur.copyOf()
        }
        return prev[b.length]
    }
}
