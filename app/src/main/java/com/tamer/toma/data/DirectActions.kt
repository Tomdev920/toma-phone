package com.tamer.toma.data

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.os.Build
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import com.tamer.toma.MainActivity
import java.util.Calendar
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * الأكشنات المباشرة: بتروح لهدفها من غير ما تلمس الشاشة —
 * إنتنت للنظام أو API. لو الطريق المباشر مش متاح (إذن ناقص أو أندرويد
 * مش بيسمح)، بنقول الحقيقة بالمصري بدل ما نتظاهر إنها اتعملت.
 *
 * قاعدة صارمة: مفيش «تم» من غير ما نقرا النتيجة من النظام.
 * قبول الإنتنت مش دليل إن الحاجة اتعملت — بنتأكد بعدها ونقول اللي شفناه.
 */
object DirectActions {

    val NAMES = listOf(
        "set_alarm", "set_timer", "reminder", "call", "send_sms",
        "open_url", "open_link", "media", "toggle", "notify"
    )

    fun isDirect(action: String): Boolean = NAMES.contains(action)

    data class Res(val ok: Boolean, val say: String)

    fun run(ctx: Context, p: Planner.Plan): Res {
        val app = ctx.applicationContext
        val key = dedupeKey(p)
        if (key != null && isRepeat(app, key)) {
            val say = repeatSay(p)
            TomaLog.line("PATH", "direct", "${p.action} | ok=true | repeat | $say")
            return Res(true, say)
        }
        val res = runCatching { dispatch(app, p) }.getOrElse {
            Res(false, "مقدرتش أنفّذ «${p.action}»: ${(it.message ?: it.javaClass.simpleName).take(60)}")
        }
        if (key != null && res.ok) remember(app, key)
        TomaLog.line("PATH", "direct", "${p.action} | ok=${res.ok} | ${res.say.take(80)}")
        return res
    }

    private fun dispatch(ctx: Context, p: Planner.Plan): Res = when (p.action) {
        "set_alarm" -> setAlarm(ctx, p)
        "set_timer" -> setTimer(ctx, p)
        "reminder" -> reminder(ctx, p)
        "call" -> call(ctx, p)
        "send_sms" -> sendSms(ctx, p)
        "open_url", "open_link" -> openUrl(ctx, p)
        "media" -> media(ctx, p)
        "toggle" -> toggle(ctx, p)
        "notify" -> notify(ctx, p)
        else -> Res(false, "أكشن مش معروف: ${p.action}")
    }

    // ---------- منع التكرار ----------

    private const val DEDUPE_WINDOW_MS = 10 * 60_000L

    private fun dedupeKey(p: Planner.Plan): String? = when (p.action) {
        "set_alarm" -> "alarm|${p.hour}:${p.minute.coerceAtLeast(0)}"
        "set_timer" -> "timer|${timerSeconds(p)}"
        "reminder" -> "reminder|${p.title.ifBlank { p.text }}|${p.hour}:${p.minute}"
        "send_sms" -> "sms|${p.number.ifBlank { p.contact }}|${p.text.take(40)}"
        "call" -> "call|${p.number.ifBlank { p.contact }}"
        "notify" -> "notify|${p.title}|${p.text.take(40)}"
        else -> null
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("toma_direct", Context.MODE_PRIVATE)

    private fun isRepeat(ctx: Context, key: String): Boolean {
        val stored = prefs(ctx).getString("last_key", "").orEmpty()
        val at = prefs(ctx).getLong("last_at", 0L)
        return stored == key && System.currentTimeMillis() - at < DEDUPE_WINDOW_MS
    }

    private fun remember(ctx: Context, key: String) {
        prefs(ctx).edit().putString("last_key", key)
            .putLong("last_at", System.currentTimeMillis()).apply()
    }

    private fun repeatSay(p: Planner.Plan): String = when (p.action) {
        "set_alarm" -> "المنبه ${hhm(p.hour, p.minute)} متظبط قبل كده — مش هضيفه تاني"
        "set_timer" -> "المؤقت شغال من شوية — مش هشغله تاني"
        "reminder" -> "التذكير ده موجود من شوية — مش هضيفه تاني"
        "send_sms" -> "الرسالة دي اتبعتت من شوية — مش هبعتها تاني"
        "call" -> "لسه اتصلت بيه من شوية — مش هعيد"
        "notify" -> "الإشعار ده اتحط من شوية"
        else -> "اتعمل قبل كده من شوية"
    }

    // ---------- قراءة الحقيقة من النظام ----------

    private fun normDigits(s: String): String {
        val sb = StringBuilder(s.length)
        for (ch in s) {
            sb.append(
                when (ch) {
                    in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                    in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                    else -> ch
                }
            )
        }
        return sb.toString()
    }

    private fun hhm(h: Int, m: Int): String = "$h:${m.toString().padStart(2, '0')}"

    /** اللي النظام بيقوله عن أقرب منبه: نص الإعدادات + وقت الـAlarmManager. */
    private fun readNextAlarm(ctx: Context): Triple<String, Long, String> {
        val formatted = runCatching {
            Settings.System.getString(ctx.contentResolver, Settings.System.NEXT_ALARM_FORMATTED).orEmpty()
        }.getOrDefault("")
        val am = ctx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        val info = runCatching { am?.nextAlarmClock }.getOrNull()
        val trigger = info?.triggerTime ?: 0L
        val who = runCatching { info?.showIntent?.creatorPackage.orEmpty() }.getOrDefault("")
        return Triple(formatted, trigger, who)
    }

    /**
     * 1 = المنبه موجود، 0 = مش قادر أتأكد، -1 = متأكد إنه مش موجود.
     * -1 بتتحسب بس لما «أقرب منبه» يبقى بعد الوقت المطلوب — ساعتها لو المطلوب
     * كان موجود كان هو اللي جاي.
     */
    private fun alarmState(ctx: Context, hour: Int, minute: Int): Int {
        val (formatted, trigger, _) = readNextAlarm(ctx)
        val txt = normDigits(formatted)
        val nums = Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").findAll(txt).map {
            it.groupValues[1].toInt() to it.groupValues[2].toInt()
        }.toList()
        val textHit = nums.any { (h, m) -> m == minute && (h == hour || (h % 12) == (hour % 12) && h in 1..12) }
        var clockHit = false
        if (trigger > 0) {
            val c = Calendar.getInstance().apply { timeInMillis = trigger }
            clockHit = c.get(Calendar.MINUTE) == minute &&
                (c.get(Calendar.HOUR_OF_DAY) == hour || c.get(Calendar.HOUR) % 12 == hour % 12)
        }
        if (textHit || clockHit) return 1
        // الوقت المطلوب كـepoch (المرة الجاية)
        val want = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            if (timeInMillis <= System.currentTimeMillis()) add(Calendar.DAY_OF_YEAR, 1)
        }.timeInMillis
        val state = if (trigger in 1 until want) -1 else 0
        TomaLog.line("NEXTV", "alarm-state", "want=${hhm(hour, minute)} | next=$trigger | settings='${txt.take(30)}' | state=$state")
        return state
    }

    /** بيشوف هل المنبه المطلوب ظاهر فعلًا في النظام. */
    private fun alarmVisible(ctx: Context, hour: Int, minute: Int): Boolean {
        val (formatted, trigger, _) = readNextAlarm(ctx)
        val txt = normDigits(formatted)
        val nums = Regex("(\\d{1,2})\\s*[:.]\\s*(\\d{2})").findAll(txt).map {
            it.groupValues[1].toInt() to it.groupValues[2].toInt()
        }.toList()
        val textHit = nums.any { (h, m) -> m == minute && (h == hour || (h % 12) == (hour % 12) && h in 1..12) }
        var clockHit = false
        if (trigger > 0) {
            val c = Calendar.getInstance().apply { timeInMillis = trigger }
            clockHit = c.get(Calendar.MINUTE) == minute &&
                (c.get(Calendar.HOUR_OF_DAY) == hour || c.get(Calendar.HOUR) % 12 == hour % 12)
        }
        TomaLog.line("NEXTV", "alarm", "want=${hhm(hour, minute)} | settings='${txt.take(40)}' | trigger=$trigger | text=$textHit | clock=$clockHit")
        return textHit || clockHit
    }

    private fun timerSeconds(p: Planner.Plan): Int {
        var secs = p.seconds
        if (secs <= 0 && p.minute > 0) secs = p.minute * 60
        if (secs <= 0 && p.hour > 0) secs = p.hour * 3600
        return secs
    }

    // ---------- الإذونات ----------

    private fun has(ctx: Context, perm: String): Boolean =
        runCatching { ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED }.getOrDefault(false)

    private fun permName(perm: String): String = when (perm) {
        Manifest.permission.CALL_PHONE -> "المكالمات"
        Manifest.permission.SEND_SMS -> "الرسائل"
        Manifest.permission.READ_CONTACTS -> "جهات الاتصال"
        Manifest.permission.POST_NOTIFICATIONS -> "الإشعارات"
        Manifest.permission.BLUETOOTH_CONNECT -> "البلوتوث"
        Manifest.permission.RECORD_AUDIO -> "المايك"
        else -> perm.substringAfterLast('.')
    }

    /** بيطلب الإذن من الشاشة (الأندرويد مايفتحش طلب إذن من خدمة)، وبيرجّع رسالة لو ناقص. */
    private fun need(ctx: Context, perm: String): Res? {
        if (has(ctx, perm)) return null
        runCatching {
            ctx.startActivity(
                Intent(ctx, MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    putExtra("perm", perm)
                }
            )
        }.onFailure { TomaLog.line("PERM", "open-failed", "${it.message ?: ""}") }
        TomaLog.line("PERM", "missing", perm)
        return Res(false, "محتاج إذن ${permName(perm)} — فتحت لك الطلب، وافق وجرّب تاني")
    }

    /** هل فيه تطبيق فعلاً بياخد الإنتنت ده؟ (أندرويد 11+ محتاج queries في المانيفست) */
    private fun canResolve(ctx: Context, i: Intent): Boolean = runCatching {
        ctx.packageManager.queryIntentActivities(i, 0).isNotEmpty()
    }.getOrDefault(false)

    private fun open(ctx: Context, intent: Intent): Boolean =
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        }.getOrElse {
            TomaLog.line("DIRECT", "intent-failed", "${it.javaClass.simpleName}: ${it.message ?: ""}".take(140))
            false
        }

    // ---------- المنبه ----------

    /** وقت المنبه ظهر في قايمة الجهاز؟ بنستنى شوية لأن الساعة بتكتب بعد ما تتقفل. */
    private fun waitAlarm(ctx: Context, h: Int, m: Int, tries: Int): Boolean {
        for (i in 0 until tries) {
            if (i > 0) Thread.sleep(400)
            if (alarmState(ctx, h, m) == 1) return true
        }
        return false
    }

    private fun svc() = com.tamer.toma.access.TomaAccessibilityService.instance

    /** بيدوس على أول عنصر ظاهر عليه واحد من الأسماء دي. */
    private fun tapLabel(vararg labels: String): String? {
        val s = svc() ?: return null
        val els = runCatching { s.dumpScreen() }.getOrDefault(emptyList())
        val hit = els.firstOrNull { e ->
            e.clickable && labels.any { e.label.contains(it, ignoreCase = true) }
        } ?: return null
        TomaLog.line("ALARMUI", "tap", "label=${hit.label.take(30)} | index=${hit.index}")
        return if (runCatching { s.tapElement(hit.index) }.getOrDefault(false)) hit.label else null
    }

    private fun setAlarm(ctx: Context, p: Planner.Plan): Res {
        val h = p.hour
        val m = p.minute.coerceAtLeast(0)
        if (h < 0 || h > 23) return Res(false, "محتاج أعرف الساعة كام (0-23) عشان أضبط المنبه")
        val label = p.label.ifBlank { p.title }.ifBlank { "منبه من تومة" }
        val base = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
        }
        val resolvable = canResolve(ctx, base)
        TomaLog.line("NEXTV", "alarm-resolve", "canResolve=$resolvable | pkg=${foregroundPkg()}")
        if (!resolvable) {
            return Res(false, "مفيش تطبيق على الجهاز بياخد أمر المنبه — أندرويد مش شايف ساعة ترد على الطلب ده")
        }
        // نفس طريقة 0.16.0: طلب صامت، وبعده قراءة القايمة عشان مانكدبش
        if (!open(ctx, Intent(base).putExtra(AlarmClock.EXTRA_SKIP_UI, true))) {
            return Res(false, "مفيش تطبيق منبه على الجهاز ياخد الأمر")
        }
        if (waitAlarm(ctx, h, m, 6)) {
            return Res(true, "ظبطت منبه ${hhm(h, m)} — والجهاز أكّده في قايمة المنبهات")
        }
        // مش ظاهر: بنفتح المحرر على نفس الوقت بدل ما نقول تم
        val editor = Intent(base).putExtra(AlarmClock.EXTRA_SKIP_UI, false)
        val fg = foregroundPkg()
        val clockAlreadyOpen = fg.contains("clock") || fg.contains("deskclock")
        val opened = if (clockAlreadyOpen) true else open(ctx, editor)
        TomaLog.line("NEXTV", "alarm-editor", "fg=$fg | clockOpen=$clockAlreadyOpen | opened=$opened")
        val state = alarmState(ctx, h, m)
        val notFound = state == -1
        return if (opened) Res(
            false,
            if (notFound) "أندرويد قبل الطلب بس مش لاقي منبه ${hhm(h, m)} في القايمة — فتحت لك ساعة الجهاز على ${hhm(h, m)}، دوس حفظ"
            else "أندرويد قبل الطلب ومش قادر أأكد إن منبه ${hhm(h, m)} اتسجل — فتحت لك ساعة الجهاز على ${hhm(h, m)}، دوس حفظ"
        ) else Res(
            false,
            if (notFound) "أندرويد قبل الطلب بس مش لاقي منبه ${hhm(h, m)} في القايمة"
            else "أندرويد قبل الطلب ومش قادر أأكد إن منبه ${hhm(h, m)} اتسجل — افتح الساعة وشوف"
        )
    }

    // ---------- المؤقت ----------

    private fun setTimer(ctx: Context, p: Planner.Plan): Res {
        val secs = timerSeconds(p)
        if (secs <= 0) return Res(false, "محتاج أعرف المؤقت كام ثانية/دقيقة")
        val label = p.label.ifBlank { p.title }.ifBlank { "مؤقت من تومة" }
        val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, secs)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val resolvable = canResolve(ctx, i)
        TomaLog.line("NEXTV", "timer-resolve", "canResolve=$resolvable")
        if (!resolvable) return Res(false, "مفيش تطبيق على الجهاز بياخد أمر المؤقت")
        if (!open(ctx, i)) return Res(false, "مفيش تطبيق مؤقت على الجهاز ياخد الأمر")
        val human = if (secs % 60 == 0) "${secs / 60} دقيقة" else "$secs ثانية"

        // المؤقت مش بيظهر في أي API مقروء — بنتأكد بس لو الساعة قدامنا
        val onClock = foregroundLooksLikeClock(ctx)
        if (onClock) {
            Thread.sleep(1200)
            val screen = dumpForeground(ctx)
            val hit = screen.contains("$secs") || screen.contains(human.take(3))
            TomaLog.line("NEXTV", "timer", "secs=$secs | onClock=true | hit=$hit")
            return if (hit) Res(true, "شغّلت مؤقت $human — وشوفته على الساعة")
            else Res(false, "قبلت الأمر بس مش لاقي المؤقت على شاشة الساعة — بص على الساعة")
        }
        TomaLog.line("NEXTV", "timer", "secs=$secs | onClock=false | unverified")
        return Res(true, "شغّلت مؤقت $human — أندرويد مش بيسمحلي أقراه من بره، لو مش باين في الساعة قولي")
    }

    private fun foregroundLooksLikeClock(ctx: Context): Boolean {
        val pkg = foregroundPkg()
        return pkg.contains("clock") || pkg.contains("deskclock") || pkg.contains("clockpackage")
    }

    private fun foregroundPkg(): String =
        runCatching { com.tamer.toma.access.TomaAccessibilityService.instance?.currentPackage().orEmpty() }
            .getOrDefault("")

    private fun dumpForeground(ctx: Context): String = runCatching {
        com.tamer.toma.access.TomaAccessibilityService.instance?.dumpScreen()
            ?.joinToString(" ") { it.label } ?: ""
    }.getOrDefault("")

    // ---------- التذكير ----------

    private fun reminder(ctx: Context, p: Planner.Plan): Res {
        val title = p.title.ifBlank { p.text }.ifBlank { p.label }.ifBlank { "تذكير من تومة" }
        val cal = Calendar.getInstance()
        val h = p.hour
        val m = p.minute.coerceAtLeast(0)
        if (h in 0..23) {
            cal.set(Calendar.HOUR_OF_DAY, h)
            cal.set(Calendar.MINUTE, m)
            cal.set(Calendar.SECOND, 0)
            if (cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        } else {
            cal.add(Calendar.HOUR_OF_DAY, 1)
        }
        val begin = cal.timeInMillis
        val i = Intent(Intent.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.Events.DESCRIPTION, "من تومة")
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 15 * 60_000L)
            putExtra(CalendarContract.Events.HAS_ALARM, true)
            putExtra(CalendarContract.Reminders.MINUTES, 0)
        }
        val ok = open(ctx, i)
        val whenTxt = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("ar", "EG")).format(cal.time)
        // محرر التقويم بيفتح جاهز — الحفظ بضغطة من تامر، ومش بندّعي إنه اتحفظ
        return if (ok) Res(true, "فتحت التقويم على «$title» الساعة $whenTxt — دوس حفظ وخلاص")
        else Res(false, "مفيش تطبيق تقويم على الجهاز")
    }

    // ---------- المكالمة والرسالة ----------

    /** آخر اقتراحات لما الاسم ما يتلاقاش — بتتعرض في الرد بدل «مش لاقي» وخلاص. */
    @Volatile private var suggestions: List<String> = emptyList()

    /** أكتر من حد اتطابق بنفس الطبقة — بنسأل بدل ما نخمّن. */
    @Volatile private var ambiguous: List<String> = emptyList()

    /** توحيد الاسم: من غير إيموجي ولا تشكيل، وألف ويا وتاء مربوطة متساويين. */
    private fun normName(s: String): String {
        val t = StringBuilder()
        for (ch in s.lowercase()) {
            when {
                ch in '\u064B'..'\u065F' -> Unit                 // تشكيل
                ch == '\u0640' -> Unit                             // تطويل
                ch == 'أ' || ch == 'إ' || ch == 'آ' -> t.append('ا')
                ch == 'ى' -> t.append('ي')
                ch == 'ة' -> t.append('ه')
                ch.isLetterOrDigit() || ch == ' ' -> t.append(ch)
                else -> t.append(' ')                               // إيموجي ورموز
            }
        }
        return t.toString().replace(Regex("\\s+"), " ").trim()
    }

    private fun allContacts(ctx: Context): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            ctx.contentResolver.query(
                ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext() && out.size < 3000) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val num = c.getString(1)?.filter { it.isDigit() || it == '+' }.orEmpty()
                    if (name.isNotEmpty() && num.length >= 5) out.add(name to num)
                }
            }
        }.onFailure { TomaLog.line("CONTACTS", "query-failed", "${it.message ?: ""}") }
        return out
    }

    private fun resolveNumber(ctx: Context, p: Planner.Plan): Pair<String, Boolean>? {
        // الاسم هو الأساس: «اتصل بعلي زكريا 2» كان بياخد «2» كرقم ويدوّر بيه
        // على جهة اتصال اسمها «2» — وده اتصال بحد غريب
        val raw = p.contact.trim().ifEmpty { p.number.trim() }
        if (raw.isEmpty()) return null
        val digits = raw.filter { it.isDigit() || it == '+' }
        if (p.contact.isBlank() && digits.length >= 5) return digits to true
        // استعلام من حرف/رقم واحد مابيدوّرش في جهات الاتصال خالص
        if (TomaNames.normalize(raw).count { it.isLetter() } < 2) {
            TomaLog.line("CONTACT", "refuse-short", "q='$raw'")
            return null
        }
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return raw to false

        val all = allContacts(ctx)
        val people = all.map { TomaNames.Person(it.first, it.second) }

        // ١) تطابق تام بعد التطبيع (ومعاه كلمات القرابة) — من غير أي تخمين
        when (val m = TomaNames.instant(raw, people)) {
            is TomaNames.Match.One -> {
                TomaLog.line("CONTACT", "hit", "tier=${m.tier} | variant='${m.variant}' | '${m.name}' → ${m.number}")
                return m.number to true
            }
            is TomaNames.Match.Many -> {
                ambiguous = m.names
                TomaLog.line("CONTACT", "ambiguous", "tier=${m.tier} | q='$raw' | names=${m.names.take(3)}")
                return null
            }
            TomaNames.Match.None -> {}
        }

        // ٢) بحث أندرويد المباشر — زي ما كان، بعد الطبقة الفورية
        val uri = Uri.withAppendedPath(
            ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI,
            Uri.encode(raw)
        )
        runCatching {
            ctx.contentResolver.query(
                uri,
                arrayOf(ContactsContract.CommonDataKinds.Phone.NUMBER),
                null, null, null
            )?.use { c ->
                if (c.moveToFirst()) {
                    val num = c.getString(0)?.filter { it.isDigit() || it == '+' }
                    if (!num.isNullOrBlank()) {
                        TomaLog.line("CONTACT", "hit", "tier=android-filter | q='$raw' → $num")
                        return num to true
                    }
                }
            }
        }.onFailure { TomaLog.line("CONTACTS", "filter-failed", "${it.message ?: ""}") }

        // ٣) طبقات التسامح: هيكل الحروف (أحمد = Ahmed) وبعدها الاحتواء
        when (val m = TomaNames.resolve(raw, people)) {
            is TomaNames.Match.One -> {
                TomaLog.line("CONTACT", "hit", "tier=${m.tier} | variant='${m.variant}' | '${m.name}' → ${m.number}")
                return m.number to true
            }
            is TomaNames.Match.Many -> {
                ambiguous = m.names
                TomaLog.line("CONTACT", "ambiguous", "tier=${m.tier} | q='$raw' | names=${m.names.take(3)}")
                return null
            }
            TomaNames.Match.None -> {}
        }

        suggestions = all.map { it.first }.distinct().take(3)
        TomaLog.line(
            "CONTACT", "miss",
            "q='$raw' | norm='${TomaNames.normalize(raw)}' | skel='${TomaNames.skeleton(raw)}' | " +
                "total=${all.size} | near=$suggestions"
        )
        return raw to false
    }

    /** سؤال الاختيار لما يبقى فيه أكتر من حد بنفس الاسم. */
    private fun askWhich(question: String): String {
        val names = ambiguous.distinct().take(3).joinToString("، ")
        return "في أكتر من حد بالاسم ده: $names — $question؟"
    }

    private fun call(ctx: Context, p: Planner.Plan): Res {
        ambiguous = emptyList()
        val found = resolveNumber(ctx, p)
        if (ambiguous.isNotEmpty()) return Res(false, askWhich("أكلم مين"))
        val f = found ?: return Res(false, "محتاج رقم أو اسم حد أتصل بيه")
        val (num, resolved) = f
        if (!resolved && num.any { it.isLetter() }) {
            need(ctx, Manifest.permission.READ_CONTACTS)?.let { return it }
            val near = suggestions.joinToString("، ")
            return Res(
                false,
                if (near.isBlank()) "مش لاقي «$num» في جهات الاتصال"
                else "مش لاقي «$num» في جهات الاتصال — أقرب أسماء: $near"
            )
        }
        need(ctx, Manifest.permission.CALL_PHONE)?.let { return it }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val before = runCatching { am?.mode }.getOrDefault(AudioManager.MODE_NORMAL)
        if (!open(ctx, Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(num)}")))) {
            return Res(false, "مقدرتش أفتح المكالمة على $num")
        }
        // بنستنى نشوف المكالمة بدأت فعلًا
        var started = false
        for (i in 0 until 5) {
            Thread.sleep(500)
            val mode = runCatching { am?.mode }.getOrDefault(AudioManager.MODE_NORMAL)
            if (mode == AudioManager.MODE_IN_CALL || mode == AudioManager.MODE_IN_COMMUNICATION) {
                started = true
                break
            }
        }
        TomaLog.line("NEXTV", "call", "num=$num | before=$before | started=$started")
        return if (started) Res(true, "المكالمة بـ$num بدأت")
        else Res(false, "طلبت مكالمة $num بس مش شايف إنها بدأت — بص على شاشة المكالمات")
    }

    @Suppress("DEPRECATION")
    private fun sendSms(ctx: Context, p: Planner.Plan): Res {
        val text = p.text.ifBlank { p.title }
        if (text.isBlank()) return Res(false, "محتاج نص الرسالة")
        ambiguous = emptyList()
        val found = resolveNumber(ctx, p)
        if (ambiguous.isNotEmpty()) return Res(false, askWhich("أبعت لمين"))
        val f = found ?: return Res(false, "محتاج رقم أو اسم حد أبعتله")
        val (num, resolved) = f
        if (!resolved && num.any { it.isLetter() }) {
            need(ctx, Manifest.permission.READ_CONTACTS)?.let { return it }
            val near = suggestions.joinToString("، ")
            return Res(
                false,
                if (near.isBlank()) "مش لاقي «$num» في جهات الاتصال"
                else "مش لاقي «$num» في جهات الاتصال — أقرب أسماء: $near"
            )
        }
        need(ctx, Manifest.permission.SEND_SMS)?.let { return it }

        val latch = CountDownLatch(1)
        val code = AtomicInteger(-99)
        val action = "com.tamer.toma.SMS_SENT"
        val recv = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, i: Intent?) {
                code.set(resultCode)
                latch.countDown()
            }
        }
        val registered = runCatching {
            if (Build.VERSION.SDK_INT >= 33) {
                ctx.registerReceiver(recv, IntentFilter(action), Context.RECEIVER_NOT_EXPORTED)
            } else {
                ctx.registerReceiver(recv, IntentFilter(action))
            }
            true
        }.getOrDefault(false)

        val outcome = runCatching {
            val sms = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java)
            else SmsManager.getDefault()
            val pi = android.app.PendingIntent.getBroadcast(
                ctx, 9001, Intent(action).setPackage(ctx.packageName),
                android.app.PendingIntent.FLAG_IMMUTABLE
            )
            val parts = sms.divideMessage(text)
            if (parts.size > 1) {
                val sentIntents = ArrayList<android.app.PendingIntent>(parts.size)
                repeat(parts.size) { sentIntents.add(pi) }
                sms.sendMultipartTextMessage(num, null, parts, sentIntents, null)
            } else {
                sms.sendTextMessage(num, null, text, pi, null)
            }
            true
        }.getOrElse {
            TomaLog.line("DIRECT", "sms-failed", "${it.message ?: it.javaClass.simpleName}")
            false
        }
        if (!outcome) {
            if (registered) runCatching { ctx.unregisterReceiver(recv) }
            return Res(false, "تطبيق الرسائل رفض الإرسال لـ$num")
        }
        val got = runCatching { latch.await(8, TimeUnit.SECONDS) }.getOrDefault(false)
        if (registered) runCatching { ctx.unregisterReceiver(recv) }
        val sent = got && code.get() == android.app.Activity.RESULT_OK
        TomaLog.line("NEXTV", "sms", "num=$num | got=$got | code=${code.get()} | sent=$sent")
        return if (sent) Res(true, "الرسالة اتبعتت لـ$num والجهاز أكّد الإرسال")
        else Res(false, "الرسالة ما اتبعتتش لـ$num — الجهاز مردّش بتأكيد الإرسال")
    }

    // ---------- الرابط والميديا ----------

    /**
     * دومين → التطبيق اللي المفروض يفتحه. التطبيق بيتقدّم على المتصفح،
     * ولو مش متثبت أو رفض الرابط بنرجع للمتصفح.
     */
    private val DOMAIN_APP = listOf(
        "facebook.com" to "com.facebook.katana",
        "fb.com" to "com.facebook.katana",
        "youtube.com" to "com.google.android.youtube",
        "youtu.be" to "com.google.android.youtube",
        "play.google.com" to "com.android.vending",
        "amazon." to "com.amazon.mShop.android.shopping",
        "spotify.com" to "com.spotify.music",
        "netflix.com" to "com.netflix.mediaclient",
        "google.com/maps" to "com.google.android.apps.maps",
        "maps.google.com" to "com.google.android.apps.maps",
        "goo.gl/maps" to "com.google.android.apps.maps",
        "instagram.com" to "com.instagram.android"
    )

    private fun openUrl(ctx: Context, p: Planner.Plan): Res {
        var url = p.url.ifBlank { p.text }.trim()
        if (url.isEmpty()) return Res(false, "محتاج الرابط")
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        // ١) التطبيق الأول لو الدومين معروف: ACTION_VIEW مقصود على الباكدج
        val target = DOMAIN_APP.firstOrNull { url.contains(it.first, true) }?.second
        if (target != null) {
            val installed = runCatching { ctx.packageManager.getPackageInfo(target, 0) }.isSuccess
            if (!installed) {
                TomaLog.line("NEXTV", "app-first", "url=$url | pkg=$target | مش متثبت — متصفح")
            } else {
                val appIntent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                    setPackage(target)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                val fired = open(ctx, appIntent)
                TomaLog.line("NEXTV", "app-first", "url=$url | pkg=$target | fired=$fired")
                if (fired) {
                    // الإثبات: الباكدج اللي قدام بقى هو المتوقع
                    for (i in 0 until 4) {
                        Thread.sleep(400)
                        if (foregroundPkg() == target) {
                            TomaLog.line("NEXTV", "url", "url=$url | app=$target | ${(i + 1) * 400}ms")
                            return Res(true, "فتحت الرابط في ${target.substringAfterLast('.')}")
                        }
                    }
                    TomaLog.line("NEXTV", "app-first", "url=$url | pkg=$target | ماجاش للمقدمة — متصفح")
                }
            }
        }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
        val handler = runCatching { ctx.packageManager.resolveActivity(intent, 0) }.getOrNull()
        TomaLog.line("NEXTV", "url-resolve", "url=$url | handler=${handler?.activityInfo?.packageName ?: "none"}")
        if (handler == null) return Res(false, "مفيش تطبيق على الجهاز يفتح الرابط ده")
        val before = foregroundPkg()
        val serialBefore = com.tamer.toma.access.TomaAccessibilityService.instance?.windowSerial ?: 0L
        // بصمة محتوى الشاشة: نفس التطبيق ممكن يحدّث النتايج من غير ما الباكدج أو النافذة يتغيروا
        val fpBefore = screenFingerprint()
        val fired = open(ctx, intent)
        TomaLog.line("NEXTV", "url-fired", "url=$url | fired=$fired | before=$before")
        if (!fired) return Res(false, "مقدرتش أفتح الرابط — أندرويد رفض الطلب")
        // المتصفح بياخد وقت يفتح، والباكدج ممكن يفضل زي ما هو لو المتصفح كان مفتوح
        for (i in 0 until 5) {
            Thread.sleep(500)
            val now = foregroundPkg()
            if (now.isNotEmpty() && now != before) {
                TomaLog.line("NEXTV", "url", "url=$url | after=$now | ${(i + 1) * 500}ms")
                return Res(true, "فتحت الرابط في ${now.substringAfterLast('.')}")
            }
        }
        // نفس التطبيق ممكن يفتح نافذة جديدة (زي تطبيق أمازون وهو قدام):
        // بنشوف النافذة نفسها اتغيّرت ولا الشاشة زي ما هي بالحرف
        val serialAfter = com.tamer.toma.access.TomaAccessibilityService.instance?.windowSerial ?: 0L
        if (serialAfter != serialBefore) {
            TomaLog.line("NEXTV", "url", "url=$url | same-pkg | new-window")
            return Res(true, "فتحت الرابط جوه ${foregroundPkg().substringAfterLast('.')}")
        }
        TomaLog.line("NEXTV", "url", "url=$url | after=${foregroundPkg()} | unchanged")
        // نفس التطبيق ونفس النافذة: نشوف المحتوى نفسه اتغيّر ولا لأ (بحد أقصى ١.٥ ثانية)
        val until = System.currentTimeMillis() + 1500
        while (System.currentTimeMillis() < until) {
            Thread.sleep(250)
            if (screenFingerprint() != fpBefore) {
                TomaLog.line("NEXTV", "url", "url=$url | same-pkg | content-changed")
                return Res(true, "فتحت الرابط جوه ${foregroundPkg().substringAfterLast('.')}")
            }
        }
        // المحتوى زي ما هو بعد الانتظار: ده فشل تنقّل، ولازم يوقف السلسلة مش يكمّل عليها
        TomaLog.line("NEXTV", "url", "url=$url | same-pkg | content-same")
        return Res(false, "الرابط ما فتحش — الشاشة زي ما هي، فوقفت")
    }

    /** بصمة محتوى الشاشة: عدد العناصر + هاش الأسماء الظاهرة. */
    private fun screenFingerprint(): Int {
        val svc = com.tamer.toma.access.TomaAccessibilityService.instance ?: return 0
        val els = runCatching { svc.dumpScreen() }.getOrDefault(emptyList())
        val labels = els.take(40).joinToString("|") { it.label.take(20) }
        return (els.size * 31) + labels.hashCode()
    }

    private fun media(ctx: Context, p: Planner.Plan): Res {
        val what = (p.mediaAction.ifBlank { p.target.ifBlank { p.text } }).trim().lowercase()
        val code = when {
            what.contains("next") || what.contains("تالي") || what.contains("التالي") -> KeyEvent.KEYCODE_MEDIA_NEXT
            what.contains("prev") || what.contains("سابق") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            what.contains("pause") || what.contains("stop") || what.contains("وقف") || what.contains("إيقاف") -> KeyEvent.KEYCODE_MEDIA_PAUSE
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val wasPlaying = runCatching { am?.isMusicActive }.getOrNull() == true
        val sent = runCatching {
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            true
        }.getOrDefault(false)
        if (!sent) return Res(false, "مقدرتش أوصّل للميديا")
        Thread.sleep(900)
        val nowPlaying = runCatching { am?.isMusicActive }.getOrNull() == true
        TomaLog.line("NEXTV", "media", "code=$code | before=$wasPlaying | after=$nowPlaying")
        return when {
            code == KeyEvent.KEYCODE_MEDIA_NEXT || code == KeyEvent.KEYCODE_MEDIA_PREVIOUS ->
                Res(true, if (code == KeyEvent.KEYCODE_MEDIA_NEXT) "بعتّ اللي بعده" else "بعتّ اللي قبله")
            nowPlaying != wasPlaying ->
                Res(true, if (nowPlaying) "شغّلت الصوت" else "وقفت الصوت")
            else -> Res(false, "بعتت الأمر للميديا بس الصوت ما اتغيرش — مفيش حاجة شغالة غالبًا")
        }
    }

    // ---------- المفاتيح ----------

    @Volatile private var torchOn = false

    private fun toggle(ctx: Context, p: Planner.Plan): Res {
        val t = p.target.ifBlank { p.text }.trim().lowercase()
        return when {
            t.contains("wifi") || t.contains("واي") || t.contains("وايفاي") -> wifi(ctx, p)
            t.contains("blue") || t.contains("بلوتو") -> bluetooth(ctx, p)
            t.contains("bright") || t.contains("سطوع") || t.contains("نور") -> brightness(ctx, p)
            t.contains("torch") || t.contains("flash") || t.contains("كشاف") || t.contains("فلاش") -> torch(ctx, p)
            else -> Res(false, "مش عارف أفتح/أقفل إيه بالظبط — واي فاي ولا بلوتوث ولا سطوع ولا كشاف؟")
        }
    }

    private fun wifi(ctx: Context, p: Planner.Plan): Res {
        val wantOn = !(p.text.contains("قفل") || p.text.contains("off") || p.text.contains("اقفل"))
        val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val before = runCatching { wm?.isWifiEnabled }.getOrNull() == true
        if (before == wantOn) return Res(true, if (wantOn) "الواي فاي مفتوح أصلًا" else "الواي فاي مقفول أصلًا")
        val done = runCatching { wm?.setWifiEnabled(wantOn) }.getOrNull() == true
        if (done) {
            Thread.sleep(1200)
            val after = runCatching { wm?.isWifiEnabled }.getOrNull() == true
            TomaLog.line("NEXTV", "wifi", "want=$wantOn | after=$after")
            if (after == wantOn) return Res(true, if (wantOn) "فتحت الواي فاي" else "قفلت الواي فاي")
        }
        val ok = open(ctx, Intent(Settings.Panel.ACTION_WIFI))
        TomaLog.line("NEXTV", "wifi", "want=$wantOn | setEnabled=false | panel=$ok")
        return if (ok) Res(false, "أندرويد مش بيسمحلي أفتح الواي فاي لوحدي — فتحت لك لوحة الواي فاي، دوس عليها")
        else Res(false, "مقدرتش أفتح الواي فاي ولا لوحته")
    }

    private fun bluetooth(ctx: Context, p: Planner.Plan): Res {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return Res(false, "الجهاز مافيهوش بلوتوث")
        if (Build.VERSION.SDK_INT >= 31) need(ctx, Manifest.permission.BLUETOOTH_CONNECT)?.let { return it }
        val raw = p.text.lowercase()
        val wantOff = raw.contains("قفل") || raw.contains("اقفل") || raw.contains("off") || raw.contains("disable")
        val wantOn = raw.contains("فتح") || raw.contains("افتح") || raw.contains("شغل") || raw.contains("on") || raw.contains("enable")
        val on = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (wantOff && !on) return Res(true, "البلوتوث مقفول أصلًا")
        if (wantOn && on) return Res(true, "البلوتوث مفتوح أصلًا")
        if (on) {
            val off = runCatching { adapter.disable() }.getOrDefault(false)
            Thread.sleep(800)
            val after = runCatching { adapter.isEnabled }.getOrDefault(true)
            TomaLog.line("NEXTV", "bluetooth", "disable=$off | after=$after")
            return if (!after) Res(true, "قفلت البلوتوث") else Res(false, "أندرويد رفض يقفل البلوتوث — اقفله من الإعدادات")
        }
        val ok = open(ctx, Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        return if (ok) Res(true, "طلبت من أندرويد يفتح البلوتوث — وافق على الطلب اللي ظهر")
        else Res(false, "مقدرتش أطلب تشغيل البلوتوث")
    }

    private fun brightness(ctx: Context, p: Planner.Plan): Res {
        if (!Settings.System.canWrite(ctx)) {
            val ok = open(
                ctx,
                Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            )
            return if (ok) Res(false, "محتاج إذن «تعديل الإعدادات» للسطوع — فتحت لك الشاشة، فعّله وجرّب تاني")
            else Res(false, "مقدرتش أفتح إذن تعديل الإعدادات")
        }
        val raw = p.text.ifBlank { p.target }
        val nums = raw.filter { it.isDigit() }
        val pct = when {
            raw.contains("أعلى") || raw.contains("اعلى") || raw.contains("max") -> 100
            nums.isNotEmpty() -> nums.toInt().coerceIn(1, 100)
            else -> 60
        }
        val value = (pct * 255 / 100).coerceIn(1, 255)
        val wrote = runCatching {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
        }.getOrDefault(false)
        val after = runCatching {
            Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, -1)
        }.getOrDefault(-1)
        TomaLog.line("NEXTV", "brightness", "wrote=$wrote | want=$value | after=$after")
        return if (after == value) Res(true, "خليت السطوع $pct% — والجهاز أكّده")
        else Res(false, "حاولت أعدّل السطوع لـ$pct% بس القيمة اللي في الجهاز $after")
    }

    private fun torch(ctx: Context, p: Planner.Plan): Res {
        return runCatching {
            val cm = ctx.getSystemService(Context.CAMERA_SERVICE) as CameraManager
            val id = cm.cameraIdList.firstOrNull {
                cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
            } ?: return Res(false, "الجهاز مافيهوش كشاف")
            val want = when {
                p.text.contains("قفل") || p.text.contains("off") || p.text.contains("اقفل") -> false
                p.text.contains("فتح") || p.text.contains("شغل") || p.text.contains("on") -> true
                else -> !torchOn
            }
            val seen = AtomicBoolean(false)
            val latch = CountDownLatch(1)
            val cb = object : CameraManager.TorchCallback() {
                override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                    if (cameraId == id) {
                        seen.set(enabled)
                        latch.countDown()
                    }
                }
            }
            cm.registerTorchCallback(cb, android.os.Handler(android.os.Looper.getMainLooper()))
            cm.setTorchMode(id, want)
            val got = latch.await(2, TimeUnit.SECONDS)
            runCatching { cm.unregisterTorchCallback(cb) }
            val actual = got && seen.get() == want
            TomaLog.line("NEXTV", "torch", "want=$want | got=$got | seen=${seen.get()} | actual=$actual")
            if (actual) {
                torchOn = want
                Res(true, if (want) "فتحت الكشاف — والجهاز أكّده" else "قفلت الكشاف — والجهاز أكّده")
            } else {
                Res(false, "الكشاف مش راضي يتغير — يمكن الكاميرا مشغولة في تطبيق تاني")
            }
        }.getOrElse {
            Res(false, "الكشاف مش راضي: ${(it.message ?: it.javaClass.simpleName).take(60)}")
        }
    }

    // ---------- الإشعار ----------

    private const val CHANNEL = "toma_notes"

    private fun notify(ctx: Context, p: Planner.Plan): Res {
        if (Build.VERSION.SDK_INT >= 33) {
            need(ctx, Manifest.permission.POST_NOTIFICATIONS)?.let { return it }
        }
        val title = p.title.ifBlank { "تومة" }
        val text = p.text.ifBlank { p.say }.ifBlank { "إشعار من تومة" }
        val id = ((System.currentTimeMillis() / 1000) % 100000).toInt()
        val posted = runCatching {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(
                    NotificationChannel(CHANNEL, "تنبيهات تومة", NotificationManager.IMPORTANCE_DEFAULT)
                )
            }
            val n: Notification = Notification.Builder(ctx, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(Notification.BigTextStyle().bigText(text))
                .setAutoCancel(true)
                .build()
            nm.notify(id, n)
            val live = runCatching {
                nm.activeNotifications.any { it.id == id }
            }.getOrDefault(false)
            TomaLog.line("NEXTV", "notify", "id=$id | active=$live")
            live
        }.getOrDefault(false)
        return if (posted) Res(true, "حطيت الإشعار: $title — ولقيته في الإشعارات")
        else Res(false, "حاولت أحط الإشعار بس مش لاقيه في الإشعارات — يمكن الإشعارات مقفولة للتطبيق")
    }
}
