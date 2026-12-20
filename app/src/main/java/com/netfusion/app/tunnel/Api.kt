package com.netfusion.app.tunnel

import android.content.Context
import android.net.Network
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * "host:port#sha256-of-certificate", printed by the server installer.
 * An optional "@relay.host/location" suffix routes everything through the Cloudflare relay Worker.
 */
data class ServerCode(
    val host: String, val port: Int, val fingerprint: String,
    val relayHost: String? = null, val relayLocation: String? = null,
    val reality: RealityParams? = null
) {
    companion object {
        private val pattern = Regex("""^([A-Za-z0-9.-]+):(\d{1,5})#([0-9a-fA-F]{64})(?:~(\d{1,5})/([0-9a-fA-F-]{36})/([A-Za-z0-9_-]{43})/([0-9a-fA-F]{1,16})/([A-Za-z0-9.-]{1,100}))?(?:@([A-Za-z0-9.-]+(?::\d{1,5})?)(?:/([A-Za-z0-9_-]{1,32}))?)?$""")

        fun parse(text: String): ServerCode? {
            val m = pattern.find(text.trim()) ?: return null
            val port = m.groupValues[2].toInt()
            if (port !in 1..65535) return null
            val reality = if (m.groupValues[4].isEmpty()) null else {
                val rp = m.groupValues[4].toInt()
                if (rp !in 1..65535) return null
                RealityParams(rp, m.groupValues[5].lowercase(), m.groupValues[6], m.groupValues[7].lowercase(), m.groupValues[8])
            }
            return ServerCode(
                m.groupValues[1], port, m.groupValues[3].lowercase(),
                m.groupValues[9].ifEmpty { null }, m.groupValues[10].ifEmpty { null }, reality
            )
        }
    }
}

/** "~port/uuid/publicKey/shortId/serverName" after the fingerprint: how to reach the server's VLESS + Reality entrance. */
data class RealityParams(val port: Int, val uuid: String, val publicKey: String, val shortId: String, val sni: String)

class ApiError(val status: Int, message: String) : Exception(message)

class Account(context: Context) {
    private val p = context.getSharedPreferences("account", Context.MODE_PRIVATE)
    var code: String
        get() = p.getString("code", "")!!
        set(v) = p.edit().putString("code", v).apply()
    var token: String
        get() = p.getString("token", "")!!
        set(v) = p.edit().putString("token", v).apply()
    val server get() = ServerCode.parse(code)
}

/** HTTPS client that trusts exactly one certificate: the one named in the server code. */
class Api(
    private val server: ServerCode, private val token: String, private val network: Network? = null,
    private val relayIp: String? = null, private val context: Context? = null
) {
    suspend fun call(path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val (status, text) = when {
            server.reality != null -> viaReality(path, body)
            server.relayHost != null -> viaRelay(path, body)
            else -> direct(path, body)
        }
        if (status >= 400) {
            throw ApiError(status, runCatching { JSONObject(text).getString("error") }.getOrDefault("error $status"))
        }
        JSONObject(text)
    }

    private fun viaReality(path: String, body: JSONObject?): Pair<Int, String> {
        val ssl = RealityEngine.open(context ?: throw java.io.IOException("no context for Reality"), server, network)
        try {
            return Http.call(
                ssl.inputStream, ssl.outputStream, server.host, if (body != null) "POST" else "GET", path, token,
                body?.toString()?.toByteArray()
            )
        } finally {
            runCatching { ssl.close() }
        }
    }

    private fun viaRelay(path: String, body: JSONObject?): Pair<Int, String> {
        val connection = RelayConnection.open(server, network, ip = relayIp)
        try {
            return Http.call(
                connection.input, connection.output, server.host, if (body != null) "POST" else "GET", path, token,
                body?.toString()?.toByteArray()
            )
        } finally {
            connection.close()
        }
    }

    private fun direct(path: String, body: JSONObject?): Pair<Int, String> {
        val url = URL("https", server.host, server.port, path)
        val c = (network?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection
        try {
            c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(PinnedTrust(server.fingerprint)), null) }.socketFactory
            // The certificate is pinned above, so its host name is not meaningful.
            c.setHostnameVerifier { _, _ -> true }
            c.connectTimeout = 8000
            c.readTimeout = 8000
            if (token.isNotEmpty()) c.setRequestProperty("Authorization", "Bearer $token")
            if (body != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/json")
                c.outputStream.use { it.write(body.toString().toByteArray()) }
            }
            val status = c.responseCode
            return status to (if (status < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
        } finally {
            c.disconnect()
        }
    }
}
