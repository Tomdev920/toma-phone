package com.tamer.toma.data

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.net.wifi.WifiManager
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.provider.ContactsContract
import android.provider.Settings
import android.telephony.SmsManager
import android.view.KeyEvent
import com.tamer.toma.MainActivity
import java.util.Calendar

/**
 * الأكشنات المباشرة: بتروح لهدفها من غير ما تلمس الشاشة —
 * إنتنت للنظام أو API. لو الطريق المباشر مش متاح (إذن ناقص أو أندرويد
 * مش بيسمح)، بنقول الحقيقة بالمصري بدل ما نتظاهر إنها اتعملت.
 */
object DirectActions {

    val NAMES = listOf(
        "set_alarm", "set_timer", "reminder", "call", "send_sms",
        "open_url", "media", "toggle", "notify"
    )

    fun isDirect(action: String): Boolean = NAMES.contains(action)

    data class Res(val ok: Boolean, val say: String)

    fun run(ctx: Context, p: Planner.Plan): Res {
        val app = ctx.applicationContext
        val res = runCatching { dispatch(app, p) }.getOrElse {
            Res(false, "مقدرتش أنفّذ «${p.action}»: ${(it.message ?: it.javaClass.simpleName).take(60)}")
        }
        TomaLog.line("PATH", "direct", "${p.action} | ok=${res.ok} | ${res.say.take(70)}")
        return res
    }

    private fun dispatch(ctx: Context, p: Planner.Plan): Res = when (p.action) {
        "set_alarm" -> setAlarm(ctx, p)
        "set_timer" -> setTimer(ctx, p)
        "reminder" -> reminder(ctx, p)
        "call" -> call(ctx, p)
        "send_sms" -> sendSms(ctx, p)
        "open_url" -> openUrl(ctx, p)
        "media" -> media(ctx, p)
        "toggle" -> toggle(ctx, p)
        "notify" -> notify(ctx, p)
        else -> Res(false, "أكشن مش معروف: ${p.action}")
    }

    // ---------- الإذونات ----------

    private fun has(ctx: Context, perm: String): Boolean =
        runCatching {
            ctx.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED
        }.getOrDefault(false)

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

    private fun open(ctx: Context, intent: Intent): Boolean =
        runCatching {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ctx.startActivity(intent)
            true
        }.getOrElse {
            TomaLog.line("DIRECT", "intent-failed", "${it.message ?: it.javaClass.simpleName}")
            false
        }

    // ---------- المنبه والمؤقت ----------

    private fun setAlarm(ctx: Context, p: Planner.Plan): Res {
        val h = p.hour
        val m = p.minute.coerceAtLeast(0)
        if (h < 0 || h > 23) return Res(false, "محتاج أعرف الساعة كام (0-23) عشان أضبط المنبه")
        val label = p.label.ifBlank { p.title }.ifBlank { "منبه من تومة" }
        val i = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, h)
            putExtra(AlarmClock.EXTRA_MINUTES, m)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val ok = open(ctx, i)
        return if (ok) Res(true, "ظبطت منبه $h:${m.toString().padStart(2, '0')} — $label")
        else Res(false, "مفيش تطبيق منبه على الجهاز ياخد الأمر")
    }

    private fun setTimer(ctx: Context, p: Planner.Plan): Res {
        var secs = p.seconds
        if (secs <= 0 && p.minute > 0) secs = p.minute * 60
        if (secs <= 0 && p.hour > 0) secs = p.hour * 3600
        if (secs <= 0) return Res(false, "محتاج أعرف المؤقت كام ثانية/دقيقة")
        val label = p.label.ifBlank { p.title }.ifBlank { "مؤقت من تومة" }
        val i = Intent(AlarmClock.ACTION_SET_TIMER).apply {
            putExtra(AlarmClock.EXTRA_LENGTH, secs)
            putExtra(AlarmClock.EXTRA_MESSAGE, label)
            putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        }
        val ok = open(ctx, i)
        val human = if (secs % 60 == 0) "${secs / 60} دقيقة" else "$secs ثانية"
        return if (ok) Res(true, "شغّلت مؤقت $human — $label")
        else Res(false, "مفيش تطبيق مؤقت على الجهاز ياخد الأمر")
    }

    /** تذكير: بنفتح محرر التقويم جاهز — الحفظ بضغطة من تامر. */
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
        val i = Intent(CalendarContract.ACTION_INSERT, CalendarContract.Events.CONTENT_URI).apply {
            putExtra(CalendarContract.Events.TITLE, title)
            putExtra(CalendarContract.Events.DESCRIPTION, "من تومة")
            putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, begin)
            putExtra(CalendarContract.EXTRA_EVENT_END_TIME, begin + 15 * 60_000L)
            putExtra(CalendarContract.Events.HAS_ALARM, true)
            putExtra(CalendarContract.Reminders.MINUTES, 0)
        }
        val ok = open(ctx, i)
        val when_ = java.text.SimpleDateFormat("d MMM HH:mm", java.util.Locale("ar", "EG")).format(cal.time)
        return if (ok) Res(true, "فتحت التقويم على «$title» الساعة $when_ — دوس حفظ وخلاص")
        else Res(false, "مفيش تطبيق تقويم على الجهاز")
    }

    // ---------- المكالمة والرسالة ----------

    private fun resolveNumber(ctx: Context, p: Planner.Plan): Pair<String, Boolean>? {
        val raw = p.number.trim().ifEmpty { p.contact.trim() }
        if (raw.isEmpty()) return null
        val digits = raw.filter { it.isDigit() || it == '+' }
        if (digits.length >= 5) return digits to true
        // اسم → جهات الاتصال (محتاج إذن)
        if (!has(ctx, Manifest.permission.READ_CONTACTS)) return raw to false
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
                    if (!num.isNullOrBlank()) return num to true
                }
            }
        }.onFailure { TomaLog.line("DIRECT", "contacts-failed", "${it.message ?: ""}") }
        return raw to false
    }

    private fun call(ctx: Context, p: Planner.Plan): Res {
        val found = resolveNumber(ctx, p) ?: return Res(false, "محتاج رقم أو اسم حد أتصل بيه")
        val (num, resolved) = found
        if (!resolved) {
            if (num.any { it.isLetter() }) {
                need(ctx, Manifest.permission.READ_CONTACTS)?.let { return it }
                return Res(false, "مش لاقي «$num» في جهات الاتصال")
            }
        }
        need(ctx, Manifest.permission.CALL_PHONE)?.let { return it }
        val i = Intent(Intent.ACTION_CALL, Uri.parse("tel:${Uri.encode(num)}"))
        val ok = open(ctx, i)
        return if (ok) Res(true, "بتصل بـ$num")
        else Res(false, "مقدرتش أفتح المكالمة على $num")
    }

    @Suppress("DEPRECATION")
    private fun sendSms(ctx: Context, p: Planner.Plan): Res {
        val text = p.text.ifBlank { p.title }
        if (text.isBlank()) return Res(false, "محتاج نص الرسالة")
        val found = resolveNumber(ctx, p) ?: return Res(false, "محتاج رقم أو اسم حد أبعتله")
        val (num, resolved) = found
        if (!resolved && num.any { it.isLetter() }) {
            need(ctx, Manifest.permission.READ_CONTACTS)?.let { return it }
            return Res(false, "مش لاقي «$num» في جهات الاتصال")
        }
        need(ctx, Manifest.permission.SEND_SMS)?.let { return it }
        return runCatching {
            val sms = if (android.os.Build.VERSION.SDK_INT >= 31)
                ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
            val parts = sms.divideMessage(text)
            if (parts.size > 1) sms.sendMultipartTextMessage(num, null, parts, null, null)
            else sms.sendTextMessage(num, null, text, null, null)
            Res(true, "بعته رسالة لـ$num")
        }.getOrElse {
            TomaLog.line("DIRECT", "sms-failed", "${it.message ?: it.javaClass.simpleName}")
            Res(false, "المكالمة للرسائل رفضت الإرسال: ${(it.message ?: "").take(60)}")
        }
    }

    // ---------- الرابط والميديا ----------

    private fun openUrl(ctx: Context, p: Planner.Plan): Res {
        var url = p.url.ifBlank { p.text }.trim()
        if (url.isEmpty()) return Res(false, "محتاج الرابط")
        if (!url.startsWith("http://") && !url.startsWith("https://")) url = "https://$url"
        val ok = open(ctx, Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        return if (ok) Res(true, "فتحت $url") else Res(false, "مفيش تطبيق يفتح الرابط ده")
    }

    private fun media(ctx: Context, p: Planner.Plan): Res {
        val what = (p.mediaAction.ifBlank { p.target.ifBlank { p.text } }).trim().lowercase()
        val code = when {
            what.contains("next") || what.contains("تالي") || what.contains("التالي") -> KeyEvent.KEYCODE_MEDIA_NEXT
            what.contains("prev") || what.contains("سابق") -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            what.contains("pause") || what.contains("stop") || what.contains("وقف") || what.contains("إيقاف") -> KeyEvent.KEYCODE_MEDIA_PAUSE
            else -> KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
        }
        return runCatching {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
            am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
            val name = when (code) {
                KeyEvent.KEYCODE_MEDIA_NEXT -> "اللي بعده"
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> "اللي قبله"
                KeyEvent.KEYCODE_MEDIA_PAUSE -> "وقفت"
                else -> "شغّلت/وقفت"
            }
            Res(true, name)
        }.getOrElse {
            Res(false, "مقدرتش أوصّل للميديا: ${(it.message ?: "").take(60)}")
        }
    }

    // ---------- المفاتيح ----------

    @Volatile private var torchOn = false

    private fun toggle(ctx: Context, p: Planner.Plan): Res {
        val t = p.target.ifBlank { p.text }.trim().lowercase()
        return when {
            t.contains("wifi") || t.contains("واي") || t.contains("وايفاي") -> wifi(ctx, p)
            t.contains("blue") || t.contains("بلوتو") -> bluetooth(ctx)
            t.contains("bright") || t.contains("سطوع") || t.contains("نور") -> brightness(ctx, p)
            t.contains("torch") || t.contains("flash") || t.contains("كشاف") || t.contains("فلاش") -> torch(ctx, p)
            else -> Res(false, "مش عارف أفتح/أقفل إيه بالظبط — واي فاي ولا بلوتوث ولا سطوع ولا كشاف؟")
        }
    }

    private fun wifi(ctx: Context, p: Planner.Plan): Res {
        val wantOn = !(p.text.contains("قفل") || p.text.contains("off") || p.text.contains("اقفل"))
        val wm = ctx.getSystemService(Context.WIFI_SERVICE) as? WifiManager
        val done = runCatching { wm?.setWifiEnabled(wantOn) }.getOrDefault(false)
        if (done) return Res(true, if (wantOn) "فتحت الواي فاي" else "قفلت الواي فاي")
        // أندرويد 10+ مش بيسمح لتطبيق عادي يفتح الواي فاي لوحده — بنفتح اللوحة بدل ما نكدب
        val ok = open(ctx, Intent(Settings.Panel.ACTION_WIFI))
        return if (ok) Res(true, "أندرويد مش بيسمحلي أفتح الواي فاي لوحدي — فتحت لك لوحة الواي فاي")
        else Res(false, "مقدرتش أفتح الواي فاي ولا لوحته")
    }

    private fun bluetooth(ctx: Context): Res {
        val adapter = (ctx.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            ?: return Res(false, "الجهاز مافيهوش بلوتوث")
        if (android.os.Build.VERSION.SDK_INT >= 31) {
            need(ctx, Manifest.permission.BLUETOOTH_CONNECT)?.let { return it }
        }
        val on = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (on) {
            val off = runCatching { adapter.disable() }.getOrDefault(false)
            return if (off) Res(true, "قفلت البلوتوث")
            else Res(false, "أندرويد مش بيسمحلي أقفل البلوتوث من هنا — افتحه من الإعدادات")
        }
        val i = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
        val ok = open(ctx, i)
        return if (ok) Res(true, "طلبت من أندرويد يفتح البلوتوث — وافق") else Res(false, "مقدرتش أطلب تشغيل البلوتوث")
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
        return runCatching {
            Settings.System.putInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS, value)
            Res(true, "خليت السطوع $pct%")
        }.getOrElse {
            Res(false, "مقدرتش أعدّل السطوع: ${(it.message ?: "").take(60)}")
        }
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
            cm.setTorchMode(id, want)
            torchOn = want
            Res(true, if (want) "فتحت الكشاف" else "قفلت الكشاف")
        }.getOrElse {
            Res(false, "الكشاف مش راضي: ${(it.message ?: it.javaClass.simpleName).take(60)}")
        }
    }

    // ---------- الإشعار ----------

    private const val CHANNEL = "toma_notes"

    private fun notify(ctx: Context, p: Planner.Plan): Res {
        need(ctx, Manifest.permission.POST_NOTIFICATIONS)?.let { return it }
        val title = p.title.ifBlank { "تومة" }
        val text = p.text.ifBlank { p.say }.ifBlank { "إشعار من تومة" }
        return runCatching {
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
            nm.notify((System.currentTimeMillis() % 100000).toInt(), n)
            Res(true, "حطيت الإشعار: $title")
        }.getOrElse {
            Res(false, "مقدرتش أحط الإشعار: ${(it.message ?: "").take(60)}")
        }
    }
}
