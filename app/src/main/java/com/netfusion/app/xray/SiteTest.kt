package com.netfusion.app.xray

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/** One real request made through the running VPN. [code] is the HTTP status when the site answered, otherwise [error] says why not. */
data class SiteResult(val host: String, val code: Int?, val ms: Long, val error: String?) {
    val reachable get() = code != null
}

/** Sites people most often need a filter-breaker for. Several sit behind Cloudflare, which a Worker cannot reach (see the notes in the app). */
val SITES = listOf(
    "www.instagram.com", "www.youtube.com", "www.google.com", "web.telegram.org", "www.facebook.com",
    "x.com", "www.whatsapp.com", "en.wikipedia.org", "github.com", "discord.com"
)

private fun shortError(e: Exception): String {
    val m = e.message.orEmpty()
    return when {
        e is java.net.UnknownHostException -> "DNS: $m"
        e is java.net.SocketTimeoutException -> "timeout"
        m.contains("reset", true) -> "connection reset"
        else -> (e.javaClass.simpleName + (if (m.isNotEmpty()) ": $m" else "")).take(80)
    }
}

/** Requests each site once over HTTPS, in parallel. Any HTTP answer counts as reachable (even 403 or a redirect). */
suspend fun runSiteTests(hosts: List<String> = SITES, timeoutSeconds: Long = 10): List<SiteResult> = coroutineScope {
    val client = OkHttpClient.Builder().followRedirects(false)
        .connectTimeout(timeoutSeconds, TimeUnit.SECONDS).readTimeout(timeoutSeconds, TimeUnit.SECONDS).build()
    hosts.map { host ->
        async(Dispatchers.IO) {
            val t0 = System.nanoTime()
            try {
                client.newCall(Request.Builder().url("https://$host/").header("User-Agent", "Mozilla/5.0").build()).execute().use {
                    SiteResult(host, it.code, (System.nanoTime() - t0) / 1_000_000, null)
                }
            } catch (e: Exception) {
                SiteResult(host, null, (System.nanoTime() - t0) / 1_000_000, shortError(e))
            }
        }
    }.awaitAll()
}
