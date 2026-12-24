package com.netfusion.app.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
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
import com.netfusion.app.cloudflare.*
import com.netfusion.app.data.Install
import com.netfusion.app.data.Store
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class ProgressLine(val step: Step, val state: Boolean?, val detail: String)

@Composable
fun SetupScreen(store: Store, secrets: SecretStore, persian: Boolean, onLanguage: (Boolean) -> Unit, onChanged: () -> Unit = {}) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var token by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var lines by remember { mutableStateOf(listOf<ProgressLine>()) }
    var install by remember { mutableStateOf(store.install) }
    var testResult by remember { mutableStateOf<String?>(null) }
    val tokenGone = tr("The saved token is gone.", "توکن ذخیره‌شده نیست.")

    @Composable fun label(step: Step) = when (step) {
        Step.TOKEN -> tr("Check the token", "بررسی توکن")
        Step.ACCOUNT -> tr("Find your account", "پیدا کردن حساب")
        Step.NAME -> tr("Your workers.dev address", "آدرس workers.dev شما")
        Step.UPLOAD -> tr("Upload the Worker", "بارگذاری Worker")
        Step.PUBLISH -> tr("Publish it", "انتشار")
        Step.REACH -> tr("Reach it from this phone", "دسترسی از همین گوشی")
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            BrandMark()
            Column {
                Title("NetFusion")
                Note(tr("Your own Cloudflare Worker, set up automatically.", "Worker شخصی شما روی کلودفلر، با راه‌اندازی خودکار."))
            }
        }

        val current = install
        if (current == null) {
            Card {
                Title(tr("Connect your Cloudflare account", "اتصال به حساب کلودفلر"))
                Note(
                    tr(
                        "Create an API token in Cloudflare (My Profile → API Tokens → Create Token → template “Edit Cloudflare Workers”), then paste it here. The token stays on this phone, encrypted, and is only sent to api.cloudflare.com.",
                        "در کلودفلر یک توکن API بسازید (My Profile ← API Tokens ← Create Token ← قالب «Edit Cloudflare Workers») و اینجا بچسبانید. توکن رمزشده روی همین گوشی می‌ماند و فقط به api.cloudflare.com فرستاده می‌شود."
                    )
                )
                OutlinedTextField(
                    value = token, onValueChange = { token = it.trim() }, singleLine = true,
                    label = { Text(tr("API token", "توکن API")) },
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth()
                )
                Note(
                    tr(
                        "Running a proxy on Workers may go against Cloudflare's terms. It is your account and your decision.",
                        "اجرای پروکسی روی Worker ممکن است با قوانین کلودفلر نخواند. حساب و تصمیم، با خود شماست."
                    )
                )
                PrimaryButton(
                    if (busy) tr("Installing…", "در حال نصب…") else tr("Install on my Cloudflare", "نصب روی کلودفلر من"),
                    enabled = !busy && token.length >= 20,
                    onClick = {
                        busy = true; error = null; lines = emptyList(); testResult = null
                        scope.launch {
                            try {
                                val result = withContext(Dispatchers.IO) {
                                    val api = CloudflareApi(token)
                                    install(api, workerFiles(context), { step, state, detail ->
                                        lines = lines.filter { it.step != step } + ProgressLine(step, state, detail)
                                    }, { host -> waitUntilReachable(host) })
                                }
                                secrets.put("token", token)
                                store.install = result
                                store.workerV = WORKER_VERSION
                                install = result
                                onChanged()
                                token = ""
                            } catch (e: Exception) {
                                error = CloudflareApi.explain(e, persian)
                            } finally { busy = false }
                        }
                    }
                )
                error?.let { Text(it, color = Red) }
            }
            if (lines.isNotEmpty()) Card {
                Title(tr("Progress", "پیشرفت"))
                Step.values().forEach { step ->
                    val line = lines.firstOrNull { it.step == step }
                    val mark = when (line?.state) { true -> "✓"; false -> "✗"; null -> if (line == null) "·" else "…" }
                    Text("$mark  ${label(step)}${line?.detail?.takeIf { it.isNotEmpty() }?.let { " — $it" } ?: ""}",
                        color = when (line?.state) { true -> Green; false -> Red; else -> Muted })
                }
            }
        } else {
            Card(highlight = true) {
                Title(tr("Installed", "نصب شد"))
                Stat(tr("Worker address", "آدرس Worker"), current.host)
                Note(
                    tr(
                        "This Worker is private: it answers only to the secret path and UUID created on this phone.",
                        "این Worker خصوصی است: فقط به مسیر مخفی و UUIDی که روی همین گوشی ساخته شد جواب می‌دهد."
                    )
                )
                SecondaryButton(tr("Copy VLESS link", "کپی لینک VLESS"), onClick = {
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("vless", current.link))
                })
                SecondaryButton(tr("Test this Worker now", "تست همین الان Worker"), enabled = !busy, onClick = {
                    busy = true; testResult = null
                    scope.launch {
                        testResult = withContext(Dispatchers.IO) { healthOnce(current.host) ?: "OK" }
                        busy = false
                    }
                })
                testResult?.let {
                    Text(
                        if (it == "OK") tr("The Worker answered from this phone.", "Worker از همین گوشی جواب داد.")
                        else tr("No answer from this phone: $it", "از این گوشی جوابی نیامد: $it"),
                        color = if (it == "OK") Green else Amber
                    )
                }
                SecondaryButton(tr("Delete the Worker from Cloudflare", "حذف Worker از کلودفلر"), enabled = !busy, onClick = {
                    busy = true; error = null
                    scope.launch {
                        try {
                            val saved = secrets.get("token") ?: throw IllegalStateException(tokenGone)
                            withContext(Dispatchers.IO) { CloudflareApi(saved).delete(current.account, current.script) }
                            secrets.remove("token"); store.install = null; install = null; lines = emptyList(); onChanged()
                        } catch (e: Exception) { error = CloudflareApi.explain(e, persian) } finally { busy = false }
                    }
                })
                error?.let { Text(it, color = Red) }
            }
        }

        install?.let { SubscriptionCard(it, store, secrets) { updated -> install = updated } }
        install?.let { RadarCard(it, store) }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = { onLanguage(!persian) }) { Text(if (persian) "English" else "فارسی") }
        }
    }
}
