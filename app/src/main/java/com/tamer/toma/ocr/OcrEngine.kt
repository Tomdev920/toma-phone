package com.tamer.toma.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import com.tamer.toma.data.TomaLog
import java.nio.FloatBuffer
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * PaddleOCR PP-OCRv5 على ONNX Runtime، على الجهاز:
 * det (ch_PP-OCRv5_det_mobile) + rec عربي (arabic_PP-OCRv5_rec_mobile).
 * كل حاجة محلية، مفيش أي صورة بتطلع من الموبايل.
 */
object OcrEngine {

    data class Line(val text: String, val box: Rect, val score: Float)

    private const val DET_MAX_SIDE = 960
    private const val DET_THRESHOLD = 0.3f
    private const val MIN_COMPONENT_PX = 10
    private const val REC_HEIGHT = 48
    private const val REC_MAX_WIDTH = 320
    private const val MIN_SCORE = 0.45f
    private const val MAX_LINES = 40

    @Volatile private var env: OrtEnvironment? = null
    @Volatile private var det: OrtSession? = null
    @Volatile private var rec: OrtSession? = null
    @Volatile private var vocab: List<String> = emptyList()
    @Volatile private var ready = false
    @Volatile private var loadError = ""

    fun isReady(): Boolean = ready
    fun loadError(): String = loadError

    /** بيتنادى مرة واحدة (من ثريد الخلفية). */
    @Synchronized
    fun init(ctx: Context): Boolean {
        if (ready) return true
        if (loadError.isNotEmpty()) return false
        return try {
            val e = OrtEnvironment.getEnvironment()
            val so = OrtSession.SessionOptions().apply {
                setIntraOpNumThreads(2)
                setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            }
            val detBytes = ctx.assets.open("ocr/det.onnx").readBytes()
            val recBytes = ctx.assets.open("ocr/rec_ar.onnx").readBytes()
            val chars = ctx.assets.open("ocr/charset_ar.txt").bufferedReader(Charsets.UTF_8)
                .readLines().filter { it.isNotEmpty() }
            // CTC: blank في الأول، والحروف، ومسافة في الآخر
            vocab = listOf("blank") + chars + listOf(" ")
            det = e.createSession(detBytes, so)
            rec = e.createSession(recBytes, so)
            env = e
            ready = true
            TomaLog.line("OCR", "ready", "chars=${chars.size} | det=${detBytes.size / 1024}KB | rec=${recBytes.size / 1024}KB")
            true
        } catch (t: Throwable) {
            loadError = "${t.javaClass.simpleName}: ${t.message}"
            TomaLog.line("OCR", "init-failed", loadError.take(140))
            false
        }
    }

    /** يقرا الصورة كلها: كشف سطور ثم قراءة كل سطر. المربعات بإحداثيات الصورة الأصلية. */
    @Synchronized
    fun recognize(bitmap: Bitmap): List<Line> {
        if (!ready) return emptyList()
        if (bitmap.isRecycled) return emptyList()
        val env = env ?: return emptyList()
        val detSession = det ?: return emptyList()
        val recSession = rec ?: return emptyList()
        val out = ArrayList<Line>()

        val w = bitmap.width
        val h = bitmap.height
        val scale = min(DET_MAX_SIDE.toFloat() / max(w, h).toFloat(), 1f)
        val nw = max(32, ((w * scale).roundToInt() / 32) * 32)
        val nh = max(32, ((h * scale).roundToInt() / 32) * 32)
        val small = Bitmap.createScaledBitmap(bitmap, nw, nh, true)
        val sx = w.toFloat() / nw
        val sy = h.toFloat() / nh

        // ---- كشف ----
        val detInput = FloatArray(3 * nh * nw)
        val pixels = IntArray(nw * nh)
        small.getPixels(pixels, 0, nw, 0, 0, nw, nh)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            detInput[i] = (b - 0.485f) / 0.229f
            detInput[nw * nh + i] = (g - 0.456f) / 0.224f
            detInput[2 * nw * nh + i] = (r - 0.406f) / 0.225f
        }
        val prob: FloatArray = try {
            OnnxTensor.createTensor(env, FloatBuffer.wrap(detInput), longArrayOf(1, 3, nh.toLong(), nw.toLong())).use { t ->
                detSession.run(mapOf(detSession.inputNames.first() to t)).use { res ->
                    val o = res[0].value
                    @Suppress("UNCHECKED_CAST")
                    val arr = (o as Array<Array<FloatArray>>)[0][0]
                    arr.copyOf()
                }
            }
        } catch (t: Throwable) {
            TomaLog.line("OCR", "det-failed", (t.message ?: t.javaClass.simpleName).take(120))
            small.recycle()
            return emptyList()
        }

        val boxes = components(prob, nw, nh)
        TomaLog.line("OCR", "det", "boxes=${boxes.size} | size=${nw}x$nh")
        small.recycle()

        // ---- قراءة ----
        for (b in boxes.take(MAX_LINES)) {
            val left = (b[0] * sx).roundToInt().coerceIn(0, w - 1)
            val top = (b[1] * sy).roundToInt().coerceIn(0, h - 1)
            val right = (b[2] * sx).roundToInt().coerceIn(left + 1, w)
            val bottom = (b[3] * sy).roundToInt().coerceIn(top + 1, h)
            val padX = ((right - left) * 0.04f).roundToInt()
            val padY = ((bottom - top) * 0.12f).roundToInt()
            val cl = (left - padX).coerceAtLeast(0)
            val ct = (top - padY).coerceAtLeast(0)
            val cr = (right + padX).coerceAtMost(w)
            val cb = (bottom + padY).coerceAtMost(h)
            if (cr - cl < 8 || cb - ct < 8) continue
            val crop = runCatching { Bitmap.createBitmap(bitmap, cl, ct, cr - cl, cb - ct) }.getOrNull() ?: continue
            val (text, score) = readLine(env, recSession, crop)
            crop.recycle()
            if (text.isNotBlank() && score >= MIN_SCORE) {
                out.add(Line(text.trim(), Rect(cl, ct, cr, cb), score))
            }
        }
        TomaLog.line("OCR", "done", "lines=${out.size}")
        return out
    }

    /** مكوّنات متصلة على خريطة الاحتمال → مستطيلات (بدون OpenCV). */
    private fun components(prob: FloatArray, w: Int, h: Int): List<IntArray> {
        val seen = BooleanArray(w * h)
        val out = ArrayList<IntArray>()
        val queue = IntArray(w * h)
        for (start in 0 until w * h) {
            if (seen[start] || prob[start] <= DET_THRESHOLD) continue
            var head = 0
            var tail = 0
            queue[tail++] = start
            seen[start] = true
            var minX = start % w
            var maxX = minX
            var minY = start / w
            var maxY = minY
            var count = 0
            while (head < tail) {
                val idx = queue[head++]
                count++
                val x = idx % w
                val y = idx / w
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                // 4-neighbours
                if (x > 0) { val n = idx - 1; if (!seen[n] && prob[n] > DET_THRESHOLD) { seen[n] = true; queue[tail++] = n } }
                if (x < w - 1) { val n = idx + 1; if (!seen[n] && prob[n] > DET_THRESHOLD) { seen[n] = true; queue[tail++] = n } }
                if (y > 0) { val n = idx - w; if (!seen[n] && prob[n] > DET_THRESHOLD) { seen[n] = true; queue[tail++] = n } }
                if (y < h - 1) { val n = idx + w; if (!seen[n] && prob[n] > DET_THRESHOLD) { seen[n] = true; queue[tail++] = n } }
            }
            if (count < MIN_COMPONENT_PX) continue
            val bw = maxX - minX + 1
            val bh = maxY - minY + 1
            if (bw < 6 || bh < 6) continue
            // توسيع بسيط بدل unclip المعقّد
            val ex = (bh * 0.35f).roundToInt()
            val ey = (bh * 0.20f).roundToInt()
            out.add(
                intArrayOf(
                    (minX - ex).coerceAtLeast(0),
                    (minY - ey).coerceAtLeast(0),
                    (maxX + ex).coerceAtMost(w - 1),
                    (maxY + ey).coerceAtMost(h - 1)
                )
            )
        }
        return out.sortedBy { it[1] }
    }

    /** سطر واحد: تصغير لارتفاع 48، تطبيع، ثم CTC decode. */
    private fun readLine(env: OrtEnvironment, session: OrtSession, crop: Bitmap): Pair<String, Float> {
        val w = crop.width
        val h = crop.height
        if (w <= 0 || h <= 0) return "" to 0f
        val rw = min(REC_MAX_WIDTH, max(1, (REC_HEIGHT.toFloat() * w / h).roundToInt()))
        val scaled = Bitmap.createScaledBitmap(crop, rw, REC_HEIGHT, true)
        val input = FloatArray(3 * REC_HEIGHT * REC_MAX_WIDTH)
        val px = IntArray(rw * REC_HEIGHT)
        scaled.getPixels(px, 0, rw, 0, 0, rw, REC_HEIGHT)
        scaled.recycle()
        val plane = REC_HEIGHT * REC_MAX_WIDTH
        for (i in px.indices) {
            val p = px[i]
            val r = ((p shr 16) and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val b = (p and 0xFF) / 255f
            val x = i % rw
            val y = i / rw
            val dst = y * REC_MAX_WIDTH + x
            input[dst] = (b - 0.5f) / 0.5f
            input[plane + dst] = (g - 0.5f) / 0.5f
            input[2 * plane + dst] = (r - 0.5f) / 0.5f
        }
        return try {
            OnnxTensor.createTensor(
                env, FloatBuffer.wrap(input),
                longArrayOf(1, 3, REC_HEIGHT.toLong(), REC_MAX_WIDTH.toLong())
            ).use { t ->
                session.run(mapOf(session.inputNames.first() to t)).use { res ->
                    val o = res[0].value
                    @Suppress("UNCHECKED_CAST")
                    val logits = (o as Array<Array<FloatArray>>)[0]
                    decode(logits)
                }
            }
        } catch (t: Throwable) {
            TomaLog.line("OCR", "rec-failed", (t.message ?: t.javaClass.simpleName).take(100))
            "" to 0f
        }
    }

    private fun decode(logits: Array<FloatArray>): Pair<String, Float> {
        val sb = StringBuilder()
        var prev = -1
        var sum = 0.0
        var n = 0
        for (row in logits) {
            var best = 0
            var bestV = row[0]
            for (i in 1 until row.size) {
                if (row[i] > bestV) { bestV = row[i]; best = i }
            }
            if (best != 0 && best != prev) {
                if (best < vocab.size) sb.append(vocab[best])
                sum += bestV
                n += 1
            }
            prev = best
        }
        return sb.toString() to if (n == 0) 0f else (sum / n).toFloat()
    }
}
