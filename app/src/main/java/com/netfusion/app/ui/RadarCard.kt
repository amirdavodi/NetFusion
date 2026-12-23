package com.netfusion.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.data.Install
import com.netfusion.app.data.Store
import com.netfusion.app.radar.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicBoolean

private fun toJson(list: List<Probe>) = JSONArray().also { a ->
    list.forEach { a.put(JSONObject().put("ip", it.ip ?: JSONObject.NULL).put("port", it.port).put("ms", it.ms).put("sent", it.sent).put("ping", it.pingMs)) }
}.toString()

internal fun fromJson(text: String?): List<Probe> = runCatching {
    val a = JSONArray(text ?: return emptyList())
    (0 until a.length()).map { a.getJSONObject(it) }.map {
        Probe(if (it.isNull("ip")) null else it.getString("ip"), it.getInt("port"), it.getInt("sent"), it.getInt("sent"), it.getLong("ms"), null, it.optLong("ping", -1))
    }
}.getOrDefault(emptyList())

private fun copy(context: Context, text: String) {
    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("links", text))
}

/** Part 1: the upload test. Part 2: the radar with the 20 fastest routes for the current network. */
@Composable
fun RadarCard(install: Install, store: Store) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var test by remember { mutableStateOf<String?>(null) }
    var progress by remember { mutableStateOf<Progress?>(null) }
    var info by remember { mutableStateOf(currentNetwork(context)) }
    var best by remember { mutableStateOf(fromJson(info?.let { store.radar(it.key) })) }
    var message by remember { mutableStateOf<String?>(null) }
    var selected by remember { mutableStateOf(store.routeIp to store.routePort) }
    val cancel = remember { AtomicBoolean(false) }
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en

    Card {
        Title(tr("1. Upload test", "۱. تست آپلود"))
        Note(tr(
            "Uploads 400 messages (about 470 KB) to your Worker and counts how many arrive. This is the test that failed on the earlier relay.",
            "۴۰۰ پیام (حدود ۴۷۰ کیلوبایت) به Worker شما آپلود می‌کند و می‌شمارد چندتا رسید. همان تستی که روی رله قبلی شکست می‌خورد."
        ))
        val network = info
        Note(tr("Network: ", "شبکه: ") + (network?.label ?: tr("none (turn off any VPN)", "نامشخص (فیلترشکن را خاموش کنید)")))
        SecondaryButton(tr("Run upload test", "اجرای تست آپلود"), enabled = !busy && network != null, onClick = {
            busy = true; test = null; info = currentNetwork(context)
            scope.launch {
                val r = withContext(Dispatchers.IO) { Prober.probe(install.host, null, 443, info?.network, Radar.FULL) }
                test = if (r.ok) t("Passed: ${r.acked}/${r.sent} messages in ${r.ms} ms (${num(r.kBps, 0)} KB/s upload).",
                    "موفق: ${r.acked} از ${r.sent} پیام در ${r.ms} میلی‌ثانیه (آپلود ${num(r.kBps, 0)} کیلوبایت/ثانیه).")
                else t("Failed: ${r.acked}/${r.sent} messages arrived${r.error?.let { " ($it)" } ?: ""}.",
                    "ناموفق: ${r.acked} از ${r.sent} پیام رسید${r.error?.let { " ($it)" } ?: ""}.")
                busy = false
            }
        })
        test?.let { Text(it, color = if (it.startsWith("Passed") || it.startsWith("موفق")) Green else Amber) }
    }

    Card {
        Title(tr("2. Radar: best routes for your network", "۲. رادار: بهترین مسیرها برای شبکهٔ شما"))
        Note(tr(
            "Tries Cloudflare addresses and ports on the network you are using now (Wi-Fi or your mobile operator), measures real uploads, and keeps the 20 fastest. Results are saved per network.",
            "آی‌پی‌ها و پورت‌های کلودفلر را روی شبکه‌ای که الان استفاده می‌کنید (وای‌فای یا اپراتور موبایل) امتحان می‌کند، آپلود واقعی اندازه می‌گیرد و ۲۰ مسیر سریع‌تر را نگه می‌دارد. نتیجه برای هر شبکه جدا ذخیره می‌شود."
        ))
        Note(tr("Network: ", "شبکه: ") + (info?.label ?: "—"))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            PrimaryButton(
                if (busy) tr("Scanning…", "در حال اسکن…") else tr("Start radar", "شروع رادار"),
                enabled = !busy && info != null,
                onClick = {
                    busy = true; message = null; cancel.set(false); progress = null
                    val now = currentNetwork(context); info = now
                    scope.launch {
                        val results = withContext(Dispatchers.IO) {
                            Radar.scan(install.host, now?.network, onProgress = { progress = it }, cancelled = { cancel.get() })
                        }
                        val top = rank(results, 20)
                        if (top.isNotEmpty() && now != null) {
                            store.setRadar(now.key, toJson(top)); best = top
                            // The best measured route (speed and ping together) becomes the one the VPN uses.
                            store.routeIp = top[0].ip; store.routePort = top[0].port; selected = top[0].ip to top[0].port
                        }
                        else if (!cancel.get()) message = t(
                            "No route carried the upload on this network. The Worker cannot be used here.",
                            "هیچ مسیری روی این شبکه آپلود را نرساند. Worker روی این شبکه قابل استفاده نیست."
                        )
                        busy = false; progress = null
                    }
                }
            )
            if (busy) SecondaryButton(tr("Stop", "توقف"), onClick = { cancel.set(true) })
        }
        progress?.let {
            val step = if (it.phase == 1) tr("Quick check", "بررسی سریع") else tr("Full test of the best addresses", "تست کامل بهترین آی‌پی‌ها")
            Note("$step: ${it.done}/${it.total} · ${tr("passed", "موفق")} ${it.passed}")
        }
        message?.let { Text(it, color = Amber) }
    }

    if (best.isNotEmpty()) Card(highlight = true) {
        Title(tr("Your ${best.size} best routes (speed + ping)", "${best.size} مسیر برتر شما (سرعت + پینگ)"))
        Note(tr("Measured on ${info?.label ?: "this network"}. Each row is a subscription link you can copy.", "اندازه‌گیری روی ${info?.label ?: "این شبکه"}. هر ردیف یک لینک اشتراک است که می‌توانید کپی کنید."))
        best.forEachIndexed { i, r ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text("${i + 1}. ${r.ip ?: tr("system DNS", "DNS سیستم")}:${r.port}", color = White)
                    Note((if (r.pingMs >= 0) "${tr("ping", "پینگ")} ${r.pingMs} ms · " else "") + "${num(r.kBps, 0)} KB/s · ${r.ms} ms")
                }
                Row {
                    TextButton(onClick = { store.routeIp = r.ip; store.routePort = r.port; selected = r.ip to r.port }) {
                        Text(if (selected == (r.ip to r.port)) tr("In use", "در استفاده") else tr("Use", "استفاده"))
                    }
                    TextButton(onClick = { copy(context, install.linkFor(r.ip, r.port)) }) { Text(tr("Copy", "کپی")) }
                }
            }
        }
        SecondaryButton(tr("Copy all links", "کپی همهٔ لینک‌ها"), onClick = {
            copy(context, best.joinToString("\n") { install.linkFor(it.ip, it.port) })
        })
    }
}
