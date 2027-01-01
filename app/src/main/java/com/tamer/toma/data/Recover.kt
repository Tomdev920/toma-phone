package com.tamer.toma.data

import android.content.Context
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * عدّاد التعافي: كل مرة بنصلّح حاجة من غير ما تامر يشوفها، بتتسجل هنا.
 * سطر واحد في اللوج لكل مرة، وسطر ملخّص أول تشغيل في اليوم.
 */
object Recover {

    private val day = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    private val counts = LinkedHashMap<String, Int>()
    private var ctx: Context? = null

    fun attach(c: Context) {
        ctx = c.applicationContext
        summaryIfNewDay()
    }

    fun hit(kind: String, ms: Long, attempt: Int) {
        synchronized(counts) { counts[kind] = (counts[kind] ?: 0) + 1 }
        TomaLog.line("RECOVER", kind, "${ms}ms | attempt=$attempt")
    }

    /** سطر واحد أول تشغيل في اليوم بأعداد أمس. */
    private fun summaryIfNewDay() {
        val c = ctx ?: return
        runCatching {
            val f = c.filesDir.resolve("recover.json")
            val today = day.format(Date())
            val last = if (f.exists()) f.readText() else ""
            if (last.startsWith(today)) return
            if (last.isNotBlank()) {
                TomaLog.line("RECOVER", "summary", "أمس: ${last.trim().take(300)}")
            }
            val snapshot = synchronized(counts) {
                counts.entries.joinToString(",") { "${it.key}=${it.value}" }
            }
            f.writeText(today + " | " + snapshot)
        }
    }

    /** بينده بعد أي تعافي — بيكتب ملخّص اليوم الحالي على القرص. */
    fun flush() {
        val c = ctx ?: return
        runCatching {
            val f = c.filesDir.resolve("recover.json")
            val snapshot = synchronized(counts) {
                counts.entries.joinToString(",") { "${it.key}=${it.value}" }
            }
            f.writeText(day.format(Date()) + " | " + snapshot)
        }
    }
}
