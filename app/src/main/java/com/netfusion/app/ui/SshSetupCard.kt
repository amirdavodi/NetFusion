package com.netfusion.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.netfusion.app.data.Store
import com.netfusion.app.servers.SshProblem
import com.netfusion.app.servers.SshResult
import com.netfusion.app.servers.SshTarget
import com.netfusion.app.servers.isValidSshHost
import com.netfusion.app.servers.isValidSshUser
import com.netfusion.app.servers.parseVless
import com.netfusion.app.servers.runSshInstall
import com.netfusion.app.servers.splitUserHost
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Sets up the user's own server from inside the app: IP, user name and password in, a working server out.
 * The password lives only in this screen's memory for the length of one login.
 */
@Composable
fun SshSetupCard(store: Store, onAdded: () -> Unit, activate: Boolean = true) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en

    var host by remember { mutableStateOf("") }
    var user by remember { mutableStateOf("root") }
    var password by remember { mutableStateOf("") }
    var sshPort by remember { mutableStateOf("22") }
    var vpnPort by remember { mutableStateOf("443") }
    var advanced by remember { mutableStateOf(false) }
    var running by remember { mutableStateOf(false) }
    var log by remember { mutableStateOf(listOf<String>()) }
    var tail by remember { mutableStateOf(listOf<String>()) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var trust by remember { mutableStateOf<String?>(null) }
    var changed by remember { mutableStateOf<SshResult.KeyChanged?>(null) }
    var pending by remember { mutableStateOf("") } // "host:port" of the server being set up

    fun describe(r: SshResult.Failed): String = when (r.problem) {
        SshProblem.UNREACHABLE -> t("Cannot reach the server over SSH. Check the IP address and the SSH port, and that the server is on.",
            "اتصال SSH به سرور برقرار نشد. آی‌پی و پورت SSH را بررسی کنید و مطمئن شوید سرور روشن است.")
        SshProblem.AUTH -> t("The server refused this user name or password. Some servers only accept SSH keys, not passwords.",
            "سرور این نام کاربری یا رمز را قبول نکرد. بعضی سرورها فقط کلید SSH می‌پذیرند و ورود با رمز را بسته‌اند.")
        SshProblem.SCRIPT -> t("The install stopped (${r.detail}). The last lines it printed are below.",
            "نصب نیمه‌کاره ماند (${r.detail}). آخرین خط‌هایی که چاپ کرد در زیر است.")
        SshProblem.NO_LINK -> t("The install finished but gave no link. The last lines are below.",
            "نصب تمام شد ولی لینکی نداد. آخرین خط‌ها در زیر است.")
        SshProblem.OTHER -> t("SSH error: ${r.detail}", "خطای SSH: ${r.detail}")
    }

    fun start() {
        val (u, h) = splitUserHost(host, user.trim().ifEmpty { "root" })
        val sp = sshPort.trim().toIntOrNull()
        val vp = vpnPort.trim().toIntOrNull()
        val problem = when {
            !isValidSshHost(h) -> t("Enter the server's IP address.", "آی‌پی سرور را وارد کنید.")
            !isValidSshUser(u) -> t("The user name is not valid.", "نام کاربری معتبر نیست.")
            password.isEmpty() -> t("Enter the password.", "رمز را وارد کنید.")
            sp == null || sp !in 1..65535 -> t("The SSH port must be a number from 1 to 65535.", "پورت SSH باید عددی بین ۱ تا ۶۵۵۳۵ باشد.")
            vp == null || vp !in 1..65535 -> t("The VPN port must be a number from 1 to 65535.", "پورت VPN باید عددی بین ۱ تا ۶۵۵۳۵ باشد.")
            else -> null
        }
        if (problem != null) { failed = true; message = problem; return }
        running = true; failed = false; message = null; tail = emptyList(); log = emptyList()
        pending = "$h:$sp"
        val target = SshTarget(h, sp!!, u, password, vp!!, store.cdn()?.host)
        scope.launch {
            val script = withContext(Dispatchers.IO) { context.assets.open("install.sh").bufferedReader().readText() }
            val r = runSshInstall(target, script, store.pinnedHostKey(pending)) { line -> log = (log + line).takeLast(6) }
            running = false
            when (r) {
                is SshResult.Done -> {
                    val s = parseVless(r.link)
                    store.addServers(listOf(s))
                    if (activate) store.activeServer = s.raw
                    password = ""; failed = false
                    message = t("Done. The server is installed and added. Open Home and connect.",
                        "انجام شد. سرور نصب و اضافه شد. به «خانه» بروید و وصل شوید.")
                    onAdded()
                }
                is SshResult.NeedsTrust -> trust = r.fingerprint
                is SshResult.KeyChanged -> changed = r
                is SshResult.Failed -> { failed = true; tail = r.tail; message = describe(r) }
            }
        }
    }

    trust?.let { fp ->
        AlertDialog(
            onDismissRequest = { trust = null },
            title = { Text(t("Is this your server?", "این سرور شماست؟")) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(t("This is the first time you connect to this server. Its key fingerprint:", "این اولین اتصال به این سرور است. اثر انگشت کلید آن:"))
                    Text(fp, fontFamily = FontFamily.Monospace, fontSize = 12.sp)
                    Text(t("If your hosting panel shows the SSH fingerprint, compare it. Your password is sent only after you accept, and the app warns you if this key ever changes.",
                        "اگر پنل هاستینگ اثر انگشت SSH را نشان می‌دهد با این مقایسه کنید. رمز فقط بعد از تأیید شما فرستاده می‌شود و اگر این کلید بعداً تغییر کند برنامه هشدار می‌دهد."))
                }
            },
            confirmButton = { TextButton(onClick = { store.pinHostKey(pending, fp); trust = null; start() }) { Text(t("Yes, continue", "بله، ادامه")) } },
            dismissButton = { TextButton(onClick = { trust = null }) { Text(t("Cancel", "لغو")) } }
        )
    }
    changed?.let { c ->
        AlertDialog(
            onDismissRequest = { changed = null },
            title = { Text(t("The server's key changed", "کلید سرور تغییر کرده")) },
            text = {
                Text(t("This server showed a different key than the one you confirmed before. That happens after you reinstall the server. It can also mean someone is intercepting the connection. Nothing was sent. Accept the new key only if you reinstalled the server.",
                    "این سرور کلیدی غیر از آنچه قبلاً تأیید کرده‌اید نشان داد. بعد از نصب دوباره‌ی سرور این طبیعی است، ولی می‌تواند به معنی شنود اتصال هم باشد. چیزی فرستاده نشد. فقط اگر سرور را دوباره نصب کرده‌اید کلید جدید را بپذیرید."))
            },
            confirmButton = { TextButton(onClick = { store.pinHostKey(pending, c.now); changed = null; start() }) { Text(t("I reinstalled it, accept", "دوباره نصب کرده‌ام، بپذیر")) } },
            dismissButton = { TextButton(onClick = { changed = null }) { Text(t("Cancel", "لغو")) } }
        )
    }

    Card(highlight = true) {
        Title(tr("Set up your server automatically", "راه‌اندازی خودکار سرور"))
        Note(tr(
            "Enter the IP address and the SSH login of a server you rent (Ubuntu or Debian). The app logs in, installs Xray with Reality and adds the server to this list. The password is used for this one login only and is never saved.",
            "آی‌پی و ورود SSH سروری را که اجاره کرده‌اید (اوبونتو یا دبیان) وارد کنید. برنامه خودش وارد می‌شود، Xray را با Reality نصب می‌کند و سرور را به همین فهرست اضافه می‌کند. رمز فقط برای همین یک ورود استفاده می‌شود و ذخیره نمی‌شود."
        ))
        OutlinedTextField(host, { host = it }, label = { Text(tr("Server IP address", "آی‌پی سرور")) }, singleLine = true, enabled = !running,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri), modifier = Modifier.fillMaxWidth())
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(user, { user = it }, label = { Text(tr("User", "نام کاربری")) }, singleLine = true, enabled = !running,
                modifier = Modifier.weight(1f))
            OutlinedTextField(password, { password = it }, label = { Text(tr("Password", "رمز")) }, singleLine = true, enabled = !running,
                visualTransformation = PasswordVisualTransformation(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password), modifier = Modifier.weight(1f))
        }
        TextButton(onClick = { advanced = !advanced }) { Text(if (advanced) tr("Hide advanced", "پنهان کردن پیشرفته") else tr("Advanced (ports)", "پیشرفته (پورت‌ها)")) }
        if (advanced) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(sshPort, { sshPort = it }, label = { Text(tr("SSH port", "پورت SSH")) }, singleLine = true, enabled = !running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
            OutlinedTextField(vpnPort, { vpnPort = it }, label = { Text(tr("VPN port", "پورت VPN")) }, singleLine = true, enabled = !running,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), modifier = Modifier.weight(1f))
        }
        PrimaryButton(tr("Install and add", "نصب و افزودن"), enabled = !running && host.isNotBlank() && password.isNotEmpty(), onClick = { start() })
        if (running) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                CircularProgressIndicator(Modifier.size(18.dp), color = Green, strokeWidth = 2.dp)
                Note(tr("Working. This can take a few minutes.", "در حال انجام. ممکن است چند دقیقه طول بکشد."))
            }
            log.forEach { Text(it, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace, maxLines = 1) }
        }
        message?.let { Text(it, color = if (failed) Red else Green) }
        if (failed) tail.forEach { Text(it, color = Muted, fontSize = 11.sp, fontFamily = FontFamily.Monospace) }
    }
}
