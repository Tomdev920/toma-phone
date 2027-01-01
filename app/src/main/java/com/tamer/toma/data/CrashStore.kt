package com.tamer.toma.data

import android.content.Context

/** كراش بيتحفظ على القرص، ويظهر في أول لوج التطوير المرة الجاية. */
object CrashStore {
    private const val FILE = "last_crash.txt"

    fun save(ctx: Context, text: String) {
        runCatching { ctx.filesDir.resolve(FILE).writeText(text.take(20_000)) }
    }

    fun read(ctx: Context): String {
        val f = ctx.filesDir.resolve(FILE)
        if (!f.exists()) return ""
        return runCatching { f.readText() }.getOrDefault("")
    }

    fun clear(ctx: Context) {
        runCatching { ctx.filesDir.resolve(FILE).delete() }
    }
}
