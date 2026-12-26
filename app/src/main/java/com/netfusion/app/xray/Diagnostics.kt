package com.netfusion.app.xray

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.net.InetAddress
import java.util.concurrent.TimeUnit

/** Real checks through the running VPN, each on its own line, so a screenshot says where the chain breaks: name lookup, raw IP, many connections at once, a download, and the core's own log. */
suspend fun runDiagnostics(context: Context): List<String> = withContext(Dispatchers.IO) {
    val out = mutableListOf<String>()
    fun ms(t0: Long) = (System.nanoTime() - t0) / 1_000_000
    // 1. Name lookups (the phone's own resolver, through the VPN).
    for (name in listOf("connectivitycheck.gstatic.com", "www.youtube.com", "speed.hetzner.de", "example.org")) {
        val t0 = System.nanoTime()
        out += try { "DNS $name -> " + InetAddress.getAllByName(name).take(2).joinToString { it.hostAddress.orEmpty() } + " (${ms(t0)} ms)" }
        catch (e: Exception) { "DNS $name FAILED (${ms(t0)} ms): ${e.message}" }
    }
    val client = OkHttpClient.Builder().followRedirects(false).connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
    fun get(label: String, url: String): String {
        val t0 = System.nanoTime()
        return try { client.newCall(Request.Builder().url(url).header("User-Agent", "Mozilla/5.0").build()).execute().use { "$label HTTP ${it.code} (${ms(t0)} ms)" } }
        catch (e: Exception) { "$label FAILED (${ms(t0)} ms): ${(e.message ?: e.javaClass.simpleName).take(90)}" }
    }
    // 2. A raw IP: no name lookup involved at all.
    out += get("IP http://1.1.1.1/", "http://1.1.1.1/")
    out += get("IP https://8.8.8.8/", "https://8.8.8.8/")
    // 3. Several connections at once (what a web page does).
    val parallel = coroutineScope {
        (1..8).map { async { get("p$it", "https://connectivitycheck.gstatic.com/generate_204") } }.awaitAll()
    }
    out += "8 parallel: ${parallel.count { it.contains("HTTP 204") }}/8 ok" + (parallel.firstOrNull { !it.contains("HTTP 204") }?.let { " · e.g. $it" } ?: "")
    // 4. A page and a download.
    out += get("Page https://www.google.com/", "https://www.google.com/")
    val t0 = System.nanoTime()
    out += try {
        client.newCall(Request.Builder().url("https://ipv4.download.thinkbroadband.com/10MB.zip").build()).execute().use { r ->
            var n = 0L; val buf = ByteArray(32 * 1024); val s = r.body!!.byteStream()
            while (true) { val k = s.read(buf); if (k < 0) break; n += k }
            "Download 1 MB file: HTTP ${r.code}, $n bytes (${ms(t0)} ms)"
        }
    } catch (e: Exception) { "Download 1 MB file FAILED (${ms(t0)} ms): ${(e.message ?: e.javaClass.simpleName).take(90)}" }
    // 5. What the core itself logged (errors only).
    val tail = runCatching { File(context.filesDir, "xray.log").readLines().filter { Regex("fail|error|closed|refused|timeout|reset|EOF", RegexOption.IGNORE_CASE).containsMatchIn(it) }.takeLast(8) }.getOrDefault(emptyList())
    out += if (tail.isEmpty()) "Core log: no errors" else "Core log:" 
    out += tail.map { it.replace(Regex("^\\d{4}/\\d\\d/\\d\\d "), "").take(170) }
    out
}
