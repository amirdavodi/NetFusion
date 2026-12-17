package com.netfusion.app.tunnel

import android.content.Context
import android.net.Network
import java.net.URL
import java.security.MessageDigest
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.X509TrustManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** "host:port#sha256-of-certificate", printed by the server installer. */
data class ServerCode(val host: String, val port: Int, val fingerprint: String) {
    companion object {
        fun parse(text: String): ServerCode? {
            val m = Regex("""^([A-Za-z0-9.-]+):(\d{1,5})#([0-9a-fA-F]{64})$""").find(text.trim()) ?: return null
            val port = m.groupValues[2].toInt()
            if (port !in 1..65535) return null
            return ServerCode(m.groupValues[1], port, m.groupValues[3].lowercase())
        }
    }
}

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
class Api(private val server: ServerCode, private val token: String, private val network: Network? = null) {
    private val trust = object : X509TrustManager {
        override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) =
            throw CertificateException("not used")
        override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
            val got = MessageDigest.getInstance("SHA-256").digest(chain[0].encoded).joinToString("") { "%02x".format(it) }
            if (got != server.fingerprint) throw CertificateException("server certificate does not match the server code")
        }
        override fun getAcceptedIssuers() = emptyArray<X509Certificate>()
    }

    suspend fun call(path: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val url = URL("https", server.host, server.port, path)
        val c = (network?.openConnection(url) ?: url.openConnection()) as HttpsURLConnection
        try {
            c.sslSocketFactory = SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), null) }.socketFactory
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
            val text = (if (status < 400) c.inputStream else c.errorStream)?.bufferedReader()?.readText().orEmpty()
            if (status >= 400) {
                throw ApiError(status, runCatching { JSONObject(text).getString("error") }.getOrDefault("error $status"))
            }
            JSONObject(text)
        } finally {
            c.disconnect()
        }
    }
}
