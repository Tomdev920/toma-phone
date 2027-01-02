package com.tamer.toma.voice

import android.content.Context
import android.content.Intent
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaPlayer
import android.media.MediaRecorder
import android.net.Uri
import androidx.core.content.FileProvider
import com.tamer.toma.data.TomaLog
import java.io.File

/**
 * اختبار المايك: ٥ ثواني من نفس مسار الريكوردر اللي الجلسة بتستخدمه،
 * بتتكتب WAV في مجلد التطبيق. لو الملف فيه صوته يبقى المايك شغال والمشكلة في الجلسة،
 * ولو ساكت يبقى الصوت مش واصل للتطبيق أصلاً.
 */
object MicSelfTest {

    private const val RATE = 16_000
    private var player: MediaPlayer? = null

    fun record(ctx: Context, seconds: Int = 5): File? {
        val minBuf = AudioRecord.getMinBufferSize(
            RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufSize = maxOf(minBuf * 2, 3200 * 4)
        val rec = runCatching {
            AudioRecord(
                // نفس المصدر اللي الجلسة بتفتح بيه بالحرف (MIC) — الاختبار لازم يقيس نفس المسار
                MediaRecorder.AudioSource.MIC,
                RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufSize
            )
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            TomaLog.line("MIC", "selftest-fail", "state=${rec?.state ?: -1}")
            return null
        }
        val pcm = java.io.ByteArrayOutputStream()
        val buf = ByteArray(3200)
        var peak = 0
        runCatching { rec.startRecording() }
        TomaLog.line(
            "MIC", "selftest-start",
            "state=${rec.state} | recording=${rec.recordingState} | buf=$bufSize"
        )
        val until = System.currentTimeMillis() + seconds * 1000L
        while (System.currentTimeMillis() < until) {
            val n = runCatching { rec.read(buf, 0, buf.size) }.getOrDefault(-1)
            if (n <= 0) continue
            pcm.write(buf, 0, n)
            var i = 0
            while (i + 1 < n) {
                val v = ((buf[i].toInt() and 0xFF) or (buf[i + 1].toInt() shl 8)).toShort().toInt()
                val a = if (v < 0) -v else v
                if (a > peak) peak = a
                i += 2
            }
        }
        runCatching { rec.stop() }
        runCatching { rec.release() }
        val bytes = pcm.toByteArray()
        val dir = ctx.getExternalFilesDir(null) ?: ctx.filesDir
        val f = File(dir, "selftest.wav")
        runCatching { f.writeBytes(wav(bytes)) }
        TomaLog.line("MIC", "selftest", "bytes=${bytes.size} | raw-peak=$peak | path=${f.absolutePath}")
        return f
    }

    fun play(ctx: Context, f: File) {
        runCatching {
            player?.release()
            player = MediaPlayer().apply {
                setDataSource(f.absolutePath)
                setOnCompletionListener { it.release() }
                prepare()
                start()
            }
        }.onFailure { TomaLog.line("MIC", "selftest-play-fail", it.javaClass.simpleName) }
    }

    fun share(ctx: Context, f: File) {
        runCatching {
            val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
            val i = Intent(Intent.ACTION_SEND).apply {
                type = "audio/wav"
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            ctx.startActivity(Intent.createChooser(i, "ابعت التسجيل").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { TomaLog.line("MIC", "selftest-share-fail", it.javaClass.simpleName) }
    }

    /** WAV بسيط: رأس ٤٤ بايت + PCM16 أحادي. */
    private fun wav(pcm: ByteArray): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val dataLen = pcm.size
        val total = dataLen + 36
        fun i32(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun i16(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }
        out.write("RIFF".toByteArray()); i32(total); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1)
        i32(RATE); i32(RATE * 2); i16(2); i16(16)
        out.write("data".toByteArray()); i32(dataLen)
        out.write(pcm)
        return out.toByteArray()
    }
}
