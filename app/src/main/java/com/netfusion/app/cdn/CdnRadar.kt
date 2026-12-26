package com.netfusion.app.cdn

import android.content.Context
import android.net.Network
import com.netfusion.app.data.Store
import com.netfusion.app.radar.Progress
import com.netfusion.app.radar.currentNetwork
import java.util.Collections
import java.util.Random
import java.util.concurrent.Executors

class CdnScan(val routes: List<CdnRoute>, val outcomes: List<CdnOutcome>, val bulkTested: Int = 0, val bulkPassed: Int = 0) {
    val diagnosis get() = diagnose(outcomes)
}

/** Best first by [CdnRoute.score]; one entry per address and port. */
fun rankRoutes(routes: List<CdnRoute>, limit: Int = 20): List<CdnRoute> =
    routes.distinctBy { it.ip to it.port }.sortedWith(compareByDescending<CdnRoute> { it.carriesDownloads }.thenByDescending { if (it.carriesDownloads) it.kbps else 0 }.thenBy { it.score }).take(limit)

object CdnRadar {
    private fun <T, R> parallelMap(items: List<T>, threads: Int, cancelled: () -> Boolean, work: (T) -> R, each: (R) -> Unit): List<R> {
        val pool = Executors.newFixedThreadPool(threads)
        val out = Collections.synchronizedList(mutableListOf<R>())
        try {
            items.map { item ->
                pool.submit {
                    if (cancelled()) return@submit
                    val r = work(item)
                    out.add(r); each(r)
                }
            }.forEach { runCatching { it.get() } }
        } finally { pool.shutdownNow() }
        return out.toList()
    }

    /**
     * Phase 1: about 150 Cloudflare addresses spread over the official ranges (plus the ones that worked here before),
     * each tested with a real tunnel request on one of the five ports. Phase 2: the 12 best addresses are tested on all
     * five ports. Everything returned was measured on [network], the network the phone is using right now.
     */
    fun scan(
        cfg: CdnConfig, network: Network?, seed: List<String> = emptyList(), random: Random = Random(),
        scheme: String = "https", candidates: List<String>? = null,
        onProgress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }, bulk: Boolean = true
    ): CdnScan {
        val ips = candidates ?: (seed + Cdn.sample(150, random)).distinct()
        var done = 0
        var passed = 0
        val phase1 = parallelMap(ips.withIndex().toList(), 12, cancelled, { (i, ip) ->
            runCatching { CdnProbe.probe(cfg.host, cfg.uuid, ip, Cdn.PORTS[i % Cdn.PORTS.size], network, scheme) }
                .getOrElse { CdnOutcome(ip, Cdn.PORTS[i % Cdn.PORTS.size], null, null, it.message) }
        }) { r -> synchronized(this) { done++; if (r.route != null) passed++; onProgress(Progress(1, done, ips.size, passed)) } }

        val best = rankRoutes(phase1.mapNotNull { it.route }, 12).map { it.ip }
        if (best.isEmpty() || cancelled()) return CdnScan(emptyList(), phase1)
        val jobs = best.flatMap { ip -> Cdn.PORTS.map { ip to it } }
        done = 0; passed = 0
        val phase2 = parallelMap(jobs, 8, cancelled, { (ip, port) ->
            runCatching { CdnProbe.probe(cfg.host, cfg.uuid, ip, port, network, scheme) }
                .getOrElse { CdnOutcome(ip, port, null, null, it.message) }
        }) { r -> synchronized(this) { done++; if (r.route != null) passed++; onProgress(Progress(2, done, jobs.size, passed)) } }

        val small = rankRoutes((phase1 + phase2).mapNotNull { it.route }, 40)
        if (!bulk || cancelled()) return CdnScan(small.take(20), phase1 + phase2)

        // Phase 3: a tiny reply getting through says little (many routes carry the 204 and then stall), so the 30 best are
        // asked for a real ~300 KB download; routes that deliver it come first, fastest first.
        val toTest = small.take(30)
        done = 0; passed = 0
        val phase3 = parallelMap(toTest, 4, cancelled, { r ->
            val b = runCatching { CdnProbe.bulk(cfg.host, cfg.uuid, r.ip, r.port, network, wantBytes = 300_000, timeoutMs = 7_000, scheme = scheme) }.getOrNull()
            r.copy(kbps = if (b != null && b.bytes >= 300_000) (b.bytes * 8 / maxOf(b.ms, 1)) else 0)
        }) { r -> synchronized(this) { done++; if (r.carriesDownloads) passed++; onProgress(Progress(3, done, toTest.size, passed)) } }
        val routes = rankRoutes(phase3 + small.drop(30), 20)
        return CdnScan(routes, phase1 + phase2, phase3.size, phase3.count { it.carriesDownloads })
    }
}

/** Scans on the network the phone uses right now and keeps the result for that network (Wi-Fi, or this SIM's operator). */
fun runCdnScan(context: Context, store: Store, cfg: CdnConfig, onProgress: (Progress) -> Unit = {}, cancelled: () -> Boolean = { false }): CdnScan? {
    val here = currentNetwork(context) ?: return null
    val before = store.cdnRoutes(here.key).map { it.ip }
    val scan = CdnRadar.scan(cfg, here.network, before, onProgress = onProgress, cancelled = cancelled)
    if (scan.routes.isNotEmpty()) store.setCdnRoutes(here.key, scan.routes)
    return scan
}
