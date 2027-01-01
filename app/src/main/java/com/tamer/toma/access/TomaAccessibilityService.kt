package com.tamer.toma.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.tamer.toma.data.Prefs
import com.tamer.toma.data.TomaLog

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

    private var lastElements: List<UiElement> = emptyList()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        if (Prefs.bubbleOn(this)) BubbleController.show(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // مش محتاجين نتتبع الأحداث — بنقرا الشاشة وقت الطلب.
    }

    override fun onInterrupt() = Unit

    override fun onUnbind(intent: Intent?): Boolean {
        BubbleController.hide(this)
        instance = null
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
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
        return out
    }

    /** باكدج الشاشة اللي قدامنا دلوقتي — للّوج. */
    fun currentPackage(): String =
        runCatching { rootInActiveWindow?.packageName?.toString().orEmpty() }.getOrDefault("?")

    /** قراءة الشاشة الحالية كقايمة عناصر. */
    fun dumpScreen(): List<UiElement> {
        val root: AccessibilityNodeInfo? = runCatching { rootInActiveWindow }.getOrNull()
        val list = ScreenDump.collect(root)
        lastElements = list
        return list
    }

    /** ضغط في نص العنصر رقم index من آخر قراءة. بيرجّع false لو مش موجود. */
    fun tapElement(index: Int): Boolean {
        val el = lastElements.getOrNull(index) ?: return false
        val cx = el.bounds.centerX().toFloat()
        val cy = el.bounds.centerY().toFloat()
        return tapAt(cx, cy)
    }

    fun tapAt(x: Float, y: Float): Boolean {
        val path = Path().apply { moveTo(x, y) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 60)
        val gesture = GestureDescription.Builder().addStroke(stroke).build()
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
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
        return runCatching { dispatchGesture(gesture, null, null) }.getOrDefault(false)
    }

    fun goBack(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_BACK) }.getOrDefault(false)

    fun goHome(): Boolean =
        runCatching { performGlobalAction(GLOBAL_ACTION_HOME) }.getOrDefault(false)

    /** فتح باكدج اختاره الموديل. مفيش مطابقة أسماء هنا — الباكدج هو اللي بيوصل. */
    fun launchPackage(pkg: String): Boolean {
        val clean = pkg.trim()
        if (clean.isEmpty()) return false
        val li = runCatching { packageManager.getLaunchIntentForPackage(clean) }.getOrNull()
        if (li != null) {
            li.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            return runCatching { startActivity(li); true }.getOrDefault(false)
        }
        val main = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setPackage(clean)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { startActivity(main); true }.getOrDefault(false)
    }
}
