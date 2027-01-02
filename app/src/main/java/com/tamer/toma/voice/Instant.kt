package com.tamer.toma.voice

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import com.tamer.toma.data.AppIndex
import com.tamer.toma.data.TomaNames
import com.tamer.toma.data.TomaLog

/**
 * أوامر لحظية من غير ما الموديل يبقى في الطريق:
 * «افتح واتساب» بتفتح على طول من الفهرس المحلي، و«افتح يوتيوب» بتفتح الموقع.
 * اللي مش متأكد منه بيرجع للموديل زي ما هو — الطبقة دي مبتخمّنش أبدًا.
 */
object Instant {

    data class Hit(val verb: String, val target: String, val say: String)

    /** مواقع معروفة بالاسم العربي أو الإنجليزي. */
    private val SITES = listOf(
        Triple("امازون", "https://www.amazon.com.eg", "أمازون مصر"),
        Triple("amazon", "https://www.amazon.com.eg", "أمازون مصر"),
        Triple("يوتيوب", "https://m.youtube.com", "يوتيوب"),
        Triple("youtube", "https://m.youtube.com", "يوتيوب"),
        Triple("جوجل", "https://www.google.com", "جوجل"),
        Triple("google", "https://www.google.com", "جوجل"),
        Triple("فيسبوك", "https://m.facebook.com", "فيسبوك"),
        Triple("facebook", "https://m.facebook.com", "فيسبوك"),
        Triple("انستجرام", "https://www.instagram.com", "إنستجرام"),
        Triple("instagram", "https://www.instagram.com", "إنستجرام"),
        Triple("واتساب ويب", "https://web.whatsapp.com", "واتساب ويب"),
        Triple("جيميل", "https://mail.google.com", "جيميل"),
        Triple("gmail", "https://mail.google.com", "جيميل"),
        Triple("خرايط", "https://maps.google.com", "الخرايط"),
        Triple("خرائط", "https://maps.google.com", "الخرايط"),
        Triple("maps", "https://maps.google.com", "الخرايط"),
        Triple("نون", "https://www.noon.com/egypt-ar", "نون"),
        Triple("jumia", "https://www.jumia.com.eg", "جوميا"),
        Triple("جوميا", "https://www.jumia.com.eg", "جوميا"),
        Triple("ويكيبيديا", "https://ar.m.wikipedia.org", "ويكيبيديا"),
        Triple("telegram web", "https://web.telegram.org", "تيليجرام ويب")
    )

    /**
     * نفس الاسم بالعربي والإنجليزي. تطبيق أمازون اسمه على الجهاز «Amazon»
     * والطلب «افتح أمازون» — من غير الخريطة دي المطابقة بتفشل وينط على الموقع.
     */
    private val NAME_PAIRS = listOf(
        "امازون" to "amazon", "يوتيوب" to "youtube", "واتساب" to "whatsapp",
        "فيسبوك" to "facebook", "انستجرام" to "instagram", "تيليجرام" to "telegram",
        "جيميل" to "gmail", "جوجل" to "google", "نون" to "noon", "جوميا" to "jumia",
        "خرايط" to "maps", "خرائط" to "maps", "تيك توك" to "tiktok", "سناب" to "snapchat",
        "نتفليكس" to "netflix", "سبوتيفاي" to "spotify", "اومبرا" to "opera"
    )

    /** الأسماء التانية لنفس التطبيق (عربي ↔ إنجليزي). */
    private fun otherNames(t: String): List<String> = NAME_PAIRS.flatMap { (ar, en) ->
        when {
            norm(ar) == t -> listOf(norm(en))
            norm(en) == t -> listOf(norm(ar))
            else -> emptyList()
        }
    }

    /** أوامر الجملة الكاملة: مطابقة الجملة كلها بس، عشان الطلب المتعدد ما يتخطفش. */
    private val QUICK: Map<String, List<String>> = mapOf(
        "stop" to listOf("stop", "stop it", "cancel", "never mind", "abort", "وقف", "اوقف", "الغي", "كنسل", "خلاص", "ستوب"),
        "wait" to listOf("wait", "wait a sec", "hold on", "pause", "استني", "انتظر", "لحظه", "ثواني"),
        "resume" to listOf("continue", "keep going", "go ahead", "كمل", "كملي", "استمر", "يلا كمل", "تابع"),
        "quiet" to listOf("be quiet", "stop talking", "mute", "shut up", "اسكت", "صامت", "بدون صوت", "كتم الصوت", "كتم"),
        "talk" to listOf("talk to me", "speak", "unmute", "احكي", "تحدث", "تكلم", "شغل الصوت"),
        "home" to listOf("home", "go home", "home screen", "الرئيسيه", "الشاشه الرئيسيه", "ارجع للرئيسيه"),
        "back" to listOf("back", "go back", "previous", "رجوع", "ارجع", "للخلف"),
        "scrolldown" to listOf("scroll down", "page down", "down", "انزل", "انزل لتحت", "مرر لتحت", "لتحت"),
        "scrollup" to listOf("scroll up", "page up", "up", "اطلع", "اطلع لفوق", "مرر لفوق", "لفوق"),
        "closeapp" to listOf("close it", "close this app", "exit", "quit", "سكر التطبيق", "اغلق التطبيق", "اقفل التطبيق"),
        "closeall" to listOf("close everything", "close all apps", "clear all", "سكر كل التطبيقات", "اغلق كل التطبيقات", "مسح الكل"),
        "prevapp" to listOf("previous app", "last app", "switch back", "التطبيق اللي فات", "التطبيق السابق", "ارجع للتطبيق اللي فات", "ارجع للي فات"),
        "status" to listOf("status", "what are you doing", "where are you", "انت فين", "ماذا تفعل", "وين وصلت")
    )

    /** تطبيقات النظام بأوامر Intent مباشرة. */
    private val TELEPORT = mapOf(
        "الكاميرا" to Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        "camera" to Intent(android.provider.MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
        "المتصفح" to Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com"))
            .addCategory(Intent.CATEGORY_BROWSABLE),
        "الاله الحاسبه" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_CALCULATOR"),
        "الحاسبه" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_CALCULATOR"),
        "التقويم" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_CALENDAR"),
        "جهات الاتصال" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_CONTACTS"),
        "الايميل" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_EMAIL"),
        "الملفات" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_FILES"),
        "الصور" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_GALLERY"),
        "الرسايل" to Intent(Intent.ACTION_MAIN).addCategory("android.intent.category.APP_MESSAGING")
    )

    private val OPEN_VERBS = listOf(
        "افتح لي", "افتحلي", "شغل لي", "شغلي", "ارجع ل", "روح ل", "روح", "وديني",
        "افتح", "شغل", "فتح", "افتحي", "ادخل", "هات", "وريني",
        "open", "launch", "start", "go back to", "switch to"
    )

    private val COMPOUND_MARKERS = listOf(
        " وابحث", " ودور", " وشغل", " واكتب", " واطلب", " وابعت", " وكلم", " واعمل",
        " ثم ", " وبعدين", " بعدين", " and ", " then "
    )

    /**
     * هيكل الحروف: بعد التطبيع بنشيل أل التعريف والمدود (ا و ي ه) والمسافات.
     * «وتساب» و«واتساب» و«وتس اب» كلهم بيطلعوا نفس الهيكل.
     */
    private fun skel(s: String): String = norm(s)
        .split(" ")
        .joinToString("") { w -> w.removePrefix("ال") }
        .replace(Regex("[اويىهء]"), "")
    private val CLOSE_VERBS = listOf("اقفل التطبيق", "اقفل", "close app")

    /** التطبيق اللي قدام ليه بحث جوّاه؟ (أو مش launcher/متصفح) — سيب البحث للموديل. */
    private fun searchableForeground(ctx: Context): Boolean {
        val pkg = runCatching {
            com.tamer.toma.access.TomaAccessibilityService.instance?.currentPackage().orEmpty()
        }.getOrDefault("")
        if (pkg.isBlank()) return false
        if (pkg == ctx.packageName) return false
        // المتصفحات واللانشر: البحث اللحظي مسموح
        val browser = pkg.contains("chrome") || pkg.contains("browser") || pkg.contains("firefox") ||
            pkg.contains("opera") || pkg.contains("edge") || pkg.contains("samsung.android.app.sbrowser")
        if (browser) return false
        val launcher = runCatching {
            val i = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME)
            ctx.packageManager.resolveActivity(i, 0)?.activityInfo?.packageName
        }.getOrNull().orEmpty()
        if (pkg == launcher) return false
        // أي تطبيق تاني = ليه بحثه، بلاش نخطفه
        return true
    }

    private fun normDigits(s: String): String = buildString(s.length) {
        for (ch in s) {
            append(
                when (ch) {
                    in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                    in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                    else -> ch
                }
            )
        }
    }

    private fun norm(s: String): String = normDigits(s)
        .replace('\u064B', ' ').replace('\u064C', ' ').replace('\u064D', ' ')
        .replace('\u064E', ' ').replace('\u064F', ' ').replace('\u0650', ' ')
        .replace('\u0651', ' ').replace('\u0652', ' ')
        .replace('أ', 'ا').replace('إ', 'ا').replace('آ', 'ا')
        .replace('ى', 'ي').replace('ة', 'ه').replace('ؤ', 'و').replace('ئ', 'ي')
        .lowercase()
        .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()

    private fun dist(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var cur = IntArray(b.length + 1)
        for (i in 1..a.length) {
            cur[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                cur[j] = minOf(cur[j - 1] + 1, prev[j] + 1, prev[j - 1] + cost)
            }
            val t = prev; prev = cur; cur = t
        }
        return prev[b.length]
    }

    // ---------- جهات الاتصال للطبقة الفورية ----------

    @Volatile private var peopleCache: List<TomaNames.Person> = emptyList()
    @Volatile private var peopleAt = 0L
    private const val PEOPLE_TTL_MS = 5 * 60_000L

    /** أسماء وأرقام جهات الاتصال، بكاش دقايق — بتتنادى بس لما الجملة تبقى «اتصل بـ…». */
    private fun people(ctx: Context): List<TomaNames.Person> {
        val now = System.currentTimeMillis()
        if (peopleCache.isNotEmpty() && now - peopleAt < PEOPLE_TTL_MS) return peopleCache
        if (ctx.checkSelfPermission(android.Manifest.permission.READ_CONTACTS) !=
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) return emptyList()
        val out = ArrayList<TomaNames.Person>()
        runCatching {
            ctx.contentResolver.query(
                android.provider.ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                arrayOf(
                    android.provider.ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME,
                    android.provider.ContactsContract.CommonDataKinds.Phone.NUMBER
                ),
                null, null, null
            )?.use { c ->
                while (c.moveToNext() && out.size < 3000) {
                    val name = c.getString(0)?.trim().orEmpty()
                    val num = c.getString(1)?.filter { it.isDigit() || it == '+' }.orEmpty()
                    if (name.isNotEmpty() && num.length >= 5) out.add(TomaNames.Person(name, num))
                }
            }
        }.onFailure { TomaLog.line("CONTACT", "instant-query-failed", "${it.message ?: ""}") }
        peopleCache = out
        peopleAt = now
        TomaLog.line("CONTACT", "instant-cache", "n=${out.size}")
        return out
    }

    /** بيطابق نص واحد؛ بيرجع null لو مش واثق — وبعدها الموديل هو اللي يتصرف. */
    fun match(ctx: Context, raw: String): Hit? {
        val t = norm(raw)
        if (t.isBlank()) return null

        // ١) أوامر الجملة الكاملة — صفر موديل، صفر شبكة
        QUICK.entries.firstOrNull { (_, phrases) -> phrases.any { norm(it) == t } }?.let { (cmd, _) ->
            return Hit(cmd, "", quickSay(cmd))
        }

        // رجوع / الرئيسية / الأخيرة / اقفل التطبيق
        if (t == "رجوع" || t == "ارجع" || t == "back") return Hit("back", "", "رجعت")
        if (t == "الرئيسيه" || t == "هوم" || t == "home") return Hit("home", "", "روحت للرئيسية")
        if (t == "التطبيقات الاخيره" || t == "الاخيره" || t == "recents") {
            return Hit("recents", "", "فتحت التطبيقات الأخيرة")
        }
        if (CLOSE_VERBS.any { t == norm(it) }) return Hit("home", "", "قفلت ورجعت للرئيسية")

        // المنبه
        if (t == "المنبه" || t == "alarms" || t == "المنبهات") {
            return Hit("alarm", "", "فتحت المنبه")
        }

        // اتصال برقم
        val call = Regex("^(?:اتصل ب|كلم|call) ?(\\+?[0-9 ]{4,})$").find(t)
        if (call != null) {
            val num = call.groupValues[1].replace(" ", "")
            return Hit("call", num, "بفتح الاتصال بـ$num")
        }

        // اتصال باسم من جهات الاتصال — الطبقة الفورية بس: تام أو كلمة قرابة، مفيش تخمين
        Regex("^(?:اتصل ب|اتصل علي|اتصللي علي|اتصللي|كلمني علي|كلمني|كلم|رن علي|رن|call) (.+)$").find(t)?.let { m ->
            val who = m.groupValues[1].trim()
            if (who.isNotBlank() && who.none { it.isDigit() }) {
                when (val hit = TomaNames.instant(who, people(ctx))) {
                    is TomaNames.Match.One -> {
                        TomaLog.line(
                            "CONTACT", "instant",
                            "tier=${hit.tier} | variant='${hit.variant}' | '${hit.name}' → ${hit.number}"
                        )
                        return Hit("call", hit.number, "بكلم ${hit.name}")
                    }
                    is TomaNames.Match.Many -> {
                        // أكتر من حد بنفس الاسم: منخمّنش — الموديل هو اللي يسأل
                        TomaLog.line("CONTACT", "ambiguous-instant", "q='$who' | names=${hit.names.take(3)}")
                    }
                    TomaNames.Match.None -> {}
                }
            }
        }

        // مؤقت: «مؤقت ٥ دقايق»
        Regex("^(?:مؤقت|تايمر|timer) ?([0-9]+) ?(ثانيه|ثواني|دقيقه|دقايق|دقيقتين)?$").find(t)?.let { m ->
            val n = m.groupValues[1].toIntOrNull() ?: 0
            val unit = m.groupValues[2]
            val secs = if (unit.contains("دقيق")) n * 60 else n
            if (secs > 0) return Hit("timer", secs.toString(), "بدأت مؤقت $secs ثانية")
        }

        // إعدادات سريعة بالاسم
        val settingsMap = mapOf(
            "الواي فاي" to android.provider.Settings.ACTION_WIFI_SETTINGS,
            "wifi" to android.provider.Settings.ACTION_WIFI_SETTINGS,
            "البلوتوث" to android.provider.Settings.ACTION_BLUETOOTH_SETTINGS,
            "bluetooth" to android.provider.Settings.ACTION_BLUETOOTH_SETTINGS,
            "الشاشه" to android.provider.Settings.ACTION_DISPLAY_SETTINGS,
            "الصوت" to android.provider.Settings.ACTION_SOUND_SETTINGS,
            "التطبيقات" to android.provider.Settings.ACTION_APPLICATION_SETTINGS,
            "الموقع" to android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS,
            "البطاريه" to android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS
        )
        settingsMap[t]?.let { return Hit("settings", it, "فتحت الإعدادات") }

        // متجر بلاي
        if (t == "متجر بلاي" || t == "بلاي ستور" || t == "play store") {
            return Hit("market", "", "فتحت متجر بلاي")
        }

        // بحث مباشر (يوتيوب / جوجل / خرايط / متجر بلاي) — من غير انتظار الموديل ولا خطوات متعددة
        listOf(
            // بحث داخل مواقع معروفة — الروابط دي متأكدة في متصفح حقيقي
            Regex("^(?:ابحث في نون عن|دور في نون علي|دور علي) (.+?) في نون$") to
                { q: String -> Hit("link", "https://www.noon.com/egypt-en/search/?q=${Uri.encode(q)}", "بدور في نون على $q") },
            Regex("^(?:ابحث في جوميا عن|دور في جوميا علي|دور علي) (.+?) في جوميا$") to
                { q: String -> Hit("link", "https://www.jumia.com.eg/catalog/?q=${Uri.encode(q)}", "بدور في جوميا على $q") },
            Regex("^(?:ابحث في دوبيزل عن|دور في دوبيزل علي|دور علي) (.+?) في دوبيزل$") to
                { q: String -> Hit("link", "https://www.dubizzle.com.eg/en/ads/q-${Uri.encode(q)}/", "بدور في دوبيزل على $q") },
            Regex("^(?:افتح يوتيوب و?(?:ابحث عن|دور علي|شغل)|ابحث في يوتيوب عن|دور في يوتيوب علي|شغل) (.+?)(?: في يوتيوب| علي يوتيوب)?$") to
                { q: String -> Hit("link", "https://m.youtube.com/results?search_query=${Uri.encode(q)}", "بدور في يوتيوب على $q") },
            Regex("^(?:اتفرج علي) (.+?)(?: في يوتيوب| علي يوتيوب)?$") to
                { q: String -> Hit("link", "https://m.youtube.com/results?search_query=${Uri.encode(q)}", "بدور على $q") },
            Regex("^(?:افتح جوجل و?(?:ابحث عن|دور علي)|ابحث في جوجل عن|دور في جوجل علي|ابحث عن|دور علي) (.+?)(?: في جوجل| علي جوجل)?$") to
                { q: String ->
                    if (q.contains("يوتيوب")) Hit("link", "https://m.youtube.com/results?search_query=${Uri.encode(q.replace("في يوتيوب", "").replace("علي يوتيوب", "").replace("يوتيوب", "").trim())}", "بدور في يوتيوب")
                    // «ابحث عن» جوه تطبيق ليه بحث بتاعه (أمازون/واتساب/يوتيوب…) ممنوع يتحوّل لجوجل.
                    // البحث اللحظي ده للـlauncher أو المتصفح بس.
                    else if (ctx != null && searchableForeground(ctx)) null
                    else Hit("link", "https://www.google.com/search?q=${Uri.encode(q)}", "بدور في جوجل على $q")
                },
            Regex("^(?:ابحث في الخرايط عن|دور في الخرايط علي|دور علي مكان|فين مكان) (.+)$") to
                { q: String -> Hit("link", "geo:0,0?q=${Uri.encode(q)}", "بدور في الخرايط على $q") },
            Regex("^(?:ابحث في المتجر عن|دور في المتجر علي|ابحث في متجر بلاي عن|دور في بلاي ستور علي) (.+)$") to
                { q: String -> Hit("link", "market://search?q=${Uri.encode(q)}", "بدور في المتجر على $q") }
        ).forEach { (rx, build) ->
            rx.find(t)?.let { m ->
                val q = m.groupValues[1].trim()
                if (q.length >= 2) return build(q)
            }
        }

        // افتح / ارجع لـ <اسم> — مع منع خطف الأوامر المركبة قبل ما الجملة تكمل
        if (COMPOUND_MARKERS.any { t.contains(it) }) return null
        val openWord = OPEN_VERBS.firstOrNull { t == norm(it) || t.startsWith(norm(it) + " ") } ?: return null
        // «افتح لي أمازون» / «افتحلي أمازون»: كلمات الحشو بعد الفعل لازم تتشال
        var rest = t.removePrefix(norm(openWord)).trim()
        for (filler in listOf("لي تطبيق ", "تطبيق ", "برنامج ", "لي ", "لي", "لو ", "من ", "على ", "علي ", "في ")) {
            if (rest.startsWith(filler)) rest = rest.removePrefix(filler).trim()
        }
        val target = rest.removePrefix("ال").trim()
        val rawTarget = rest
        if (rawTarget.isEmpty()) return null

        // تطبيقات النظام بـIntent مباشر
        TELEPORT[rawTarget]?.let { return Hit("teleport", rawTarget, "فتحت $rawTarget") }
        TELEPORT[target]?.let { return Hit("teleport", target, "فتحت $target") }

        // ١) تطبيق مثبّت — الفهرس ممكن يكون فاضي (أول تشغيل)، فبنمسحه على طول
        // بدل ما نطيح على الموقع والتطبيق قدامنا على الشاشة
        var apps = runCatching { AppIndex.cached(ctx) }.getOrDefault(emptyList())
        if (apps.isEmpty()) {
            apps = runCatching { AppIndex.all(ctx.packageManager) }.getOrDefault(emptyList())
            if (apps.isNotEmpty()) TomaLog.line("INSTANT", "app-scan", "count=${apps.size} | الفهرس كان فاضي")
        }
        val names = (listOf(target) + otherNames(target)).distinct()
        val exact = apps.firstOrNull { norm(it.label) in names }
            ?: apps.firstOrNull { a -> names.any { it.length >= 3 && norm(a.label).startsWith(it) } }
            ?: apps.filter { a -> names.any { it.length >= 4 && dist(norm(a.label), it) <= 1 } }
                .minByOrNull { a -> names.minOf { dist(norm(a.label), it) } }
            // مطابقة على الهيكل: بتغطي «وتساب/واتساب/وتس اب/whats»
            ?: run {
                val ts = skel(target)
                if (ts.length < 3) null else apps
                    .map { it to skel(it.label) }
                    .filter { (_, ls) -> ls.isNotEmpty() && (ls == ts || ls.startsWith(ts) || dist(ls, ts) <= 1) }
                    .minByOrNull { (_, ls) -> dist(ls, ts) }
                    ?.first
            }
        if (exact != null) return Hit("app", exact.pkg, "فتحت ${exact.label}")
        // الاسم ممكن يكون جوه جملة أطول: «افتح لي أمازون» / «شغل تطبيق أمازون»
        val inside = apps.firstOrNull { a ->
            val l = norm(a.label)
            l.length >= 3 && (target.contains(l) || names.any { it.length >= 3 && target.contains(it) })
        }
        if (inside != null) return Hit("app", inside.pkg, "فتحت ${inside.label}")
        TomaLog.line(
            "INSTANT", "app-miss",
            "target=$target | names=${names.joinToString(",")} | apps=${apps.size}"
        )

        // ٢) موقع معروف
        val site = SITES.firstOrNull { (name, _, _) ->
            val n = norm(name)
            n == target || target.startsWith(n) || (target.length >= 4 && n.startsWith(target)) ||
                (skel(name).length >= 3 && skel(name) == skel(target))
        }
        if (site != null) return Hit("link", site.second, "فتحت ${site.third}")

        return null
    }

    private fun quickSay(cmd: String): String = when (cmd) {
        "stop" -> "وقفت"
        "wait" -> "مستنية"
        "resume" -> "كملت"
        "quiet" -> "سكتت"
        "talk" -> "بتكلم"
        "home" -> "روحت للرئيسية"
        "back" -> "رجعت"
        "scrolldown" -> "نزلت"
        "scrollup" -> "طلعت"
        "closeapp" -> "قفلت التطبيق"
        "closeall" -> "قفلت الكل"
        "prevapp" -> "رجعت للتطبيق اللي فات"
        else -> "شغالة"
    }

    /** بينفّذ الأمر اللحظي ويرجّع جملة قصيرة، أو null لو مش قادر. */
    fun fire(ctx: Context, hit: Hit): String? {
        val t0 = System.currentTimeMillis()
        val ok = runCatching {
            when (hit.verb) {
                "app" -> {
                    val i = ctx.packageManager.getLaunchIntentForPackage(hit.target)
                        ?: return@runCatching false
                    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    ctx.startActivity(i)
                    true
                }
                "link" -> {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse(hit.target))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "back", "home", "recents" -> {
                    val svc = com.tamer.toma.access.TomaAccessibilityService.instance
                        ?: return@runCatching false
                    svc.performGlobalAction(
                        when (hit.verb) {
                            "back" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK
                            "home" -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME
                            else -> android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
                        }
                    )
                }
                "alarm" -> {
                    ctx.startActivity(
                        Intent(AlarmClock.ACTION_SHOW_ALARMS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "call" -> {
                    ctx.startActivity(
                        Intent(Intent.ACTION_DIAL, Uri.parse("tel:${hit.target}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "timer" -> {
                    val secs = hit.target.toIntOrNull() ?: return@runCatching false
                    ctx.startActivity(
                        Intent(AlarmClock.ACTION_SET_TIMER)
                            .putExtra(AlarmClock.EXTRA_LENGTH, secs)
                            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "settings" -> {
                    ctx.startActivity(
                        Intent(hit.target).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "market" -> {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("market://search?q=apps"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }
                "stop" -> {
                    com.tamer.toma.voice.VoiceLoop.stop("أمر صوتي")
                    true
                }
                "wait" -> {
                    com.tamer.toma.voice.VoiceRunner.setListening(false)
                    true
                }
                "resume", "talk" -> {
                    com.tamer.toma.voice.VoiceRunner.setListening(true)
                    true
                }
                "quiet" -> {
                    com.tamer.toma.voice.VoiceController.stopSpeaking()
                    true
                }
                "scrolldown", "scrollup" -> {
                    val svc = com.tamer.toma.access.TomaAccessibilityService.instance
                        ?: return@runCatching false
                    svc.scroll(if (hit.verb == "scrolldown") "down" else "up")
                }
                "closeall" -> {
                    val svc = com.tamer.toma.access.TomaAccessibilityService.instance
                        ?: return@runCatching false
                    svc.performGlobalAction(
                        android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS
                    )
                }
                "prevapp" -> {
                    val svc = com.tamer.toma.access.TomaAccessibilityService.instance
                        ?: return@runCatching false
                    svc.switchToPreviousApp()
                }
                "status" -> true
                "teleport" -> {
                    val i = TELEPORT[hit.target] ?: return@runCatching false
                    ctx.startActivity(Intent(i).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                    true
                }
                else -> false
            }
        }.getOrDefault(false)
        val ms = System.currentTimeMillis() - t0
        TomaLog.line("INSTANT", hit.verb, "${hit.target} | ${ms}ms | ok=$ok")
        return if (ok) hit.say else null
    }

    /** بيطابق وينفّذ في خطوة واحدة. بيرجّع الجملة لو اتنفّذ. */
    fun tryRun(ctx: Context, text: String): String? {
        val hit = match(ctx, text) ?: run {
            TomaLog.line("QUICK", "miss", text.take(60))
            return null
        }
        return fire(ctx, hit)
    }
}
