package com.tamer.toma.access

import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.hypot

/**
 * القطرة الطائرة — مؤشر دوسة: القطرة الحقيقية (DropletBubble نفسها) بتطير لمكان الدوسة
 * وبتنبض لحظة الوصول.
 *
 * تلات قواعد ثابتة هنا:
 *  ١. الرسم هو DropletBubble نفسه مصغّر — مفيش شكل مرسوم بالإيد.
 *  ٢. النافذة على مقاس القطرة بس (٦٢dp) وبتتحرك بـupdateViewLayout،
 *     فكل فريم بيرسم مربع صغير مش الشاشة كلها.
 *  ٣. الدوسة نفسها مابتستناش الحركة: flyTo بترجع فورًا وبتحط الشغل على الـmain،
 *     ولو النافذة ما اتضافتش أو الحركة اتأخرت، الدوسة بتحصل عادي.
 */
object FlyingDropletCursor {

    /** تصغير القطرة: ٨٤×٦٤dp بتبقى ٣٨×٢٩dp. */
    private const val SCALE = 0.45f

    /** مقاس النافذة: القطرة + هالة النبضة حوالينها. */
    private const val WINDOW_DP = 62f

    private const val FLIGHT_MS = 200L
    private const val PULSE_MS = 420L
    /** بعد آخر دوسة: القطرة بتفضل ظاهرة ٤٥٠٠ms وبعدها بترجع للفقاعة وتختفي. */
    private const val IDLE_MS = 4_500L
    private const val LEAVE_MS = 380L

    private val main = Handler(Looper.getMainLooper())

    private var wm: WindowManager? = null
    private var holder: FrameLayout? = null
    private var params: WindowManager.LayoutParams? = null
    private var owner: Owner? = null
    private var animator: android.animation.ValueAnimator? = null
    private var hideRunnable: Runnable? = null

    /** مركز القطرة الحالي بالبكسل (إحداثيات الشاشة). -1 يعني لسه مظهرتش. */
    private var cx = -1f
    private var cy = -1f
    private var density = 1f
    private var hiddenForShot = false

    private val bubbleState = mutableStateOf(BubbleState.IDLE)
    private val pulseToken = mutableIntStateOf(0)

    /** ComposeView جوه overlay محتاج LifecycleOwner وSavedStateRegistry بنفسه. */
    private class Owner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
        private val registry = LifecycleRegistry(this)
        private val controller = SavedStateRegistryController.create(this)
        private val store = ViewModelStore()

        override val lifecycle: Lifecycle get() = registry
        override val savedStateRegistry: SavedStateRegistry get() = controller.savedStateRegistry
        override val viewModelStore: ViewModelStore get() = store

        fun start() {
            runCatching {
                controller.performAttach()
                controller.performRestore(null)
            }
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            runCatching { registry.currentState = Lifecycle.State.DESTROYED }
            store.clear()
        }
    }

    fun isOn(ctx: Context): Boolean = Prefs.flyingCursor(ctx)

    /** بتتنادى من خدمة الوصول. أي فشل هنا بيتسجل وبس — الخدمة والدوسة ما بيتأثروش. */
    fun attach(service: TomaAccessibilityService) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { runCatching { attach(service) }.onFailure { note("attach-post-fail", it) } }
            return
        }
        if (holder != null) return
        if (!Prefs.flyingCursor(service)) {
            TomaLog.line("CURSOR", "off", "القطرة الطائرة مقفولة")
            return
        }
        val manager = service.getSystemService(Context.WINDOW_SERVICE) as? WindowManager ?: run {
            TomaLog.line("CURSOR", "no-wm", "")
            return
        }
        // الكثافة من مقاييس النافذة الحقيقية — نفس درس الفقاعة
        val d = runCatching { manager.currentWindowMetrics.density }
            .getOrDefault(service.resources.displayMetrics.density)
        density = d
        val size = (WINDOW_DP * d).toInt().coerceAtLeast(24)
        val lp = WindowManager.LayoutParams(
            size,
            size,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            x = -size
            y = -size
        }

        val own = Owner().also { it.start() }
        val frame = FrameLayout(service).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            visibility = View.GONE
        }
        frame.setViewTreeLifecycleOwner(own)
        frame.setViewTreeSavedStateRegistryOwner(own)
        frame.setViewTreeViewModelStoreOwner(own)
        val compose = ComposeView(service).apply {
            isClickable = false
            isFocusable = false
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            setViewTreeLifecycleOwner(own)
            setViewTreeSavedStateRegistryOwner(own)
            setViewTreeViewModelStoreOwner(own)
            setContent {
                androidx.compose.material3.MaterialTheme {
                    CursorBody(
                        pulseToken = pulseToken.intValue,
                        state = bubbleState.value,
                        realDensity = d
                    )
                }
            }
        }
        frame.addView(
            compose,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT
            )
        )
        val added = runCatching { manager.addView(frame, lp) }
        if (added.isFailure) {
            runCatching { own.destroy() }
            TomaLog.line(
                "CURSOR", "attach-failed",
                "${added.exceptionOrNull()?.javaClass?.simpleName}: " +
                    "${added.exceptionOrNull()?.message ?: ""}".take(120) +
                    " — الدوسة بتتنفذ عادي"
            )
            return
        }
        wm = manager
        holder = frame
        params = lp
        owner = own
        TomaLog.line("CURSOR", "attach", "window=${size}x$size | density=$d | scale=$SCALE")
    }

    fun detach() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { runCatching { detach() }.onFailure { note("detach-post-fail", it) } }
            return
        }
        animator?.cancel()
        animator = null
        hideRunnable?.let { main.removeCallbacks(it) }
        hideRunnable = null
        val manager = wm
        val frame = holder
        if (manager != null && frame != null) runCatching { manager.removeView(frame) }
        owner?.let { runCatching { it.destroy() } }
        owner = null
        holder = null
        params = null
        wm = null
        cx = -1f
        cy = -1f
        hiddenForShot = false
        TomaLog.line("CURSOR", "detach", "")
    }

    /** بيطابق النافذة مع الإعداد: شغالة والخدمة موجودة = مضافة، غير كده = مشالة. */
    fun sync(ctx: Context) {
        val svc = TomaAccessibilityService.instance
        if (svc == null) {
            detach()
            return
        }
        if (Prefs.flyingCursor(ctx)) {
            if (holder == null) attach(svc)
        } else {
            detach()
        }
    }

    /**
     * طيران لمكان الدوسة. بترجع فورًا — مفيش انتظار ولا استثناء بيطلع منها.
     * اللي بيدوس بينداها وبيكمّل دوسة على طول.
     */
    fun flyTo(x: Float, y: Float) {
        main.post {
            runCatching { fly(x, y) }.onFailure { note("fly-fail", it) }
        }
    }

    private fun fly(x: Float, y: Float) {
        val manager = wm ?: return
        val frame = holder ?: return
        val lp = params ?: return
        val size = lp.width.toFloat()
        val half = size / 2f
        val bounds = runCatching { manager.currentWindowMetrics.bounds }.getOrNull()
        val screenW = (bounds?.width() ?: frame.resources.displayMetrics.widthPixels).toFloat()
        val screenH = (bounds?.height() ?: frame.resources.displayMetrics.heightPixels).toFloat()
        val (sx, sy) = CursorPath.startPoint(cx, cy, screenW, screenH)
        val tx = x.coerceIn(0f, screenW)
        val ty = y.coerceIn(0f, screenH)

        hideRunnable?.let { main.removeCallbacks(it) }
        hideRunnable = null
        animator?.cancel()

        frame.visibility = View.VISIBLE
        hiddenForShot = false
        bubbleState.value = BubbleState.EXECUTING

        val a = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = FLIGHT_MS
            interpolator = android.view.animation.DecelerateInterpolator(1.4f)
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                val (px, py) = CursorPath.point(sx, sy, tx, ty, t)
                cx = px
                cy = py
                lp.x = (px - half).toInt()
                lp.y = (py - half).toInt()
                runCatching { manager.updateViewLayout(frame, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    cx = tx
                    cy = ty
                    pulseToken.intValue += 1
                    bubbleState.value = BubbleState.DONE
                    // مش بتختفي على طول: بتستنى ٤٥٠٠ms من غير حركة، وبعدها ترجع ناحية الفقاعة
                    val r = Runnable { goHome() }
                    hideRunnable = r
                    main.postDelayed(r, IDLE_MS)
                }
            })
            start()
        }
        animator = a
    }

    /** رجوع هادي ناحية الفقاعة (أو حافة الشاشة لو مفيش فقاعة)، وبعدها تختفي. */
    private fun goHome() {
        val manager = wm ?: return
        val frame = holder ?: return
        val lp = params ?: return
        val bounds = runCatching { manager.currentWindowMetrics.bounds }.getOrNull()
        val screenW = (bounds?.width() ?: frame.resources.displayMetrics.widthPixels).toFloat()
        val screenH = (bounds?.height() ?: frame.resources.displayMetrics.heightPixels).toFloat()
        val home = runCatching { BubbleController.centerOnScreen() }.getOrNull()
        val hx = home?.x?.toFloat() ?: (screenW - lp.width)
        val hy = home?.y?.toFloat() ?: (screenH * 0.6f)
        val sx = cx
        val sy = cy
        val half = lp.width / 2f
        bubbleState.value = BubbleState.IDLE
        val a = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = LEAVE_MS
            interpolator = android.view.animation.AccelerateDecelerateInterpolator()
            addUpdateListener { va ->
                val t = va.animatedValue as Float
                val px = sx + (hx - sx) * t
                val py = sy + (hy - sy) * t
                cx = px
                cy = py
                lp.x = (px - half).toInt()
                lp.y = (py - half).toInt()
                runCatching { manager.updateViewLayout(frame, lp) }
            }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    runCatching { frame.visibility = View.GONE }
                    cx = -1f
                    cy = -1f
                    TomaLog.line("CURSOR", "home", "رجعت واختفت")
                }
            })
            start()
        }
        animator = a
    }

    /**
     * إخفاء لحظة السكرين شوت. النداء من ثريد تاني بيستنى الـmain يحوّل الvisibility،
     * عشان الصورة ما تتاخدش والمؤشر لسه ظاهر.
     */
    fun hideForShotBlocking() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            hideForShot()
            return
        }
        val latch = CountDownLatch(1)
        main.post {
            runCatching { hideForShot() }
            latch.countDown()
        }
        runCatching { latch.await(300, TimeUnit.MILLISECONDS) }
    }

    private fun hideForShot() {
        val frame = holder ?: return
        if (frame.visibility == View.VISIBLE) {
            hiddenForShot = true
            frame.visibility = View.INVISIBLE
        }
    }

    fun restoreAfterShot() {
        main.post {
            if (!hiddenForShot) return@post
            hiddenForShot = false
            runCatching { holder?.visibility = View.VISIBLE }
        }
    }

    private fun note(where: String, t: Throwable) {
        TomaLog.line("CURSOR", where, "${t.javaClass.simpleName}: ${t.message ?: ""}".take(120))
    }

    /** جسم المؤشر: القطرة الحقيقية مصغّرة + هالة النبضة حوالينها، جوه نافذة صغيرة. */
    @Composable
    private fun CursorBody(pulseToken: Int, state: BubbleState, realDensity: Float) {
        val pulse = remember { Animatable(0f) }
        LaunchedEffect(pulseToken) {
            if (pulseToken == 0) return@LaunchedEffect
            pulse.snapTo(0f)
            pulse.animateTo(1f, tween(PULSE_MS.toInt()))
        }
        // بنصغّر الكثافة نفسها، فالقطرة بتترسم بالكود بتاعها من غير أي قص
        CompositionLocalProvider(LocalDensity provides Density(realDensity * SCALE, 1f)) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Canvas(Modifier.fillMaxSize()) {
                    val p = pulse.value
                    if (p > 0f && p < 1f) {
                        val r0 = size.minDimension * 0.30f
                        val r1 = size.minDimension * 0.49f
                        drawCircle(
                            color = Color(0xFFF26B1D).copy(alpha = 0.55f * (1f - p)),
                            radius = r0 + (r1 - r0) * p,
                            style = Stroke(width = (1f + 3f * (1f - p)) * realDensity)
                        )
                    }
                }
                DropletBubble(state = state, voiceAmp = 0f, flipped = false)
            }
        }
    }
}

/**
 * مسار الطيران: قوس ناعم من مكان القطرة لمكان الدوسة.
 * دالة نقية — الاختبارات بتشوف الأرقام من غير أندرويد.
 */
internal object CursorPath {

    /** نقطة على القوس عند نسبة t (٠ البداية، ١ الهدف). القوس مرفوع لفوق شوية. */
    fun point(sx: Float, sy: Float, tx: Float, ty: Float, t: Float): Pair<Float, Float> {
        val k = t.coerceIn(0f, 1f)
        val mx = (sx + tx) / 2f
        val my = (sy + ty) / 2f - hypot(tx - sx, ty - sy) * 0.18f
        val u = 1f - k
        return Pair(
            u * u * sx + 2f * u * k * mx + k * k * tx,
            u * u * sy + 2f * u * k * my + k * k * ty
        )
    }

    /** مكان البداية: آخر مكان للقطرة، أو حافة الشاشة اليمين لو لسه مظهرتش. */
    fun startPoint(lastX: Float, lastY: Float, screenW: Float, screenH: Float): Pair<Float, Float> {
        if (lastX >= 0f && lastY >= 0f) return Pair(lastX, lastY)
        return Pair(screenW - 1f, screenH * 0.6f)
    }
}
