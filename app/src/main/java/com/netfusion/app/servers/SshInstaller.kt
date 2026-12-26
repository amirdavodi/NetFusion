package com.netfusion.app.servers

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UserInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.util.Base64

/** Where to log in. [password] is only used for this one login: it is never written to disk or to a log. */
class SshTarget(val host: String, val port: Int, val user: String, val password: String, val vpnPort: Int, val cdnHost: String? = null)

enum class SshProblem { UNREACHABLE, AUTH, SCRIPT, NO_LINK, OTHER }

sealed class SshResult {
    /** The server is installed; [link] is the `vless://` link it printed. */
    class Done(val link: String) : SshResult()
    /** First visit to this server: the user must confirm that this is their server before the password is sent. */
    class NeedsTrust(val fingerprint: String) : SshResult()
    /** A server we saw before now shows a different key. */
    class KeyChanged(val saved: String, val now: String) : SshResult()
    class Failed(val problem: SshProblem, val detail: String, val tail: List<String>) : SshResult()
}

internal const val REMOTE_SCRIPT = "/tmp/netfusion-install.sh"
private const val LINK_PREFIX = "NETFUSION_LINK="

/** The OpenSSH-style fingerprint of a host key blob: `SHA256:` and the unpadded Base64 of its SHA-256. */
fun fingerprintOf(blob: ByteArray): String =
    "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))

/** "root@1.2.3.4" gives ("root", "1.2.3.4"); a bare host keeps [defaultUser]. */
fun splitUserHost(input: String, defaultUser: String = "root"): Pair<String, String> {
    val s = input.trim()
    val at = s.lastIndexOf('@')
    return if (at > 0) s.substring(0, at).trim() to s.substring(at + 1).trim() else defaultUser to s
}

private val HOST_RE = Regex("^[A-Za-z0-9._:-]+$")
private val USER_RE = Regex("^[A-Za-z_][A-Za-z0-9_.-]{0,31}$")

fun isValidSshHost(host: String) = host.isNotEmpty() && host.length <= 253 && HOST_RE.matches(host)
fun isValidSshUser(user: String) = USER_RE.matches(user)

/**
 * The remote command: run the uploaded script, delete it, and keep its exit code.
 * Not root: `sudo -S` reads the password from the standard input the app supplies (never from the command line).
 */
fun installCommand(user: String, vpnPort: Int, cdnHost: String? = null): String {
    // Only a plain host name is passed on: it ends up in a shell command.
    val host = cdnHost?.takeIf { Regex("[a-z0-9]([a-z0-9.-]{0,251}[a-z0-9])?").matches(it) }
    val env = "NF_APP=1 PORT=$vpnPort" + (host?.let { " NF_CDN_HOST=$it" } ?: "")
    val run = if (user == "root") "$env bash $REMOTE_SCRIPT"
    else "sudo -S -p '' env $env bash $REMOTE_SCRIPT"
    return "$run 2>&1; rc=\$?; rm -f $REMOTE_SCRIPT; exit \$rc"
}

/** True for any line that carries (part of) the private link: those must never be shown or logged. */
fun isSecretLine(line: String) = line.contains("vless://") || line.contains(LINK_PREFIX) || line.contains("pbk=")

/** The link the script printed, if it is a link the app can use. */
fun extractLink(lines: List<String>): String? =
    lines.map { it.trim() }.lastOrNull { it.startsWith(LINK_PREFIX) }
        ?.removePrefix(LINK_PREFIX)?.trim()
        ?.takeIf { runCatching { parseVless(it) }.isSuccess }

/** Accepts only the key the user confirmed; remembers what the server showed so the caller can ask. */
internal class PinRepo(private val pinned: String?) : HostKeyRepository {
    var seen: String? = null
    var verdict: Int = HostKeyRepository.OK

    override fun check(host: String?, key: ByteArray?): Int {
        val fp = fingerprintOf(key ?: ByteArray(0))
        seen = fp
        verdict = when {
            pinned == null -> HostKeyRepository.NOT_INCLUDED
            pinned == fp -> HostKeyRepository.OK
            else -> HostKeyRepository.CHANGED
        }
        return verdict
    }

    override fun add(hostkey: HostKey?, ui: UserInfo?) {}
    override fun remove(host: String?, type: String?) {}
    override fun remove(host: String?, type: String?, key: ByteArray?) {}
    override fun getKnownHostsRepositoryID(): String = "netfusion"
    override fun getHostKey(): Array<HostKey> = emptyArray()
    override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
}

private fun classify(e: Throwable): SshProblem {
    val text = generateSequence(e) { it.cause }.joinToString(" | ") { "${it.javaClass.simpleName}: ${it.message}" }
    return when {
        text.contains("Auth fail", true) || text.contains("Auth cancel", true) -> SshProblem.AUTH
        text.contains("refused", true) || text.contains("UnknownHost", true) || text.contains("timeout", true) ||
            text.contains("timed out", true) || text.contains("unreachable", true) || text.contains("not established", true) -> SshProblem.UNREACHABLE
        else -> SshProblem.OTHER
    }
}

/** Runs [command] and hands every output line to [onLine]; returns the exit code. */
private suspend fun exec(session: Session, command: String, stdin: ByteArray?, onLine: (String) -> Unit): Int = coroutineScope {
    val ch = session.openChannel("exec") as ChannelExec
    ch.setCommand(command)
    // Always give the command an input that ends, so nothing waits on the keyboard.
    ch.setInputStream(ByteArrayInputStream(stdin ?: ByteArray(0)))
    val out = ch.inputStream
    ch.connect(15_000)
    // Closes the channel after 15 minutes, or at once when the caller is cancelled (this unblocks the read below).
    val guard = launch(Dispatchers.IO) { try { delay(15 * 60_000L) } finally { ch.disconnect() } }
    try {
        out.bufferedReader(Charsets.UTF_8).forEachLine { onLine(it.trimEnd('\r')) }
        val until = System.currentTimeMillis() + 5_000
        while (!ch.isClosed && System.currentTimeMillis() < until) delay(50)
        ch.exitStatus
    } finally { guard.cancel(); ch.disconnect() }
}

/**
 * Logs in over SSH, uploads [script], runs it and returns the link it prints.
 * [pinned] is the fingerprint the user already confirmed for this server (null on the first visit):
 * the password is only sent to a server whose key matches it.
 */
suspend fun runSshInstall(t: SshTarget, script: String, pinned: String?, onLine: (String) -> Unit): SshResult = withContext(Dispatchers.IO) {
    val repo = PinRepo(pinned)
    val session = JSch().getSession(t.user, t.host, t.port)
    session.setHostKeyRepository(repo)
    session.setConfig("StrictHostKeyChecking", "yes")
    session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
    session.setPassword(t.password)
    session.setServerAliveInterval(15_000)
    try {
        try {
            session.connect(20_000)
        } catch (e: JSchException) {
            return@withContext when {
                repo.verdict == HostKeyRepository.NOT_INCLUDED && repo.seen != null -> SshResult.NeedsTrust(repo.seen!!)
                repo.verdict == HostKeyRepository.CHANGED -> SshResult.KeyChanged(pinned.orEmpty(), repo.seen.orEmpty())
                else -> SshResult.Failed(classify(e), e.message.orEmpty(), emptyList())
            }
        }

        val up = exec(session, "umask 077; cat > $REMOTE_SCRIPT", script.toByteArray(Charsets.UTF_8)) {}
        if (up != 0) return@withContext SshResult.Failed(SshProblem.SCRIPT, "upload failed (exit $up)", emptyList())

        val lines = ArrayList<String>()
        val stdin = if (t.user == "root") null else (t.password + "\n").toByteArray(Charsets.UTF_8)
        val code = exec(session, installCommand(t.user, t.vpnPort, t.cdnHost), stdin) { line ->
            lines += line
            if (!isSecretLine(line)) onLine(line)
        }
        val tail = lines.filterNot(::isSecretLine).takeLast(12)
        val link = extractLink(lines)
        when {
            code == 0 && link != null -> SshResult.Done(link)
            code == 0 -> SshResult.Failed(SshProblem.NO_LINK, "the script finished without printing a link", tail)
            else -> SshResult.Failed(SshProblem.SCRIPT, "exit code $code", tail)
        }
    } catch (e: Exception) {
        SshResult.Failed(classify(e), e.message.orEmpty(), emptyList())
    } finally {
        session.disconnect()
    }
}
