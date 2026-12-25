package com.netfusion.app

import com.netfusion.app.cdn.*
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.ByteString
import okio.ByteString.Companion.toByteString
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.util.concurrent.atomic.AtomicReference

class CdnProbeTest {
    private lateinit var server: MockWebServer
    private val uuid = "11111111-2222-3333-4444-555555555555"

    @Before fun start() { server = MockWebServer().also { it.start() } }
    @After fun stop() = server.shutdown()

    private fun probe() = CdnProbe.probe("nf-abc12.example.com", uuid, "127.0.0.1", server.port, null, scheme = "http", timeoutMs = 4000)

    private fun answering(text: String, seen: AtomicReference<ByteString?>? = null) = MockResponse().withWebSocketUpgrade(object : WebSocketListener() {
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            seen?.set(bytes)
            webSocket.send((byteArrayOf(0, 0) + text.toByteArray()).toByteString())
        }
    })

    @Test fun measuresARouteOnlyWhenARealRequestCameBackThroughTheTunnel() {
        val seen = AtomicReference<ByteString?>()
        server.enqueue(answering("HTTP/1.1 204 No Content\r\n\r\n", seen))
        val o = probe()
        assertNotNull(o.error, o.route)
        assertTrue(o.route!!.openMs >= 0 && o.route!!.tunnelMs >= 0)
        assertEquals("127.0.0.1", o.route!!.ip); assertEquals(server.port, o.route!!.port)
        // what reached the server: the CDN path and a VLESS request for connectivitycheck.gstatic.com:80
        val request = server.takeRequest()
        assertEquals(Cdn.path(uuid), request.path)
        val b = seen.get()!!.toByteArray()
        assertEquals(uuid.replace("-", ""), b.slice(1..16).joinToString("") { "%02x".format(it) })
        assertEquals(80, ((b[19].toInt() and 255) shl 8) or (b[20].toInt() and 255))
        assertEquals("connectivitycheck.gstatic.com", String(b, 23, b[22].toInt()))
        assertTrue(String(b, 23 + b[22].toInt(), 18).startsWith("GET /generate_204"))
    }

    @Test fun anAnswerThatIsNotA204IsAFailure() {
        server.enqueue(answering("HTTP/1.1 200 OK\r\n\r\n"))
        val o = probe()
        assertNull(o.route); assertNotNull(o.error)
    }

    @Test fun keepsCloudflaresErrorCodeForTheDiagnosis() {
        server.enqueue(MockResponse().setResponseCode(521))
        val o = probe()
        assertNull(o.route); assertEquals(521, o.httpCode)
        assertEquals(CdnDiagnosis.ORIGIN_DOWN, diagnose(listOf(o)))
    }

    @Test fun aServerThatNeverAnswersTimesOut() {
        server.enqueue(MockResponse().withWebSocketUpgrade(object : WebSocketListener() { override fun onOpen(webSocket: WebSocket, response: Response) {} }))
        val o = CdnProbe.probe("nf-abc12.example.com", uuid, "127.0.0.1", server.port, null, scheme = "http", timeoutMs = 800)
        assertNull(o.route); assertTrue(o.error, o.error!!.contains("time", ignoreCase = true))
    }
}
