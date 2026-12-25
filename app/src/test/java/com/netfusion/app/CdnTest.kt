package com.netfusion.app

import com.netfusion.app.cdn.*
import com.netfusion.app.cloudflare.Zone
import com.netfusion.app.servers.parseVless
import org.junit.Assert.*
import org.junit.Test
import java.util.Random

class CdnTest {
    private val uuid = "11111111-2222-3333-4444-555555555555"

    @Test fun pathAgreesWithTheInstallScript() {
        // printf 'nf-cdn:%s' "$UUID" | sha256sum | cut -c1-16  (what server/install.sh computes)
        assertEquals("/nf543498c324f91af5", Cdn.path(uuid))
        assertEquals("the UUID's case must not matter", Cdn.path(uuid), Cdn.path(uuid.uppercase()))
    }

    @Test fun theLinkIsAUsableVlessLink() {
        val s = parseVless(Cdn.link(uuid, "nf-abc12.example.com", "104.16.1.1", 8443))
        assertEquals("104.16.1.1", s.host); assertEquals(8443, s.port); assertEquals(uuid, s.uuid)
        assertEquals("tls", s.security); assertEquals("ws", s.network)
        assertEquals("nf-abc12.example.com", s.sni); assertEquals("nf-abc12.example.com", s.hostHeader)
        assertEquals("/nf543498c324f91af5", s.path)
        assertEquals("nf-abc12.example.com", parseVless(Cdn.link(uuid, "nf-abc12.example.com", null, 2053)).host)
    }

    @Test fun theVpnConfigOffersOnlyHttp11SoTheWebSocketUpgradeWorks() {
        val link = parseVless(Cdn.link(uuid, "nf-abc12.example.com", "104.16.1.1", 2053))
        val config = org.json.JSONObject(com.netfusion.app.xray.XrayConfig.vpnServer(link, "104.16.1.1", true))
        val proxy = config.getJSONArray("outbounds").getJSONObject(0)
        val stream = proxy.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network")); assertEquals("tls", stream.getString("security"))
        val tls = stream.getJSONObject("tlsSettings")
        assertEquals("nf-abc12.example.com", tls.getString("serverName"))
        assertEquals("""["http/1.1"]""", tls.getJSONArray("alpn").toString())
        val ws = stream.getJSONObject("wsSettings")
        assertEquals("/nf543498c324f91af5", ws.getString("path"))
        assertEquals("nf-abc12.example.com", ws.getJSONObject("headers").getString("Host"))
    }

    @Test fun tokenUrlAsksForExactlyTheThreePermissions() {
        val u = Cdn.tokenUrl()
        assertTrue(u.startsWith("https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys="))
        val decoded = java.net.URLDecoder.decode(u, "UTF-8")
        assertTrue(decoded, decoded.contains("""[{"key":"zone","type":"read"},{"key":"dns","type":"edit"},{"key":"zone_settings","type":"edit"}]"""))
        assertTrue(u.contains("accountId=%2A&zoneId=all"))
    }

    @Test fun sampledAddressesAreInsideCloudflareRanges() {
        val ips = Cdn.sample(150, Random(7))
        assertTrue("got ${ips.size}", ips.size in 100..260)
        assertEquals(ips.size, ips.toSet().size)
        assertTrue(ips.all { Cdn.contains(it) })
        assertFalse(Cdn.contains("8.8.8.8")); assertFalse(Cdn.contains("1.2.3.4"))
        assertTrue(Cdn.contains("104.16.0.1")); assertTrue(Cdn.contains("172.67.255.254"))
    }

    @Test fun theFirstTunnelMessageIsAValidVlessRequest() {
        val payload = "GET / HTTP/1.1\r\n\r\n".toByteArray()
        val b = Cdn.vlessRequest(uuid, "example.com", 80, payload)
        assertEquals(0, b[0].toInt())
        assertEquals("1111111122223333444455555555".take(8), b.slice(1..4).joinToString("") { "%02x".format(it) })
        assertEquals(uuid.replace("-", ""), b.slice(1..16).joinToString("") { "%02x".format(it) })
        assertEquals(0, b[17].toInt()); assertEquals(1, b[18].toInt())
        assertEquals(80, ((b[19].toInt() and 255) shl 8) or (b[20].toInt() and 255))
        assertEquals(2, b[21].toInt()); assertEquals("example.com".length, b[22].toInt())
        assertEquals("example.com", String(b, 23, 11))
        assertEquals("GET / HTTP/1.1\r\n\r\n", String(b, 34, b.size - 34))
    }

    @Test fun onlyARealNoContentAnswerCounts() {
        fun reply(text: String) = byteArrayOf(0, 0) + text.toByteArray()
        assertTrue(Cdn.isNoContent(reply("HTTP/1.1 204 No Content\r\n\r\n")))
        assertFalse("a captive portal or an error page is not a 204", Cdn.isNoContent(reply("HTTP/1.1 200 OK\r\n\r\n")))
        assertFalse(Cdn.isNoContent(reply("HTTP/1.1 3")))
        assertFalse(Cdn.isNoContent(ByteArray(0)))
    }

    private fun failed(code: Int?) = CdnOutcome("1.1.1.1", 8443, null, code, "x")

    @Test fun readsTheCloudflareErrorCodes() {
        val ok = CdnOutcome("1.1.1.1", 8443, CdnRoute("1.1.1.1", 8443, 100, 50), null, null)
        assertEquals(CdnDiagnosis.OK, diagnose(listOf(failed(521), ok)))
        assertEquals(CdnDiagnosis.ORIGIN_DOWN, diagnose(listOf(failed(521), failed(521), failed(522))))
        assertEquals(CdnDiagnosis.SSL_MODE, diagnose(listOf(failed(525), failed(525))))
        assertEquals(CdnDiagnosis.DNS_OR_PENDING, diagnose(listOf(failed(530))))
        assertEquals(CdnDiagnosis.PATH, diagnose(listOf(failed(404), failed(404), failed(521))))
        assertEquals(CdnDiagnosis.NO_CLOUDFLARE, diagnose(listOf(failed(null), failed(null))))
        assertEquals(CdnDiagnosis.NO_CLOUDFLARE, diagnose(emptyList()))
    }

    @Test fun ranksByRealMeasurementsAndKeepsOneEntryPerRoute() {
        val a = CdnRoute("1.1.1.1", 8443, 300, 200)   // 700
        val b = CdnRoute("2.2.2.2", 2053, 100, 100)   // 300
        val c = CdnRoute("2.2.2.2", 2053, 50, 400)    // duplicate address and port
        val d = CdnRoute("3.3.3.3", 443, 90, 90)      // 270
        assertEquals(listOf(d, b, a), rankRoutes(listOf(a, b, d), 20))
        assertEquals(1, rankRoutes(listOf(b, c)).size)
        assertEquals(2, rankRoutes(listOf(a, b, d), 2).size)
    }

    @Test fun savesAndRestoresRoutesAndConfig() {
        val routes = listOf(CdnRoute("1.1.1.1", 8443, 10, 20), CdnRoute("2.2.2.2", 2053, 30, 40))
        assertEquals(routes, routesFromJson(routesToJson(routes)))
        assertTrue(routesFromJson("not json").isEmpty()); assertTrue(routesFromJson(null).isEmpty())
        val c = CdnConfig("z1", "example.com", "nf-abc12.example.com", "203.0.113.7", uuid, "r1")
        assertEquals(c, CdnConfig.fromJson(c.toJson()))
        assertNull(CdnConfig.fromJson("{}")); assertNull(CdnConfig.fromJson(null))
    }

    private fun zone(name: String, status: String = "active", paused: Boolean = false) = Zone("id-$name", name, status, "Free Website", listOf("a.ns.cloudflare.com", "b.ns.cloudflare.com"), paused)

    @Test fun suggestsTheDomainThatIsSafestToChange() {
        val empty = CdnSetup.advise(zone("new.example"), 0, "full")
        val busy = CdnSetup.advise(zone("shop.example"), 6, "flexible")
        val pending = CdnSetup.advise(zone("later.example", "pending"), 0, null)
        val paused = CdnSetup.advise(zone("off.example", paused = true), 0, "full")
        assertTrue(empty.usable); assertTrue(busy.usable); assertFalse(pending.usable); assertFalse(paused.usable)
        assertEquals(listOf("new.example", "shop.example"), CdnSetup.rank(listOf(pending, busy, paused, empty)).take(2).map { it.zone.name })
        assertTrue(empty.reasons.map { it.first }.containsAll(listOf(Reason.NO_SITES, Reason.SSL_FULL)))
        assertTrue(busy.reasons.contains(Reason.HAS_SITES to "6")); assertTrue(busy.reasons.contains(Reason.SSL_CHANGE to "flexible"))
        assertTrue(pending.reasons.contains(Reason.NOT_ACTIVE to "pending"))
    }
}
