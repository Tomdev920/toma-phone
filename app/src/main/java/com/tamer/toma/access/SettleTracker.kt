package com.tamer.toma.access

import android.os.SystemClock
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/**
 * متتبّع استقرار الشاشة بالأحداث (بدل الـpolling كل 50ms):
 * يصحى فور وصول أي حدث من AccessibilityService.
 */
class SettleTracker(private val clock: () -> Long = SystemClock::uptimeMillis) {
    private val pulse = MutableStateFlow(0L)

    @Volatile var lastEventAt = 0L
        private set

    fun note() {
        lastEventAt = clock()
        pulse.update { it + 1 }
    }

    suspend fun awaitEvent(since: Long, maxMs: Long): Boolean {
        if (lastEventAt >= since) return true
        if (maxMs <= 0) return false
        return withTimeoutOrNull(maxMs) { pulse.first { lastEventAt >= since } } != null
    }

    suspend fun awaitQuiet(since: Long, quietMs: Long, maxMs: Long): Boolean {
        val end = clock() + maxMs
        while (true) {
            val now = clock()
            val left = maxOf(lastEventAt, since) + quietMs - now
            if (left <= 0) return true
            if (now >= end) return false
            delay(minOf(left, end - now))
        }
    }

    suspend fun afterAction(actedAt: Long, firstMs: Long = 300, quietMs: Long = 120, maxMs: Long = 1000) {
        if (awaitEvent(actedAt, firstMs)) awaitQuiet(actedAt, quietMs, maxMs)
    }
}
