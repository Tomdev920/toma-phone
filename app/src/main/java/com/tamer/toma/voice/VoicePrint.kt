package com.tamer.toma.voice

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * بصمة صوت على الجهاز — من غير أي موديل ولا شبكة.
 *
 * الفكرة: كل فريم صوت بنطلع منه أرقام بسيطة بتوصف الشخص مش الكلام:
 *   - الطاقة (energy)
 *   - معدل تقاطع الصفر (zcr)
 *   - تردد أساسي تقريبي بالـautocorrelation (f0)
 *   - طاقة أربع نطاقات ترددية بـGoertzel (bands)
 * البصمة = متوسط وانحراف كل رقم على الفريمات اللي فيها كلام.
 *
 * الملف نقي (من غير أندرويد) عشان يتّختبر على الـJVM.
 */
object VoicePrint {

    const val RATE = 16_000
    private const val FRAME = 512          // ~32ms
    private const val MIN_F0 = 70
    private const val MAX_F0 = 350

    /** أرقام فريم واحد. */
    data class Frame(
        val energy: Float,
        val zcr: Float,
        val f0: Float,
        val bands: FloatArray
    )

    /** بصمة: متوسط + انحراف لكل رقم. */
    data class Profile(val v: FloatArray) {
        fun json(): String = v.joinToString(",")
        companion object {
            fun from(s: String): Profile? {
                val parts = s.split(',').mapNotNull { it.trim().toFloatOrNull() }
                return if (parts.size == SIZE) Profile(parts.toFloatArray()) else null
            }
            const val SIZE = 14
        }
    }

    private fun goertzel(samples: ShortArray, from: Int, n: Int, freq: Float): Float {
        val w = 2.0 * Math.PI * freq / RATE
        val coeff = 2.0 * cos(w)
        var s0 = 0.0
        var s1 = 0.0
        var s2 = 0.0
        for (i in 0 until n) {
            val x = samples[from + i].toDouble() / 32768.0
            s0 = x + coeff * s1 - s2
            s2 = s1
            s1 = s0
        }
        return sqrt((s1 * s1 + s2 * s2 - coeff * s1 * s2).coerceAtLeast(0.0)).toFloat()
    }

    /** فريم واحد → أرقامه. بيرجّع null لو الفريم ساكت (مش كلام). */
    fun frame(samples: ShortArray, from: Int, n: Int): Frame? {
        if (n < FRAME) return null
        var sum = 0.0
        var zc = 0
        var prev = samples[from].toInt()
        for (i in 0 until n) {
            val s = samples[from + i].toInt()
            sum += s.toDouble() * s
            if ((s >= 0) != (prev >= 0)) zc += 1
            prev = s
        }
        val rms = sqrt(sum / n)
        if (rms < 120.0) return null // سكوت: مش بنحسبه في البصمة
        val zcr = zc.toFloat() / n

        // f0 تقريبي: autocorrelation على مدى 70–350 هرتز
        val minLag = RATE / MAX_F0
        val maxLag = RATE / MIN_F0
        var bestLag = 0
        var best = 0.0
        var lag = minLag
        while (lag <= maxLag && lag < n - 1) {
            var acc = 0.0
            var i = 0
            while (i + lag < n) {
                acc += samples[from + i].toDouble() * samples[from + i + lag]
                i += 2
            }
            if (acc > best) {
                best = acc
                bestLag = lag
            }
            lag += 1
        }
        val f0 = if (bestLag > 0) RATE.toFloat() / bestLag else 0f

        val bands = floatArrayOf(
            goertzel(samples, from, n, 350f),
            goertzel(samples, from, n, 800f),
            goertzel(samples, from, n, 1600f),
            goertzel(samples, from, n, 2600f)
        )
        val total = bands.sum().coerceAtLeast(1e-6f)
        for (i in bands.indices) bands[i] = bands[i] / total // شكل الطيف مش مستواه

        return Frame(rms.toFloat() / 32768f, zcr, f0, bands)
    }

    /** كل الفريمات → بصمة (متوسط + انحراف). */
    fun profile(frames: List<Frame>): Profile? {
        if (frames.size < 8) return null
        // ٧ أرقام: طاقة، zcr، f0، وأربع نطاقات — والبصمة متوسط+انحراف لكل واحد
        val means = FloatArray(7)
        for (f in frames) {
            means[0] += f.energy
            means[1] += f.zcr
            means[2] += f.f0
            for (b in 0..3) means[3 + b] += f.bands[b]
        }
        for (i in means.indices) means[i] /= frames.size
        // f0 بيتراوح ٧٠–٣٥٠ هرتز؛ بنقسمه على ٥٠٠ عشان يبقى في نفس مقياس باقي الأرقام
        means[2] /= 500f
        val stds = FloatArray(7)
        for (f in frames) {
            stds[0] += (f.energy - means[0]) * (f.energy - means[0])
            stds[1] += (f.zcr - means[1]) * (f.zcr - means[1])
            stds[2] += (f.f0 - means[2]) * (f.f0 - means[2])
            for (b in 0..3) stds[3 + b] += (f.bands[b] - means[3 + b]) * (f.bands[b] - means[3 + b])
        }
        for (i in stds.indices) stds[i] = sqrt(stds[i] / frames.size)
        stds[2] /= 500f
        return Profile(means + stds)
    }

    /**
     * تشابه 0..1 بين بصمتين. الوزن على اللي بيفرّق الأشخاص فعلًا
     * (f0 وشكل الطيف) وأقل على الطاقة (بتتغير مع البعد عن المايك).
     */
    fun similarity(a: Profile, b: Profile): Float {
        // ١٤: متوسط+انحراف لسبعة أرقام
        val weights = floatArrayOf(
            0.5f, 0.5f,   // energy
            0.8f, 0.8f,   // zcr
            2.0f, 2.0f,   // f0 — أهم حاجة في تفريق الأصوات
            1f, 1f, 1f, 1f, 1f, 1f, 1f, 1f  // شكل الطيف
        )
        var num = 0.0
        var da = 0.0
        var db = 0.0
        for (i in a.v.indices) {
            val w = weights.getOrElse(i) { 1f }
            num += w * a.v[i] * b.v[i]
            da += w * a.v[i] * a.v[i]
            db += w * b.v[i] * b.v[i]
        }
        if (da <= 0.0 || db <= 0.0) return 0f
        return (num / (sqrt(da) * sqrt(db))).toFloat().coerceIn(0f, 1f)
    }

    /**
     * قرار محافظ: الرفض بس لو التشابه أقل بوضوح من العتبة
     * **و** الفريمات كفاية للحكم. أي شك = قبول.
     */
    fun verdict(score: Float, frames: Int, threshold: Float = 0.35f, minFrames: Int = 10): String = when {
        frames < minFrames -> "unsure"
        score < threshold -> "refuse"
        score < threshold + 0.12f -> "unsure"
        else -> "accept"
    }

    /** تحويل PCM16 bytes → ShortArray. */
    fun shorts(bytes: ByteArray, len: Int): ShortArray {
        val n = len / 2
        val out = ShortArray(n)
        var i = 0
        while (i < n) {
            out[i] = ((bytes[i * 2].toInt() and 0xFF) or (bytes[i * 2 + 1].toInt() shl 8)).toShort()
            i += 1
        }
        return out
    }

    fun voiced(frames: List<Frame>): List<Frame> = frames.filter { abs(it.f0) > 0f && it.energy > 0f }
}
