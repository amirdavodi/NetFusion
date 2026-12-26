package com.netfusion.app.ui

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.data.Store
import com.netfusion.app.data.dnsProblem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private data class AppEntry(val label: String, val pkg: String)

@Composable
fun SettingsScreen(store: Store, persian: Boolean, onLanguage: (Boolean) -> Unit) {
    val context = LocalContext.current
    var auto by remember { mutableStateOf(store.autoConnect) }
    var fragment by remember { mutableStateOf(store.fragment) }
    var cdnMux by remember { mutableStateOf(store.cdnMux) }
    var early by remember { mutableStateOf(store.earlyData) }
    var dns1 by remember { mutableStateOf(store.dns1) }
    var dns2 by remember { mutableStateOf(store.dns2) }
    var dnsMessage by remember { mutableStateOf<String?>(null) }
    var dnsOk by remember { mutableStateOf(false) }
    var mode by remember { mutableStateOf(store.splitMode) }
    var chosen by remember { mutableStateOf(store.splitApps) }
    var picking by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Title(tr("Settings", "تنظیمات"))
        Note(tr("Changes apply the next time the VPN connects.", "تغییرها از اتصال بعدی VPN اعمال می‌شوند."))

        Card {
            Title(tr("Connection", "اتصال"))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = auto, onCheckedChange = { auto = it; store.autoConnect = it })
                Text(tr("Connect automatically when the app opens", "اتصال خودکار هنگام باز شدن برنامه"), color = White)
            }
            Note(tr("Works once the system VPN permission has been granted. It does not start at phone boot.", "بعد از دادن مجوز VPN سیستم کار می‌کند. هنگام روشن شدن گوشی شروع نمی‌شود."))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = fragment, onCheckedChange = { fragment = it; store.fragment = it })
                Text(tr("Fragment the TLS hello (helps against filtering)", "تکه‌تکه کردن TLS (برای عبور از فیلتر)"), color = White)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = cdnMux, onCheckedChange = { cdnMux = it; store.cdnMux = it })
                Text(tr("Cloudflare CDN: share one connection (Mux)", "CDN کلودفلر: اشتراک یک اتصال (Mux)"), color = White)
            }
            Note(tr("Not used in Cloudflare CDN mode: it made that route fail to connect.", "در حالت CDN کلودفلر استفاده نمی‌شود: باعث وصل نشدن این مسیر می‌شد."))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Switch(checked = early, onCheckedChange = { early = it; store.earlyData = it })
                Text(tr("Faster connection setup (early data)", "اتصال سریع‌تر (early data)"), color = White)
            }
            Note(tr(
                "Needs the newest Worker: open Servers → Worker tools and press “Publish my best routes” once. Until then this switch has no effect. Turn it off if connecting stops working.",
                "به Worker جدید نیاز دارد: در تب سرورها ← ابزارهای Worker یک‌بار «انتشار بهترین مسیرها» را بزنید. تا آن موقع اثری ندارد. اگر اتصال خراب شد، خاموشش کنید."
            ))
        }

        Card {
            Title(tr("Kill switch", "کلید قطع اضطراری"))
            Note(tr(
                "Android can block all traffic whenever the VPN drops. Only the system can do this reliably: open the VPN settings, tap the gear next to NetFusion and turn on “Always-on VPN” and “Block connections without VPN”.",
                "اندروید می‌تواند با افتادن VPN کل ترافیک را مسدود کند و فقط خود سیستم این کار را مطمئن انجام می‌دهد: تنظیمات VPN را باز کنید، چرخ‌دنده‌ی کنار NetFusion را بزنید و «Always-on VPN» و «Block connections without VPN» را روشن کنید."
            ))
            SecondaryButton(tr("Open system VPN settings", "باز کردن تنظیمات VPN سیستم"), onClick = {
                context.startActivity(Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            })
        }

        Card {
            Title("DNS")
            Note(tr("Used behind the scenes to look up names when needed. They are reached through your Worker, so Cloudflare's own 1.1.1.1 cannot be used.", "پشت صحنه برای پیدا کردن آدرس‌ها استفاده می‌شود و از راه Worker شما می‌رود، پس 1.1.1.1 خود کلودفلر قابل استفاده نیست."))
            OutlinedTextField(dns1, { dns1 = it.trim() }, singleLine = true, label = { Text(tr("Primary DNS", "DNS اصلی")) }, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(dns2, { dns2 = it.trim() }, singleLine = true, label = { Text(tr("Secondary DNS", "DNS دوم")) }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PrimaryButton(tr("Save", "ذخیره"), onClick = {
                    val problem = dnsProblem(dns1) ?: dnsProblem(dns2)
                    dnsOk = problem == null
                    dnsMessage = when (problem) {
                        null -> { store.dns1 = dns1; store.dns2 = dns2; (if (persian) "ذخیره شد" else "Saved") }
                        "cloudflare" -> if (persian) "این آدرس مال کلودفلر است و Worker به آن وصل نمی‌شود." else "That is a Cloudflare address; the Worker cannot reach it."
                        else -> if (persian) "آدرس IPv4 معتبر وارد کنید (مثلاً 8.8.8.8)." else "Enter a valid IPv4 address (for example 8.8.8.8)."
                    }
                })
                SecondaryButton(tr("Reset", "بازنشانی"), onClick = {
                    dns1 = "8.8.8.8"; dns2 = "8.8.4.4"; store.dns1 = dns1; store.dns2 = dns2; dnsOk = true
                    dnsMessage = (if (persian) "ذخیره شد" else "Saved")
                })
            }
            dnsMessage?.let { Text(it, color = if (dnsOk) Green else Red) }
        }

        Card {
            Title(tr("Split tunneling", "مسیریابی بر اساس برنامه"))
            listOf(
                "off" to tr("All apps use the VPN", "همه‌ی برنامه‌ها از VPN استفاده کنند"),
                "exclude" to tr("Selected apps bypass the VPN", "برنامه‌های انتخابی بدون VPN باشند"),
                "only" to tr("Only selected apps use the VPN", "فقط برنامه‌های انتخابی از VPN استفاده کنند")
            ).forEach { (value, text) ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = mode == value, onClick = { mode = value; store.splitMode = value })
                    Text(text, color = White)
                }
            }
            if (mode != "off") {
                Note(tr("${chosen.size} apps selected.", "${chosen.size} برنامه انتخاب شده."))
                if (mode == "only" && chosen.isEmpty()) Note(tr("Nothing selected yet: until you choose apps, every app uses the VPN.", "هنوز چیزی انتخاب نشده: تا برنامه‌ای انتخاب نکنید، همه از VPN استفاده می‌کنند."))
                SecondaryButton(tr("Choose apps", "انتخاب برنامه‌ها"), onClick = { picking = true })
            }
            Note(tr("NetFusion itself always stays inside the VPN so its connection test is honest.", "خود NetFusion همیشه داخل VPN می‌ماند تا تست اتصالش درست باشد."))
        }

        TextButton(onClick = { onLanguage(!persian) }) { Text(if (persian) "English" else "فارسی") }
    }

    if (picking) {
        val apps by produceState<List<AppEntry>?>(null) {
            value = withContext(Dispatchers.IO) {
                val pm = context.packageManager
                val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                pm.queryIntentActivities(intent, 0).map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName) }
                    .filter { it.pkg != context.packageName }.distinctBy { it.pkg }.sortedBy { it.label.lowercase() }
            }
        }
        var query by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { picking = false },
            confirmButton = { TextButton(onClick = { picking = false }) { Text(tr("Done", "تمام")) } },
            title = { Text(tr("Choose apps", "انتخاب برنامه‌ها")) },
            text = {
                Column {
                    OutlinedTextField(query, { query = it }, singleLine = true, label = { Text(tr("Search", "جستجو")) }, modifier = Modifier.fillMaxWidth())
                    val list = apps
                    if (list == null) Note(tr("Loading…", "در حال بارگذاری…"))
                    else LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(list.filter { query.isBlank() || it.label.contains(query, true) || it.pkg.contains(query, true) }, key = { it.pkg }) { app ->
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = app.pkg in chosen, onCheckedChange = {
                                    chosen = if (it) chosen + app.pkg else chosen - app.pkg
                                    store.splitApps = chosen
                                })
                                Text(app.label)
                            }
                        }
                    }
                }
            }
        )
    }
}
