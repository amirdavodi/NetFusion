package com.netfusion.app.tunnel

import android.content.Context
import android.net.Network
import android.os.ParcelFileDescriptor
import android.net.VpnService
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.locks.ReentrantLock
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLSocket
import kotlin.concurrent.withLock
import nfxray.Nfxray
import nfxray.Protector

/** The Xray configuration for one server code: a local door that leads, through VLESS + Reality, to the server's own port. */
object RealityConfig {
    /**
     * Xray listens on 127.0.0.1:[localPort]; whatever connects there is carried over Reality to the server and
     * handed to <server address>:<NetFusion port>, which is the server itself. The server's own public address is used
     * on purpose: Xray's freedom outbound refuses loopback and private targets ("blocked by a finalrule"). Every value was validated by [ServerCode.parse].
     */
    fun build(server: ServerCode, localPort: Int, logFile: String): String {
        val r = server.reality ?: throw IOException("the server code has no Reality part")
        return """
        {
          "log": { "loglevel": "warning", "error": "$logFile" },
          "inbounds": [{
            "tag": "door", "listen": "127.0.0.1", "port": $localPort, "protocol": "dokodemo-door",
            "settings": { "address": "${server.host}", "port": ${server.port}, "network": "tcp" }
          }],
          "outbounds": [{
            "protocol": "vless",
            "settings": { "vnext": [{ "address": "${server.host}", "port": ${r.port},
              "users": [{ "id": "${r.uuid}", "encryption": "none", "flow": "xtls-rprx-vision" }] }] },
            "streamSettings": {
              "network": "tcp", "security": "reality",
              "realitySettings": { "serverName": "${r.sni}", "fingerprint": "chrome", "publicKey": "${r.publicKey}",
                "shortId": "${r.shortId}", "spiderX": "/" }
            }
          }]
        }
        """.trimIndent()
    }
}

/**
 * Runs Xray-core inside the app and opens sockets to the server through it. Xray dials the server only when
 * something connects to its local door, so [open] holds a lock from "choose the network" until the TLS handshake
 * (which needs the server's answer) is done: every socket Xray creates in that time belongs to that network.
 */
object RealityEngine {
    private val gate = ReentrantLock()
    private val lock = Any()
    private var key: String? = null
    private var localPort = 0
    @Volatile private var network: Network? = null
    @Volatile var vpn: VpnService? = null

    private val protector = object : Protector {
        override fun protect(fd: Long): Boolean {
            val f = fd.toInt()
            val chosen = network
            if (chosen != null) {
                try {
                    val pfd = ParcelFileDescriptor.fromFd(f)
                    try { chosen.bindSocket(pfd.fileDescriptor) } finally { pfd.close() }
                } catch (e: Exception) {
                    Journal.add("reality: cannot bind a socket to the chosen network: $e")
                    return false
                }
            }
            return vpn?.protect(f) ?: true
        }
    }

    private fun logFile(context: Context) = File(context.filesDir, "xray.log")

    private fun ensure(context: Context, server: ServerCode): Int = synchronized(lock) {
        val wanted = server.reality.toString() + server.host + server.port
        if (key == wanted) return localPort
        runCatching { Nfxray.stop() }
        val port = ServerSocket(0).use { it.localPort }
        logFile(context).delete()
        try {
            Nfxray.start(RealityConfig.build(server, port, logFile(context).absolutePath), protector)
        } catch (e: Exception) {
            key = null
            throw IOException("cannot start the Reality engine: ${e.message}", e)
        }
        key = wanted
        localPort = port
        Journal.add("reality engine ${runCatching { Nfxray.version() }.getOrDefault("?")} up on 127.0.0.1:$port")
        port
    }

    /** The last lines Xray wrote to its own log; they usually say why a connection to the server failed. */
    private fun why(context: Context): String =
        runCatching { logFile(context).readLines().takeLast(3).joinToString(" | ") }.getOrDefault("").take(300)

    /** A TLS connection to the NetFusion server, carried by Reality over [net] (null: the default network). */
    fun open(context: Context, server: ServerCode, net: Network?, timeoutMs: Int = 12_000): SSLSocket {
        val port = ensure(context.applicationContext, server)
        gate.withLock {
            network = net
            val raw = Socket()
            try {
                raw.tcpNoDelay = true
                raw.connect(InetSocketAddress("127.0.0.1", port), 5000)
                val ssl = SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedTrust(server.fingerprint)), null) }
                    .socketFactory.createSocket(raw, server.host, server.port, true) as SSLSocket
                ssl.soTimeout = timeoutMs
                ssl.startHandshake() // returns only once Xray reached the server and the server answered
                return ssl
            } catch (e: Exception) {
                runCatching { raw.close() }
                val detail = why(context)
                Journal.add("reality connection failed: $e $detail")
                throw IOException("Reality: ${e.message}" + if (detail.isNotEmpty()) " ($detail)" else "", e)
            } finally {
                network = null
            }
        }
    }

    fun stop() = synchronized(lock) {
        runCatching { Nfxray.stop() }
        key = null
    }
}
