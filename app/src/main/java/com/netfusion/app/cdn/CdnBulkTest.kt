package com.netfusion.app.cdn

import android.content.Context
import com.netfusion.app.cloudflare.CloudflareApi
import com.netfusion.app.data.Store
import com.netfusion.app.radar.currentNetwork
import java.security.SecureRandom

/**
 * Tells "the route only carries tiny replies" from "the route carries real downloads", and whether the name matters:
 * the same best routes are tried with the saved name and with random names under the same domain (they need a
 * wildcard DNS record, which this adds through the user's own token when it is missing). Every line is a real measurement.
 */
fun runCdnBulkTest(context: Context, store: Store, cfg: CdnConfig, token: String?, line: (String) -> Unit): Boolean {
    val here = currentNetwork(context) ?: return false
    val routes = store.cdnRoutes(here.key).take(3)
    if (routes.isEmpty()) return false
    fun measure(label: String, host: String, ip: String, port: Int) {
        val b = CdnProbe.bulk(host, cfg.uuid, ip, port, here.network)
        val kb = b.bytes / 1000
        line("$label  $ip:$port  →  " + when {
            b.bytes >= 400_000 -> "OK: $kb KB in ${b.ms} ms (${(b.bytes * 8 / 1000.0 / maxOf(b.ms, 1)).let { "%.1f".format(it) }} Mbit/s)"
            b.bytes > 0 -> "STALLED after $kb KB (${b.ms} ms)" + (b.error?.let { ", $it" } ?: "")
            else -> "NO DATA" + (b.error?.let { ": $it" } ?: " in 9 s")
        })
    }
    line("Saved name ${cfg.host}")
    routes.forEach { measure("saved", cfg.host, it.ip, it.port) }
    if (token != null) {
        val api = CloudflareApi(token)
        val wildcard = "*." + cfg.zone
        val ok = runCatching {
            if (api.dnsRecords(cfg.zoneId).none { it.name == wildcard }) api.createProxiedRecord(cfg.zoneId, wildcard, cfg.ip)
            true
        }.getOrElse { line("Could not add $wildcard: ${it.message?.take(100)}"); false }
        if (ok) {
            Thread.sleep(4000)
            val random = SecureRandom()
            val best = routes.first()
            repeat(3) {
                val name = "r" + (1..6).map { "abcdefghijklmnopqrstuvwxyz0123456789"[random.nextInt(36)] }.joinToString("") + "." + cfg.zone
                measure("random $name", name, best.ip, best.port)
            }
        }
    } else line("No Cloudflare token saved: random-name test skipped")
    return true
}
