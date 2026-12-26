package com.netfusion.app.cdn

import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.Random

/** What the app set up in the user's Cloudflare account: [host] is proxied by Cloudflare and points at [ip]. */
data class CdnConfig(val zoneId: String, val zone: String, val host: String, val ip: String, val uuid: String, val recordId: String = "") {
    fun toJson(): String = JSONObject().put("zoneId", zoneId).put("zone", zone).put("host", host).put("ip", ip).put("uuid", uuid).put("recordId", recordId).toString()

    companion object {
        fun fromJson(text: String?): CdnConfig? = runCatching {
            val o = JSONObject(text ?: return null)
            CdnConfig(o.getString("zoneId"), o.getString("zone"), o.getString("host"), o.getString("ip"), o.getString("uuid"), o.optString("recordId"))
        }.getOrNull()
    }
}

/** One measured way in: a Cloudflare address and port, how long the connection took to open and a real request through the tunnel. */
data class CdnRoute(val ip: String, val port: Int, val openMs: Long, val tunnelMs: Long, val kbps: Long = -1) {
    /** Lower is better: opening the connection plus twice the time a real request took through the tunnel. */
    val score get() = openMs + 2 * tunnelMs

    /** [kbps] is the speed of a real ~300 KB download through this route: -1 not measured, 0 it stalled, otherwise kilobit per second. */
    val carriesDownloads get() = kbps > 0
}

fun routesToJson(routes: List<CdnRoute>): String = JSONArray().also { a ->
    routes.forEach { a.put(JSONObject().put("ip", it.ip).put("port", it.port).put("open", it.openMs).put("tunnel", it.tunnelMs).put("kbps", it.kbps)) }
}.toString()

fun routesFromJson(text: String?): List<CdnRoute> = runCatching {
    val a = JSONArray(text ?: return emptyList())
    (0 until a.length()).map { a.getJSONObject(it) }.map { CdnRoute(it.getString("ip"), it.getInt("port"), it.getLong("open"), it.getLong("tunnel"), it.optLong("kbps", -1)) }
}.getOrDefault(emptyList())

/** Pure logic of the Cloudflare CDN mode (unit tested). The server side lives in server/install.sh and must agree with [path]. */
object Cdn {
    /** Stored as the active server to mean "use the CDN routes". */
    const val MARKER = "cdn"

    /** HTTPS ports Cloudflare proxies. 443 is left out: the server's Reality inbound owns it. */
    val PORTS = listOf(8443, 2053, 2083, 2087, 2096)

    /** Cloudflare's published IPv4 ranges (cloudflare.com/ips, unchanged since 2021). */
    val RANGES = listOf(
        "173.245.48.0/20", "103.21.244.0/22", "103.22.200.0/22", "103.31.4.0/22", "141.101.64.0/18", "108.162.192.0/18",
        "190.93.240.0/20", "188.114.96.0/20", "197.234.240.0/22", "198.41.128.0/17", "162.158.0.0/15", "104.16.0.0/13",
        "104.24.0.0/14", "172.64.0.0/13", "131.0.72.0/22"
    )

    private fun sha256Hex(s: String) = MessageDigest.getInstance("SHA-256").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

    /** The WebSocket path of the server's CDN inbound. Derived from the UUID, so the app and the script need no extra state. */
    fun path(uuid: String): String = "/nf" + sha256Hex("nf-cdn:" + uuid.lowercase()).take(16)

    /**
     * A normal VLESS link that reaches the CDN inbound through [ip] (null: by name, with the phone's own DNS).
     * alpn=http/1.1 is required: a WebSocket cannot be upgraded over the HTTP/2 that Cloudflare would otherwise pick.
     */
    fun link(uuid: String, host: String, ip: String?, port: Int): String =
        "vless://$uuid@${ip ?: host}:$port?encryption=none&security=tls&sni=$host&fp=chrome&alpn=http/1.1&type=ws&host=$host" +
            "&path=${URLEncoder.encode(path(uuid), "UTF-8")}#NF-CDN-${ip ?: "dns"}-$port"

    /** Opens Cloudflare's "create token" page with exactly the three permissions the app needs already ticked. */
    fun tokenUrl(): String {
        val permissions = """[{"key":"zone","type":"read"},{"key":"dns","type":"edit"},{"key":"zone_settings","type":"edit"}]"""
        return "https://dash.cloudflare.com/profile/api-tokens?permissionGroupKeys=" + URLEncoder.encode(permissions, "UTF-8") +
            "&accountId=%2A&zoneId=all&name=NetFusion"
    }

    private fun parse(ip: String): Long {
        val p = ip.split('.')
        var v = 0L
        for (x in p) v = (v shl 8) or x.toLong()
        return v
    }

    private fun format(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

    fun contains(ip: String): Boolean {
        val v = runCatching { parse(ip) }.getOrNull() ?: return false
        return RANGES.any {
            val base = parse(it.substringBefore('/'))
            v in base until base + (1L shl (32 - it.substringAfter('/').toInt()))
        }
    }

    /** About [total] distinct random addresses spread over the ranges in proportion to their size (at least 4 each). */
    fun sample(total: Int, random: Random): List<String> {
        val sizes = RANGES.map { 1L shl (32 - it.substringAfter('/').toInt()) }
        val all = sizes.sum().toDouble()
        return RANGES.flatMapIndexed { i, cidr ->
            val base = parse(cidr.substringBefore('/'))
            val want = maxOf(4, Math.round(total * sizes[i] / all).toInt())
            generateSequence { format(base + 1 + (random.nextDouble() * (sizes[i] - 2)).toLong()) }.distinct().take(want).toList()
        }.distinct()
    }

    /** The first message of a VLESS tunnel (TCP to [host]:[port]) with [payload] right behind the header. */
    fun vlessRequest(uuid: String, host: String, port: Int, payload: ByteArray): ByteArray {
        val id = uuid.replace("-", "")
        require(id.length == 32) { "bad UUID" }
        val name = host.toByteArray()
        require(name.size in 1..255) { "bad host" }
        val out = ByteArrayOutputStream()
        out.write(0)                                   // protocol version
        for (i in 0 until 16) out.write(id.substring(i * 2, i * 2 + 2).toInt(16))
        out.write(0)                                   // no add-ons
        out.write(1)                                   // command: TCP
        out.write(port shr 8); out.write(port and 255)
        out.write(2); out.write(name.size); out.write(name) // address type: domain name
        out.write(payload)
        return out.toByteArray()
    }

    /** True when [response] (VLESS reply header, then HTTP) starts with an HTTP 204. */
    fun isNoContent(response: ByteArray): Boolean {
        val skip = if (response.size >= 2 && response[0].toInt() == 0) 2 + (response[1].toInt() and 255) else 0
        if (response.size < skip + 12) return false
        return String(response, skip, 12, Charsets.ISO_8859_1).let { it == "HTTP/1.1 204" || it == "HTTP/1.0 204" }
    }
}

/** What went wrong when no route worked, from the HTTP codes Cloudflare answered with. */
enum class CdnDiagnosis { OK, ORIGIN_DOWN, SSL_MODE, DNS_OR_PENDING, PATH, NO_CLOUDFLARE, OTHER }

class CdnOutcome(val ip: String, val port: Int, val route: CdnRoute?, val httpCode: Int?, val error: String?)

fun diagnose(outcomes: List<CdnOutcome>): CdnDiagnosis {
    if (outcomes.any { it.route != null }) return CdnDiagnosis.OK
    val codes = outcomes.mapNotNull { it.httpCode }
    if (codes.isEmpty()) return CdnDiagnosis.NO_CLOUDFLARE
    return when (codes.groupingBy { it }.eachCount().maxByOrNull { it.value }!!.key) {
        521, 522, 523, 524 -> CdnDiagnosis.ORIGIN_DOWN
        525, 526 -> CdnDiagnosis.SSL_MODE
        530, 1016, 1001, 403 -> CdnDiagnosis.DNS_OR_PENDING
        400, 404 -> CdnDiagnosis.PATH
        else -> CdnDiagnosis.OTHER
    }
}
