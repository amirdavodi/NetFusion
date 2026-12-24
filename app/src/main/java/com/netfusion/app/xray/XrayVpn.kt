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
        val server = store.activeServerLink()
        val install = store.install
        if (server == null && install == null) return fail("no server is set up")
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
            VpnState.network = if (server != null) "" else com.netfusion.app.radar.currentNetwork(this)?.label.orEmpty()
            val pfd = builder.establish() ?: return fail("the system refused the VPN")
            tun = pfd
            val log = File(filesDir, "xray.log").also { it.delete() }.absolutePath
            // Xray's own sockets must stay outside the VPN, or they would loop into it.
            val protector = object : Protector { override fun protect(fd: Long) = this@XrayVpn.protect(fd.toInt()) }
            val config = if (server != null) XrayConfig.vpnServer(server, address, store.fragment, log, dns)
                else XrayConfig.vpn(install!!, resolved, log, dns, earlyData = store.earlyData && store.workerV >= com.netfusion.app.cloudflare.WORKER_VERSION)
            Nfxray.start(config, pfd.fd.toLong(), protector)
        } catch (e: Exception) {
            return fail(e.message ?: e.javaClass.simpleName)
        }
        // A real end-to-end check: this request leaves the phone through the VPN, the Worker and back.
        val (ms, error) = withContext(Dispatchers.IO) { selfTest() }
        if (ms == null) fail("the test request through the VPN failed: $error" + (lastLog()?.let { " [xray: $it]" } ?: ""))
        else { VpnState.checkMs = ms; VpnState.status = "on"; VpnState.detail = "" }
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
