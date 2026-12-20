package com.netfusion.app.tunnel

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString

/**
 * Candidate Cloudflare addresses for a relay on workers.dev. Some networks throttle or drop traffic towards parts of
 * Cloudflare's address space while letting the rest through, so the app tests a spread of addresses on the real
 * network and keeps one that demonstrably works. Pure logic, no Android classes: unit tested.
 */
object Routes {
    /** A selection of Cloudflare's published IPv4 ranges (https://www.cloudflare.com/ips-v4). */
    val ranges = listOf(
        "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "162.159.0.0/16", "188.114.96.0/20",
        "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "198.41.128.0/17", "173.245.48.0/20"
    )

    fun isCloudflareRelay(relayHost: String) = relayHost.substringBefore(':').endsWith(".workers.dev")

    private fun parse(ip: String): Long? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toIntOrNull()?.takeIf { it in 0..255 }?.toLong() ?: return null)
        return v
    }

    private fun format(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

    fun inRanges(ip: String): Boolean {
        val v = parse(ip) ?: return false
        return ranges.any {
            val base = parse(it.substringBefore('/'))!!
            val size = 1L shl (32 - it.substringAfter('/').toInt())
            v in base until base + size
        }
    }

    /** [perRange] random usable addresses from every range (never the network or broadcast address). */
    fun sample(perRange: Int, random: Random): List<String> = ranges.flatMap { cidr ->
        val base = parse(cidr.substringBefore('/'))!!
        val size = 1L shl (32 - cidr.substringAfter('/').toInt())
        (0 until perRange).map { format(base + 1 + (random.nextDouble() * (size - 2)).toLong()) }
    }

    /**
     * The addresses to test, in order: null (ordinary DNS resolution), the addresses DNS returned, then a spread of
     * Cloudflare addresses. For a relay that is not on workers.dev (a different CDN, a test relay) only null is tested.
     */
    fun candidates(relayHost: String, resolved: List<String>, random: Random, perRange: Int = 5): List<String?> {
        if (!isCloudflareRelay(relayHost)) return listOf(null)
        val rest = (resolved + sample(perRange, random)).distinct()
        return listOf<String?>(null) + rest
    }

    /** "Wi-Fi" / "Cellular" for the network apps use by default right now, or null (also while a VPN is the default). */
    fun defaultType(context: Context): String? {
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
        val c = cm.getNetworkCapabilities(cm.activeNetwork ?: return null) ?: return null
        return when {
            c.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null
            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
            else -> null
        }
    }
}

class RouteResult(val ip: String?, val acked: Int, val sent: Int, val latencyMs: Long, val error: String?) {
    /** Everything sent was acknowledged by the Worker: the upload direction works on this route. */
    val ok get() = acked >= sent
}

/** Measures one route: sends [sent] messages of 1200 bytes to the Worker's /wsecho and counts its acknowledgements. */
object RouteProbe {
    private val number = Regex("\"n\"\\s*:\\s*(\\d+)")

    fun probe(relayHost: String, ip: String?, network: Network?, sent: Int = 30): RouteResult {
        val client = relayClient(network, {}, ip, 5000, 0)
        val acked = AtomicInteger()
        val opened = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val failure = arrayOfNulls<String>(1)
        val lastSend = java.util.concurrent.atomic.AtomicLong()
        val fullAt = java.util.concurrent.atomic.AtomicLong()
        val socket = client.newWebSocket(Request.Builder().url(relayUrl(relayHost, "/wsecho")).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened.countDown()
            override fun onMessage(webSocket: WebSocket, text: String) {
                val n = number.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return
                if (n > acked.get()) acked.set(n)
                if (n >= sent) { fullAt.set(System.currentTimeMillis()); finished.countDown() }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finished.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure[0] = if (response != null) "HTTP ${response.code}" else (t.message ?: t.javaClass.simpleName)
                opened.countDown()
                finished.countDown()
            }
        })
        try {
            if (!opened.await(5, TimeUnit.SECONDS) || failure[0] != null) {
                return RouteResult(ip, 0, sent, 0, failure[0] ?: "no connection")
            }
            val data = ByteArray(1200) { (it * 31).toByte() }.toByteString()
            repeat(sent) {
                socket.send(data)
                lastSend.set(System.currentTimeMillis())
                Thread.sleep(100)
            }
            finished.await(3, TimeUnit.SECONDS)
            val latency = if (fullAt.get() > 0) (fullAt.get() - lastSend.get()).coerceAtLeast(0) else 0L
            return RouteResult(ip, acked.get(), sent, latency, failure[0])
        } finally {
            socket.cancel()
            client.dispatcher.executorService.shutdown()
            client.connectionPool.evictAll()
        }
    }

    /** Tests every candidate, [parallel] at a time. [onResult] is called from worker threads as each one finishes. */
    fun scan(
        relayHost: String, network: Network?, candidates: List<String?>, parallel: Int = 6,
        cancelled: () -> Boolean = { false }, onResult: (RouteResult) -> Unit
    ): List<RouteResult> {
        val pool = Executors.newFixedThreadPool(parallel)
        val results = java.util.Collections.synchronizedList(mutableListOf<RouteResult>())
        try {
            val jobs = candidates.map { ip ->
                pool.submit {
                    if (cancelled()) return@submit
                    val r = runCatching { probe(relayHost, ip, network) }
                        .getOrElse { RouteResult(ip, 0, 30, 0, it.message ?: it.javaClass.simpleName) }
                    results.add(r)
                    onResult(r)
                }
            }
            jobs.forEach { runCatching { it.get() } }
        } finally {
            pool.shutdownNow()
        }
        return results.toList()
    }

    /** The fastest route that passed, or null when none did. */
    fun best(results: List<RouteResult>): RouteResult? = results.filter { it.ok }.minByOrNull { it.latencyMs }
}
