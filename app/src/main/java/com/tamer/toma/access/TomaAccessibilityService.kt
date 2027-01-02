package com.tamer.toma.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog
import com.tamer.toma.input.TomaIme
import com.tamer.toma.input.TypeOutcome
import com.tamer.toma.input.TypeResult

/**
 * الخدمة اللي بتشوف الشاشة وتلمس بدال المستخدم.
 * مفيش shell ولا root — AccessibilityService بس، زي أي تطبيق تحكم.
 */
class TomaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: TomaAccessibilityService? = null
            private set
        fun isConnected(): Boolean = instance != null
    }

    @Volatile private var lastElements: List<UiElement> = emptyList()
    val settle = SettleTracker()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        // أي خطأ هنا مايقتلش الخدمة — بيتسجّل ونكمّل
        runCatching {
            if (Prefs.bubbleOn(this)) BubbleController.show(this)
        }.onFailure { TomaLog.line("BUBBLE", "show-failed", (it.message ?: it.javaClass.simpleName).take(120)) }
        // القطرة الطائرة: نافذة صغيرة على مقاسها، ولو فشلت الدوسة شغالة عادي
        runCatching { FlyingDropletCursor.attach(this) }
            .onFailure { TomaLog.line("CURSOR", "attach-failed", (it.message ?: it.javaClass.simpleName).take(120)) }
        TomaLog.line("A11Y", "connected", "")
    }

    /** آخر حدث جاي من تطبيق تاني — أساس انتظار الهدوء وتتبع النافذة الحالية والسابقة. */
    @Volatile private var lastForeignEventAt = 0L
    @Volatile var currentPkg: String = ""
        private set
    @Volatile var previousPkg: String = ""
        private set
    @Volatile var windowSerial: Long = 0L
        private set

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        runCatching {
            val pkg = event?.packageName?.toString().orEmpty()
            // أحداث تطبيقنا نفسه (الفقاعة واللوحة) مش بتتحسب — وإلا كنا بنستنى نفسنا
            if (pkg.isNotEmpty() && pkg != packageName) {
                lastForeignEventAt = System.currentTimeMillis()
                settle.note()
                if (event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
                    if (pkg != currentPkg) {
                        if (currentPkg.isNotEmpty() &&
                            currentPkg != "com.android.systemui" &&
                            pkg != "com.android.systemui"
                        ) {
                            previousPkg = currentPkg
                        }
                        currentPkg = pkg
                        windowSerial += 1L
                    }
                }
            }
        }.onFailure { TomaLog.line("A11Y", "event-error", (it.message ?: "").take(100)) }
    }

    /** رجوع فوري لآخر تطبيق حقيقي كان مفتوح قبل الحالي. */
    fun switchToPreviousApp(): Boolean {
        val prev = previousPkg.trim()
        if (prev.isEmpty() || prev == currentPkg) return false
        return launchPackage(prev)
    }

    /** بيستنى لحد ما الشاشة تهدى باستخدام SettleTracker المبني على الأحداث. */
    suspend fun awaitQuiet(quietMs: Long, maxMs: Long) {
        val since = android.os.SystemClock.uptimeMillis()
        settle.awaitQuiet(since = since - quietMs, quietMs = quietMs, maxMs = maxMs)
    }

    /** بيستنى أول رد فعل للشاشة بعد أمر بدأ عند actedAt، ثم فترة هدوء قصيرة. */
    suspend fun awaitAfterAction(actedAt: Long, firstMs: Long = 300, quietMs: Long = 120, maxMs: Long = 1000) {
        settle.afterAction(actedAt = actedAt, firstMs = firstMs, quietMs = quietMs, maxMs = maxMs)
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        runCatching { FlyingDropletCursor.detach() }
        BubbleController.hide(this)
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        runCatching { FlyingDropletCursor.detach() }
        BubbleController.hide(this)
        instance = null
        super.onDestroy()
    }

    /** عناصر آخر قراءة (accessibility + OCR). الأرقام اللي الموديل بيشوفها بتشاور على القايمة دي. */
    fun setElements(list: List<UiElement>) {
        lastElements = list
    }

    /** سكرين شوت من الـAccessibility API (أندرويد 11+). بيستنى النتيجة بحد أقصى 1.5 ثانية. */
    fun takeScreenBitmap(): android.graphics.Bitmap? {
        if (android.os.Build.VERSION.SDK_INT < 30) return null
        // المؤشر ما يظهرش في الصورة: بنستنى الإخفاء قبل التصوير ونرجّعه بعدين
        runCatching { FlyingDropletCursor.hideForShotBlocking() }
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: android.graphics.Bitmap? = null
        runCatching {
            takeScreenshot(
                android.view.Display.DEFAULT_DISPLAY,
                mainExecutor,
                object : TakeScreenshotCallback {
                    override fun onSuccess(result: ScreenshotResult) {
                        runCatching {
                            val hb = result.hardwareBuffer
                            out = android.graphics.Bitmap.wrapHardwareBuffer(hb, result.colorSpace)
                                ?.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                            hb.close()
                        }
                        latch.countDown()
                    }

                    override fun onFailure(errorCode: Int) {
                        TomaLog.line("OCR", "screenshot-fail", "code=$errorCode")
                        latch.countDown()
                    }
                }
            )
        }.onFailure { TomaLog.line("OCR", "screenshot-error", it.message ?: "") }
        latch.await(1500, java.util.concurrent.TimeUnit.MILLISECONDS)
        runCatching { FlyingDropletCursor.restoreAfterShot() }
        return out
    }

    /**
     * بيقول إيه اللي تحت نقطة معيّنة وهل بيسكرول فعلاً — عشان الاختبار يقيس الحقيقة
     * بدل ما يقرا scrollY وهو بيشوف حاجة تانية.
     */
    fun scrollProbe(x: Float, y: Float): String {
        val root = runCatching { rootInActiveWindow }.getOrNull() ?: return "no-root"
        val first = findNodeAt(root, x.toInt(), y.toInt(), 0) ?: return "nothing-under"
        var cur: AccessibilityNodeInfo? = first
        var found: AccessibilityNodeInfo? = null
        var depth = 0
        while (depth < 8 && cur != null) {
            val n = cur
            if (n != null && runCatching { n.isScrollable }.getOrDefault(false)) {
                found = n
                break
            }
            cur = runCatching { n?.parent }.getOrNull()
            depth += 1
        }
        val n = found ?: return "not-scrollable@(${x.toInt()},${y.toInt()})"
        val cls = runCatching { n.className?.toString()?.substringAfterLast('.') }.getOrNull() ?: "?"
        val acts = runCatching { n.actionList.map { it.id } }.getOrDefault(emptyList())
        val fwd = AccessibilityNodeInfo.ACTION_SCROLL_FORWARD in acts
        val back = AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD in acts
        return "class=$cls | scroll-forward=$fwd | scroll-backward=$back"
    }

    /** باكدج اللانشر الافتراضي على الجهاز. */
    fun launcherPackage(): String {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        val r = runCatching {
            packageManager.resolveActivity(i, android.content.pm.PackageManager.MATCH_DEFAULT_ONLY)
        }.getOrNull()
        return r?.activityInfo?.packageName.orEmpty()
    }

    /** إحنا على الشاشة الرئيسية؟ ده إثبات أمر home. */
    fun isLauncherForeground(): Boolean {
        val p = currentPackage()
        if (p.isEmpty() || p == "?") return false
        val home = launcherPackage()
        return (home.isNotEmpty() && p == home) || p.contains("launcher", true)
    }

    /** بصمة سريعة للشاشة: باكدج + رقم النافذة + عدد العناصر. */
    fun screenFingerprint(): String {
        val n = runCatching { lastElements.size }.getOrDefault(0)
        return "${currentPackage()}#$windowSerial#$n"
    }

    fun windowSerialNow(): Long = windowSerial

    /** باكدج الشاشة اللي قدامنا دلوقتي — للّوج ولمعرفة النافذة بدقة. */
    fun currentPackage(): String {
        val rootPkg = runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("")
        if (rootPkg.isNotEmpty() && rootPkg != packageName) return rootPkg
        return currentPkg.ifBlank { rootPkg.ifBlank { "?" } }
    }

    /** قراءة الشاشة الحالية كقايمة عناصر. */
    fun dumpScreen(): List<UiElement> {
        return runCatching {
            val root: AccessibilityNodeInfo? = runCatching { rootInActiveWindow }.getOrNull()
            val list = ScreenDump.collect(root)
            lastElements = list
            list
        }.getOrElse {
            TomaLog.line("A11Y", "dump-failed", (it.message ?: it.javaClass.simpleName).take(120))
            lastElements
        }
    }


    /** ضغط طويل على عنصر: نفس النقطة، بس الضغطة 700ms بدل 60. */
    fun longPressElement(index: Int): Boolean {
        val el = lastElements.getOrNull(index) ?: return false
        return holdAt(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat(), 700L)
    }

    /**
     * كل جستشر بيمر من هنا: بنسجّل نتيجته (done/cancel) وبنقول للفقاعة تبطّل
     * تحديث مكان اللوحة طول ما هو في الجو. إعادة تخطيط نافذة الأوفرلاي كل 60ms
     * كانت بتلغي الجستشرات الطويلة على سامسونج.
     */
    /** عدد الجستشرات اللي اتنفّذت فعلاً — بيتستخدم للتأكد إن الدوسة حصلت مش اتقالت. */
    @Volatile var gestureCount = 0L
        private set
    @Volatile private var lastGestureTag = ""
    @Volatile private var lastGestureAt = 0L

    @Volatile private var gestureBusyUntil = 0L

    private fun dispatch(gesture: GestureDescription, tag: String): Boolean {
        // جستشر فوق جستشر = إلغاء. بنستنى اللي في الجو يخلص الأول
        val wait = gestureBusyUntil - android.os.SystemClock.uptimeMillis()
        if (wait > 0 && wait < 600) runCatching { Thread.sleep(wait + 20) }
        val started = android.os.SystemClock.uptimeMillis()
        gestureBusyUntil = started + 900
        val prevTag = lastGestureTag
        val sincePrev = if (lastGestureAt == 0L) -1L else started - lastGestureAt
        lastGestureTag = tag
        lastGestureAt = started
        gestureCount += 1
        val cb = object : GestureResultCallback() {
            override fun onCompleted(g: GestureDescription?) {
                TomaLog.line("GEST", "done", "$tag | ${android.os.SystemClock.uptimeMillis() - started}ms")
                runCatching { BubbleController.gestureEnded() }
            }

            override fun onCancelled(g: GestureDescription?) {
                TomaLog.line(
                    "GEST", "cancel",
                    "$tag | ${android.os.SystemClock.uptimeMillis() - started}ms | " +
                        "prev=$prevTag | sincePrev=${sincePrev}ms"
                )
                runCatching { BubbleController.gestureEnded() }
            }
        }
        runCatching { BubbleController.gestureStarted() }
        val sent = runCatching { dispatchGesture(gesture, cb, null) }.getOrDefault(false)
        if (!sent) runCatching { BubbleController.gestureEnded() }
        return sent
    }

    /** ضغطة ساكنة على إحداثيات — دي اللي بتتحسب long press. */
    fun holdAt(x: Float, y: Float, ms: Long): Boolean {
        // المؤشر بيطير بالتوازي — الضغطة نفسها مابتستناه
        runCatching { FlyingDropletCursor.flyTo(x, y) }
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture, "long_press|${ms}ms")
    }

    /** سوايب/دراج من نقطة لنقطة بمدة محددة. المدة الطويلة = دراج ماسك. */
    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, ms: Long): Boolean {
        val path = Path().apply {
            moveTo(x1, y1)
            lineTo(x2, y2)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, ms.coerceIn(50L, 3000L))
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture, "swipe|${ms}ms")
    }

    fun recents(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_RECENTS) }.getOrDefault(false)

    /**
     * كتابة في الخانة المختارة بس. index = -1 يعني اللي عليها المؤشر.
     * مفيش رجوع لأول خانة في الشاشة: لو العنصر مش خانة، بنرجّع خطأ.
     */
    /** نص العنصر شبه مكان كتابة (placeholder) رغم إن أندرويد مش معرّفه editable. */
    private fun looksLikeInputHint(label: String): Boolean {
        val t = label.trim().lowercase()
        if (t.isEmpty()) return false
        return listOf(
            "مراسلة", "ارسل رسالة", "أرسل رسالة", "اكتب", "رسالة", "بحث", "ابحث",
            "تعليق", "اكتب تعليق", "message", "search", "comment", "reply", "رد"
        ).any { t.contains(it) }
    }

    fun typeInto(index: Int, text: String): Boolean = typeIntoVerified(index, text).ok

    /**
     * كتابة بإثبات — الترتيب: تركيز الخانة → كيبورد تومة (InputConnection) →
     * ACTION_SET_TEXT → لصق. بعد كل خطوة بنقرا الخانة، والنتيجة مصنّفة مش boolean.
     * السبب: ACTION_SET_TEXT بيرجّع true وهو مش كاتب حرف في خانات WebView وCompose.
     */
    fun typeIntoVerified(index: Int, text: String): TypeResult {
        val started = System.currentTimeMillis()
        var target = resolveField(index)
        // خانة حقيقية بس أندرويد مش معرّفها editable (زي «مراسلة...» في Honista):
        // بندوس عليها تركيز الأول وبعدين نكتب — مش نرفض
        if (target == null && index >= 0) {
            val el = lastElements.getOrNull(index)
            val label = el?.let { "${it.text} ${it.desc} ${it.hint}" }.orEmpty()
            if (el != null && looksLikeInputHint(label)) {
                TomaLog.line("TYPE", "focus-first", "index=$index | ${label.trim().take(24)}")
                tapAt(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())
                Thread.sleep(320)
                target = resolveField(-1)
            }
        }
        if (target == null) {
            TomaLog.line("TYPE", "no-field", "index=$index | ${System.currentTimeMillis() - started}ms")
            return TypeResult(TypeOutcome.Rejected, "no-field")
        }

        // smart cast: target اتحقّق فوق، وبنمسكه في val عشان نستخدمه جوه lambdas
        val field: AccessibilityNodeInfo = target

        // ١) كيبورد تومة: الأول لأنه الوحيد اللي بيشتغل في WebView وCompose.
        // الخانة لازم تكون ماسكة التركيز — الـInputConnection بيكتب في اللي ماسك التركيز بس.
        // لو الكيبورد مش متفعّل، مش بنعمل دوسة زيادة: ACTION_SET_TEXT على طول.
        val imeAvailable = TomaIme.isEnabled(this)
        if (imeAvailable) focusForTyping(field)

        // ٢) الكتابة بالكيبورد
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (imeAvailable && focused != null && sameBounds(field, focused)) {
            val r = TomaIme.typeVerified(text)
            TomaLog.line("TYPE", "ime", "index=$index | ${r.word} | ${r.how} | ${r.got.take(16)}")
            if (r.outcome == TypeOutcome.Verified) {
                TomaLog.line("TYPE", "result", "index=$index | ${r.word} | ${r.how} | ${System.currentTimeMillis() - started}ms")
                return r
            }
            if (r.outcome == TypeOutcome.InputSessionChanged) {
                TomaLog.line("TYPE", "result", "index=$index | ${r.word} | ${System.currentTimeMillis() - started}ms")
                return r
            }
            // الكيبورد مش بيورّي نص نقراه → نقرا الشجرة نفسها
            val seen = readFocusedText()
            if (seen.contains(text)) {
                TomaLog.line("TYPE", "result", "index=$index | verified | ime+node | ${System.currentTimeMillis() - started}ms")
                return TypeResult(TypeOutcome.Verified, "ime+node")
            }
            if (r.outcome == TypeOutcome.AcceptedUnverified && seen.isNotBlank()) {
                TomaLog.line("TYPE", "result", "index=$index | accepted-unverified | ime+node-nomatch | ${System.currentTimeMillis() - started}ms")
                return TypeResult(TypeOutcome.AcceptedUnverified, "ime+node-nomatch", seen.take(40))
            }
        }

        // ٣) ACTION_SET_TEXT، وبعدها قراءة
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        val set = runCatching {
            field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        }.getOrDefault(false)
        Thread.sleep(120)
        var readback = readFocusedText().ifBlank { nodeTextAt(index) }
        TomaLog.line("TYPE", "set-text", "index=$index | ok=$set | readback=${readback.take(20)}")
        if (readback.contains(text)) {
            TomaLog.line("TYPE", "result", "index=$index | verified | set-text | ${System.currentTimeMillis() - started}ms")
            return TypeResult(TypeOutcome.Verified, "set-text")
        }

        // ٤) لصق من الحافظة
        val pasted = runCatching {
            field.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            val cm = getSystemService(android.content.ClipboardManager::class.java)
            cm?.setPrimaryClip(android.content.ClipData.newPlainText("toma", text))
            field.performAction(AccessibilityNodeInfo.ACTION_PASTE)
        }.getOrDefault(false)
        Thread.sleep(150)
        readback = readFocusedText().ifBlank { nodeTextAt(index) }
        TomaLog.line("TYPE", "paste", "index=$index | ok=$pasted | readback=${readback.take(20)}")
        if (readback.contains(text)) {
            TomaLog.line("TYPE", "result", "index=$index | verified | paste | ${System.currentTimeMillis() - started}ms")
            return TypeResult(TypeOutcome.Verified, "paste")
        }

        val out = if (set || pasted) TypeResult(TypeOutcome.AcceptedUnverified, "unreadable", readback.take(40))
        else TypeResult(TypeOutcome.Rejected, "no-write")
        TomaLog.line("TYPE", "result", "index=$index | ${out.word} | ${System.currentTimeMillis() - started}ms")
        return out
    }

    /** الخانة ماسكة التركيز؟ لو لأ: تركيز مباشر، وبعده دوسة في نصها. */
    private fun focusForTyping(target: AccessibilityNodeInfo) {
        if (runCatching { target.isFocused }.getOrDefault(false)) return
        runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        Thread.sleep(120)
        if (runCatching { target.isFocused }.getOrDefault(false)) return
        val b = android.graphics.Rect()
        if (runCatching { target.getBoundsInScreen(b) }.isSuccess && b.width() > 0 && b.height() > 0) {
            tapAt(b.centerX().toFloat(), b.centerY().toFloat())
            Thread.sleep(300)
        }
    }

    private fun sameBounds(a: AccessibilityNodeInfo, b: AccessibilityNodeInfo): Boolean {
        val ra = android.graphics.Rect()
        val rb = android.graphics.Rect()
        if (!runCatching { a.getBoundsInScreen(ra) }.isSuccess) return false
        if (!runCatching { b.getBoundsInScreen(rb) }.isSuccess) return false
        return ra == rb
    }

    /** نص الخانة اللي ماسكة التركيز من الشجرة. WebView بيرجّع فاضي — ده «مش قادرين نقرا»، مش فشل. */
    private fun readFocusedText(): String = runCatching {
        findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.text?.toString().orEmpty()
    }.getOrDefault("")

    /** نص العنصر رقم index من قراءة جديدة للشجرة. */
    private fun nodeTextAt(index: Int): String = runCatching {
        val el = lastElements.getOrNull(index) ?: return ""
        val root = rootInActiveWindow ?: return ""
        val node = findNodeAt(root, el.bounds.centerX(), el.bounds.centerY(), 0) ?: return ""
        node.text?.toString().orEmpty().ifBlank { findFirstEditable(node, 0)?.text?.toString().orEmpty() }
    }.getOrDefault("")

    /**
     * تفريغ خانة الكتابة. أول حاجة ACTION_SET_TEXT فاضي — خطوة واحدة ومابتغلطش.
     * لو الخانة مش بتدعمها: نحدد الكل ونمسح، وبعدها fallback: ضغط متكرر على المسح.
     */
    fun clearText(index: Int = -1): Boolean {
        val target = resolveField(index) ?: run {
            TomaLog.line("CLEAR", "no-field", "index=$index")
            return false
        }
        val args = android.os.Bundle().apply {
            putCharSequence(
                AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, ""
            )
        }
        if (runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args) }.getOrDefault(false)) {
            TomaLog.line("CLEAR", "set-text", "ok=true | index=$index")
            return true
        }
        // تحديد الكل بعدين مسح
        runCatching { target.performAction(AccessibilityNodeInfo.ACTION_FOCUS) }
        val len = runCatching { target.text?.length ?: 0 }.getOrDefault(0)
        val selArgs = android.os.Bundle().apply {
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
            putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, len)
        }
        val selected = runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, selArgs)
        }.getOrDefault(false)
        val cut = runCatching {
            target.performAction(AccessibilityNodeInfo.ACTION_CUT)
        }.getOrDefault(false)
        TomaLog.line("CLEAR", "select-cut", "selected=$selected | cut=$cut | len=$len")
        if (selected && cut) return true
        // آخر حل: مسح حرف حرف من الشجرة
        var guard = 0
        var cleared = false
        while (guard < 200) {
            guard += 1
            val cur = runCatching { target.text?.toString().orEmpty() }.getOrDefault("")
            if (cur.isEmpty()) { cleared = true; break }
            val delArgs = android.os.Bundle().apply {
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, cur.length - 1)
                putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, cur.length)
            }
            runCatching { target.performAction(AccessibilityNodeInfo.ACTION_SET_SELECTION, delArgs) }
            if (!runCatching { target.performAction(AccessibilityNodeInfo.ACTION_CUT) }.getOrDefault(false)) break
        }
        TomaLog.line("CLEAR", "loop", "cleared=$cleared | tries=$guard")
        return cleared
    }

    /**
     * كشف الخانة زي 0.18.0 بالظبط: العنصر المطلوب لو editable، وإلا اللي عليه المؤشر،
     * وإلا أول خانة في الشجرة. الرفض بس لما الشاشة مفيهاش أي خانة.
     */
    private fun resolveField(index: Int): AccessibilityNodeInfo? {
        val root = runCatching { rootInActiveWindow }.getOrNull()
        // رقم عنصر محدد: يا هي خانة، يا فيها خانة جواها، يا بلاش.
        // الرجوع لأول خانة في الشجرة هنا كان بيكتب في المكان الغلط.
        if (index >= 0) {
            val el = lastElements.getOrNull(index) ?: return null
            if (root == null) return null
            val byBounds = findNodeAt(root, el.bounds.centerX(), el.bounds.centerY(), 0) ?: return null
            if (byBounds.isEditable) return byBounds
            val inside = findFirstEditable(byBounds, 0)
            if (inside == null) {
                TomaLog.line("TYPE", "refuse-not-field", "index=$index | ${el.label.take(24)}")
            }
            return inside
        }
        // من غير رقم: الخانة اللي عليها المؤشر، وبعدها أول خانة في الشاشة
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null && focused.isEditable) return focused
        return if (root != null) findFirstEditable(root, 0) else null
    }

    /** ضغط في نص العنصر رقم index من آخر قراءة. بيرجّع false لو مش موجود. */
    fun tapElement(index: Int): Boolean {
        val el = lastElements.getOrNull(index) ?: return false
        val cx = el.bounds.centerX().toFloat()
        val cy = el.bounds.centerY().toFloat()
        return tapAt(cx, cy)
    }

    fun tapAt(x: Float, y: Float): Boolean {
        // الدوسة بتحصل في نفس اللحظة: flyTo بترمي الشغل على الـmain وترجع،
        // والحركة لو اتأخرت أو النافذة مش موجودة، الدوسة بتحصل برضه
        runCatching { FlyingDropletCursor.flyTo(x, y) }
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture, "tap")
    }

    /** سكرول: "down" ينزل في الصفحة، "up" يطلع. */
    fun scroll(direction: String): Boolean {
        val dm = resources.displayMetrics
        val cx = dm.widthPixels / 2f
        val fromY: Float
        val toY: Float
        if (direction.equals("up", true)) {
            fromY = dm.heightPixels * 0.35f
            toY = dm.heightPixels * 0.75f
        } else {
            fromY = dm.heightPixels * 0.75f
            toY = dm.heightPixels * 0.30f
        }
        val path = Path().apply {
            moveTo(cx, fromY)
            lineTo(cx, toY)
        }
        val stroke = GestureDescription.StrokeDescription(path, 0, 300)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return dispatch(gesture, "scroll|$direction")
    }


    /**
     * كتابة نص في خانة: ACTION_SET_TEXT الأول، ولو الخانة رفضت → تركيز + حافظة + لصق.
     * index = -1 يعني الخانة اللي عليها المؤشر.
     */
    fun setText(index: Int, text: String): Boolean = typeInto(index, text)

    /** زرار الإرسال/البحث في الكيبورد. بيرجّع false لو مفيش خانة بتقبله. */
    /**
     * زرار الإرسال/البحث الظاهر على الشاشة قبل Enter. الاعتماد على سلوك Enter
     * في كل تطبيق هش؛ لو فيه زرار واضح بندوسه، وEnter يبقى fallback.
     */
    fun pressSendOrSearch(): Boolean {
        val labels = listOf(
            "ارسال", "إرسال", "ارسل", "send", "بحث", "ابحث", "search", "go",
            "ارسال الرسالة", "إرسال الرسالة", "ابحث في", "تعليق"
        )
        val els = runCatching { dumpScreen() }.getOrDefault(emptyList())
        val hit = els.firstOrNull { e ->
            if (!e.clickable) return@firstOrNull false
            val l = "${e.text} ${e.desc} ${e.hint}".trim().lowercase()
            l.isNotBlank() && labels.any { l == it || l.startsWith(it) || l.contains(it) }
        }
        if (hit != null && tapAt(hit.bounds.centerX().toFloat(), hit.bounds.centerY().toFloat())) {
            TomaLog.line("ACT", "send-button", "index=${hit.index} | ${hit.label.take(20)}")
            return true
        }
        // زرار الإرسال في Honista ملوش نص: بناخده بموضعه الوظيفي —
        // أقصى يمين قابل للدوس في آخر الشاشة (صف الكتابة)
        val dm = resources.displayMetrics
        val bottom = els.filter { e ->
            e.clickable && e.bounds.centerY() > dm.heightPixels * 0.7f &&
                e.bounds.width() < dm.widthPixels * 0.4f
        }.maxByOrNull { it.bounds.centerX() }
        if (bottom != null && tapAt(bottom.bounds.centerX().toFloat(), bottom.bounds.centerY().toFloat())) {
            TomaLog.line("ACT", "send-button", "pos-right | index=${bottom.index} | ${bottom.cls.substringAfterLast('.')}")
            return true
        }
        TomaLog.line("ACT", "send-button", "مفيش زرار — Enter")
        return imeEnter()
    }

    /**
     * إرسال بإثبات: بنبعت، وبعدين نقرا الشاشة.
     * الخانة لسه فيها النص → مابعتش، نجرب طريق تاني مرة واحدة.
     * الخانة فضيت والنص بقى في القايمة → اتبعت.
     * غير كده → فشل. الدوسة اللي رجعت ok مش دليل.
     */
    fun sendAndProve(text: String, firstRouteWasButton: Boolean): String? {
        val want = text.trim()
        if (want.isEmpty()) return null
        pressSendOrSearch()
        Thread.sleep(650)
        if (composerStillHas(want)) {
            TomaLog.line("SEND", "retry", "النص لسه في الخانة — طريق تاني")
            if (firstRouteWasButton) imeEnter() else tapSendByPosition()
            Thread.sleep(700)
            if (composerStillHas(want)) {
                TomaLog.line("SEND", "failed", "النص لسه في الخانة بعد محاولتين")
                return "الرسالة مابعتتش — النص لسه في خانة الكتابة"
            }
        }
        val inList = runCatching { dumpScreen() }.getOrDefault(emptyList())
            .any { e -> e.text.contains(want, ignoreCase = true) && !e.editable }
        if (inList) {
            TomaLog.line("SEND", "proved", "الخانة فضيت والنص في القايمة")
            return null
        }
        TomaLog.line("SEND", "unproven", "الخانة فضيت بس النص مش في القايمة")
        return "مش متأكد إن الرسالة اتبعتت — مش شايفها في المحادثة"
    }

    /** الخانة لسه فيها النص؟ */
    private fun composerStillHas(text: String): Boolean {
        val els = runCatching { dumpScreen() }.getOrDefault(emptyList())
        val fields = els.filter { it.editable || looksLikeInputHint("${it.text} ${it.hint}") }
        return fields.any { it.text.contains(text, ignoreCase = true) }
    }

    private fun tapSendByPosition(): Boolean {
        val els = runCatching { dumpScreen() }.getOrDefault(emptyList())
        val dm = resources.displayMetrics
        val bottom = els.filter { e ->
            e.clickable && e.bounds.centerY() > dm.heightPixels * 0.7f && e.bounds.width() < dm.widthPixels * 0.4f
        }.maxByOrNull { it.bounds.centerX() } ?: return false
        return tapAt(bottom.bounds.centerX().toFloat(), bottom.bounds.centerY().toFloat())
    }

    fun imeEnter(): Boolean {
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        val imeAction = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        val onFocused = runCatching {
            focused?.performAction(imeAction) ?: false
        }.getOrDefault(false)
        if (onFocused) {
            TomaLog.line("TYPE", "ime-enter", "focused=true")
            return true
        }
        val root = runCatching { rootInActiveWindow }.getOrNull()
        val node = root?.let { findImeNode(it, 0) }
        val ok = runCatching {
            node?.performAction(imeAction) ?: false
        }.getOrDefault(false)
        TomaLog.line("TYPE", "ime-enter", "focused=false | tree=$ok")
        return ok
    }

    private fun findImeNode(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? {
        if (depth > 30) return null
        val imeId = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
        val supports = node.actionList.any { it.id == imeId }
        if (supports) return node
        for (i in 0 until node.childCount) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            findImeNode(child, depth + 1)?.let { return it }
        }
        return null
    }

    /** بيدوّر على خانة كتابة: بالرقم من آخر قايمة، وإلا اللي عليها المؤشر. */
    private fun findEditable(index: Int): AccessibilityNodeInfo? {
        val el = if (index >= 0) lastElements.getOrNull(index) else null
        val root = runCatching { rootInActiveWindow }.getOrNull()
        if (el != null && root != null) {
            val byBounds = findNodeAt(root, el.bounds.centerX(), el.bounds.centerY(), 0)
            if (byBounds != null && byBounds.isEditable) return byBounds
        }
        val focused = runCatching { findFocus(AccessibilityNodeInfo.FOCUS_INPUT) }.getOrNull()
        if (focused != null && focused.isEditable) return focused
        return if (root != null) findFirstEditable(root, 0) else null
    }

    /**
     * بحث في الشجرة بميزانية: كل getChild نداء عبر العمليات، وشجرة واتساب ممكن
     * تكون آلاف العقد. من غير سقف، الكتابة كانت بتقعد ثواني من غير أي سطر في اللوج.
     */
    private fun findNodeAt(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int): AccessibilityNodeInfo? {
        val budget = intArrayOf(1500)
        return walkTo(node, x, y, depth, budget)
    }

    private fun walkTo(node: AccessibilityNodeInfo, x: Int, y: Int, depth: Int, budget: IntArray): AccessibilityNodeInfo? {
        if (depth > 30 || budget[0] <= 0) return null
        budget[0] -= 1
        val r = android.graphics.Rect()
        if (runCatching { node.getBoundsInScreen(r) }.isFailure) return null
        if (!r.contains(x, y)) return null
        val n = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until n) {
            if (budget[0] <= 0) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            walkTo(child, x, y, depth + 1, budget)?.let { return it }
        }
        return node
    }

    private fun findFirstEditable(node: AccessibilityNodeInfo, depth: Int): AccessibilityNodeInfo? =
        firstEditable(node, depth, intArrayOf(1500))

    private fun firstEditable(node: AccessibilityNodeInfo, depth: Int, budget: IntArray): AccessibilityNodeInfo? {
        if (depth > 30 || budget[0] <= 0) return null
        budget[0] -= 1
        if (runCatching { node.isEditable }.getOrDefault(false)) return node
        val n = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until n) {
            if (budget[0] <= 0) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            firstEditable(child, depth + 1, budget)?.let { return it }
        }
        return null
    }

    fun goBack(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    fun goHome(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)

    /** فتح باكدج اختاره الموديل. مفيش مطابقة أسماء هنا — الباكدج هو اللي بيوصل. */
    fun launchPackage(pkg: String): Boolean {
        val clean = pkg.trim()
        if (clean.isEmpty()) return false
        // الموديل بيبعت الباكدج بحروف صغيرة/ناقصة: بنطابقه على المثبّت، وبعدين على اسم التطبيق.
        // فرق حرف واحد ماينفعش يكون الفرق بين إنه يشتغل وإنه يعتذر.
        // فشل أول: نمسح الفهرس مرة ونعيد المحاولة قبل ما نقول «مش متثبت»
        var real = resolvePackage(clean)
        if (real == null) {
            runCatching { com.tamer.toma.data.AppIndex.rescanNow(packageManager) }
            real = resolvePackage(clean)
        }
        val resolved = real ?: clean
        if (resolved != clean) TomaLog.line("ACT", "pkg-resolve", "$clean → $resolved")
        val li = runCatching { packageManager.getLaunchIntentForPackage(resolved) }.getOrNull()
        if (li != null) {
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return runCatching { startActivity(li); true }.getOrDefault(false)
        }
        val main = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(resolved)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { startActivity(main); true }.getOrDefault(false)
    }

    /**
     * بنطابق اللي الموديل رجّعه على فهرس التطبيقات قبل ما نفتح.
     * الفهرس هو الحقيقة، وإملاء الموديل لأ: باكدج بحرف صغير أو ناقص كان بيوقف الفتح
     * والتطبيق قدامه على الشاشة.
     */
    private fun resolvePackage(raw: String): String? {
        // باكدجات العيّنة (com.example.*) مش تطبيقات حقيقية — الموديل بياخد اسم من الوصف
        // وممنوع يفتح حاجة بسببها
        val apps = installedApps().filterNot {
            it.first.startsWith("com.example", true) || it.first.contains("example", true)
        }
        if (apps.isEmpty()) {
            TomaLog.line("APPS", "resolve", "from=$raw | الفهرس فاضي — مش هقدر أطابق")
            return null
        }
        TomaLog.line("APPS", "resolve-try", "from=$raw | index=${apps.size}")
        val lower = raw.lowercase()
        val norm = normalize(raw)

        fun hit(pkg: String, how: String): String {
            TomaLog.line("APPS", "resolved", "from=$raw | to=$pkg | how=$how")
            return pkg
        }

        // ١) زي ما هو
        apps.firstOrNull { it.first == raw }?.let { return hit(it.first, "exact") }
        // ٢) حروف صغيرة
        apps.firstOrNull { it.first.lowercase() == lower }?.let { return hit(it.first, "case") }
        // ٣) من غير نقط وشرطات
        apps.firstOrNull { normalize(it.first) == norm }?.let { return hit(it.first, "norm") }
        // ٤) اسم التطبيق (عربي أو إنجليزي) — الموديل ممكن يرجّع اسم بدل باكدج
        val byLabel = apps.firstOrNull { normalize(it.second) == norm }
            ?: apps.firstOrNull { it.second.isNotBlank() && norm.length >= 3 && normalize(it.second).startsWith(norm) }
        byLabel?.let { return hit(it.first, "label") }
        // ٥) جزء من الباكدج أو من الاسم: الموديل بيخمّن «net.instapay.eg» والتطبيق اسمه غير كده
        val segs = raw.split('.', '/', ' ', '_').filter { it.length >= 4 }
            .map { normalize(it) }
            .filter { it.length >= 4 && it !in setOf("com", "android", "net", "org", "app", "mobile") }
        for (seg in segs) {
            val hitBySeg = apps.firstOrNull { normalize(it.first).contains(seg) }
                ?: apps.firstOrNull { normalize(it.second).contains(seg) }
            if (hitBySeg != null) return hit(hitBySeg.first, "segment:$seg")
        }
        // ٦) الأقرب: باكدج ناقص أو زيادة حرفين
        val near = apps
            .map { it to edit(normalize(it.first), norm) }
            .filter { (_, d) -> d in 1..3 && norm.length >= 8 }
            .minByOrNull { (_, d) -> d }
        near?.let { return hit(it.first.first, "near${it.second}") }
        return null
    }

    /** فهرس التطبيقات زي ما هو، ولو فاضي بنمسحه على طول. */
    private fun installedApps(): List<Pair<String, String>> {
        val idx = runCatching { com.tamer.toma.data.AppIndex.cached(this) }.getOrDefault(emptyList())
        val list = if (idx.isNotEmpty()) idx
        else runCatching { com.tamer.toma.data.AppIndex.all(packageManager) }.getOrDefault(emptyList())
        if (list.isNotEmpty()) return list.map { it.pkg to it.label }
        // آخر أمان: أسماء الباكدجات من غير أسماء
        return runCatching {
            packageManager.queryIntentActivities(
                Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
            ).map { it.activityInfo.packageName to "" }.distinct()
        }.getOrDefault(emptyList())
    }

    private fun normalize(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), "")

    private fun edit(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        for (i in 1..a.length) {
            val cur = IntArray(b.length + 1)
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(prev[j] + 1, cur[j - 1] + 1, prev[j - 1] + cost)
            }
            prev = cur
        }
        return prev[b.length]
    }
}
