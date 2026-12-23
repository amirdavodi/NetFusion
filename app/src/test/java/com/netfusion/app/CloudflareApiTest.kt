package com.netfusion.app

import com.netfusion.app.cloudflare.*
import com.netfusion.app.data.Install
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

class CloudflareApiTest {
    private lateinit var server: MockWebServer
    private lateinit var api: CloudflareApi

    @Before fun start() {
        server = MockWebServer().also { it.start() }
        api = CloudflareApi("test-token", server.url("/client/v4").toString().trimEnd('/'))
    }

    @After fun stop() = server.shutdown()

    private fun ok(result: String) = MockResponse().setBody("""{"success":true,"errors":[],"result":$result}""")

    @Test fun sendsTokenAndParsesAccounts() {
        server.enqueue(ok("""[{"id":"abc","name":"Mine"}]"""))
        val accounts = api.accounts()
        assertEquals(listOf(Account("abc", "Mine")), accounts)
        val request = server.takeRequest()
        assertEquals("Bearer test-token", request.getHeader("Authorization"))
        assertEquals("/client/v4/accounts", request.path)
    }

    @Test fun cloudflareErrorsBecomeReadableMessages() {
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"success":false,"errors":[{"code":10000,"message":"Authentication error"}]}"""))
        val e = runCatching { api.accounts() }.exceptionOrNull() as CloudflareException
        assertEquals(10000, e.code)
        assertTrue(CloudflareApi.explain(e, false).contains("Workers Scripts"))
    }

    @Test fun deployUploadsModulesAndSecretsInOneRequest() {
        server.enqueue(ok("{}"))
        api.deploy("acc", "nf-x", mapOf("worker.js" to "export default {}", "vless.js" to "export const a=1"), mapOf("UUID" to "u", "PATH_KEY" to "p"))
        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/client/v4/accounts/acc/workers/scripts/nf-x", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("name=\"metadata\""))
        assertTrue(body.contains("\"main_module\":\"worker.js\""))
        assertTrue(body.contains("\"type\":\"secret_text\""))
        assertTrue(body.contains("filename=\"vless.js\""))
        assertTrue(body.contains("application/javascript+module"))
        assertFalse("the token must never be part of the body", body.contains("test-token"))
    }

    @Test fun installRunsEveryStepInOrderAndReportsThem() {
        server.enqueue(ok("""{"status":"active"}"""))
        server.enqueue(ok("""[{"id":"acc","name":"Mine"}]"""))
        server.enqueue(ok("""{"subdomain":"mine"}"""))
        server.enqueue(ok("{}"))
        server.enqueue(ok("""{"enabled":true}"""))
        val seen = mutableListOf<String>()
        val result = install(api, mapOf("worker.js" to "x", "vless.js" to "y"), { step, state, _ -> seen += "$step:$state" }, { "" })
        assertEquals(listOf("TOKEN:null", "TOKEN:true", "ACCOUNT:null", "ACCOUNT:true", "NAME:null", "NAME:true", "UPLOAD:null", "UPLOAD:true", "PUBLISH:null", "PUBLISH:true", "REACH:null", "REACH:true"), seen)
        assertTrue(result.host.endsWith(".mine.workers.dev"))
        assertEquals(16, result.path.length)
        assertTrue(result.link.startsWith("vless://${result.uuid}@${result.host}:443?"))
        assertEquals(
            listOf("/client/v4/user/tokens/verify", "/client/v4/accounts", "/client/v4/accounts/acc/workers/subdomain"),
            (1..3).map { server.takeRequest().path }
        )
        assertTrue(server.takeRequest().path!!.endsWith("/workers/scripts/${result.script}"))
        assertTrue(server.takeRequest().path!!.endsWith("/workers/scripts/${result.script}/subdomain"))
    }

    @Test fun anUnreachableWorkerIsReportedNotHidden() {
        server.enqueue(ok("""{"status":"active"}"""))
        server.enqueue(ok("""[{"id":"acc","name":"Mine"}]"""))
        server.enqueue(ok("""{"subdomain":"mine"}"""))
        server.enqueue(ok("{}"))
        server.enqueue(ok("{}"))
        val reached = mutableListOf<Boolean?>()
        install(api, mapOf("worker.js" to "x"), { step, state, _ -> if (step == Step.REACH) reached += state }, { "timeout" })
        assertEquals(listOf<Boolean?>(null, false), reached)
    }

    @Test fun waitUntilReachableGivesTheLastProblem() {
        var calls = 0
        val result = waitUntilReachable("h", 3, { calls++; "HTTP 522" })
        assertEquals(3, calls)
        assertEquals("HTTP 522", result)
        assertEquals("", waitUntilReachable("h", 3, { null }))
    }

    @Test fun usageSumsRequestsAndSendsAccountAndTimes() {
        server.enqueue(MockResponse().setBody("""{"data":{"viewer":{"accounts":[{"workersInvocationsAdaptive":[{"sum":{"requests":40}},{"sum":{"requests":2}}]}]}},"errors":null}"""))
        assertEquals(42L, api.requestsBetween("acc", "2026-12-23T00:00:00Z", "2026-12-23T08:00:00Z"))
        val request = server.takeRequest()
        assertEquals("/client/v4/graphql", request.path)
        val body = request.body.readUtf8()
        assertTrue(body.contains("workersInvocationsAdaptive") && body.contains("2026-12-23T08:00:00Z") && body.contains("\"a\":\"acc\""))
    }

    @Test fun usageWithoutAnalyticsPermissionSaysWhichPermission() {
        server.enqueue(MockResponse().setBody("""{"data":null,"errors":[{"message":"zone '' does not have access to the path"}]}"""))
        val e = runCatching { api.requestsBetween("acc", "a", "b") }.exceptionOrNull() as CloudflareException
        assertEquals(CloudflareApi.ANALYTICS_DENIED, e.code)
        assertTrue(CloudflareApi.explain(e, false).contains("Account Analytics"))
    }

    @Test fun updatingTheSubscriptionResendsSecretsAndPublishesRoutes() {
        server.enqueue(ok("{}")); server.enqueue(ok("{}"))
        val old = Install("acc", "nf-x", "nf-x.me.workers.dev", "uuid-1", "path1")
        val updated = updateSubscription(api, old, mapOf("worker.js" to "x", "sub.js" to "y"), listOf(SubRoute("1.2.3.4", 443, "NF1")), quotaJson(5, 100000, "2026-12-23T08:00:00Z"))
        assertEquals(24, updated.sub.length)
        assertEquals("https://nf-x.me.workers.dev/sub/${updated.sub}", updated.subUrl)
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("\"name\":\"SUB_TOKEN\"") && body.contains("\"name\":\"UUID\"") && body.contains("\"name\":\"PATH_KEY\""))
        assertTrue(body.contains("\"type\":\"plain_text\"") && body.contains("1.2.3.4") && body.contains("filename=\"sub.js\""))
        assertTrue(server.takeRequest().path!!.endsWith("/subdomain"))
        // an install that already has a subscription keeps its address
        server.enqueue(ok("{}")); server.enqueue(ok("{}"))
        assertEquals(updated.sub, updateSubscription(api, updated, mapOf("worker.js" to "x"), emptyList(), null).sub)
    }
}
