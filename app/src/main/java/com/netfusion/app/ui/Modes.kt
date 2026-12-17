package com.netfusion.app.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.netfusion.app.Engine
import com.netfusion.app.core.Metrics
import com.netfusion.app.core.Mode

@Composable
fun ModesScreen(engine: Engine) {
    val paths = engine.pathQualities()
    val best = Metrics.best(paths, engine.mode)
    val modes = listOf(
        Triple(Mode.SMART, "Smart Auto", tr("Balances latency, jitter and failures", "تعادل بین تأخیر، نوسان و خطا")),
        Triple(Mode.GAMING, "Gaming", tr("Favors low ping and jitter", "اولویت با پینگ و نوسان کم")),
        Triple(Mode.DOWNLOAD, "Download Boost", tr("Favors the highest tested speed", "اولویت با بیشترین سرعت تست‌شده")),
        Triple(Mode.STABILITY, "Stability", tr("Favors the fewest failures", "اولویت با کمترین قطعی"))
    )
    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        modes.forEach { (mode, name, description) ->
            item {
                Card(Modifier.clickable { engine.selectMode(mode) }, highlight = engine.mode == mode) {
                    Row {
                        RadioButton(selected = engine.mode == mode, onClick = { engine.selectMode(mode) })
                        Column { Title(name); Note(description) }
                    }
                }
            }
        }
        item {
            Card {
                Title(tr("Network assistant", "دستیار شبکه"))
                if (best != null) {
                    Info(tr("Best path for this mode", "بهترین مسیر این حالت"), best.name)
                    Info("Ping / Jitter", "${num(best.stats.latencyMs, 0)} / ${num(best.stats.jitterMs)} ms")
                    Info(tr("Failed probes", "تلاش ناموفق"), num(best.stats.failurePct, 0) + " %")
                    if (engine.mode == Mode.DOWNLOAD) Info(tr("Last test", "آخرین تست"), num(best.downMbps) + " Mbps")
                    if (paths.size < 2) Note(tr("Only one path is available, so there is nothing to compare.", "فقط یک مسیر فعال است و مقایسه‌ای ممکن نیست."))
                } else {
                    Note(if (engine.mode == Mode.DOWNLOAD)
                        tr("Run a speed test on each connection first.", "اول برای هر اتصال تست سرعت بگیر.")
                    else tr("Waiting for measurements.", "در انتظار اندازه‌گیری."))
                }
                paths.filter { (it.stats.failurePct ?: 0.0) >= 10 }.forEach {
                    Note(tr("${it.name}: ${num(it.stats.failurePct, 0)}% of probes are failing.", "${it.name}: ${num(it.stats.failurePct, 0)}٪ تلاش‌ها ناموفق است."))
                }
                paths.filter { (it.stats.jitterMs ?: 0.0) >= 30 }.forEach {
                    Note(tr("${it.name} has high jitter; games and calls may stutter.", "${it.name} نوسان زیادی دارد؛ بازی و تماس ممکن است لگ بزند."))
                }
            }
        }
        item {
            Note(tr(
                "While NetFusion is on: Gaming uses the lowest-ping path, Download Boost splits packets across paths, Stability sends every packet on all paths (double data), Smart duplicates small packets and splits large ones.",
                "وقتی NetFusion روشن است: Gaming از مسیر کم‌پینگ می‌رود، Download Boost بسته‌ها را بین مسیرها تقسیم می‌کند، Stability هر بسته را از همه‌ی مسیرها می‌فرستد (مصرف دو برابر)، Smart بسته‌های کوچک را تکرار و بزرگ‌ها را تقسیم می‌کند."
            ))
        }
    }
}
