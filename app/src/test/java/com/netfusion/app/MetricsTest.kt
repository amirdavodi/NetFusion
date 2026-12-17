package com.netfusion.app

import com.netfusion.app.core.*
import org.junit.Assert.*
import org.junit.Test

class MetricsTest {
    @Test fun statsFromSamples() {
        val s = Metrics.stats(listOf(10.0, 20.0, null, 30.0))
        assertEquals(20.0, s.latencyMs!!, 0.001)
        assertEquals(10.0, s.jitterMs!!, 0.001)
        assertEquals(25.0, s.failurePct!!, 0.001)
    }

    @Test fun unknownStaysUnknown() {
        assertNull(Metrics.stats(emptyList()).latencyMs)
        assertNull(Metrics.health(Metrics.stats(emptyList())))
        assertEquals(0, Metrics.health(Metrics.stats(listOf(null, null))))
        assertNull(Metrics.mbps(100, 0))
    }

    @Test fun throughput() = assertEquals(8.0, Metrics.mbps(1_000_000, 1000)!!, 0.001)

    @Test fun modeChangesBestPath() {
        val fast = PathQuality("a", "A", ProbeStats(80.0, 5.0, 0.0), 90.0)
        val snappy = PathQuality("b", "B", ProbeStats(20.0, 2.0, 0.0), 10.0)
        assertEquals("b", Metrics.best(listOf(fast, snappy), Mode.GAMING)!!.id)
        assertEquals("a", Metrics.best(listOf(fast, snappy), Mode.DOWNLOAD)!!.id)
        assertNull(Metrics.best(listOf(fast.copy(downMbps = null)), Mode.DOWNLOAD))
    }
}
