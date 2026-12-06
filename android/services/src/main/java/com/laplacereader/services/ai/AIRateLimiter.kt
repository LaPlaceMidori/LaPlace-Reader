package com.laplacereader.services.ai

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Thread-safe sliding-window requests-per-minute (RPM) limiter using Kotlin [Mutex].
 * Eliminates concurrency race conditions while respecting coroutine cancellation during waits.
 */
class AIRateLimiter(
    maxRequestsPerMinute: Int = 20,
    windowSeconds: Double = 60.0
) {
    private val mutex = Mutex()
    private val requestTimestampsMillis = ArrayDeque<Long>()
    private var maxRpm: Int = maxRequestsPerMinute
    private val windowMillis: Long = (windowSeconds.coerceAtLeast(1.0) * 1000.0).toLong()

    suspend fun updateLimit(rpm: Int) = mutex.withLock {
        maxRpm = rpm
    }

    suspend fun currentLimit(): Int = mutex.withLock {
        maxRpm
    }

    suspend fun recentRequestCount(nowMillis: Long = System.currentTimeMillis()): Int = mutex.withLock {
        pruneExpired(nowMillis)
        requestTimestampsMillis.size
    }

    /**
     * Suspends until a request slot is available inside the sliding window, then records the request.
     */
    suspend fun acquire() {
        while (true) {
            currentCoroutineContext().ensureActive()
            val waitMs: Long = mutex.withLock {
                val limit = maxRpm
                if (limit <= 0) {
                    return
                }
                val now = System.currentTimeMillis()
                pruneExpired(now)
                if (requestTimestampsMillis.size < limit) {
                    requestTimestampsMillis.addLast(now)
                    return
                }
                val oldest = requestTimestampsMillis.firstOrNull()
                if (oldest == null) {
                    requestTimestampsMillis.addLast(now)
                    return
                }
                (windowMillis - (now - oldest) + 50L).coerceAtLeast(10L)
            }
            delay(waitMs)
        }
    }

    /**
     * Non-blocking attempt to acquire a slot; returns `true` if acquired immediately, `false` if throttled.
     */
    suspend fun tryAcquire(nowMillis: Long = System.currentTimeMillis()): Boolean = mutex.withLock {
        val limit = maxRpm
        if (limit <= 0) return@withLock true
        pruneExpired(nowMillis)
        if (requestTimestampsMillis.size >= limit) {
            return@withLock false
        }
        requestTimestampsMillis.addLast(nowMillis)
        true
    }

    suspend fun reset() = mutex.withLock {
        requestTimestampsMillis.clear()
    }

    private fun pruneExpired(nowMillis: Long) {
        val cutoff = nowMillis - windowMillis
        while (requestTimestampsMillis.isNotEmpty() && requestTimestampsMillis.first() <= cutoff) {
            requestTimestampsMillis.removeFirst()
        }
    }
}
