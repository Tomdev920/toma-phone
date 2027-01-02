package com.tamer.toma.access

import android.content.Context
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.Cmd
import com.tamer.toma.data.CommandLine
import com.tamer.toma.data.DirectActions
import com.tamer.toma.data.Planner
import com.tamer.toma.data.RecentCommands
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * الحلقة: نقرا الشاشة → الموديل يرد بسطور أوامر → كل سطر بيتنفّذ أول ما يوصل
 * → بنستنى الشاشة تهدى → بنبعت التغيير في الرد اللي بعده.
 * الموديل هو اللي بيقرر، إحنا بننفّذ ونتحقق.
 */
object AgentLoop {
    data class Result(val ok: Boolean, val say: String, val steps: Int)

    /** كام مرة نسأل الموديل في الأمر الواحد. كل مرة ممكن تجيب كذا سطر. */
    private const val MAX_ROUNDS = 3
    private const val MAX_STEPS = 8
    private const val OCR_TRIGGER_MIN = 12

    private const val QUIET_MS = 250L
    private const val QUIET_MAX_MS = 2000L

    private fun normLabel(s: String): String =
        s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()

    /** «4 في 1» أو «4 in 1» أو «4-in-1» من طلبه — لازم يبان في عنوان اللي بندوس عليه. */
    private fun requiredPhrase(request: String): String? {
        val m = Regex("(\\d+)\\s*(?:في|in|-)\\s*(\\d+)").find(request.lowercase()) ?: return null
        return "${m.groupValues[1]} ${m.groupValues[2]}"
    }

    private fun matchesPhrase(label: String, need: String): Boolean {
        val parts = need.split(' ')
        val a = parts.getOrNull(0) ?: return true
        val b = parts.getOrNull(1) ?: return true
        val l = label.lowercase()
        val compact = l.replace(Regex("[\\s\\-_]+"), "")
        if (compact.contains("${a}في${b}") || compact.contains("${a}in${b}")) return true
        return Regex("$a\\s*(في|in|-)\\s*$b").containsMatchIn(l)
    }

    private fun signature(pkg: String, elements: List<UiElement>): String {
        val sb = StringBuilder(pkg)
        for (e in elements.take(40)) {
            sb.append('|').append(e.label.take(30)).append('@').append(e.bounds.top).append(',').append(e.bounds.left)
        }
        return sb.toString()
    }

    /** فرق الشاشة: اللي ظهر واللي اختفى، بأرقامه عشان الموديل يدوس عليه في السطر اللي بعده. */
    private fun diff(before: List<UiElement>, after: List<UiElement>): Pair<String, List<UiElement>> {
        val b = before.map { it.label }.toHashSet()
        val a = after.map { it.label }.toHashSet()
        val added = after.filter { it.label !in b }
        val removed = before.filter { it.label !in a }
        val text = if (added.isEmpty() && removed.isEmpty()) "الشاشة زي ما هي"
        else buildString {
            append("ظهر: ")
            append(added.take(8).joinToString("، ") { "${it.index}:${it.label.take(24)}" }.ifBlank { "—" })
            append(" | اختفى: ")
            append(removed.take(8).joinToString("، ") { it.label.take(24) }.ifBlank { "—" })
        }
        return text to added
    }

    private suspend fun awaitQuiet(svc: TomaAccessibilityService) {
        val started = System.currentTimeMillis()
        svc.awaitQuiet(QUIET_MS, QUIET_MAX_MS)
        TomaLog.line("WAIT", "quiet", "${System.currentTimeMillis() - started}ms")
    }

    suspend fun run(ctx: Context, request: String): Result = withContext(Dispatchers.Default) {
        val appCtx = ctx.applicationContext
        Planner.attach(appCtx)
        val history = ArrayList<String>()
        var lastSay = ""
        val apps = AppIndex.cached(appCtx).ifEmpty { AppIndex.all(ctx.packageManager) }
        AppIndex.refreshAsync(appCtx)
        var appsMode = "first"
        var steps = 0
        var previousScreen = ""
        var diffLine = ""

        val startSvc = TomaAccessibilityService.instance
        if (startSvc == null) TomaLog.line("A11Y", "off", "الخدمة مقفولة — هنجرب الطريق المباشر")
        else TomaLog.line("A11Y", "on", "foreground=${startSvc.currentPackage()}")

        for (round in 1..MAX_ROUNDS) {
            if (!currentCoroutineContext().isActive) return@withContext Result(false, "اتلغى", steps)
            val svc = TomaAccessibilityService.instance
            var elements = svc?.dumpScreen() ?: emptyList()
            val pkg = svc?.currentPackage() ?: "-"
            val richEnough = elements.count { it.text.length > 1 || it.desc.length > 1 } >= OCR_TRIGGER_MIN
            if (svc != null && !richEnough) {
                val ocr = ScreenOcr.capture(svc)
                if (ocr.isNotEmpty()) {
                    val merged = ArrayList<UiElement>(elements.size + ocr.size)
                    merged.addAll(elements)
                    ocr.forEachIndexed { i, e -> merged.add(e.copy(index = elements.size + i)) }
                    elements = merged
                }
            }
            if (svc != null) svc.setElements(elements)
            val fullScreen = ScreenDump.render(elements)
            TomaLog.line("SCREEN", "dump", "round=$round | n=${elements.size} | pkg=$pkg")

            val appsText = when (appsMode) {
                "full" -> AppIndex.renderFull(apps)
                "first" -> AppIndex.renderCompact(apps)
                else -> "(القايمة مش مبعوتة — لو محتاجها اكتب list_apps في سطر لوحده)"
            }
            val fgPkg = svc?.currentPackage().orEmpty()
            val fgLabel = AppIndex.labelOf(appCtx.packageManager, fgPkg)
            val foreground = if (fgPkg.isBlank()) "" else "$fgLabel ($fgPkg)"
            // لو الفرق صغير، بنبعت الفرق بس؛ لو كبير أو أول مرة، القايمة كاملة
            val smallDiff = diffLine.isNotBlank() && elements.size <= 60
            val screenBlock = if (round == 1 || !smallDiff) fullScreen else "$diffLine\n\n(قايمة الشاشة الحالية بأرقامها:)\n$fullScreen"

            VoiceRunner.setPhase("think")
            val channel = Channel<String>(Channel.UNLIMITED)
            var streamError: String? = null
            val producer = launch {
                val err = Planner.stream(
                    appCtx, request, appsText, screenBlock, history,
                    foreground = foreground,
                    recent = RecentCommands.render(appCtx),
                    inSession = com.tamer.toma.voice.VoiceLoop.isActive()
                ) { line -> channel.send(line) }
                streamError = err
                channel.close()
            }

            for (line in channel) {
                if (!currentCoroutineContext().isActive) {
                    producer.cancel()
                    return@withContext Result(false, "اتلغى", steps)
                }
                val cmd = CommandLine.parse(line) ?: continue
                TomaLog.line("LINE", cmd.kind, line.take(80))
                when (cmd.kind) {
                    "say" -> {
                        lastSay = cmd.say
                        continue
                    }
                    "done" -> {
                        producer.cancel()
                        return@withContext Result(true, cmd.say.ifBlank { lastSay }.ifBlank { "خلصت" }, steps)
                    }
                    "fail" -> {
                        producer.cancel()
                        return@withContext Result(false, cmd.say.ifBlank { "مش لاقي اللي إنت عايزه على الشاشة" }, steps)
                    }
                }
                // التحقق من السطر على الشاشة الحالية قبل التنفيذ
                if (!CommandLine.matches(cmd, elements)) {
                    producer.cancel()
                    TomaLog.line("LINE", "stale", "${line.take(50)} | العنصر مش مطابق للشاشة")
                    return@withContext Result(
                        false,
                        "الشاشة اتغيرت قبل «${line.take(40)}» — وقفت بدل ما أنفّذ خطة قديمة",
                        steps
                    )
                }
                if (steps >= MAX_STEPS) {
                    producer.cancel()
                    return@withContext Result(false, lastSay.ifBlank { "وصلت لآخر خطوة مسموحة" }, steps)
                }
                steps += 1
                VoiceRunner.setPhase("act")
                val actAt = System.currentTimeMillis()
                val actedUptime = android.os.SystemClock.uptimeMillis()
                val outcome = execute(appCtx, svc, cmd, elements)
                TomaLog.line("ACT", cmd.kind, "done | ${System.currentTimeMillis() - actAt}ms | ${outcome ?: "ok"}")
                if (outcome != null) {
                    producer.cancel()
                    return@withContext Result(false, outcome, steps)
                }
                history.add("${line.take(60)} → اتنفّذ")
                if (appsMode == "first") appsMode = "none"

                // بدل التأخير الثابت: نستنى أول رد فعل للشاشة ثم هدوء قصير بـSettleTracker
                if (svc != null && cmd.kind !in setOf("open_link", "notify", "alarm", "timer", "reminder")) {
                    // بعد فتح تطبيق: بنستنى الباكدج يبقى قدامنا قبل ما نقارن الشاشة
                    if (cmd.kind == "open_app") {
                        val want = cmd.text.trim()
                        val until = System.currentTimeMillis() + 2500
                        while (System.currentTimeMillis() < until && svc.currentPackage() != want) {
                            delay(80)
                        }
                        TomaLog.line("SCREEN", "pkg-wait", "want=$want | now=${svc.currentPackage()}")
                    }
                    svc.awaitAfterAction(actedUptime, firstMs = 300, quietMs = 90, maxMs = 600)
                    val after = svc.dumpScreen()
                    svc.setElements(after)
                    val pkgChanged = svc.currentPackage() != pkg
                    val (d0, _) = diff(elements, after)
                    val d = if (pkgChanged && d0 == "الشاشة زي ما هي")
                        "الشاشة اتغيرت: بقينا في ${svc.currentPackage()}" else d0
                    diffLine = d
                    previousScreen = signature(svc.currentPackage(), elements)
                    elements = after
                    val nowSig = signature(svc.currentPackage(), after)
                    TomaLog.line("SCREEN", "after", "${cmd.kind} | changed=${nowSig != previousScreen} | $d".take(160))
                }
            }
            producer.join()
            val err = streamError
            if (err != null) return@withContext Result(false, err, steps)
            if (!currentCoroutineContext().isActive) return@withContext Result(false, "اتلغى", steps)
            if (round == MAX_ROUNDS) break
        }
        Result(false, lastSay.ifBlank { "وصلت لآخر محاولة من غير ما أخلص" }, steps)
    }

    /**
     * بتنفّذ سطور أوامر على الشاشة الحالية وبترجّع ملخص الشاشة بعدها.
     * ده اللي أداة Live بتنادي عليه — نفس المنفّذ بالظبط.
     */
    /** كلام تامر نفسه في الطلب الحالي — أي اسم اتصال لازم يكون منه. */
    @Volatile private var spokenRequest: String = ""
    /** نتيجة آخر أمر: نجح؟ ونوعه — الادّعاء بيتحاسب على الفعل نفسه مش على النوبة. */
    @Volatile var lastRunOk: Boolean = false
    @Volatile var lastRunKind: String = ""
    /** آخر نص اتكتب — إثبات الإرسال بيدوّر عليه */
    @Volatile private var typedSoFar: String = ""

    suspend fun runLines(
        ctx: Context,
        lines: List<String>,
        request: String = ""
    ): String = withContext(Dispatchers.Default) {
        spokenRequest = request
        // نفس الحركة على نفس العنصر مرتين في الأمر الواحد = ممنوع
        val seenActions = HashSet<String>()
        val appCtx = ctx.applicationContext
        val svc = TomaAccessibilityService.instance
            ?: return@withContext "خدمة الوصول مش شغالة"
        val t0 = android.os.SystemClock.uptimeMillis()
        var actTotalMs = 0L
        var settleTotalMs = 0L
        var currentPkg = svc.currentPackage()
        var currentSerial = svc.windowSerial
        // قراءة الشاشة ممكن تكون اتعملت وقت الكلام — بناخدها لو لسه طازة
        var elements = Prefetch.take(svc) ?: svc.dumpScreen()
        svc.setElements(elements)
        val out = StringBuilder()
        for (raw in lines.take(MAX_STEPS)) {
            val cmd = CommandLine.parse(raw) ?: continue
            if (cmd.kind == "say") continue
            if (cmd.kind == "done" || cmd.kind == "fail") {
                out.append("${cmd.kind}: ${cmd.say}\n")
                break
            }
            if ((cmd.kind == "tap" || cmd.kind == "long_press") && svc.windowSerial != currentSerial) {
                out.append("توقفت: النافذة اتغيرت قبل «${raw.take(40)}»\n")
                break
            }
            if (!CommandLine.matches(cmd, elements)) {
                // «tap 500 500» البارسر بيقرا 500 كرقم عنصر و«500» كاسم — فبنكشف الشكل الإحداثي:
                // اسم فاضي أو كله أرقام = دوس بإحداثيات، مرفوض بالجدول والقاعدة
                val labelTokens = cmd.label.trim().split(' ').filter { it.isNotBlank() }
                val coordTap = (cmd.kind == "tap" || cmd.kind == "long_press") &&
                    (labelTokens.isEmpty() || labelTokens.all { it.toIntOrNull() != null })
                if (coordTap) {
                    TomaLog.line("REJECT", "tap", "coords | elements=${elements.size}")
                    // الرفض لازم يعلّم: بنرجّع الجدول تاني مع القاعدة في نفس الرد
                    out.append("الدوس بالرقم من الجدول، مش بالإحداثيات.\n")
                    out.append("جدول العناصر:\n")
                    out.append(com.tamer.toma.access.ScreenDump.render(elements).take(2500))
                    out.append("\n")
                    break
                }
                out.append("توقفت: «${raw.take(40)}» مش مطابق للشاشة\n")
                break
            }
            // حاجز التكرار والمطابقة: نفس الدوسة مرتين في الأمر = وقف،
            // والمنتج اللي بندوس عليه لازم يطابق اللي هو طلبه (زي «4 في 1»)
            if (cmd.kind == "tap" || cmd.kind == "long_press") {
                val actKey = cmd.kind + "|" + normLabel(cmd.label)
                if (!seenActions.add(actKey)) {
                    TomaLog.line("GUARD", "repeat", "${cmd.label.take(40)}")
                    out.append("توقفت: «${cmd.label.take(30)}» اتكررت في نفس الأمر — مش هعملها مرتين.\n")
                    break
                }
                val need = requiredPhrase(request)
                if (need != null && cmd.label.length >= 25 && !matchesPhrase(cmd.label, need)) {
                    val visible = elements.filter { it.text.length > 3 }.take(6)
                        .joinToString("، ") { it.text.take(30) }
                    TomaLog.line("GUARD", "mismatch", "need=$need | tapped=${cmd.label.take(40)}")
                    out.append(
                        "توقفت: «${cmd.label.take(40)}» مش فيه «$need» اللي إنت طلبته. " +
                            "اللي على الشاشة: $visible\n"
                    )
                    break
                }
            }
            val startPkg = currentPkg
            val startSerial = currentSerial
            val startSig = signature(startPkg, elements)
            val actStart = android.os.SystemClock.uptimeMillis()
            com.tamer.toma.voice.VoiceRunner.setStep(cmd.kind)
            val err = execute(appCtx, svc, cmd, elements)
            lastRunOk = err == null
            lastRunKind = cmd.kind
            val actTook = android.os.SystemClock.uptimeMillis() - actStart
            actTotalMs += actTook
            TomaLog.line("ACT", cmd.kind, "live | ${actTook}ms | ${err ?: "ok"}")
            out.append(if (err == null) "${cmd.kind}: ok\n" else "${cmd.kind}: $err\n")
            if (err != null) break
            com.tamer.toma.voice.VoiceRunner.setStep("")
            val settleStart = android.os.SystemClock.uptimeMillis()
            if (cmd.kind == "open_app") {
                val want = cmd.text.trim()
                val until = System.currentTimeMillis() + 2000
                while (System.currentTimeMillis() < until && svc.currentPackage() != want) delay(60)
            }
            svc.awaitAfterAction(actStart, firstMs = 300, quietMs = 90, maxMs = 600)
            settleTotalMs += android.os.SystemClock.uptimeMillis() - settleStart
            var after = svc.dumpScreen()
            var afterPkg = svc.currentPackage()
            var afterSerial = svc.windowSerial
            // إعادة محاولة واحدة آمنة لو الضغطة ما غيّرتش الشاشة ولا النافذة
            if (cmd.kind == "tap" &&
                afterPkg == startPkg &&
                afterSerial == startSerial &&
                signature(afterPkg, after) == startSig
            ) {
                val el = elements.getOrNull(cmd.index)
                if (el != null && svc.tapAt(el.bounds.centerX().toFloat(), el.bounds.centerY().toFloat())) {
                    val retryAt = android.os.SystemClock.uptimeMillis()
                    out.append("auto-retry tap ${cmd.index}: ok\n")
                    svc.awaitAfterAction(retryAt, firstMs = 250, quietMs = 90, maxMs = 500)
                    after = svc.dumpScreen()
                    afterPkg = svc.currentPackage()
                    afterSerial = svc.windowSerial
                }
            }
            svc.setElements(after)
            val (d, _) = diff(elements, after)
            out.append("الشاشة: $d\n")
            elements = after
            currentPkg = afterPkg
            currentSerial = afterSerial
        }
        val totalMs = android.os.SystemClock.uptimeMillis() - t0
        val appLabel = AppIndex.labelOf(appCtx.packageManager, currentPkg)
        TomaLog.line(
            "BENCH", "runLines",
            "act_ms=$actTotalMs | settle_ms=$settleTotalMs | total_ms=$totalMs | pkg=$currentPkg | serial=$currentSerial"
        )
        val list = ScreenDump.render(elements).take(2200)
        "النافذة الحالية: $appLabel ($currentPkg)\nالنتيجة:\n$out\nالشاشة دلوقتي:\n$list"
    }

    /** تنفيذ أمر واحد. بيرجّع رسالة فشل أو null لو مشي. */
    private suspend fun execute(
        ctx: Context,
        svc: TomaAccessibilityService?,
        cmd: Cmd,
        elements: List<UiElement>
    ): String? {
        // الاتصال/الرسالة: الاسم لازم يكون من كلام تامر، مش اسم من دماغ الموديل
        if (cmd.kind == "call" || cmd.kind == "sms") {
            val name = com.tamer.toma.data.TomaNames.normalize(cmd.text)
            val said = com.tamer.toma.data.TomaNames.normalize(spokenRequest)
            val digits = cmd.text.count { it.isDigit() }
            val fromUser = name.isNotBlank() && said.contains(name)
            if (!fromUser && digits < 5) {
                TomaLog.line("CALL", "name-not-spoken", "asked='${cmd.text.take(30)}' | said='${spokenRequest.take(40)}'")
                return "الاسم «${cmd.text}» مش من كلام تامر — استخدم نفس الاسم اللي قاله بالظبط"
            }
        }
        // الطريق المباشر
        val direct = directPlan(cmd)
        if (direct != null) {
            if (!currentCoroutineContext().isActive) return "اتلغى"
            val res = DirectActions.run(ctx, direct)
            return if (res.ok) null else res.say
        }
        val s = svc ?: return "خدمة الوصول مش شغالة — فعّلها من إعدادات أندرويد الأول"
        return when (cmd.kind) {
            "tap" -> {
                // الاسم هو الحقيقة: لو الأمر فيه اسم، بنقرا الشاشة دلوقتي وندور على الاسم.
                // الرقم مجرد تلميح، ولو الاسم مش موجود بنفشل بدل ما ندوس رقم قديم
                val fresh = s.dumpScreen().ifEmpty { elements }
                val label = cmd.label
                if (label.isNotBlank()) s.setElements(fresh)
                val el = if (label.isBlank()) {
                    fresh.getOrNull(cmd.index) ?: return "العنصر ${cmd.index} مش موجود على الشاشة"
                } else null
                val before = s.gestureCount
                val err = TapLearn.tap(ctx, s, fresh, cmd.index, label.ifBlank { el?.label.orEmpty() })
                // دوسة من غير جستشر = مافيش دوسة. عمرها ما تتقال «تم»
                if (err == null && s.gestureCount == before) {
                    TomaLog.line("ACT", "tap-noop", "index=${cmd.index} | ${cmd.label.take(24)}")
                    "مقدرتش أدوس على «${cmd.label.ifBlank { el?.label.orEmpty() }}» — مافيش دوسة اتنفّذت"
                } else err
            }
            "long_press" -> {
                val el = elements.getOrNull(cmd.index) ?: return "العنصر ${cmd.index} مش موجود على الشاشة"
                if (!s.longPressElement(cmd.index)) "مقدرتش أعمل ضغط طويل على «${el.label}»" else null
            }
            "type" -> {
                if (cmd.text.isEmpty()) return "مفيش نص أكتبه"
                typedSoFar = cmd.text
                // النتيجة مصنّفة: متأكد / اتبعت ومش قادرين نقرا / مش عارف / فشل.
                // «مش عارف» مش نجاح، ومابيتقالش عليها «تم».
                val r = s.typeIntoVerified(cmd.index, cmd.text)
                if (!r.ok) {
                    typedSoFar = ""
                    "الكتابة مانجحتش (${r.word}) — النص مش في الخانة"
                } else null
            }
            "clear" -> {
                // تفريغ الخانة: ACTION_SET_TEXT فاضي، وبعدها تحديد الكل ومسح
                if (!s.clearText(cmd.index)) "مقدرتش أفرّغ خانة الكتابة" else null
            }
            // الزرار الظاهر الأول، وEnter fallback، وبعدها إثبات من الشاشة
            "enter" -> {
                val typed = typedSoFar
                val err = if (typed.isNotBlank()) s.sendAndProve(typed, firstRouteWasButton = true)
                else if (!s.pressSendOrSearch()) "مفيش زرار إرسال أو بحث في الخانة" else null
                err
            }
            "home" -> {
                val before = s.currentPackage()
                if (!s.goHome()) "زر الهوم فشل" else {
                    delay(450)
                    val ok = s.isLauncherForeground()
                    TomaLog.line("NAV", "home", "before=$before | after=${s.currentPackage()} | ok=$ok")
                    if (ok) null else "روحت للرئيسية بس اللي قدام لسه ${s.currentPackage()}"
                }
            }
            "back" -> {
                val beforePkg = s.currentPackage()
                val beforeSerial = s.windowSerialNow()
                val beforeFp = s.screenFingerprint()
                if (!s.goBack()) "زر الرجوع فشل" else {
                    delay(350)
                    val afterPkg = s.currentPackage()
                    val moved = afterPkg != beforePkg || s.windowSerialNow() != beforeSerial ||
                        s.screenFingerprint() != beforeFp
                    TomaLog.line(
                        "NAV", "back",
                        "pkg=$beforePkg→$afterPkg | serial=$beforeSerial→${s.windowSerialNow()} | moved=$moved"
                    )
                    if (moved) null else "الرجوع ماعملش أي تغيير على الشاشة"
                }
            }
            "recents" -> {
                if (!s.recents()) "زر التطبيقات الأخيرة فشل" else {
                    delay(500)
                    val pkg = s.currentPackage()
                    val ok = pkg.contains("systemui", true) || pkg.contains("launcher", true)
                    TomaLog.line("NAV", "recents", "after=$pkg | ok=$ok")
                    if (ok) null else "فتحت الأخيرة بس اللي قدام $pkg"
                }
            }
            "close_app" -> {
                val target = cmd.text.trim().ifBlank { s.currentPackage() }
                val start = s.currentPackage()
                // الهدف مش قدامنا أصلاً: مفيش حاجة نقفلها، ومانقولش «تم»
                if (start != target) {
                    TomaLog.line("NAV", "close_app", "target=$target | not-foreground | front=$start")
                    "«${target.substringAfterLast('.')}» مش في المقدمة — اللي قدامك ${start.substringAfterLast('.')}"
                } else {
                    var backs = 0
                    var pkg = s.currentPackage()
                while (backs < 4 && pkg == target) {
                    if (!s.goBack()) break
                    backs += 1
                    delay(420)
                    pkg = s.currentPackage()
                }
                    var fallback = false
                    if (pkg == target) {
                        fallback = true
                        s.goHome()
                        delay(600)
                        pkg = s.currentPackage()
                    }
                    TomaLog.line(
                        "NAV", "close_app",
                        "target=$target | backs=$backs | home-fallback=$fallback | after=$pkg"
                    )
                    // النجاح = الهدف مش في المقدمة، مش إن الباكدج اتغير وبس
                    if (pkg == target) "لسه قدامك $target — مقدرتش أخرج منه" else null
                }
            }
            "scroll" -> {
                if (!s.scroll(cmd.args.firstOrNull() ?: "down")) "مقدرتش أعمل سكرول" else null
            }
            "back" -> if (!s.goBack()) "زر الرجوع فشل" else null
            "home" -> if (!s.goHome()) "زر الهوم فشل" else null
            "recents" -> if (!s.recents()) "زر التطبيقات الأخيرة فشل" else null
            "swipe", "drag" -> {
                val n = cmd.args.mapNotNull { it.toIntOrNull() }
                if (n.size < 4) return "إحداثيات ناقصة"
                val ms = (n.getOrNull(4) ?: 0).let { if (it > 0) it.toLong() else if (cmd.kind == "drag") 900L else 300L }
                if (!s.swipe(n[0].toFloat(), n[1].toFloat(), n[2].toFloat(), n[3].toFloat(), ms))
                    "مقدرتش أعمل ${cmd.kind}" else null
            }
            "open_app" -> {
                // من غير ما نستنى فهرس التطبيقات: الإنتنت على طول، والتحقق بعدين
                val pkg = cmd.text.trim()
                val started = System.currentTimeMillis()
                val ok = s.launchPackage(pkg)
                TomaLog.line("ACT", "open_app", "launch=$ok | ${System.currentTimeMillis() - started}ms")
                if (!ok) "مقدرتش أفتح «$pkg»" else null
            }
            else -> null
        }
    }

    /** بيحوّل السطر لأكشن مباشر لو هو واحد منهم. */
    private fun directPlan(cmd: Cmd): Planner.Plan? = when (cmd.kind) {
        "alarm" -> Planner.Plan(
            action = "set_alarm", index = -1, pkg = "", direction = "", say = "",
            hour = cmd.args.getOrNull(0)?.toIntOrNull() ?: -1,
            minute = cmd.args.getOrNull(1)?.toIntOrNull() ?: 0,
            label = cmd.label
        )
        "timer" -> Planner.Plan(
            action = "set_timer", index = -1, pkg = "", direction = "", say = "",
            seconds = cmd.args.getOrNull(0)?.toIntOrNull() ?: 0, label = cmd.label
        )
        "reminder" -> Planner.Plan(action = "reminder", index = -1, pkg = "", direction = "", say = "", title = cmd.text)
        "call" -> Planner.Plan(
            action = "call", index = -1, pkg = "", direction = "", say = "",
            number = cmd.text.filter { it.isDigit() || it == '+' }, contact = cmd.text
        )
        "sms" -> Planner.Plan(
            action = "send_sms", index = -1, pkg = "", direction = "", say = "",
            number = cmd.args.firstOrNull().orEmpty(), text = cmd.text
        )
        "open_link" -> Planner.Plan(action = "open_link", index = -1, pkg = "", direction = "", say = "", url = cmd.text)
        "toggle" -> Planner.Plan(action = "toggle", index = -1, pkg = "", direction = "", say = "", target = cmd.text, text = cmd.text)
        "notify" -> Planner.Plan(action = "notify", index = -1, pkg = "", direction = "", say = "", title = cmd.label, text = cmd.text)
        "media" -> Planner.Plan(action = "media", index = -1, pkg = "", direction = "", say = "", mediaAction = cmd.text)
        else -> null
    }
}
