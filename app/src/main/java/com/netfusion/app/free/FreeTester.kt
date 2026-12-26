package com.netfusion.app.free

import android.net.Network
import android.os.ParcelFileDescriptor
import com.netfusion.app.servers.ServerLink
import com.netfusion.app.xray.XrayConfig
import nfxray.Nfxray
import nfxray.Protector
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Tests servers with the real core, outside the VPN: one Xray instance carries up to [BATCH] servers, each behind its own local
 * SOCKS port. Step 1: a request to a 204 page through each server. Step 2: servers that answered get a real ~300 KB download,
 * because many carry the tiny reply and then stall. Every number is measured on [network], the network the phone uses now.
 */
object FreeTester {
    const val BATCH = 40
    private const val BASE_PORT = 21000

    /** What a test run found: the servers that answered, and why the core refused the ones it could not even start. */
    class Run(val entries: List<FreeEntry>, val rejected: Int, val firstError: String?)

    fun test(links: List<ServerLink>, network: Network?, cancelled: () -> Boolean = { false }, onProgress: (done: Int, total: Int, working: Int) -> Unit = { _, _, _ -> }): Run {
        val out = Collections.synchronizedList(mutableListOf<FreeEntry>())
        var done = 0; var rejected = 0; var firstError: String? = null
        for (batch in links.chunked(BATCH)) {
            if (cancelled()) break
            val r = testSplitting(batch, network, cancelled)
            out += r.entries; rejected += r.rejected; if (firstError == null) firstError = r.firstError
            done += batch.size
            onProgress(done, links.size, out.count { it.carriesDownloads })
        }
        return Run(out.toList(), rejected, firstError)
    }

    /** One bad link makes the core refuse the whole configuration, so a refused batch is halved until the bad links are alone. */
    private fun testSplitting(batch: List<ServerLink>, network: Network?, cancelled: () -> Boolean): Run {
        if (batch.isEmpty() || cancelled()) return Run(emptyList(), 0, null)
        return try { Run(testBatch(batch, network, cancelled), 0, null) } catch (e: Exception) {
            if (batch.size == 1) return Run(emptyList(), 1, (e.message ?: e.javaClass.simpleName).take(160))
            val mid = batch.size / 2
            val a = testSplitting(batch.subList(0, mid), network, cancelled); val b = testSplitting(batch.subList(mid, batch.size), network, cancelled)
            Run(a.entries + b.entries, a.rejected + b.rejected, a.firstError ?: b.firstError)
        }
    }

    private fun testBatch(batch: List<ServerLink>, network: Network?, cancelled: () -> Boolean): List<FreeEntry> {
        val protector = object : Protector {
            override fun protect(fd: Long): Boolean {
                if (network == null) return true
                return runCatching { ParcelFileDescriptor.fromFd(fd.toInt()).use { network.bindSocket(it.fileDescriptor) } }.isSuccess
            }
        }
        Nfxray.start(XrayConfig.batchTest(batch, BASE_PORT), 0, protector)
        try {
            val results = Collections.synchronizedList(mutableListOf<FreeEntry>())
            val pool = Executors.newFixedThreadPool(16)
            try {
                batch.mapIndexed { k, link ->
                    pool.submit {
                        if (cancelled()) return@submit
                        val client = OkHttpClient.Builder().proxy(Proxy(Proxy.Type.SOCKS, InetSocketAddress("127.0.0.1", BASE_PORT + k)))
                            .connectTimeout(8, TimeUnit.SECONDS).readTimeout(8, TimeUnit.SECONDS).callTimeout(9, TimeUnit.SECONDS).build()
                        val ms = firstRequest(client) ?: return@submit
                        results += FreeEntry(link.raw, ms, download(client))
                    }
                }.forEach { runCatching { it.get() } }
            } finally { pool.shutdownNow() }
            return results.toList()
        } finally { runCatching { Nfxray.stop() } }
    }

    private fun firstRequest(client: OkHttpClient): Long? {
        val t0 = System.nanoTime()
        return runCatching {
            client.newCall(Request.Builder().url("http://connectivitycheck.gstatic.com/generate_204").build()).execute().use { if (it.code == 204) (System.nanoTime() - t0) / 1_000_000 else null }
        }.getOrNull()
    }

    /** kbit/s of a ~300 KB download, 0 when it stalled or failed. */
    private fun download(client: OkHttpClient): Long {
        val t0 = System.nanoTime()
        return runCatching {
            client.newCall(Request.Builder().url("http://deb.debian.org/debian/ls-lR.gz").build()).execute().use { r ->
                val s = r.body!!.byteStream(); val buf = ByteArray(32 * 1024); var n = 0L
                while (n < 300_000) { val k = s.read(buf); if (k < 0) break; n += k }
                if (n >= 300_000) n * 8 / maxOf((System.nanoTime() - t0) / 1_000_000, 1) else 0L
            }
        }.getOrDefault(0L)
    }
}
