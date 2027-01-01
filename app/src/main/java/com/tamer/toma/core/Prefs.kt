package com.tamer.toma.core

import android.content.Context

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("toma", Context.MODE_PRIVATE)

    fun geminiKey(c: Context): String = p(c).getString("gemini_key", "").orEmpty()
    fun setGeminiKey(c: Context, v: String) = p(c).edit().putString("gemini_key", v).apply()

    fun model(c: Context): String = p(c).getString("model", "gemini-4-live").orEmpty()
    fun setModel(c: Context, v: String) = p(c).edit().putString("model", v).apply()
}
