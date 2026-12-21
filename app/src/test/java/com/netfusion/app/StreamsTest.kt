package com.netfusion.app

import com.netfusion.app.tunnel.*
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.net.Socket
import java.security.KeyStore
import java.security.MessageDigest
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import kotlin.concurrent.thread
import org.junit.Assert.*
import org.junit.Test

class StreamsTest {
    private class TestServer(val port: Int, val fingerprint: String)

    /** A real TLS server (JDK) that speaks the tunnel handshake and then echoes frames. */
    private fun startServer(): TestServer {
        val dir = createTempDir("nf-tls")
        val file = File(dir, "k.p12")
        val keytool = File(System.getProperty("java.home"), "bin/keytool").path
        val exit = ProcessBuilder(
            keytool, "-genkeypair", "-alias", "t", "-keyalg", "RSA", "-keysize", "2048", "-dname", "CN=test",
            "-validity", "2", "-storetype", "PKCS12", "-keystore", file.path, "-storepass", "changeit"
        ).redirectErrorStream(true).start().also { it.inputStream.readBytes() }.waitFor()
        assertEquals("keytool failed", 0, exit)
        val store = KeyStore.getInstance("PKCS12").apply { file.inputStream().use { load(it, "changeit".toCharArray()) } }
        val fingerprint = MessageDigest.getInstance("SHA-256").digest(store.getCertificate("t").encoded).joinToString("") { "%02x".format(it) }
        val context = SSLContext.getInstance("TLS").apply {
            init(KeyManagerFactory.getInstance("SunX509").apply { init(store, "changeit".toCharArray()) }.keyManagers, null, null)
        }
        val listener = context.serverSocketFactory.createServerSocket(0)
        thread(isDaemon = true) {
            while (true) {
                val client = try { listener.accept() } catch (e: Exception) { return@thread }
                thread(isDaemon = true) {
                    try {
                        val input = client.getInputStream()
                        val output = client.getOutputStream()
                        while (Http.readLine(input).isNotEmpty()) { /* request headers */ }
                        output.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".toByteArray())
                        output.flush()
                        val buffer = ByteArray(4096)
                        while (true) { // echo every byte back: frames stay intact
                            val n = input.read(buffer)
                            if (n < 0) break
                            output.write(buffer, 0, n)
                            output.flush()
                        }
                    } catch (e: Exception) {
                        // the client went away
                    } finally {
                        client.close()
                    }
                }
            }
        }
        return TestServer(listener.localPort, fingerprint)
    }

    /** Wires a TlsPipe to a plain TCP socket, the way the relay would carry it. */
    private fun pipeTo(server: TestServer, fingerprint: String): Pair<TlsPipe, Socket> {
        val socket = Socket("127.0.0.1", server.port)
        val pipe = TlsPipe("localhost", server.port, PinnedTrust(fingerprint)) {
            socket.getOutputStream().write(it)
            socket.getOutputStream().flush()
        }
        thread(isDaemon = true) {
            val buffer = ByteArray(8192)
            try {
                while (true) {
                    val n = socket.getInputStream().read(buffer)
                    if (n < 0) break
                    pipe.feed(buffer.copyOf(n))
                }
            } catch (e: Exception) {
                // closed
            }
            pipe.eof()
        }
        return pipe to socket
    }

    @Test fun tunnelFramesTravelThroughTlsOverAPipe() {
        val server = startServer()
        val (pipe, socket) = pipeTo(server, server.fingerprint)
        try {
            pipe.connect(15_000)
            Http.openTunnel(pipe.input, pipe.output)
            val channel = StreamChannel(pipe.input, pipe.output)
            repeat(20) { i ->
                val packet = ByteArray(100 + i * 40) { (it + i).toByte() }
                channel.send(packet)
                val buffer = ByteArray(2048)
                val n = channel.read(buffer)
                assertEquals(packet.size, n)
                assertArrayEquals(packet, buffer.copyOf(n))
            }
            channel.close()
        } finally {
            pipe.close()
            socket.close()
        }
    }

    @Test fun aDifferentCertificateIsRefused() {
        val server = startServer()
        val (pipe, socket) = pipeTo(server, "0".repeat(64))
        try {
            pipe.connect(15_000)
            fail("a certificate that is not the pinned one was accepted")
        } catch (e: IOException) {
            // expected
        } finally {
            pipe.close()
            socket.close()
        }
    }

    @Test fun httpResponsesAreParsed() {
        fun reply(text: String) =
            Http.call(ByteArrayInputStream(text.toByteArray()), ByteArrayOutputStream(), "h", "GET", "/x", "", null)
        assertEquals(200 to "hello world", reply("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n5\r\nhello\r\n6\r\n world\r\n0\r\n\r\n"))
        assertEquals(401 to "{\"error\":\"no\"}", reply("HTTP/1.1 401 Unauthorized\r\nContent-Length: 14\r\n\r\n{\"error\":\"no\"}"))
        assertEquals(200 to "tail", reply("HTTP/1.1 200 OK\r\nConnection: close\r\n\r\ntail"))
    }

    @Test fun serverCodesWithAndWithoutRelay() {
        val fp = "ab".repeat(32)
        val plain = ServerCode.parse("1.2.3.4:443#$fp")!!
        assertNull(plain.relayHost)
        val relay = ServerCode.parse("1.2.3.4:443#$fp@nf-relay.user.workers.dev/sg")!!
        assertEquals("nf-relay.user.workers.dev", relay.relayHost)
        assertEquals("sg", relay.relayLocation)
        assertEquals(443, relay.port)
        assertNull(ServerCode.parse("1.2.3.4:443#short@x/y"))
    }
}

class RoutesTest {
    @org.junit.Test
    fun candidatesStayInsideCloudflareRanges() {
        val list = Routes.candidates("netfusion-relay.example.workers.dev", listOf("104.18.2.3"), java.util.Random(1))
        org.junit.Assert.assertNull(list.first()) // ordinary DNS is always tried first
        val addresses = list.drop(1).filterNotNull()
        org.junit.Assert.assertEquals(addresses.size, addresses.toSet().size)
        org.junit.Assert.assertTrue(addresses.size >= Routes.ranges.size * 5)
        org.junit.Assert.assertTrue(addresses.all { Routes.inRanges(it) })
        org.junit.Assert.assertTrue(addresses.none { it.endsWith(".0") || it.endsWith(".255") })
        org.junit.Assert.assertTrue("104.18.2.3" in addresses)
    }

    @org.junit.Test
    fun otherRelaysAreOnlyTestedWithOrdinaryDns() {
        org.junit.Assert.assertEquals(listOf<String?>(null), Routes.candidates("10.0.2.2:9000", emptyList(), java.util.Random(1)))
        org.junit.Assert.assertEquals(listOf<String?>(null), Routes.candidates("relay.example.com", emptyList(), java.util.Random(1)))
    }

    @org.junit.Test
    fun rangeCheckRejectsOutsiders() {
        org.junit.Assert.assertTrue(Routes.inRanges("172.67.10.20"))
        org.junit.Assert.assertFalse(Routes.inRanges("8.8.8.8"))
        org.junit.Assert.assertFalse(Routes.inRanges("not an ip"))
    }

    @org.junit.Test
    fun bestPicksTheFastestRouteThatCarriedEverything() {
        val results = listOf(
            RouteResult("1.1.1.1", 10, 30, 0, null), RouteResult("2.2.2.2", 30, 30, 400, null),
            RouteResult("3.3.3.3", 30, 30, 150, null), RouteResult("4.4.4.4", 0, 30, 0, "timeout")
        )
        org.junit.Assert.assertEquals("3.3.3.3", RouteProbe.best(results)?.ip)
        org.junit.Assert.assertNull(RouteProbe.best(results.filter { !it.ok }))
    }

    @Test fun realityCodeParsesAndBuildsConfig() {
        val fp = "a".repeat(64)
        val pbk = "A".repeat(43)
        val uuid = "11111111-2222-3333-4444-555555555555"
        val code = ServerCode.parse("1.2.3.4:443#$fp~8443/$uuid/$pbk/ab12cd34/www.microsoft.com")!!
        assertEquals(8443, code.reality!!.port)
        assertEquals(pbk, code.reality!!.publicKey)
        assertNull(code.relayHost)
        assertNull(ServerCode.parse("1.2.3.4:443#$fp~99999/$uuid/$pbk/ab/x.com"))
        val text = RealityConfig.build(code, 12345, "/tmp/x.log")
        assertTrue(text.contains("\"port\": 12345"))
        assertTrue(text.contains("\"security\": \"reality\""))
        assertTrue(text.contains(pbk))
        assertTrue(text.contains("\"address\": \"1.2.3.4\""))
        assertTrue(text.contains("\"port\": 443,"))
    }
}
