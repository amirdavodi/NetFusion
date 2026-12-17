package com.netfusion.app.ui

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.Engine

@Composable
fun ConnectionsScreen(engine: Engine) {
    val test = engine.test
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Title(tr("Keep mobile data ready", "آماده نگه داشتن دیتای موبایل"))
                        Note(tr("Measure Wi-Fi and cellular side by side. Uses some mobile data.", "وای‌فای و دیتا را کنار هم اندازه می‌گیرد. کمی حجم موبایل مصرف می‌کند."))
                    }
                    Switch(checked = engine.cellular, onCheckedChange = engine::selectCellular)
                }
            }
        }
        item {
            Card {
                Title(tr("Speed test", "تست سرعت"))
                Note(tr(
                    "Server: Cloudflare (nearest edge). Each tested path can use up to about 35 MB.",
                    "سرور: Cloudflare (نزدیک‌ترین لبه). هر مسیر تا حدود ۳۵ مگابایت مصرف می‌کند."
                ))
                if (test.running) {
                    Text("${test.phase}  ${num(test.liveMbps)} Mbps", color = Green, fontSize = 20.sp)
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = engine::cancelTest) { Text(tr("Cancel", "لغو")) }
                } else {
                    if (test.failed) Text(tr("Test failed: the server could not be reached.", "تست ناموفق بود: سرور در دسترس نیست."), color = Amber, fontSize = 12.sp)
                    if (com.netfusion.app.tunnel.Tunnel.phase == com.netfusion.app.tunnel.Phase.ON) {
                        Button(onClick = engine::runTunnelTest, modifier = Modifier.fillMaxWidth()) {
                            Text(tr("Test through NetFusion", "تست از داخل NetFusion"))
                        }
                    }
                    Button(
                        onClick = { engine.runTest(engine.paths, true) },
                        enabled = engine.paths.size > 1, modifier = Modifier.fillMaxWidth()
                    ) { Text(tr("Test all paths together", "تست همزمان همه‌ی مسیرها")) }
                    if (engine.paths.size < 2) Note(tr("Needs two active connections.", "به دو اتصال فعال نیاز دارد."))
                }
                engine.results.firstOrNull()?.let {
                    Info(tr("Last result", "آخرین نتیجه"), it.path)
                    Info("↓ / ↑ Mbps", "${num(it.downMbps)} / ${num(it.upMbps)}")
                    Info(tr("Latency idle / loaded", "تأخیر بیکار / زیر بار"), "${num(it.idleMs, 0)} / ${num(it.loadedMs, 0)} ms")
                }
            }
        }
        if (engine.paths.isEmpty()) item { Note(tr("No network found.", "شبکه‌ای پیدا نشد.")) }
        items(engine.paths, key = { it.id }) { p ->
            val s = engine.pathStats[p.id]
            Card(highlight = p.isDefault) {
                Title(p.type + if (p.isDefault) tr("  •  default", "  •  پیش‌فرض") else "")
                Info(tr("Internet", "اینترنت"), if (p.validated) tr("Working", "برقرار") else tr("Not verified", "تأیید نشده"))
                Info("Ping / Jitter", "${num(s?.latencyMs, 0)} / ${num(s?.jitterMs)} ms")
                Info(tr("Failed probes", "تلاش ناموفق"), num(s?.failurePct, 0) + " %")
                Info(tr("Signal", "سیگنال"), p.signalDbm?.let { "$it dBm" } ?: "N/A")
                Info(tr("Link estimate (Android)", "برآورد اندروید"), "↓${num(p.linkDownKbps / 1000.0, 0)} ↑${num(p.linkUpKbps / 1000.0, 0)} Mbps")
                Info(tr("Interface", "رابط"), p.iface ?: "N/A")
                Info("IP", p.addresses.joinToString("\n").ifEmpty { "N/A" })
                Info("DNS", p.dns.joinToString("\n").ifEmpty { "N/A" })
                Info(tr("Metered", "حجمی"), if (p.metered) tr("Yes", "بله") else tr("No", "خیر"))
                val up = (SystemClock.elapsedRealtime() - p.sinceElapsed) / 60_000
                Info(tr("Seen for", "مدت مشاهده"), "$up min")
                OutlinedButton(onClick = { engine.runTest(listOf(p), false) }, enabled = !test.running) {
                    Text(tr("Test this path", "تست این مسیر"))
                }
            }
        }
        item {
            Note(tr(
                "Android normally does not let an app use two Wi-Fi networks at once. For that you need a multi-WAN router.",
                "اندروید معمولاً اجازه‌ی استفاده‌ی همزمان از دو وای‌فای را نمی‌دهد. برای آن روتر Multi-WAN لازم است."
            ))
        }
    }
}
