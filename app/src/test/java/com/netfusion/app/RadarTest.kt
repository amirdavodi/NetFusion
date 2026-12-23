package com.netfusion.app

import com.netfusion.app.radar.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Random

class RadarTest {
    private lateinit var server: MockWebServer

    @Before fun start() { server = MockWebServer().also { it.start() } }
    @After fun stop() = server.shutdown()

    /** A stand-in for the Worker's /echo: acknowledges every 5th message. [stopAfter] simulates an upload that stalls. */
    private fun echo(stopAfter: Int = Int.MAX_VALUE) {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
            var n = 0
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                n++
                if (n <= stopAfter && n % 5 == 0) webSocket.send("{\"n\":$n}")
            }
        }))
    }

    @Test fun samplingStaysInsideCloudflareAndIsDistinct() {
        val ips = CloudflareRanges.sample(6, Random(1))
        assertEquals(60, ips.size)
        assertTrue(ips.all { CloudflareRanges.contains(it) })
        assertFalse(CloudflareRanges.contains("8.8.8.8"))
        assertFalse(CloudflareRanges.contains("300.1.1.1"))
    }

    @Test fun probeCountsAcknowledgementsAndMeasuresTime() {
        echo()
        val r = Prober.probe("worker.test", "127.0.0.1", server.port, null, 100, scheme = "http")
        assertTrue(r.error, r.ok)
        assertEquals(100, r.acked)
        assertTrue(r.ms >= 0)
    }

    @Test fun aStalledUploadIsNotOk() {
        echo(stopAfter = 40)
        val r = Prober.probe("worker.test", "127.0.0.1", server.port, null, 100, scheme = "http", timeoutMs = 2000)
        assertFalse(r.ok)
        assertEquals(40, r.acked)
        assertNull(r.kBps)
    }

    @Test fun anUnreachablePortIsReportedWithAReason() {
        val port = server.port
        server.shutdown()
        val r = Prober.probe("worker.test", "127.0.0.1", port, null, 10, scheme = "http")
        assertFalse(r.ok)
        assertNotNull(r.error)
    }

    @Test fun rankKeepsOnlyCompleteRoutesFastestFirst() {
        val list = listOf(
            Probe("1.1.1.1", 443, 400, 400, 900, null),
            Probe("2.2.2.2", 443, 400, 120, 5000, null),
            Probe("3.3.3.3", 2053, 400, 400, 300, null),
            Probe("4.4.4.4", 443, 400, 0, 0, "no connection")
        )
        assertEquals(listOf("3.3.3.3", "1.1.1.1"), rank(list).map { it.ip })
        assertEquals(1, rank(list, 1).size)
        assertEquals(395 * 1200 / 1000.0 / 0.3, list[2].kBps!!, 0.001)
    }

    @Test fun scanFindsTheWorkingAddressAndPort() {
        repeat(2) { echo() }   // phase 1: one address, phase 2: one address x one port
        val results = Radar.scan("worker.test", null, scheme = "http", candidates = listOf("127.0.0.1"), ports = listOf(server.port), firstPort = server.port)
        assertEquals(1, results.size)
        assertTrue(results[0].error, results[0].ok)
        assertEquals(server.port, results[0].port)
    }

    @Test fun scanReturnsNothingWhenNoAddressCarriesUploads() {
        echo(stopAfter = 10)
        val results = Radar.scan("worker.test", null, scheme = "http", candidates = listOf("127.0.0.1"), ports = listOf(server.port), firstPort = server.port)
        assertTrue(results.isEmpty())
    }

    @Test fun rankWeighsPingAndSpeedTogether() {
        val list = listOf(
            Probe("1.1.1.1", 443, 400, 400, 600, null, pingMs = 900),   // fast upload, terrible ping: score 3300
            Probe("2.2.2.2", 443, 400, 400, 800, null, pingMs = 80),    // slightly slower, great ping: score 1040
            Probe("3.3.3.3", 443, 400, 400, 700, null, pingMs = 300)    // score 1600
        )
        assertEquals(listOf("2.2.2.2", "3.3.3.3", "1.1.1.1"), rank(list).map { it.ip })
    }

    @Test fun probeMeasuresPing() {
        echo()
        val r = Prober.probe("worker.test", "127.0.0.1", server.port, null, 100, scheme = "http")
        assertTrue(r.error, r.ok)
        assertTrue(r.pingMs >= 0)
    }
}
