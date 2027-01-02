package com.tamer.toma.access

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.RecipeStore
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * الطريق التاني للتنفيذ: حركات مسمّاة من قاموس مقفول، وكل حركة بيتحقق منها بعدها.
 *
 * الطريق القديم ([AgentLoop.runLines] بالنص الحر) زي ما هو ومحتفظ بكل سلوكه،
 * وبيبقى الفالبك أب لما الحركة مش من القاموس أو التحقق يفشل.
 *
 * مفيش إحداثيات هنا خالص: الدوس باسم العنصر من جدول الشاشة، زي الطريق القديم.
 *
 * التكلفة: قراءة الشاشة هي الغالية، مش الانتظار. عشان كده:
 *  - «بعد» الحركة بيتخزّن ويبقى «قبل» اللي بعدها (نص قراءات الأوامر المتعددة).
 *  - الحركات اللي متوقعها باكدج/نافذة/كيبورد بتتحقق من غير قراءة عناصر خالص.
 *  - أول فحص للحركات الرخيصة عند 120ms؛ النص والشاشة بيفضلوا يستنوا لحد السقف.
 *  - الحركة اللي تفشل مرتين بتتعلّم وتروح للطريق القديم من غير ما تدفع تاني.
 */
object MoveLoop {

    /** القاموس المقفول. أي اسم برّاه بيترفض. */
    val VERBS = listOf(
        "open_app",
        "open_contact",
        "tap",
        "type",
        "enter",
        "scroll",
        "back",
        "home",
        "close_keyboard",
        "open_settings"
    )

    /** نتيجة حركة واحدة. [fellBack] معناه: وقفنا ونسيب الباقي للطريق القديم. */
    data class Result(val ok: Boolean, val text: String, val fellBack: Boolean)

    /** حركة من غير تغيير في الشاشة، ثلاث مرات ورا بعض = وقف. */
    private const val MAX_STUCK = 3

    /** فشلين تحقق لنفس الحركة = تتعلّم وتروح للطريق القديم. */
    private const val MAX_FAILS = 2

    private const val QUICK_CHECK_MS = 120L
    private const val SETTLE_FIRST_MS = 300L
    private const val SETTLE_QUIET_MS = 100L
    private const val SETTLE_MAX_MS = 900L

    private const val SETTINGS_PKG = "com.android.settings"

    @Volatile private var stuck = 0
    @Volatile private var stopped = false

    /** حالة الشاشة بعد آخر حركة — بتستخدم كـ«قبل» للحركة اللي بعدها. */
    private data class Snap(
        val pkg: String,
        val serial: Long,
        val sig: String,
        val elements: List<UiElement>
    )

    @Volatile private var cached: Snap? = null

    /** الحركات اللي فشل تحققها مرتين: الشاشة اللي فشلت عليها. */
    private val demoted = HashMap<String, Pair<String, Long>>()
    private val fails = HashMap<String, Int>()

    /** نوبة جديدة من المستخدم — بنسمح للطريق المسمّى تاني. */
    fun reset() {
        stuck = 0
        stopped = false
        cached = null
        synchronized(demoted) { demoted.clear() }
        synchronized(fails) { fails.clear() }
    }

    fun isStopped(): Boolean = stopped

    private fun signature(pkg: String, elements: List<UiElement>): String {
        val sb = StringBuilder(pkg)
        for (e in elements.take(40)) {
            sb.append('|').append(e.label.take(30)).append('@').append(e.bounds.top).append(',').append(e.bounds.left)
        }
        return sb.toString()
    }

    private fun norm(s: String): String = s.trim().lowercase()
        .replace(Regex("[\\u064B-\\u065F\\u0670]"), "")
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ة', 'ه').replace('ى', 'ي')

    private fun labelOf(e: UiElement): String =
        listOf(e.text, e.desc, e.hint, e.label).firstOrNull { it.isNotBlank() }.orEmpty()

    /** الحركة المسمّاة → سطر واحد للّوج. */
    private fun show(verb: String, arg: String): String = if (arg.isBlank()) verb else "$verb $arg"

    /** أوامر التسجيل — بتتنادى من أداة move. */
    private val CAPTURE_VERBS = listOf("capture_start", "capture_stop")

    /** كل الأسماء المقبولة في أداة move: الحركات البدائية + الوصفات + المسجّلة. */
    fun allNames(): List<String> = VERBS + MoveRecipes.IDS + CAPTURE_VERBS + RecipeStore.ids()

    /** تنفيذ حركة واحدة بالتحقق. لو الاسم وصفة، بتروح لـ[MoveRecipes]. */
    suspend fun run(ctx: Context, verbRaw: String, argRaw: String): Result = withContext(Dispatchers.Default) {
        val id = verbRaw.trim().lowercase()
        if (id in VERBS) return@withContext runPrimitive(ctx, id, argRaw)
        if (id == "capture_start") {
            return@withContext Result(true, Capture.start(ctx, argRaw.trim()), false)
        }
        if (id == "capture_stop") {
            return@withContext Result(true, Capture.stop(ctx), false)
        }
        MoveRecipes.byId(id)?.let { recipe ->
            val out = MoveRecipes.run(ctx, recipe, argRaw.trim())
            return@withContext Result(out.ok, out.text, !out.ok)
        }
        // وصفة اتسجلت من شاشته: خطواتها بأسماء العناصر
        val recorded = RecipeStore.get(id)
            ?: return@withContext Result(
                false,
                "«$id» مش من القاموس ولا وصفة معروفة. المسموح: ${allNames().joinToString(", ")}",
                false
            )
        for (step in recorded.steps) {
            val r = runPrimitive(ctx, step.move, step.arg)
            if (!r.ok) {
                TomaLog.line("MOVE", "recipe-fail", "$id | step=${step.move} ${step.arg} | ${r.text.take(50)}")
                return@withContext Result(false, r.text, true)
            }
        }
        TomaLog.line("MOVE", "recipe", "$id | recorded=${recorded.steps.size} | ok=true")
        Result(true, "تم: $id (${recorded.steps.size} خطوة)", false)
    }

    /** الحركة البدائية بالتحقق (الوصفات بتناديها خطوة خطوة). */
    suspend fun runPrimitive(ctx: Context, verbRaw: String, argRaw: String): Result = withContext(Dispatchers.Default) {
        val verb = verbRaw.trim().lowercase()
        val arg = argRaw.trim()
        if (verb !in VERBS) {
            return@withContext Result(
                false,
                "«$verb» مش من القاموس. المسموح: ${allNames().joinToString(", ")}",
                false
            )
        }
        if (stopped) {
            return@withContext Result(
                false,
                "الطريق المسمّى واقف بعد حركة ما غيّرتش الشاشة — كمّل بالطريق القديم (run) أو قولّه إنك وقفت.",
                true
            )
        }
        val s = TomaAccessibilityService.instance
            ?: return@withContext Result(
                false,
                "خدمة الوصول مش شغالة — فعّلها من إعدادات أندرويد الأول",
                false
            )

        // حركة اتعلّمت: على نفس الشاشة اللي فشلت عليها بنروح للطريق القديم على طول
        val mark = synchronized(demoted) { demoted[verb] }
        if (mark != null) {
            if (mark.first == s.currentPackage() && mark.second == s.windowSerial) {
                TomaLog.line("MOVE", "demoted", "$verb | نفس الشاشة اللي فشلت عليها — من غير محاولة")
                return@withContext Result(
                    false,
                    "«$verb» مش ناجحة على الشاشة دي — كمّل بالطريق القديم (run).",
                    true
                )
            }
            synchronized(demoted) { demoted.remove(verb) }
            synchronized(fails) { fails.remove(verb) }
        }

        var dumps = 0
        val startedAt = SystemClock.uptimeMillis()

        // «قبل»: من الكاش لو الشاشة ما اتغيّرتش من آخر حركة
        val snap = cached
        val before = if (snap != null && snap.pkg == s.currentPackage() && snap.serial == s.windowSerial) {
            // العناصر اللي هندوس عليها لازم تكون هي نفسها اللي الخدمة شايفاها
            s.setElements(snap.elements)
            snap
        } else {
            val els = s.dumpScreen()
            dumps += 1
            s.setElements(els)
            Snap(s.currentPackage(), s.windowSerial, signature(s.currentPackage(), els), els)
        }

        VoiceRunner.setStep(verb)
        val err = act(ctx, s, verb, arg, before.elements)
        if (err != null) {
            VoiceRunner.setStep("")
            TomaLog.line("MOVE", "fail", "${show(verb, arg).take(40)} | $err")
            return@withContext Result(false, "$verb: $err", false)
        }

        // ١) فحص سريع للحركات اللي متوقعها باكدج/نافذة/كيبورد — من غير قراءة عناصر
        delay(QUICK_CHECK_MS)
        val quick = cheapCheck(ctx, s, verb, arg, before, s.currentPackage(), s.windowSerial)
        if (quick != null) {
            VoiceRunner.setStep("")
            val took = SystemClock.uptimeMillis() - startedAt
            if (!quick.ok) {
                failVerify(verb, s.currentPackage(), s.windowSerial, show(verb, arg), quick.expected, quick.saw)
                return@withContext Result(false, verifyFailText(verb, arg, quick), true)
            }
            cached = null // الشاشة اتغيّرت بس مش معانا عناصرها — اللي بعدها يقرا مرة واحدة
            stuck = 0
            TomaLog.line(
                "MOVE", "ok",
                "${show(verb, arg).take(40)} | ${took}ms | changed=true | dumps=$dumps | cheap"
            )
            return@withContext Result(true, "$verb: ok (الشاشة اتغيرت) | ${quick.saw.take(60)}", false)
        }

        // ٢) المسار الكامل: استنى الشاشة تهدى واقرا العناصر
        s.awaitAfterAction(startedAt, SETTLE_FIRST_MS, SETTLE_QUIET_MS, SETTLE_MAX_MS)
        val afterEls = s.dumpScreen()
        dumps += 1
        s.setElements(afterEls)
        val afterPkg = s.currentPackage()
        val afterSerial = s.windowSerial
        val afterSig = signature(afterPkg, afterEls)
        val changed = afterPkg != before.pkg || afterSerial != before.serial || afterSig != before.sig

        val check = verify(ctx, s, verb, arg, before, afterEls, before.pkg, afterPkg, changed)
        val took = SystemClock.uptimeMillis() - startedAt
        VoiceRunner.setStep("")

        if (!check.ok) {
            failVerify(verb, afterPkg, afterSerial, show(verb, arg), check.expected, check.saw)
            return@withContext Result(false, verifyFailText(verb, arg, check), true)
        }

        // «بعد» ده يبقى «قبل» الحركة اللي بعدها
        cached = Snap(afterPkg, afterSerial, afterSig, afterEls)
        if (changed) {
            stuck = 0
            synchronized(fails) { fails.remove(verb) }
        } else {
            countStuck(verb, arg)
            if (stopped) {
                return@withContext Result(false, "$MAX_STUCK حركات ورا بعض والشاشة ما اتغيّرتش. وقفت.", true)
            }
        }
        TomaLog.line(
            "MOVE", "ok",
            "${show(verb, arg).take(40)} | ${took}ms | changed=$changed | dumps=$dumps"
        )
        Result(true, "$verb: ok (${if (changed) "الشاشة اتغيرت" else "الشاشة زي ما هي"}) | ${check.saw.take(60)}", false)
    }

    private fun countStuck(verb: String, arg: String) {
        stuck += 1
        if (stuck >= MAX_STUCK) {
            stopped = true
            TomaLog.line("MOVE", "stuck", "$MAX_STUCK حركات من غير تغيير | ${show(verb, arg).take(30)}")
        }
    }

    private fun verifyFailText(verb: String, arg: String, check: Check): String =
        "فشل التحقق بعد «${show(verb, arg).take(30)}»: المتوقع ${check.expected} — اللي شفته ${check.saw}. " +
            "وقفت ومش هجرب تخمين تاني؛ كمّل بالطريق القديم."

    /** تسجيل فشل تحقق، وبعد مرتين الحركة بتتعلّم على الشاشة دي. */
    private fun failVerify(
        verb: String,
        pkg: String,
        serial: Long,
        move: String,
        expected: String,
        saw: String
    ) {
        stopped = true
        cached = null
        TomaLog.line("MOVE", "verify-fail", "$move | expected=${expected.take(40)} | saw=${saw.take(60)}")
        val n = synchronized(fails) {
            val v = (fails[verb] ?: 0) + 1
            fails[verb] = v
            v
        }
        if (n >= MAX_FAILS) {
            synchronized(demoted) { demoted[verb] = pkg to serial }
            TomaLog.line("MOVE", "demoted", "$verb | فشلت $n مرات — بتروح للطريق القديم على الشاشة دي")
        }
    }

    private data class Check(val ok: Boolean, val expected: String, val saw: String)

    /**
     * فحص من غير قراءة عناصر. بيرجّع null لما القرار مش قاطع — وبعدها بنكمل
     * للمسار الكامل (قراءة الشاشة) عشان مفيش «فشل» بيتقرر على دليل ناقص.
     */
    private fun cheapCheck(
        ctx: Context,
        s: TomaAccessibilityService,
        verb: String,
        arg: String,
        before: Snap,
        pkgAfter: String,
        serialAfter: Long
    ): Check? {
        val movedWindow = pkgAfter != before.pkg || serialAfter != before.serial
        return when (verb) {
            "open_app" -> {
                val want = resolvePackage(ctx, arg) ?: return null
                if (pkgAfter == want) Check(true, "الشاشة على $want", pkgAfter) else null
            }
            "open_settings" -> {
                if (arg.isNotBlank()) return null // القسم محتاج قراءة عناصر
                if (pkgAfter == SETTINGS_PKG) Check(true, "إعدادات أندرويد", pkgAfter) else null
            }
            "home" -> {
                val launcher = launcherPackage(ctx) ?: return null
                if (pkgAfter == launcher) Check(true, "الشاشة الرئيسية ($launcher)", pkgAfter) else null
            }
            "back" -> if (movedWindow) Check(true, "نرجع لشاشة قبلها", pkgAfter) else null
            "close_keyboard" -> {
                val ime = s.isImeVisible()
                if (ime) Check(false, "الكيبورد مقفول", "ime=true") else Check(true, "الكيبورد مقفول", "ime=false")
            }
            else -> null
        }
    }

    private fun verify(
        ctx: Context,
        s: TomaAccessibilityService,
        verb: String,
        arg: String,
        before: Snap,
        after: List<UiElement>,
        beforePkg: String,
        afterPkg: String,
        changed: Boolean
    ): Check {
        val afterLabels = after.joinToString(" | ") { labelOf(it) }.take(200)
        return when (verb) {
            "open_app" -> {
                val want = resolvePackage(ctx, arg)
                Check(want != null && afterPkg == want, "الشاشة على $want", afterPkg)
            }
            "open_contact" -> {
                val seen = after.any { norm(labelOf(it)).contains(norm(arg)) && norm(arg).isNotBlank() }
                Check(changed && seen, "كارت «$arg»", "$afterPkg | $afterLabels")
            }
            "tap" -> Check(changed, "الشاشة تتغير بعد الدوس على «$arg»", afterLabels)
            "type" -> {
                val seen = after.any { norm(labelOf(it)).contains(norm(arg)) } ||
                    after.any { it.editable && norm(it.text).contains(norm(arg)) }
                Check(seen || changed, "النص «$arg» يبان في الشاشة", afterLabels)
            }
            "enter" -> Check(changed, "الشاشة تتغير بعد الإرسال", afterLabels)
            "scroll" -> Check(changed, "الشاشة تتحرك", afterLabels)
            "back" -> Check(changed, "نرجع لشاشة قبلها", "$afterPkg | $afterLabels")
            "home" -> {
                val launcher = launcherPackage(ctx)
                Check(launcher != null && afterPkg == launcher, "الشاشة الرئيسية ($launcher)", afterPkg)
            }
            "close_keyboard" -> Check(!s.isImeVisible(), "الكيبورد مقفول", "ime=${s.isImeVisible()}")
            "open_settings" -> {
                val ok = afterPkg == SETTINGS_PKG &&
                    (arg.isBlank() || after.any { norm(labelOf(it)).contains(norm(arg)) })
                Check(ok, "إعدادات أندرويد${if (arg.isBlank()) "" else " — $arg"}", "$afterPkg | $afterLabels")
            }
            else -> Check(false, "حركة معروفة", verb)
        }
    }

    /** تنفيذ الحركة نفسها. بيرجّع رسالة فشل أو null. */
    private fun act(
        ctx: Context,
        s: TomaAccessibilityService,
        verb: String,
        arg: String,
        elements: List<UiElement>
    ): String? = when (verb) {
        "open_app" -> {
            val pkg = resolvePackage(ctx, arg) ?: return missingAppText(ctx, arg)
            if (!s.launchPackage(pkg)) "مقدرتش أفتح $pkg" else null
        }
        "open_contact" -> openContact(ctx, arg)
        "tap" -> {
            val el = elements.firstOrNull {
                it.clickable && norm(labelOf(it)).let { l -> l.isNotBlank() && l.contains(norm(arg)) }
            } ?: elements.firstOrNull {
                norm(labelOf(it)).let { l -> l.isNotBlank() && l.contains(norm(arg)) }
            } ?: return "«$arg» مش على الشاشة"
            if (!s.tapElement(el.index)) "مقدرتش أضغط على «${labelOf(el)}»" else null
        }
        "type" -> {
            if (arg.isEmpty()) return "مفيش نص أكتبه"
            val el = elements.firstOrNull { it.editable } ?: return "مفيش خانة كتابة على الشاشة"
            if (!s.typeInto(el.index, arg)) "مقدرتش أكتب في «${labelOf(el)}»" else null
        }
        "enter" -> if (!s.imeEnter()) "مفيش زرار إرسال أو بحث" else null
        "scroll" -> {
            val dir = if (norm(arg).startsWith("up") || arg.contains("فوق")) "up" else "down"
            if (!s.scroll(dir)) "مقدرتش أعمل سكرول" else null
        }
        "back" -> if (!s.goBack()) "زر الرجوع فشل" else null
        "home" -> if (!s.goHome()) "زر الهوم فشل" else null
        "close_keyboard" -> {
            if (!s.isImeVisible()) null
            else if (!s.goBack()) "مقدرتش أقفل الكيبورد" else null
        }
        "open_settings" -> openSettings(ctx, arg)
        else -> "حركة مش معروفة"
    }

    private fun resolvePackage(ctx: Context, arg: String): String? {
        val clean = arg.trim()
        if (clean.isEmpty()) return null
        if (clean.contains('.')) {
            val li = runCatching { ctx.packageManager.getLaunchIntentForPackage(clean) }.getOrNull()
            if (li != null) return clean
        }
        val want = norm(clean)
        val apps = AppIndex.cached(ctx).ifEmpty { AppIndex.all(ctx.packageManager) }
        apps.firstOrNull { norm(it.label) == want }?.let { return it.pkg }
        apps.firstOrNull { norm(it.label).contains(want) || want.contains(norm(it.label)) }?.let { return it.pkg }
        return null
    }

    /**
     * التطبيق مش لاقي مطابقة بالاسم: «مش متسطّب» حاجة، و«متسطّب باسم تاني» حاجة تانية.
     * بنجيب أقرب الأسماء من فهرس التطبيقات عشان يختار، بدل رسالة واحدة مبهمة.
     */
    private fun missingAppText(ctx: Context, arg: String): String {
        val want = norm(arg)
        val apps = AppIndex.cached(ctx).ifEmpty { AppIndex.all(ctx.packageManager) }
        val near = apps
            .map { it.label to norm(it.label) }
            .filter { (_, n) -> n.isNotBlank() && (n.contains(want) || want.contains(n) || close(n, want)) }
            .map { it.first }
            .distinct()
            .take(3)
        return if (near.isEmpty()) {
            TomaLog.line("MOVE", "app-missing", "q='$arg' | total=${apps.size} | near=0")
            "مفيش تطبيق اسمه «$arg» متسطّب على الموبايل"
        } else {
            TomaLog.line("MOVE", "app-near", "q='$arg' | near=$near")
            "مفيش تطبيق اسمه «$arg» بالظبط، بس فيه: ${near.joinToString("، ")} — هو ده اللي تقصده؟"
        }
    }

    /** مسافة حروف صغيرة: «بياز» قريبة من «Piaaz» بعد التطبيع اللاتيني. */
    private fun close(a: String, b: String): Boolean {
        if (a.length < 3 || b.length < 3) return false
        val sa = com.tamer.toma.data.TomaNames.skeleton(a)
        val sb = com.tamer.toma.data.TomaNames.skeleton(b)
        if (sa.isNotEmpty() && sb.isNotEmpty() && (sa.contains(sb) || sb.contains(sa))) return true
        if (kotlin.math.abs(a.length - b.length) > 3) return false
        var diff = 0
        val n = minOf(a.length, b.length)
        for (i in 0 until n) if (a[i] != b[i]) diff += 1
        return diff <= 2
    }

    private fun launcherPackage(ctx: Context): String? = runCatching {
        val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
        ctx.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName
    }.getOrNull()

    /** كارت الحد في تطبيق الأسماء — بحث بالاسم وبعدين فتح الكارت نفسه. */
    private fun openContact(ctx: Context, name: String): String? {
        if (name.isBlank()) return "مفيش اسم"
        var id = -1L
        var found = ""
        runCatching {
            ctx.contentResolver.query(
                Uri.withAppendedPath(ContactsContract.Contacts.CONTENT_FILTER_URI, Uri.encode(name)),
                arrayOf(ContactsContract.Contacts._ID, ContactsContract.Contacts.DISPLAY_NAME),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    id = c.getLong(0)
                    found = c.getString(1).orEmpty()
                }
            }
        }.onFailure { TomaLog.line("MOVE", "contact-query-failed", "${it.message ?: ""}") }
        if (id < 0L) return "مفيش حد اسمه «$name» في الأسماء"
        val uri = Uri.withAppendedPath(
            ContactsContract.Contacts.CONTENT_URI, id.toString()
        )
        val i = Intent(Intent.ACTION_VIEW, uri)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
        return runCatching { ctx.startActivity(i); null }
            .getOrElse { "مقدرتش أفتح كارت «$found»" }
    }

    private fun openSettings(ctx: Context, section: String): String? {
        val s = norm(section)
        val action = when {
            s.isBlank() -> Settings.ACTION_SETTINGS
            s.contains("wifi") || s.contains("واي") || s.contains("شبكه") -> Settings.ACTION_WIFI_SETTINGS
            s.contains("bluetooth") || s.contains("بلوتوث") -> Settings.ACTION_BLUETOOTH_SETTINGS
            s.contains("display") || s.contains("شاشه") -> Settings.ACTION_DISPLAY_SETTINGS
            s.contains("sound") || s.contains("صوت") -> Settings.ACTION_SOUND_SETTINGS
            s.contains("battery") || s.contains("بطاريه") -> Settings.ACTION_BATTERY_SAVER_SETTINGS
            s.contains("app") || s.contains("تطبيق") -> Settings.ACTION_APPLICATION_SETTINGS
            s.contains("access") || s.contains("وصول") -> Settings.ACTION_ACCESSIBILITY_SETTINGS
            s.contains("location") || s.contains("موقع") -> Settings.ACTION_LOCATION_SOURCE_SETTINGS
            s.contains("data") || s.contains("داتا") || s.contains("بيانات") -> Settings.ACTION_DATA_USAGE_SETTINGS
            else -> Settings.ACTION_SETTINGS
        }
        val i = Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { ctx.startActivity(i); null }
            .getOrElse { "مقدرتش أفتح إعدادات أندرويد" }
    }
}
