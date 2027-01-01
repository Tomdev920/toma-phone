package com.tamer.toma.voice

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.tamer.toma.data.TomaLog

/**
 * اختيار مصدر المايك مرة واحدة في عمر العملية: VOICE_COMMUNICATION ثم
 * VOICE_RECOGNITION ثم MIC، وأول مصدر بيرجّع قمة أعلى من 50 هو اللي نكمل بيه.
 * ممنوع نغيّر المصدر في نص الجلسة — التغيير بيرجّع الصدى.
 */
object MicPick {

    private const val RATE = 16_000
    /** مفيش عتبة صوت: القبول على إن الريكوردر فتح وقرأ بايتات، مش على حد صوت. */

    @Volatile var source: Int = MediaRecorder.AudioSource.VOICE_COMMUNICATION
    @Volatile var failed = false
    @Volatile private var done = false

    fun ensure() {
        if (done) return
        synchronized(this) {
            if (done) return
            done = true
            val order = listOf(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                MediaRecorder.AudioSource.MIC
            )
            for (src in order) {
                val ok = probe(src)
                if (ok) {
                    source = src
                    TomaLog.line("MIC", "picked", "source=$src")
                    return
                }
            }
            failed = true
            TomaLog.line("MIC", "picked", "كل المصادر فشلت تفتح أو تقرأ")
        }
    }

    /**
     * فحص مصدر واحد: فتح + startRecording + قراءة أكبر من صفر.
     * القمة بتتسجل للمعلومة بس — السكوت مش سبب رفض.
     */
    private fun probe(src: Int): Boolean {
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 3200 * 4)
        var rec: AudioRecord? = null
        return try {
            rec = AudioRecord(
                src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                TomaLog.line("MIC", "pick", "source=$src | state=${rec.state} | فشل الفتح")
                return false
            }
            rec.startRecording()
            val buf = ShortArray(4800)
            val n = rec.read(buf, 0, buf.size)
            var peak = 0
            for (i in 0 until n.coerceAtLeast(0)) {
                val v = kotlin.math.abs(buf[i].toInt())
                if (v > peak) peak = v
            }
            TomaLog.line(
                "MIC", "pick",
                "source=$src | state=${rec.state} | recording=${rec.recordingState} | read=$n | peak=$peak"
            )
            n > 0 && rec.recordingState == AudioRecord.RECORDSTATE_RECORDING
        } catch (t: Throwable) {
            TomaLog.line("MIC", "probe-fail", "source=$src | ${t.javaClass.simpleName}")
            false
        } finally {
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
            TomaLog.line("MIC", "probe-released", "source=$src")
        }
    }
}
