package com.netfusion.app.ui

import android.content.Intent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.Engine
import java.text.SimpleDateFormat
import java.util.*

@Composable
fun StatisticsScreen(engine: Engine) {
    val context = LocalContext.current
    val format = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    fun total(days: Int) = engine.usage.take(days).sumOf { it.mobile + it.other }
    val pings = engine.samples.mapNotNull { it.ping }
    val jitters = engine.samples.mapNotNull { it.jitter }
    val exportTitle = tr("Export report", "خروجی گزارش")

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card {
                Title(tr("Data used while monitoring", "حجم مصرفی در زمان پایش"))
                Info(tr("Last day used", "آخرین روز"), bytes(total(1)))
                Info(tr("Last 7 active days", "۷ روز فعال اخیر"), bytes(total(7)))
                Info(tr("Last 31 active days", "۳۱ روز فعال اخیر"), bytes(total(31)))
                Info(tr("Downloaded", "دانلود"), bytes(engine.usage.sumOf { it.down }))
                Info(tr("Uploaded", "آپلود"), bytes(engine.usage.sumOf { it.up }))
                Info(tr("Mobile data", "دیتای موبایل"), bytes(engine.usage.sumOf { it.mobile }))
                Info(tr("Wi-Fi and other", "وای‌فای و سایر"), bytes(engine.usage.sumOf { it.other }))
                Note(tr("Counted only while the app is open and monitoring.", "فقط وقتی برنامه باز و در حال پایش است حساب می‌شود."))
            }
        }
        item {
            Card {
                Title(tr("This session (up to 1 hour)", "این نشست (حداکثر ۱ ساعت)"))
                Info(tr("Average ping", "میانگین پینگ"), num(pings.takeIf { it.isNotEmpty() }?.average(), 0) + " ms")
                Info(tr("Average jitter", "میانگین جیتر"), num(jitters.takeIf { it.isNotEmpty() }?.average()) + " ms")
                Info(tr("Failed probes", "تلاش ناموفق"), "${engine.samples.count { it.ping == null }} / ${engine.samples.size}")
            }
        }
        item {
            Button(
                enabled = engine.results.isNotEmpty() || engine.usage.isNotEmpty(),
                onClick = {
                    val csv = buildString {
                        appendLine("time,path,down_mbps,up_mbps,idle_ms,loaded_ms,jitter_ms")
                        engine.results.forEach {
                            appendLine("${format.format(Date(it.time))},${it.path},${it.downMbps ?: ""},${it.upMbps ?: ""},${it.idleMs ?: ""},${it.loadedMs ?: ""},${it.jitterMs ?: ""}")
                        }
                        appendLine("day,mobile_bytes,other_bytes,down_bytes,up_bytes")
                        engine.usage.forEach { appendLine("${it.day},${it.mobile},${it.other},${it.down},${it.up}") }
                    }
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, csv)
                    context.startActivity(Intent.createChooser(send, exportTitle))
                }
            ) { Text(exportTitle) }
        }
        item { Title(tr("Speed test history", "تاریخچه‌ی تست سرعت")) }
        if (engine.results.isEmpty()) item { Note(tr("No tests yet.", "هنوز تستی انجام نشده.")) }
        items(engine.results) {
            Card {
                Info(format.format(Date(it.time)), it.path)
                Info("↓ / ↑ Mbps", "${num(it.downMbps)} / ${num(it.upMbps)}")
                Info(tr("Latency idle / loaded", "تأخیر بیکار / زیر بار"), "${num(it.idleMs, 0)} / ${num(it.loadedMs, 0)} ms")
                Info("Jitter", num(it.jitterMs) + " ms")
            }
        }
    }
}
