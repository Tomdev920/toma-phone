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
    val editable: Boolean,
    val hint: String = "",
    val id: String = ""
) {
    /** الاسم: النص، وإلا الوصف، وإلا الـhint، وإلا اسم عام حسب نوع العنصر. */
    val label: String
        get() = text.ifBlank { desc }.ifBlank { hint }.ifBlank { id }
            .ifBlank { if (editable) "خانة كتابة" else if (clickable) "زرار" else cls.substringAfterLast('.') }

    /** سطر مضغوط للموديل لتقليل التوكنز وتسريع الرد: رقم | نص | حدود | أعلام. */
    fun compact(): String {
        val flags = buildList {
            if (editable) add("كتابة")
            if (clickable) add("ضغط")
            if (scrollable) add("سكرول")
        }.joinToString(",")
        val shortName = label.take(64)
        // الرقم أول حاجة في السطر، ومفيش إحداثيات في القايمة اللي الموديل بيشوفها
        return if (flags.isEmpty()) "#$index $shortName" else "#$index $shortName [$flags]"
    }
}

object ScreenDump {
    private const val MAX_ELEMENTS = 70
    private const val MAX_SCAN = 250
    private const val MAX_DEPTH = 40

    /** يمشي على الشجرة بالعرض ويرجّع العناصر المفيدة بس (اللي ليها نص أو وصف). */
    fun collect(root: AccessibilityNodeInfo?): List<UiElement> {
        if (root == null) return emptyList()
        val out = ArrayList<UiElement>()
        val queue = ArrayDeque<Pair<AccessibilityNodeInfo, Int>>()
        queue.add(root to 0)
        val rect = Rect()
        while (queue.isNotEmpty() && out.size < MAX_SCAN) {
            val (node, depth) = queue.removeFirst()
            if (depth > MAX_DEPTH) continue
            // العقدة ممكن تموت في نص القراءة (الشاشة اتغيرت) — بنلمّ أي استثناء وبنكمّل
            val text = runCatching { node.text?.toString()?.trim().orEmpty() }.getOrDefault("")
            val desc = runCatching { node.contentDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
            val clickable = runCatching { node.isClickable }.getOrDefault(false)
            val scrollable = runCatching { node.isScrollable }.getOrDefault(false)
            val editable = runCatching { node.isEditable }.getOrDefault(false)
            val hint = runCatching { node.hintText?.toString()?.trim().orEmpty() }.getOrDefault("")
            val viewId = runCatching {
                node.viewIdResourceName.orEmpty().substringAfterLast('/').replace('_', ' ').trim()
            }.getOrDefault("")
            val visible = runCatching { node.isVisibleToUser }.getOrDefault(false)
            // خانة فاضية مفيهاش نص ولا وصف — الـhint هو اللي بيعرّفها،
            // والأزرار اللي عليها أيقونة بس مفيهاش نص خالص. الحالتين كانوا بيتشالوا من القايمة.
            if (visible && (text.isNotEmpty() || desc.isNotEmpty() || editable || clickable)) {
                val ok = runCatching { node.getBoundsInScreen(rect) }.isSuccess
                if (ok && rect.width() > 0 && rect.height() > 0) {
                    out.add(
                        UiElement(
                            index = out.size,
                            text = text,
                            desc = desc,
                            cls = node.className?.toString().orEmpty(),
                            bounds = Rect(rect),
                            clickable = clickable,
                            scrollable = scrollable,
                            editable = editable,
                            hint = hint,
                            id = viewId
                        )
                    )
                }
            }
            val childCount = runCatching { node.childCount }.getOrDefault(0)
            for (i in 0 until childCount) {
                val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
                queue.add(child to depth + 1)
            }
        }
        // تقليم: الأهم الأول (خانة كتابة، وبعدها اللي بيتداس، وبعدها نص)،
        // من غير ما نشيل أي خانة أو زرار حتى لو مفيهوش نص. والترقيم بيتحسب من جديد.
        val pruned = out.distinctBy { "${it.label}|${it.bounds.left},${it.bounds.top}" }
            .sortedWith(compareBy<UiElement>({ if (it.editable) 0 else if (it.clickable) 1 else 2 }, { it.bounds.top }))
            .take(MAX_ELEMENTS)
            .mapIndexed { i, e -> e.copy(index = i) }
        return pruned
    }

    fun render(elements: List<UiElement>): String =
        if (elements.isEmpty()) "(الشاشة فاضية — مفيش عناصر بنص)"
        else elements.joinToString("\n") { it.compact() }
}
