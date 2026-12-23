package com.netfusion.app.radar

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.telephony.TelephonyManager
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString.Companion.toByteString
import java.net.InetAddress
import java.util.Random
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/** Cloudflare's published IPv4 ranges and the HTTPS ports Cloudflare proxies. Pure logic: unit tested. */
object CloudflareRanges {
    val ranges = listOf(
        "104.16.0.0/13", "104.24.0.0/14", "172.64.0.0/13", "162.159.0.0/16", "188.114.96.0/20",
        "141.101.64.0/18", "108.162.192.0/18", "190.93.240.0/20", "198.41.128.0/17", "173.245.48.0/20"
    )
    val ports = listOf(443, 2053, 2083, 2087, 2096, 8443)

    private fun parse(ip: String): Long? {
        val parts = ip.split('.')
        if (parts.size != 4) return null
        var v = 0L
        for (p in parts) v = (v shl 8) or (p.toIntOrNull()?.takeIf { it in 0..255 }?.toLong() ?: return null)
        return v
    }

    private fun format(v: Long) = "${(v shr 24) and 255}.${(v shr 16) and 255}.${(v shr 8) and 255}.${v and 255}"

    fun contains(ip: String): Boolean {
        val v = parse(ip) ?: return false
        return ranges.any {
            val base = parse(it.substringBefore('/'))!!
            v in base until base + (1L shl (32 - it.substringAfter('/').toInt()))
        }
    }

    /** [perRange] distinct random usable addresses from every range. */
    fun sample(perRange: Int, random: Random): List<String> = ranges.flatMap { cidr ->
        val base = parse(cidr.substringBefore('/'))!!
        val size = 1L shl (32 - cidr.substringAfter('/').toInt())
        generateSequence { format(base + 1 + (random.nextDouble() * (size - 2)).toLong()) }.distinct().take(perRange).toList()
    }
}

/** One measured route. [ip] null means "whatever DNS says" (the phone's default way to reach the Worker). */
data class Probe(
    val ip: String?, val port: Int, val sent: Int, val acked: Int, val ms: Long, val error: String?,
    /** Round trip to the Worker over this route in ms (5 tiny messages, time to the first acknowledgement); -1 = unknown. */
    val pingMs: Long = -1
) {
    /** Everything sent was acknowledged: uploads really get through on this route. */
    val ok get() = error == null && acked >= sent
    /** Measured upload speed in kilobytes per second, or null when the route did not finish. */
    val kBps: Double? get() = if (ok && ms > 0) (sent - PING_MESSAGES) * PAYLOAD / 1000.0 / (ms / 1000.0) else null

    /** Lower is better: the 400-message upload time plus three times the ping, so a fast route with a bad ping does not win. */
    val score get() = ms + 3 * maxOf(pingMs, 0)

    companion object { const val PAYLOAD = 1200; const val PING_MESSAGES = 5 }
}

/** Best first by [Probe.score] (speed and ping together); routes that did not carry everything are dropped. */
fun rank(results: List<Probe>, limit: Int = 20): List<Probe> = results.filter { it.ok }.sortedBy { it.score }.take(limit)

object Prober {
    private val number = Regex("\"n\"\\s*:\\s*(\\d+)")

    private fun client(network: Network?, ip: String?): OkHttpClient {
        val builder = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS).pingInterval(0, TimeUnit.SECONDS)
        if (network != null) builder.socketFactory(network.socketFactory)
        if (ip != null) builder.dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName(ip)) })
        else if (network != null) builder.dns(object : Dns { override fun lookup(hostname: String) = network.getAllByName(hostname).toList() })
        return builder.build()
    }

    /**
     * Uploads [messages] messages of 1200 bytes as fast as the connection takes them to the Worker's /echo, which
     * acknowledges every 5th. [ms] is the time from the first byte sent until the last acknowledgement arrived.
     */
    fun probe(
        host: String, ip: String?, port: Int, network: Network?, messages: Int,
        scheme: String = "https", timeoutMs: Long = 12_000
    ): Probe {
        val http = client(network, ip)
        val acked = AtomicInteger()
        val opened = CountDownLatch(1)
        val finished = CountDownLatch(1)
        val failure = arrayOfNulls<String>(1)
        val doneAt = AtomicLong()
        val pinged = CountDownLatch(1)
        val url = "$scheme://$host:$port/echo"
        val socket = http.newWebSocket(Request.Builder().url(url).build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) = opened.countDown()
            override fun onMessage(webSocket: WebSocket, text: String) {
                val n = number.find(text)?.groupValues?.get(1)?.toIntOrNull() ?: return
                if (n > acked.get()) acked.set(n)
                if (n >= Probe.PING_MESSAGES) pinged.countDown()
                if (n >= messages) { doneAt.set(System.nanoTime()); finished.countDown() }
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = finished.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure[0] = if (response != null) "HTTP ${response.code}" else (t.message ?: t.javaClass.simpleName)
                opened.countDown(); pinged.countDown(); finished.countDown()
            }
        })
        try {
            if (!opened.await(5, TimeUnit.SECONDS) || failure[0] != null) {
                return Probe(ip, port, messages, 0, 0, failure[0] ?: "no connection")
            }
            // Ping first: five tiny messages, and the time until the Worker acknowledges them is one round trip.
            val tiny = ByteArray(32).toByteString()
            val pingStart = System.nanoTime()
            repeat(Probe.PING_MESSAGES) { socket.send(tiny) }
            if (!pinged.await(4, TimeUnit.SECONDS) || failure[0] != null) {
                return Probe(ip, port, messages, acked.get(), 0, failure[0] ?: "no reply")
            }
            val pingMs = (System.nanoTime() - pingStart) / 1_000_000
            val data = ByteArray(Probe.PAYLOAD) { (it * 31).toByte() }.toByteString()
            val start = System.nanoTime()
            val deadline = start + timeoutMs * 1_000_000
            var sent = Probe.PING_MESSAGES
            while (sent < messages && System.nanoTime() < deadline && failure[0] == null) {
                if (socket.queueSize() > 200_000) { Thread.sleep(2); continue }
                if (!socket.send(data)) break
                sent++
            }
            finished.await(maxOf(1, (deadline - System.nanoTime()) / 1_000_000), TimeUnit.MILLISECONDS)
            val end = if (doneAt.get() > 0) doneAt.get() else System.nanoTime()
            return Probe(ip, port, messages, acked.get(), (end - start) / 1_000_000, failure[0], pingMs)
        } finally {
            socket.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }
}

class Progress(val phase: Int, val done: Int, val total: Int, val passed: Int)

object Radar {
    const val QUICK = 100
    const val FULL = 400

    private fun <T, R> parallelMap(items: List<T>, threads: Int, cancelled: () -> Boolean, work: (T) -> R, each: (R) -> Unit): List<R> {
        val pool = Executors.newFixedThreadPool(threads)
        val out = java.util.Collections.synchronizedList(mutableListOf<R>())
        try {
            items.map { item ->
                pool.submit {
                    if (cancelled()) return@submit
                    val r = work(item)
                    out.add(r); each(r)
                }
            }.forEach { runCatching { it.get() } }
        } finally { pool.shutdownNow() }
        return out.toList()
    }

    /**
     * Phase 1: a quick upload test on port 443 through ~60 spread-out Cloudflare addresses (plus the phone's own DNS
     * answer). Phase 2: the 12 fastest addresses are tested on every Cloudflare port with a full-size upload.
     * Returns every phase-2 measurement; use [rank] for the best 20. Nothing here is estimated.
     */
    fun scan(
        host: String, network: Network?, random: Random = Random(), scheme: String = "https",
        candidates: List<String?> = listOf<String?>(null) + CloudflareRanges.sample(6, random),
        ports: List<Int> = CloudflareRanges.ports, firstPort: Int = 443,
        onProgress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }
    ): List<Probe> {
        var done = 0
        var passed = 0
        val quick = parallelMap(candidates, 8, cancelled, { ip ->
            runCatching { Prober.probe(host, ip, firstPort, network, QUICK, scheme) }
                .getOrElse { Probe(ip, firstPort, QUICK, 0, 0, it.message ?: it.javaClass.simpleName) }
        }) { r ->
            synchronized(this) { done++; if (r.ok) passed++; onProgress(Progress(1, done, candidates.size, passed)) }
        }
        val survivors = rank(quick, 12).map { it.ip }
        if (survivors.isEmpty() || cancelled()) return emptyList()
        val jobs = survivors.flatMap { ip -> ports.map { ip to it } }
        done = 0; passed = 0
        return parallelMap(jobs, 6, cancelled, { (ip, port) ->
            runCatching { Prober.probe(host, ip, port, network, FULL, scheme) }
                .getOrElse { Probe(ip, port, FULL, 0, 0, it.message ?: it.javaClass.simpleName) }
        }) { r ->
            synchronized(this) { done++; if (r.ok) passed++; onProgress(Progress(2, done, jobs.size, passed)) }
        }
    }
}

/** What the radar is measuring: the network the phone uses right now and, on mobile data, the operator. */
data class NetworkInfo(val network: Network?, val key: String, val label: String)

fun currentNetwork(context: Context): NetworkInfo? {
    val cm = context.getSystemService(ConnectivityManager::class.java) ?: return null
    val network = cm.activeNetwork ?: return null
    val caps = cm.getNetworkCapabilities(network) ?: return null
    return when {
        caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN) -> null
        caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> NetworkInfo(network, "wifi", "Wi-Fi")
        caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> {
            val tm = context.getSystemService(TelephonyManager::class.java)
            val code = tm?.networkOperator.orEmpty()
            val name = tm?.networkOperatorName.orEmpty().ifBlank { "?" }
            NetworkInfo(network, "cell:$code", "$name ($code)")
        }
        else -> null
    }
}
