package com.tamer.toma.voice

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog

/**
 * المحادثة المستمرة: بعد ما تومة ترد، المايك بيفتح لوحده تاني — من غير ما تدوس.
 * بتقف لما: تسكت مرتين ورا بعض، أو تقول خلاص/سلام/كفاية، أو تدوس على الفقاعة.
 * ولو اتكلمت وهي بتتكلم، بتموّت صوتها وتسمعك (barge-in).
 */
object VoiceLoop {

    private val main = Handler(Looper.getMainLooper())

    /** كام مرة ورا بعض من غير كلام نقفل. */
    private const val MAX_SILENCE = 2
    private const val AFTER_REPLY_MS = 250L

    private val STOP_WORDS = listOf("خلاص", "سلام", "كفايه", "كفاية", "بطل", "وقف", "اسكت", "كفى")

    @Volatile private var active = false
    @Volatile private var ctx: Context? = null
    private var silenceStreak = 0
    private var turns = 0
    /** آخر نص جزئي — بنكمّل عليه لو الجلسة اتقطعت قبل آخر كلمة. */
    private var lastPartial = ""
    /** آخر رد اتقال — عشان ما نسمعش نفسنا ونحسبه أمر. */
    private var lastSpoken = ""

    fun isActive(): Boolean = active

    fun start(context: Context) {
        val app = context.applicationContext
        if (active) return
        // وضع Live لو مفعّل؛ لو فشل بنكمّل بالوضع الحالي زي ما هو
        if (Prefs.live(app)) {
            // من غير الخدمة الأمامية أندرويد بيمنع المايك في الخلفية و read بيرجع صفر
            TomaVoiceService.start(app)
            // لو فيه تعرّف كلام قديم ماسك المايك، لازم يتقفل الأول وإلا AudioRecord بياخد سكوت
            VoiceController.stopListening()
            VoiceController.stopSpeaking()
            val err = com.tamer.toma.live.LiveSession.start(app)
            if (err == null) {
                com.tamer.toma.access.BubbleController.clearMicPermission()
                active = true
                ctx = app
                lastPartial = ""
                TomaLog.line("LOOP", "live", "جلسة Live فتحت")
                return
            }
            if (err.contains("إذن")) {
                // مش هنروح للوضع الحالي: هو كمان محتاج مايك
                TomaLog.line("LOOP", "live-no-perm", err)
                com.tamer.toma.access.BubbleController.showMicPermission(app)
                return
            }
            TomaLog.line("LOOP", "live-failed", "$err — رجعت للوضع الحالي")
            Prefs.setLive(app, false)
        }
        active = true
        ctx = app
        lastPartial = ""
        silenceStreak = 0
        turns = 0
        Prefs.setContinuous(app, true)
        TomaVoiceService.start(app)
        TomaLog.line("LOOP", "start", "")
        listen()
    }

    /** Live وقع: بنرجع للوضع العادي بدل ما نفضل على جلسة ميتة. */
    fun fallbackToNormal(reason: String) {
        val app = ctx ?: return
        TomaLog.line("LOOP", "fallback", reason.take(60))
        Prefs.setLive(app, false)
        com.tamer.toma.live.LiveSession.stop(reason)
        if (!active) return
        VoiceRunner.setListening(true)
        listen()
    }

    fun stop(reason: String) {
        if (!active) return
        active = false
        silenceStreak = 0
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
    fun toggle(context: Context) {
        if (active) stop("دوسة على الفقاعة") else start(context)
    }

    private fun listen() {
        val app = ctx ?: return
        if (!active) return
        VoiceRunner.setListening(true)
        VoiceController.startListening(
            app,
            onPartial = {
                lastPartial = it
                VoiceRunner.setHeard(it)
            },
            onFinal = { raw ->
                // بعض المرات النتيجة النهائية أقصر من آخر جزئي (آخر كلمة اتقطعت)
                val heardNorm = raw.lowercase().trim()
                // صدى كلامنا نفسه: بنتجاهله ونرجع نسمع
                if (lastSpoken.isNotEmpty() && heardNorm.length > 6 && lastSpoken.contains(heardNorm)) {
                    TomaLog.line("LOOP", "echo", "سمعت كلامي — اتجاهل: ${raw.take(40)}")
                    lastSpoken = ""
                    lastPartial = ""
                    retry()
                    return@startListening
                }
                val text = when {
                    raw.isBlank() -> lastPartial
                    lastPartial.length > raw.length && lastPartial.startsWith(raw) -> lastPartial
                    else -> raw
                }
                lastPartial = ""
                TomaLog.line("VOICE", "final", "الجملة كاملة: ${text.take(120)}")
                silenceStreak = 0
                VoiceRunner.setListening(false)
                if (isStopWord(text)) {
                    VoiceRunner.sayNow(app, "تمام، سامعك لما تحتاجني")
                    stop("كلمة وقف: $text")
                } else {
                    turns += 1
                    TomaLog.line("LOOP", "turn", "#$turns | ${text.take(40)}")
                    VoiceRunner.run(app, text) { afterReply() }
                }
            },
            onError = { why ->
                VoiceRunner.setListening(false)
                if (!active) return@startListening
                silenceStreak += 1
                TomaLog.line("LOOP", "silence", "streak=$silenceStreak | $why")
                if (silenceStreak >= MAX_SILENCE) stop("سكت") else retry()
            },
            onSpeechStart = { if (VoiceController.isSpeaking()) VoiceController.stopSpeaking() },
            onAmp = { VoiceRunner.setAmp(it) }
        )
    }

    /** الرد خلص — بنفتح المايك تاني بعد لحظة قصيرة. */
    private fun afterReply() {
        if (!active) return
        lastSpoken = VoiceRunner.state.value.lastSay.lowercase().trim()
        main.postDelayed({ if (active) listen() }, AFTER_REPLY_MS)
    }

    private fun retry() {
        main.postDelayed({ if (active) listen() }, 500L)
    }

    private fun isStopWord(text: String): Boolean {
        val t = text.trim()
        if (t.isEmpty()) return false
        return STOP_WORDS.any { t == it || t.startsWith("$it ") || t.endsWith(" $it") }
    }
}
