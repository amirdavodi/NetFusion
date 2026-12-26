package com.netfusion.app.data

import android.content.Context
import com.netfusion.app.cdn.CdnConfig
import com.netfusion.app.cdn.CdnRoute
import com.netfusion.app.cdn.routesFromJson
import com.netfusion.app.cdn.routesToJson
import com.netfusion.app.servers.ServerLink
import com.netfusion.app.servers.parseVless
import java.util.Locale

/** What the installer created on the user's own Cloudflare account. Nothing here leaves the phone. */
data class Install(
    val account: String, val script: String, val host: String, val uuid: String, val path: String,
    /** Secret part of the subscription address; empty until the subscription is enabled (older installs). */
    val sub: String = ""
) {
    /** The address to paste into v2box / v2rayNG, or null while the subscription is not enabled. */
    val subUrl: String? get() = if (sub.isEmpty()) null else "https://$host/sub/$sub"

    /** A standard VLESS link, so the Worker can already be tried in any VLESS client. */
    val link: String get() = linkFor(null, 443)

    /** The same Worker reached through [ip] (null: by name) on [port]; the SNI and Host stay the Worker's own name. */
    fun linkFor(ip: String?, port: Int): String =
        "vless://$uuid@${ip ?: host}:$port?encryption=none&security=tls&sni=$host&fp=chrome&type=ws&host=$host&path=%2F$path#NF-${ip ?: "dns"}-$port"
}

class Store(context: Context) {
    private val p = context.getSharedPreferences("netfusion", Context.MODE_PRIVATE)

    var persian: Boolean
        get() = p.getBoolean("fa", Locale.getDefault().language == "fa")
        set(v) = p.edit().putBoolean("fa", v).apply()

    var install: Install?
        get() {
            val account = p.getString("i_account", null) ?: return null
            return Install(
                account, p.getString("i_script", "")!!, p.getString("i_host", "")!!,
                p.getString("i_uuid", "")!!, p.getString("i_path", "")!!, p.getString("i_sub", "")!!
            )
        }
        set(v) {
            val e = p.edit()
            if (v == null) listOf("i_account", "i_script", "i_host", "i_uuid", "i_path", "i_sub").forEach { e.remove(it) }
            else e.putString("i_account", v.account).putString("i_script", v.script).putString("i_host", v.host)
                .putString("i_uuid", v.uuid).putString("i_path", v.path).putString("i_sub", v.sub)
            e.apply()
        }

    /** The radar's measured routes for one network (Wi-Fi, or one mobile operator), as JSON. */
    fun radar(key: String): String? = p.getString("radar_$key", null)
    fun setRadar(key: String, json: String) = p.edit().putString("radar_$key", json).apply()

    /** The route the VPN uses: a Cloudflare address picked by the radar (null: by name) and its port. */
    var routeIp: String?
        get() = p.getString("route_ip", null)
        set(v) = p.edit().apply { if (v == null) remove("route_ip") else putString("route_ip", v) }.apply()
    var routePort: Int
        get() = p.getInt("route_port", 443)
        set(v) = p.edit().putInt("route_port", v).apply()
    /** What was last published to the subscription: how many routes and when (epoch ms, 0 = never). */
    var subCount: Int
        get() = p.getInt("sub_count", 0)
        set(v) = p.edit().putInt("sub_count", v).apply()
    var subAt: Long
        get() = p.getLong("sub_at", 0)
        set(v) = p.edit().putLong("sub_at", v).apply()

    /** CDN mode: share one WebSocket between connections (faster new connections, but one slow flow can hold the others back). */
    var cdnMux: Boolean
        get() = p.getBoolean("cdn_mux", true)
        set(v) = p.edit().putBoolean("cdn_mux", v).apply()

    /** TLS fragmenting of the first packets, like the Nova clients. */
    var fragment: Boolean
        get() = p.getBoolean("fragment", true)
        set(v) = p.edit().putBoolean("fragment", v).apply()

    /** Upstream DNS servers Xray uses behind FakeDNS (reached through the Worker over TCP). */
    var dns1: String
        get() = p.getString("dns1", "8.8.8.8")!!
        set(v) = p.edit().putString("dns1", v).apply()
    var dns2: String
        get() = p.getString("dns2", "8.8.4.4")!!
        set(v) = p.edit().putString("dns2", v).apply()

    /** Split tunneling: "off", "exclude" (selected apps bypass the VPN) or "only" (only selected apps use it). */
    var splitMode: String
        get() = p.getString("split_mode", "off")!!
        set(v) = p.edit().putString("split_mode", v).apply()
    var splitApps: Set<String>
        get() = p.getStringSet("split_apps", emptySet())!!.toSet()
        set(v) = p.edit().putStringSet("split_apps", v).apply()

    /** Turn the VPN on by itself when the app opens (only once the system VPN permission was already granted). */
    var autoConnect: Boolean
        get() = p.getBoolean("auto_connect", false)
        set(v) = p.edit().putBoolean("auto_connect", v).apply()

    /** Version of the Worker code last uploaded from this phone (0 = unknown / older). */
    var workerV: Int
        get() = p.getInt("worker_v", 0)
        set(v) = p.edit().putInt("worker_v", v).apply()

    /** Send the first bytes inside the WebSocket upgrade request. Only used when the uploaded Worker supports it. */
    var earlyData: Boolean
        get() = p.getBoolean("early_data", true)
        set(v) = p.edit().putBoolean("early_data", v).apply()

    /** Servers added from `vless://` links or subscriptions (raw links, as JSON). */
    private var rawServers: List<String>
        get() = runCatching { org.json.JSONArray(p.getString("servers", "[]")).let { a -> (0 until a.length()).map { a.getString(it) } } }.getOrDefault(emptyList())
        set(v) = p.edit().putString("servers", org.json.JSONArray(v).toString()).apply()

    fun servers(): List<ServerLink> = rawServers.mapNotNull { runCatching { parseVless(it) }.getOrNull() }

    /** The server in use: the raw link, or "" for the Cloudflare Worker mode. */
    var activeServer: String
        get() = p.getString("active_server", "")!!
        set(v) = p.edit().putString("active_server", v).apply()

    fun activeServerLink(): ServerLink? = servers().firstOrNull { it.raw == activeServer }

    /** Adds the servers that are new. The first one added becomes the active one when nothing server-based was active. */
    fun addServers(links: List<ServerLink>): Int {
        val have = rawServers
        val fresh = links.filter { it.raw !in have }.distinctBy { it.raw }
        if (fresh.isEmpty()) return 0
        rawServers = have + fresh.map { it.raw }
        if (activeServerLink() == null) activeServer = fresh.first().raw
        return fresh.size
    }

    /** The Cloudflare CDN set up in the user's own account (null: not set up). */
    fun cdn(): CdnConfig? = CdnConfig.fromJson(p.getString("cdn", null))
    fun setCdn(c: CdnConfig?) = p.edit().apply { if (c == null) remove("cdn") else putString("cdn", c.toJson()) }.apply()

    /** The CDN routes the radar measured on one network (Wi-Fi, or one operator), best first. */
    fun cdnRoutes(networkKey: String): List<CdnRoute> = routesFromJson(p.getString("cdn_routes_$networkKey", null))
    fun setCdnRoutes(networkKey: String, routes: List<CdnRoute>) = p.edit().putString("cdn_routes_$networkKey", routesToJson(routes)).apply()

    /** The free servers measured on one network, best first. */
    fun freeServers(networkKey: String): List<com.netfusion.app.free.FreeEntry> = com.netfusion.app.free.freeFromJson(p.getString("free_$networkKey", null))
    fun setFreeServers(networkKey: String, list: List<com.netfusion.app.free.FreeEntry>) = p.edit().putString("free_$networkKey", com.netfusion.app.free.freeToJson(list)).apply()

    /** SSH host keys the user confirmed: "host:port" -> `SHA256:` fingerprint. Public information, not a secret. */
    fun pinnedHostKey(hostPort: String): String? = p.getString("ssh_key_$hostPort", null)
    fun pinHostKey(hostPort: String, fingerprint: String) = p.edit().putString("ssh_key_$hostPort", fingerprint).apply()

    fun removeServer(raw: String) {
        rawServers = rawServers.filter { it != raw }
        if (activeServer == raw) activeServer = rawServers.firstOrNull().orEmpty()
    }
}
