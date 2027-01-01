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
    private var panel: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var lastHeard = ""
    private var lastSay = ""
    private var panelShownAt = 0L
    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null

    fun show(service: TomaAccessibilityService) {
        // الـoverlay لازم يتضاف من الـmain thread بس
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { runCatching { show(service) }.onFailure {
                TomaLog.line("BUBBLE", "show-crash", (it.message ?: it.javaClass.simpleName).take(120))
            } }
            return
        }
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
                            com.tamer.toma.voice.VoiceLoop.stop("الفقاعة اتشالت")
                            Prefs.setBubble(ctx, false)
                            hide(service)
                            TomaLog.line("BUBBLE", "hidden", "دوسة طويلة")
                        } else {
                            com.tamer.toma.voice.VoiceLoop.toggle(ctx)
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

        // لوحة صغيرة جنب الفقاعة: اللي سمعته والرد. مش بتاخد لمس ومش بتغطي الشاشة.
        val panelView = TextView(ctx).apply {
            setTextColor(Color.WHITE)
            textSize = 12f
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
            setPadding(dp(ctx, 10), dp(ctx, 7), dp(ctx, 10), dp(ctx, 7))
            background = GradientDrawable().apply {
                cornerRadius = dp(ctx, 14).toFloat()
                setColor(Color.parseColor("#CC2A2320"))
            }
            visibility = View.GONE
        }
        val pWidth = (dm.widthPixels * 0.62f).toInt()
        val plp = WindowManager.LayoutParams(
            pWidth,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
        }
        runCatching { manager.addView(panelView, plp) }
        panel = panelView
        panelParams = plp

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
                updatePanel(ctx)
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

    /** بيعرض اللي اتسمع ورد تومة جنب الفقاعة، ويخفيهم لوحدهم بعد شوية. */
    private fun updatePanel(ctx: Context) {
        val p = panel ?: return
        val st = VoiceRunner.state.value
        val bubbleParams = params ?: return
        val plp = panelParams ?: return
        val dm = ctx.resources.displayMetrics

        if (st.heard.isNotBlank() && st.heard != lastHeard) {
            lastHeard = st.heard
            panelShownAt = System.currentTimeMillis()
        }
        if (st.lastSay.isNotBlank() && st.lastSay != lastSay) {
            lastSay = st.lastSay
            panelShownAt = System.currentTimeMillis()
        }
        // أمر جديد بيبدأ → بنفضّي اللوحة
        if (st.listening && st.heard.isBlank()) {
            lastHeard = ""
            lastSay = ""
        }

        val showHeard = st.heard.isNotBlank()
        val showSay = st.lastSay.isNotBlank() && !st.listening
        if (!showHeard && !showSay) {
            if (p.visibility != View.GONE) p.visibility = View.GONE
            return
        }
        // بتختفي لوحدها بعد 6 ثواني من آخر تحديث
        if (System.currentTimeMillis() - panelShownAt > 6000L) {
            p.visibility = View.GONE
            return
        }

        val text = buildString {
            if (showHeard) append("إنت: ").append(st.heard.take(60))
            if (showHeard && showSay) append("\n")
            if (showSay) append("تومة: ").append(st.lastSay.take(80))
        }
        p.text = text
        p.visibility = View.VISIBLE

        // المكان: على الجنب اللي فيه مساحة، ومش بيغطي الفقاعة
        val size = bubbleParams.width
        val rightSide = bubbleParams.x + size / 2 < dm.widthPixels / 2
        plp.width = (dm.widthPixels * 0.62f).toInt()
        plp.x = if (rightSide) bubbleParams.x + size + dp(ctx, 8)
        else (bubbleParams.x - plp.width - dp(ctx, 8)).coerceAtLeast(dp(ctx, 4))
        plp.y = bubbleParams.y.coerceIn(dp(ctx, 4), (dm.heightPixels - dp(ctx, 120)).coerceAtLeast(dp(ctx, 4)))
        runCatching { wm?.updateViewLayout(p, plp) }
    }

    private fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun clampX(x: Int, size: Int, screenW: Int): Int = x.coerceIn(0, (screenW - size).coerceAtLeast(0))
    private fun clampY(y: Int, size: Int, screenH: Int): Int = y.coerceIn(0, (screenH - size).coerceAtLeast(0))

    fun hide(service: TomaAccessibilityService) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { runCatching { hide(service) }.onFailure {
                TomaLog.line("BUBBLE", "hide-crash", (it.message ?: it.javaClass.simpleName).take(120))
            } }
            return
        }
        stopTicker()
        val v = view ?: return
        val manager = wm ?: return
        panel?.let { runCatching { manager.removeView(it) } }
        panel = null
        panelParams = null
        runCatching { manager.removeView(v) }
        view = null
        params = null
    }
}
