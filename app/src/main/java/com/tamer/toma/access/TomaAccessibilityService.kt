package com.tamer.toma.access

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Intent
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.tamer.toma.data.Prefs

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

    /** فتح تطبيق بالاسم الظاهر على الجهاز (عربي أو إنجليزي، جزئي كفاية). */
    fun openApp(name: String): Boolean {
        val wanted = name.trim().lowercase()
        if (wanted.isEmpty()) return false
        val pm = packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(intent, 0)
        val match = apps.firstOrNull { r ->
            val label = r.loadLabel(pm).toString().lowercase()
            label == wanted || label.contains(wanted) || wanted.contains(label)
        } ?: apps.firstOrNull { r ->
            r.activityInfo.packageName.lowercase().contains(wanted)
        } ?: return false
        val launch = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_LAUNCHER)
            setClassName(match.activityInfo.packageName, match.activityInfo.name)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        }
        return runCatching {
            startActivity(launch)
            true
        }.getOrDefault(false)
    }
}
