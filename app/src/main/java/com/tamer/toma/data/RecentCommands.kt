package com.tamer.toma.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * آخر ٣ أوامر ونتايجها — عشان «اتأكد تاني» و«كمّل» و«لأ مش كده» يبقى لهم معنى.
 * صغيرة عن قصد: سطرين لكل أمر، وبتتحفظ عشان تفضل لو التطبيق اتقفل.
 */
object RecentCommands {
    private const val FILE = "toma_recent"
    private const val KEY = "list"
    private const val MAX = 2

    data class Entry(val q: String, val say: String, val ok: Boolean)

    @Synchronized
    fun list(ctx: Context): List<Entry> {
        val raw = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE).getString(KEY, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                Entry(
                    q = o.optString("q", "").take(160),
                    say = o.optString("say", "").take(160),
                    ok = o.optBoolean("ok", false)
                )
            }
        }.getOrDefault(emptyList())
    }

    /**
     * نص الخطأ الخام من المزوّد مايدخلش تاريخ الأوامر: الأمر اللي فشل بيتسجل
     * بسبب عربي قصير، عشان الأمر اللي بعده ما يفتكرش إن حاجة حصلت.
     */
    private fun clean(say: String, ok: Boolean): String {
        if (ok) return say.trim().take(160)
        val cut = say.substringBefore("آخر رد").trim()
        return when {
            cut.contains("الموديل مشغول") -> "وقف: الموديل كان مشغول"
            cut.contains("جيميني رد") || cut.contains("HTTP") || cut.contains("UNAVAILABLE") -> "وقف: الموديل مردّش"
            cut.contains("مفتاح Gemini") || cut.contains("المفتاح") -> "وقف: مفيش مفتاح شغال"
            cut.isBlank() -> "وقف"
            else -> cut.take(140)
        }
    }

    @Synchronized
    fun add(ctx: Context, q: String, say: String, ok: Boolean) {
        if (q.isBlank()) return
        val safeSay = clean(say, ok)
        runCatching {
            val all = ArrayList(list(ctx))
            all.add(Entry(q.take(160), safeSay, ok))
            val keep = all.takeLast(MAX)
            val arr = JSONArray()
            keep.forEach {
                arr.put(JSONObject().put("q", it.q).put("say", it.say).put("ok", it.ok))
            }
            ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)
                .edit().putString(KEY, arr.toString()).apply()
        }.onFailure { TomaLog.line("RECENT", "save-failed", it.message ?: "") }
    }

    /** نص جاهز للبرومبت، أو فاضي لو لسه مفيش تاريخ. */
    fun render(ctx: Context): String {
        val all = list(ctx)
        if (all.isEmpty()) return ""
        return all.mapIndexed { i, e ->
            val line = "${i + 1}) ${e.q.take(50)} → ${if (e.ok) "تم" else "وقف"}: ${e.say.take(60)}"
            line.replace("\n", " ").take(120)
        }.joinToString("\n")
    }
}
