package com.netfusion.app.net

import android.net.Network
import java.net.HttpURLConnection
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URL
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

/** Real measurements, optionally bound to one specific network. */
object Measure {
    private const val DOWN = "https://speed.cloudflare.com/__down?bytes="
    private const val UP = "https://speed.cloudflare.com/__up"

    /** TCP connect time in ms, or null if the probe failed. */
    suspend fun tcpPing(network: Network?, host: String, port: Int = 443): Double? = withContext(Dispatchers.IO) {
        try {
            val address = if (network != null) network.getByName(host) else java.net.InetAddress.getByName(host)
            val socket = network?.socketFactory?.createSocket() ?: Socket()
            socket.use {
                val start = System.nanoTime()
                it.connect(InetSocketAddress(address, port), 2000)
                (System.nanoTime() - start) / 1_000_000.0
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            null
        }
    }

    private fun open(network: Network?, url: String): HttpURLConnection {
        val u = URL(url)
        val c = (network?.openConnection(u) ?: u.openConnection()) as HttpURLConnection
        c.connectTimeout = 4000
        c.readTimeout = 4000
        c.useCaches = false
        return c
    }

    /** Adds transferred bytes to [counter] until [deadline] or until [limit] bytes are used. */
    suspend fun download(network: Network?, deadline: Long, limit: Long, counter: AtomicLong) = withContext(Dispatchers.IO) {
        val buffer = ByteArray(32 * 1024)
        var errors = 0
        while (isActive && System.currentTimeMillis() < deadline && counter.get() < limit && errors < 3) {
            try {
                val c = open(network, DOWN + 5_000_000)
                try {
                    check(c.responseCode == 200)
                    c.inputStream.use { input ->
                        while (isActive && System.currentTimeMillis() < deadline && counter.get() < limit) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            counter.addAndGet(n.toLong())
                        }
                    }
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                errors++
            }
        }
    }

    /** Only bytes of requests the server acknowledged are counted. */
    suspend fun upload(network: Network?, deadline: Long, limit: Long, counter: AtomicLong) = withContext(Dispatchers.IO) {
        val chunk = ByteArray(256 * 1024)
        var errors = 0
        while (isActive && System.currentTimeMillis() < deadline && counter.get() < limit && errors < 3) {
            try {
                val c = open(network, UP)
                try {
                    c.requestMethod = "POST"
                    c.doOutput = true
                    c.setFixedLengthStreamingMode(chunk.size)
                    c.outputStream.use { it.write(chunk) }
                    check(c.responseCode == 200)
                    counter.addAndGet(chunk.size.toLong())
                } finally {
                    c.disconnect()
                }
            } catch (e: Exception) {
                errors++
            }
        }
    }
}
