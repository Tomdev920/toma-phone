package com.tamer.toma.data

import android.content.Context

/**
 * الإعداد الوحيد اللي المستخدم بيدخّله: مفتاح Gemini.
 * بيتخزن مشفّر بـAES-GCM من الـAndroid Keystore — مش نص صريح على القرص.
 */
object Prefs {
    private const val FILE = "toma_phone"
    private const val KEY_GEMINI = "gemini_key_enc"

    fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun geminiKey(ctx: Context): String {
        val stored = p(ctx).getString(KEY_GEMINI, "").orEmpty()
        if (stored.isEmpty()) return ""
        return SecretCipher.decrypt(stored).trim()
    }

    fun setGeminiKey(ctx: Context, key: String) {
        p(ctx).edit().putString(KEY_GEMINI, SecretCipher.encrypt(key.trim())).apply()
    }

    fun hasKey(ctx: Context): Boolean = geminiKey(ctx).isNotEmpty()

    fun model(ctx: Context): String = DEFAULT_MODEL
    fun continuous(ctx: Context): Boolean = p(ctx).getBoolean("continuous", false)
    fun setContinuous(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("continuous", on).apply()

    /** الفقاعة الجديدة (القطرة). بتتقفل لوحدها لو حصل كراش وهي بترسم. */
    fun droplet(ctx: Context): Boolean = p(ctx).getBoolean("droplet", true)
    // commit مش apply: العلم بيتكتب وقت الكراش، ولازم يكون على القرص قبل موت العملية
    fun setDroplet(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("droplet", on).commit()

    /** القطرة الطائرة: مؤشر بيدوس بدال تومة ويطير لمكان الدوسة. مفتوحة افتراضيًا. */
    fun flyingCursor(ctx: Context): Boolean = p(ctx).getBoolean("flying_cursor", true)
    fun setFlyingCursor(ctx: Context, on: Boolean) =
        p(ctx).edit().putBoolean("flying_cursor", on).commit()

    /** وضع Gemini Live — جلسة صوت واحدة. البديل هو الوضع الحالي. */
    fun live(ctx: Context): Boolean = p(ctx).getBoolean("live", false)
    fun setLive(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("live", on).apply()

    fun bubbleOn(ctx: Context): Boolean = p(ctx).getBoolean("bubble", true)

    /**
     * وضع صامت: الصوت بيتولد من السيرفر (زي العادي) بس مش بيتشغّل — بنقرا النص بس.
     * مش أسرع: التوليد بيحصل وبيتحاسب عليه. الفرق إنه مابيتكلمش.
     */
    fun silent(ctx: Context): Boolean = p(ctx).getBoolean("silent_out", true)
    fun setSilent(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("silent_out", on).apply()
    fun setBubble(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("bubble", on).apply()

    fun bubbleX(ctx: Context): Int = p(ctx).getInt("bubble_x", -1)
    fun bubbleY(ctx: Context): Int = p(ctx).getInt("bubble_y", -1)
    fun setBubblePos(ctx: Context, x: Int, y: Int) =
        p(ctx).edit().putInt("bubble_x", x).putInt("bubble_y", y).apply()

    /** صوت الجلسة: اسم صوت Gemini الحقيقي. الافتراضي Leda زي ما كان. */
    fun voice(ctx: Context): String = p(ctx).getString("voice", "Leda") ?: "Leda"
    fun setVoice(ctx: Context, name: String) = p(ctx).edit().putString("voice", name).apply()

    /** لغة الواجهة: "ar" أو "en". الافتراضي عربي. */
    fun language(ctx: Context): String = p(ctx).getString("lang", "ar") ?: "ar"
    fun setLanguage(ctx: Context, code: String) = p(ctx).edit().putString("lang", code).apply()

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
}
