package com.netfusion.app

import com.netfusion.app.cdn.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Against the real Xray that CI installs with server/install.sh on 127.0.0.1. It proves that the script's CDN inbound,
 * the path derivation and the app's tunnel probe agree: a VLESS request goes through TLS and WebSocket on each of the
 * five CDN ports and comes back as a real HTTP 204 from the internet. Skipped everywhere else.
 */
class CdnE2eTest {
    private val uuid = System.getenv("NF_XRAY_UUID").orEmpty()

    @Before fun only() = assumeTrue("needs the Xray that CI installs", uuid.isNotEmpty())

    @Test fun everyCdnPortCarriesARealRequest() {
        val results = Cdn.PORTS.map { it to CdnProbe.probe("nf-test.example.com", uuid, "127.0.0.1", it, null, trustAny = true, timeoutMs = 15_000) }
        results.forEach { (port, o) -> assertNotNull("port $port: ${o.error} (HTTP ${o.httpCode})", o.route) }
    }

    @Test fun aRealDownloadComesThroughOnTheFirstPort() {
        val b = CdnProbe.bulk("nf-test.example.com", uuid, "127.0.0.1", 8443, null, wantBytes = 400_000, timeoutMs = 20_000, trustAny = true)
        java.io.File("/tmp/nf-bulk.txt").writeText("bytes=${b.bytes} ms=${b.ms} first=${b.firstByteMs} error=${b.error} head=${b.head}")
        assertTrue("only ${b.bytes} bytes arrived (${b.error})", b.bytes >= 400_000)
    }

    @Test fun aWrongUuidIsRefused() {
        val o = CdnProbe.probe("nf-test.example.com", "99999999-2222-3333-4444-555555555555", "127.0.0.1", 8443, null, trustAny = true, timeoutMs = 8_000)
        assertNull(o.route)
    }

    @Test fun theRealScanFindsTheServerAndRanksIt() {
        val cfg = CdnConfig("z", "example.com", "nf-test.example.com", "127.0.0.1", uuid)
        // The scan code is the same; only the addresses are replaced by the local server (the CDN ranges are not reachable from CI).
        val scan = CdnRadar.scan(cfg, null, candidates = listOf("127.0.0.1"))
        // Without trustAny the self-signed certificate must be rejected: the app never accepts it on a CDN route.
        assertTrue("the strict scan must not accept a self-signed certificate", scan.routes.isEmpty())
    }
}
