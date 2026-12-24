package com.netfusion.app

import com.netfusion.app.data.dnsProblem
import org.junit.Assert.*
import org.junit.Test

class SettingsTest {
    @Test fun acceptsOrdinaryPublicDnsServers() {
        assertNull(dnsProblem("8.8.8.8"))
        assertNull(dnsProblem(" 9.9.9.9 "))
        assertNull(dnsProblem("94.140.14.14"))
    }

    @Test fun rejectsNonAddresses() {
        listOf("", "dns.google", "1.2.3", "1.2.3.4.5", "300.1.1.1", "0.0.0.0", "127.0.0.1", "8.8.8.-1").forEach { assertEquals(it, "not-ip", dnsProblem(it)) }
    }

    @Test fun rejectsCloudflareAddressesBecauseTheWorkerCannotReachThem() {
        assertEquals("cloudflare", dnsProblem("1.1.1.1"))
        assertEquals("cloudflare", dnsProblem("1.0.0.1"))
        assertEquals("cloudflare", dnsProblem("104.16.1.1"))
    }
}
