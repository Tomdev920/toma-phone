package com.tamer.toma.data

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * الوصفات اللي اتسجلت من شاشته مرة واحدة (capture mode).
 * كل وصفة: اسم + خطوات بأسماء العناصر اللي اتلمست. بتتحفظ في ملف واحد.
 */
object RecipeStore {

    private const val FILE = "captured-recipes.json"

    data class Step(val move: String, val arg: String)

    data class Recorded(val id: String, val steps: List<Step>)

    @Volatile private var cache: MutableMap<String, Recorded> = LinkedHashMap()
    @Volatile private var loaded = false
    private var appCtx: Context? = null

    fun init(ctx: Context) {
        appCtx = ctx.applicationContext
        load()
    }

    private fun load() {
        if (loaded) return
        loaded = true
        val ctx = appCtx ?: return
        val f = ctx.filesDir.resolve(FILE)
        if (!f.exists()) return
        runCatching {
            val root = JSONArray(f.readText())
            val map = LinkedHashMap<String, Recorded>()
            for (i in 0 until root.length()) {
                val o = root.optJSONObject(i) ?: continue
                val id = o.optString("id").trim()
                if (id.isEmpty()) continue
                val arr = o.optJSONArray("steps") ?: JSONArray()
                val steps = ArrayList<Step>()
                for (j in 0 until arr.length()) {
                    val s = arr.optJSONObject(j) ?: continue
                    val move = s.optString("move").trim()
                    if (move.isNotEmpty()) steps.add(Step(move, s.optString("arg")))
                }
                if (steps.isNotEmpty()) map[id] = Recorded(id, steps)
            }
            cache = map
            TomaLog.line("CAPTURE", "load", "n=${map.size} | ${map.keys}")
        }.onFailure { TomaLog.line("CAPTURE", "load-failed", "${it.message ?: ""}") }
    }

    fun ids(): List<String> {
        load()
        return cache.keys.toList()
    }

    fun get(id: String): Recorded? {
        load()
        return cache[id.trim().lowercase()]
    }

    fun save(id: String, steps: List<Step>) {
        if (id.isBlank() || steps.isEmpty()) return
        load()
        cache[id.trim().lowercase()] = Recorded(id.trim().lowercase(), steps)
        val ctx = appCtx ?: return
        val root = JSONArray()
        for (r in cache.values) {
            val o = JSONObject().put("id", r.id)
            val arr = JSONArray()
            for (s in r.steps) arr.put(JSONObject().put("move", s.move).put("arg", s.arg))
            o.put("steps", arr)
            root.put(o)
        }
        runCatching { ctx.filesDir.resolve(FILE).writeText(root.toString()) }
            .onFailure { TomaLog.line("CAPTURE", "save-failed", "${it.message ?: ""}") }
        TomaLog.line("CAPTURE", "save", "id=$id | steps=${steps.size} | total=${cache.size}")
    }

}
