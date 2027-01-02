package com.tamer.toma.voice

import android.content.Context
import androidx.compose.runtime.mutableStateOf
import com.tamer.toma.access.AgentLoop
import com.tamer.toma.access.TomaAccessibilityService
import com.tamer.toma.data.CommandLog
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.RecentCommands
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * المسار الواحد للأوامر: صوت أو كتابة، من الفقاعة أو من الشاشة.
 * أمر جديد بيلغي اللي شغال، وأي نتيجة توصل بعد كده بتترمي كـstale.
 */
object VoiceRunner {

    data class State(
        val listening: Boolean = false,
        val busy: Boolean = false,
        val heard: String = "",
        val lastSay: String = "",
        val phase: String = "idle",      // think | act
        val step: String = "",           // الخطوة اللي بتتنفذ دلوقتي
        val amp: Float = 0f,             // مستوى الصوت من المايك 0..1
        val lastOk: Boolean? = null,
        val lastAt: Long = 0L
    )

    val state = mutableStateOf(State())

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runJob: Job? = null
    private var seq = 0

    fun toggleListening(ctx: Context) {
        if (state.value.listening) {
            stopListening()
            return
        }
        if (!TomaAccessibilityService.isConnected()) {
            say(ctx, "خدمة الوصول مقفولة — فعّلها من إعدادات أندرويد")
            return
        }
        if (!Prefs.hasKey(ctx)) {
            say(ctx, "مفيش مفتاح Gemini — افتح التطبيق وحطّه")
            return
        }
        state.value = state.value.copy(listening = true, heard = "")
        resetInstant()
        VoiceController.ensureInit(ctx)
        VoiceController.startListening(
            ctx,
            onPartial = {
                state.value = state.value.copy(heard = it)
                tryInstant(ctx, it, speak = true)
            },
            onFinal = { text ->
                state.value = state.value.copy(listening = false, heard = text)
                if (!tryInstant(ctx, text, speak = true)) run(ctx, text)
            },
            onError = { why ->
                state.value = state.value.copy(listening = false)
                say(ctx, why)
            },
            onSpeechStart = {
                com.tamer.toma.access.Prefetch.start(
                    com.tamer.toma.access.TomaAccessibilityService.instance
                )
            },
            onAmp = { setAmp(it) }
        )
    }

    fun stopListening() {
        VoiceController.stopListening()
        state.value = state.value.copy(listening = false)
    }

    /** بيلغي الأمر اللي شغال فعلًا — مش بس بيعلّم الحلقة إنها وقفت. */
    fun cancel(reason: String) {
        runJob?.cancel()
        runJob = null
        seq += 1
        state.value = state.value.copy(busy = false)
        TomaLog.line("CMD", "cancel", reason.take(60))
    }

    /** التنفيذ الحقيقي: الحالة لازم تقول «مشغول» مش بس المرحلة. */
    fun setBusy(b: Boolean) {
        state.value = state.value.copy(busy = b)
    }

    fun setPhase(p: String) {
        state.value = state.value.copy(phase = p)
    }

    fun setAmp(a: Float) {
        state.value = state.value.copy(amp = a.coerceIn(0f, 1f))
    }

    fun setResult(ok: Boolean) {
        state.value = state.value.copy(lastOk = ok, lastAt = System.currentTimeMillis())
    }

    fun setListening(v: Boolean) {
        state.value = state.value.copy(listening = v)
    }

    fun setStep(s: String) {
        state.value = state.value.copy(step = s)
    }

    private var instantFired = false

    fun resetInstant() {
        instantFired = false
    }

    /**
     * leadingOpen: أول ما النص يبان فيه «افتح/شغل + تطبيق أو موقع» بننفّذ على طول،
     * من غير ما نستنى آخر الجملة ولا الموديل. مرة واحدة في كل جملة.
     */
    fun tryInstant(ctx: Context, text: String, speak: Boolean): Boolean {
        if (instantFired) return false
        val hit = Instant.match(ctx, text) ?: return false
        instantFired = true
        val say = Instant.fire(ctx, hit)
        if (say == null) {
            instantFired = false
            return false
        }
        state.value = state.value.copy(lastSay = say, busy = false)
        if (speak) VoiceController.speak(say)
        return true
    }

    fun setHeard(t: String) {
        state.value = state.value.copy(heard = t)
    }

    /** في وضع Live النص جاي من ترانسكريبت السيرفر، مش من تعرّف كلام محلي. */
    fun setSayText(t: String) {
        state.value = state.value.copy(lastSay = t)
    }

    /** رد قصير من غير أمر (زي «تمام»). */
    fun sayNow(ctx: Context, text: String) {
        state.value = state.value.copy(lastSay = text)
        VoiceController.speak(text)
    }

    /** نفس المسار للكتابة: بيبدأ أمر جديد ويلغي القديم. */
    fun run(ctx: Context, text: String, onDone: (() -> Unit)? = null) {
        if (text.isBlank()) return
        seq += 1
        val mySeq = seq
        runJob?.cancel()
        state.value = state.value.copy(busy = true, lastSay = "")
        // أي جملة بتوصل للموديل معناها إن المطابق اللحظي ما لقاش حاجة
        TomaLog.line("QUICK", "miss", text.take(80))
        TomaLog.line("CMD", "start", "#$mySeq | ${text.take(60)}")
        runJob = scope.launch {
            var res = AgentLoop.run(ctx, text)
            if (mySeq != seq) {
                TomaLog.line("CMD", "stale", "#$mySeq اتجاهل — فيه أمر أحدث (#$seq) | ${res.say.take(50)}")
                return@launch
            }
            val busyServer = res.say.contains("503") || res.say.contains("UNAVAILABLE", true)
            if (busyServer) {
                com.tamer.toma.data.Recover.hit("server-busy", 0L, 1)
                res = res.copy(say = "السيرفر مشغول، جرب تاني")
            }
            state.value = state.value.copy(busy = false, lastSay = res.say)
            setResult(res.ok)
            CommandLog.add(ctx, text, res.say, res.ok)
            RecentCommands.add(ctx, text, res.say, res.ok)
            VoiceController.speak(res.say, onDone)
        }
    }

    private fun say(ctx: Context, text: String) {
        TomaLog.line("CMD", "refused", text.take(80))
        state.value = state.value.copy(listening = false, busy = false, lastSay = text)
        VoiceController.speak(text)
    }
}
