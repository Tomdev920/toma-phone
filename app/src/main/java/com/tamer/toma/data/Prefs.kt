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
    fun bubbleOn(ctx: Context): Boolean = p(ctx).getBoolean("bubble", true)
    fun setBubble(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("bubble", on).apply()

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
}
