package com.aliceincradle.launcher.logging

import java.util.concurrent.ConcurrentHashMap

/**
 * Throttles high-frequency progress logs by time interval and optional percent step.
 * WARN and ERROR events are never throttled.
 */
class LogThrottle(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private data class Gate(val lastTimeMs: Long, val lastPercent: Int)

    private val gates = ConcurrentHashMap<String, Gate>()

    fun shouldLog(
        key: String,
        level: LogLevel,
        intervalMs: Long,
        percent: Int? = null,
        percentStep: Int = 5
    ): Boolean {
        if (level.priority >= LogLevel.WARN.priority) return true
        val now = clockMs()
        val prev = gates[key]
        if (prev == null) {
            gates[key] = Gate(now, percent ?: -1)
            return true
        }
        val timeElapsed = now - prev.lastTimeMs >= intervalMs
        val pctReached = percent != null && (percent == 100 || kotlin.math.abs(percent - prev.lastPercent) >= percentStep)
        if (timeElapsed || pctReached) {
            gates[key] = Gate(now, percent ?: prev.lastPercent)
            return true
        }
        return false
    }

    fun clear() {
        gates.clear()
    }
}
