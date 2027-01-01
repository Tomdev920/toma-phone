package com.tamer.toma.data

import android.content.Context

/** كراش بيتحفظ على القرص، ويظهر في أول لوج التطوير المرة الجاية. */
object CrashStore {
    private const val FILE = "last_crash.txt"

    /** كتابة متزامنة: بنستنى القرص يخلص قبل ما العملية تموت. */
    fun save(ctx: Context, text: String) {
        runCatching {
            val f = ctx.filesDir.resolve(FILE)
            java.io.FileOutputStream(f).use { out ->
                out.write(text.take(20_000).toByteArray(Charsets.UTF_8))
                out.flush()
                out.fd.sync()
            }
        }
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
