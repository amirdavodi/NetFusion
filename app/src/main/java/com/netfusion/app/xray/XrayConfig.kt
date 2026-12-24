package com.netfusion.app.xray

import com.netfusion.app.data.Install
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
            .put("wsSettings", JSONObject().put("path", "/" + install.path).put("headers", JSONObject().put("Host", install.host)).also {
                // The first bytes travel inside the upgrade request, saving a round trip on every connection.
                if (earlyData) it.put("maxEarlyData", 2048).put("earlyDataHeaderName", "Sec-WebSocket-Protocol")
            })
        if (route.fragment) stream.put("sockopt", JSONObject().put("dialerProxy", "fragment"))
        return JSONObject().put("tag", "proxy").put("protocol", "vless")
            .put("settings", JSONObject().put("vnext", arr(JSONObject()
                .put("address", route.ip ?: install.host).put("port", route.port)
                .put("users", arr(JSONObject().put("id", install.uuid).put("encryption", "none"))))))
            .put("streamSettings", stream)
    }

    private fun outbounds(install: Install, route: Route, earlyData: Boolean): JSONArray {
        val list = JSONArray().put(proxy(install, route, earlyData))
        if (route.fragment) list.put(JSONObject().put("tag", "fragment").put("protocol", "freedom")
            .put("settings", JSONObject().put("fragment", JSONObject().put("packets", "tlshello").put("length", "100-200").put("interval", "1-2"))))
        return list.put(JSONObject().put("tag", "direct").put("protocol", "freedom"))
            .put(JSONObject().put("tag", "block").put("protocol", "blackhole"))
            .put(JSONObject().put("tag", "dns-out").put("protocol", "dns"))
    }

    private fun common(install: Install, route: Route, inbounds: JSONArray, log: String?, dns: List<String> = DEFAULT_DNS, earlyData: Boolean = false) = JSONObject()
        .put("log", JSONObject().put("loglevel", "warning").also { if (log != null) it.put("error", log) })
        // FakeDNS: apps get a temporary address and Xray sends the site's NAME to the Worker, which resolves it itself.
        // So lookups never cost a Worker connection and a poisoned local DNS cannot matter. Real DNS (over TCP through
        // the Worker, not 1.1.1.1 because the Worker cannot reach Cloudflare's own addresses) is only the fallback.
        .put("fakedns", arr(JSONObject().put("ipPool", "198.18.0.0/15").put("poolSize", 65535)))
        .put("dns", JSONObject().put("servers", JSONArray().put("fakedns").also { a -> dns.forEach { a.put("tcp://$it") } }).put("queryStrategy", "UseIPv4"))
        .put("inbounds", inbounds)
        .put("outbounds", outbounds(install, route, earlyData))
        .put("routing", JSONObject().put("domainStrategy", "AsIs").put("rules", arr(
            JSONObject().put("type", "field").put("port", "53").put("outboundTag", "dns-out"),
            // The Worker has no UDP: QUIC is refused so apps fall back to TCP at once.
            JSONObject().put("type", "field").put("network", "udp").put("port", "443").put("outboundTag", "block")
        )))

    private fun sniffing() = JSONObject().put("enabled", true).put("destOverride", arr("http", "tls", "fakedns"))

    /** The VPN: the TUN descriptor comes from the VpnService (XRAY_TUN_FD). */
    fun vpn(install: Install, route: Route, log: String? = null, dns: List<String> = DEFAULT_DNS, earlyData: Boolean = false): String = common(
        install, route,
        arr(
            JSONObject().put("tag", "tun").put("port", 0).put("protocol", "tun")
                .put("settings", JSONObject().put("name", "xray0").put("mtu", 1500)).put("sniffing", sniffing())
        ), log, dns, earlyData
    ).toString()

    /** Only the local SOCKS port: used to measure a route without starting the VPN. */
    fun probe(install: Install, route: Route, check: SocksCheck, log: String? = null): String =
        common(install, route, arr(socks(check)), log).toString()

    private fun socks(check: SocksCheck) = JSONObject().put("tag", "check").put("listen", "127.0.0.1").put("port", check.port)
        .put("protocol", "socks").put("settings", JSONObject().put("auth", "password").put("udp", false)
            .put("accounts", arr(JSONObject().put("user", check.user).put("pass", check.password))))
        .put("sniffing", sniffing())
}

class SocksCheck(val port: Int, val user: String, val password: String)
