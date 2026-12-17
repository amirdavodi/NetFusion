package com.netfusion.app

import android.content.Context
import android.net.TrafficStats
import android.os.SystemClock
import androidx.compose.runtime.*
import com.netfusion.app.core.*
import com.netfusion.app.data.*
import com.netfusion.app.net.*
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.*

data class Sample(
    val at: Long, val down: Double?, val up: Double?,
    val ping: Double?, val jitter: Double?, val loss: Double?
)

data class TestState(val running: Boolean = false, val phase: String = "", val liveMbps: Double? = null, val failed: Boolean = false)

/** Single source of truth. Compose state is only written from the main thread. */
class Engine private constructor(context: Context) {
    val store = Store(context.applicationContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val monitor = PathMonitor(context.applicationContext) { list, vpnActive ->
        scope.launch { paths = list; vpn = vpnActive }
    }

    var paths by mutableStateOf<List<PathInfo>>(emptyList()); private set
    var vpn by mutableStateOf(false); private set
    var monitoring by mutableStateOf(false); private set
    var startedAt by mutableLongStateOf(0L); private set
    var samples by mutableStateOf<List<Sample>>(emptyList()); private set
    var latest by mutableStateOf(ProbeStats(null, null, null)); private set
    var pathStats by mutableStateOf<Map<String, ProbeStats>>(emptyMap()); private set
    var mode by mutableStateOf(store.mode); private set
    var persian by mutableStateOf(store.persian); private set
    var host by mutableStateOf(store.host); private set
    var intervalSec by mutableIntStateOf(store.intervalSec); private set
    var cellular by mutableStateOf(store.cellular); private set
    var results by mutableStateOf(store.results()); private set
    var usage by mutableStateOf(store.usage()); private set
    var test by mutableStateOf(TestState()); private set

    private var loop: Job? = null
    private var testJob: Job? = null
    private var visible = false
    private var wanted = true
    private val window = ArrayDeque<Double?>()
    private val pathWindows = mutableMapOf<String, ArrayDeque<Double?>>()

    fun onVisible() {
        visible = true
        monitor.start()
        monitor.setCellular(cellular)
        if (wanted) startLoop()
    }

    fun onHidden() {
        visible = false
        stopLoop()
        cancelTest()
        monitor.stop()
    }

    fun toggleMonitoring() {
        wanted = !monitoring
        if (wanted) startLoop() else stopLoop()
    }

    private fun startLoop() {
        if (loop != null) return
        monitoring = true
        startedAt = SystemClock.elapsedRealtime()
        window.clear()
        pathWindows.clear()
        loop = scope.launch {
            var lastTime = SystemClock.elapsedRealtime()
            var rx = TrafficStats.getTotalRxBytes()
            var tx = TrafficStats.getTotalTxBytes()
            var mobile = mobileBytes()
            while (isActive) {
                val ping = Measure.tcpPing(null, host)
                push(window, ping)
                latest = Metrics.stats(window.toList())
                val perPath = paths.map { p -> async { p.id to Measure.tcpPing(p.network, host) } }.awaitAll()
                pathWindows.keys.retainAll(perPath.map { it.first }.toSet())
                pathStats = perPath.associate { (id, rtt) ->
                    val w = pathWindows.getOrPut(id) { ArrayDeque() }
                    push(w, rtt)
                    id to Metrics.stats(w.toList())
                }
                val now = SystemClock.elapsedRealtime()
                val newRx = TrafficStats.getTotalRxBytes()
                val newTx = TrafficStats.getTotalTxBytes()
                val newMobile = mobileBytes()
                val supported = rx >= 0 && newRx >= 0 && tx >= 0 && newTx >= 0
                if (supported) {
                    val total = (newRx - rx) + (newTx - tx)
                    val m = (newMobile - mobile).coerceIn(0, total.coerceAtLeast(0))
                    store.addUsage(m, (total - m).coerceAtLeast(0), newRx - rx, newTx - tx)
                    usage = store.usage()
                }
                samples = (samples + Sample(
                    now,
                    if (supported) Metrics.mbps(newRx - rx, now - lastTime) else null,
                    if (supported) Metrics.mbps(newTx - tx, now - lastTime) else null,
                    ping, latest.jitterMs, latest.failurePct
                )).takeLastWhile { now - it.at <= 3_600_000 }
                lastTime = now; rx = newRx; tx = newTx; mobile = newMobile
                delay(intervalSec * 1000L)
            }
        }
    }

    private fun stopLoop() {
        loop?.cancel()
        loop = null
        monitoring = false
    }

    private fun mobileBytes() =
        TrafficStats.getMobileRxBytes().coerceAtLeast(0) + TrafficStats.getMobileTxBytes().coerceAtLeast(0)

    private fun push(w: ArrayDeque<Double?>, v: Double?) {
        w.addLast(v)
        while (w.size > 20) w.removeFirst()
    }

    /** Tests each target alone (one path) or all paths at the same moment (combined). */
    fun runTest(targets: List<PathInfo>, combined: Boolean) =
        test(targets.map { it.network }, targets.joinToString(" + ") { it.type } + if (combined) " (combined)" else "")

    /** A null network means "the default route", which is the tunnel while it is on. */
    fun runTunnelTest() = test(listOf(null), "NetFusion tunnel")

    private fun test(targets: List<android.net.Network?>, label: String) {
        if (test.running || targets.isEmpty()) return
        testJob = scope.launch {
            test = TestState(true, "latency")
            val first = targets.first()
            val idle = Metrics.stats(List(8) { Measure.tcpPing(first, host).also { delay(150) } })
            var loaded: Double? = null
            val down = transfer("download", targets, 25_000_000L) { n, end, limit, c ->
                Measure.download(n, end, limit, c)
            }.also { loaded = it.second }.first
            val up = transfer("upload", targets, 10_000_000L) { n, end, limit, c ->
                Measure.upload(n, end, limit, c)
            }.first
            if (down == null && up == null) {
                test = TestState(failed = true)
            } else {
                store.addResult(SpeedResult(System.currentTimeMillis(), label, down, up, idle.latencyMs, loaded, idle.jitterMs))
                results = store.results()
                test = TestState()
            }
        }
    }

    /** Returns measured Mbps over one shared time window, plus latency under load. */
    private suspend fun transfer(
        phase: String, targets: List<android.net.Network?>, limitPerPath: Long,
        work: suspend (android.net.Network?, Long, Long, AtomicLong) -> Unit
    ): Pair<Double?, Double?> = coroutineScope {
        val counters = targets.map { AtomicLong() }
        val start = System.currentTimeMillis()
        val end = start + 8000
        val jobs = targets.flatMapIndexed { i, p ->
            List(3) { launch { work(p, end, limitPerPath, counters[i]) } }
        }
        // Time the last stream to finish, independently of how long a ping takes.
        val finishedAt = AtomicLong(start)
        jobs.forEach { job -> job.invokeOnCompletion { finishedAt.set(System.currentTimeMillis()) } }
        val pings = mutableListOf<Double?>()
        val pinger = launch {
            while (isActive) {
                delay(500)
                pings += Measure.tcpPing(targets.first(), host)
            }
        }
        var lastTotal = 0L
        var lastAt = start
        while (jobs.any { it.isActive }) {
            delay(500)
            val now = System.currentTimeMillis()
            val total = counters.sumOf { it.get() }
            test = TestState(true, phase, Metrics.mbps(total - lastTotal, now - lastAt))
            lastTotal = total
            lastAt = now
        }
        pinger.cancelAndJoin()
        val total = counters.sumOf { it.get() }
        // A combined result is only valid when every path really carried traffic.
        val valid = counters.all { it.get() > 0 }
        (if (valid) Metrics.mbps(total, finishedAt.get() - start) else null) to Metrics.stats(pings).latencyMs
    }

    fun cancelTest() {
        testJob?.cancel()
        test = TestState()
    }

    fun selectMode(m: Mode) { mode = m; store.mode = m }
    fun selectPersian(v: Boolean) { persian = v; store.persian = v }
    fun selectInterval(v: Int) { intervalSec = v; store.intervalSec = v }
    fun selectHost(v: String) {
        host = v; store.host = v
        window.clear(); pathWindows.clear()
    }
    fun selectCellular(v: Boolean) {
        cellular = v; store.cellular = v
        if (visible) monitor.setCellular(v)
    }
    fun resetStats() {
        store.reset()
        results = emptyList(); usage = emptyList(); samples = emptyList()
    }

    fun pathQualities(): List<PathQuality> = paths.map { p ->
        PathQuality(
            p.id, p.type, pathStats[p.id] ?: ProbeStats(null, null, null),
            results.firstOrNull { it.path == p.type }?.downMbps
        )
    }

    companion object {
        @Volatile private var instance: Engine? = null
        fun get(context: Context) = instance ?: synchronized(this) {
            instance ?: Engine(context.applicationContext).also { instance = it }
        }
    }
}
