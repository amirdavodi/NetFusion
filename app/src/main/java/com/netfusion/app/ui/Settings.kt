package com.netfusion.app.ui

import android.content.Intent
import android.os.Build
import androidx.compose.ui.platform.LocalContext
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
    val context = LocalContext.current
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
                Title(tr("Battery", "باتری"))
                Note(tr("Monitoring stops when the app is not on screen. A longer interval saves battery.", "وقتی برنامه روی صفحه نیست پایش متوقف می‌شود. فاصله‌ی بیشتر باتری کمتری مصرف می‌کند."))
                OutlinedButton(onClick = {
                    runCatching { context.startActivity(Intent(android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS)) }
                }) { Text(tr("Battery settings", "تنظیمات باتری")) }
            }
        }
        item {
            Card {
                Title(tr("Diagnostics", "عیب‌یابی"))
                Note(tr("Shares app, device and connection types. IP addresses are not included.", "نسخه‌ی برنامه، دستگاه و نوع اتصال‌ها را به اشتراک می‌گذارد؛ بدون IP."))
                OutlinedButton(onClick = {
                    val report = "NetFusion 0.2.1\nAndroid ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
                        "${Build.MANUFACTURER} ${Build.MODEL}\nVPN: ${engine.vpn}\n" +
                        engine.paths.joinToString("\n") { "${it.type} validated=${it.validated} metered=${it.metered}" }
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    context.startActivity(Intent.createChooser(send, null))
                }) { Text(tr("Share report", "ارسال گزارش")) }
            }
        }
        item {
            Card {
                Title(tr("Coming soon", "به‌زودی"))
                listOf(
                    tr("Account and subscription", "حساب کاربری و اشتراک"), tr("Theme", "پوسته"),
                    tr("Notifications", "اعلان‌ها"), tr("VPN settings", "تنظیمات VPN"),
                    tr("Server selection", "انتخاب سرور"), tr("Connection priority", "اولویت اتصال‌ها"),
                    tr("Data limits", "محدودیت حجم"), tr("Auto connect", "اتصال خودکار")
                ).forEach { Info(it, tr("Not available", "غیرفعال")) }
            }
        }
        item {
            Card {
                Title(tr("Terms of use (beta)", "شرایط استفاده (بتا)"))
                Note(tr(
                    "Test software provided as is, without warranty. It does not protect or encrypt your connection. Speed tests use your data plan and you are responsible for any charges.",
                    "نرم‌افزار آزمایشی است و بدون ضمانت ارائه می‌شود. از اتصال شما محافظت یا آن را رمزنگاری نمی‌کند. تست سرعت حجم مصرف می‌کند و هزینه‌ی آن با شماست."
                ))
            }
        }
        item {
            Card {
                Title("NetFusion 0.2.1 Beta")
                Text(tr("Internet bonding and VPN are not part of this version.", "ترکیب اینترنت و VPN در این نسخه وجود ندارد."), color = Amber, fontSize = 12.sp)
            }
        }
    }
}
