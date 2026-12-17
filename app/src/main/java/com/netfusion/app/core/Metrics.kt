package com.netfusion.app.core

import kotlin.math.abs
import kotlin.math.roundToInt

/** Result of a series of latency probes. Null values mean "could not be measured". */
data class ProbeStats(val latencyMs: Double?, val jitterMs: Double?, val failurePct: Double?)

enum class Mode { SMART, GAMING, DOWNLOAD, STABILITY }

data class PathQuality(val id: String, val name: String, val stats: ProbeStats, val downMbps: Double?)

object Metrics {
    /** [samples] holds round-trip times in ms; null marks a failed or timed-out probe. */
    fun stats(samples: List<Double?>): ProbeStats {
        if (samples.isEmpty()) return ProbeStats(null, null, null)
        val ok = samples.filterNotNull()
        val jitter = if (ok.size < 2) null else ok.zipWithNext { a, b -> abs(a - b) }.average()
        return ProbeStats(
            latencyMs = if (ok.isEmpty()) null else ok.average(),
            jitterMs = jitter,
            failurePct = 100.0 * (samples.size - ok.size) / samples.size
        )
    }

    fun mbps(bytes: Long, millis: Long): Double? =
        if (millis <= 0 || bytes < 0) null else bytes * 8.0 / 1000.0 / millis

    /** 0..100, null when latency is unknown. */
    fun health(s: ProbeStats): Int? {
        val latency = s.latencyMs ?: return if (s.failurePct == 100.0) 0 else null
        val penalty = (latency - 40).coerceAtLeast(0.0) / 5 +
            (s.jitterMs ?: 0.0) + (s.failurePct ?: 0.0) * 4
        return (100 - penalty).roundToInt().coerceIn(0, 100)
    }

    /** Lower is better. */
    private fun cost(p: PathQuality, mode: Mode): Double {
        val l = p.stats.latencyMs ?: 2000.0
        val j = p.stats.jitterMs ?: 200.0
        val f = p.stats.failurePct ?: 100.0
        return when (mode) {
            Mode.GAMING -> l + 3 * j + 20 * f
            Mode.STABILITY -> 50 * f + 2 * j + l / 4
            Mode.DOWNLOAD -> -(p.downMbps ?: 0.0) * 1000 + l + 10 * f
            Mode.SMART -> l + 2 * j + 25 * f
        }
    }

    /** Null when nothing is measurable, or Download mode has no speed test results yet. */
    fun best(paths: List<PathQuality>, mode: Mode): PathQuality? {
        val usable = paths.filter {
            if (mode == Mode.DOWNLOAD) it.downMbps != null else it.stats.latencyMs != null
        }
        return usable.minByOrNull { cost(it, mode) }
    }
}
