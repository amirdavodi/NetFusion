package com.netfusion.app.tunnel

import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLEngine
import javax.net.ssl.SSLEngineResult
import javax.net.ssl.X509TrustManager
import kotlin.concurrent.thread

/** A short in-memory log of tunnel events, shown in the diagnostics report. Never contains traffic or credentials. */
object Journal {
    private val lines = ArrayDeque<String>()

    @Synchronized fun add(message: String) {
        val stamp = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.US).format(java.util.Date())
        lines.addLast("$stamp $message")
        while (lines.size > 120) lines.removeFirst()
    }

    @Synchronized fun text(): String = lines.joinToString("\n")
}

/** Trusts exactly one certificate: the one whose SHA-256 fingerprint is in the server code. */
class PinnedTrust(private val fingerprint: String) : X509TrustManager {
    override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
        throw CertificateException("not used")

    override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
        val got = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
        if (got != fingerprint) throw CertificateException("server certificate does not match the server code")
    }

    override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
}

/**
 * A TLS client session carried over any message pipe (here: a WebSocket to the relay).
 * The relay only ever sees ciphertext; the certificate is pinned, so it cannot read or alter anything.
 * [transmit] sends one chunk of ciphertext; the owner calls [feed] with every chunk received and [eof] when the pipe ends.
 */
class TlsPipe(
    host: String, port: Int, trust: X509TrustManager, private val transmit: (ByteArray) -> Unit
) : Closeable {
    private val engine: SSLEngine = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }
        .createSSLEngine(host, port).apply { useClientMode = true }
    private val lock = Any()
    private val inbox = LinkedBlockingQueue<ByteArray>()
    private val plain = LinkedBlockingQueue<ByteArray>()
    private val done = ByteArray(0)
    private val ready = CountDownLatch(1)
    @Volatile private var dead = false
    @Volatile private var failure: Exception? = null
    private var cipher: ByteBuffer = ByteBuffer.allocate(0)

    fun feed(data: ByteArray) {
        inbox.put(data)
    }

    fun eof() {
        inbox.put(done)
    }

    /** Runs the TLS handshake; throws if it fails, times out or the certificate is not the pinned one. */
    fun connect(timeoutMs: Long) {
        synchronized(lock) {
            engine.beginHandshake()
            drive()
        }
        thread(name = "nf-tls", isDaemon = true) { pump() }
        if (!ready.await(timeoutMs, TimeUnit.MILLISECONDS)) {
            dead = true
            throw IOException("TLS handshake timed out")
        }
        failure?.let { throw IOException(it.message ?: "TLS handshake failed", it) }
        if (dead) throw IOException("connection closed during the TLS handshake")
    }

    val input: InputStream = object : InputStream() {
        private var chunk: ByteArray = done
        private var at = 0
        private fun fill(): Boolean {
            while (at >= chunk.size) {
                if (dead && plain.isEmpty()) return false
                chunk = plain.take()
                at = 0
                if (chunk.isEmpty()) {
                    plain.put(done) // keep reporting the end of the stream
                    return false
                }
            }
            return true
        }

        override fun read(): Int = if (fill()) chunk[at++].toInt() and 0xff else -1
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (len == 0) return 0
            if (!fill()) return -1
            val n = minOf(len, chunk.size - at)
            System.arraycopy(chunk, at, b, off, n)
            at += n
            return n
        }
    }

    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) {
            if (dead) throw IOException("connection closed")
            val src = ByteBuffer.wrap(b, off, len)
            synchronized(lock) { while (src.hasRemaining()) wrapAndSend(src) }
        }
    }

    fun describe() = "tls dead=$dead failure=$failure hs=${runCatching { engine.handshakeStatus }.getOrNull()}"

    override fun close() {
        dead = true
        runCatching { synchronized(lock) { engine.closeOutbound(); drive() } }
        inbox.put(done)
    }

    private fun pump() {
        try {
            while (true) {
                val chunk = inbox.take()
                if (chunk.isEmpty()) break
                synchronized(lock) {
                    cipher = ByteBuffer.allocate(cipher.remaining() + chunk.size).put(cipher).put(chunk).also { it.flip() }
                    unwrapAll()
                }
            }
        } catch (e: Exception) {
            failure = e
            Journal.add("tls pump failed: $e")
        } finally {
            dead = true
            plain.put(done)
            ready.countDown()
        }
    }

    private fun unwrapAll() {
        while (true) {
            drive()
            if (!cipher.hasRemaining()) return
            val out = ByteBuffer.allocate(engine.session.applicationBufferSize)
            val r = engine.unwrap(cipher, out)
            if (r.handshakeStatus == SSLEngineResult.HandshakeStatus.FINISHED) ready.countDown()
            when (r.status) {
                SSLEngineResult.Status.BUFFER_UNDERFLOW -> return
                SSLEngineResult.Status.CLOSED -> { dead = true; return }
                SSLEngineResult.Status.BUFFER_OVERFLOW -> throw IOException("TLS buffer overflow")
                else -> {
                    out.flip()
                    if (out.hasRemaining()) plain.put(ByteArray(out.remaining()).also { out.get(it) })
                }
            }
        }
    }

    /** Performs pending handshake work: delegated tasks and the messages the engine wants to send. */
    private fun drive() {
        while (true) {
            when (engine.handshakeStatus) {
                SSLEngineResult.HandshakeStatus.NEED_TASK -> {
                    var task = engine.delegatedTask
                    while (task != null) { task.run(); task = engine.delegatedTask }
                }
                SSLEngineResult.HandshakeStatus.NEED_WRAP -> wrapAndSend(ByteBuffer.allocate(0))
                else -> return
            }
        }
    }

    private fun wrapAndSend(src: ByteBuffer) {
        val out = ByteBuffer.allocate(engine.session.packetBufferSize)
        val had = src.remaining()
        val r = engine.wrap(src, out)
        if (r.status == SSLEngineResult.Status.BUFFER_OVERFLOW) throw IOException("TLS buffer overflow")
        if (had > 0 && r.bytesConsumed() == 0 && r.bytesProduced() == 0 && r.status != SSLEngineResult.Status.CLOSED) {
            throw IOException("TLS stalled (${r.status}, ${r.handshakeStatus})") // would otherwise spin forever holding the lock
        }
        if (r.handshakeStatus == SSLEngineResult.HandshakeStatus.FINISHED) ready.countDown()
        out.flip()
        if (out.hasRemaining()) transmit(ByteArray(out.remaining()).also { out.get(it) })
        if (r.status == SSLEngineResult.Status.CLOSED) dead = true
    }
}

/**
 * One tunnel link. A packet is the same sealed datagram on every transport:
 * UDP sends it as is, streams prefix it with a 2-byte big-endian length.
 */
interface Channel : Closeable {
    val closed: Boolean
    fun send(packet: ByteArray)

    /** Blocks until a packet arrives, returns its length, or -1 when the link is closed. */
    fun read(buffer: ByteArray): Int

    /** One line of state for the diagnostics report. */
    fun describe(): String = ""
}

class UdpChannel(private val socket: DatagramSocket) : Channel {
    override val closed get() = socket.isClosed
    override fun send(packet: ByteArray) {
        runCatching { socket.send(DatagramPacket(packet, packet.size)) }
    }

    override fun read(buffer: ByteArray): Int {
        val datagram = DatagramPacket(buffer, buffer.size)
        socket.receive(datagram)
        return datagram.length
    }

    override fun close() = socket.close()
}

class StreamChannel(
    private val input: InputStream, private val output: OutputStream, private val label: String = "", private val detail: () -> String = { "" }, private val onClose: () -> Unit = {}
) : Channel {
    @Volatile override var closed = false
        private set
    private val queue = LinkedBlockingQueue<ByteArray>(256)
    @Volatile private var written = 0
    @Volatile private var lastWrite = System.currentTimeMillis()
    @Volatile private var dropped = 0
    private val writer: Thread = thread(name = "nf-stream-tx", isDaemon = true) {
        try {
            while (!closed) {
                val frame = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                output.write(frame)
                output.flush()
                written++
                lastWrite = System.currentTimeMillis()
            }
        } catch (e: Exception) {
            Journal.add("$label writer stopped: $e")
            close()
        }
    }

    override fun describe(): String {
        val where = writer.stackTrace.take(4).joinToString(" < ") { "${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        return "closed=$closed queued=${queue.size} written=$written dropped=$dropped lastWrite=${System.currentTimeMillis() - lastWrite}ms ago " +
            "writer=${writer.state} [$where] ${detail()}"
    }

    override fun send(packet: ByteArray) {
        if (closed) return
        val frame = ByteArray(2 + packet.size)
        frame[0] = (packet.size shr 8).toByte()
        frame[1] = packet.size.toByte()
        System.arraycopy(packet, 0, frame, 2, packet.size)
        if (!queue.offer(frame)) dropped++ // a full queue drops the packet, like a congested network
    }

    override fun read(buffer: ByteArray): Int {
        try {
            val hi = input.read()
            val lo = input.read()
            if (hi < 0 || lo < 0) return -1
            val n = (hi shl 8) or lo
            if (n > buffer.size) return -1
            var got = 0
            while (got < n) {
                val r = input.read(buffer, got, n - got)
                if (r < 0) return -1
                got += r
            }
            return n
        } catch (e: IOException) {
            return -1
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        Journal.add("$label channel closed")
        runCatching { onClose() }
    }
}

object Http {
    fun readLine(input: InputStream): String {
        val line = StringBuilder()
        while (true) {
            val b = input.read()
            if (b < 0) throw IOException("connection closed")
            if (b == '\n'.code) break
            if (b != '\r'.code) line.append(b.toChar())
        }
        return line.toString()
    }

    /** Sends the request that turns this stream into a tunnel link and waits for the server's 200. */
    fun openTunnel(input: InputStream, output: OutputStream) {
        output.write("POST /tunnel HTTP/1.1\r\nHost: netfusion\r\nContent-Length: 0\r\n\r\n".toByteArray())
        output.flush()
        val status = readLine(input)
        if (!status.startsWith("HTTP/1.1 200")) throw IOException("tunnel refused: $status")
        while (readLine(input).isNotEmpty()) { /* skip headers */ }
    }

    /** One request with `Connection: close`; returns (status, body). Handles Content-Length, chunked and read-to-end. */
    fun call(input: InputStream, output: OutputStream, host: String, method: String, path: String, token: String, body: ByteArray?): Pair<Int, String> {
        val head = StringBuilder("$method $path HTTP/1.1\r\nHost: $host\r\nConnection: close\r\n")
        if (token.isNotEmpty()) head.append("Authorization: Bearer $token\r\n")
        if (body != null) head.append("Content-Type: application/json\r\nContent-Length: ${body.size}\r\n")
        head.append("\r\n")
        output.write(head.toString().toByteArray() + (body ?: ByteArray(0)))
        output.flush()
        val status = readLine(input).split(" ").getOrNull(1)?.toIntOrNull() ?: throw IOException("bad response")
        var length = -1
        var chunked = false
        while (true) {
            val h = readLine(input)
            if (h.isEmpty()) break
            val (k, v) = h.split(":", limit = 2).let { it[0].trim().lowercase() to it.getOrElse(1) { "" }.trim() }
            if (k == "content-length") length = v.toIntOrNull() ?: -1
            if (k == "transfer-encoding" && v.lowercase().contains("chunked")) chunked = true
        }
        val out = java.io.ByteArrayOutputStream()
        fun take(n: Int) {
            val buf = ByteArray(minOf(n, 8192))
            var left = n
            while (left > 0) {
                val r = input.read(buf, 0, minOf(left, buf.size))
                if (r < 0) throw IOException("connection closed")
                out.write(buf, 0, r)
                left -= r
            }
        }
        when {
            chunked -> while (true) {
                val size = readLine(input).substringBefore(';').trim().toInt(16)
                if (size == 0) break
                take(size)
                readLine(input)
            }
            length >= 0 -> take(length)
            else -> while (true) {
                val b = input.read()
                if (b < 0) break
                out.write(b)
            }
        }
        return status to out.toString(Charsets.UTF_8.name())
    }
}
