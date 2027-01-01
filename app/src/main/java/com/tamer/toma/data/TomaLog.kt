package com.tamer.toma.data

import android.util.Log

/** لوج بسيط: logcat + آخر سطور في الذاكرة للعرض في الشاشة. */
object TomaLog {
    private const val TAG = "TomaPhone"
    private const val MAX = 200
    private val lines = ArrayDeque<String>()

    fun line(tag: String, detail: String, extra: String = "") {
        val row = "$tag | $detail" + if (extra.isNotBlank()) " | $extra" else ""
        Log.i(TAG, row)
        synchronized(lines) {
            lines.addLast(row)
            while (lines.size > MAX) lines.removeFirst()
        }
    }

    fun tail(n: Int = 40): String = synchronized(lines) { lines.takeLast(n).joinToString("\n") }
}
