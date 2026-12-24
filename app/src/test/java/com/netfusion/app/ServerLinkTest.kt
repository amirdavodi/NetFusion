package com.netfusion.app

import com.netfusion.app.servers.LinkException
import com.netfusion.app.servers.parseSubscription
import com.netfusion.app.servers.parseVless
import org.junit.Assert.*
import org.junit.Test
import java.util.Base64

class ServerLinkTest {
    private val key = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQ" // 43 characters, like a real Reality public key
    private val uuid = "11111111-2222-3333-4444-555555555555"
    // exactly what server/install.sh prints
    private val reality = "vless://$uuid@203.0.113.7:443?encryption=none&flow=xtls-rprx-vision&security=reality&sni=www.microsoft.com&fp=chrome&pbk=$key&sid=0123456789abcdef&type=tcp#NetFusion-203.0.113.7"

    private fun fails(link: String, part: String) {
        val e = runCatching { parseVless(link) }.exceptionOrNull()
        assertTrue("expected a LinkException for $link, got $e", e is LinkException)
        assertTrue("\"${e!!.message}\" should mention \"$part\"", e.message!!.contains(part, ignoreCase = true))
    }

    @Test fun parsesWhatTheInstallScriptPrints() {
        val s = parseVless(reality)
        assertEquals("203.0.113.7", s.host); assertEquals(443, s.port); assertEquals(uuid, s.uuid)
        assertEquals("reality", s.security); assertEquals("tcp", s.network); assertEquals("xtls-rprx-vision", s.flow)
        assertEquals("www.microsoft.com", s.sni); assertEquals(key, s.publicKey); assertEquals("0123456789abcdef", s.shortId)
        assertEquals("NetFusion-203.0.113.7", s.name)
    }

    @Test fun parsesWebSocketTlsWithPersianNameAndIpv6() {
        val s = parseVless("vless://$uuid@[2001:db8::1]:8443?security=tls&type=ws&host=cdn.example.com&path=%2Fws%3Fed%3D2048&sni=cdn.example.com&alpn=h2,http/1.1#%D8%B3%D8%B1%D9%88%D8%B1")
        assertEquals("2001:db8::1", s.host); assertEquals(8443, s.port); assertEquals("ws", s.network)
        assertEquals("/ws?ed=2048", s.path); assertEquals(listOf("h2", "http/1.1"), s.alpn); assertEquals("سرور", s.name)
    }

    @Test fun parsesGrpc() {
        val s = parseVless("vless://$uuid@example.com:443?security=tls&type=grpc&serviceName=svc&sni=example.com")
        assertEquals("grpc", s.network); assertEquals("svc", s.serviceName)
    }

    @Test fun refusesWhatItCannotCarryOut() {
        fails("vmess://abc", "vless")
        fails("vless://not-a-uuid@1.2.3.4:443", "UUID")
        fails("vless://$uuid@1.2.3.4", "port")
        fails("vless://$uuid@1.2.3.4:99999", "port")
        fails("vless://$uuid@1.2.3.4:443?type=kcp", "transport")
        fails("vless://$uuid@1.2.3.4:443?type=tcp&headerType=http", "obfuscation")
        fails("vless://$uuid@1.2.3.4:443?security=xtls", "security")
        fails("vless://$uuid@1.2.3.4:443?encryption=aes", "encryption")
        fails("vless://$uuid@1.2.3.4:443?security=reality&sni=a.com&pbk=short", "public key")
        fails("vless://$uuid@1.2.3.4:443?security=reality&pbk=$key", "server name")
        fails("vless://$uuid@1.2.3.4:443?security=reality&sni=a.com&pbk=$key&sid=zz", "short id")
        fails("vless://$uuid@1.2.3.4:443?flow=xtls-rprx-vision&type=ws", "tcp")
        fails("vless://$uuid@1.2.3.4:443?type=grpc", "service name")
    }

    @Test fun subscriptionAcceptsBase64AndPlainText() {
        val plain = reality + "\nvmess://skipped\n\nvless://broken\n" + "vless://$uuid@1.2.3.4:443?type=ws&path=/a#second"
        val fromPlain = parseSubscription(plain)
        assertEquals(2, fromPlain.links.size); assertEquals(2, fromPlain.skipped)
        val encoded = Base64.getEncoder().encodeToString(plain.toByteArray())
        assertEquals(fromPlain, parseSubscription(encoded))
        assertEquals(fromPlain, parseSubscription(Base64.getUrlEncoder().withoutPadding().encodeToString(plain.toByteArray())))
    }

    @Test fun subscriptionDropsDuplicates() {
        assertEquals(1, parseSubscription("$reality\n$reality").links.size)
    }
}
