package com.netfusion.app.ui

import android.app.Activity
import android.content.Intent
import android.net.VpnService
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PowerSettingsNew
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.cdn.Cdn
import com.netfusion.app.cdn.runCdnScan
import com.netfusion.app.data.Store
import com.netfusion.app.radar.currentNetwork
import com.netfusion.app.xray.SiteResult
import com.netfusion.app.xray.VpnState
import com.netfusion.app.xray.XrayVpn
import com.netfusion.app.xray.SpeedResult
import com.netfusion.app.xray.runSiteTests
import com.netfusion.app.xray.runSpeedTest
import com.netfusion.app.xray.runDiagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private var autoTried = false

/** The main screen: one big button. The route is chosen by itself: the best measured one for the network in use. */
@Composable
fun HomeScreen(store: Store, goRoutes: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status = VpnState.status
    var sites by remember { mutableStateOf<List<SiteResult>?>(null) }
    var testing by remember { mutableStateOf(false) }
    var speed by remember { mutableStateOf<SpeedResult?>(null) }
    var diag by remember { mutableStateOf<List<String>?>(null) }
    var diagBusy by remember { mutableStateOf(false) }
    var measuring by remember { mutableStateOf(false) }
    var scanning by remember { mutableStateOf(false) }
    var scanText by remember { mutableStateOf("") }

    fun begin() = context.startForegroundService(Intent(context, XrayVpn::class.java))
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        if (it.resultCode == Activity.RESULT_OK) begin()
    }
    val on = status == "on" || status == "starting"
    fun connect() { sites = null; val ask = VpnService.prepare(context); if (ask != null) permission.launch(ask) else begin() }
    fun toggle() {
        val cdnNow = if (store.activeServer == Cdn.MARKER) store.cdn() else null
        val netNow = currentNetwork(context)
        when {
            on -> context.startService(Intent(context, XrayVpn::class.java).setAction(XrayVpn.STOP))
            scanning -> {}
            // CDN mode and nothing measured for this network yet: measure first (it must happen outside the VPN), then connect.
            cdnNow != null && netNow != null && store.cdnRoutes(netNow.key).isEmpty() -> {
                scanning = true; scanText = ""
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCdnScan(context, store, cdnNow, { p -> scanText = "${p.done}/${p.total}" })
                    }
                    scanning = false
                    connect()
                }
            }
            else -> connect()
        }
    }

    // Auto-connect: once per app start, and only when the system VPN permission was already granted.
    LaunchedEffect(Unit) {
        if (store.autoConnect && !autoTried && VpnState.status == "off" && VpnService.prepare(context) == null) begin()
        autoTried = true
    }

    val server = store.activeServerLink()
    val cdn = if (store.activeServer == Cdn.MARKER) store.cdn() else null
    val here = currentNetwork(context)
    val cdnBest = if (cdn != null) here?.let { store.cdnRoutes(it.key).firstOrNull() } else null
    val best = if (server != null || cdn != null) null else here?.let { fromJson(store.radar(it.key)).firstOrNull { p -> p.ip != null } }
    val color = when { scanning -> Amber; status == "on" -> Green; status == "starting" -> Amber; status == "failed" -> Red; else -> Muted }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandMark()
            Title("NetFusion")
        }
        Spacer(Modifier.height(18.dp))
        Surface(
            onClick = { toggle() }, shape = CircleShape, color = color.copy(alpha = .12f),
            border = BorderStroke(3.dp, color), modifier = Modifier.size(170.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(Icons.Default.PowerSettingsNew, contentDescription = null, tint = color, modifier = Modifier.size(72.dp))
            }
        }
        Text(
            if (scanning) tr("Scanning your network…", "در حال اسکن شبکه شما…") else when (status) {
                "on" -> tr("Connected", "متصل")
                "starting" -> tr("Connecting…", "در حال اتصال…")
                "failed" -> tr("Could not connect", "وصل نشد")
                else -> tr("Tap to connect", "برای اتصال بزنید")
            },
            color = color, fontSize = 20.sp
        )
        if (status == "on") {
            Note(tr("A test request through the VPN took ${VpnState.checkMs} ms.", "یک درخواست آزمایشی از طریق VPN ${VpnState.checkMs} میلی‌ثانیه طول کشید."))
        }
        if (status == "failed") Text(VpnState.detail, color = Red, textAlign = TextAlign.Center)

        if (scanning) Note(tr("Measuring the cleanest Cloudflare addresses for this network, about a minute. $scanText", "در حال اندازه‌گیری تمیزترین آی‌پی‌های کلودفلر برای این شبکه، حدود یک دقیقه. $scanText"))
        Card {
            Title(if (server != null || cdn != null) tr("Server", "سرور") else tr("Route", "مسیر"))
            when {
                cdn != null && !on -> {
                    Note(tr("Cloudflare CDN  ·  ${cdn.host}", "CDN کلودفلر  ·  ${cdn.host}"))
                    if (cdnBest != null) Note(tr("Best for ${here?.label}: ${cdnBest.ip}:${cdnBest.port} (open ${cdnBest.openMs} ms, tunnel ${cdnBest.tunnelMs} ms)",
                        "بهترین برای ${here?.label}: ${cdnBest.ip}:${cdnBest.port} (باز شدن ${cdnBest.openMs} میلی‌ثانیه، تونل ${cdnBest.tunnelMs} میلی‌ثانیه)"))
                    else Note(tr("Nothing measured for ${here?.label ?: "this network"} yet. The first connection measures it by itself (about a minute).",
                        "برای ${here?.label ?: "این شبکه"} هنوز چیزی اندازه‌گیری نشده. اولین اتصال خودش اندازه‌گیری می‌کند (حدود یک دقیقه)."))
                }
                server != null && !on -> Note(tr("Server: ", "سرور: ") + "${server.label}  ·  ${server.host}:${server.port}")
                on && VpnState.route.isNotEmpty() ->
                    Note(tr("In use: ", "در استفاده: ") + VpnState.route + (if (VpnState.network.isNotEmpty()) "  ·  ${VpnState.network}" else ""))
                best != null -> {
                    Note(tr("Chosen automatically for ${here?.label}: ", "انتخاب خودکار برای ${here?.label}: ") + "${best.ip}:${best.port}")
                    if (best.pingMs >= 0) Note(tr("Measured ping ${best.pingMs} ms, ${num(best.kBps, 0)} KB/s upload.", "پینگ اندازه‌گیری‌شده ${best.pingMs} میلی‌ثانیه، آپلود ${num(best.kBps, 0)} کیلوبایت بر ثانیه."))
                }
                else -> {
                    Note(tr(
                        "No scan for ${here?.label ?: "this network"} yet. Run the radar once so the app can pick clean addresses for it.",
                        "برای ${here?.label ?: "این شبکه"} هنوز اسکنی نیست. یک‌بار رادار را اجرا کنید تا برنامه آی‌پی‌های تمیز را برایش انتخاب کند."
                    ))
                    SecondaryButton(tr("Open the radar", "باز کردن رادار"), onClick = goRoutes)
                }
            }
        }

        if (status == "on") {
            SecondaryButton(
                if (measuring) tr("Measuring…", "در حال اندازه‌گیری…") else tr("Speed test", "تست سرعت"),
                enabled = !measuring, onClick = { measuring = true; scope.launch { speed = runSpeedTest(); measuring = false } }
            )
            speed?.let { r ->
                val setup = r.medianSetup
                Text(
                    tr("New connection: ", "اتصال تازه: ") + (if (setup != null) "$setup ms (${r.setupMs.minOrNull()}–${r.setupMs.maxOrNull()})" else "N/A") +
                        (if (r.setupErrors > 0) "  ·  ${r.setupErrors}/5 " + tr("failed", "ناموفق") else ""),
                    color = White, fontSize = 13.sp
                )
                Text(
                    tr("Download: ", "دانلود: ") + (if (r.downMBps != null) "${num(r.downMBps, 2)} MB/s (${num(r.downBytes / 1e6, 1)} MB, ${num(r.downSeconds, 1)} s)" else "N/A — ${r.downError}"),
                    color = White, fontSize = 13.sp
                )
            }
            SecondaryButton(
                if (testing) tr("Testing sites…", "در حال تست سایت‌ها…") else tr("Test blocked sites", "تست سایت‌های فیلترشده"),
                enabled = !testing, onClick = { testing = true; scope.launch { sites = runSiteTests(); testing = false } }
            )
            SecondaryButton(
                if (diagBusy) tr("Diagnosing…", "در حال تشخیص…") else tr("Full diagnosis", "تشخیص کامل"),
                enabled = !diagBusy, onClick = { diagBusy = true; scope.launch { diag = runDiagnostics(context); diagBusy = false } }
            )
            diag?.forEach { line -> Text(line, color = if (line.contains("FAILED")) Red else White, fontSize = 11.sp) }
            sites?.forEach { r ->
                Text(
                    (if (r.reachable) "✓ " else "✗ ") + r.host + " — " + (if (r.reachable) "HTTP ${r.code}, ${r.ms} ms" else r.error),
                    color = if (r.reachable) Green else Red, fontSize = 13.sp
                )
            }
        }
    }
}
