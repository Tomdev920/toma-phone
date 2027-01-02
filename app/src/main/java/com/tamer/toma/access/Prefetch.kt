package com.tamer.toma.access

import android.os.SystemClock
import com.tamer.toma.data.TomaLog

/**
 * قراءة الشاشة بتبدأ أول ما الصوت يبان، مش بعد ما الجملة تخلص.
 * المكسب كله وقت حقيقي: القراءة بتحصل في نفس لحظة الكلام.
 * لو الشاشة اتغيّرت أو القراءة بقت قديمة، بنرميها ونقرأ من جديد.
 */
object Prefetch {

    private const val MAX_AGE_MS = 4500L

    /** لو الشاشة ما اتغيّرتش، القراءة تفضل صالحة أطول بدل ما تترمي وتتعاد. */
    private const val SAME_SCREEN_MAX_AGE_MS = 8000L

    @Volatile private var elements: List<UiElement>? = null
    @Volatile private var pkg: String = ""
    @Volatile private var at: Long = 0L
    @Volatile private var running = false

    /**
     * بيتنادى أول ما يبان كلام — قراءة واحدة في الخلفية.
     * [hint] نص اللي بيتكلم: لو الوجهة اللي بيطلبها هي نفس التطبيق اللي قدامه
     * مفيش أي مكسب من القراءة، فبنوفّرها.
     */
    fun start(svc: TomaAccessibilityService?, hint: String = "") {
        if (svc == null || running) return
        if (hint.isNotBlank()) {
            val now = runCatching { svc.currentPackage() }.getOrDefault("")
            val app = com.tamer.toma.data.AppIndex.cached(svc)
                .firstOrNull { it.pkg == now && it.label.isNotBlank() && hint.contains(it.label) }
            if (app != null) {
                TomaLog.line("PREFETCH", "skip", "same-app | ${app.label} ($now)")
                return
            }
        }
        running = true
        val t0 = SystemClock.elapsedRealtime()
        Thread {
            try {
                val list = runCatching { svc.dumpScreen() }.getOrNull()
                if (list != null) {
                    elements = list
                    pkg = runCatching { svc.currentPackage() }.getOrDefault("?")
                    at = SystemClock.elapsedRealtime()
                    TomaLog.line("PREFETCH", "ready", "${list.size} عنصر | ${at - t0}ms | $pkg")
                }
            } catch (t: Throwable) {
                TomaLog.line("PREFETCH", "fail", t.javaClass.simpleName)
            } finally {
                running = false
            }
        }.start()
    }

    /** بياخد القراءة لو لسه طازة وعلى نفس الشاشة، وإلا null. */
    fun take(svc: TomaAccessibilityService): List<UiElement>? {
        val list = elements ?: return null
        val age = SystemClock.elapsedRealtime() - at
        val nowPkg = runCatching { svc.currentPackage() }.getOrDefault("?")
        // نفس الشاشة: القراءة لسه صالحة أطول — الشاشة ما اتغيّرتش يعني البيانات ما اتغيّرتش
        val maxAge = if (nowPkg == pkg) SAME_SCREEN_MAX_AGE_MS else MAX_AGE_MS
        if (age > maxAge || nowPkg != pkg) {
            TomaLog.line("PREFETCH", "stale", "${age}ms | $pkg → $nowPkg")
            elements = null
            return null
        }
        elements = null
        TomaLog.line("PREFETCH", "hit", "${age}ms | ${list.size} عنصر")
        return list
    }

    fun clear() {
        elements = null
        at = 0L
        pkg = ""
    }
}
