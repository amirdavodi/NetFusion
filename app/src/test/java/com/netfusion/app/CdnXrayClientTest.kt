package com.netfusion.app

import com.netfusion.app.cdn.Cdn
import com.netfusion.app.servers.parseVless
import com.netfusion.app.xray.XrayConfig
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL

/**
 * Runs the real Xray as a client with the outbound the app generates for a CDN route (Chrome fingerprint, ALPN,
 * WebSocket path and Host, optional TLS fragmenting) against the real server that CI installed with server/install.sh,
 * and fetches an HTTP 204 from the internet through it. Only the TUN inbound is swapped for a local SOCKS port.
 */
class CdnXrayClientTest {
    private val uuid = System.getenv("NF_XRAY_UUID").orEmpty()
    private val xray = "/usr/local/bin/xray"

    @Before fun only() = assumeTrue("needs the Xray that CI installs", uuid.isNotEmpty() && File(xray).exists() && System.getenv("NF_CDN_CERT_SHA256").orEmpty().isNotEmpty())

    private fun certSha256(): String = System.getenv("NF_CDN_CERT_SHA256").orEmpty()

    private fun fetch204(fragment: Boolean, socksPort: Int, port: Int = 8443, mux: Boolean = false, parallel: Int = 1): Int {
        val link = parseVless(Cdn.link(uuid, "nf-test.example.com", "127.0.0.1", port))
        val json = JSONObject(XrayConfig.vpnServer(link, "127.0.0.1", fragment, null, mux = mux))
        json.put("inbounds", JSONArray().put(JSONObject().put("tag", "socks").put("listen", "127.0.0.1").put("port", socksPort)
            .put("protocol", "socks").put("settings", JSONObject().put("auth", "noauth").put("udp", false))
            .put("sniffing", JSONObject().put("enabled", true).put("destOverride", JSONArray().put("http").put("tls").put("fakedns")))))
        // The server's certificate is self-signed (Cloudflare accepts it in "Full" mode); here the client talks to it directly.
        json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("tlsSettings").also {
            // Current Xray no longer honors allowInsecure: trust exactly this certificate by its SHA-256 instead.
            it.put("pinnedPeerCertSha256", certSha256())
        }
        val file = File.createTempFile("xray-client", ".json").also { it.writeText(json.toString()); it.deleteOnExit() }
        val process = ProcessBuilder(xray, "run", "-c", file.absolutePath).redirectErrorStream(true).start()
        val log = StringBuilder()
        Thread { process.inputStream.bufferedReader().forEachLine { synchronized(log) { log.appendLine(it) } } }.also { it.isDaemon = true }.start()
        try {
            val until = System.currentTimeMillis() + 10_000
            while (System.currentTimeMillis() < until) {
                if (runCatching { Socket().use { it.connect(InetSocketAddress("127.0.0.1", socksPort), 300) } }.isSuccess) break
                Thread.sleep(200)
            }
            val codes = (1..parallel).map { java.util.concurrent.CompletableFuture.supplyAsync {
                val connection = URL("http://connectivitycheck.gstatic.com/generate_204").openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", socksPort))) as HttpURLConnection
                connection.connectTimeout = 15_000; connection.readTimeout = 15_000
                try { connection.responseCode } catch (e: Exception) { -1 }
            } }.map { it.get() }
            if (codes.any { it != 204 }) fail("no answer through the client (fragment=$fragment mux=$mux): $codes\n--- xray ---\n" + synchronized(log) { log.toString().takeLast(1500) })
            return 204
        } finally { process.destroy() }
    }

    @Test fun theConfigTheAppBuildsCarriesTrafficWithoutFragments() = assertEquals(204, fetch204(fragment = false, socksPort = 10811))

    @Test fun theConfigTheAppBuildsCarriesTrafficWithFragments() = assertEquals(204, fetch204(fragment = true, socksPort = 10812))

    @Test fun everyCdnPortWorksThroughTheClient() = Cdn.PORTS.forEachIndexed { i, p -> assertEquals("port $p", 204, fetch204(fragment = true, socksPort = 10820 + i, port = p)) }

    @Test fun muxCarriesManyParallelRequestsOverTheCdnPath() = assertEquals(204, fetch204(fragment = false, socksPort = 10840, mux = true, parallel = 12))
}
