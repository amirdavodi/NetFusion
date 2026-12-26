package com.netfusion.app.xray

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.netfusion.app.data.Store
import com.netfusion.app.servers.ServerLink
import com.netfusion.app.servers.parseVless
import kotlinx.coroutines.*
import nfxray.Nfxray
import nfxray.Protector
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit

/** What the screen shows. Every value comes from a real check; nothing is assumed. */
object VpnState {
    var status by mutableStateOf("off")      // off, starting, on, failed
    var detail by mutableStateOf("")
    var checkMs by mutableStateOf<Long?>(null)
    /** The route in use ("ip:port") and the network it was chosen for, shown on the home screen. */
    var route by mutableStateOf("")
    var network by mutableStateOf("")
}

class XrayVpn : VpnService() {
    private var tun: ParcelFileDescriptor? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) { stopEverything(); return START_NOT_STICKY }
        startForegroundNotice()
        scope.launch { start() }
        return START_NOT_STICKY
    }

    private suspend fun start() {
        VpnState.status = "starting"; VpnState.detail = ""; VpnState.checkMs = null
        val store = Store(this)
        val here = com.netfusion.app.radar.currentNetwork(this)
        val cdn = if (store.activeServer == com.netfusion.app.cdn.Cdn.MARKER) store.cdn() else null
        val freeMode = store.activeServer == com.netfusion.app.free.FREE_MARKER
        val free = if (freeMode) here?.let { store.freeServers(it.key) }.orEmpty().take(5).mapNotNull { runCatching { parseVless(it.raw) }.getOrNull() } else emptyList()
        if (freeMode && free.isEmpty()) return fail("no free server was measured on this network yet: open Servers and search")
        val server = if (cdn != null || freeMode) null else store.activeServerLink()
        if (cdn == null && !freeMode && server == null && store.install == null) return fail("no server is set up")
        // CDN mode: the three best routes measured on this network, then the plain name as the last resort. If a route
        // does not pass the end-to-end check below, the next one is tried by itself.
        val attempts: List<ServerLink?> = if (cdn != null) {
            val saved = here?.let { store.cdnRoutes(it.key) }.orEmpty()
            val best = saved.take(3).map { r -> parseVless(com.netfusion.app.cdn.Cdn.link(cdn.uuid, cdn.host, r.ip, r.port)) }
            val viaCdn = best + parseVless(com.netfusion.app.cdn.Cdn.link(cdn.uuid, cdn.host, null, com.netfusion.app.cdn.Cdn.PORTS.first()))
            // Measured on this very network: every route stalls on a real download (some carriers cut Cloudflare flows after
            // ~65 KB). A "connected" CDN tunnel would then show a green button and load nothing, so the user's own direct
            // server (Reality) goes first when there is one; the CDN routes stay as the fallback.
            val direct = store.servers().firstOrNull { it.security == "reality" }
            if (direct != null && saved.isNotEmpty() && saved.none { it.carriesDownloads } && saved.any { it.kbps == 0L }) listOf<ServerLink?>(direct) + viaCdn else viaCdn
        } else if (freeMode) free else listOf(server)
        // Keep every attempt's reason: the last one alone (usually the plain-name fallback) would hide why the best routes failed.
        val errors = mutableListOf<String>()
        if (cdn != null && here == null) errors += "no network was found to pick routes for"
        for ((i, attempt) in attempts.withIndex()) {
            if (i > 0) teardown()
            val error = tryOnce(store, attempt, here?.label.orEmpty())
            if (error == null) return
            errors += (if (attempts.size > 1 && attempt != null) "${attempt.host}:${attempt.port}: " else "") + error.take(160)
        }
        fail(errors.joinToString("\n"))
    }

    /** One connection attempt. Returns null when the VPN is up and passed the end-to-end check, otherwise the reason. */
    private suspend fun tryOnce(store: Store, server: ServerLink?, networkLabel: String): String? {
        val install = store.install
        // Worker mode only: use the best route measured on the network the phone is on right now (Wi-Fi, or this
        // SIM's operator). Without a scan for it, fall back to the route chosen by hand.
        val bestHere = if (server != null) null else com.netfusion.app.radar.currentNetwork(this)
            ?.let { com.netfusion.app.ui.fromJson(store.radar(it.key)).firstOrNull { p -> p.ip != null } }
        val route = if (bestHere != null) Route(bestHere.ip, bestHere.port, store.fragment) else Route(store.routeIp, store.routePort, store.fragment)
        try {
            // Resolve the server's name now, before the VPN exists: afterwards Xray's own DNS would need the tunnel.
            val address = if (server != null) java.net.InetAddress.getByName(server.host).hostAddress!!
                else route.ip ?: java.net.InetAddress.getByName(install!!.host).hostAddress!!
            val resolved = route.copy(ip = address)
            val dns = listOf(store.dns1, store.dns2).filter { com.netfusion.app.data.dnsProblem(it) == null }.ifEmpty { XrayConfig.DEFAULT_DNS }
            val builder = Builder().setSession("NetFusion").setMtu(1500).addAddress("172.19.0.1", 30).addRoute("0.0.0.0", 0)
            dns.forEach { builder.addDnsServer(it) }
            // Split tunneling. The app itself always stays inside the VPN so its own connection test is honest.
            val chosen = store.splitApps.filter { it != packageName }
            // An app that was uninstalled since it was chosen is skipped, not fatal.
            when {
                store.splitMode == "exclude" -> chosen.forEach { runCatching { builder.addDisallowedApplication(it) } }
                store.splitMode == "only" && chosen.isNotEmpty() -> {
                    builder.addAllowedApplication(packageName)
                    chosen.forEach { runCatching { builder.addAllowedApplication(it) } }
                }
            }
            VpnState.route = if (server != null) "${server.label}  ${server.host}:${server.port}" else "${resolved.ip}:${resolved.port}"
            VpnState.network = if (server != null && store.activeServer != com.netfusion.app.cdn.Cdn.MARKER) "" else networkLabel
            val pfd = builder.establish() ?: return "the system refused the VPN"
            tun = pfd
            val log = File(filesDir, "xray.log").also { it.delete() }.absolutePath
            // Xray's own sockets must stay outside the VPN, or they would loop into it.
            val protector = object : Protector { override fun protect(fd: Long) = this@XrayVpn.protect(fd.toInt()) }
            val config = if (server != null) XrayConfig.vpnServer(server, address,
                // CDN mode: Iran's DPI reassembles fragmented TLS hellos (net4people/bbs#628) and fragmenting made this route never connect, so it stays off here.
                fragment = store.fragment && store.activeServer != com.netfusion.app.cdn.Cdn.MARKER, log = log, dns = dns,
                mux = store.activeServer == com.netfusion.app.cdn.Cdn.MARKER && store.cdnMux,
                // CDN mode keeps a detailed core log on the phone (overwritten at every start) so the diagnosis can show why a connection failed.
                logLevel = if (store.activeServer == com.netfusion.app.cdn.Cdn.MARKER) "info" else "warning")
                else XrayConfig.vpn(install!!, resolved, log, dns, earlyData = store.earlyData && store.workerV >= com.netfusion.app.cloudflare.WORKER_VERSION)
            Nfxray.start(config, pfd.fd.toLong(), protector)
        } catch (e: Exception) {
            return e.message ?: e.javaClass.simpleName
        }
        // A real end-to-end check: this request leaves the phone through the VPN and the server and back.
        val (ms, error) = withContext(Dispatchers.IO) { selfTest() }
        if (ms == null) return "the test request through the VPN failed: $error" + (lastLog()?.let { " [xray: $it]" } ?: "")
        VpnState.checkMs = ms; VpnState.status = "on"; VpnState.detail = ""
        return null
    }

    private fun selfTest(): Pair<Long?, String?> {
        val client = OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build()
        var error: String? = null
        repeat(2) {
            val t0 = System.nanoTime()
            try {
                client.newCall(Request.Builder().url("https://connectivitycheck.gstatic.com/generate_204").build()).execute().use {
                    if (it.code == 204) return (System.nanoTime() - t0) / 1_000_000 to null
                    error = "HTTP ${it.code}"
                }
            } catch (e: Exception) { error = e.message ?: e.javaClass.simpleName }
        }
        return null to error
    }

    private fun lastLog() = runCatching { File(filesDir, "xray.log").readLines().takeLast(3).joinToString(" | ").take(300) }.getOrNull()?.ifBlank { null }

    private fun fail(why: String) {
        VpnState.status = "failed"; VpnState.detail = why
        teardown()
    }

    private fun teardown() {
        runCatching { Nfxray.stop() }
        runCatching { tun?.close() }
        tun = null
    }

    private fun stopEverything() {
        teardown()
        VpnState.status = "off"; VpnState.detail = ""; VpnState.checkMs = null
        @Suppress("DEPRECATION") stopForeground(true)
        stopSelf()
    }

    override fun onRevoke() = stopEverything()

    override fun onDestroy() {
        scope.cancel()
        teardown()
        if (VpnState.status != "failed") VpnState.status = "off"
        super.onDestroy()
    }

    private fun startForegroundNotice() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) manager.createNotificationChannel(NotificationChannel("vpn", "VPN", NotificationManager.IMPORTANCE_LOW))
        val notice = Notification.Builder(this, "vpn").setContentTitle("NetFusion").setContentText("VPN").setSmallIcon(android.R.drawable.ic_lock_lock).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, notice, android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        else startForeground(1, notice)
    }

    companion object { const val STOP = "com.netfusion.app.STOP" }
}
