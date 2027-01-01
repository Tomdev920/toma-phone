package com.tamer.toma.access

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import com.tamer.toma.MainActivity

/**
 * الفقاعة العايمة. بتتحط كـTYPE_ACCESSIBILITY_OVERLAY من جوه خدمة الوصول،
 * فمش محتاجين SYSTEM_ALERT_WINDOW ولا موافقة إضافية من المستخدم.
 */
object BubbleController {
    private var view: View? = null
    private var params: WindowManager.LayoutParams? = null

    fun show(service: TomaAccessibilityService) {
        if (view != null) return
        val ctx: Context = service
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        val size = (56 * ctx.resources.displayMetrics.density).toInt()

        val bubble = TextView(ctx).apply {
            text = "ت"
            setTextColor(Color.WHITE)
            textSize = 22f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.parseColor("#E07A3F"))
                setStroke((2 * ctx.resources.displayMetrics.density).toInt(), Color.WHITE)
            }
            setOnClickListener { openApp(ctx) }
            setOnLongClickListener {
                com.tamer.toma.data.Prefs.setBubble(ctx, false)
                hide(service)
                true
            }
        }

        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            android.graphics.PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = 24
            y = 320
        }
        runCatching { wm.addView(bubble, lp) }
        view = bubble
        params = lp
    }

    fun hide(service: TomaAccessibilityService) {
        val v = view ?: return
        val wm = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: return
        runCatching { wm.removeView(v) }
        view = null
        params = null
    }

    private fun openApp(ctx: Context) {
        val i = Intent(ctx, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            putExtra("from_bubble", true)
            putExtra("listen", true)
        }
        runCatching { ctx.startActivity(i) }
    }
}
