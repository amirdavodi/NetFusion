package com.netfusion.app.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.Engine
import com.netfusion.app.core.Metrics

@Composable
fun DashboardScreen(engine: Engine, openAccount: () -> Unit) {
    var range by remember { mutableIntStateOf(0) }
    val windows = listOf(30_000L, 60_000L, 300_000L, 900_000L, 3_600_000L)
    val windowMs = windows[range]
    val last = engine.samples.lastOrNull().takeIf { engine.monitoring }
    val end = engine.samples.lastOrNull()?.at ?: 0L
    val shown = engine.samples.filter { end - it.at <= windowMs }
    val stats = engine.latest
    val health = if (engine.monitoring) Metrics.health(stats) else null

    val online = engine.paths.any { it.validated }
    val status = when {
        engine.paths.isEmpty() -> tr("Disconnected", "قطع")
        !online -> tr("Connecting / no internet", "بدون اینترنت")
        engine.monitoring && stats.failurePct == 100.0 -> tr("Server unavailable", "سرور تست در دسترس نیست")
        health != null && health < 60 -> tr("Degraded", "ضعیف")
        else -> tr("Connected", "متصل")
    }

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                BrandMark(40.dp)
                Column {
                    Text("NETFUSION", color = White, fontSize = 20.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                    Note("One Connection. Multiple Paths. Better Internet.")
                }
            }
        }
        item { PowerCard(engine, openAccount) }
        item {
            Card(highlight = online) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(status, color = if (status == tr("Connected", "متصل")) Green else Amber, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    Pill(if (engine.vpn) "VPN" else tr("Direct", "مستقیم"), if (engine.vpn) Green else Muted)
                }
                Info(tr("Active connections", "اتصال‌های فعال"), engine.paths.size.toString())
                Info(tr("Network health", "امتیاز سلامت"), health?.let { "$it / 100" } ?: "N/A")
                Info(tr("Monitoring time", "مدت پایش"), if (engine.monitoring) {
                    val s = ((if (end > 0) end else SystemClock.elapsedRealtime()) - engine.startedAt).coerceAtLeast(0) / 1000
                    "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
                } else "N/A")
                Info(tr("VPN", "VPN"), if (engine.vpn) tr("Active", "فعال") else tr("Off", "خاموش"))
                SecondaryButton(
                    if (engine.monitoring) tr("Stop monitoring", "توقف پایش") else tr("Start monitoring", "شروع پایش"),
                    engine::toggleMonitoring, Modifier.fillMaxWidth()
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric("↓ DOWNLOAD", num(last?.down, 2), "Mbps", Modifier.weight(1f), Green)
                Metric("↑ UPLOAD", num(last?.up, 2), "Mbps", Modifier.weight(1f), Blue)
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Metric("PING", num(stats.latencyMs.takeIf { engine.monitoring }, 0), "ms", Modifier.weight(1f))
                Metric("JITTER", num(stats.jitterMs.takeIf { engine.monitoring }), "ms", Modifier.weight(1f))
                Metric("LOSS", num(stats.failurePct.takeIf { engine.monitoring }, 0), "%", Modifier.weight(1f))
            }
        }
        item {
            Note(tr(
                "Speeds are this phone's real traffic right now (idle = near zero). Ping is TCP connect time to ${engine.host}; loss is the share of the last 20 probes that failed.",
                "سرعت‌ها ترافیک واقعی همین لحظه‌ی گوشی است (در حالت بیکار نزدیک صفر). پینگ زمان اتصال TCP به ${engine.host} است و LOSS درصد ۲۰ تلاش آخر که ناموفق بوده."
            ))
        }
        item { Section(tr("Live graphs", "نمودارهای زنده")) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                listOf("Live", "1m", "5m", "15m", "1h").forEachIndexed { i, label ->
                    FilterChip(selected = range == i, onClick = { range = i }, label = { Text(label, fontSize = 11.sp) })
                }
            }
        }
        item { Card { Title("Download (Mbps)"); Chart(shown.map { it.at to it.down }, windowMs, Green) } }
        item { Card { Title("Upload (Mbps)"); Chart(shown.map { it.at to it.up }, windowMs, Blue) } }
        item { Card { Title("Ping (ms)"); Chart(shown.map { it.at to it.ping }, windowMs, Amber) } }
        item { Card { Title("Jitter (ms)"); Chart(shown.map { it.at to it.jitter }, windowMs, Blue) } }
        item { Card { Title("Loss (%)"); Chart(shown.map { it.at to it.loss }, windowMs, Amber) } }
    }
}
