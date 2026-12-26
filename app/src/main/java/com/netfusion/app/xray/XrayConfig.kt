package com.netfusion.app.xray

import com.netfusion.app.data.Install
import com.netfusion.app.servers.ServerLink
import org.json.JSONArray
import org.json.JSONObject

/** How the app reaches the Worker. [ip] null means "by name, with the phone's own DNS". */
data class Route(val ip: String?, val port: Int = 443, val fragment: Boolean = true)

/**
 * The Xray configuration for one connection. Pure functions over JSON, so it is unit tested without a phone.
 * Like the Nova clients it uses a Chrome TLS fingerprint and (optionally) fragments the TLS hello.
 */
object XrayConfig {
    val DEFAULT_DNS = listOf("8.8.8.8", "8.8.4.4")
    private fun arr(vararg items: Any) = JSONArray().also { a -> items.forEach { a.put(it) } }

    private fun proxy(install: Install, route: Route, earlyData: Boolean): JSONObject {
        val stream = JSONObject()
            .put("network", "ws").put("security", "tls")
            .put("tlsSettings", JSONObject().put("serverName", install.host).put("fingerprint", "chrome").put("alpn", arr("http/1.1")))
            .put("wsSettings", JSONObject().put("path", "/" + install.path).put("host", install.host).also {
                // The first bytes travel inside the upgrade request, saving a round trip on every connection.
                if (earlyData) it.put("maxEarlyData", 2048).put("earlyDataHeaderName", "Sec-WebSocket-Protocol")
            })
        if (route.fragment) stream.put("sockopt", JSONObject().put("dialerProxy", "fragment"))
        return JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", JSONObject() // Xray 26+: flat settings, "vnext" was removed
                .put("address", route.ip ?: install.host).put("port", route.port)
                .put("id", install.uuid).put("encryption", "none"))
            .put("streamSettings", stream)
    }

    private fun fragmentOutbound() = JSONObject().put("tag", "fragment").put("protocol", "freedom")
        .put("settings", JSONObject().put("fragment", JSONObject().put("packets", "tlshello").put("length", "100-200").put("interval", "1-2")))

    private fun withTail(list: JSONArray, fragment: Boolean): JSONArray {
        if (fragment) list.put(fragmentOutbound())
        return list.put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
            .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
    }

    private fun outbounds(install: Install, route: Route, earlyData: Boolean): JSONArray =
        withTail(JSONArray().put(proxy(install, route, earlyData)), route.fragment)

    /** A normal VLESS server (Reality, TLS or plain), addressed by [address] (already resolved before the VPN exists). */
    internal fun serverProxy(link: ServerLink, address: String, fragment: Boolean, tag: String = "proxy"): JSONObject {
        val stream = JSONObject().put("network", link.network)
        when (link.security) {
            "reality" -> stream.put("security", "reality").put("realitySettings", JSONObject()
                .put("serverName", link.sni).put("fingerprint", link.fingerprint).put("publicKey", link.publicKey)
                .put("shortId", link.shortId).also { if (link.spiderX.isNotEmpty()) it.put("spiderX", link.spiderX) })
            "tls" -> stream.put("security", "tls").put("tlsSettings", JSONObject()
                .put("serverName", link.sni.ifBlank { link.host }).put("fingerprint", link.fingerprint)
                .also { if (link.alpn.isNotEmpty()) it.put("alpn", JSONArray(link.alpn)) })
            else -> stream.put("security", "none")
        }
        when (link.network) {
            "ws" -> stream.put("wsSettings", JSONObject().put("path", link.path.ifBlank { "/" })
                .put("host", link.hostHeader.ifBlank { link.sni.ifBlank { link.host } }))
            "grpc" -> stream.put("grpcSettings", JSONObject().put("serviceName", link.serviceName))
        }
        if (fragment && link.security == "tls") stream.put("sockopt", JSONObject().put("dialerProxy", "fragment"))
        val user = JSONObject().put("id", link.uuid).put("encryption", "none").also { if (link.flow.isNotEmpty()) it.put("flow", link.flow) }
        return JSONObject().put("tag", tag).put("protocol", "vless")
            .put("settings", user.put("address", address).put("port", link.port)) // Xray 26+: flat settings, no "vnext"
            .put("streamSettings", stream)
    }

    private fun common(outbounds: JSONArray, inbounds: JSONArray, log: String?, dns: List<String> = DEFAULT_DNS, logLevel: String = "warning") = JSONObject()
        .put("log", JSONObject().put("loglevel", logLevel).also { if (log != null) it.put("error", log) })
        // FakeDNS: apps get a temporary address and Xray sends the site's NAME to the Worker, which resolves it itself.
        // So lookups never cost a Worker connection and a poisoned local DNS cannot matter. Real DNS (over TCP through
        // the Worker, not 1.1.1.1 because the Worker cannot reach Cloudflare's own addresses) is only the fallback.
        .put("fakedns", arr(JSONObject().put("ipPool", "198.18.0.0/15").put("poolSize", 65535)))
        .put("dns", JSONObject().put("servers", JSONArray().put("fakedns").also { a -> dns.forEach { a.put("tcp://$it") } }).put("queryStrategy", "UseIPv4"))
        .put("inbounds", inbounds)
        .put("outbounds", outbounds)
        .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", arr(
            JSONObject().put("type", "field").put("port", "53").put("outboundTag", "dns-out"),
            // The Worker has no UDP: QUIC is refused so apps fall back to TCP at once.
            JSONObject().put("type", "field").put("network", "udp").put("port", "443").put("outboundTag", "block")
        )))

    private fun sniffing() = JSONObject().put("enabled", true).put("destOverride", arr("http", "tls", "fakedns"))

    /** The VPN: the TUN descriptor comes from the VpnService (XRAY_TUN_FD). */
    fun vpn(install: Install, route: Route, log: String? = null, dns: List<String> = DEFAULT_DNS, earlyData: Boolean = false): String =
        common(outbounds(install, route, earlyData), tunInbound(), log, dns).toString()

    /** The VPN through a normal VLESS server instead of the Worker. */
    fun vpnServer(link: ServerLink, address: String, fragment: Boolean, log: String? = null, dns: List<String> = DEFAULT_DNS, mux: Boolean = false, logLevel: String = "warning"): String =
        common(withTail(JSONArray().put(serverProxy(link, address, fragment).also { if (mux) it.put("mux", muxSettings()) }), fragment && link.security == "tls"), tunInbound(), log, dns, logLevel).toString()

    /** Many connections share one WebSocket: a fresh connection no longer pays for a new TLS + WebSocket handshake through the CDN. */
    fun muxSettings() = JSONObject().put("enabled", true).put("concurrency", 8).put("xudpConcurrency", 16).put("xudpProxyUDP443", "reject")

    private fun tunInbound() = arr(
        JSONObject().put("tag", "tun").put("port", 0).put("protocol", "tun")
            .put("settings", JSONObject().put("name", "xray0").put("mtu", 1500)).put("sniffing", sniffing())
    )

    /**
     * One Xray instance that tests many servers at once: server k is reachable only through the local SOCKS port
     * [basePort]+k (no authentication, 127.0.0.1, alive for the seconds of the test). No VPN is involved.
     */
    fun batchTest(links: List<ServerLink>, basePort: Int): String {
        val outs = JSONArray(); val ins = JSONArray(); val rules = JSONArray()
        links.forEachIndexed { k, link ->
            outs.put(serverProxy(link, link.host, false, "o$k"))
            ins.put(JSONObject().put("tag", "i$k").put("listen", "127.0.0.1").put("port", basePort + k).put("protocol", "socks")
                .put("settings", JSONObject().put("auth", "noauth").put("udp", false)))
            rules.put(JSONObject().put("type", "field").put("inboundTag", arr("i$k")).put("outboundTag", "o$k"))
        }
        return JSONObject().put("log", JSONObject().put("loglevel", "none")).put("inbounds", ins).put("outbounds", outs)
            .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", rules)).toString()
    }

    /** Only the local SOCKS port: used to measure a route without starting the VPN. */
    fun probe(install: Install, route: Route, check: SocksCheck, log: String? = null): String =
        common(outbounds(install, route, false), arr(socks(check)), log).toString()

    private fun socks(check: SocksCheck) = JSONObject().put("tag", "check").put("listen", "127.0.0.1").put("port", check.port)
        .put("protocol", "socks").put("settings", JSONObject().put("auth", "password").put("udp", false)
            .put("accounts", arr(JSONObject().put("user", check.user).put("pass", check.password))))
        .put("sniffing", sniffing())
}

class SocksCheck(val port: Int, val user: String, val password: String)
