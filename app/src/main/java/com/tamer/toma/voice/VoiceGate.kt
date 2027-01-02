package com.tamer.toma.voice

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * بوابة بصمة الصوت: بتقرر الجملة دي تتحسب أمر ولا لأ.
 *
 * محافظة بالتصميم: لو فيه أي شك، بتقبل. الرفض بيحصل بس لما التشابه يبقى أقل بوضوح
 * من العتبة والجملة طويلة كفاية. المايك مايتقفلش أبدًا — القرار على النص بس.
 * من غير تسجيل: الخدمة مقفولة والتطبيق زي ما هو.
 */
object VoiceGate {

    private const val FILE = "voice_print"
    private const val KEY_PROFILE = "profile"
    private const val KEY_ON = "on"
    private const val ENROL_MS = 5000L

    @Volatile private var profile: VoicePrint.Profile? = null
    @Volatile private var enabled = true
    @Volatile private var loaded = false
    private var appCtx: Context? = null

    private val frames = java.util.Collections.synchronizedList(ArrayList<VoicePrint.Frame>())

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun init(ctx: Context) {
        if (loaded) return
        appCtx = ctx.applicationContext
        val p = prefs(ctx)
        profile = VoicePrint.Profile.from(p.getString(KEY_PROFILE, "").orEmpty())
        enabled = p.getBoolean(KEY_ON, true)
        loaded = true
        TomaLog.line("VOICE", "init", "enrolled=${profile != null} | on=$enabled")
    }

    fun hasProfile(ctx: Context): Boolean {
        init(ctx)
        return profile != null
    }

    fun isOn(ctx: Context): Boolean {
        init(ctx)
        return enabled
    }

    fun setOn(ctx: Context, on: Boolean) {
        init(ctx)
        enabled = on
        prefs(ctx).edit().putBoolean(KEY_ON, on).apply()
        TomaLog.line("VOICE", "toggle", "on=$on")
    }

    fun beginUtterance() {
        synchronized(frames) { frames.clear() }
    }

    /** فريم خام من المايك (PCM16). */
    fun addFrame(bytes: ByteArray, len: Int) {
        if (profile == null || !enabled) return
        if (len < 1024) return
        val shorts = VoicePrint.shorts(bytes, len)
        VoicePrint.frame(shorts, 0, minOf(shorts.size, 512))?.let {
            synchronized(frames) { if (frames.size < 600) frames.add(it) }
        }
    }

    /** قرار آخر جملة. accept/refuse/unsure — والرفض بيتسجّل دايمًا. */
    fun decide(): String {
        val p = profile ?: return "accept"
        if (!enabled) return "accept"
        val list = synchronized(frames) { ArrayList(frames) }
        if (list.size < 10) {
            TomaLog.line("VOICE", "score", "- | verdict=unsure | frames=${list.size}")
            return "unsure"
        }
        val utt = VoicePrint.profile(list) ?: return "unsure"
        val score = VoicePrint.similarity(p, utt)
        val verdict = VoicePrint.verdict(score, list.size)
        TomaLog.line(
            "VOICE", "score",
            "${"%.3f".format(score)} | verdict=$verdict | frames=${list.size}"
        )
        return verdict
    }

    /** تسجيل البصمة: ٥ ثواني كلام، البصمة تتخزن على الجهاز بس. */
    suspend fun enrol(ctx: Context): String = withContext(Dispatchers.IO) {
        init(ctx)
        val minBuf = AudioRecord.getMinBufferSize(
            VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 4096)
        val rec = runCatching {
            AudioRecord(
                MediaRecorder.AudioSource.MIC,
                VoicePrint.RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
        }.getOrNull() ?: return@withContext "مقدرتش أفتح المايك للتسجيل"
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec.release() }
            return@withContext "المايك مش جاهز للتسجيل"
        }
        val out = ArrayList<VoicePrint.Frame>()
        val buf = ByteArray(bufSize)
        val started = System.currentTimeMillis()
        runCatching {
            rec.startRecording()
            while (System.currentTimeMillis() - started < ENROL_MS) {
                val n = rec.read(buf, 0, buf.size)
                if (n > 0) {
                    val shorts = VoicePrint.shorts(buf, n)
                    var i = 0
                    while (i + 512 <= shorts.size) {
                        VoicePrint.frame(shorts, i, 512)?.let { out.add(it) }
                        i += 512
                    }
                }
            }
        }.onFailure { TomaLog.line("VOICE", "enrol-failed", "${it.message ?: ""}") }
        runCatching { rec.stop() }
        runCatching { rec.release() }
        val p = VoicePrint.profile(out)
        if (p == null) {
            TomaLog.line("VOICE", "enrol", "frames=${out.size} | فشل — مفيش كلام كفاية")
            return@withContext "مسجلتش كلام كفاية — جرّب تاني واتكلم عادي ٥ ثواني"
        }
        profile = p
        enabled = true
        prefs(ctx).edit().putString(KEY_PROFILE, p.json()).putBoolean(KEY_ON, true).apply()
        TomaLog.line("VOICE", "enrol", "frames=${out.size} | saved")
        "تم تسجيل بصمة صوتك — البصمة على جهازك بس"
    }
}
