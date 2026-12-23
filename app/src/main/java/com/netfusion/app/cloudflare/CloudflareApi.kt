package com.netfusion.app.cloudflare

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

class CloudflareException(val status: Int, val code: Int, message: String) : IOException(message)

data class Account(val id: String, val name: String)

/**
 * The few Cloudflare API calls the installer needs, made with the user's own API token.
 * The token is only ever sent to [base]; it is never logged and never stored in clear text.
 */
class CloudflareApi(
    private val token: String,
    private val base: String = "https://api.cloudflare.com/client/v4",
    private val client: OkHttpClient = OkHttpClient.Builder()
        .callTimeout(40, TimeUnit.SECONDS).build()
) {
    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject {
        val builder = Request.Builder().url(base + path).header("Authorization", "Bearer $token")
        val payload = body?.toString()?.toRequestBody("application/json".toMediaType())
        return send(builder.method(method, payload ?: if (method == "GET" || method == "DELETE") null else "".toRequestBody()).build())
    }

    private fun send(request: Request): JSONObject {
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            if (!response.isSuccessful || json?.optBoolean("success") == false) {
                val first = json?.optJSONArray("errors")?.optJSONObject(0)
                throw CloudflareException(
                    response.code, first?.optInt("code") ?: 0,
                    first?.optString("message").takeUnless { it.isNullOrEmpty() } ?: "HTTP ${response.code}"
                )
            }
            return json ?: JSONObject()
        }
    }

    /** True when the token is active. User tokens and account tokens are verified at different endpoints. */
    fun verify(): Boolean {
        val result = call("GET", "/user/tokens/verify").optJSONObject("result")
        return result?.optString("status") == "active"
    }

    fun accounts(): List<Account> {
        val list = call("GET", "/accounts").optJSONArray("result") ?: JSONArray()
        return (0 until list.length()).map { list.getJSONObject(it) }.map { Account(it.getString("id"), it.optString("name")) }
    }

    /** The account's workers.dev name, or null when none is registered yet. */
    fun subdomain(account: String): String? =
        call("GET", "/accounts/$account/workers/subdomain").optJSONObject("result")?.optString("subdomain")?.ifEmpty { null }

    fun createSubdomain(account: String, name: String): String {
        call("PUT", "/accounts/$account/workers/subdomain", JSONObject().put("subdomain", name))
        return name
    }

    /** Uploads the module files and sets [secrets] as secret_text bindings in the same request. */
    fun deploy(
        account: String, script: String, files: Map<String, String>, secrets: Map<String, String>,
        plain: Map<String, String> = emptyMap()
    ) {
        val bindings = JSONArray()
        plain.forEach { (name, value) -> bindings.put(JSONObject().put("type", "plain_text").put("name", name).put("text", value)) }
        secrets.forEach { (name, value) -> bindings.put(JSONObject().put("type", "secret_text").put("name", name).put("text", value)) }
        val metadata = JSONObject()
            .put("main_module", "worker.js")
            .put("compatibility_date", "2025-11-04")
            .put("bindings", bindings)
            .put("observability", JSONObject().put("enabled", false))
        val form = MultipartBody.Builder().setType(MultipartBody.FORM)
            .addFormDataPart("metadata", null, metadata.toString().toRequestBody("application/json".toMediaType()))
        files.forEach { (name, source) ->
            form.addFormDataPart(name, name, source.toRequestBody("application/javascript+module".toMediaType()))
        }
        send(
            Request.Builder().url("$base/accounts/$account/workers/scripts/$script")
                .header("Authorization", "Bearer $token").put(form.build()).build()
        )
    }

    /**
     * Workers requests made on the whole account (the free 100,000/day limit is per account) between [since] and [until],
     * from Cloudflare's GraphQL analytics. Needs a token with Account Analytics: Read. The figure is Cloudflare's own
     * (analytics are sampled for very busy accounts), so show it as approximate.
     */
    fun requestsBetween(account: String, since: String, until: String): Long {
        val query = "query(\$a:String!,\$s:Time!,\$u:Time!){viewer{accounts(filter:{accountTag:\$a}){" +
            "workersInvocationsAdaptive(limit:10000,filter:{datetime_geq:\$s,datetime_leq:\$u}){sum{requests}}}}}"
        val body = JSONObject().put("query", query)
            .put("variables", JSONObject().put("a", account).put("s", since).put("u", until))
        val request = Request.Builder().url("$base/graphql").header("Authorization", "Bearer $token")
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        client.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            val json = runCatching { JSONObject(text) }.getOrNull()
            val errors = json?.optJSONArray("errors")
            if (!response.isSuccessful || (errors != null && errors.length() > 0)) {
                val message = errors?.optJSONObject(0)?.optString("message").takeUnless { it.isNullOrEmpty() } ?: "HTTP ${response.code}"
                // Cloudflare answers 200 with "does not have access to the path" when the token lacks Analytics: Read.
                val denied = response.code == 401 || response.code == 403 || message.contains("access", true) || message.contains("authoriz", true)
                throw CloudflareException(if (denied) 403 else response.code, if (denied) ANALYTICS_DENIED else 0, message)
            }
            val rows = json?.optJSONObject("data")?.optJSONObject("viewer")?.optJSONArray("accounts")?.optJSONObject(0)
                ?.optJSONArray("workersInvocationsAdaptive") ?: JSONArray()
            return (0 until rows.length()).sumOf { rows.getJSONObject(it).optJSONObject("sum")?.optLong("requests") ?: 0L }
        }
    }

    fun enableWorkersDev(account: String, script: String) {
        call("POST", "/accounts/$account/workers/scripts/$script/subdomain", JSONObject().put("enabled", true).put("previews_enabled", false))
    }

    fun delete(account: String, script: String) {
        call("DELETE", "/accounts/$account/workers/scripts/$script?force=true")
    }

    companion object {
        /** Marker code: the token works but may not read analytics. */
        const val ANALYTICS_DENIED = -403

        /** A message the user can act on, for the errors people actually hit. */
        fun explain(e: Exception, persian: Boolean): String {
            fun t(en: String, fa: String) = if (persian) fa else en
            if (e is CloudflareException) {
                return when {
                    e.code == ANALYTICS_DENIED ->
                        t("The token cannot read usage. In Cloudflare edit the token and add Account → Account Analytics → Read.", "توکن اجازهٔ خواندن مصرف را ندارد. در کلودفلر توکن را ویرایش کنید و Account ← Account Analytics ← Read را اضافه کنید.")
                    e.status == 401 || e.code == 1000 || e.code == 9109 ->
                        t("Cloudflare rejected the token. Create a new one and paste it again.", "کلودفلر توکن را قبول نکرد. توکن تازه بسازید و دوباره بچسبانید.")
                    e.status == 403 || e.code == 10000 ->
                        t("The token has no permission for this step (${e.message}). Edit it and allow Workers Scripts: Edit.", "توکن برای این مرحله دسترسی ندارد (${e.message}). دسترسی Workers Scripts: Edit را به آن بدهید.")
                    else -> "Cloudflare: ${e.message}"
                }
            }
            return when (e) {
                is java.net.UnknownHostException, is java.net.SocketTimeoutException, is java.net.ConnectException ->
                    t("Cannot reach api.cloudflare.com from this network.", "از این شبکه به api.cloudflare.com نمی‌رسم.")
                else -> e.message ?: e.javaClass.simpleName
            }
        }
    }
}
