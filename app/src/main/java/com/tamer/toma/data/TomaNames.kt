package com.tamer.toma.data

/**
 * مطابقة الأسماء العربية/اللاتينية في جهات الاتصال.
 *
 * الطبقات بالترتيب:
 *   exact    — نفس الاسم بعد التطبيع (تشكيل، همزات، ة/ه، ى/ي، مسافات)
 *   kin      — كلمة قرابة مكافئة (ماما = mama = mom)
 *   skeleton — نفس هيكل الحروف بعد ترجمة العربي للاتيني وشيل حروف العلة (أحمد = Ahmed)
 *   contains — احتواء/بادئة بعد التطبيع (آخر طبقة، مش على طول)
 *
 * القاعدة: مفيش تخمين. لو أكتر من حد اتطابق في نفس الطبقة، بنرجّع الأسماء ونسأل.
 * الملف ده نقي (من غير أندرويد) عشان يتّختبر على الـJVM.
 */
object TomaNames {

    data class Person(val name: String, val number: String)

    sealed class Match {
        data class One(val name: String, val number: String, val tier: String, val variant: String) : Match()
        data class Many(val names: List<String>, val tier: String) : Match()
        object None : Match()
    }

    /** كلمات القرابة المكافئة — العربي والإنجليزي في نفس المجموعة. */
    private val KIN: List<Set<String>> = listOf(
        setOf("ماما", "mama", "mamma", "mom", "mum", "امي", "امى", "أمي"),
        setOf("بابا", "baba", "papa", "dad", "ابويا", "ابوي", "أبويا"),
        setOf("تيتا", "teta", "taeta", "nana", "جدتي", "جدتى", "جده"),
        setOf("جدو", "geddo", "gedo", "gido", "جدي", "جدى"),
        setOf("خالتي", "خالتى", "khalti", "khalty"),
        setOf("خالي", "خالى", "khali", "khaly"),
        setOf("عمي", "عمى", "ammi", "ami"),
        setOf("عمتي", "عمتى", "amti"),
        setOf("اخويا", "أخويا", "akhoya", "okhoya", "brother"),
        setOf("اختي", "أختي", "okhti", "okhty", "sister"),
        setOf("حبيبي", "حبيبى", "habibi", "habiby")
    )

    private val AR2LAT = mapOf(
        'ا' to "a", 'ب' to "b", 'ت' to "t", 'ث' to "th", 'ج' to "g", 'ح' to "h",
        'خ' to "kh", 'د' to "d", 'ذ' to "z", 'ر' to "r", 'ز' to "z", 'س' to "s",
        'ش' to "sh", 'ص' to "s", 'ض' to "d", 'ط' to "t", 'ظ' to "z", 'ع' to "a",
        'غ' to "gh", 'ف' to "f", 'ق' to "k", 'ك' to "k", 'ل' to "l", 'م' to "m",
        'ن' to "n", 'ه' to "h", 'و' to "w", 'ي' to "y", 'ء' to ""
    )

    private val TASHKEEL = Regex("[\\u0610-\\u061A\\u064B-\\u065F\\u0670\\u06D6-\\u06ED\\u0640]")

    /** تطبيع: تشكيل وتطويل برّه، همزات وألف مقصورة وتاء مربوطة متساويين، مسافات واحدة. */
    fun normalize(raw: String): String {
        val sb = StringBuilder(raw.length)
        for (ch in raw) {
            sb.append(
                when (ch) {
                    'أ', 'إ', 'آ', 'ٱ' -> 'ا'
                    'ى' -> 'ي'
                    'ة' -> 'ه'
                    'ؤ' -> 'و'
                    'ئ' -> 'ي'
                    in '\u0660'..'\u0669' -> ('0' + (ch - '\u0660'))
                    in '\u06F0'..'\u06F9' -> ('0' + (ch - '\u06F0'))
                    else -> ch
                }
            )
        }
        return TASHKEEL.replace(sb.toString(), "")
            .lowercase()
            .replace(Regex("[^\\p{L}\\p{N} ]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
    }

    private fun hasArabic(s: String): Boolean = s.any { it in '\u0600'..'\u06FF' }

    /** هيكل الحروف: عربي → لاتيني، وبعدين نشيل حروف العلة وأشباهها (a e i o u w y). */
    fun skeleton(raw: String): String {
        val n = normalize(raw)
        val latin = StringBuilder(n.length)
        for (ch in n) {
            if (ch == ' ') continue
            val m = AR2LAT[ch]
            if (m != null) latin.append(m) else latin.append(ch)
        }
        return latin.toString().replace(Regex("[aeiouwy]"), "")
    }

    /** مجموعة القرابة اللي الكلمة تنتمي لها، أو null. */
    private fun kinGroup(raw: String): Set<String>? {
        val n = normalize(raw)
        return KIN.firstOrNull { g -> g.any { normalize(it) == n } }
    }

    private fun sameKin(a: String, b: String): Boolean {
        val ga = kinGroup(a) ?: return false
        val gb = kinGroup(b) ?: return false
        return ga === gb
    }

    private fun unique(people: List<Person>): List<Person> =
        people.distinctBy { normalize(it.name) to it.number }

    private fun one(people: List<Person>, tier: String, variant: String): Match {
        val u = unique(people)
        return when {
            u.isEmpty() -> Match.None
            u.size == 1 -> Match.One(u[0].name, u[0].number, tier, variant)
            else -> Match.Many(u.map { it.name }.distinct(), tier)
        }
    }

    /** الطبقة الفورية: تطابق تام بعد التطبيع، أو كلمة قرابة مكافئة. مفيش تخمين. */
    fun instant(spoken: String, people: List<Person>): Match {
        val q = normalize(spoken)
        if (q.isBlank()) return Match.None
        // «2» أو حرف واحد عمره ما يختار جهة اتصال
        if (q.count { it.isLetter() } < 2 && kinGroup(spoken) == null) return Match.None
        val exact = people.filter { normalize(it.name) == q }
        if (exact.isNotEmpty()) return one(exact, "exact", spoken)
        val kin = people.filter { sameKin(it.name, spoken) }
        if (kin.isNotEmpty()) return one(kin, "kin", spoken)
        return Match.None
    }

    /** كل الطبقات: exact → kin → skeleton → contains. */
    fun resolve(spoken: String, people: List<Person>): Match {
        val first = instant(spoken, people)
        if (first !is Match.None) return first
        val q = normalize(spoken)
        if (q.isBlank()) return Match.None

        val sk = skeleton(spoken)
        if (sk.length >= 2) {
            val bySkeleton = people.filter {
                normalize(it.name).count { c -> c.isLetter() } >= 2 && skeleton(it.name) == sk
            }
            if (bySkeleton.isNotEmpty()) return one(bySkeleton, "skeleton", spoken)
        }
        if (q.length >= 3) {
            val byContains = people.filter {
                val n = normalize(it.name)
                // اسم من رقم/إيموجي بس (زي «❤️2») مايتوصلش بالكلام
                val letters = n.count { c -> c.isLetter() }
                letters >= 2 && n.length >= 3 && (n.contains(q) || q.contains(n))
            }
            if (byContains.isNotEmpty()) return one(byContains, "contains", spoken)
        }
        return Match.None
    }

    /** كلمات الأوامر: مرادفات بتوصل لنفس الفعل. مفيش مطابقة ضبابية هنا. */
    private val VERB_SYNONYMS: Map<String, String> = buildMap {
        listOf("اتصل", "اتصل ب", "كلم", "رن", "كلمني", "اتصللي", "call").forEach { put(normalize(it), "call") }
        listOf("ابعت", "ارسل", "رسالة", "sms", "message").forEach { put(normalize(it), "sms") }
        listOf("اقفل", "سكر", "اغلق", "close", "off").forEach { put(normalize(it), "close") }
        listOf("افتح", "شغل", "open", "launch").forEach { put(normalize(it), "open") }
        listOf("روح", "وديني", "go").forEach { put(normalize(it), "go") }
    }

    fun verb(raw: String): String? = VERB_SYNONYMS[normalize(raw)]
}
