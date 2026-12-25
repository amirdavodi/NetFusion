package com.netfusion.app

import com.netfusion.app.cdn.*
import com.netfusion.app.cloudflare.CloudflareApi
import com.netfusion.app.cloudflare.CloudflareException
import com.netfusion.app.cloudflare.Zone
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.Random

class CdnSetupTest {
    private lateinit var server: MockWebServer
    private lateinit var api: CloudflareApi
    private val zone = Zone("z1", "example.com", "active", "Free Website", emptyList(), false)
    private val uuid = "11111111-2222-3333-4444-555555555555"

    @Before fun start() {
        server = MockWebServer().also { it.start() }
        api = CloudflareApi("test-token", server.url("/client/v4").toString().trimEnd('/'))
    }

    @After fun stop() = server.shutdown()

    private fun ok(result: String) = MockResponse().setBody("""{"success":true,"errors":[],"result":$result}""")
    private fun value(v: String) = ok("""{"id":"x","value":"$v"}""")

    @Test fun readsDomainsWithTheirNameServers() {
        server.enqueue(ok("""[{"id":"z1","name":"example.com","status":"active","paused":false,"plan":{"name":"Free Website"},"name_servers":["a.ns.cloudflare.com","b.ns.cloudflare.com"]},
            {"id":"z2","name":"later.example","status":"pending","paused":false,"plan":{"name":"Free Website"},"name_servers":["c.ns.cloudflare.com","d.ns.cloudflare.com"]}]"""))
        val zones = api.zones()
        assertEquals(listOf("example.com", "later.example"), zones.map { it.name })
        assertEquals("pending", zones[1].status)
        assertEquals(listOf("c.ns.cloudflare.com", "d.ns.cloudflare.com"), zones[1].nameServers)
        val r = server.takeRequest()
        assertEquals("Bearer test-token", r.getHeader("Authorization"))
        assertTrue(r.path!!.startsWith("/client/v4/zones?per_page=50"))
    }

    @Test fun refusesToTouchAnythingBeforeTheUserAgreesToChangeSsl() {
        server.enqueue(value("flexible"))
        val e = runCatching { CdnSetup.apply(api, zone, "203.0.113.7", uuid, allowSslChange = false) }.exceptionOrNull()
        assertTrue("got $e", e is NeedsSslChange)
        assertEquals("flexible", (e as NeedsSslChange).current)
        assertEquals("only the read happened", 1, server.requestCount)
        assertEquals("GET", server.takeRequest().method)
    }

    @Test fun setsUpTheDomainAndReadsEveryChangeBack() {
        server.enqueue(value("flexible"))        // GET ssl
        server.enqueue(value("off"))             // GET websockets
        server.enqueue(value("on"))              // PATCH websockets
        server.enqueue(value("on"))              // GET websockets (read back)
        server.enqueue(value("full"))            // PATCH ssl
        server.enqueue(value("full"))            // GET ssl (read back)
        server.enqueue(ok("[]"))                 // GET dns_records
        server.enqueue(ok("""{"id":"rec1","type":"A","name":"nf-abcde.example.com","content":"203.0.113.7","proxied":true}"""))
        val cfg = CdnSetup.apply(api, zone, "203.0.113.7", uuid, allowSslChange = true, random = Random(3))
        assertEquals("rec1", cfg.recordId); assertEquals("203.0.113.7", cfg.ip); assertEquals(uuid, cfg.uuid)
        assertTrue(cfg.host.startsWith("nf-") || cfg.host == "nf-abcde.example.com")

        val seen = (1..8).map { server.takeRequest() }
        assertEquals(listOf("GET /client/v4/zones/z1/settings/ssl", "GET /client/v4/zones/z1/settings/websockets",
            "PATCH /client/v4/zones/z1/settings/websockets", "GET /client/v4/zones/z1/settings/websockets",
            "PATCH /client/v4/zones/z1/settings/ssl", "GET /client/v4/zones/z1/settings/ssl"), seen.take(6).map { "${it.method} ${it.path}" })
        assertEquals("on", JSONObject(seen[2].body.readUtf8()).getString("value"))
        assertEquals("full", JSONObject(seen[4].body.readUtf8()).getString("value"))
        assertTrue(seen[6].path!!.startsWith("/client/v4/zones/z1/dns_records"))
        val post = JSONObject(seen[7].body.readUtf8())
        assertEquals("POST", seen[7].method)
        assertEquals("A", post.getString("type")); assertEquals("203.0.113.7", post.getString("content"))
        assertTrue(post.getBoolean("proxied")); assertTrue(post.getString("name").matches(Regex("nf-[a-z0-9]{5}\\.example\\.com")))
    }

    @Test fun changesNothingWhenTheDomainIsAlreadyReadyAndReusesItsRecord() {
        server.enqueue(value("full")); server.enqueue(value("on"))
        server.enqueue(ok("""[{"id":"rec9","type":"A","name":"nf-old12.example.com","content":"203.0.113.7","proxied":true},
            {"id":"rec1","type":"A","name":"www.example.com","content":"198.51.100.1","proxied":true}]"""))
        val cfg = CdnSetup.apply(api, zone, "203.0.113.7", uuid, allowSslChange = false)
        assertEquals("rec9", cfg.recordId); assertEquals("nf-old12.example.com", cfg.host)
        assertEquals(3, server.requestCount)
        assertTrue((1..3).all { server.takeRequest().method == "GET" })
    }

    @Test fun reportsAChangeThatCloudflareDidNotKeep() {
        server.enqueue(value("flexible")); server.enqueue(value("on"))
        server.enqueue(value("full"))            // PATCH ssl "succeeds"
        server.enqueue(value("flexible"))        // but reading it back shows the old value
        val e = runCatching { CdnSetup.apply(api, zone, "203.0.113.7", uuid, allowSslChange = true) }.exceptionOrNull()
        assertTrue("got $e", e is IllegalStateException)
        assertTrue(e!!.message!!.contains("SSL"))
    }

    @Test fun explainsAMissingPermission() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}"""))
        val e = runCatching { api.zones() }.exceptionOrNull() as CloudflareException
        val text = CloudflareApi.explainCdn(e, false)
        assertTrue(text, text.contains("Zone Read") && text.contains("DNS Edit") && text.contains("Zone Settings Edit"))
    }
}
