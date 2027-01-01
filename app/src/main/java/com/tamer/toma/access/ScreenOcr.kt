package com.tamer.toma.access

import android.graphics.Bitmap
import android.graphics.Rect
import com.tamer.toma.data.TomaLog
import com.tamer.toma.ocr.OcrEngine

/**
 * سكرين شوت من خدمة الوصول → تصغير لعرض 1080 → OCR → عناصر بنفس شكل عناصر
 * الـaccessibility بالظبط، عشان الموديل مايفرقش بينهم.
 */
object ScreenOcr {

    private const val TARGET_WIDTH = 1080
    private const val MAX_ELEMENTS = 25

    /** بيرجّع عناصر OCR بإحداثيات الشاشة الحقيقية. */
    fun capture(service: TomaAccessibilityService): List<UiElement> {
        if (!OcrEngine.isReady()) {
            val ok = OcrEngine.init(service)
            if (!ok) {
                TomaLog.line("OCR", "skip", "الموديلات مش محمّلة: ${OcrEngine.loadError().ifBlank { "لسه" }}")
                return emptyList()
            }
        }
        val shot = service.takeScreenBitmap()
        if (shot == null) {
            TomaLog.line("OCR", "skip", "السكرين شوت فشل")
            return emptyList()
        }
        val started = System.currentTimeMillis()
        val scale = if (shot.width > TARGET_WIDTH) TARGET_WIDTH.toFloat() / shot.width else 1f
        val small = if (scale < 1f) {
            Bitmap.createScaledBitmap(shot, TARGET_WIDTH, (shot.height * scale).toInt(), true)
        } else shot
        val lines = OcrEngine.recognize(small)
        val toFull = if (scale < 1f) 1f / scale else 1f
        if (small !== shot) small.recycle()
        shot.recycle()
        val out = ArrayList<UiElement>()
        for (l in lines.take(MAX_ELEMENTS)) {
            val r = Rect(
                (l.box.left * toFull).toInt(),
                (l.box.top * toFull).toInt(),
                (l.box.right * toFull).toInt(),
                (l.box.bottom * toFull).toInt()
            )
            out.add(
                UiElement(
                    index = -1, // بيتحدد لما ندمج
                    text = l.text,
                    desc = "",
                    cls = "OCR",
                    bounds = r,
                    clickable = true,
                    scrollable = false,
                    editable = false
                )
            )
        }
        TomaLog.line(
            "OCR", "done",
            "lines=${out.size} | ${System.currentTimeMillis() - started}ms | score>=${"%.2f".format(lines.firstOrNull()?.score ?: 0f)}"
        )
        return out
    }
}
