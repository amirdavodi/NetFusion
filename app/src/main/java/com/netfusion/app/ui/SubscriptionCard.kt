package com.netfusion.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.netfusion.app.cloudflare.*
import com.netfusion.app.data.Install
import com.netfusion.app.data.Store
import com.netfusion.app.radar.currentNetwork
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Cloudflare's free Workers plan allows this many requests per day for the whole account (resets at 00:00 UTC). */
const val DAILY_LIMIT = 100_000L

/** Requests used today (UTC) and when that was read. */
data class Usage(val used: Long, val atIso: String)

fun readUsage(api: CloudflareApi, account: String, now: Instant = Instant.now()): Usage {
    val start = ZonedDateTime.ofInstant(now, ZoneOffset.UTC).toLocalDate().atStartOfDay(ZoneOffset.UTC).toInstant()
    val fmt = DateTimeFormatter.ISO_INSTANT
    return Usage(api.requestsBetween(account, fmt.format(start), fmt.format(now)), fmt.format(now.truncatedTo(java.time.temporal.ChronoUnit.SECONDS)))
}

/**
 * The subscription: a private address served by the user's own Worker. Pasted into v2box / v2rayNG it lists the
 * routes the radar measured. Shows today's Worker requests against the daily limit.
 */
@Composable
fun SubscriptionCard(install: Install, store: Store, secrets: SecretStore, onInstall: (Install) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var usage by remember { mutableStateOf<Usage?>(null) }
    var usageError by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var failed by remember { mutableStateOf(false) }
    var published by remember { mutableStateOf(store.subCount to store.subAt) }
    val fa = LocalPersian.current
    fun t(en: String, fa2: String) = if (fa) fa2 else en
    val tokenGone = tr("The API token is no longer on this phone. Install again.", "توکن API دیگر روی این گوشی نیست. دوباره نصب کنید.")

    suspend fun api(): CloudflareApi = CloudflareApi(secrets.get("token") ?: throw IllegalStateException(tokenGone))

    fun refreshUsage() {
        busy = true; usageError = null
        scope.launch {
            try {
                usage = withContext(Dispatchers.IO) { readUsage(api(), install.account) }
            } catch (e: Exception) { usageError = CloudflareApi.explain(e, fa) } finally { busy = false }
        }
    }

    LaunchedEffect(install.host) { if (secrets.get("token") != null) refreshUsage() }

    Card(highlight = true) {
        Title(tr("Subscription", "اشتراک"))
        Note(tr(
            "A private address on your Worker. Paste it into v2box, v2rayNG or any client that supports subscriptions and your fastest routes appear there. Update the client to get the latest list.",
            "یک آدرس خصوصی روی Worker شما. آن را در v2box، v2rayNG یا هر برنامه‌ای که اشتراک می‌گیرد بچسبانید تا سریع‌ترین مسیرها آنجا بیایند. برای لیست تازه، اشتراک را در آن برنامه به‌روزرسانی کنید."
        ))
        val url = install.subUrl
        if (url != null) {
            Stat(tr("Subscription address", "آدرس اشتراک"), url)
            SecondaryButton(tr("Copy subscription address", "کپی آدرس اشتراک"), onClick = {
                (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                    .setPrimaryClip(ClipData.newPlainText("subscription", url))
            })
        }

        val u = usage
        if (u != null) {
            val left = (DAILY_LIMIT - u.used).coerceAtLeast(0)
            Stat(tr("Requests left today (approx.)", "درخواست‌های باقی‌مانده امروز (تقریبی)"), "$left / $DAILY_LIMIT")
            LinearProgressIndicator(
                progress = { (u.used.toFloat() / DAILY_LIMIT).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(), color = if (left < DAILY_LIMIT / 10) Amber else Green
            )
            Note(t("Used ${u.used} since 00:00 UTC. Read from Cloudflare at ${u.atIso.take(16).replace('T', ' ')} UTC; the limit is for your whole account.",
                "${u.used} درخواست از ساعت ۰۰:۰۰ UTC مصرف شده. خوانده‌شده از کلودفلر در ${u.atIso.take(16).replace('T', ' ')} UTC؛ سقف برای کل حساب شماست."))
        }
        usageError?.let { Text(it, color = Amber) }
        SecondaryButton(tr("Refresh usage", "تازه‌سازی مصرف"), enabled = !busy, onClick = { refreshUsage() })

        val network = currentNetwork(context)
        val saved = network?.let { fromJson(store.radar(it.key)) }.orEmpty().filter { it.ip != null }
        fun publish(renew: Boolean) {
            busy = true; message = null; failed = false
            scope.launch {
                try {
                    val routes = saved.mapIndexed { i, r -> SubRoute(r.ip!!, r.port, "NF${i + 1} ${r.ip}:${r.port} " + (if (r.pingMs >= 0) "ping${r.pingMs}ms" else "${r.ms}ms")) }
                    val snapshot = usage?.let { quotaJson(it.used, DAILY_LIMIT, it.atIso) }
                    val base = if (renew) install.copy(sub = "") else install
                    val updated = withContext(Dispatchers.IO) {
                        updateSubscription(api(), base, workerFiles(context), routes, snapshot)
                    }
                    store.install = updated; store.workerV = WORKER_VERSION; onInstall(updated)
                    store.subCount = routes.size; store.subAt = System.currentTimeMillis()
                    published = routes.size to store.subAt
                    message = if (renew) t("New address created. The old one no longer works.", "آدرس جدید ساخته شد. آدرس قبلی دیگر کار نمی‌کند.")
                    else t("Published ${routes.size} routes.", "${routes.size} مسیر منتشر شد.")
                } catch (e: Exception) { failed = true; message = CloudflareApi.explain(e, fa) } finally { busy = false }
            }
        }
        PrimaryButton(
            if (url == null) tr("Enable subscription and publish routes", "فعال‌سازی اشتراک و انتشار مسیرها")
            else tr("Publish my best routes", "انتشار بهترین مسیرها"),
            enabled = !busy && saved.isNotEmpty(),
            onClick = { publish(false) }
        )
        if (url != null) SecondaryButton(
            tr("New subscription address (old one stops working)", "ساخت آدرس اشتراک جدید (آدرس قبلی از کار می‌افتد)"),
            enabled = !busy, onClick = { publish(true) }
        )
        if (saved.isEmpty()) Note(tr("Run the radar first: the subscription lists the routes it measured on this network.", "اول رادار را اجرا کنید: اشتراک مسیرهایی را که روی این شبکه اندازه گرفته نشان می‌دهد."))
        if (published.second > 0) {
            val time = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(Instant.ofEpochMilli(published.second).atZone(java.time.ZoneId.systemDefault()))
            Note(t("Last published: ${published.first} routes at $time.", "آخرین انتشار: ${published.first} مسیر در $time."))
        }
        message?.let { Text(it, color = if (failed) Red else Green) }
    }
}
