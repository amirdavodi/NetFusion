package com.netfusion.app.cloudflare

import android.content.Context
import com.netfusion.app.data.Install
import java.security.SecureRandom
import java.util.UUID

enum class Step { TOKEN, ACCOUNT, NAME, UPLOAD, PUBLISH, REACH }

/** The files of the Worker the app installs. They are bundled in the APK from /worker. */
fun workerFiles(context: Context): Map<String, String> =
    listOf("worker.js", "vless.js").associateWith { context.assets.open(it).bufferedReader().readText() }

private fun randomText(length: Int, alphabet: String): String {
    val random = SecureRandom()
    return (1..length).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
}

/**
 * Installs the Worker. [report] is called as each step starts, succeeds or fails, so the screen shows what really
 * happened. Returns the install record; throws on the first failure (an already created Worker is left as it is
 * and can be removed with [remove]).
 */
fun install(
    api: CloudflareApi, files: Map<String, String>, report: (Step, Boolean?, String) -> Unit,
    reach: (String) -> String
): Install {
    report(Step.TOKEN, null, "")
    if (!api.verify()) throw CloudflareException(401, 1000, "token is not active")
    report(Step.TOKEN, true, "")

    report(Step.ACCOUNT, null, "")
    val accounts = api.accounts()
    val account = accounts.firstOrNull() ?: throw CloudflareException(403, 10000, "the token sees no account")
    report(Step.ACCOUNT, true, account.name)

    report(Step.NAME, null, "")
    val subdomain = api.subdomain(account.id) ?: api.createSubdomain(account.id, "nf-" + randomText(8, "abcdefghijklmnopqrstuvwxyz0123456789"))
    report(Step.NAME, true, subdomain)

    val script = "nf-" + randomText(6, "abcdefghijklmnopqrstuvwxyz0123456789")
    val uuid = UUID.randomUUID().toString()
    val path = randomText(16, "abcdefghijklmnopqrstuvwxyz0123456789")
    report(Step.UPLOAD, null, "")
    api.deploy(account.id, script, files, mapOf("UUID" to uuid, "PATH_KEY" to path))
    report(Step.UPLOAD, true, script)

    report(Step.PUBLISH, null, "")
    api.enableWorkersDev(account.id, script)
    val host = "$script.$subdomain.workers.dev"
    report(Step.PUBLISH, true, host)

    report(Step.REACH, null, "")
    val answer = reach(host)
    report(Step.REACH, answer.isEmpty(), answer)
    return Install(account.id, script, host, uuid, path)
}

/** Waits for the new Worker to answer /health. Returns "" when it did, otherwise why not. */
fun waitUntilReachable(host: String, attempts: Int = 8, check: (String) -> String? = ::healthOnce): String {
    var last = ""
    repeat(attempts) {
        val problem = check(host) ?: return ""
        last = problem
        if (it < attempts - 1) Thread.sleep(2500)
    }
    return last
}

fun healthOnce(host: String): String? = try {
    val client = okhttp3.OkHttpClient.Builder().callTimeout(8, java.util.concurrent.TimeUnit.SECONDS).build()
    client.newCall(okhttp3.Request.Builder().url("https://$host/health").build()).execute().use { r ->
        val text = r.body?.string().orEmpty()
        if (r.isSuccessful && text.contains("netfusion-worker")) null else "HTTP ${r.code}"
    }
} catch (e: Exception) {
    e.message ?: e.javaClass.simpleName
}
