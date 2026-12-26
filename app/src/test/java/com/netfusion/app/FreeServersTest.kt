package com.netfusion.app

import com.netfusion.app.cdn.Cdn
import com.netfusion.app.free.*
import com.netfusion.app.servers.parseVless
import com.netfusion.app.xray.XrayConfig
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URL
import java.util.Random

class FreeServersTest {
    private val uuid = System.getenv("NF_XRAY_UUID").orEmpty()
    private val xray = "/usr/local/bin/xray"
    private val pin = System.getenv("NF_CDN_CERT_SHA256").orEmpty()
    private fun link(host: String, port: Int, security: String, network: String) =
        "vless://11111111-2222-3333-4444-555555555555@$host:$port?encryption=none&security=$security&type=$network&sni=$host&fp=chrome#t"

    @Test fun entriesSurviveStorageAndRankingPutsRealDownloadsFirst() {
        val list = listOf(FreeEntry("a", 100, 0), FreeEntry("b", 900, 4000), FreeEntry("c", 300, 9000), FreeEntry("d", 50, -1), FreeEntry("c", 1, 1))
        assertEquals(list, freeFromJson(freeToJson(list)))
        assertEquals(listOf("c", "b", "d", "a"), rankFree(list).map { it.raw })
    }

    @Test fun candidatesAreFilteredDedupedAndSampled() {
        val links = (1..50).map { parseVless(link("h$it.example.com", 443, "tls", "ws")) } +
            parseVless(link("h1.example.com", 443, "tls", "ws")) +                 // duplicate address and port
            parseVless("vless://11111111-2222-3333-4444-555555555555@plain.example.com:80?encryption=none&security=none&type=tcp#p") // no security
        val picked = pickCandidates(links, 10, Random(1))
        assertEquals(10, picked.size)
        assertEquals(10, picked.distinctBy { it.host }.size)
        assertTrue(picked.none { it.host == "plain.example.com" })
        assertEquals(50, pickCandidates(links, 500).size)
    }

    @Test fun theBatchConfigGivesEachServerItsOwnPortAndRoute() {
        val links = listOf(parseVless(link("a.example.com", 443, "tls", "ws")), parseVless(link("b.example.com", 8443, "tls", "ws")))
        val json = JSONObject(XrayConfig.batchTest(links, 21000))
        val ins = json.getJSONArray("inbounds"); val outs = json.getJSONArray("outbounds"); val rules = json.getJSONObject("routing").getJSONArray("rules")
        assertEquals(2, ins.length()); assertEquals(2, outs.length()); assertEquals(2, rules.length())
        assertEquals(21001, ins.getJSONObject(1).getInt("port"))
        assertEquals("127.0.0.1", ins.getJSONObject(1).getString("listen"))
        assertEquals("o1", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("i1", rules.getJSONObject(1).getJSONArray("inboundTag").getString(0))
        assertEquals("b.example.com", outs.getJSONObject(1).getJSONObject("settings").getString("address"))
    }

    /** The real core with a batch config: the working server answers through its port, the dead one does not, and they do not mix. */
    @Test fun aRealBatchTellsAWorkingServerFromADeadOne() {
        org.junit.Assume.assumeTrue("needs the Xray that CI installs", uuid.isNotEmpty() && File(xray).exists() && pin.isNotEmpty())
        val good = parseVless(Cdn.link(uuid, "nf-test.example.com", "127.0.0.1", 8443))
        val dead = parseVless(Cdn.link(uuid, "nf-test.example.com", "127.0.0.1", 9))
        val json = JSONObject(XrayConfig.batchTest(listOf(good, dead), 21100))
        json.getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("tlsSettings").put("pinnedPeerCertSha256", pin)
        val file = File.createTempFile("xray-batch", ".json").also { it.writeText(json.toString()); it.deleteOnExit() }
        val process = ProcessBuilder(xray, "run", "-c", file.absolutePath).redirectErrorStream(true).start()
        val log = StringBuilder()
        Thread { process.inputStream.bufferedReader().forEachLine { synchronized(log) { log.appendLine(it) } } }.also { it.isDaemon = true }.start()
        try {
            Thread.sleep(2500)
            fun code(port: Int): Int = try {
                (URL("http://connectivitycheck.gstatic.com/generate_204").openConnection(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", port))) as HttpURLConnection)
                    .also { it.connectTimeout = 8000; it.readTimeout = 8000 }.responseCode
            } catch (e: Exception) { -1 }
            val goodCode = code(21100); val deadCode = code(21101)
            assertEquals("good server\n" + synchronized(log) { log.toString().takeLast(800) }, 204, goodCode)
            assertNotEquals("the dead server must not answer", 204, deadCode)
        } finally { process.destroy() }
    }
}
