package com.tamer.toma.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog

/**
 * حلقة واحدة بس: جلسة Live. مفيش وضع تاني ومفيش رجوع لوضع تاني.
 * لو الجلسة وقعت بترجع لوحدها، والمايك بيفضل شغال، والفقاعة بتقول «مستني النت».
 */
object VoiceLoop {

    private val main = Handler(Looper.getMainLooper())

    @Volatile private var active = false
    @Volatile private var ctx: Context? = null

    fun isActive(): Boolean = active

    fun start(context: Context) {
        val app = context.applicationContext
        if (active) return
        active = true
        ctx = app
        Prefs.setContinuous(app, true)
        TomaLog.line("LOOP", "start", "")
        openSession(app, attempt = 0)
    }

    /** محاولة فتح جلسة؛ لو فشلت بنعيد في الخلفية بحد أقصى 15 ثانية بين المحاولات. */
    private fun openSession(app: Context, attempt: Int) {
        if (!active) return
        TomaVoiceService.start(app)
        VoiceController.stopListening()
        VoiceController.stopSpeaking()
        // الجلسة مفتوحة من الـprewarm: الدوسة بتفتح المايك بس، مفيش فتح جديد
        if (com.tamer.toma.live.LiveSession.releasePrewarm(app)) {
            com.tamer.toma.access.BubbleController.clearMicPermission()
            TomaLog.line("LOOP", "open", "جلسة مفتوحة من الـprewarm | attempt=$attempt")
            return
        }
        val err = com.tamer.toma.live.LiveSession.start(app)
        if (err == null) {
            com.tamer.toma.access.BubbleController.clearMicPermission()
            TomaLog.line("LOOP", "open", "جلسة فتحت | attempt=$attempt")
            return
        }
        TomaLog.line("LOOP", "open-fail", "$err | attempt=$attempt")
        if (err.contains("إذن")) {
            com.tamer.toma.access.BubbleController.showMicPermission(app)
            return
        }
        com.tamer.toma.data.Recover.hit("open-retry", 0L, attempt + 1)
        main.postDelayed(
            { if (active) openSession(app, attempt + 1) },
            minOf(15_000L, 2000L * (attempt + 1))
        )
    }

    fun stop(reason: String) {
        if (!active) return
        active = false
        ctx?.let { Prefs.setContinuous(it, false) }
        VoiceController.stopListening()
        VoiceController.stopSpeaking()
        com.tamer.toma.live.LiveSession.stop(reason)
        VoiceRunner.cancel("الحلقة اتقفلت: $reason")
        VoiceRunner.setListening(false)
        TomaVoiceService.stop(ctx)
        TomaLog.line("LOOP", "stop", reason.take(60))
    }

    /** الفقاعة بتنده هنا: لو شغالة تقفل، ولو مقفولة تفتح. */
    private var lastToggleAt = 0L

    /** دوسة على الفقاعة: بتفتح لو مقفولة، ومابتقفلش جلسة شغالة. القفل بالضغط الطويل. */
    fun startIfIdle(context: Context) {
        if (active) {
            TomaLog.line("LOOP", "tap-while-live", "الجلسة شغالة — الدوسة مابتقفلهاش")
            return
        }
        start(context)
    }

    /** دوسة على الفقاعة — بدبانس عشان دوسة سريعة وقت الفتح ما تقفلش الجلسة. */
    fun toggle(context: Context) {
        val now = System.currentTimeMillis()
        if (now - lastToggleAt < 1500L) {
            TomaLog.line("LOOP", "toggle-ignored", "${now - lastToggleAt}ms من آخر دوسة")
            return
        }
        lastToggleAt = now
        if (active) stop("دوسة على الفقاعة") else start(context)
    }
}
