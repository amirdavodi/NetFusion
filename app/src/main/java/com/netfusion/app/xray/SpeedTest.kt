package com.netfusion.app.xray

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit

/**
 * Real measurements through the running VPN. [setupMs]: the time for a brand-new HTTPS connection (name lookup, the
 * Worker tunnel, TLS to the site and the first reply). [downMBps]: megabytes per second while downloading a test file.
 */
data class SpeedResult(
    val setupMs: List<Long>, val setupErrors: Int,
    val downMBps: Double?, val downBytes: Long, val downSeconds: Double, val downError: String?
) {
    val medianSetup: Long? get() = setupMs.sorted().let { if (it.isEmpty()) null else it[it.size / 2] }
}

/** Test files on hosts that are not behind Cloudflare, so the Worker can reach them. The first one that answers is used. */
private val FILES = listOf("https://proof.ovh.net/files/10Mb.dat", "https://speed.hetzner.de/10MB.bin")

suspend fun runSpeedTest(): SpeedResult = withContext(Dispatchers.IO) {
    val setup = mutableListOf<Long>()
    var errors = 0
    repeat(5) {
        val t0 = System.nanoTime()
        try {
            // A new client each time: nothing is reused, so every request opens a new tunnel connection.
            val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
            client.newCall(Request.Builder().url("https://connectivitycheck.gstatic.com/generate_204").header("Connection", "close").build()).execute().use {
                if (it.code == 204) setup.add((System.nanoTime() - t0) / 1_000_000) else errors++
            }
            client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        } catch (e: Exception) { errors++ }
    }
    var bytes = 0L; var seconds = 0.0; var error: String? = null
    for (url in FILES) {
        bytes = 0; error = null
        val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(10, TimeUnit.SECONDS).build()
        val t0 = System.nanoTime()
        try {
            client.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) { error = "HTTP ${response.code}"; return@use }
                val stream = response.body!!.byteStream()
                val buffer = ByteArray(64 * 1024)
                val deadline = t0 + 8_000_000_000L
                while (System.nanoTime() < deadline) { val n = stream.read(buffer); if (n < 0) break; bytes += n }
            }
        } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        seconds = (System.nanoTime() - t0) / 1e9
        client.connectionPool.evictAll(); client.dispatcher.executorService.shutdown()
        if (error == null && bytes > 0) break
    }
    SpeedResult(setup, errors, if (bytes > 0 && seconds > 0) bytes / 1e6 / seconds else null, bytes, seconds, if (bytes > 0) null else error ?: "no data")
}
