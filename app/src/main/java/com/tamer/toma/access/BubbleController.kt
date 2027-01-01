package com.tamer.toma.access

import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlin.math.abs

/**
 * الفقاعة العايمة: بتسمع على طول من غير ما تفتح التطبيق، وبتتسحب وتفضل في مكانها،
 * وبتلزق في أقرب جنب. دوسة طويلة بتشيلها.
 */
object BubbleController {

    private var view: TextView? = null
    private var params: WindowManager.LayoutParams? = null
    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null

    fun show(service: TomaAccessibilityService) {
        if (view != null) return
        val ctx: Context = service
        val manager = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        wm = manager
        val dm = ctx.resources.displayMetrics
        val size = (58 * dm.density).toInt()

        val bubble = TextView(ctx).apply {
            text = "ت"
            setTextColor(Color.WHITE)
            textSize = 20f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E07A3F"))
                setStroke((2 * dm.density).toInt(), Color.WHITE)
            }
        }

        val savedX = Prefs.bubbleX(ctx)
        val savedY = Prefs.bubbleY(ctx)
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = if (savedX >= 0) savedX else dm.widthPixels - size - 12
            y = if (savedY >= 0) savedY else (dm.heightPixels * 0.55f).toInt()
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var downAt = 0L

        bubble.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    downAt = System.currentTimeMillis()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    if (moved) {
                        lp.x = clampX(startX + dx, size, dm.widthPixels)
                        lp.y = clampY(startY + dy, size, dm.heightPixels)
                        runCatching { manager.updateViewLayout(bubble, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        // لزق في أقرب جنب + حفظ المكان
                        val mid = dm.widthPixels / 2
                        lp.x = if (lp.x + size / 2 < mid) 8 else dm.widthPixels - size - 8
                        lp.y = clampY(lp.y, size, dm.heightPixels)
                        runCatching { manager.updateViewLayout(bubble, lp) }
                        Prefs.setBubblePos(ctx, lp.x, lp.y)
                        TomaLog.line("BUBBLE", "moved", "x=${lp.x} | y=${lp.y}")
                    } else {
                        val held = System.currentTimeMillis() - downAt
                        if (held > 600) {
                            Prefs.setBubble(ctx, false)
                            hide(service)
                            TomaLog.line("BUBBLE", "hidden", "دوسة طويلة")
                        } else {
                            VoiceRunner.toggleListening(ctx)
                        }
                    }
                    true
                }
                else -> false
            }
        }

        runCatching { manager.addView(bubble, lp) }
        view = bubble
        params = lp
        startTicker(ctx)
    }

    /** بيحدّث شكل الفقاعة: بسمع / بتنفّذ / عادية. */
    private fun startTicker(ctx: Context) {
        stopTicker()
        val r = object : Runnable {
            override fun run() {
                val b = view ?: return
                val st = VoiceRunner.state.value
                val (color, label) = when {
                    st.listening -> "#C0392B" to "بسمع"
                    st.busy -> "#8E5A2B" to "…"
                    else -> "#E07A3F" to "ت"
                }
                b.text = label
                b.textSize = if (label == "بسمع") 12f else 20f
                (b.background as? GradientDrawable)?.setColor(Color.parseColor(color))
                main.postDelayed(this, 400L)
            }
        }
        ticker = r
        main.postDelayed(r, 200L)
    }

    private fun stopTicker() {
        ticker?.let { main.removeCallbacks(it) }
        ticker = null
    }

    private fun clampX(x: Int, size: Int, screenW: Int): Int = x.coerceIn(0, (screenW - size).coerceAtLeast(0))
    private fun clampY(y: Int, size: Int, screenH: Int): Int = y.coerceIn(0, (screenH - size).coerceAtLeast(0))

    fun hide(service: TomaAccessibilityService) {
        stopTicker()
        val v = view ?: return
        val manager = wm ?: return
        runCatching { manager.removeView(v) }
        view = null
        params = null
    }
}
