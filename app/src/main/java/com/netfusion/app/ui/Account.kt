package com.netfusion.app.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.tunnel.*
import java.text.SimpleDateFormat
import java.util.*
import kotlinx.coroutines.launch
import org.json.JSONObject

@Composable
private fun Field(value: String, onChange: (String) -> Unit, label: String, secret: Boolean = false) =
    OutlinedTextField(
        value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None,
        keyboardOptions = KeyboardOptions(keyboardType = if (secret) KeyboardType.Password else KeyboardType.Ascii),
        modifier = Modifier.fillMaxWidth()
    )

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

@Composable
fun AccountScreen(close: () -> Unit) {
    BackHandler(onBack = close)
    val context = LocalContext.current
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

    fun request(action: suspend (Api) -> Unit) {
        val server = ServerCode.parse(code) ?: run { message = "server code?"; return }
        account.code = code.trim()
        busy = true
        message = null
        scope.launch {
            try {
                action(Api(server, account.token))
                val api = Api(server, account.token)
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
                val api = Api(server, account.token)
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

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        TextButton(onClick = close) { Text(tr("Back", "بازگشت")) }
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        message?.let { Text(it, color = Amber, fontSize = 13.sp) }

        val user = me
        if (user == null) {
            Card(highlight = true) {
                Title(tr("One connection. Multiple paths.", "یک اتصال، چند مسیر."))
                Note(tr(
                    "• Use Wi-Fi and mobile data together\n• Stay online when one of them drops\n• Encrypted tunnel for the whole phone\n• Modes for gaming, downloads and stability\nResults depend on your networks; measure them with the built-in speed test.",
                    "• استفاده‌ی همزمان از وای‌فای و دیتا\n• وصل ماندن وقتی یکی قطع می‌شود\n• تونل رمزشده برای کل گوشی\n• حالت‌های بازی، دانلود و پایداری\nنتیجه به اینترنت شما بستگی دارد؛ با تست سرعت داخلی خودتان بسنجید."
                ))
            }
            Card {
                Title(tr("Sign in", "ورود"))
                Field(code, { code = it }, tr("Server code", "کد سرور"))
                Field(name, { name = it }, tr("Username", "نام کاربری"))
                Field(password, { password = it }, tr("Password", "رمز عبور"), secret = true)
                Button(onClick = { sign("/api/login") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(tr("Sign in", "ورود")) }
                OutlinedButton(onClick = { sign("/api/register") }, enabled = !busy, modifier = Modifier.fillMaxWidth()) { Text(tr("Create account", "ساخت حساب")) }
                Note(tr("Administrators sign in here too; the admin panel opens automatically.", "مدیر هم از همین‌جا وارد می‌شود و پنل مدیریت خودکار باز می‌شود."))
            }
        } else {
            Card(highlight = user.optBoolean("active")) {
                Title(user.optString("username"))
                Info(tr("Status", "وضعیت"), status(user))
                Info(tr("Plan", "پلن"), user.optString("plan").ifEmpty { "—" })
                val quota = user.optLong("quota")
                Info(tr("Data used", "مصرف"), bytes(user.optLong("used")) + if (quota > 0) " / " + bytes(quota) else "")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(onClick = { request { } }) { Text(tr("Refresh", "به‌روزرسانی")) }
                    OutlinedButton(onClick = {
                        BondService.stop(context)
                        account.token = ""; me = null; overview = null
                    }) { Text(tr("Sign out", "خروج")) }
                }
            }
        }

        if (user?.optString("role") != "admin") shop?.let { s ->
            Title(tr("Plans", "پلن‌ها"))
            s.list("plans").forEach { p ->
                Card {
                    Title(p.optString("name"))
                    Info(tr("Duration", "مدت"), "${p.optInt("days")} " + tr("days", "روز"))
                    Info(tr("Data", "حجم"), if (p.optInt("quotaGB") == 0) tr("Unlimited", "نامحدود") else "${p.optInt("quotaGB")} GB")
                    Info(tr("Price", "قیمت"), p.optString("price").ifEmpty { tr("Ask the seller", "از فروشنده بپرسید") })
                }
            }
            val payment = s.optString("payment")
            if (payment.isNotEmpty()) Card { Title(tr("How to subscribe", "روش خرید")); Text(payment, color = White, fontSize = 13.sp) }
        }

        overview?.let {
            AdminPanel(it, shop, status, showLogs, logs, { showLogs = !showLogs }, ::request)
        }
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
    var plan by remember { mutableStateOf("pro") }
    var price by remember { mutableStateOf("") }
    var payment by remember { mutableStateOf(shop?.optString("payment").orEmpty()) }
    var confirmDelete by remember { mutableStateOf(false) }

    fun change(extra: JSONObject.() -> Unit) = request { api ->
        api.call("/api/admin/user", JSONObject().put("username", name).apply(extra))
    }

    Title(tr("Admin panel", "پنل مدیریت"))
    status?.let { ServerMonitor(it) }
    Card {
        Title(tr("User and subscription", "کاربر و اشتراک"))
        Field(name, { name = it; confirmDelete = false }, tr("Username", "نام کاربری"))
        Field(password, { password = it }, tr("Password (new user or reset)", "رمز (کاربر جدید یا تغییر)"), secret = true)
        Field(days, { days = it }, tr("Days to add", "روزهای افزوده"))
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            shop?.list("plans")?.forEach { p ->
                FilterChip(selected = plan == p.optString("id"), onClick = { plan = p.optString("id") }, label = { Text(p.optString("name")) })
            }
        }
        Button(
            onClick = { change { put("password", password).put("plan", plan).put("days", days.toIntOrNull() ?: 0) } },
            enabled = name.isNotBlank(), modifier = Modifier.fillMaxWidth()
        ) { Text(tr("Activate / renew", "فعال‌سازی / تمدید")) }
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedButton(onClick = { change { put("disabled", true) } }, enabled = name.isNotBlank()) { Text(tr("Block", "مسدود")) }
            OutlinedButton(onClick = { change { put("disabled", false) } }, enabled = name.isNotBlank()) { Text(tr("Unblock", "رفع")) }
            OutlinedButton(
                onClick = { if (confirmDelete) change { put("delete", true) }; confirmDelete = !confirmDelete },
                enabled = name.isNotBlank()
            ) { Text(if (confirmDelete) tr("Confirm", "تأیید") else tr("Delete", "حذف")) }
        }
    }
    Card {
        Title(tr("Price and payment text (selected plan)", "قیمت و متن خرید (پلن انتخابی)"))
        Field(price, { price = it }, tr("Price", "قیمت"))
        OutlinedTextField(value = payment, onValueChange = { payment = it }, label = { Text(tr("How to pay", "روش پرداخت")) }, modifier = Modifier.fillMaxWidth())
        Button(onClick = {
            request { api ->
                api.call("/api/admin/shop", JSONObject().put("plan", if (price.isBlank()) "" else plan).put("price", price).put("payment", payment))
            }
        }) { Text(tr("Save", "ذخیره")) }
    }
    val sessions = data.list("sessions")
    Card {
        Title(tr("Online now", "آنلاین") + ": ${sessions.size}")
        if (sessions.isEmpty()) Note(tr("Nobody is connected.", "کسی متصل نیست."))
        sessions.forEach { s ->
            val paths = s.list("paths")
            val minutes = (System.currentTimeMillis() / 1000 - s.optLong("since")) / 60
            Title(s.optString("username"))
            Info(tr("IP / mode / time", "IP / حالت / مدت"), "${s.optString("ip")}  ${s.optString("mode")}  ${minutes}m")
            paths.forEach { p ->
                Info(
                    tr("Path", "مسیر") + " ${p.optInt("id")}" + if (p.optBoolean("alive")) "" else tr(" (down)", " (قطع)"),
                    "${num(p.optDouble("rtt"), 0)} ms  ↑${bytes(p.optLong("up"))} ↓${bytes(p.optLong("down"))}  ×${num(p.optDouble("weight"), 2)}"
                )
            }
            OutlinedButton(onClick = { request { api -> api.call("/api/admin/kick", JSONObject().put("username", s.optString("username"))) } }) {
                Text(tr("Disconnect", "قطع اتصال"))
            }
        }
    }
    Card {
        Title(tr("Server control", "کنترل سرور"))
        var confirmRestart by remember { mutableStateOf(false) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = toggleLogs) { Text(if (showLogs) tr("Hide logs", "بستن لاگ") else tr("Show logs", "نمایش لاگ")) }
            OutlinedButton(onClick = {
                if (confirmRestart) request { api ->
                    runCatching { api.call("/api/admin/restart", JSONObject()) }
                    kotlinx.coroutines.delay(6000) // the service comes back by itself
                }
                confirmRestart = !confirmRestart
            }) { Text(if (confirmRestart) tr("Tap again to restart", "دوباره بزن") else tr("Restart server", "ری‌استارت سرور")) }
        }
        if (showLogs) Text(
            logs.ifEmpty { "…" }, color = Muted, fontSize = 10.sp, lineHeight = 14.sp,
            fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace
        )
    }
    val users = data.list("users")
    Title(tr("Users", "کاربران") + ": ${users.size}")
    users.forEach { u ->
        Card {
            TextButton(onClick = { name = u.optString("username"); confirmDelete = false }) { Text(u.optString("username")) }
            Info(
                status(u) + if (u.optBoolean("online")) "  •  " + tr("online", "آنلاین") else "",
                u.optString("plan").ifEmpty { "—" } + "  " + bytes(u.optLong("used"))
            )
        }
    }
}

private fun duration(seconds: Double): String {
    val s = seconds.toLong()
    return if (s >= 86400) "${s / 86400}d ${s / 3600 % 24}h" else "%02d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60)
}

@Composable
private fun ServerMonitor(s: JSONObject) {
    val history = s.optJSONArray("history")?.let { a -> List(a.length()) { a.getJSONObject(it) } }.orEmpty()
    fun mbps(bytesPerSecond: Double) = bytesPerSecond * 8 / 1e6
    val memTotal = s.optLong("memTotal")
    val memUsed = memTotal - s.optLong("memFree")
    val diskTotal = s.optLong("diskTotal")
    val diskUsed = diskTotal - s.optLong("diskFree")
    val udp = s.optJSONObject("udp")
    val window = 3_600_000L

    Card(highlight = true) {
        Title(tr("Server monitor", "مانیتور سرور") + "  v" + s.optString("version"))
        Info("CPU", "${num(s.optDouble("cpu"), 0)} %  (${s.optInt("cpus")} core)")
        Info("RAM", "${bytes(memUsed)} / ${bytes(memTotal)}")
        Info(tr("Disk", "دیسک"), "${bytes(diskUsed)} / ${bytes(diskTotal)}")
        val load = s.optJSONArray("load")
        Info("Load", if (load == null) "N/A" else List(load.length()) { load.optString(it) }.joinToString("  "))
        Info(tr("Server uptime", "روشن بودن سرور"), duration(s.optDouble("uptime")))
        Info(tr("Service uptime", "اجرای سرویس"), duration(s.optDouble("process")))
        Info(tr("Network now", "شبکه‌ی لحظه‌ای"), "↓${num(mbps(s.optDouble("rxRate")), 2)}  ↑${num(mbps(s.optDouble("txRate")), 2)} Mbps")
        Info(tr("Network total", "مجموع شبکه"), "↓${bytes(s.optLong("rxTotal"))}  ↑${bytes(s.optLong("txTotal"))}")
        Info(tr("Tunnel total", "مجموع تونل"), "↓${bytes(s.optLong("tunnelRx"))}  ↑${bytes(s.optLong("tunnelTx"))}")
        Info(tr("Users / online", "کاربران / آنلاین"), "${s.optInt("users")} / ${s.optInt("online")}")
        if (udp != null) Info(
            "UDP", "rx ${udp.optLong("received")}  unknown ${udp.optLong("unknownSession")}  bad ${udp.optLong("badAuth")}"
        )
    }
    if (history.size >= 2) {
        val end = history.last().optLong("t")
        fun series(key: String, scale: Double = 1.0) = history.map { it.optLong("t") to (it.optDouble(key) * scale) as Double? }
        Card { Title("CPU (%)"); Chart(series("cpu"), window.coerceAtMost((end - history.first().optLong("t")).coerceAtLeast(10_000)), Amber) }
        Card { Title(tr("Download (Mbps)", "دانلود سرور (Mbps)")); Chart(series("rx", 8 / 1e6), window.coerceAtMost((end - history.first().optLong("t")).coerceAtLeast(10_000)), Green) }
        Card { Title(tr("Upload (Mbps)", "آپلود سرور (Mbps)")); Chart(series("tx", 8 / 1e6), window.coerceAtMost((end - history.first().optLong("t")).coerceAtLeast(10_000)), Blue) }
        Card { Title(tr("Online users", "کاربران آنلاین")); Chart(series("users"), window.coerceAtMost((end - history.first().optLong("t")).coerceAtLeast(10_000)), Green) }
    } else {
        Note(tr("Charts appear after a few seconds.", "نمودارها چند ثانیه‌ی دیگر ظاهر می‌شوند."))
    }
}
