package com.tamer.toma.data

import android.content.Context
import android.content.Intent
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * لوج التطوير — مؤقت، بيتشال قبل النسخة النهائية.
 * بيسجّل اللي بيتبعت للموديل واللي بيرجع منه وكل أكشن، عشان سكرين شوت واحدة تكفي.
 * **ممنوع** يتسجّل المفتاح: بنسجّل اسم الموديل بس، مش الـURL.
 */
object TomaLog {
    private const val TAG = "TomaPhone"
    private const val MAX_LINES = 400
    private const val MAX_LINE = 500
    // SimpleDateFormat مش thread-safe، واللوج بيتكتب من كذا ثريد — فكل ثريد بفورماتر لوحده
    private val stamp = object : ThreadLocal<SimpleDateFormat>() {
        override fun initialValue() = SimpleDateFormat("HH:mm:ss", Locale.US)
    }
    private val lines = ArrayDeque<String>()
    private val lock = Any()

    private const val FILE = "toma.log"
    private const val MAX_BYTES = 512 * 1024L
    private var logFile: java.io.File? = null
    private var writer: java.io.BufferedWriter? = null

    /** لازم تتنادى أول حاجة في Application.onCreate — من غيرها اللوج في الذاكرة بس. */
    @Synchronized
    fun init(ctx: Context) {
        if (writer != null) return
        runCatching {
            val f = ctx.filesDir.resolve(FILE)
            if (f.exists() && f.length() > MAX_BYTES) {
                val old = ctx.filesDir.resolve("$FILE.1")
                runCatching { old.delete() }
                runCatching { f.renameTo(old) }
            }
            logFile = f
            writer = java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(f, true), Charsets.UTF_8))
            TomaLog.line("LOG", "file", "open | size=${if (f.exists()) f.length() else 0}")
        }.onFailure { android.util.Log.e(TAG, "log file open failed: ${it.message}") }
    }

    /** كتابة فورية على القرص — العملية تموت والسطر موجود. */
    private fun persist(line: String) {
        synchronized(lock) {
            runCatching {
                writer?.apply {
                    write(line)
                    newLine()
                    flush()
                }
                val f = logFile
                if (f != null && f.length() > MAX_BYTES) {
                    runCatching { writer?.close() }
                    val old = f.parentFile?.resolve("$FILE.1")
                    runCatching { old?.delete() }
                    runCatching { f.renameTo(old) }
                    writer = java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(f, true), Charsets.UTF_8))
                }
            }
        }
    }

    fun line(tag: String, detail: String, extra: String = "") {
        val text = buildString {
            append(stamp.get()?.format(Date()) ?: "")
            append(" | ").append(tag.uppercase(Locale.US))
            append(" | ").append(clean(detail))
            if (extra.isNotBlank()) append(" | ").append(clean(extra))
        }.take(MAX_LINE)
        Log.i(TAG, text)
        synchronized(lock) {
            lines.addLast(text)
            while (lines.size > MAX_LINES) lines.removeFirst()
        }
        persist(text)
    }

    /** كتلة كبيرة (زي البرومبت أو الرد) — بتتقسّم سطور قصيرة عشان تتحفظ كلها. */
    fun block(tag: String, title: String, body: String, maxLines: Int = 40) {
        val rows = body.split("\n")
        line(tag, title, "lines=${rows.size} chars=${body.length}")
        rows.take(maxLines).forEach { line(tag, "  " + it.take(160)) }
        if (rows.size > maxLines) line(tag, "  …", "و${rows.size - maxLines} سطر كمان")
    }

    fun dump(ctx: android.content.Context? = null): String {
        val fromFile = ctx?.let { c ->
            runCatching {
                val f = c.filesDir.resolve(FILE)
                if (!f.exists()) "" else f.readLines().takeLast(400).joinToString("\n")
            }.getOrDefault("")
        }.orEmpty()
        val body = if (fromFile.isNotBlank()) fromFile else synchronized(lock) { lines.joinToString("\n") }
        val crash = ctx?.let { CrashStore.read(it) }.orEmpty()
        return if (crash.isBlank()) body else "=== آخر كراش مسجّل ===\n$crash\n\n=== اللوج الحالي ===\n$body"
    }

    fun size(): Int = synchronized(lock) { lines.size }

    fun clear() = synchronized(lock) {
        lines.clear()
        runCatching {
            writer?.close()
            val f = logFile
            if (f != null) f.writeText("")
            writer = f?.let { java.io.BufferedWriter(java.io.OutputStreamWriter(java.io.FileOutputStream(it, true), Charsets.UTF_8)) }
        }
    }

    fun share(ctx: Context) {
        val text = dump(ctx).ifBlank { "(اللوج فاضي)" }
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "تومة — لوج تطوير")
            putExtra(Intent.EXTRA_TEXT, text)
        }
        runCatching {
            ctx.startActivity(Intent.createChooser(i, "ابعت اللوج").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    private fun clean(t: String): String =
        t.replace("\r", " ").replace("\n", " ⏎ ").take(MAX_LINE)
}
