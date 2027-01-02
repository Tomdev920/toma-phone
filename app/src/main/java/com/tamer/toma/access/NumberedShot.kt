package com.tamer.toma.access

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.Typeface
import com.tamer.toma.data.TomaLog

/**
 * صورة الشاشة بأرقام على كل عنصر قابل للدوس (set-of-mark).
 *
 * الشجرة هي الأساس دايمًا؛ الصورة دي إنقاذ بس. الموديل بيرد برقم،
 * والأرقام بتتحوّل لعناصر على الجهاز — الموديل عمره ما بيطلع إحداثيات.
 */
object NumberedShot {

    data class Marked(val bitmap: Bitmap, val byNumber: Map<Int, Int>, val signature: String)

    /** أقصى عدد أرقام عشان الصورة تفضل مقروءة. */
    private const val MAX_MARKS = 40

    fun mark(shot: Bitmap, elements: List<UiElement>, signature: String): Marked {
        val out = shot.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        val density = out.width / 360f
        val circle = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#D92D6B2F") }
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.5f * density
            color = Color.WHITE
        }
        val text = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 11f * density
            typeface = Typeface.DEFAULT_BOLD
            textAlign = Paint.Align.CENTER
        }
        val byNumber = LinkedHashMap<Int, Int>()
        var n = 0
        for (el in elements) {
            if (!el.clickable) continue
            val b: Rect = el.bounds
            if (b.width() <= 0 || b.height() <= 0) continue
            if (b.centerX() < 0 || b.centerY() < 0 || b.centerX() >= out.width || b.centerY() >= out.height) continue
            n += 1
            if (n > MAX_MARKS) break
            byNumber[n] = el.index
            val cx = b.centerX().toFloat()
            val cy = b.centerY().toFloat()
            val r = 9f * density
            canvas.drawCircle(cx, cy, r, circle)
            canvas.drawCircle(cx, cy, r, ring)
            canvas.drawText(n.toString(), cx, cy + text.textSize * 0.36f, text)
        }
        TomaLog.line("SOM", "mark", "marks=${byNumber.size} | sig=$signature")
        return Marked(out, byNumber, signature)
    }
}
