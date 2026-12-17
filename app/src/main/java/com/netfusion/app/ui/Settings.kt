package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.Engine

@Composable
fun SettingsScreen(engine: Engine) {
    var host by remember { mutableStateOf(engine.host) }
    var confirm by remember { mutableStateOf(false) }
    val valid = Regex("[A-Za-z0-9.:-]{3,100}").matches(host.trim())

    LazyColumn(contentPadding = PaddingValues(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Card {
                Title("زبان / Language")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = engine.persian, onClick = { engine.selectPersian(true) }, label = { Text("فارسی") })
                    FilterChip(selected = !engine.persian, onClick = { engine.selectPersian(false) }, label = { Text("English") })
                }
            }
        }
        item {
            Card {
                Title(tr("Monitoring interval", "فاصله‌ی اندازه‌گیری"))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(1, 2, 5, 10).forEach {
                        FilterChip(selected = engine.intervalSec == it, onClick = { engine.selectInterval(it) }, label = { Text("${it}s") })
                    }
                }
                Note(tr("Longer intervals save battery and data.", "فاصله‌ی بیشتر باتری و حجم کمتری مصرف می‌کند."))
            }
        }
        item {
            Card {
                Title(tr("Ping server", "سرور پینگ"))
                OutlinedTextField(value = host, onValueChange = { host = it }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Note(tr("Host name or IP, tested on port 443.", "نام دامنه یا IP؛ روی پورت ۴۴۳ تست می‌شود."))
                Button(onClick = { engine.selectHost(host.trim()) }, enabled = valid && host.trim() != engine.host) {
                    Text(tr("Save", "ذخیره"))
                }
            }
        }
        item {
            Card {
                Title(tr("Data", "داده‌ها"))
                OutlinedButton(onClick = { if (confirm) engine.resetStats(); confirm = !confirm }) {
                    Text(if (confirm) tr("Tap again to delete", "برای حذف دوباره بزن") else tr("Reset statistics", "پاک کردن آمار"))
                }
            }
        }
        item {
            Card {
                Title(tr("Privacy", "حریم خصوصی"))
                Note(tr(
                    "No account, ads or analytics. Settings and history stay on this phone. Ping requests go to your chosen server and speed tests go to speed.cloudflare.com, which can see your IP address.",
                    "بدون حساب، تبلیغ یا آمارگیری. تنظیمات و تاریخچه روی همین گوشی می‌ماند. پینگ به سرور انتخابی و تست سرعت به speed.cloudflare.com فرستاده می‌شود و آن‌ها IP شما را می‌بینند."
                ))
            }
        }
        item {
            Card {
                Title("NetFusion 0.2.0 Beta")
                Text(tr("Internet bonding and VPN are not part of this version.", "ترکیب اینترنت و VPN در این نسخه وجود ندارد."), color = Amber, fontSize = 12.sp)
            }
        }
    }
}
