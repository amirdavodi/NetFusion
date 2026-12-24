package com.netfusion.app.servers

import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.Base64
import java.util.concurrent.TimeUnit

/** The usable servers of a subscription and how many lines were skipped (other protocols, broken links). */
data class Imported(val links: List<ServerLink>, val skipped: Int)

private fun decodeBase64(text: String): String? = runCatching {
    String(Base64.getMimeDecoder().decode(text.replace('-', '+').replace('_', '/')), Charsets.UTF_8)
}.getOrNull()?.takeIf { it.contains("://") }

/** A subscription is a list of links, one per line, usually base64-encoded as a whole. Pure: unit tested. */
fun parseSubscription(body: String): Imported {
    var text = body.trim()
    if (!text.contains("://")) text = decodeBase64(text) ?: text
    val links = mutableListOf<ServerLink>()
    var skipped = 0
    for (line in text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }) {
        if (!line.startsWith("vless://", ignoreCase = true)) { skipped++; continue }
        try { links.add(parseVless(line)) } catch (e: LinkException) { skipped++ }
    }
    return Imported(links.distinctBy { it.raw }, skipped)
}

/** Downloads a subscription. Only https is accepted: over plain http anyone on the path could read or swap the servers. */
fun fetchSubscription(url: String, client: OkHttpClient = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()): Imported {
    if (!url.trim().startsWith("https://", ignoreCase = true)) throw LinkException("the subscription address must start with https://")
    client.newCall(Request.Builder().url(url.trim()).header("User-Agent", "NetFusion").build()).execute().use {
        if (!it.isSuccessful) throw LinkException("the subscription answered HTTP ${it.code}")
        val imported = parseSubscription(it.peekBody(2_000_000).string())
        if (imported.links.isEmpty()) throw LinkException("no usable VLESS server was found in the subscription")
        return imported
    }
}
