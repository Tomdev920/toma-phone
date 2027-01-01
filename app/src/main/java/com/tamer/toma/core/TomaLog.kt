package com.tamer.toma.core

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * اللوج: سطر لكل حاجة، بصيغة <وقت> | TAG | تفاصيل.
 * بيتكتب في الملف على طول عشان يفضل بعد أي انهيار.
 */
object TomaLog {

    private val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)
    private var file: File? = null

    @Volatile var mirror: ((String) -> Unit)? = null

    fun init(ctx: Context) {
        file = File(ctx.filesDir, "toma.log")
        rotate()
    }

    private fun rotate() {
        runCatching {
            val f = file ?: return
            if (f.exists() && f.length() > 512 * 1024) {
                val old = File(f.parentFile, "toma.log.1")
                old.delete()
                f.renameTo(old)
            }
        }
    }

    fun line(tag: String, detail: String) {
        val s = "${fmt.format(Date())} | $tag | $detail"
        android.util.Log.i("TOMA", s)
        mirror?.invoke(s)
        runCatching {
            file?.appendText(s + "\n")
            rotate()
        }
    }
}
