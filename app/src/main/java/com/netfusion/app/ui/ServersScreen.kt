package com.netfusion.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.data.Store
import com.netfusion.app.servers.LinkException
import com.netfusion.app.servers.fetchSubscription
import com.netfusion.app.servers.parseVless
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.InetSocketAddress
import java.net.Socket

const val INSTALL_COMMAND = "curl -fsSL https://raw.githubusercontent.com/amirdavodi/NetFusion/main/server/install.sh | sudo bash"

/** Time to open a TCP connection to the server, or null when it cannot be reached within 5 s. */
internal fun tcpMs(host: String, port: Int): Long? = try {
    val t0 = System.nanoTime()
    Socket().use { it.connect(InetSocketAddress(host, port), 5000) }
    (System.nanoTime() - t0) / 1_000_000
} catch (e: Exception) { null }

/** Your own servers: add a link or a subscription, pick one, test it. */
@Composable
fun ServersScreen(store: Store, onChanged: () -> Unit, openWorker: () -> Unit, openCdn: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var text by remember { mutableStateOf("") }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var version by remember { mutableStateOf(0) }
    val pings = remember { mutableStateMapOf<String, String>() }
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en

    fun add() {
        val input = text.trim()
        if (input.isEmpty()) return
        busy = true; message = null
        scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    if (input.startsWith("https://", true)) fetchSubscription(input)
                    else com.netfusion.app.servers.Imported(listOf(parseVless(input)), 0)
                }
                val added = store.addServers(imported.links)
                failed = false
                message = t("Added $added new server(s)." + (if (imported.skipped > 0) " Skipped ${imported.skipped} unsupported line(s)." else ""),
                    "$added سرور جدید اضافه شد." + (if (imported.skipped > 0) " ${imported.skipped} خط پشتیبانی‌نشده رد شد." else ""))
                text = ""; version++; onChanged()
            } catch (e: LinkException) {
                failed = true; message = t("Cannot use this: ${e.message}", "قابل استفاده نیست: ${e.message}")
            } catch (e: Exception) {
                failed = true; message = t("Could not load it: ${e.message}", "بارگذاری نشد: ${e.message}")
            } finally { busy = false }
        }
    }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandMark(); Title(tr("Servers", "سرورها"))
        }

        Card(highlight = true) {
            Title(tr("Add a server", "افزودن سرور"))
            Note(tr("Paste a vless:// link, or a subscription address (https://…). Reality, TLS, WebSocket and gRPC are supported.", "یک لینک vless:// یا آدرس اشتراک (https://…) بچسبانید. Reality، TLS، WebSocket و gRPC پشتیبانی می‌شوند."))
            OutlinedTextField(text, { text = it }, label = { Text("vless:// / https://") }, modifier = Modifier.fillMaxWidth(), maxLines = 4)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SecondaryButton(tr("Paste", "چسباندن"), onClick = {
                    val clip = (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
                    text = clip?.getItemAt(0)?.coerceToText(context)?.toString().orEmpty().trim()
                })
                PrimaryButton(tr("Add", "افزودن"), enabled = !busy && text.isNotBlank(), onClick = { add() })
            }
            message?.let { Text(it, color = if (failed) Red else Green) }
        }

        key(version) {
            val servers = store.servers()
            val install = store.install
            if (servers.isNotEmpty() || install != null || store.cdn() != null) Section(tr("Your servers", "سرورهای شما"))
            servers.forEach { s ->
                Card(highlight = store.activeServer == s.raw) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        RadioButton(selected = store.activeServer == s.raw, onClick = { store.activeServer = s.raw; version++; onChanged() })
                        Column(Modifier.weight(1f)) {
                            Title(s.label)
                            Note("${s.host}:${s.port}  ·  ${s.kind}")
                            pings[s.raw]?.let { Text(it, color = if (it.endsWith("ms")) Green else Red) }
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SecondaryButton(tr("Test", "تست"), onClick = {
                            pings[s.raw] = "…"
                            scope.launch {
                                val ms = withContext(Dispatchers.IO) { tcpMs(s.host, s.port) }
                                pings[s.raw] = if (ms != null) "$ms ms" else t("unreachable", "در دسترس نیست")
                            }
                        })
                        TextButton(onClick = { store.removeServer(s.raw); version++; onChanged() }) { Text(tr("Delete", "حذف"), color = Red) }
                    }
                }
            }
            val cdn = store.cdn()
            if (cdn != null) Card(highlight = store.activeServer == com.netfusion.app.cdn.Cdn.MARKER) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = store.activeServer == com.netfusion.app.cdn.Cdn.MARKER, onClick = { store.activeServer = com.netfusion.app.cdn.Cdn.MARKER; version++; onChanged() })
                    Column { Title(tr("Cloudflare CDN (automatic)", "CDN کلودفلر (خودکار)")); Note(cdn.host) }
                }
            }
            if (install != null) Card(highlight = store.activeServer.isEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    RadioButton(selected = store.activeServer.isEmpty(), onClick = { store.activeServer = ""; version++; onChanged() })
                    Column { Title(tr("Cloudflare Worker", "Worker کلودفلر")); Note(install.host) }
                }
            }
        }

        FreeServersCard(store, onChanged = { version++; onChanged() })

        SshSetupCard(store, onAdded = { version++; onChanged() })

        Card {
            Title(tr("Set up by hand (terminal)", "راه‌اندازی دستی (با ترمینال)"))
            Note(tr(
                "Prefer a terminal? On a server you rent (Ubuntu or Debian, as root) run this one line. It installs Xray with Reality and prints a link; paste that link above.",
                "ترمینال را ترجیح می‌دهید؟ روی سروری که اجاره کرده‌اید (اوبونتو یا دبیان، با کاربر root) این یک خط را اجرا کنید. Xray را با Reality نصب می‌کند و یک لینک چاپ می‌کند؛ همان را بالا بچسبانید."
            ))
            Text(INSTALL_COMMAND, color = White)
            SecondaryButton(tr("Copy the command", "کپی دستور"), onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("install", INSTALL_COMMAND))
            })
        }

        Card {
            Title(tr("Cloudflare CDN", "CDN کلودفلر"))
            Note(tr(
                "Put your server behind your own Cloudflare domain. The app sets up the domain through Cloudflare's API and finds the cleanest Cloudflare addresses for your operator by itself.",
                "سرور خود را پشت دامنه‌ی خودتان در کلودفلر بگذارید. برنامه دامنه را از طریق API کلودفلر تنظیم می‌کند و تمیزترین آی‌پی‌های کلودفلر را برای اپراتور شما خودش پیدا می‌کند."
            ))
            SecondaryButton(tr("Set up the Cloudflare CDN", "راه‌اندازی CDN کلودفلر"), onClick = openCdn)
        }

        Card {
            Title(tr("Cloudflare Worker (advanced)", "Worker کلودفلر (پیشرفته)"))
            Note(tr(
                "Running a proxy on Workers can break Cloudflare's rules: a Worker of this kind was taken down after an abuse report. Use it at your own risk, and never on an account you cannot lose.",
                "اجرای پروکسی روی Worker ممکن است قوانین کلودفلر را نقض کند: یک Worker از این نوع پس از گزارش سوءاستفاده مسدود شد. با مسئولیت خودتان و هرگز روی حسابی که نمی‌توانید از دست بدهید استفاده کنید."
            ))
            SecondaryButton(tr("Open Worker tools", "باز کردن ابزارهای Worker"), onClick = openWorker)
        }
    }
}
