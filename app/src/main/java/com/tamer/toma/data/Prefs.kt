package com.tamer.toma.data

import android.content.Context

/**
 * إعدادات صغيرة: عنوان العقل، مفتاح العقل، ومفتاح جيميني.
 * الحاجة الوحيدة اللي بتتخزن هنا. مفيش تشفير في الشريحة دي —
 * لو حبينا نأمّنها بعدين نعملها زي tom-client بالـKeystore.
 */
object Prefs {
    private const val FILE = "toma_phone"
    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun brainUrl(ctx: Context): String = p(ctx).getString("brain_url", "").orEmpty().trim().trimEnd('/')
    fun brainKey(ctx: Context): String = p(ctx).getString("brain_key", "").orEmpty().trim()
    fun geminiKey(ctx: Context): String = p(ctx).getString("gemini_key", "").orEmpty().trim()
    fun model(ctx: Context): String = p(ctx).getString("model", DEFAULT_MODEL).orEmpty().ifBlank { DEFAULT_MODEL }
    fun bubbleOn(ctx: Context): Boolean = p(ctx).getBoolean("bubble", true)

    fun save(ctx: Context, brainUrl: String, brainKey: String, geminiKey: String) {
        p(ctx).edit()
            .putString("brain_url", brainUrl.trim().trimEnd('/'))
            .putString("brain_key", brainKey.trim())
            .putString("gemini_key", geminiKey.trim())
            .apply()
    }

    fun setBubble(ctx: Context, on: Boolean) = p(ctx).edit().putBoolean("bubble", on).apply()

    const val DEFAULT_MODEL = "gemini-3.5-flash-lite"
}
