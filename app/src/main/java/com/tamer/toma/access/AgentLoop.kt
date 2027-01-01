package com.tamer.toma.access

import android.content.Context
import com.tamer.toma.data.Planner
import com.tamer.toma.data.TomaLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * الحلقة: نقرا الشاشة → الموديل يختار → ننفّذ → نقرا تاني → لحد ما يخلص أو نقف.
 * الموديل هو اللي بيقرر، إحنا بننفّذ بس، وسقف الخطوات صغير عن قصد.
 */
object AgentLoop {
    data class Result(val ok: Boolean, val say: String, val steps: Int)

    private const val MAX_STEPS = 5
    private const val SETTLE_MS = 700L

    suspend fun run(ctx: Context, request: String): Result = withContext(Dispatchers.Default) {
        val svc = TomaAccessibilityService.instance
            ?: return@withContext Result(false, "خدمة الوصول مش شغالة — فعّلها من إعدادات أندرويد الأول", 0)
        val history = ArrayList<String>()
        var lastSay = ""
        for (step in 1..MAX_STEPS) {
            val elements = svc.dumpScreen()
            TomaLog.line("SCREEN", "dump", "elements=${elements.size} | step=$step")
            val planned = Planner.plan(ctx, request, ScreenDump.render(elements), history)
            val plan = when (planned) {
                is Planner.PlanResult.Err -> return@withContext Result(false, planned.message, step)
                is Planner.PlanResult.Ok -> planned.plan
            }
            lastSay = plan.say
            TomaLog.line("PLAN", plan.action, "index=${plan.index} | app=${plan.app} | ${plan.say.take(60)}")
            when (plan.action) {
                "done" -> return@withContext Result(true, plan.say.ifBlank { "خلصت" }, step)
                "fail" -> return@withContext Result(false, plan.say.ifBlank { "مش لاقي اللي إنت عايزه على الشاشة" }, step)
                "open_app" -> {
                    val opened = svc.openAppDetailed(plan.app)
                    if (opened.app != null) {
                        history.add("فتحت «${opened.app.label}» (${opened.app.pkg}) → ${if (opened.launched) "اتفتح" else "مقدرتش أفتحه"}")
                        if (!opened.launched) {
                            return@withContext Result(false, "لاقيت «${opened.app.label}» بس مقدرتش أفتحه", step)
                        }
                    } else {
                        val near = opened.candidates.joinToString("، ")
                        history.add("فتح «${plan.app}» → مش موجود")
                        return@withContext Result(
                            false,
                            "مش لاقي تطبيق اسمه «${plan.app}»." +
                                if (near.isNotBlank()) " أقرب اللي شايفه: $near" else " ومفيش تطبيقات قريبة من الاسم ده.",
                            step
                        )
                    }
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
                else -> history.add("${plan.action} → أكشن مش معروف")
            }
            delay(SETTLE_MS)
        }
        Result(false, lastSay.ifBlank { "وصلت لآخر خطوة مسموحة من غير ما أخلص" }, MAX_STEPS)
    }
}
