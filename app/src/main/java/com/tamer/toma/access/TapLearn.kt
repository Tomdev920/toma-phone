package com.tamer.toma.access

import android.content.Context
import android.os.SystemClock
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.delay

/**
 * الدوس على الاسم مش على الصورة.
 *
 * في أي قايمة، الصورة (الأفاتار) غالبًا هي العنصر اللي شكله «قابل للدوس»، لكنها بتودّي
 * لمكان تاني: بروفايل بدل محادثة. القاعدة هنا:
 *  ١) مانضغطش على صورة لو فيه نص بنفس الاسم.
 *  ٢) بعد الدوس بنتأكد إننا وصلنا للمكان المتوقع (خانة كتابة/الاسم في العنوان)؛
 *     لو لأ، بنرجع وندوس على الاسم — محاولة واحدة بس، وبعدها نقول الحقيقة.
 *  ٣) اللي بينجح بيتحفظ لكل تطبيق وشكل شاشة، فالمرة الجاية أول محاولة تبقى صح.
 * مفيش تعليم يدوي: التعلّم من محاولة فاشلة.
 */
object TapLearn {

    private const val FILE = "tap_memory"

    data class Pick(val index: Int, val kind: String, val label: String)

    private fun prefs(ctx: Context) = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    /** شكل الشاشة: قايمة (فيها نصوص كتير) ولا شاشة عادية. */
    private fun shape(elements: List<UiElement>): String =
        if (elements.count { it.text.isNotBlank() } >= 5) "list" else "screen"

    private fun key(pkg: String, elements: List<UiElement>) = "$pkg|${shape(elements)}"

    private fun learned(ctx: Context, pkg: String, elements: List<UiElement>): String? =
        prefs(ctx).getString(key(pkg, elements), null)

    private fun remember(ctx: Context, pkg: String, elements: List<UiElement>, kind: String, ok: Boolean) {
        if (!ok) return
        prefs(ctx).edit().putString(key(pkg, elements), kind).apply()
        TomaLog.line("LEARN", "tap-choice", "pkg=$pkg | kind=$kind | ok=true | saved")
    }

    private fun norm(s: String): String = s.trim().lowercase()
        .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي')

    private fun labelOf(e: UiElement): String =
        listOf(e.text, e.desc, e.hint, e.label).firstOrNull { it.isNotBlank() }.orEmpty()

    /** صورة/أفاتار: العنصر من نوع صورة، أو مفيش فيه نص خالص. */
    private fun isImage(e: UiElement): Boolean {
        val c = e.cls.lowercase()
        val image = c.contains("image") || c.contains("avatar") || c.contains("photo") || c.contains("thumb")
        val noText = e.text.isBlank() && e.desc.isBlank()
        return image || (noText && e.clickable)
    }

    /** نص الاسم: عنصر فيه نص مطابق للي إحنا بندور عليه. */
    private fun nameCandidates(elements: List<UiElement>, label: String): List<UiElement> {
        val want = norm(label)
        if (want.isBlank()) return emptyList()
        val tokens = want.split(' ').filter { it.length > 1 }
        return elements.filter { e ->
            if (e.text.isBlank()) return@filter false
            val t = norm(e.text)
            t == want || t.contains(want) || want.contains(t) ||
                (tokens.isNotEmpty() && tokens.all { t.contains(it) })
        }.sortedBy { if (norm(it.text) == want) 0 else 1 }
    }

    /** الصف: العنصر القابل للدوس اللي بيحتوي نص الاسم (مش الصورة). */
    private fun rowFor(elements: List<UiElement>, name: UiElement): UiElement? =
        elements.filter { e ->
            e.clickable && e.index != name.index &&
                (e.bounds.contains(name.bounds) ||
                    e.bounds.contains(name.bounds.centerX(), name.bounds.centerY()))
        }.minByOrNull { it.bounds.width().toLong() * it.bounds.height() }

    private fun imageAt(elements: List<UiElement>, index: Int, label: String): UiElement? {
        val el = elements.getOrNull(index) ?: return null
        if (isImage(el)) return el
        // العنصر اللي الموديل اختاره مش صورة — بس ممكن الصورة جنبه في نفس الصف
        return null
    }

    /** ترتيب المحاولة: اللي اتعلمناه الأول، وبعدها الاسم، وبعدها الصف، والصورة آخر حل. */
    fun choose(ctx: Context, elements: List<UiElement>, index: Int, label: String): Pick? {
        val pkg = runCatching { TomaAccessibilityService.instance?.currentPackage().orEmpty() }.getOrDefault("")
        val learnedKind = learned(ctx, pkg, elements)
        val chosen = elements.getOrNull(index)
        val names = nameCandidates(elements, label)
        val name = names.firstOrNull()
        val row = name?.let { rowFor(elements, it) }
        val image = chosen?.takeIf { isImage(it) } ?: elements.firstOrNull { isImage(it) && it.clickable }

        val ordered = buildList {
            when (learnedKind) {
                "name" -> { name?.let { add(Pick(it.index, "name", labelOf(it))) }; row?.let { add(Pick(it.index, "row", labelOf(it))) } }
                "row" -> { row?.let { add(Pick(it.index, "row", labelOf(it))) }; name?.let { add(Pick(it.index, "name", labelOf(it))) } }
                "image" -> image?.let { add(Pick(it.index, "image", labelOf(it))) }
            }
            // الاسم بيتدوس لو هو نفسه قابل للدوس، وإلا الصف اللي حواليه
            if (name != null && name.clickable) add(Pick(name.index, "name", labelOf(name)))
            row?.let { add(Pick(it.index, "row", labelOf(it))) }
            // الاسم مش قابل للدوس ومفيش صف: مفيش دوسة، مش دوسة على حاجة تانية
            if (name != null && !name.clickable && row == null) return null
            // الاسم هو الحقيقة: الرقم اللي الموديل بعته مجرد تلميح.
            // لو الاسم على الشاشة، ممنوع ندوس على رقمه القديم أو على صورة عشوائية
            if (label.isBlank()) {
                chosen?.let { add(Pick(it.index, if (isImage(it)) "image" else "row", labelOf(it))) }
                image?.let { add(Pick(it.index, "image", labelOf(it))) }
            }
        }
        if (label.isNotBlank() && name == null && row == null) return null
        return ordered.firstOrNull { it.index >= 0 }
            ?: if (label.isBlank()) Pick(index, "image", label) else null
    }

    /** فيه خانة كتابة على الشاشة؟ (دليل إننا جوّه محادثة/محرر) */
    private fun hasInput(elements: List<UiElement>): Boolean = elements.any { it.editable }

    private fun sawLabel(elements: List<UiElement>, label: String): Boolean =
        nameCandidates(elements, label).isNotEmpty()

    /**
     * دوس واحد بالتصحيح الذاتي. بيرجّع رسالة فشل أو null لو مشي.
     * محاولة إضافية واحدة بس، وبعدها بيقول الحقيقة بدل ما يفضل يخمّن.
     */
    suspend fun tap(
        ctx: Context,
        svc: TomaAccessibilityService,
        elements: List<UiElement>,
        index: Int,
        label: String
    ): String? {
        val pkg = runCatching { svc.currentPackage() }.getOrDefault("")
        val pick = choose(ctx, elements, index, label)
            ?: return "«${label}» مش على الشاشة دلوقتي — مافيش دوسة"
        val started = SystemClock.uptimeMillis()
        if (!svc.tapElement(pick.index)) return "مقدرتش أضغط على «${pick.label.ifBlank { label }}»"
        TomaLog.line("LEARN", "tap-choice", "pkg=$pkg | kind=${pick.kind} | ok=pending | ${pick.label.take(24)}")
        if (pick.kind != "image") {
            remember(ctx, pkg, elements, pick.kind, ok = true)
            return null
        }

        // دوسنا على صورة: نتأكد إننا وصلنا لمكان فيه كتابة أو الاسم في العنوان
        delay(350)
        svc.awaitAfterAction(started, 250, 90, 600)
        val after = svc.dumpScreen()
        if (hasInput(after) || sawLabel(after, label)) {
            remember(ctx, pkg, elements, "image", ok = true)
            return null
        }

        // مكان غلط: نرجع وندوس على الاسم — مرة واحدة
        TomaLog.line("LEARN", "tap-choice", "pkg=$pkg | kind=image | ok=false | self-correct")
        // فشل تاني على نفس الشاشة: صورة مرقّمة بقت مسموحة (إنقاذ بس)
        com.tamer.toma.live.LiveSession.noteTapFailure(pkg)
        svc.goBack()
        svc.awaitAfterAction(SystemClock.uptimeMillis(), 250, 90, 700)
        val back = svc.dumpScreen()
        val name = nameCandidates(back, label).firstOrNull()
        val row = name?.let { rowFor(back, it) }
        val retry = name?.let { Pick(it.index, "name", labelOf(it)) }
            ?: row?.let { Pick(it.index, "row", labelOf(it)) }
            ?: return "الدوس على الصورة ودّاني مكان تاني، ومفيش اسم «$label» أدوس عليه"
        svc.setElements(back)
        if (!svc.tapElement(retry.index)) return "رجعت ودست على «${retry.label}» برضه مافيش فايدة"
        delay(350)
        svc.awaitAfterAction(SystemClock.uptimeMillis(), 250, 90, 600)
        val again = svc.dumpScreen()
        val ok = hasInput(again) || sawLabel(again, label)
        TomaLog.line("LEARN", "tap-choice", "pkg=$pkg | kind=${retry.kind} | ok=$ok | retry")
        remember(ctx, pkg, elements, retry.kind, ok = ok)
        if (!ok) com.tamer.toma.live.LiveSession.noteTapFailure(pkg)
        return if (ok) null else "جرّبت الصورة والاسم — لسه مش شايف إن «$label» اتفتح"
    }
}
