package com.netfusion.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.tunnel.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
private fun Field(
    value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false,
    action: (@Composable () -> Unit)? = null, multiline: Boolean = false
) {
    var visible by remember { mutableStateOf(false) }
    val trailing: (@Composable () -> Unit)? = if (secret) {
        {
            IconButton(onClick = { visible = !visible }) {
                Icon(
                    if (visible) Icons.Default.VisibilityOff else Icons.Default.Visibility,
                    contentDescription = tr("Show password", "نمایش رمز"), tint = Muted
                )
            }
        }
    } else action
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = !multiline,
        visualTransformation = if (secret && !visible) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii),
        trailingIcon = trailing, shape = RoundedCornerShape(14.dp),
        colors = OutlinedTextFieldDefaults.colors(
            focusedBorderColor = Green, focusedLabelColor = Green, cursorColor = Green,
            unfocusedBorderColor = Outline, unfocusedLabelColor = Muted,
            focusedContainerColor = Raised.copy(alpha = .4f), unfocusedContainerColor = Raised.copy(alpha = .4f)
        ),
        modifier = Modifier.fillMaxWidth()
    )
}

@Composable
private fun Banner(text: String, color: Color = Amber) {
    Surface(color = color.copy(alpha = .12f), shape = RoundedCornerShape(14.dp), border = BorderStroke(1.dp, color.copy(alpha = .4f))) {
        Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(Icons.Default.Warning, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            Text(text, color = White, fontSize = 13.sp, lineHeight = 18.sp)
        }
    }
}

@Composable
private fun Feature(text: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Icon(Icons.Default.CheckCircle, contentDescription = null, tint = Green, modifier = Modifier.size(18.dp))
        Text(text, color = White, fontSize = 13.sp)
    }
}

private fun JSONObject.number(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).takeIf { !it.isNaN() } else null

private fun JSONObject.list(key: String) = optJSONArray(key)?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()

@Composable
private fun status(u: JSONObject): String {
    val expires = u.optLong("expires")
    return when {
        u.optString("role") == "admin" -> tr("Administrator", "مدیر")
        u.optBoolean("disabled") -> tr("Disabled", "مسدود")
        u.optBoolean("active") -> tr("Active until ", "فعال تا ") + SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(expires * 1000))
        expires > 0 -> tr("Expired or out of data", "منقضی یا بدون حجم")
        else -> tr("No subscription", "بدون اشتراک")
    }
}

private fun tone(u: JSONObject): Color = when {
    u.optString("role") == "admin" -> Blue
    u.optBoolean("disabled") -> Red
    u.optBoolean("active") -> Green
    u.optLong("expires") > 0 -> Amber
    else -> Muted
}

@Composable
fun AccountScreen(close: () -> Unit) {
    BackHandler(onBack = close)
    val context = LocalContext.current
    val persian = LocalPersian.current
    val account = remember { Account(context) }
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf(account.code) }
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var me by remember { mutableStateOf<JSONObject?>(null) }
    var shop by remember { mutableStateOf<JSONObject?>(null) }
    var overview by remember { mutableStateOf<JSONObject?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf<JSONObject?>(null) }
    var showLogs by remember { mutableStateOf(false) }
    var logs by remember { mutableStateOf("") }

    fun savedIp(server: ServerCode): String? = server.relayHost?.let { host ->
        com.netfusion.app.tunnel.Routes.defaultType(context)?.let { com.netfusion.app.data.Store(context).relayIp(host, it) }
    }

    fun request(action: suspend (Api) -> Unit) {
        val server = ServerCode.parse(code) ?: run { message = if (persian) "کد سرور معتبر نیست. باید به شکل host:port#fingerprint باشد." else "That server code is not valid. It looks like host:port#fingerprint."; return }
        account.code = code.trim()
        busy = true
        message = null
        scope.launch {
            try {
                action(Api(server, account.token, null, savedIp(server), context))
                val api = Api(server, account.token, null, savedIp(server), context)
                shop = api.call("/api/plans")
                if (account.token.isNotEmpty()) {
                    me = api.call("/api/me")
                    overview = if (me?.optString("role") == "admin") api.call("/api/admin/overview") else null
                }
            } catch (e: ApiError) {
                if (e.status == 401 && me != null) { account.token = ""; me = null; overview = null }
                message = e.message
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                message = e.message ?: "connection failed"
            } finally {
                busy = false
            }
        }
    }

    fun sign(path: String) = request { api ->
        val reply = api.call(path, JSONObject().put("username", name).put("password", password))
        account.token = reply.getString("token")
        password = ""
    }

    LaunchedEffect(Unit) { if (account.server != null) request { } }

    // Live server monitor: refreshed every 4 seconds while an administrator has this screen open.
    val isAdmin = me?.optString("role") == "admin"
    LaunchedEffect(isAdmin, showLogs) {
        val server = ServerCode.parse(code)
        if (!isAdmin || server == null) return@LaunchedEffect
        while (true) {
            try {
                val api = Api(server, account.token, null, savedIp(server), context)
                status = api.call("/api/admin/status")
                overview = api.call("/api/admin/overview")
                if (showLogs) logs = api.call("/api/admin/logs").optString("text")
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                // keep the last values; the next round tries again
            }
            kotlinx.coroutines.delay(4000)
        }
    }

    val clipboard = LocalClipboardManager.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = close) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(tr("Back", "بازگشت"))
        }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth(), color = Green, trackColor = Line)
        message?.let { Banner(it) }

        val user = me
        if (user == null) {
            Card(highlight = true) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    BrandMark(44.dp)
                    Column {
                        Text("NETFUSION", color = White, fontSize = 18.sp, fontWeight = FontWeight.Black, letterSpacing = 2.sp)
                        Note(tr("One connection. Multiple paths.", "یک اتصال، چند مسیر."))
                    }
                }
                Spacer(Modifier.height(4.dp))
                Feature(tr("Use Wi-Fi and mobile data together", "استفاده‌ی همزمان از وای‌فای و دیتا"))
                Feature(tr("Stay online when one of them drops", "وصل ماندن وقتی یکی قطع می‌شود"))
                Feature(tr("Encrypted tunnel for the whole phone", "تونل رمزشده برای کل گوشی"))
                Feature(tr("Modes for gaming, downloads and stability", "حالت‌های بازی، دانلود و پایداری"))
                Note(tr(
                    "Results depend on your networks; measure them with the built-in speed test.",
                    "نتیجه به اینترنت شما بستگی دارد؛ با تست سرعت داخلی خودتان بسنجید."
                ))
            }
            Card {
                Title(tr("Sign in", "ورود"))
                Field(code, { code = it }, tr("Server code", "کد سرور"), action = {
                    IconButton(onClick = { clipboard.getText()?.text?.let { code = it.trim() } }) {
                        Icon(Icons.Default.ContentPaste, contentDescription = tr("Paste", "چسباندن"), tint = Muted)
                    }
                })
                Field(name, { name = it }, tr("Username", "نام کاربری"))
                Field(password, { password = it }, tr("Password", "رمز عبور"), secret = true)
                PrimaryButton(tr("Sign in", "ورود"), { sign("/api/login") }, Modifier.fillMaxWidth(), enabled = !busy)
                SecondaryButton(tr("Create account", "ساخت حساب"), { sign("/api/register") }, Modifier.fillMaxWidth(), enabled = !busy)
                Note(tr("Administrators sign in here too; the admin panel opens automatically.", "مدیر هم از همین‌جا وارد می‌شود و پنل مدیریت خودکار باز می‌شود."))
            }
        } else {
            Card(highlight = user.optBoolean("active")) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.size(44.dp).clip(CircleShape).background(tone(user).copy(alpha = .18f)), contentAlignment = Alignment.Center) {
                        Text(user.optString("username").take(1).uppercase(), color = tone(user), fontSize = 18.sp, fontWeight = FontWeight.Bold)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Title(user.optString("username"))
                        Pill(status(user), tone(user))
                    }
                }
                Info(tr("Plan", "پلن"), user.optString("plan").ifEmpty { "—" })
                val quota = user.optLong("quota")
                val used = user.optLong("used")
                if (quota > 0) Gauge(tr("Data used", "مصرف"), bytes(used) + " / " + bytes(quota), used.toFloat() / quota)
                else Info(tr("Data used", "مصرف"), bytes(used))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PrimaryButton(tr("Refresh", "به‌روزرسانی"), { request { } })
                    SecondaryButton(tr("Sign out", "خروج"), {
                        BondService.stop(context)
                        account.token = ""; me = null; overview = null
                    })
                }
            }
        }

        if (user?.optString("role") != "admin") shop?.let { s ->
            Section(tr("Plans", "پلن‌ها"))
            s.list("plans").forEach { p ->
                Card {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Title(p.optString("name"))
                        Text(p.optString("price").ifEmpty { tr("Ask the seller", "از فروشنده بپرسید") }, color = Green, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Stat(tr("Duration", "مدت"), "${p.optInt("days")} " + tr("days", "روز"), Modifier.weight(1f))
                        Stat(tr("Data", "حجم"), if (p.optInt("quotaGB") == 0) tr("Unlimited", "نامحدود") else "${p.optInt("quotaGB")} GB", Modifier.weight(1f))
                    }
                }
            }
            val payment = s.optString("payment")
            if (payment.isNotEmpty()) Card { Title(tr("How to subscribe", "روش خرید")); Text(payment, color = White, fontSize = 13.sp, lineHeight = 20.sp) }
        }

        overview?.let {
            AdminPanel(it, shop, status, showLogs, logs, { showLogs = !showLogs }, ::request)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun AdminPanel(
    data: JSONObject, shop: JSONObject?, status: JSONObject?, showLogs: Boolean, logs: String,
    toggleLogs: () -> Unit, request: (suspend (Api) -> Unit) -> Unit
) {
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var days by remember { mutableStateOf("30") }
    var quota by remember { mutableStateOf("") }
    var inMb by remember { mutableStateOf(false) }
    var plan by remember { mutableStateOf("pro") }
    var price by remember { mutableStateOf("") }
    var payment by remember { mutableStateOf(shop?.optString("payment").orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var tab by rememberSaveable { mutableIntStateOf(0) }

    fun change(extra: JSONObject.() -> Unit) = request { api ->
        api.call("/api/admin/user", JSONObject().put("username", name).apply(extra))
    }

    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(top = 8.dp)) {
        Icon(Icons.Default.AdminPanelSettings, contentDescription = null, tint = Green)
        Text(tr("Admin panel", "پنل مدیریت"), color = White, fontSize = 18.sp, fontWeight = FontWeight.Bold)
    }
    val users = data.list("users")
    val sessions = data.list("sessions")
    TabRow(selectedTabIndex = tab, containerColor = Color.Transparent, contentColor = Green) {
        listOf(tr("Overview", "نمای کلی"), tr("Users", "کاربران"), tr("Server", "سرور")).forEachIndexed { i, label ->
            Tab(
                selected = tab == i, onClick = { tab = i }, selectedContentColor = Green, unselectedContentColor = Muted,
                text = { Text(label, maxLines = 1, fontWeight = if (tab == i) FontWeight.SemiBold else FontWeight.Normal) }
            )
        }
    }

    when (tab) {
        0 -> {
            status?.let { ServerMonitor(it) } ?: Note(tr("Loading server status…", "در حال دریافت وضعیت سرور…"))
            Card {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Title(tr("Online now", "آنلاین"))
                    Pill(sessions.size.toString(), if (sessions.isEmpty()) Muted else Green)
                }
                if (sessions.isEmpty()) Note(tr("Nobody is connected.", "کسی متصل نیست."))
                sessions.forEachIndexed { index, s ->
                    if (index > 0) HorizontalDivider(color = Line)
                    val paths = s.list("paths")
                    val minutes = (System.currentTimeMillis() / 1000 - s.optLong("since")) / 60
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(s.optString("username"), color = White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        Pill(s.optString("mode"), Blue)
                    }
                    Info(tr("IP / time", "IP / مدت"), "${s.optString("ip")}  ·  ${minutes}m")
                    paths.forEach { p ->
                        Info(
                            tr("Path", "مسیر") + " ${p.optInt("id")}" + if (p.optBoolean("alive")) "" else tr(" (down)", " (قطع)"),
                            "${num(p.optDouble("rtt"), 0)} ms  ↑${bytes(p.optLong("up"))} ↓${bytes(p.optLong("down"))}  ×${num(p.optDouble("weight"), 2)}"
                        )
                    }
                    SecondaryButton(tr("Disconnect", "قطع اتصال"), {
                        request { api -> api.call("/api/admin/kick", JSONObject().put("username", s.optString("username"))) }
                    })
                }
            }
        }
        1 -> {
            Card {
                Title(tr("User and subscription", "کاربر و اشتراک"))
                Field(name, { name = it; confirmDelete = false }, tr("Username", "نام کاربری"))
                Field(password, { password = it }, tr("Password (new user or reset)", "رمز (کاربر جدید یا تغییر)"), secret = true)
                Field(days, { days = it }, tr("Days to add", "روزهای افزوده"))
                Field(quota, { quota = it.filter(Char::isDigit) }, tr("Data (0 = unlimited, empty = plan default)", "حجم (۰ = نامحدود، خالی = حجم پلن)"))
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    listOf(false to "GB", true to "MB").forEach { (mb, label) ->
                        FilterChip(
                            selected = inMb == mb, onClick = { inMb = mb }, label = { Text(label) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Green.copy(alpha = .2f), selectedLabelColor = Green)
                        )
                    }
                    if (inMb) Note(tr("MB: 0 or at least 100", "مگابایت: ۰ یا حداقل ۱۰۰"))
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    shop?.list("plans")?.forEach { p ->
                        FilterChip(
                            selected = plan == p.optString("id"), onClick = { plan = p.optString("id") }, label = { Text(p.optString("name")) },
                            colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Green.copy(alpha = .2f), selectedLabelColor = Green)
                        )
                    }
                }
                PrimaryButton(
                    tr("Activate / renew", "فعال‌سازی / تمدید"),
                    {
                        change {
                            put("password", password).put("plan", plan).put("days", days.toIntOrNull() ?: 0)
                            quota.toIntOrNull()?.let { put(if (inMb) "quotaMB" else "quotaGB", it) }
                        }
                    },
                    Modifier.fillMaxWidth(), enabled = name.isNotBlank()
                )
                SecondaryButton(
                    tr("Set data only (keeps usage and dates)", "فقط حجم را تنظیم کن (مصرف و تاریخ حفظ می‌شود)"),
                    { quota.toIntOrNull()?.let { n -> change { put(if (inMb) "quotaMB" else "quotaGB", n) } } },
                    Modifier.fillMaxWidth(), enabled = name.isNotBlank() && quota.toIntOrNull().let { it != null && (!inMb || it == 0 || it >= 100) }
                )
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    SecondaryButton(tr("Block", "مسدود"), { change { put("disabled", true) } }, enabled = name.isNotBlank())
                    SecondaryButton(tr("Unblock", "رفع"), { change { put("disabled", false) } }, enabled = name.isNotBlank())
                    SecondaryButton(
                        if (confirmDelete) tr("Confirm", "تأیید") else tr("Delete", "حذف"),
                        { if (confirmDelete) change { put("delete", true) }; confirmDelete = !confirmDelete },
                        enabled = name.isNotBlank()
                    )
                }
            }
            Section(tr("Users", "کاربران") + " · ${users.size}")
            Field(query, { query = it }, tr("Search users", "جست‌وجوی کاربر"))
            users.filter { it.optString("username").contains(query.trim(), ignoreCase = true) }.forEach { u ->
                Card(highlight = u.optString("username") == name, onClick = { name = u.optString("username"); confirmDelete = false; 
                    val q = u.optLong("quota")
                    if (q != 0L && q % (1L shl 30) != 0L) { inMb = true; quota = (q shr 20).toString() } else { inMb = false; quota = (q shr 30).toString() }
                }) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (u.optBoolean("online")) Box(Modifier.size(8.dp).clip(CircleShape).background(Green))
                            Text(u.optString("username"), color = White, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                        }
                        Pill(status(u), tone(u))
                    }
                    Info(u.optString("plan").ifEmpty { "—" }, bytes(u.optLong("used")) + " / " + (u.optLong("quota").takeIf { it > 0 }?.let { bytes(it) } ?: "∞"))
                }
            }
            if (users.isNotEmpty()) Note(tr("Tap a user to load it into the form above.", "روی کاربر بزنید تا در فرم بالا قرار بگیرد."))
        }
        else -> {
            Card {
                Title(tr("Price and payment text (selected plan)", "قیمت و متن خرید (پلن انتخابی)"))
                shop?.list("plans")?.let { plans ->
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        plans.forEach { p ->
                            FilterChip(
                                selected = plan == p.optString("id"), onClick = { plan = p.optString("id") }, label = { Text(p.optString("name")) },
                                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = Green.copy(alpha = .2f), selectedLabelColor = Green)
                            )
                        }
                    }
                }
                Field(price, { price = it }, tr("Price", "قیمت"))
                Field(payment, { payment = it }, tr("How to pay", "روش پرداخت"), multiline = true)
                PrimaryButton(tr("Save", "ذخیره"), {
                    request { api ->
                        api.call("/api/admin/shop", JSONObject().put("plan", if (price.isBlank()) "" else plan).put("price", price).put("payment", payment))
                    }
                })
            }
            Card {
                Title(tr("Server control", "کنترل سرور"))
                var confirmRestart by remember { mutableStateOf(false) }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SecondaryButton(if (showLogs) tr("Hide logs", "بستن لاگ") else tr("Show logs", "نمایش لاگ"), toggleLogs)
                    SecondaryButton(if (confirmRestart) tr("Tap again to restart", "دوباره بزن") else tr("Restart server", "ری‌استارت سرور"), {
                        if (confirmRestart) request { api ->
                            runCatching { api.call("/api/admin/restart", JSONObject()) }
                            kotlinx.coroutines.delay(6000) // the service comes back by itself
                        }
                        confirmRestart = !confirmRestart
                    })
                }
                if (showLogs) Surface(color = Bg, shape = RoundedCornerShape(12.dp), border = BorderStroke(1.dp, Line)) {
                    Text(
                        logs.lines().takeLast(80).joinToString("\n").ifEmpty { "…" }, color = Muted, fontSize = 10.sp, lineHeight = 14.sp,
                        fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, modifier = Modifier.fillMaxWidth().padding(10.dp)
                    )
                }
            }
        }
    }
}

private fun duration(seconds: Double?): String {
    if (seconds == null || seconds.isNaN()) return "N/A"
    val s = seconds.toLong()
    return if (s >= 86400) "${s / 86400}d ${s / 3600 % 24}h" else "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

@Composable
private fun ServerMonitor(s: JSONObject) {
    val history = s.optJSONArray("history")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    fun mbps(bytesPerSecond: Double?) = bytesPerSecond?.times(8 / 1e6)
    val cpu = s.number("cpu")
    val memTotal = s.optLong("memTotal")
    val memUsed = memTotal - s.optLong("memFree")
    val diskTotal = s.optLong("diskTotal")
    val diskUsed = diskTotal - s.optLong("diskFree")
    val udp = s.optJSONObject("udp")
    val load = s.optJSONArray("load")

    Card(highlight = true) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.SpaceBetween) {
            Title(tr("Server monitor", "مانیتور سرور") + "  v" + s.optString("version"))
            Pill(tr("Live", "زنده"), Green)
        }
        Gauge("CPU  (${s.optInt("cpus")} core)", if (cpu == null) "N/A" else "${num(cpu, 0)} %", cpu?.let { (it / 100).toFloat() })
        Gauge("RAM", "${bytes(memUsed)} / ${bytes(memTotal)}", if (memTotal > 0) memUsed.toFloat() / memTotal else null)
        Gauge(tr("Disk", "دیسک"), "${bytes(diskUsed)} / ${bytes(diskTotal)}", if (diskTotal > 0) diskUsed.toFloat() / diskTotal else null)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Stat("↓ Mbps", num(mbps(s.number("rxRate")), 2), Modifier.weight(1f), Green)
            Stat("↑ Mbps", num(mbps(s.number("txRate")), 2), Modifier.weight(1f), Blue)
            Stat(tr("Users / online", "کاربر / آنلاین"), "${s.optInt("users")} / ${s.optInt("online")}", Modifier.weight(1f))
        }
        HorizontalDivider(color = Line)
        Info("Load", if (load == null) "N/A" else List(load.length()) { load.optString(it) }.joinToString("  "))
        Info(tr("Server uptime", "روشن بودن سرور"), duration(s.number("uptime")))
        Info(tr("Service uptime", "اجرای سرویس"), duration(s.number("process")))
        Info(tr("Network total", "مجموع شبکه"), "↓${bytes(s.optLong("rxTotal"))}  ↑${bytes(s.optLong("txTotal"))}")
        Info(tr("Tunnel total", "مجموع تونل"), "↓${bytes(s.optLong("tunnelRx"))}  ↑${bytes(s.optLong("tunnelTx"))}")
        if (udp != null) Info(
            "UDP", "rx ${udp.optLong("received")}  unknown ${udp.optLong("unknownSession")}  bad ${udp.optLong("badAuth")}"
        )
    }
    if (history.size >= 2) {
        val end = history.last().optLong("t")
        val window = 3_600_000L.coerceAtMost((end - history.first().optLong("t")).coerceAtLeast(10_000))
        fun series(key: String, scale: Double = 1.0) = history.map { it.optLong("t") to (it.optDouble(key) * scale) as Double? }
        Section(tr("History", "تاریخچه"))
        Card { Title("CPU (%)"); Chart(series("cpu"), window, Amber) }
        Card { Title(tr("Download (Mbps)", "دانلود سرور (Mbps)")); Chart(series("rx", 8 / 1e6), window, Green) }
        Card { Title(tr("Upload (Mbps)", "آپلود سرور (Mbps)")); Chart(series("tx", 8 / 1e6), window, Blue) }
        Card { Title(tr("Online users", "کاربران آنلاین")); Chart(series("users"), window, Green) }
    } else {
        Note(tr("Charts appear after a few seconds.", "نمودارها چند ثانیه‌ی دیگر ظاهر می‌شوند."))
    }
}
