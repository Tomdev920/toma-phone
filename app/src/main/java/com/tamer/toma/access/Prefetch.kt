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

    @Volatile private var elements: List<UiElement>? = null
    @Volatile private var pkg: String = ""
    @Volatile private var at: Long = 0L
    @Volatile private var running = false

    /** بيتنادى أول ما يبان كلام — قراءة واحدة في الخلفية. */
    fun start(svc: TomaAccessibilityService?) {
        if (svc == null || running) return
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
        if (age > MAX_AGE_MS || nowPkg != pkg) {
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
