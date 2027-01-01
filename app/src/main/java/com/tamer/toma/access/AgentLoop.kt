package com.tamer.toma.access

import android.content.Context
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.Planner
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * الحلقة: نقرا الشاشة → الموديل يختار → ننفّذ → نقرا تاني → لحد ما يخلص أو نقف.
 * الموديل هو اللي بيقرر، إحنا بننفّذ بس، وسقف الخطوات صغير عن قصد.
 */
object AgentLoop {
    data class Result(val ok: Boolean, val say: String, val steps: Int)

    private const val MAX_STEPS = 5
    /** لو شجرة الـaccessibility فيها أقل من كده عناصر مفيدة، بنشغّل OCR. */
    private const val OCR_TRIGGER_MIN = 12

    /** بصمة بسيطة للشاشة: الباكدج + نصوص العناصر + حدودها. بتتغيّر لما الشاشة تتحرك فعلًا. */
    private fun signature(svc: TomaAccessibilityService, elements: List<UiElement>): String {
        val sb = StringBuilder(svc.currentPackage())
        for (e in elements.take(40)) {
            sb.append('|').append(e.label.take(30)).append('@').append(e.bounds.top).append(',').append(e.bounds.left)
        }
        return sb.toString()
    }
    private const val SETTLE_MS = 400L

    /**
     * بنستنى لحد ما الشاشة تبقى مقروءة (وعناصرها مش فاضية).
     * لو الباكدج مطلوب، بنستنى كمان يبقى هو اللي قدامنا. السقف زمني ومحدود.
     */
    private suspend fun awaitScreen(
        svc: TomaAccessibilityService,
        wantPkg: String?,
        maxMs: Long
    ): Boolean {
        val deadline = System.currentTimeMillis() + maxMs
        while (System.currentTimeMillis() < deadline) {
            val pkg = svc.currentPackage()
            val pkgOk = wantPkg == null || pkg == wantPkg
            if (pkgOk) {
                val elements = svc.dumpScreen()
                if (elements.isNotEmpty()) return true
            }
            delay(150L)
        }
        return false
    }

    suspend fun run(ctx: Context, request: String): Result = withContext(Dispatchers.Default) {
        val appCtx = ctx.applicationContext
        val svc = TomaAccessibilityService.instance
        if (svc == null) {
            TomaLog.line("A11Y", "off", "خدمة الوصول مقفولة — الأمر مش هيتنفذ")
            return@withContext Result(false, "خدمة الوصول مش شغالة — فعّلها من إعدادات أندرويد الأول", 0)
        }
        TomaLog.line("A11Y", "on", "foreground=${svc.currentPackage()}")
        val history = ArrayList<String>()
        var lastSay = ""
        val apps = AppIndex.all(ctx.packageManager)
        // القايمة بتتبعت في أول خطوة بس، أو لما الموديل يطلبها. بعد كده وزنها مش نافع.
        var appsMode = "first"
        var noChangeStreak = 0
        for (step in 1..MAX_STEPS) {
            // أمر جديد بييجي → الأمر القديم بيتلغي ومش بنكمّل خطواته
            if (TomaAccessibilityService.instance == null) {
                TomaLog.line("A11Y", "gone", "الخدمة اتقفلت في نص الأمر")
                return@withContext Result(false, "خدمة الوصول اتقفلت في نص الأمر", step)
            }
            if (!currentCoroutineContext().isActive) {
                TomaLog.line("CMD", "cancelled", "الأمر اتلغى عند الخطوة $step")
                return@withContext Result(false, "اتلغى", step)
            }
            var elements = svc.dumpScreen()
            val richEnough = elements.count { it.text.length > 1 || it.desc.length > 1 } >= OCR_TRIGGER_MIN
            TomaLog.line(
                "SCREEN", "dump",
                "step=$step | a11y=${elements.size} | pkg=${svc.currentPackage()} | ocr=${!richEnough}"
            )
            if (!richEnough) {
                // الشجرة فقيرة (يوتيوب مثلاً): بنضيف اللي OCR شافه بنفس الأرقام
                val ocrElements = ScreenOcr.capture(svc)
                if (ocrElements.isNotEmpty()) {
                    val merged = ArrayList<UiElement>(elements.size + ocrElements.size)
                    merged.addAll(elements)
                    ocrElements.forEachIndexed { i, e ->
                        merged.add(e.copy(index = elements.size + i))
                    }
                    elements = merged
                }
            }
            svc.setElements(elements)
            TomaLog.block("SCREEN", "elements", ScreenDump.render(elements), maxLines = 25)
            val appsText = when (appsMode) {
                "full" -> AppIndex.renderFull(apps)
                "first" -> AppIndex.renderCompact(apps)
                else -> "(القايمة مش مبعوتة دلوقتي — لو محتاجها نادي list_apps)"
            }
            val planned = Planner.plan(appCtx, request, appsText, ScreenDump.render(elements), history)
            val plan = when (planned) {
                is Planner.PlanResult.Err -> return@withContext Result(false, planned.message, step)
                is Planner.PlanResult.Ok -> planned.plan
            }
            lastSay = plan.say
            TomaLog.line("PLAN", plan.action, "index=${plan.index} | pkg=${plan.pkg} | ${plan.say.take(60)}")
            val beforeSig = signature(svc, elements)
            var actionDesc = plan.action
            when (plan.action) {
                "done" -> return@withContext Result(true, plan.say.ifBlank { "خلصت" }, step)
                "fail" -> return@withContext Result(false, plan.say.ifBlank { "مش لاقي اللي إنت عايزه على الشاشة" }, step)
                "list_apps" -> {
                    appsMode = "full"
                    history.add("طلبت قايمة التطبيقات كاملة")
                }
                "open_app" -> {
                    val pkg = plan.pkg.trim()
                    if (pkg.isEmpty()) {
                        history.add("فتح تطبيق → من غير باكدج")
                        return@withContext Result(false, "الموديل ماختارش تطبيق", step)
                    }
                    val known = apps.firstOrNull { it.pkg == pkg }
                    if (known == null) {
                        history.add("فتح «$pkg» → مش في القايمة")
                        return@withContext Result(
                            false,
                            "الموديل اختار «$pkg» وده مش من التطبيقات اللي على الجهاز",
                            step
                        )
                    }
                    val ok = svc.launchPackage(pkg)
                    history.add("فتحت «${known.label}» ($pkg) → ${if (ok) "اتفتح" else "مقدرتش"}")
                    if (!ok) return@withContext Result(false, "لاقيت «${known.label}» بس مقدرتش أفتحه", step)
                    // التطبيق بياخد لحظة يفتح: بنستنى الباكدج يبان والشاشة تبقى فيها عناصر
                    val ready = awaitScreen(svc, pkg, 2500L)
                    TomaLog.line("SCREEN", "after-open", "pkg=${svc.currentPackage()} | ready=$ready")
                }
                "tap" -> {
                    val el = elements.getOrNull(plan.index)
                    if (el == null) {
                        history.add("ضغط على عنصر ${plan.index} → مش موجود")
                        return@withContext Result(false, "العنصر اللي اخترته مش موجود على الشاشة", step)
                    }
                    val ok = svc.tapElement(plan.index)
                    history.add("ضغطت على «${el.label}» → ${if (ok) "تم" else "فشل"}")
                    if (!ok) return@withContext Result(false, "مقدرتش أضغط على «${el.label}»", step)
                }
                "scroll" -> {
                    val ok = svc.scroll(plan.direction)
                    history.add("سكرول ${plan.direction} → ${if (ok) "تم" else "فشل"}")
                }
                "back" -> {
                    svc.goBack()
                    history.add("رجعت لورا")
                }
                "type" -> {
                    val txt = plan.text
                    if (txt.isEmpty()) {
                        history.add("كتابة → من غير نص")
                        return@withContext Result(false, "الموديل مادّانيش نص أكتبه", step)
                    }
                    val ok = svc.setText(plan.index, txt)
                    history.add("كتبت «${txt.take(30)}» → ${if (ok) "اتكتب" else "الخانة مش موجودة أو رفضت"}")
                    if (!ok) return@withContext Result(false, "مقدرتش أكتب في الخانة", step)
                }
                "enter" -> {
                    val ok = svc.imeEnter()
                    history.add("دست إرسال/بحث → ${if (ok) "تم" else "مفيش زرار إرسال في الخانة"}")
                    if (!ok) return@withContext Result(false, "مفيش زرار إرسال أو بحث في الشاشة دي", step)
                }
                else -> history.add("${plan.action} → أكشن مش معروف")
            }
            if (appsMode == "first") appsMode = "none"
            // بعد أي أكشن: بنستنى الشاشة تبقى مقروءة بدل ما نسأل الموديل على شاشة فاضية
            awaitScreen(svc, null, 1200L)
            delay(SETTLE_MS)
            // «تم» معناها الشاشة اتحركت فعلًا، مش إن النداء ما رماش استثناء
            val afterElements = svc.dumpScreen()
            svc.setElements(afterElements)
            val afterSig = signature(svc, afterElements)
            if (afterSig == beforeSig) {
                noChangeStreak += 1
                TomaLog.line("SCREEN", "no-change", "step=$step | $actionDesc | streak=$noChangeStreak")
                history.add("الشاشة ما اتغيرتش بعد «$actionDesc» — متكرّرش نفس الحاجة")
                if (noChangeStreak >= 2) {
                    return@withContext Result(
                        false,
                        "الشاشة مش بتتغير — وقفت بدل ما أفضل أدوس على نفس الحاجة",
                        step
                    )
                }
            } else {
                noChangeStreak = 0
                history.add("الشاشة اتغيرت بعد «$actionDesc»")
            }
        }
        Result(false, lastSay.ifBlank { "وصلت لآخر خطوة مسموحة من غير ما أخلص" }, MAX_STEPS)
    }
}
