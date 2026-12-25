package com.netfusion.app

import com.netfusion.app.servers.*
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * Talks to a real OpenSSH server. CI starts one on 127.0.0.1:2222 (see the workflow); anywhere else this is skipped.
 * It covers the SSH side only: host-key confirmation, wrong password, sudo with the password on stdin, link hand-over.
 * The real install script is not run here (it installs Xray and changes the machine).
 */
class SshIntegrationTest {
    private val port = 2222
    private val user = "nftest"
    private val pass = System.getenv("NF_SSH_PASS").orEmpty()
    private val fingerprints = System.getenv("NF_SSH_FPS").orEmpty().split(',').filter { it.isNotBlank() }

    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val key = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ"
    private val link = "vless://$uuid@203.0.113.7:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com&fp=chrome&pbk=$key&sid=0123456789abcdef&type=tcp#NetFusion-203.0.113.7"
    private val script = """
        echo "uid=${'$'}(id -u) port=${'$'}PORT app=${'$'}NF_APP"
        echo "NETFUSION_LINK=$link"
    """.trimIndent() + "\n"

    @Before fun only() = assumeTrue("needs the CI SSH server", System.getenv("NF_SSH_TEST") == "1")

    private fun target(password: String = pass) = SshTarget("127.0.0.1", port, user, password, 443)
    private fun run(t: SshTarget, pinned: String?, lines: MutableList<String> = mutableListOf()) =
        runBlocking { runSshInstall(t, script, pinned) { lines += it } }

    @Test fun firstVisitAsksBeforeAnyPasswordIsSent() {
        val r = run(target("definitely wrong"), null)
        assertTrue("got $r", r is SshResult.NeedsTrust)
        val fp = (r as SshResult.NeedsTrust).fingerprint
        assertTrue("$fp should be one of $fingerprints", fp in fingerprints)
    }

    @Test fun aDifferentKeyIsRefused() {
        val r = run(target(), "SHA256:AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA")
        assertTrue("got $r", r is SshResult.KeyChanged)
        assertTrue((r as SshResult.KeyChanged).now in fingerprints)
    }

    @Test fun wrongPasswordIsReportedAsAuthentication() {
        val fp = (run(target(), null) as SshResult.NeedsTrust).fingerprint
        val r = run(target("wrong password"), fp)
        assertTrue("got $r", r is SshResult.Failed && r.problem == SshProblem.AUTH)
    }

    @Test fun runsTheScriptThroughSudoAndHandsBackTheLinkWithoutShowingIt() {
        val fp = (run(target(), null) as SshResult.NeedsTrust).fingerprint
        val shown = mutableListOf<String>()
        val r = run(target(), fp, shown)
        assertTrue("got $r", r is SshResult.Done)
        assertEquals(link, (r as SshResult.Done).link)
        assertTrue("the script must have run as root through sudo: $shown", shown.any { it == "uid=0 port=443 app=1" })
        assertTrue("the link must not be shown: $shown", shown.none { it.contains("vless://") || it.contains("pbk=") })
    }

    @Test fun anUnreachablePortIsNotConfusedWithABadPassword() {
        val r = runBlocking { runSshInstall(SshTarget("127.0.0.1", 1, user, pass, 443), script, null) {} }
        assertTrue("got $r", r is SshResult.Failed && r.problem == SshProblem.UNREACHABLE)
    }
}
