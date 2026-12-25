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

    /** Name lookups the way the phone does them: UDP port 53 goes to Xray's dns-out (FakeDNS first, then DNS over TCP through the tunnel). */
    @Test fun nameLookupsThroughTheClientAnswer() {
        val link = parseVless(Cdn.link(uuid, "nf-test.example.com", "127.0.0.1", 8443))
        val json = JSONObject(XrayConfig.vpnServer(link, "127.0.0.1", false, null, mux = true))
        json.put("inbounds", JSONArray().put(JSONObject().put("tag", "dns-in").put("listen", "127.0.0.1").put("port", 15353)
            .put("protocol", "dokodemo-door").put("settings", JSONObject().put("address", "8.8.8.8").put("port", 53).put("network", "udp"))))
        json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("tlsSettings").put("pinnedPeerCertSha256", certSha256())
        val file = File.createTempFile("xray-dns", ".json").also { it.writeText(json.toString()); it.deleteOnExit() }
        val process = ProcessBuilder(xray, "run", "-c", file.absolutePath).redirectErrorStream(true).start()
        val log = StringBuilder()
        Thread { process.inputStream.bufferedReader().forEachLine { synchronized(log) { log.appendLine(it) } } }.also { it.isDaemon = true }.start()
        try {
            Thread.sleep(2500)
            val report = StringBuilder()
            var bad = 0
            for (name in listOf("connectivitycheck.gstatic.com", "speed.hetzner.de", "proof.ovh.net", "example.org")) for (type in listOf(1, 28)) {
                val answers = query(name, type)
                report.appendLine("$name type=$type -> $answers")
                if (type == 1 && (answers ?: 0) <= 0) bad++
            }
            if (bad > 0) fail("$bad name(s) got no A answer through the client\n$report--- xray ---\n" + synchronized(log) { log.toString().takeLast(1500) })
        } finally { process.destroy() }
    }

    /** Number of answer records (or null on timeout) for a UDP query to the local forwarder. */
    private fun query(name: String, type: Int): Int? {
        val out = java.io.ByteArrayOutputStream()
        out.write(byteArrayOf(0x12, 0x34, 0x01, 0x00, 0, 1, 0, 0, 0, 0, 0, 0))
        name.split('.').forEach { out.write(it.length); out.write(it.toByteArray()) }
        out.write(0); out.write(byteArrayOf(0, type.toByte(), 0, 1))
        val data = out.toByteArray()
        java.net.DatagramSocket().use { socket ->
            socket.soTimeout = 8_000
            socket.send(java.net.DatagramPacket(data, data.size, java.net.InetAddress.getByName("127.0.0.1"), 15353))
            val buf = ByteArray(512)
            val reply = java.net.DatagramPacket(buf, buf.size)
            return try { socket.receive(reply); ((buf[6].toInt() and 0xff) shl 8) or (buf[7].toInt() and 0xff) } catch (e: Exception) { null }
        }
    }
}
