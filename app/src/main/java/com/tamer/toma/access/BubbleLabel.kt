package com.tamer.toma.access

/**
 * نص سطر الفقاعة. دالة نقيّة عشان تتّختبر على الـJVM من غير أندرويد.
 *
 * القاعدة اللي كانت بتغلط: التنفيذ بيغلب السكوت. وهو ساكت لأنه بيسيبها تنفّذ،
 * فالسطر لازم يقول «بنفذ» مش «مش سامعك». «مش سامعك» بتيجي بس لما مفيش حاجة شغالة.
 */
object BubbleLabel {

    const val SILENT_MS = 5000L

    fun label(
        reconnecting: Boolean,
        busy: Boolean,
        phase: String,
        step: String,
        speaking: Boolean,
        live: Boolean,
        silentMs: Long
    ): String = when {
        reconnecting -> "مستني النت"
        // التنفيذ والتفكير قبل أي حاجة تانية
        busy && phase == "act" && step.isNotBlank() -> "بنفذ: " + stepAr(step)
        busy && phase == "act" -> "بنفذ"
        busy -> "بفكر"
        // وهو بيرد، السكوت مش عيب
        speaking -> "برد"
        live && silentMs > SILENT_MS -> "مش سامعك"
        live -> "بسمع"
        else -> ""
    }

    /** اسم الخطوة بالعربي للشريط. */
    fun stepAr(kind: String): String = when (kind) {
        "open_app" -> "فتح تطبيق"
        "tap" -> "ضغط"
        "type" -> "كتابة"
        "scroll" -> "سكرول"
        "back" -> "رجوع"
        "home" -> "الرئيسية"
        "swipe" -> "سحب"
        "long_press" -> "ضغط مطوّل"
        "wait" -> "انتظار"
        else -> kind
    }
}
