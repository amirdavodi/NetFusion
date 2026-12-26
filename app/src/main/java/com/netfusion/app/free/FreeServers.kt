package com.netfusion.app.free

import com.netfusion.app.servers.ServerLink
import com.netfusion.app.servers.LinkException
import com.netfusion.app.servers.parseSubscription
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.util.Random
import java.util.concurrent.TimeUnit

/** Stored as the active server to mean "use the best free server measured on this network". */
const val FREE_MARKER = "free"

/**
 * Public lists of free servers that volunteers publish. Their operators are strangers: HTTPS inside the tunnel stays
 * private, but anything unencrypted can be read or changed by them, so the app says so and tests every server itself.
 */
val DEFAULT_FREE_SOURCES = listOf(
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/iran/configs.txt",
    "https://raw.githubusercontent.com/morpheusadam/v2ray-config/main/subs/bundles/iran.txt",
    "https://raw.githubusercontent.com/0xRadikal/Free-v2ray-Configs/main/verified/configs.txt"
)

/** A tested free server: how long a first request took and how fast a real ~300 KB download ran (0: it stalled, -1: not measured). */
data class FreeEntry(val raw: String, val ms: Long, val kbps: Long) {
    val carriesDownloads get() = kbps > 0
}

fun freeToJson(list: List<FreeEntry>): String = JSONArray().also { a ->
    list.forEach { a.put(JSONObject().put("raw", it.raw).put("ms", it.ms).put("kbps", it.kbps)) }
}.toString()

fun freeFromJson(text: String?): List<FreeEntry> = runCatching {
    val a = JSONArray(text ?: return emptyList())
    (0 until a.length()).map { a.getJSONObject(it) }.map { FreeEntry(it.getString("raw"), it.getLong("ms"), it.getLong("kbps")) }
}.getOrDefault(emptyList())

/** Best first: servers that carried a real download (fastest first), then the rest by first-request time. */
fun rankFree(list: List<FreeEntry>, limit: Int = 20): List<FreeEntry> =
    list.distinctBy { it.raw }.sortedWith(compareByDescending<FreeEntry> { it.carriesDownloads }.thenByDescending { if (it.carriesDownloads) it.kbps else 0 }.thenBy { it.ms }).take(limit)

/**
 * Picks what is worth testing from thousands of published links: reality or tls over tcp, ws or grpc (the transports the app can speak),
 * one entry per address and port, a random sample so that every refresh looks at different servers.
 */
fun pickCandidates(links: List<ServerLink>, count: Int, random: Random = Random()): List<ServerLink> =
    links.filter { it.security in setOf("reality", "tls") && it.network in setOf("tcp", "ws", "grpc") }
        .distinctBy { it.host.lowercase() to it.port }.shuffled(random).take(count)

/** Downloads one published list (https only). Large lists are fine: they are cut at [maxBytes]. */
fun fetchFreeList(url: String, maxBytes: Long = 8_000_000, client: OkHttpClient = OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS).build()): List<ServerLink> {
    if (!url.trim().startsWith("https://", ignoreCase = true)) throw LinkException("the address must start with https://")
    client.newCall(Request.Builder().url(url.trim()).header("User-Agent", "NetFusion").build()).execute().use {
        if (!it.isSuccessful) throw LinkException("the list answered HTTP ${it.code}")
        return parseSubscription(it.peekBody(maxBytes).string()).links
    }
}
