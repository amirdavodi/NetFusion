package com.netfusion.app.cdn

import com.netfusion.app.cloudflare.CloudflareApi
import com.netfusion.app.cloudflare.Zone
import java.util.Random

/** Why a domain is (not) a good choice. The screen turns these codes into sentences; [n] is a count or [text] a value. */
enum class Reason { NOT_ACTIVE, PAUSED, NO_SITES, HAS_SITES, SSL_FULL, SSL_CHANGE }

class ZoneAdvice(val zone: Zone, val proxiedRecords: Int, val ssl: String?, val score: Int, val reasons: List<Pair<Reason, String>>) {
    /** Only a domain whose name servers already point at Cloudflare can carry traffic. */
    val usable get() = zone.status == "active" && !zone.paused
}

/** Thrown when the zone's SSL mode must change to "full" and the user has not agreed yet. */
class NeedsSslChange(val current: String) : Exception("SSL mode is $current")

object CdnSetup {
    /**
     * Scores a domain for the user. The fewer other proxied sites it has, the less a change of its SSL mode can break,
     * and a zone that is already on "full" needs no change at all. Pure and unit tested.
     */
    fun advise(zone: Zone, proxiedRecords: Int, ssl: String?): ZoneAdvice {
        val reasons = mutableListOf<Pair<Reason, String>>()
        var score = 100
        if (zone.status != "active") { reasons += Reason.NOT_ACTIVE to zone.status; score -= 1000 }
        if (zone.paused) { reasons += Reason.PAUSED to ""; score -= 1000 }
        if (proxiedRecords == 0) reasons += Reason.NO_SITES to "" else { reasons += Reason.HAS_SITES to proxiedRecords.toString(); score -= minOf(60, proxiedRecords * 5) }
        if (ssl == "full") { reasons += Reason.SSL_FULL to ""; score += 30 } else if (ssl != null) reasons += Reason.SSL_CHANGE to ssl
        return ZoneAdvice(zone, proxiedRecords, ssl, score, reasons)
    }

    /** Best first. Domains that cannot be used yet go last. */
    fun rank(list: List<ZoneAdvice>) = list.sortedByDescending { it.score }

    /** Looks at every domain (at most 10 that are active) and scores it. */
    fun adviseAll(api: CloudflareApi, zones: List<Zone>): List<ZoneAdvice> {
        val usable = zones.filter { it.status == "active" && !it.paused }.take(10).associateWith { z ->
            val records = runCatching { api.dnsRecords(z.id).count { it.proxied } }.getOrDefault(0)
            val ssl = runCatching { api.setting(z.id, "ssl") }.getOrNull()
            advise(z, records, ssl)
        }
        return rank(zones.map { usable[it] ?: advise(it, 0, null) })
    }

    private fun label(random: Random): String {
        val alphabet = "abcdefghjkmnpqrstuvwxyz23456789"
        return "nf-" + (1..5).map { alphabet[random.nextInt(alphabet.length)] }.joinToString("")
    }

    /**
     * Makes [zone] carry the server at [ip]: a proxied record with a fresh name, WebSockets on, and SSL mode "full"
     * (the server's CDN inbound uses a self-signed certificate, which "full" accepts). A different SSL mode is only
     * changed when [allowSslChange] is true; otherwise [NeedsSslChange] is thrown before anything was touched.
     * Every change is read back from Cloudflare before it is reported as done.
     */
    fun apply(api: CloudflareApi, zone: Zone, ip: String, uuid: String, allowSslChange: Boolean, random: Random = Random()): CdnConfig {
        val ssl = api.setting(zone.id, "ssl")
        if (ssl != "full" && !allowSslChange) throw NeedsSslChange(ssl)

        if (api.setting(zone.id, "websockets") != "on") {
            api.setSetting(zone.id, "websockets", "on")
            check(api.setting(zone.id, "websockets") == "on") { "Cloudflare did not turn WebSockets on" }
        }
        if (ssl != "full") {
            api.setSetting(zone.id, "ssl", "full")
            check(api.setting(zone.id, "ssl") == "full") { "Cloudflare did not switch the SSL mode to Full" }
        }
        val suffix = "." + zone.name
        val reuse = api.dnsRecords(zone.id).firstOrNull {
            it.name.startsWith("nf-") && it.name.endsWith(suffix) && it.type in listOf("A", "AAAA") && it.content == ip && it.proxied
        }
        val record = reuse ?: api.createProxiedRecord(zone.id, label(random) + suffix, ip)
        return CdnConfig(zone.id, zone.name, record.name, ip, uuid, record.id)
    }
}
