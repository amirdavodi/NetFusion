package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.data.Store
import com.netfusion.app.free.*
import com.netfusion.app.radar.currentNetwork
import com.netfusion.app.servers.parseVless
import com.netfusion.app.xray.VpnState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Finds free public servers, tests each one for real on the network the phone uses now, and lets the app connect to the best by itself. */
@Composable
fun FreeServersCard(store: Store, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en
    var busy by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableStateOf(0) }
    val here = remember(version) { currentNetwork(context) }
    val saved = remember(version, here?.key) { here?.let { store.freeServers(it.key) }.orEmpty() }

    Card(highlight = store.activeServer == FREE_MARKER) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = store.activeServer == FREE_MARKER, onClick = { store.activeServer = FREE_MARKER; version++; onChanged() })
            Column {
                Title(t("Free servers (automatic)", "سرورهای رایگان (خودکار)"))
                Note(t("Searches public lists, tests every server on your own network with real downloads, and connects to the best one.", "از فهرست‌های عمومی می‌گردد، هر سرور را روی شبکهٔ خودت با دانلود واقعی تست می‌کند و به بهترین وصل می‌شود."))
            }
        }
        Note(t("These servers belong to strangers. HTTPS stays private, but do not use them for banking or anything unencrypted.", "این سرورها مال افراد ناشناس است. HTTPS خصوصی می‌ماند، ولی برای بانک یا چیزهای رمزنشده استفاده نکن."))
        if (busy) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp); Note(progress)
        } else PrimaryButton(if (saved.isEmpty()) t("Search and test", "جستجو و تست") else t("Search again", "دوباره جستجو کن"), onClick = {
            if (VpnState.status == "on" || VpnState.status == "starting") { message = t("Turn the VPN off first: the test must run outside it.", "اول VPN را خاموش کن: تست باید بیرون از آن انجام شود."); return@PrimaryButton }
            val net = currentNetwork(context)
            if (net == null) { message = t("No network.", "شبکه‌ای نیست."); return@PrimaryButton }
            busy = true; message = null
            scope.launch {
                val result = withContext(Dispatchers.IO) {
                    progress = t("Downloading the lists…", "در حال گرفتن فهرست‌ها…")
                    val all = DEFAULT_FREE_SOURCES.flatMap { url -> runCatching { fetchFreeList(url) }.getOrDefault(emptyList()) }.distinctBy { it.raw }
                    if (all.isEmpty()) return@withContext null
                    val candidates = pickCandidates(all, 240)
                    progress = t("Testing ${candidates.size} of ${all.size} servers…", "تست ${candidates.size} سرور از ${all.size}…")
                    val tested = FreeTester.test(candidates, net.network) { done, total, working ->
                        progress = t("Tested $done/$total, $working carry real downloads", "تست‌شده $done/$total، $working سرور دانلود واقعی را نگه می‌دارند")
                    }
                    val ranked = rankFree(tested.entries + store.freeServers(net.key))
                    store.setFreeServers(net.key, ranked)
                    Triple(all.size, ranked, tested)
                }
                message = when {
                    result == null -> t("Could not download any list. Check the internet connection.", "هیچ فهرستی گرفته نشد. اینترنت را بررسی کن.")
                    result.second.none { it.carriesDownloads } -> {
                        val run = result.third
                        t("Of ${result.first} servers, 240 were tested: ${run.entries.size} answered a small request, none carried a real download, ${run.rejected} were refused by the core" + (run.firstError?.let { " ($it)" } ?: "") + ". Try again later: the lists change every few minutes.",
                          "از ${result.first} سرور، ۲۴۰ تا تست شد: ${run.entries.size} تا به یک درخواست کوچک جواب دادند، هیچ‌کدام دانلود واقعی را نگه نداشت، ${run.rejected} تا را هسته نپذیرفت" + (run.firstError?.let { " ($it)" } ?: "") + ". بعداً دوباره امتحان کن: فهرست‌ها هر چند دقیقه عوض می‌شوند.")
                    }
                    else -> null
                }
                busy = false; version++; onChanged()
            }
        })
        message?.let { Note(it) }
        saved.take(8).forEachIndexed { i, e ->
            val name = runCatching { parseVless(e.raw).let { "${it.host}:${it.port} ${it.kind}" } }.getOrDefault("?")
            Text("${i + 1}.  $name  —  " + t("first reply ${e.ms} ms", "اولین پاسخ ${e.ms} میلی‌ثانیه") + when {
                e.carriesDownloads -> t(", download ${e.kbps} kbit/s", "، دانلود ${e.kbps} کیلوبیت بر ثانیه"); e.kbps == 0L -> t(", download STALLS", "، دانلود قطع می‌شود"); else -> "" },
                color = if (e.carriesDownloads) (if (i == 0) Green else White) else Red, fontSize = 12.sp)
        }
    }
}
