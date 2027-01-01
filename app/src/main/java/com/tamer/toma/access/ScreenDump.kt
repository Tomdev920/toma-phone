package com.tamer.toma.access

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * عنصر واحد على الشاشة زي ما الموديل بيشوفه.
 * مفيش أي تفسير من عندنا — النص والوصف والحدود بس، والموديل هو اللي يختار.
 */
data class UiElement(
    val index: Int,
    val text: String,
    val desc: String,
    val cls: String,
    val bounds: Rect,
    val clickable: Boolean,
    val scrollable: Boolean,
    val editable: Boolean
) {
    val label: String get() = text.ifBlank { desc }.ifBlank { cls.substringAfterLast('.') }

    /** سطر مضغوط للموديل: رقم | نص | كلاس | حدود | أعلام. */
    fun compact(): String {
        val flags = buildList {
            if (clickable) add("قابل للضغط")
            if (scrollable) add("قابل للسكرول")
            if (editable) add("خانة كتابة")
        }.joinToString("،")
        val b = "[${bounds.left},${bounds.top}][${bounds.right},${bounds.bottom}]"
        return "$index | ${label.take(80)} | ${cls.substringAfterLast('.')} | $b | $flags"
    }
}

object ScreenDump {
    private const val MAX_ELEMENTS = 120
    private const val MAX_DEPTH = 40

    /** يمشي على الشجرة بالعرض ويرجّع العناصر المفيدة بس (اللي ليها نص أو وصف). */
    fun collect(root: AccessibilityNodeInfo?): List<UiElement> {
        if (root == null) return emptyList()
        val out = ArrayList<UiElement>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val rect = Rect()
        while (queue.isNotEmpty() && out.size < MAX_ELEMENTS) {
            val (node, depth) = queue.removeFirst()
            if (depth > MAX_DEPTH) continue
            val text = node.text?.toString()?.trim().orEmpty()
            val desc = node.contentDescription?.toString()?.trim().orEmpty()
            val clickable = node.isClickable
            val scrollable = node.isScrollable
            val editable = node.isEditable
            val visible = node.isVisibleToUser
            if (visible && (text.isNotEmpty() || desc.isNotEmpty())) {
                node.getBoundsInScreen(rect)
                if (rect.width() > 0 && rect.height() > 0) {
                    out.add(
                        UiElement(
                            index = out.size,
                            text = text,
                            desc = desc,
                            cls = node.className?.toString().orEmpty(),
                            bounds = Rect(rect),
                            clickable = clickable,
                            scrollable = scrollable,
                            editable = editable
                        )
                    )
                }
            }
            for (i in 0 until node.childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child to depth + 1)
            }
        }
        return out
    }

    fun render(elements: List<UiElement>): String =
        if (elements.isEmpty()) "(الشاشة فاضية — مفيش عناصر بنص)"
        else elements.joinToString("\n") { it.compact() }
}
