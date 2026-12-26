package com.netfusion.app.cdn

import android.net.Network
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString
import java.io.ByteArrayOutputStream
import java.net.InetAddress
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager

/**
 * Measures one way in through the CDN with a real tunnel: opens the WebSocket to the server's CDN inbound through
 * Cloudflare address [ip] (the TLS name and Host stay [host]), asks the server for connectivitycheck.gstatic.com
 * over VLESS and waits for the HTTP 204. Nothing is estimated: a route that did not return the 204 is a failure.
 */
object CdnProbe {
    private const val TARGET = "connectivitycheck.gstatic.com"

    /** Accepts any certificate. Only for the direct check of our own server (self-signed) and for tests: never for the CDN routes. */
    private val trustAnyManager = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun checkServerTrusted(chain: Array<X509Certificate>?, authType: String?) {}
        override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
    }

    fun probe(
        host: String, uuid: String, ip: String, port: Int, network: Network?,
        scheme: String = "https", timeoutMs: Long = 6_000, trustAny: Boolean = false
    ): CdnOutcome {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.SECONDS).protocols(listOf(Protocol.HTTP_1_1))
            .dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName(ip)) })
        if (network != null) builder.socketFactory(network.socketFactory)
        if (trustAny) {
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAnyManager), SecureRandom()) }
            builder.sslSocketFactory(context.socketFactory, trustAnyManager).hostnameVerifier { _, _ -> true }
        }
        val http = builder.build()

        val started = System.nanoTime()
        val openedAt = AtomicLong(0)
        val sentAt = AtomicLong(0)
        val answeredAt = AtomicLong(0)
        val reply = ByteArrayOutputStream()
        val failure = arrayOfNulls<String>(1)
        val code = arrayOfNulls<Int>(1)
        val done = CountDownLatch(1)
        val request = "GET /generate_204 HTTP/1.1\r\nHost: $TARGET\r\nConnection: close\r\n\r\n".toByteArray()
        val first = Cdn.vlessRequest(uuid, TARGET, 80, request).toByteString()

        val socket = http.newWebSocket(Request.Builder().url("$scheme://$host:$port${Cdn.path(uuid)}").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                openedAt.set(System.nanoTime()); sentAt.set(System.nanoTime()); webSocket.send(first)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                synchronized(reply) {
                    reply.write(bytes.toByteArray())
                    // The VLESS header (2 bytes) and "HTTP/1.1 204" are enough to decide.
                    if (reply.size() >= 14 && answeredAt.get() == 0L) { answeredAt.set(System.nanoTime()); done.countDown() }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = done.countDown()

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                code[0] = response?.code
                failure[0] = if (response != null) "HTTP ${response.code}" else (t.message ?: t.javaClass.simpleName)
                done.countDown()
            }
        })
        try {
            val finished = done.await(timeoutMs, TimeUnit.MILLISECONDS)
            val bytes = synchronized(reply) { reply.toByteArray() }
            if (finished && failure[0] == null && answeredAt.get() > 0 && Cdn.isNoContent(bytes)) {
                val route = CdnRoute(ip, port, (openedAt.get() - started) / 1_000_000, (answeredAt.get() - sentAt.get()) / 1_000_000)
                return CdnOutcome(ip, port, route, null, null)
            }
            val why = failure[0] ?: if (!finished) "timeout" else if (openedAt.get() == 0L) "no connection" else "no valid reply through the tunnel"
            return CdnOutcome(ip, port, null, code[0], why)
        } finally {
            socket.cancel()
            http.dispatcher.executorService.shutdown()
            http.connectionPool.evictAll()
        }
    }

    /** What a sustained download through one CDN route looked like: [bytes] received, [ms] until they stopped growing or the time ran out. */
    data class Bulk(val bytes: Long, val ms: Long, val firstByteMs: Long?, val error: String?, val head: String = "")

    /**
     * Like [probe], but downloads about [wantBytes] from a plain-HTTP test file through the tunnel. A route that only
     * carries tiny replies (the 204) and then stalls shows up here as few bytes in the full time.
     */
    fun bulk(host: String, uuid: String, ip: String, port: Int, network: Network?, wantBytes: Long = 400_000, timeoutMs: Long = 9_000, scheme: String = "https", trustAny: Boolean = false): Bulk {
        val builder = OkHttpClient.Builder()
            .connectTimeout(4, TimeUnit.SECONDS).readTimeout(timeoutMs, TimeUnit.MILLISECONDS)
            .pingInterval(0, TimeUnit.SECONDS).protocols(listOf(Protocol.HTTP_1_1))
            .dns(object : Dns { override fun lookup(hostname: String) = listOf(InetAddress.getByName(ip)) })
        if (network != null) builder.socketFactory(network.socketFactory)
        if (trustAny) {
            val context = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trustAnyManager), SecureRandom()) }
            builder.sslSocketFactory(context.socketFactory, trustAnyManager).hostnameVerifier { _, _ -> true }
        }
        val http = builder.build()
        val started = System.nanoTime()
        val total = AtomicLong(0)
        val firstAt = AtomicLong(0)
        val lastAt = AtomicLong(0)
        val failure = arrayOfNulls<String>(1)
        val headText = StringBuilder()
        val done = CountDownLatch(1)
        val file = "ipv4.download.thinkbroadband.com"
        val request = "GET /10MB.zip HTTP/1.1\r\nHost: $file\r\nConnection: close\r\n\r\n".toByteArray()
        val first = Cdn.vlessRequest(uuid, file, 80, request).toByteString()
        val socket = http.newWebSocket(Request.Builder().url("$scheme://$host:$port${Cdn.path(uuid)}").build(), object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) { webSocket.send(first) }
            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val now = System.nanoTime()
                firstAt.compareAndSet(0, now); lastAt.set(now)
                synchronized(headText) { if (headText.length < 160) headText.append(String(bytes.toByteArray(), Charsets.ISO_8859_1).take(160).replace(Regex("[^\\x20-\\x7e]"), ".")) }
                if (total.addAndGet(bytes.size.toLong()) >= wantBytes) done.countDown()
            }
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = done.countDown()
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                failure[0] = if (response != null) "HTTP ${response.code}" else (t.message ?: t.javaClass.simpleName)
                done.countDown()
            }
        })
        try {
            done.await(timeoutMs, TimeUnit.MILLISECONDS)
            val end = if (lastAt.get() > 0) lastAt.get() else System.nanoTime()
            return Bulk(total.get(), (end - started) / 1_000_000, if (firstAt.get() > 0) (firstAt.get() - started) / 1_000_000 else null, failure[0], synchronized(headText) { headText.toString().take(160) })
        } finally {
            socket.cancel(); http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll()
        }
    }
}
