package com.netfusion.app.data

import com.netfusion.app.radar.CloudflareRanges

/** Why a DNS server address cannot be used, or null when it is fine. Pure: unit tested. */
fun dnsProblem(text: String): String? {
    val parts = text.trim().split('.')
    val ok = parts.size == 4 && parts.all { it.toIntOrNull()?.let { n -> n in 0..255 } == true && it.length <= 3 }
    return when {
        !ok -> "not-ip"
        text.trim() == "0.0.0.0" || text.trim().startsWith("127.") -> "not-ip"
        // The Worker cannot connect to Cloudflare's own addresses, so a DNS server there would never answer.
        CloudflareRanges.contains(text.trim()) || text.trim() in setOf("1.1.1.1", "1.0.0.1") -> "cloudflare"
        else -> null
    }
}
