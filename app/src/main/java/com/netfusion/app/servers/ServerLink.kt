package com.netfusion.app.servers

import java.net.URLDecoder

/** One VLESS server taken from a `vless://` link. Every field was validated by [parseVless]. */
data class ServerLink(
    val raw: String, val name: String, val uuid: String, val host: String, val port: Int,
    val security: String,          // none, tls or reality
    val sni: String, val fingerprint: String, val publicKey: String, val shortId: String, val spiderX: String,
    val flow: String,
    val network: String,           // tcp, ws or grpc
    val path: String, val hostHeader: String, val serviceName: String, val alpn: List<String>
) {
    val label get() = name.ifBlank { "$host:$port" }
    val kind get() = "$network+$security"
}

/** A link that cannot be used; [message] says why, in plain English. */
class LinkException(message: String) : Exception(message)

private val UUID_RE = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
private val KEY_RE = Regex("^[A-Za-z0-9_-]{43}$")
private val SID_RE = Regex("^[0-9a-fA-F]{0,16}$")
private val HOST_RE = Regex("^[A-Za-z0-9._-]+$")

private fun decode(s: String) = try { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") } catch (e: Exception) { s }

/** Parses `vless://uuid@host:port?params#name`. Anything the app cannot honestly carry out is refused, not guessed. */
fun parseVless(text: String): ServerLink {
    val raw = text.trim()
    if (!raw.startsWith("vless://", ignoreCase = true)) throw LinkException("not a vless:// link")
    val rest = raw.substring(8)
    val hashAt = rest.indexOf('#')
    val name = if (hashAt >= 0) decode(rest.substring(hashAt + 1)).trim() else ""
    val main = if (hashAt >= 0) rest.substring(0, hashAt) else rest
    val queryAt = main.indexOf('?')
    val authority = (if (queryAt >= 0) main.substring(0, queryAt) else main).trimEnd('/')
    val query = if (queryAt >= 0) main.substring(queryAt + 1) else ""

    val at = authority.lastIndexOf('@')
    if (at < 0) throw LinkException("the link has no user id")
    val uuid = authority.substring(0, at)
    if (!UUID_RE.matches(uuid)) throw LinkException("the user id is not a valid UUID")

    val hostPort = authority.substring(at + 1)
    val host: String
    val portText: String
    if (hostPort.startsWith("[")) {
        val end = hostPort.indexOf(']')
        if (end < 0 || hostPort.getOrNull(end + 1) != ':') throw LinkException("the address is malformed")
        host = hostPort.substring(1, end); portText = hostPort.substring(end + 2)
    } else {
        val colon = hostPort.lastIndexOf(':')
        if (colon < 0) throw LinkException("the link has no port")
        host = hostPort.substring(0, colon); portText = hostPort.substring(colon + 1)
    }
    val port = portText.toIntOrNull()?.takeIf { it in 1..65535 } ?: throw LinkException("the port is not valid")
    if (host.isEmpty() || !(HOST_RE.matches(host) || host.contains(':'))) throw LinkException("the server address is not valid")

    val q = query.split('&').filter { it.contains('=') }.associate { it.substringBefore('=').lowercase() to decode(it.substringAfter('=')) }
    val encryption = q["encryption"].orEmpty()
    if (encryption.isNotEmpty() && encryption != "none") throw LinkException("encryption \"$encryption\" is not supported")

    val network = when (val t = q["type"].orEmpty().ifEmpty { "tcp" }.lowercase()) {
        "tcp", "raw" -> "tcp"
        "ws", "grpc" -> t
        else -> throw LinkException("the transport \"$t\" is not supported yet")
    }
    if (network == "tcp" && q["headertype"].orEmpty().let { it.isNotEmpty() && it != "none" }) throw LinkException("HTTP header obfuscation is not supported")

    val security = when (val s = q["security"].orEmpty().ifEmpty { "none" }.lowercase()) {
        "none", "tls", "reality" -> s
        else -> throw LinkException("the security \"$s\" is not supported")
    }
    val sni = q["sni"].orEmpty().ifEmpty { q["servername"].orEmpty() }
    val flow = q["flow"].orEmpty()
    if (flow.isNotEmpty() && flow != "xtls-rprx-vision") throw LinkException("the flow \"$flow\" is not supported")
    if (flow.isNotEmpty() && network != "tcp") throw LinkException("flow needs the tcp transport")
    val publicKey = q["pbk"].orEmpty()
    val shortId = q["sid"].orEmpty()
    if (security == "reality") {
        if (!KEY_RE.matches(publicKey)) throw LinkException("the Reality public key (pbk) is missing or wrong")
        if (sni.isBlank()) throw LinkException("the Reality server name (sni) is missing")
        if (!SID_RE.matches(shortId)) throw LinkException("the Reality short id (sid) is not valid")
    }
    if (network == "grpc" && q["servicename"].orEmpty().isEmpty()) throw LinkException("the gRPC service name is missing")

    return ServerLink(
        raw = raw, name = name, uuid = uuid.lowercase(), host = host, port = port, security = security,
        sni = sni, fingerprint = q["fp"].orEmpty().ifEmpty { "chrome" }, publicKey = publicKey, shortId = shortId,
        spiderX = q["spx"].orEmpty(), flow = flow, network = network, path = q["path"].orEmpty(),
        hostHeader = q["host"].orEmpty(), serviceName = q["servicename"].orEmpty(),
        alpn = q["alpn"].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    )
}
