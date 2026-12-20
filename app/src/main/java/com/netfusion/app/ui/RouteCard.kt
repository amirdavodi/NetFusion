package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.netfusion.app.Engine
import com.netfusion.app.data.Store
import com.netfusion.app.tunnel.*
import java.util.Random
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Finds a Cloudflare address that really carries upload traffic on this phone's networks (some networks throttle parts of
 * Cloudflare). Every number shown here is measured on the spot; nothing is assumed.
 */
@Composable
fun RouteCard(engine: Engine) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val relayHost = remember { Account(context).server?.relayHost }
    var running by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var lines by remember { mutableStateOf<List<String>>(emptyList()) }
    var version by remember { mutableIntStateOf(0) } // bumps when the saved routes change
    val networks = engine.paths.filter { it.validated && (it.type == "Wi-Fi" || it.type == "Cellular") }.distinctBy { it.type }
    val tunnelOff = Tunnel.phase == Phase.OFF

    Card {
        Title(tr("Cloudflare route", "مسیر کلودفلر"))
        Note(tr(
            "Some networks slow down or block uploads to parts of Cloudflare. This tests a spread of Cloudflare addresses on your own network and keeps one that really works.",
            "بعضی شبکه‌ها ارسال داده به بخشی از کلودفلر را کند یا قطع می‌کنند. این تست چند آدرس کلودفلر را روی شبکه‌ی خودت امتحان می‌کند و آدرسی را نگه می‌دارد که واقعاً کار می‌کند."
        ))
        if (relayHost == null) {
            Note(tr("Only for a server code that ends with @relay.host/location.", "فقط برای کد سروری که با @relay.host/location تمام می‌شود."))
        } else {
            version.let {
                listOf("Wi-Fi", "Cellular").forEach { type ->
                    val ip = Store(context).relayIp(relayHost, type)
                    Note("$type: " + (ip ?: tr("ordinary DNS", "DNS معمولی")))
                }
            }
            Button(
                enabled = !running && tunnelOff && networks.isNotEmpty(),
                onClick = {
                    running = true
                    lines = emptyList()
                    scope.launch {
                        val out = withContext(Dispatchers.IO) {
                            networks.map { path ->
                                val resolved = runCatching {
                                    path.network.getAllByName(relayHost.substringBefore(':')).mapNotNull { it.hostAddress }.filter { '.' in it }
                                }.getOrDefault(emptyList())
                                val candidates = Routes.candidates(relayHost, resolved, Random())
                                var done = 0
                                val results = RouteProbe.scan(relayHost, path.network, candidates) {
                                    done++
                                    progress = "${path.type}: $done / ${candidates.size}"
                                }
                                val best = RouteProbe.best(results)
                                val passed = results.count { it.ok }
                                if (best != null) Store(context).setRelayIp(relayHost, path.type, best.ip)
                                if (best != null) {
                                    "${path.type}: " + (best.ip ?: "system default") + " · ${best.latencyMs} ms · $passed of ${results.size} tested routes passed"
                                } else {
                                    "${path.type}: none of ${results.size} tested routes carried uploads (${results.firstOrNull { it.error != null }?.error ?: "no acknowledgements"})"
                                }
                            }
                        }
                        lines = out
                        progress = ""
                        version++
                        running = false
                    }
                }
            ) { Text(tr("Find the best Cloudflare route", "پیدا کردن بهترین مسیر کلودفلر")) }
            if (!tunnelOff) Note(tr("Turn the tunnel off first.", "اول تونل را خاموش کن."))
            if (networks.isEmpty()) Note(tr("Needs an active Wi-Fi or mobile connection.", "به اتصال فعال وای‌فای یا دیتا نیاز دارد."))
            if (running) Note(progress.ifEmpty { tr("Testing…", "در حال تست…") })
            lines.forEach { Note(it) }
            OutlinedButton(
                enabled = !running,
                onClick = {
                    listOf("Wi-Fi", "Cellular").forEach { Store(context).setRelayIp(relayHost, it, null) }
                    lines = emptyList()
                    version++
                }
            ) { Text(tr("Use ordinary DNS again", "بازگشت به DNS معمولی")) }
        }
    }
}
