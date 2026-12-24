package com.netfusion.app

import com.netfusion.app.data.Install
import com.netfusion.app.xray.Route
import com.netfusion.app.xray.XrayConfig
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class XrayConfigTest {
    private val install = Install("acc", "nf-x", "nf-x.me.workers.dev", "11111111-2222-3333-4444-555555555555", "secretpath")

    @Test fun vpnConfigHasTunWsTlsChromeAndFragment() {
        val c = JSONObject(XrayConfig.vpn(install, Route("104.16.1.1", 2053, true)))
        assertEquals("tun", c.getJSONArray("inbounds").getJSONObject(0).getString("protocol"))
        val proxy = c.getJSONArray("outbounds").getJSONObject(0)
        val vnext = proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0)
        assertEquals("104.16.1.1", vnext.getString("address"))
        assertEquals(2053, vnext.getInt("port"))
        assertEquals(install.uuid, vnext.getJSONArray("users").getJSONObject(0).getString("id"))
        val stream = proxy.getJSONObject("streamSettings")
        assertEquals("ws", stream.getString("network"))
        assertEquals("/secretpath", stream.getJSONObject("wsSettings").getString("path"))
        assertEquals(install.host, stream.getJSONObject("wsSettings").getJSONObject("headers").getString("Host"))
        assertEquals("chrome", stream.getJSONObject("tlsSettings").getString("fingerprint"))
        assertEquals(install.host, stream.getJSONObject("tlsSettings").getString("serverName"))
        assertEquals("fragment", stream.getJSONObject("sockopt").getString("dialerProxy"))
        val tags = (0 until c.getJSONArray("outbounds").length()).map { c.getJSONArray("outbounds").getJSONObject(it).getString("tag") }
        assertTrue(tags.containsAll(listOf("proxy", "fragment", "direct", "block", "dns-out")))
        assertEquals("proxy", tags[0])
    }

    @Test fun withoutFragmentThereIsNoDialerProxy() {
        val c = JSONObject(XrayConfig.vpn(install, Route(null, 443, false)))
        val proxy = c.getJSONArray("outbounds").getJSONObject(0)
        assertFalse(proxy.getJSONObject("streamSettings").has("sockopt"))
        assertEquals(install.host, proxy.getJSONObject("settings").getJSONArray("vnext").getJSONObject(0).getString("address"))
        assertEquals(4, c.getJSONArray("outbounds").length())
    }

    @Test fun dnsAvoidsCloudflareAddressesAndQuicIsBlocked() {
        val c = JSONObject(XrayConfig.vpn(install, Route(null)))
        val servers = c.getJSONObject("dns").getJSONArray("servers")
        assertTrue((0 until servers.length()).none { servers.getString(it).contains("1.1.1.1") })
        val rules = c.getJSONObject("routing").getJSONArray("rules")
        assertEquals("dns-out", rules.getJSONObject(0).getString("outboundTag"))
        assertEquals("block", rules.getJSONObject(1).getString("outboundTag"))
        assertEquals("443", rules.getJSONObject(1).getString("port"))
    }

    @Test fun fakeDnsResolvesNamesAtTheWorkerInsteadOfThroughTheTunnel() {
        val c = JSONObject(XrayConfig.vpn(install, Route("1.2.3.4", 443)))
        assertEquals("fakedns", c.getJSONObject("dns").getJSONArray("servers").getString(0))
        assertEquals("198.18.0.0/15", c.getJSONArray("fakedns").getJSONObject(0).getString("ipPool"))
        val override = c.getJSONArray("inbounds").getJSONObject(0).getJSONObject("sniffing").getJSONArray("destOverride")
        assertTrue((0 until override.length()).map { override.getString(it) }.containsAll(listOf("http", "tls", "fakedns")))
    }

    @Test fun customDnsServersBecomeTheUpstreamAfterFakeDns() {
        val c = JSONObject(XrayConfig.vpn(install, Route("1.2.3.4", 443), null, listOf("9.9.9.9", "94.140.14.14")))
        val servers = c.getJSONObject("dns").getJSONArray("servers")
        assertEquals(listOf("fakedns", "tcp://9.9.9.9", "tcp://94.140.14.14"), (0 until servers.length()).map { servers.getString(it) })
    }

    @Test fun earlyDataIsOnlyAskedForWhenAllowed() {
        fun ws(early: Boolean) = JSONObject(XrayConfig.vpn(install, Route("1.2.3.4", 443), null, XrayConfig.DEFAULT_DNS, early))
            .getJSONArray("outbounds").getJSONObject(0).getJSONObject("streamSettings").getJSONObject("wsSettings")
        assertFalse(ws(false).has("maxEarlyData"))
        assertEquals(2048, ws(true).getInt("maxEarlyData"))
        assertEquals("Sec-WebSocket-Protocol", ws(true).getString("earlyDataHeaderName"))
    }

    @Test fun fragmentsAreSentQuickly() {
        val outs = JSONObject(XrayConfig.vpn(install, Route("1.2.3.4", 443))).getJSONArray("outbounds")
        val fragment = (0 until outs.length()).map { outs.getJSONObject(it) }.first { it.getString("tag") == "fragment" }
        assertEquals("1-2", fragment.getJSONObject("settings").getJSONObject("fragment").getString("interval"))
    }
}
