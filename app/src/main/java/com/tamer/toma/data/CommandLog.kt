package com.tamer.toma.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** آخر الأوامر اللي اتنفذت — قايمة صغيرة في الذاكرة + ملف، عشان تفضل بعد إغلاق التطبيق. */
object CommandLog {
    private const val MAX = 30
    private const val FILE = "commands.json"

    data class Entry(val ts: Long, val request: String, val result: String, val ok: Boolean)

    private val mem = ArrayList<Entry>()

    fun load(ctx: Context): List<Entry> {
        if (mem.isNotEmpty()) return mem.toList()
        val f = ctx.filesDir.resolve(FILE)
        if (!f.exists()) return emptyList()
        runCatching {
            val arr = JSONArray(f.readText())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                mem.add(Entry(o.optLong("ts"), o.optString("request"), o.optString("result"), o.optBoolean("ok")))
            }
        }
        return mem.toList()
    }

    fun add(ctx: Context, request: String, result: String, ok: Boolean): List<Entry> {
        load(ctx)
        mem.add(0, Entry(System.currentTimeMillis(), request, result, ok))
        while (mem.size > MAX) mem.removeAt(mem.size - 1)
        persist(ctx)
        return mem.toList()
    }

    private fun persist(ctx: Context) {
        runCatching {
            val arr = JSONArray()
            mem.forEach {
                arr.put(
                    JSONObject().put("ts", it.ts).put("request", it.request)
                        .put("result", it.result).put("ok", it.ok)
                )
            }
            ctx.filesDir.resolve(FILE).writeText(arr.toString())
        }
    }
}
