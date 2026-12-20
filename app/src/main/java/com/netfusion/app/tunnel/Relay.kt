package com.netfusion.app.tunnel

import android.net.Network
import android.util.Log
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import javax.net.SocketFactory
import okhttp3.Dns
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import okio.ByteString.Companion.toByteString

/** Makes every socket OkHttp creates leave through [protect], i.e. outside the VPN. */
private class ProtectedFactory(private val base: SocketFactory, private val protect: (Socket) -> Unit) : SocketFactory() {
    private fun <T : Socket> T.guard(): T {
        runCatching { reuseAddress } // makes sure the file descriptor exists
        protect(this)
        return this
    }

    override fun createSocket() = base.createSocket().guard()
    override fun createSocket(host: String, port: Int) = base.createSocket(host, port).guard()
    override fun createSocket(host: String, port: Int, local: InetAddress, localPort: Int) = base.createSocket(host, port, local, localPort).guard()
    override fun createSocket(host: InetAddress, port: Int) = base.createSocket(host, port).guard()
    override fun createSocket(host: InetAddress, port: Int, local: InetAddress, localPort: Int) = base.createSocket(host, port, local, localPort).guard()
}

/** 10.0.2.2 is the emulator's alias for the host computer; CI tests use a cleartext relay there. */
internal fun relayUrl(relayHost: String, path: String) =
    (if (relayHost.startsWith("10.0.2.2")) "http" else "https") + "://$relayHost$path"

/**
 * An OkHttp client for the relay. With [ip] set it connects to that address instead of resolving the host name
 * (the TLS name and the Host header stay the relay's), which is how a working Cloudflare address is chosen.
 */
internal fun relayClient(network: Network?, protect: (Socket) -> Unit, ip: String?, timeoutMs: Long, pingSeconds: Long): OkHttpClient {
    val base = network?.socketFactory ?: SocketFactory.getDefault()
    return OkHttpClient.Builder()
        .socketFactory(ProtectedFactory(base, protect))
        .dns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> = when {
                ip != null -> listOf(InetAddress.getByName(ip)) // a literal address: no lookup happens
                network != null -> network.getAllByName(hostname).toList()
                else -> Dns.SYSTEM.lookup(hostname)
            }
        })
        .connectTimeout(timeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .pingInterval(pingSeconds, TimeUnit.SECONDS)
        .build()
}

/**
 * A byte stream to the bonding server through the Cloudflare relay Worker:
 * app --WebSocket (wss)--> Worker --TCP--> server. TLS runs end to end with the server's pinned
 * certificate, so the relay carries ciphertext only.
 */
class RelayConnection private constructor(
    val input: InputStream, val output: OutputStream, val pipe: TlsPipe, val queued: () -> Long, private val shutdown: () -> Unit
) : Closeable {
    override fun close() = shutdown()

    companion object {
        /** [network] and [protect] are optional: without them the default route is used (account screen). */
        fun open(
            server: ServerCode, network: Network?, protect: (Socket) -> Unit = {}, timeoutMs: Long = 12_000, ip: String? = null
        ): RelayConnection {
            val relayHost = server.relayHost ?: throw IOException("the server code has no relay")
            val client = relayClient(network, protect, ip, timeoutMs, 20)
            val reference = AtomicReference<WebSocket>()
            val opened = CountDownLatch(1)
            val received = AtomicLong()
            val started = System.currentTimeMillis()
            var failure: Throwable? = null
            val pipe = TlsPipe(server.host, server.port, PinnedTrust(server.fingerprint)) { chunk ->
                val socket = reference.get() ?: throw IOException("relay is not connected")
                if (!socket.send(chunk.toByteString())) throw IOException("relay connection closed")
            }
            val listener = object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) {
                    Log.i("NetFusion", "relay websocket open after ${System.currentTimeMillis() - started} ms")
                    Journal.add("relay websocket open (${System.currentTimeMillis() - started} ms)")
                    opened.countDown()
                }
                override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                    received.addAndGet(bytes.size.toLong())
                    pipe.feed(bytes.toByteArray())
                }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                    Journal.add("relay websocket closing by the relay: $code $reason")
                    pipe.eof()
                    webSocket.close(1000, null)
                }
                override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = pipe.eof()
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                    Log.w("NetFusion", "relay websocket failed: $t")
                    Journal.add("relay websocket failed: $t")
                    failure = if (response != null) IOException("relay answered HTTP ${response.code}") else t
                    pipe.eof()
                    opened.countDown()
                }
            }
            fun stop() {
                runCatching { pipe.close() }
                // cancel, not close: the session is being thrown away and a graceful close can linger for a minute
                runCatching { reference.get()?.cancel() }
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
            try {
                val path = "/" + (server.relayLocation ?: "")
                reference.set(client.newWebSocket(Request.Builder().url(relayUrl(relayHost, path)).build(), listener))
                if (!opened.await(timeoutMs, TimeUnit.MILLISECONDS)) throw IOException("cannot reach the relay")
                failure?.let { throw IOException("cannot reach the relay: ${it.message}") }
                try {
                    pipe.connect(timeoutMs)
                } catch (e: IOException) {
                    throw IOException("${e.message} (the relay answered, ${received.get()} bytes came back from the server)", e)
                }
                Log.i("NetFusion", "relay tunnel up after ${System.currentTimeMillis() - started} ms")
            } catch (e: Exception) {
                stop()
                throw e
            }
            return RelayConnection(pipe.input, pipe.output, pipe, { reference.get()?.queueSize() ?: -1L }, ::stop)
        }
    }
}
