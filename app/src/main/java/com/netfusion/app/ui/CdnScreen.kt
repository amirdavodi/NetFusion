package com.netfusion.app.ui

import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.cdn.*
import com.netfusion.app.cloudflare.CloudflareApi
import com.netfusion.app.cdn.runCdnBulkTest
import com.netfusion.app.cloudflare.SecretStore
import com.netfusion.app.data.Store
import com.netfusion.app.radar.currentNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.Inet4Address
import java.net.InetAddress

private const val TOKEN = "cf_cdn_token"

/**
 * Puts the user's own server behind the user's own Cloudflare domain, step by step and without typing a setting:
 * token -> domain (asked only when there is a choice) -> server -> one button -> radar.
 */
@Composable
fun CdnScreen(store: Store, secrets: SecretStore, onChanged: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en

    var token by remember { mutableStateOf(secrets.get(TOKEN)) }
    var tokenInput by remember { mutableStateOf("") }
    var cfg by remember { mutableStateOf(store.cdn()) }
    var advice by remember { mutableStateOf<List<ZoneAdvice>?>(null) }
    var chosenZone by remember { mutableStateOf<String?>(null) }
    var chosenServer by remember { mutableStateOf<String?>(null) }
    var pings by remember { mutableStateOf<Map<String, Long?>>(emptyMap()) }
    var busy by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var consent by remember { mutableStateOf<NeedsSslChange?>(null) }
    var scanning by remember { mutableStateOf(false) }
    var bulkBusy by remember { mutableStateOf(false) }
    var bulkLines by remember { mutableStateOf(listOf<String>()) }
    var scanText by remember { mutableStateOf("") }
    var scan by remember { mutableStateOf<CdnScan?>(null) }
    var directWorks by remember { mutableStateOf<Boolean?>(null) }
    var version by remember { mutableStateOf(0) }

    fun reasonText(r: Pair<Reason, String>) = when (r.first) {
        Reason.NO_SITES -> t("no other site is proxied on it, so nothing else is affected", "هیچ سایت دیگری روی آن پروکسی نشده، پس چیز دیگری تحت تأثیر قرار نمی‌گیرد")
        Reason.HAS_SITES -> t("it already has ${r.second} proxied records; changing its SSL mode could affect them", "از قبل ${r.second} رکورد پروکسی‌شده دارد؛ تغییر حالت SSL ممکن است روی آن‌ها اثر بگذارد")
        Reason.SSL_FULL -> t("its SSL mode is already Full, so no zone setting has to change", "حالت SSL آن از قبل Full است، پس هیچ تنظیمی از دامنه عوض نمی‌شود")
        Reason.SSL_CHANGE -> t("its SSL mode is \"${r.second}\" and has to become Full (asks your OK first)", "حالت SSL آن «${r.second}» است و باید Full شود (قبلش از شما اجازه می‌گیرد)")
        Reason.NOT_ACTIVE -> t("not active yet (status: ${r.second})", "هنوز فعال نشده (وضعیت: ${r.second})")
        Reason.PAUSED -> t("paused in Cloudflare", "در کلودفلر متوقف شده")
    }

    fun loadZones() {
        val key = token ?: return
        busy = t("Reading your domains…", "در حال خواندن دامنه‌های شما…"); message = null; failed = false
        scope.launch {
            try {
                val list = withContext(Dispatchers.IO) { val api = CloudflareApi(key); CdnSetup.adviseAll(api, api.zones()) }
                advice = list
                val usable = list.filter { it.usable }
                chosenZone = if (usable.isNotEmpty() && (chosenZone == null || usable.none { it.zone.id == chosenZone })) usable.first().zone.id else chosenZone
            } catch (e: Exception) {
                failed = true; message = CloudflareApi.explainCdn(e, fa)
            } finally { busy = "" }
        }
    }

    fun connectToken() {
        val value = tokenInput.trim()
        if (value.isEmpty()) return
        busy = t("Checking the token…", "در حال بررسی توکن…"); message = null; failed = false
        scope.launch {
            try {
                withContext(Dispatchers.IO) { CloudflareApi(value).zones() }
                secrets.put(TOKEN, value); token = value; tokenInput = ""
            } catch (e: Exception) {
                failed = true; message = CloudflareApi.explainCdn(e, fa)
            } finally { busy = "" }
        }
    }

    fun scanNow() {
        val c = cfg ?: return
        if (scanning) return
        scanning = true; scanText = ""; scan = null; directWorks = null; message = null
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCdnScan(context, store, c, { p ->
                    scanText = t("Measuring: step ${p.phase} of 3${if (p.phase == 3) " (real downloads)" else ""}, ${p.done}/${p.total}, ${p.passed} working", "در حال اندازه‌گیری: مرحله ${p.phase} از ۳${if (p.phase == 3) " (دانلود واقعی)" else ""}، ${p.done}/${p.total}، ${p.passed} مسیر سالم")
                })
            }
            if (result == null) {
                failed = true
                message = t("Cannot measure now: there is no network, or the VPN is on. Turn the VPN off and try again.", "الان نمی‌شود اندازه‌گیری کرد: شبکه‌ای نیست یا VPN روشن است. VPN را خاموش کنید و دوباره امتحان کنید.")
            } else {
                scan = result
                if (result.routes.isNotEmpty()) store.activeServer = Cdn.MARKER
                else directWorks = withContext(Dispatchers.IO) {
                    // The server's own address with its self-signed certificate: tells "the server is fine" from "the server has no CDN port".
                    runCatching { CdnProbe.probe(c.host, c.uuid, c.ip, Cdn.PORTS.first(), currentNetwork(context)?.network, trustAny = true).route != null }.getOrDefault(false)
                }
            }
            scanning = false; version++; onChanged()
        }
    }

    fun setup(allowSsl: Boolean) {
        val zone = advice?.firstOrNull { it.zone.id == chosenZone && it.usable }?.zone ?: return
        val server = store.servers().firstOrNull { it.raw == chosenServer } ?: return
        val key = token ?: return
        busy = t("Setting up Cloudflare…", "در حال تنظیم کلودفلر…"); message = null; failed = false
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    val all = InetAddress.getAllByName(server.host)
                    val ip = (all.firstOrNull { it is Inet4Address } ?: all.first()).hostAddress!!
                    CdnSetup.apply(CloudflareApi(key), zone, ip, server.uuid, allowSsl)
                }
                store.setCdn(result); cfg = result
                message = t("Done: ${result.host} now points at your server through Cloudflare. Measuring the best routes now.", "انجام شد: ${result.host} حالا از طریق کلودفلر به سرور شما اشاره می‌کند. بهترین مسیرها در حال اندازه‌گیری است.")
                onChanged(); scanNow()
            } catch (e: NeedsSslChange) {
                consent = e
            } catch (e: Exception) {
                failed = true; message = CloudflareApi.explainCdn(e, fa)
            } finally { busy = "" }
        }
    }

    fun remove() {
        val c = cfg
        val key = token
        scope.launch {
            if (c != null && key != null && c.recordId.isNotEmpty()) runCatching { withContext(Dispatchers.IO) { CloudflareApi(key).deleteRecord(c.zoneId, c.recordId) } }
            store.setCdn(null)
            if (store.activeServer == Cdn.MARKER) store.activeServer = store.servers().firstOrNull()?.raw.orEmpty()
            cfg = null; scan = null; version++; onChanged()
        }
    }

    LaunchedEffect(token) { if (token != null && cfg == null) loadZones() }
    LaunchedEffect(Unit) {
        val servers = store.servers()
        pings = withContext(Dispatchers.IO) { servers.associate { it.raw to tcpMs(it.host, it.port) } }
        if (chosenServer == null) chosenServer = servers.minByOrNull { pings[it.raw] ?: Long.MAX_VALUE }?.raw
    }

    consent?.let { c ->
        val chosen = advice?.firstOrNull { it.zone.id == chosenZone }
        AlertDialog(
            onDismissRequest = { consent = null },
            title = { Text(t("Change the SSL mode?", "حالت SSL عوض شود؟")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("The SSL mode of ${chosen?.zone?.name ?: "this domain"} is \"${c.current}\". The server's CDN port needs \"Full\".",
                        "حالت SSL دامنه‌ی ${chosen?.zone?.name ?: "این دامنه"} «${c.current}» است. پورت CDN سرور حالت «Full» لازم دارد."))
                    if (c.current == "strict") Text(t("Strict to Full means Cloudflare stops verifying the origin certificate for every name on this domain.",
                        "از Strict به Full رفتن یعنی کلودفلر گواهی مبدأ را برای همه‌ی نام‌های این دامنه دیگر تأیید نمی‌کند."))
                    Text(t("Best choice: ${if ((chosen?.proxiedRecords ?: 0) == 0) "change it, because this domain has no other proxied site." else "use another domain if you have one, because this domain already has ${chosen?.proxiedRecords} proxied records that the change could affect."}",
                        "بهترین انتخاب: ${if ((chosen?.proxiedRecords ?: 0) == 0) "تغییر بدهید، چون این دامنه سایت پروکسی‌شده‌ی دیگری ندارد." else "اگر دامنه‌ی دیگری دارید از آن استفاده کنید، چون این دامنه از قبل ${chosen?.proxiedRecords} رکورد پروکسی‌شده دارد که تغییر می‌تواند روی آن‌ها اثر بگذارد."}"))
                }
            },
            confirmButton = { TextButton(onClick = { consent = null; setup(true) }) { Text(t("Change to Full", "تغییر به Full")) } },
            dismissButton = { TextButton(onClick = { consent = null }) { Text(t("Cancel", "لغو")) } }
        )
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandMark(); Title(tr("Cloudflare CDN", "CDN کلودفلر"))
        }
        Note(tr(
            "Puts your server behind your own Cloudflare domain and finds the cleanest Cloudflare addresses for your operator, by itself. It needs a domain you own, added to Cloudflare, and a server set up with this app.",
            "سرور شما را پشت دامنه‌ی خودتان در کلودفلر می‌گذارد و تمیزترین آی‌پی‌های کلودفلر را برای اپراتور شما خودش پیدا می‌کند. به یک دامنه‌ی متعلق به خودتان که در کلودفلر اضافه شده و یک سرور که با این برنامه راه‌اندازی شده نیاز دارد."
        ))
        if (busy.isNotEmpty()) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp); Note(busy)
        }
        message?.let { Text(it, color = if (failed) Red else Green) }

        key(version) {
            val c = cfg
            if (c == null) {
                // 1. token
                Card(highlight = token == null) {
                    Title(tr("1. Access to your Cloudflare", "۱. دسترسی به کلودفلر شما"))
                    if (token == null) {
                        Note(tr(
                            "Tap the button, then on the Cloudflare page tap \"Continue to summary\" and \"Create Token\". Copy the token it shows and paste it here. The three permissions it needs are already ticked: Zone Read, DNS Edit, Zone Settings Edit. The token stays on this phone, encrypted, and is only sent to Cloudflare.",
                            "دکمه را بزنید، در صفحه‌ی کلودفلر «Continue to summary» و بعد «Create Token» را بزنید. توکنی که نشان می‌دهد را کپی کنید و اینجا بچسبانید. سه دسترسی لازم از قبل تیک خورده: Zone Read، DNS Edit، Zone Settings Edit. توکن رمزشده روی همین گوشی می‌ماند و فقط به کلودفلر فرستاده می‌شود."
                        ))
                        SecondaryButton(tr("Open Cloudflare to create the token", "باز کردن کلودفلر برای ساخت توکن"), onClick = {
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(Cdn.tokenUrl())).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        })
                        OutlinedTextField(tokenInput, { tokenInput = it }, label = { Text(tr("Paste the token", "توکن را بچسبانید")) }, singleLine = true,
                            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.fillMaxWidth())
                        PrimaryButton(tr("Connect", "اتصال"), enabled = busy.isEmpty() && tokenInput.isNotBlank(), onClick = { connectToken() })
                    } else {
                        Note(tr("Connected to your Cloudflare account.", "به حساب کلودفلر شما وصل است."))
                        TextButton(onClick = { secrets.remove(TOKEN); token = null; advice = null }) { Text(tr("Forget the token", "فراموش کردن توکن"), color = Red) }
                    }
                }

                // 2. domain
                val list = advice
                if (token != null && list != null) Card {
                    Title(tr("2. Domain", "۲. دامنه"))
                    if (list.isEmpty()) Note(tr("This Cloudflare account has no domain. Add a domain you own to Cloudflare first (Websites → Add a domain), then come back.",
                        "این حساب کلودفلر دامنه‌ای ندارد. اول یک دامنه‌ی متعلق به خودتان را به کلودفلر اضافه کنید (Websites ← Add a domain) و بعد برگردید."))
                    val usable = list.filter { it.usable }
                    if (usable.size == 1) Note(tr("Using ${usable.first().zone.name}: it is the only usable domain.", "از ${usable.first().zone.name} استفاده می‌شود: تنها دامنه‌ی قابل استفاده است."))
                    if (usable.size > 1) Note(tr("You have several domains. Pick one:", "چند دامنه دارید. یکی را انتخاب کنید:"))
                    list.forEach { a ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = chosenZone == a.zone.id, enabled = a.usable, onClick = { chosenZone = a.zone.id })
                            Column {
                                Text(a.zone.name, color = if (a.usable) White else Muted, fontSize = 14.sp)
                                if (!a.usable) {
                                    Note(tr("Not active yet (status: ${a.zone.status}). At the company where you bought the domain, set its name servers to:", "هنوز فعال نیست (وضعیت: ${a.zone.status}). در شرکتی که دامنه را از آن خریده‌اید nameserverها را این‌ها بگذارید:"))
                                    a.zone.nameServers.forEach { Text(it, color = Amber, fontSize = 13.sp) }
                                }
                            }
                        }
                    }
                    if (list.any { !it.usable }) SecondaryButton(tr("Check again", "بررسی دوباره"), enabled = busy.isEmpty(), onClick = { loadZones() })
                    val best = usable.firstOrNull()
                    if (usable.size > 1 && best != null) {
                        Title(tr("Best choice: ${best.zone.name}", "بهترین انتخاب: ${best.zone.name}"))
                        Note(tr("Because:", "به این دلیل:"))
                        best.reasons.forEach { Note("• " + reasonText(it)) }
                    }
                }

                // 3. server
                val servers = store.servers()
                if (token != null && list != null && list.any { it.usable }) Card {
                    Title(tr("3. Server", "۳. سرور"))
                    if (servers.isEmpty()) Note(tr("Add your server first (Servers tab → Set up your server automatically).", "اول سرورتان را اضافه کنید (تب سرورها ← راه‌اندازی خودکار سرور)."))
                    if (servers.size == 1) Note(tr("Using ${servers.first().label}: it is your only server.", "از ${servers.first().label} استفاده می‌شود: تنها سرور شماست."))
                    if (servers.size > 1) Note(tr("You have several servers. Pick one:", "چند سرور دارید. یکی را انتخاب کنید:"))
                    servers.forEach { s ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = chosenServer == s.raw, onClick = { chosenServer = s.raw })
                            Column { Text(s.label, color = White, fontSize = 14.sp); Note("${s.host}  ·  " + (pings[s.raw]?.let { "$it ms" } ?: "…")) }
                        }
                    }
                    val fastest = servers.filter { pings[it.raw] != null }.minByOrNull { pings[it.raw]!! }
                    if (servers.size > 1 && fastest != null) {
                        Title(tr("Best choice: ${fastest.label}", "بهترین انتخاب: ${fastest.label}"))
                        Note(tr("Because it answers fastest from your phone right now (${pings[fastest.raw]} ms), and the CDN adds a hop on top of the server's own distance.",
                            "چون همین الان سریع‌ترین پاسخ را به گوشی شما می‌دهد (${pings[fastest.raw]} میلی‌ثانیه) و CDN یک گام روی فاصله‌ی خود سرور اضافه می‌کند."))
                    }
                    Note(tr("The server must have been set up with this app's installer (it adds the CDN ports). If it was set up earlier, the next step tells you to update it once.",
                        "سرور باید با نصب‌کننده‌ی همین برنامه راه‌اندازی شده باشد (پورت‌های CDN را اضافه می‌کند). اگر قبلاً راه‌اندازی شده، مرحله‌ی بعد می‌گوید یک‌بار به‌روزرسانی کنید."))
                    PrimaryButton(tr("Set everything up automatically", "همه‌چیز را خودکار تنظیم کن"),
                        enabled = busy.isEmpty() && chosenZone != null && chosenServer != null, onClick = { setup(false) })
                }
            } else {
                // Already set up: summary, radar, results.
                Card(highlight = true) {
                    Title(tr("Set up", "راه‌اندازی شد"))
                    Note(tr("Address: ${c.host}", "آدرس: ${c.host}"))
                    Note(tr("Domain: ${c.zone}  ·  Server: ${c.ip}", "دامنه: ${c.zone}  ·  سرور: ${c.ip}"))
                    TextButton(onClick = { remove() }) { Text(tr("Remove the DNS record and this setup", "حذف رکورد DNS و این تنظیمات"), color = Red) }
                }
                val here = currentNetwork(context)
                val routes = scan?.routes?.takeIf { it.isNotEmpty() } ?: here?.let { store.cdnRoutes(it.key) }.orEmpty()
                Card {
                    Title(tr("Best routes${here?.let { " for ${it.label}" } ?: ""}", "بهترین مسیرها${here?.let { " برای ${it.label}" } ?: ""}"))
                    Note(tr("Each one was measured on this network with a real request through your server. The app connects to the best one by itself, and tries the next if it fails.",
                        "هر کدام روی همین شبکه با یک درخواست واقعی از طریق سرور شما اندازه‌گیری شده. برنامه خودش به بهترین وصل می‌شود و اگر کار نکرد سراغ بعدی می‌رود."))
                    if (scanning) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp); Note(scanText.ifEmpty { tr("Starting…", "در حال شروع…") })
                    } else PrimaryButton(if (routes.isEmpty()) tr("Scan now", "اسکن کن") else tr("Scan again", "دوباره اسکن کن"), onClick = { scanNow() })
                    if (!scanning && routes.isNotEmpty() && routes.none { it.carriesDownloads } && routes.any { it.kbps == 0L })
                        Text(tr("No route carried a real download on this network: small requests pass, then the flow stalls. VPN traffic through the CDN will not work here; use the direct server (Reality) or try another network.",
                            "هیچ مسیری روی این شبکه دانلود واقعی را نگه نداشت: درخواست‌های کوچک رد می‌شوند و بعد جریان متوقف می‌شود. ترافیک VPN از راه CDN اینجا کار نمی‌کند؛ از سرور مستقیم (Reality) استفاده کن یا شبکهٔ دیگری امتحان کن."), color = Red, fontSize = 12.sp)
                    routes.forEachIndexed { i, r ->
                        Text("${i + 1}.  ${r.ip}:${r.port}  —  " + tr("open ${r.openMs} ms, tunnel ${r.tunnelMs} ms", "باز شدن ${r.openMs} میلی‌ثانیه، تونل ${r.tunnelMs} میلی‌ثانیه") +
                                when { r.carriesDownloads -> tr(", download ${r.kbps} kbit/s", "، دانلود ${r.kbps} کیلوبیت بر ثانیه"); r.kbps == 0L -> tr(", download STALLS", "، دانلود قطع می‌شود"); else -> "" },
                            color = if (i == 0) Green else White, fontSize = 13.sp)
                    }
                    if (routes.isNotEmpty() && !scanning) SecondaryButton(
                        if (bulkBusy) tr("Testing real downloads…", "در حال تست دانلود واقعی…") else tr("Test real download and random names", "تست دانلود واقعی و نام تصادفی"),
                        enabled = !bulkBusy, onClick = {
                            bulkBusy = true; bulkLines = emptyList()
                            scope.launch {
                                val ran = withContext(Dispatchers.IO) { runCdnBulkTest(context, store, c, token) { l -> bulkLines = bulkLines + l } }
                                if (!ran) bulkLines = listOf(t("Cannot test now: no network, no saved routes, or the VPN is on.", "الان نمی‌شود تست کرد: شبکه‌ای نیست، مسیری ذخیره نشده یا VPN روشن است."))
                                bulkBusy = false
                            }
                        })
                    bulkLines.forEach { Text(it, color = if (it.contains("STALLED") || it.contains("NO DATA")) Red else if (it.contains("OK:")) Green else White, fontSize = 11.sp) }
                    if (routes.isNotEmpty() && store.activeServer != Cdn.MARKER)
                        SecondaryButton(tr("Use the Cloudflare CDN", "استفاده از CDN کلودفلر"), onClick = { store.activeServer = Cdn.MARKER; version++; onChanged() })
                    if (routes.isNotEmpty() && store.activeServer == Cdn.MARKER) Note(tr("The Cloudflare CDN is the active connection. Open Home and connect.", "CDN کلودفلر اتصال فعال است. به «خانه» بروید و وصل شوید."))
                }

                val s = scan
                if (s != null && s.routes.isEmpty()) {
                    val d = s.diagnosis
                    Card {
                        Title(tr("No route worked", "هیچ مسیری کار نکرد"))
                        Text(when (d) {
                            CdnDiagnosis.ORIGIN_DOWN -> if (directWorks == true)
                                t("Cloudflare cannot reach your server on the CDN ports, although your server answers from here. Open TCP ports 8443, 2053, 2083, 2087 and 2096 in your hosting company's firewall panel.",
                                    "کلودفلر روی پورت‌های CDN به سرور شما نمی‌رسد، با اینکه سرور از اینجا جواب می‌دهد. پورت‌های TCP ۸۴۴۳، ۲۰۵۳، ۲۰۸۳، ۲۰۸۷ و ۲۰۹۶ را در پنل فایروال شرکت هاستینگ باز کنید.")
                            else t("Your server does not answer on the CDN ports. Update the server once (below), and open those ports in the hosting firewall if there is one.",
                                "سرور شما روی پورت‌های CDN جواب نمی‌دهد. سرور را یک‌بار به‌روزرسانی کنید (پایین) و اگر فایروال هاستینگ دارید آن پورت‌ها را باز کنید.")
                            CdnDiagnosis.SSL_MODE -> t("Cloudflare could not make a secure connection to your server. The domain's SSL mode must be Full: tap \"Remove\" above and set up again, and accept the change to Full.",
                                "کلودفلر نتوانست با سرور شما ارتباط امن بگیرد. حالت SSL دامنه باید Full باشد: «حذف» را بالا بزنید و دوباره راه‌اندازی کنید و تغییر به Full را بپذیرید.")
                            CdnDiagnosis.DNS_OR_PENDING -> t("Cloudflare does not serve this name yet. Check that the domain is active (name servers changed) and wait a few minutes.",
                                "کلودفلر هنوز این نام را سرویس نمی‌دهد. مطمئن شوید دامنه فعال است (nameserverها عوض شده) و چند دقیقه صبر کنید.")
                            CdnDiagnosis.PATH -> t("The server answered but does not know the CDN path. Update the server once (below).", "سرور جواب داد ولی مسیر CDN را نمی‌شناسد. سرور را یک‌بار به‌روزرسانی کنید (پایین).")
                            CdnDiagnosis.NO_CLOUDFLARE -> t("This network could not reach any Cloudflare address on these ports. Check the internet connection and try again, or try another network.",
                                "این شبکه روی این پورت‌ها به هیچ آی‌پی کلودفلر نرسید. اتصال اینترنت را بررسی کنید و دوباره امتحان کنید یا شبکه‌ی دیگری را امتحان کنید.")
                            else -> t("Cloudflare answered with an error that is not one of the known ones. Try again in a few minutes.", "کلودفلر با خطایی جواب داد که جزو خطاهای شناخته‌شده نیست. چند دقیقه بعد دوباره امتحان کنید.")
                        }, color = Amber, fontSize = 13.sp)
                    }
                    if (d == CdnDiagnosis.ORIGIN_DOWN || d == CdnDiagnosis.PATH || directWorks == false)
                        SshSetupCard(store, onAdded = { version++; onChanged() }, activate = false)
                    Title(tr("Real TLS certificate on the server", "گواهی TLS واقعی روی سرور"))
                    Note(tr("Gets a Let's Encrypt certificate for ${c.host} on your server (it works while the Cloudflare proxy is on) and renews it by itself. Run the server setup below again; if it fails the old certificate stays.",
                        "برای ${c.host} روی سرورت یک گواهی واقعی Let's Encrypt می‌گیرد (با روشن بودن پروکسی کلودفلر هم کار می‌کند) و خودش تمدید می‌کند. نصب سرور را پایین دوباره اجرا کن؛ اگر نشد گواهی قبلی می‌ماند."))
                    if (!(d == CdnDiagnosis.ORIGIN_DOWN || d == CdnDiagnosis.PATH || directWorks == false))
                        SshSetupCard(store, onAdded = { version++; onChanged() }, activate = false)
                }
            }
        }
    }
}
