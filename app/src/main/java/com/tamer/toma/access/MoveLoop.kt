package com.tamer.toma.access

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.ContactsContract
import android.provider.Settings
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.TomaLog
import com.tamer.toma.voice.VoiceRunner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * الطريق التاني للتنفيذ: حركات مسمّاة من قاموس مقفول، وكل حركة بيتحقق منها بعدها.
 *
 * الطريق القديم ([AgentLoop.runLines] بالنص الحر) زي ما هو ومحتفظ بكل سلوكه،
 * وبيبقى الفالبك أب لما الحركة مش من القاموس أو التحقق يفشل.
 *
 * مفيش إحداثيات هنا خالص: الدوس باسم العنصر من جدول الشاشة، زي الطريق القديم.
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

    private const val SETTLE_FIRST_MS = 300L
    private const val SETTLE_QUIET_MS = 100L
    private const val SETTLE_MAX_MS = 900L

    private const val SETTINGS_PKG = "com.android.settings"

    @Volatile private var stuck = 0
    @Volatile private var stopped = false

    /** نوبة جديدة من المستخدم — بنسمح للطريق المسمّى تاني. */
    fun reset() {
        stuck = 0
        stopped = false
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

    /** تنفيذ حركة واحدة بالتحقق. */
    suspend fun run(ctx: Context, verbRaw: String, argRaw: String): Result = withContext(Dispatchers.Default) {
        val verb = verbRaw.trim().lowercase()
        val arg = argRaw.trim()
        if (verb !in VERBS) {
            return@withContext Result(
                false,
                "«$verb» مش من القاموس. المسموح: ${VERBS.joinToString(", ")}",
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

        val before = s.dumpScreen()
        val beforePkg = s.currentPackage()
        val beforeSerial = s.windowSerial
        val beforeSig = signature(beforePkg, before)
        val startedAt = SystemClock.uptimeMillis()

        VoiceRunner.setStep(verb)
        val err = act(ctx, s, verb, arg, before)
        if (err != null) {
            VoiceRunner.setStep("")
            TomaLog.line("MOVE", "fail", "${show(verb, arg).take(40)} | $err")
            return@withContext Result(false, "$verb: $err", false)
        }
        s.awaitAfterAction(startedAt, SETTLE_FIRST_MS, SETTLE_QUIET_MS, SETTLE_MAX_MS)
        val after = s.dumpScreen()
        val afterPkg = s.currentPackage()
        val afterSerial = s.windowSerial
        val afterSig = signature(afterPkg, after)
        val changed = afterPkg != beforePkg || afterSerial != beforeSerial || afterSig != beforeSig

        val check = verify(ctx, s, verb, arg, before, after, beforePkg, afterPkg, changed)
        val took = SystemClock.uptimeMillis() - startedAt
        VoiceRunner.setStep("")

        if (!check.ok) {
            stopped = true
            TomaLog.line(
                "MOVE", "verify-fail",
                "${show(verb, arg).take(40)} | expected=${check.expected.take(40)} | saw=${check.saw.take(60)}"
            )
            return@withContext Result(
                false,
                "فشل التحقق بعد «${show(verb, arg).take(30)}»: المتوقع ${check.expected} — اللي شفته ${check.saw}. " +
                    "وقفت ومش هجرب تخمين تاني؛ كمّل بالطريق القديم.",
                true
            )
        }

        if (changed) {
            stuck = 0
        } else {
            stuck += 1
            if (stuck >= MAX_STUCK) {
                stopped = true
                TomaLog.line("MOVE", "stuck", "$MAX_STUCK حركات من غير تغيير | ${show(verb, arg).take(30)}")
                return@withContext Result(
                    false,
                    "$MAX_STUCK حركات ورا بعض والشاشة ما اتغيّرتش. وقفت.",
                    true
                )
            }
        }
        TomaLog.line("MOVE", "ok", "${show(verb, arg).take(40)} | ${took}ms | changed=$changed")
        Result(true, "$verb: ok (${if (changed) "الشاشة اتغيرت" else "الشاشة زي ما هي"}) | ${check.saw.take(60)}", false)
    }

    private data class Check(val ok: Boolean, val expected: String, val saw: String)

    private fun verify(
        ctx: Context,
        s: TomaAccessibilityService,
        verb: String,
        arg: String,
        before: List<UiElement>,
        after: List<UiElement>,
        beforePkg: String,
        afterPkg: String,
        changed: Boolean
    ): Check {
        val afterLabels = after.joinToString(" | ") { labelOf(it) }.take(200)
        return when (verb) {
            "open_app" -> {
                val want = resolvePackage(ctx, arg)
                val ok = want != null && afterPkg == want
                Check(ok, "الشاشة على $want", "$afterPkg")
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
            val pkg = resolvePackage(ctx, arg) ?: return "مش لاقي تطبيق اسمه «$arg»"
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
