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
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.ComposeView
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlin.math.abs

/**
 * الفقاعة العايمة: بتسمع على طول من غير ما تفتح التطبيق، وبتتسحب وتفضل في مكانها،
 * وبتلزق في أقرب جنب. دوسة طويلة بتشيلها.
 */
object BubbleController {

    /** نسبة تكبير الفقاعة لما تبقى هي فقاعة الشاشة الرئيسية. */
    private const val HERO_SCALE = 2.6f

    private var view: android.view.View? = null
    /** مركز (بكسل) تتفتح عنده الفقاعة الجاية — بيمرّره التطبيق من فقاعة الشاشة الرئيسية. */
    private var pendingCenter: android.graphics.Point? = null
    /** فقاعة واحدة: نفس النافذة بحجم البطل والتطبيق في المقدمة، وبحجمها العادي وهو ورا. */
    private var heroMode = false
    /** الأنيميشن خلص على الحالة الحالية؟ */
    private var heroSettled = false
    private var heroAnim: Runnable? = null
    /** مكان الفقاعة العادي (الصغير) قبل ما تكبر — بنرجع له. */
    private var floatX = -1
    private var floatY = -1
    private var params: WindowManager.LayoutParams? = null
    private var panel: TextView? = null
    private var panelParams: WindowManager.LayoutParams? = null
    private var lastHeard = ""
    private var lastSay = ""
    private var panelShownAt = 0L
    private var wm: WindowManager? = null
    private val main = Handler(Looper.getMainLooper())
    private var ticker: Runnable? = null
    private val bubbleState = mutableStateOf(BubbleState.IDLE)
    private val ampState = mutableFloatStateOf(0f)
    private val flippedState = mutableStateOf(false)
    private var owner: OverlayOwner? = null
    private var lastTapAt = 0L
    private var permSticky = false
    /** جستشر في الجو؟ إعادة تخطيط اللوحة أثناءه بتلغي الجستشر الطويل على سامسونج. */
    @Volatile private var gestureDepth = 0
    @Volatile private var gestureAt = 0L
    private var noticeText = ""
    private var noticeUntil = 0L

    fun gestureStarted() {
        gestureDepth += 1
        gestureAt = System.currentTimeMillis()
    }

    fun gestureEnded() {
        if (gestureDepth > 0) gestureDepth -= 1
    }

    /** بيعتبر فيه جستشر لو النداء الأخير لسه قريب — لو الـcallback ضاع ما نجمّدش اللوحة. */
    private fun gestureBusy(): Boolean =
        gestureDepth > 0 && System.currentTimeMillis() - gestureAt < 1500L

    /** ComposeView جوه overlay محتاج LifecycleOwner وSavedStateRegistry بنفسه. */
    private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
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
            }.onFailure { TomaLog.line("BUBBLE", "savedstate", (it.message ?: "").take(100)) }
            registry.currentState = Lifecycle.State.RESUMED
        }

        fun destroy() {
            runCatching { registry.currentState = Lifecycle.State.DESTROYED }
            store.clear()
        }
    }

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
        // الكثافة من مقاييس النافذة الحقيقية مش من موارد السياق:
        // السياق كان بيرجّع كثافة مختلفة (١٫٧٥) فالفقاعة طلعت 147x112 بدل 220x168
        val density = runCatching { manager.currentWindowMetrics.density }
            .getOrDefault(dm.density)
        val size = (84 * density).toInt()
        val sizeH = (64 * density).toInt()

        // ١) البديل الجاهز: فقاعة عادية بتظهر مهما حصل
        val fallback = TextView(ctx).apply {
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
        // الـowner بيتحط على الحاوية نفسها كمان: كومبوز بيدوّر عليه من الأب
        val own = if (Prefs.droplet(ctx)) OverlayOwner().also { it.start() } else null
        owner = own
        val holder = android.widget.FrameLayout(ctx)
        if (own != null) {
            holder.setViewTreeLifecycleOwner(own)
            holder.setViewTreeSavedStateRegistryOwner(own)
            holder.setViewTreeViewModelStoreOwner(own)
        }
        holder.addView(
            fallback,
            android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT
            )
        )

        // ٢) القطرة فوقه. أي فشل هنا بيشيلها ويسيب البديل شغال
        if (Prefs.droplet(ctx)) {
            runCatching {
                val o = own ?: return@runCatching
                val compose = ComposeView(ctx).apply {
                    setViewTreeLifecycleOwner(o)
                    setViewTreeSavedStateRegistryOwner(o)
                    setViewTreeViewModelStoreOwner(o)
                    isClickable = false
                    isFocusable = false
                    setContent {
                        androidx.compose.material3.MaterialTheme {
                            DropletBubble(
                                state = bubbleState.value,
                                voiceAmp = ampState.value,
                                flipped = flippedState.value
                            )
                        }
                    }
                }
                holder.addView(
                    compose,
                    android.widget.FrameLayout.LayoutParams(
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                        android.widget.FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
                compose.post {
                    runCatching {
                        if (compose.width > 0 && compose.height > 0) {
                            fallback.visibility = View.GONE
                            TomaLog.line("BUBBLE", "droplet", "القطرة اترسمت ${compose.width}x${compose.height}")
                        } else {
                            TomaLog.line("BUBBLE", "droplet-empty", "مقاس صفر — البديل ظاهر")
                        }
                    }
                }
            }.onFailure {
                TomaLog.line(
                    "BUBBLE", "compose-failed",
                    "${it.javaClass.simpleName}: ${it.message ?: ""}".take(140)
                )
                Prefs.setDroplet(ctx, false)
            }
        } else {
            TomaLog.line("BUBBLE", "plain", "فقاعة عادية")
        }

        val savedX = Prefs.bubbleX(ctx)
        val savedY = Prefs.bubbleY(ctx)
        val lp = WindowManager.LayoutParams(
            size,
            sizeH,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            // المكان المحفوظ بيتقصّ على حدود الشاشة الحالية — ممكن يكون من شاشة تانية أو دوران
            val bounds = runCatching { manager.currentWindowMetrics.bounds }.getOrNull()
            val screenW = bounds?.width() ?: dm.widthPixels
            val screenH = bounds?.height() ?: dm.heightPixels
            val ins = runCatching {
                manager.currentWindowMetrics.windowInsets
                    .getInsetsIgnoringVisibility(
                        android.view.WindowInsets.Type.systemBars() or
                            android.view.WindowInsets.Type.displayCutout()
                    )
            }.getOrNull()
            val top = ins?.top ?: 0
            val bottom = ins?.bottom ?: 0
            val centre = pendingCenter
            pendingCenter = null
            val (cx, cy) = if (centre != null) {
                BubbleMath.clampCenter(
                    centerX = centre.x,
                    centerY = centre.y,
                    screenW = screenW,
                    screenH = screenH,
                    size = size,
                    sizeH = sizeH,
                    topInset = top,
                    bottomInset = bottom
                )
            } else {
                BubbleMath.clamp(
                    savedX = savedX,
                    savedY = savedY,
                    screenW = screenW,
                    screenH = screenH,
                    size = size,
                    sizeH = sizeH,
                    topInset = top,
                    bottomInset = bottom,
                    defaultX = screenW - size - 12,
                    defaultY = (screenH * 0.55f).toInt()
                )
            }
            x = cx
            y = cy
            TomaLog.line(
                "BUBBLE", "pos",
                "saved=($savedX,$savedY) → ($cx,$cy) | screen=${screenW}x$screenH | insets=$top/$bottom"
            )
        }

        var startX = 0
        var startY = 0
        var touchX = 0f
        var touchY = 0f
        var moved = false
        var downAt = 0L

        holder.setOnTouchListener { _, ev ->
            when (ev.action) {
                MotionEvent.ACTION_DOWN -> {
                    startX = lp.x
                    startY = lp.y
                    touchX = ev.rawX
                    touchY = ev.rawY
                    moved = false
                    downAt = System.currentTimeMillis()
                    // فيدباك عند لحظة ما الضغطة تبقى ضغط طويل — قبل كده مفيش أي علامة
                    if (!heroMode) {
                        holder.postDelayed({
                            if (!moved && System.currentTimeMillis() - downAt >= 900) {
                                runCatching {
                                    holder.performHapticFeedback(
                                        android.view.HapticFeedbackConstants.LONG_PRESS
                                    )
                                }
                            }
                        }, 900L)
                    }
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = (ev.rawX - touchX).toInt()
                    val dy = (ev.rawY - touchY).toInt()
                    if (heroMode) return@setOnTouchListener true
                    if (abs(dx) > 12 || abs(dy) > 12) moved = true
                    if (moved) {
                        lp.x = clampX(startX + dx, size, dm.widthPixels)
                        lp.y = clampY(startY + dy, sizeH, dm.heightPixels)
                        runCatching { manager.updateViewLayout(holder, lp) }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        // لزق في أقرب جنب + حفظ المكان
                        val mid = dm.widthPixels / 2
                        lp.x = if (lp.x + size / 2 < mid) 8 else dm.widthPixels - size - 8
                        lp.y = clampY(lp.y, sizeH, dm.heightPixels)
                        runCatching { manager.updateViewLayout(holder, lp) }
                        Prefs.setBubblePos(ctx, lp.x, lp.y)
                        TomaLog.line("BUBBLE", "moved", "x=${lp.x} | y=${lp.y}")
                    } else {
                        val held = System.currentTimeMillis() - downAt
                        // ٩٠٠ms: أي دوسة عادية أطول من ٦٠٠ms كانت بتتشال وتقفل الجلسة
                        if (held > 900 && !heroMode) {
                            // الضغط الطويل بيقفل الجلسة بس — الفقاعة بتفضل في مكانها.
                            // شيلها نهائي من مفتاح الإعدادات، مش من دوسة
                            com.tamer.toma.voice.VoiceLoop.stop("ضغط طويل على الفقاعة")
                            TomaLog.line("BUBBLE", "long-press", "الجلسة اتقفلت | الفقاعة في مكانها")
                        } else {
                            // الحاوية فيها طفلين (الفقاعة العادية والقطرة) — دوسة واحدة ممكن
                            // توصل مرتين، فبناخد أول واحدة بس
                            val now = System.currentTimeMillis()
                            if (now - lastTapAt > 800) {
                                lastTapAt = now
                                // دوسة = تبديل زي الأصل: شغالة تقفلها، مقفولة تفتحها
                                com.tamer.toma.voice.VoiceLoop.toggle(ctx)
                                if (heroMode) {
                                    // فقاعة واحدة: بنصغّرها وبعدها التطبيق يروح ورا
                                    val home = android.content.Intent(android.content.Intent.ACTION_MAIN)
                                        .addCategory(android.content.Intent.CATEGORY_HOME)
                                        .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                                    runCatching { ctx.startActivity(home) }
                                    setHero(service, false)
                                }
                            } else {
                                TomaLog.line("BUBBLE", "tap-debounce", "دوسة مكررة اتجاهلت")
                            }
                        }
                    }
                    true
                }
                else -> false
            }
        }

        runCatching { manager.addView(holder, lp) }
        view = holder
        params = lp
        // لو التطبيق في المقدمة وقت ما النافذة اتعملت، الفقاعة تبدأ بحجم البطل على طول
        if (heroMode) setHero(service, true, animate = false)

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
                if (view == null) return
                val st = VoiceRunner.state.value
                val now = System.currentTimeMillis()
                val dm = ctx.resources.displayMetrics
                bubbleState.value = when {
                    st.listening -> BubbleState.LISTENING
                    com.tamer.toma.voice.VoiceController.isSpeaking() -> BubbleState.SPEAKING
                    st.busy && st.phase == "think" -> BubbleState.THINKING
                    st.busy -> BubbleState.EXECUTING
                    st.lastOk == true && now - st.lastAt < 2500 -> BubbleState.DONE
                    st.lastOk == false && now - st.lastAt < 4000 -> BubbleState.ERROR
                    else -> BubbleState.IDLE
                }
                ampState.value = if (st.listening) st.amp else 0f
                val p = params
                flippedState.value = p != null && p.x + p.width / 2 < dm.widthPixels / 2
                updatePanel(ctx)
                main.postDelayed(this, 60L)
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
    /** إذن المايك ناقص: اللوحة بتفضل ظاهرة والدوسة بتفتح إعدادات التطبيق. */
    fun showMicPermission(ctx: Context) {
        main.post {
            val p = panel ?: return@post
            val plp = panelParams ?: return@post
            val manager = wm ?: return@post
            permSticky = true
            p.text = "محتاج إذن المايك عشان أسمعك — دوس هنا"
            plp.flags = plp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
            runCatching { manager.updateViewLayout(p, plp) }
            p.isClickable = true
            p.setOnClickListener {
                runCatching {
                    ctx.startActivity(
                        android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.fromParts("package", ctx.packageName, null)
                        ).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    TomaLog.line("BUBBLE", "mic-perm", "فتحت إعدادات التطبيق")
                }
            }
            p.visibility = View.VISIBLE
            panelShownAt = System.currentTimeMillis()
        }
    }

    /** رسالة قصيرة في الشريط بتفضل 8 ثواني. */
    fun showNotice(ctx: Context, text: String) {
        main.post {
            val p = panel ?: return@post
            p.text = text
            p.visibility = View.VISIBLE
            noticeText = text
            noticeUntil = System.currentTimeMillis() + 8000
            panelShownAt = System.currentTimeMillis()
        }
    }

    fun clearMicPermission() {
        main.post {
            if (!permSticky) return@post
            permSticky = false
            val p = panel ?: return@post
            val plp = panelParams ?: return@post
            p.setOnClickListener(null)
            p.isClickable = false
            plp.flags = plp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
            runCatching { wm?.updateViewLayout(p, plp) }
            p.visibility = View.GONE
        }
    }

    private fun updatePanel(ctx: Context) {
        val p = panel ?: return
        if (permSticky) return
        // جستشر في الجو: مفيش إعادة تخطيط للنافذة دلوقتي — التحديث بيستنى ما يخلص
        if (gestureBusy()) return
        if (noticeText.isNotEmpty() && System.currentTimeMillis() < noticeUntil) {
            p.text = noticeText
            p.visibility = View.VISIBLE
            return
        }
        noticeText = ""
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

        // سطر واحد صغير: الحالة + اللي سمعه
        val live = com.tamer.toma.live.LiveSession.isActive()
        val silentMs = if (live) com.tamer.toma.live.LiveSession.silentForMs() else 0L
        // الترتيب في BubbleLabel: التنفيذ بيغلب السكوت، والكلام بيغلب «مش سامعك».
        val label = BubbleLabel.label(
            reconnecting = com.tamer.toma.live.LiveSession.isReconnecting(),
            busy = st.busy,
            phase = st.phase,
            step = st.step,
            speaking = com.tamer.toma.voice.VoiceController.isSpeaking(),
            live = live,
            silentMs = silentMs
        )
        val heardLine = st.heard.trim()
        // الرد نص (وضع TEXT): لازم يظهر على الفقاعة نفسها، مش جوه التطبيق بس
        val sayLine = st.lastSay.trim()
        val showHeard = heardLine.isNotBlank()
        val active = live || st.listening || st.busy || com.tamer.toma.voice.VoiceController.isSpeaking()
        if (label.isBlank() && !showHeard && sayLine.isBlank()) {
            if (p.visibility != View.GONE) p.visibility = View.GONE
            return
        }
        // الشريط بيفضل ظاهر طول ما فيه جلسة شغالة، وبيختفي بعد 6 ثواني من آخر تحديث لو مفيش
        // الرد بيفضل مقروء أطول من سطر الحالة — ويتشال أول ما يبدأ أمر جديد
        val keepMs = if (sayLine.isNotBlank()) 15_000L else 6_000L
        if (!active && System.currentTimeMillis() - panelShownAt > keepMs) {
            p.visibility = View.GONE
            return
        }
        if (active) panelShownAt = System.currentTimeMillis()

        // الحالة الأول، وبعدها الرد نفسه (٣ سطور كحد أقصى)، واللي سمعه سطر ثانوي
        val text = buildString {
            if (label.isNotBlank()) append(label)
            if (sayLine.isNotBlank()) {
                if (label.isNotBlank()) append(" • ")
                append(sayLine.take(180))
            }
            if (showHeard) {
                if (isNotEmpty()) append(" • ")
                append("«").append(heardLine.take(40)).append("»")
            }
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

    /** مركز الفقاعة على الشاشة (بكسل) — القطرة الطائرة بترجع ناحيته بعد ما تخلص. */
    fun centerOnScreen(): android.graphics.Point? {
        val lp = params ?: return null
        if (view == null) return null
        return android.graphics.Point(lp.x + lp.width / 2, lp.y + lp.height / 2)
    }

    private fun dp(ctx: Context, v: Int): Int = (v * ctx.resources.displayMetrics.density).toInt()

    private fun clampX(x: Int, size: Int, screenW: Int): Int = x.coerceIn(0, (screenW - size).coerceAtLeast(0))
    private fun clampY(y: Int, size: Int, screenH: Int): Int = y.coerceIn(0, (screenH - size).coerceAtLeast(0))

    /**
     * بيخفي الفقاعة للحظة التصوير بس ويرجّعها فورًا.
     * الإخفاء على الـmain، والتصوير على ثريد تاني، والرجوع في finally.
     */
    fun hideBriefly(block: () -> Unit) {
        val v = view
        main.post {
            val wasVisible = v?.visibility == View.VISIBLE
            runCatching { if (wasVisible) v?.visibility = View.INVISIBLE }
            main.postDelayed({
                Thread {
                    try {
                        block()
                    } catch (t: Throwable) {
                        TomaLog.line("BUBBLE", "capture-fail", t.javaClass.simpleName)
                    } finally {
                        main.post { runCatching { if (wasVisible) v?.visibility = View.VISIBLE } }
                    }
                }.start()
            }, 35)
        }
    }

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
        owner?.destroy()
        owner = null
        view = null
        params = null
    }

    /**
     * إخفاء/إظهار الفقاعة من غير ما نهدّ النافذة.
     * التطبيق بيستخدمها: الفقاعة العايمة مش بتظهر وهو في المقدمة، وبترجع أول ما يروح ورا.
     * لو النافذة مش موجودة أصلًا وطالب إظهار، بنعملها show عادي.
     */
    /**
     * تثبيت مكان الفقاعة الجاي عند مركز معيّن على الشاشة (بكسل).
     * التطبيق بيحسب مركز فقاعته في الشاشة الرئيسية وبيمرّره قبل ما يخرج،
     * فالفقاعة العايمة تظهر في نفس النقطة اللي الفقاعة صغرت عندها.
     */
    fun placeAt(service: TomaAccessibilityService, centerX: Int, centerY: Int) {
        pendingCenter = android.graphics.Point(centerX, centerY)
        TomaLog.line("BUBBLE", "place-at", "center=($centerX,$centerY)")
    }

    /**
     * فقاعة واحدة: نفس نافذة الأوفرلاي بتكبر لحجم البطل في نص الشاشة والتطبيق في المقدمة،
     * وبتصغر وترجع لمكانها العادي لما التطبيق يروح ورا. النافذة بتتغيّر حجمها/مكانها
     * بالتدريج فالشكل بيتحوّل بسلاسة، والفقاعة نفسها ما اتغيّرش رسمها.
     */
    fun setHero(service: TomaAccessibilityService, hero: Boolean, animate: Boolean = true) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post { runCatching { setHero(service, hero, animate) } }
            return
        }
        // نفس الحالة المطلوبة: مفيش إعادة أنيميشن. النداءات المتكررة كانت بتعمل رجّة
        if (heroMode == hero && heroSettled) {
            TomaLog.line("BUBBLE", "hero-skip", "hero=$hero | already")
            return
        }
        heroMode = hero
        val v = view
        val lp = params
        val manager = wm
        if (v == null || lp == null || manager == null) {
            TomaLog.line("BUBBLE", "hero-wait", "hero=$hero | مفيش نافذة")
            return
        }
        val density = runCatching { manager.currentWindowMetrics.density }
            .getOrDefault(v.resources.displayMetrics.density)
        val bounds = runCatching { manager.currentWindowMetrics.bounds }.getOrNull()
        val screenW = bounds?.width() ?: v.resources.displayMetrics.widthPixels
        val screenH = bounds?.height() ?: v.resources.displayMetrics.heightPixels
        val ins = runCatching {
            manager.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(
                    android.view.WindowInsets.Type.systemBars() or
                        android.view.WindowInsets.Type.displayCutout()
                )
        }.getOrNull()
        val top = ins?.top ?: 0
        val bottom = ins?.bottom ?: 0

        val heroW = (84 * density * HERO_SCALE).toInt()
        val heroH = (64 * density * HERO_SCALE).toInt()
        val smallW = (84 * density).toInt()
        val smallH = (64 * density).toInt()

        val heroX = (screenW - heroW) / 2
        val heroY = (top + ((screenH - top - bottom) * 0.42f).toInt() - heroH / 2).coerceAtLeast(top)
        if (floatX < 0) { floatX = if (hero) lp.x else lp.x; floatY = if (hero) lp.y else lp.y }
        val (smallX, smallY) = BubbleMath.clamp(
            savedX = if (floatX >= 0) floatX else screenW - smallW - 12,
            savedY = if (floatY >= 0) floatY else (screenH * 0.55f).toInt(),
            screenW = screenW, screenH = screenH,
            size = smallW, sizeH = smallH,
            topInset = top, bottomInset = bottom,
            defaultX = screenW - smallW - 12,
            defaultY = (screenH * 0.55f).toInt()
        )

        // النافذة بتتحط على مقاس البطل مرة واحدة، والحركة كلها scale + translation على الفيو:
        // مفيش resize ولا layout في كل فريم — أرخص حاجة على جهاز بطيء.
        val k = smallW.toFloat() / heroW
        val dx = (smallX + smallW / 2f) - (heroX + heroW / 2f)
        val dy = (smallY + smallH / 2f) - (heroY + heroH / 2f)

        heroAnim?.let { main.removeCallbacks(it) }
        v.animate().cancel()

        if (!animate) {
            heroSettled = true
            lp.width = heroW; lp.height = heroH; lp.x = heroX; lp.y = heroY
            if (!hero) { lp.width = smallW; lp.height = smallH; lp.x = smallX; lp.y = smallY }
            runCatching { manager.updateViewLayout(v, lp) }
            v.scaleX = 1f; v.scaleY = 1f; v.translationX = 0f; v.translationY = 0f
            TomaLog.line("BUBBLE", "hero", "hero=$hero | ${lp.width}x${lp.height} @(${lp.x},${lp.y})")
            return
        }

        // نبدأ من الحالة اللي هو فيها بصريًا
        val fromScale = if (hero) k else 1f
        val toScale = if (hero) 1f else k
        val fromDx = if (hero) dx else 0f
        val toDx = if (hero) 0f else dx
        val fromDy = if (hero) dy else 0f
        val toDy = if (hero) 0f else dy

        lp.width = heroW; lp.height = heroH; lp.x = heroX; lp.y = heroY
        runCatching { manager.updateViewLayout(v, lp) }
        v.scaleX = fromScale; v.scaleY = fromScale
        v.translationX = fromDx; v.translationY = fromDy
        TomaLog.line("BUBBLE", "hero-start", "hero=$hero | ${heroW}x$heroH → scale=$toScale")

        heroSettled = false
        v.animate()
            .scaleX(toScale).scaleY(toScale)
            .translationX(toDx).translationY(toDy)
            .setDuration(200L)
            .setInterpolator(android.view.animation.DecelerateInterpolator(1.6f))
            .withEndAction {
                heroSettled = true
                if (!hero) {
                    // نقلة واحدة أخيرة لحدود النافذة الحقيقية، وبعدها الشكل زي ما هو
                    lp.width = smallW; lp.height = smallH; lp.x = smallX; lp.y = smallY
                    runCatching { manager.updateViewLayout(v, lp) }
                    v.scaleX = 1f; v.scaleY = 1f
                    v.translationX = 0f; v.translationY = 0f
                }
                TomaLog.line("BUBBLE", "hero", "hero=$hero | ${lp.width}x${lp.height} @(${lp.x},${lp.y})")
            }
            .start()
    }

    private data class Quad(val w: Int, val h: Int, val x: Int, val y: Int)

    fun setVisible(service: TomaAccessibilityService, visible: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            main.post {
                runCatching { setVisible(service, visible) }.onFailure {
                    TomaLog.line("BUBBLE", "visible-crash", (it.message ?: it.javaClass.simpleName).take(120))
                }
            }
            return
        }
        val v = view
        if (v == null) {
            if (visible) show(service)
            return
        }
        // المكان اللي الفقاعة صغرت عنده في الشاشة الرئيسية بيتطبّق لحظة الإظهار، مش عند الإنشاء
        if (visible) {
            val pc = pendingCenter
            val lp = params
            val manager = wm
            if (pc != null && lp != null && manager != null) {
                pendingCenter = null
                val bounds = runCatching { manager.currentWindowMetrics.bounds }.getOrNull()
                val ins = runCatching {
                    manager.currentWindowMetrics.windowInsets
                        .getInsetsIgnoringVisibility(
                            android.view.WindowInsets.Type.systemBars() or
                                android.view.WindowInsets.Type.displayCutout()
                        )
                }.getOrNull()
                val (nx, ny) = BubbleMath.clampCenter(
                    centerX = pc.x,
                    centerY = pc.y,
                    screenW = bounds?.width() ?: v.resources.displayMetrics.widthPixels,
                    screenH = bounds?.height() ?: v.resources.displayMetrics.heightPixels,
                    size = lp.width,
                    sizeH = lp.height,
                    topInset = ins?.top ?: 0,
                    bottomInset = ins?.bottom ?: 0
                )
                lp.x = nx
                lp.y = ny
                runCatching { manager.updateViewLayout(v, lp) }
                TomaLog.line("BUBBLE", "place-applied", "($nx,$ny) | size=${lp.width}x${lp.height}")
            }
        }
        val target = if (visible) View.VISIBLE else View.GONE
        runCatching { v.visibility = target }
        panel?.let { runCatching { it.visibility = target } }
        if (visible) startTicker(service) else stopTicker()
        TomaLog.line(
            "BUBBLE", if (visible) "visible" else "hidden",
            if (visible) "التطبيق ورا" else "التطبيق في المقدمة"
        )
    }
}
