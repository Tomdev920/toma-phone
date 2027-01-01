package com.tamer.toma.access

import android.content.Context
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.DirectActions
import com.tamer.toma.data.Planner
import com.tamer.toma.data.RecentCommands
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * الحلقة: نقرا الشاشة → الموديل يختار → ننفّذ → نقرا تاني → لحد ما يخلص أو نقف.
 * الموديل هو اللي بيقرر، إحنا بننفّذ بس، وسقف الخطوات صغير عن قصد.
 *
 * فيه طريقين: مباشر (إنتنت/API من غير ما نلمس الشاشة) وشاشة (زي الأول).
 * الموديل هو اللي بيختار، وكل أمر بيتسجل أخد أنهي طريق.
 */
object AgentLoop {
    data class Result(val ok: Boolean, val say: String, val steps: Int)

    private const val MAX_STEPS = 5
    /** لو شجرة الـaccessibility فيها أقل من كده عناصر مفيدة، بنشغّل OCR. */
    private const val OCR_TRIGGER_MIN = 12
    private const val SETTLE_MS = 400L

    /** بصمة بسيطة للشاشة: الباكدج + نصوص العناصر + حدودها. بتتغيّر لما الشاشة تتحرك فعلًا. */
    private fun signature(pkg: String, elements: List<UiElement>): String {
        val sb = StringBuilder(pkg)
        for (e in elements.take(40)) {
            sb.append('|').append(e.label.take(30)).append('@').append(e.bounds.top).append(',').append(e.bounds.left)
        }
        return sb.toString()
    }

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
        val history = ArrayList<String>()
        var lastSay = ""
        val apps = AppIndex.all(ctx.packageManager)
        // القايمة بتتبعت في أول خطوة بس، أو لما الموديل يطلبها. بعد كده وزنها مش نافع.
        var appsMode = "first"
        var noChangeStreak = 0

        val startSvc = TomaAccessibilityService.instance
        if (startSvc == null) {
            // ممكن الطلب يتحل بالطريق المباشر من غير خدمة الوصول — بنسأل الموديل الأول
            TomaLog.line("A11Y", "off", "الخدمة مقفولة — هنجرب الطريق المباشر الأول")
        } else {
            TomaLog.line("A11Y", "on", "foreground=${startSvc.currentPackage()}")
        }

        for (step in 1..MAX_STEPS) {
            val svc = TomaAccessibilityService.instance
            if (!currentCoroutineContext().isActive) {
                TomaLog.line("CMD", "cancelled", "الأمر اتلغى عند الخطوة $step")
                return@withContext Result(false, "اتلغى", step)
            }
            var elements = svc?.dumpScreen() ?: emptyList()
            val pkg = svc?.currentPackage() ?: "-"
            val richEnough = elements.count { it.text.length > 1 || it.desc.length > 1 } >= OCR_TRIGGER_MIN
            TomaLog.line(
                "SCREEN", "dump",
                "step=$step | a11y=${elements.size} | pkg=$pkg | ocr=${!richEnough}"
            )
            if (svc != null && !richEnough) {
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
            if (svc != null) svc.setElements(elements)
            TomaLog.block("SCREEN", "elements", ScreenDump.render(elements), maxLines = 25)
            val appsText = when (appsMode) {
                "full" -> AppIndex.renderFull(apps)
                "first" -> AppIndex.renderCompact(apps)
                else -> "(القايمة مش مبعوتة دلوقتي — لو محتاجها نادي list_apps)"
            }
            val screenText = if (svc == null) "(خدمة الوصول مقفولة — الشاشة مش متاحة؛ الطريق المباشر شغال)"
            else ScreenDump.render(elements)
            val fgPkg = svc?.currentPackage().orEmpty()
            val fgLabel = AppIndex.labelOf(appCtx.packageManager, fgPkg)
            val foreground = if (fgPkg.isBlank()) "" else "$fgLabel ($fgPkg)"
            if (!currentCoroutineContext().isActive) {
                TomaLog.line("CMD", "cancelled", "الأمر اتلغى قبل ما نسأل الموديل — خطوة $step")
                return@withContext Result(false, "اتلغى", step)
            }
            com.tamer.toma.voice.VoiceRunner.setPhase("think")
            val planned = Planner.plan(
                appCtx, request, appsText, screenText, history,
                foreground = foreground,
                recent = RecentCommands.render(appCtx),
                inSession = com.tamer.toma.voice.VoiceLoop.isActive()
            )
            val plan = when (planned) {
                is Planner.PlanResult.Err -> return@withContext Result(false, planned.message, step)
                is Planner.PlanResult.Ok -> planned.plan
            }
            if (!currentCoroutineContext().isActive) {
                TomaLog.line("CMD", "cancelled", "الأمر اتلغى بعد رد الموديل — مش هننفّذ ${plan.action}")
                return@withContext Result(false, "اتلغى", step)
            }
            lastSay = plan.say
            TomaLog.line("PLAN", plan.action, "index=${plan.index} | pkg=${plan.pkg} | ${plan.say.take(60)}")

            // طريق مباشر: بيتنفّذ من غير شاشة وبيرجّع نتيجته على طول
            if (DirectActions.isDirect(plan.action)) {
                if (!currentCoroutineContext().isActive) {
                    TomaLog.line("CMD", "cancelled", "الأمر اتلغى قبل «${plan.action}»")
                    return@withContext Result(false, "اتلغى", step)
                }
                val res = DirectActions.run(appCtx, plan)
                return@withContext Result(res.ok, res.say, step)
            }

            val s = svc ?: return@withContext Result(
                false,
                "خدمة الوصول مش شغالة — فعّلها من إعدادات أندرويد الأول",
                step
            )
            TomaLog.line("PATH", "screen", "${plan.action} | step=$step")
            val beforeSig = signature(s.currentPackage(), elements)
            var actionDesc = plan.action
            val actAt = System.currentTimeMillis()
            com.tamer.toma.voice.VoiceRunner.setPhase("act")
            when (plan.action) {
                "done" -> return@withContext Result(true, plan.say.ifBlank { "خلصت" }, step)
                "fail" -> return@withContext Result(false, plan.say.ifBlank { "مش لاقي اللي إنت عايزه على الشاشة" }, step)
                "list_apps" -> {
                    appsMode = "full"
                    history.add("طلبت قايمة التطبيقات كاملة")
                }
                "open_app" -> {
                    val pkgWanted = plan.pkg.trim()
                    if (pkgWanted.isEmpty()) {
                        history.add("فتح تطبيق → من غير باكدج")
                        return@withContext Result(false, "الموديل ماختارش تطبيق", step)
                    }
                    val known = apps.firstOrNull { it.pkg == pkgWanted }
                    if (known == null) {
                        history.add("فتح «$pkgWanted» → مش في القايمة")
                        return@withContext Result(
                            false,
                            "الموديل اختار «$pkgWanted» وده مش من التطبيقات اللي على الجهاز",
                            step
                        )
                    }
                    val ok = s.launchPackage(pkgWanted)
                    history.add("فتحت «${known.label}» ($pkgWanted) → ${if (ok) "اتفتح" else "مقدرتش"}")
                    if (!ok) return@withContext Result(false, "لاقيت «${known.label}» بس مقدرتش أفتحه", step)
                    // التطبيق بياخد لحظة يفتح: بنستنى الباكدج يبان والشاشة تبقى فيها عناصر
                    val ready = awaitScreen(s, pkgWanted, 2500L)
                    TomaLog.line("SCREEN", "after-open", "pkg=${s.currentPackage()} | ready=$ready")
                }
                "tap" -> {
                    val el = elements.getOrNull(plan.index)
                    if (el == null) {
                        history.add("ضغط على عنصر ${plan.index} → مش موجود")
                        return@withContext Result(false, "العنصر اللي اخترته مش موجود على الشاشة", step)
                    }
                    val ok = s.tapElement(plan.index)
                    history.add("ضغطت على «${el.label}» → ${if (ok) "اتبعت" else "فشل"}")
                    if (!ok) return@withContext Result(false, "مقدرتش أضغط على «${el.label}»", step)
                }
                "scroll" -> {
                    val ok = s.scroll(plan.direction)
                    history.add("سكرول ${plan.direction} → ${if (ok) "تم" else "فشل"}")
                }
                "back" -> {
                    val ok = s.goBack()
                    history.add("رجعت لورا → ${if (ok) "اتبعت" else "فشل"}")
                }
                "home" -> {
                    val ok = s.goHome()
                    history.add("رجعت للرئيسية → ${if (ok) "اتبعت" else "فشل"}")
                }
                "recents" -> {
                    val ok = s.recents()
                    history.add("فتحت التطبيقات الأخيرة → ${if (ok) "اتبعت" else "فشل"}")
                }
                "long_press" -> {
                    val el = elements.getOrNull(plan.index)
                    if (el == null) {
                        history.add("ضغط طويل على ${plan.index} → مش موجود")
                        return@withContext Result(false, "العنصر اللي اخترته مش موجود على الشاشة", step)
                    }
                    val ok = s.longPressElement(plan.index)
                    history.add("ضغط طويل على «${el.label}» → ${if (ok) "اتبعت" else "فشل"}")
                    if (!ok) return@withContext Result(false, "مقدرتش أعمل ضغط طويل على «${el.label}»", step)
                }
                "swipe", "drag" -> {
                    if (plan.x1 < 0 || plan.y1 < 0 || plan.x2 < 0 || plan.y2 < 0) {
                        history.add("${plan.action} → من غير إحداثيات")
                        return@withContext Result(false, "محتاج إحداثيات البداية والنهاية للسوايب", step)
                    }
                    val ms = if (plan.ms > 0) plan.ms.toLong() else if (plan.action == "drag") 900L else 300L
                    val ok = s.swipe(
                        plan.x1.toFloat(), plan.y1.toFloat(),
                        plan.x2.toFloat(), plan.y2.toFloat(), ms
                    )
                    history.add("${plan.action} (${plan.x1},${plan.y1})→(${plan.x2},${plan.y2}) ${ms}ms → ${if (ok) "اتبعت" else "فشل"}")
                    if (!ok) return@withContext Result(false, "مقدرتش أعمل ${plan.action} على الشاشة دي", step)
                }
                "type" -> {
                    val txt = plan.text
                    if (txt.isEmpty()) {
                        history.add("كتابة → من غير نص")
                        return@withContext Result(false, "الموديل مادّانيش نص أكتبه", step)
                    }
                    val ok = s.setText(plan.index, txt)
                    history.add("كتبت «${txt.take(30)}» → ${if (ok) "اتكتب" else "مفيش خانة كتابة على الشاشة"}")
                    if (!ok) return@withContext Result(false, "مفيش خانة كتابة على الشاشة — مش هكتب في الهوا", step)
                }
                "enter" -> {
                    val ok = s.imeEnter()
                    history.add("دست إرسال/بحث → ${if (ok) "تم" else "مفيش زرار إرسال في الخانة"}")
                    if (!ok) return@withContext Result(false, "مفيش زرار إرسال أو بحث في الشاشة دي", step)
                }
                else -> history.add("${plan.action} → أكشن مش معروف")
            }
            TomaLog.line("ACT", plan.action, "done | ${System.currentTimeMillis() - actAt}ms")
            if (appsMode == "first") appsMode = "none"
            // بعد أي أكشن: بنستنى الشاشة تبقى مقروءة بدل ما نسأل الموديل على شاشة فاضية
            awaitScreen(s, null, 1200L)
            delay(SETTLE_MS)
            if (!currentCoroutineContext().isActive) {
                TomaLog.line("CMD", "cancelled", "الأمر اتلغى بعد «$actionDesc»")
                return@withContext Result(false, "اتلغى", step)
            }
            // «تم» معناها الشاشة اتحركت فعلًا، مش إن النداء ما رماش استثناء
            val afterElements = s.dumpScreen()
            s.setElements(afterElements)
            val afterSig = signature(s.currentPackage(), afterElements)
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
