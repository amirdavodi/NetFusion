package com.netfusion.app

import com.jcraft.jsch.HostKeyRepository
import com.netfusion.app.servers.*
import org.junit.Assert.*
import org.junit.Test

class SshInstallerTest {
    private val uuid = "11111111-2222-3333-4444-555555555555"
    private val key = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ"
    private val link = "vless://$uuid@203.0.113.7:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com&fp=chrome&pbk=$key&sid=0123456789abcdef&type=tcp#NetFusion-203.0.113.7"

    @Test fun fingerprintMatchesTheOpenSshFormat() {
        // SHA-256("abc") in Base64 without padding, the way `ssh-keygen -l` prints it
        assertEquals("SHA256:ungWv48Bz+pBQUDeXa4iI7ADYaOWF3qctBD/YfIAFa0", fingerprintOf("abc".toByteArray()))
    }

    @Test fun splitsUserAndHost() {
        assertEquals("root" to "203.0.113.7", splitUserHost("203.0.113.7"))
        assertEquals("ali" to "203.0.113.7", splitUserHost(" ali@203.0.113.7 "))
        assertEquals("ubuntu" to "example.com", splitUserHost("example.com", "ubuntu"))
    }

    @Test fun validatesHostAndUser() {
        assertTrue(isValidSshHost("203.0.113.7")); assertTrue(isValidSshHost("vps-1.example.com")); assertTrue(isValidSshHost("2001:db8::1"))
        assertFalse(isValidSshHost("")); assertFalse(isValidSshHost("a b")); assertFalse(isValidSshHost("1.2.3.4;rm -rf /"))
        assertTrue(isValidSshUser("root")); assertTrue(isValidSshUser("ubuntu")); assertTrue(isValidSshUser("deploy_1"))
        assertFalse(isValidSshUser("")); assertFalse(isValidSshUser("a b")); assertFalse(isValidSshUser("x;id")); assertFalse(isValidSshUser("1abc"))
    }

    @Test fun rootRunsTheScriptDirectly() {
        val c = installCommand("root", 443)
        assertTrue(c, c.startsWith("NF_APP=1 PORT=443 bash /tmp/netfusion-install.sh"))
        assertFalse(c, c.contains("sudo"))
        assertTrue(c, c.contains("rm -f /tmp/netfusion-install.sh") && c.endsWith("exit \$rc"))
    }

    @Test fun otherUsersGoThroughSudoWithThePasswordOnStdin() {
        val c = installCommand("ubuntu", 8443)
        assertTrue(c, c.startsWith("sudo -S -p '' env NF_APP=1 PORT=8443 bash "))
        assertFalse("the password must never be on the command line", c.contains("echo"))
    }

    @Test fun neverShowsOrKeepsTheLinkOnScreen() {
        assertTrue(isSecretLine("NETFUSION_LINK=$link"))
        assertTrue(isSecretLine(link))
        assertTrue(isSecretLine("x pbk=$key y"))
        assertFalse(isSecretLine("Your server is running (Xray, VLESS + Reality, port 443)."))
    }

    @Test fun extractsTheLinkTheScriptPrinted() {
        assertEquals(link, extractLink(listOf("Installing: unzip", "NETFUSION_LINK=$link", "")))
        assertEquals(link, extractLink(listOf("  NETFUSION_LINK=$link  ")))
    }

    @Test fun refusesAnythingThatIsNotAUsableLink() {
        assertNull(extractLink(emptyList()))
        assertNull(extractLink(listOf("Your server is running")))
        assertNull(extractLink(listOf("NETFUSION_LINK=vless://not-a-uuid@1.2.3.4:443")))
        assertNull("only the marked line counts", extractLink(listOf(link)))
    }

    @Test fun acceptsOnlyTheConfirmedKey() {
        val blob = "host key bytes".toByteArray()
        val fp = fingerprintOf(blob)

        val first = PinRepo(null)
        assertEquals(HostKeyRepository.NOT_INCLUDED, first.check("h", blob))
        assertEquals(fp, first.seen)

        val same = PinRepo(fp)
        assertEquals(HostKeyRepository.OK, same.check("h", blob))

        val other = PinRepo(fingerprintOf("another key".toByteArray()))
        assertEquals(HostKeyRepository.CHANGED, other.check("h", blob))
        assertEquals(fp, other.seen)
    }

    @Test fun theCdnHostIsPassedOnlyWhenItIsAPlainHostName() {
        assertTrue(installCommand("root", 443, "nf-abc12.example.com").contains("NF_CDN_HOST=nf-abc12.example.com"))
        assertTrue(installCommand("ubuntu", 443, "nf-abc12.example.com").contains("env NF_APP=1 PORT=443 NF_CDN_HOST=nf-abc12.example.com"))
        assertFalse(installCommand("root", 443, "a.com; rm -rf /").contains("NF_CDN_HOST"))
        assertFalse(installCommand("root", 443, "$(id).com").contains("NF_CDN_HOST"))
        assertFalse(installCommand("root", 443, null).contains("NF_CDN_HOST"))
    }
}
