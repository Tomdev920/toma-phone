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
    private const val THRESHOLD = 50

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
                val peak = probe(src)
                TomaLog.line("MIC", "pick", "source=$src | peak=$peak")
                if (peak > THRESHOLD) {
                    source = src
                    TomaLog.line("MIC", "picked", "source=$src")
                    return
                }
            }
            failed = true
            TomaLog.line("MIC", "picked", "مفيش مصدر بيرجّع صوت — كله ساكت")
        }
    }

    /** قراءة 300ms من مصدر واحد ثم إغلاقه فورًا قبل أي ريكوردر تاني. */
    private fun probe(src: Int): Int {
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 3200 * 4)
        var rec: AudioRecord? = null
        return try {
            rec = AudioRecord(
                src, RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
            if (rec.state != AudioRecord.STATE_INITIALIZED) return 0
            rec.startRecording()
            val buf = ShortArray(4800)
            val n = rec.read(buf, 0, buf.size)
            var peak = 0
            for (i in 0 until n.coerceAtLeast(0)) {
                val v = kotlin.math.abs(buf[i].toInt())
                if (v > peak) peak = v
            }
            peak
        } catch (t: Throwable) {
            TomaLog.line("MIC", "probe-fail", "source=$src | ${t.javaClass.simpleName}")
            0
        } finally {
            runCatching { rec?.stop() }
            runCatching { rec?.release() }
            TomaLog.line("MIC", "probe-released", "source=$src")
        }
    }
}
