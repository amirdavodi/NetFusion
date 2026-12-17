package com.netfusion.app.net

import android.content.Context
import android.net.*
import android.os.Build
import android.os.SystemClock

data class PathInfo(
    val id: String,
    val type: String,
    val iface: String?,
    val addresses: List<String>,
    val dns: List<String>,
    val signalDbm: Int?,
    val linkDownKbps: Int,
    val linkUpKbps: Int,
    val validated: Boolean,
    val metered: Boolean,
    val isDefault: Boolean,
    val sinceElapsed: Long,
    val network: Network
)

/** Tracks every internet-capable network Android exposes to this app. */
class PathMonitor(context: Context, private val onChange: (List<PathInfo>, Boolean) -> Unit) {
    private val cm = context.getSystemService(ConnectivityManager::class.java)
    private val caps = mutableMapOf<Network, NetworkCapabilities>()
    private val links = mutableMapOf<Network, LinkProperties>()
    private val since = mutableMapOf<Network, Long>()
    private var cellularRequest: ConnectivityManager.NetworkCallback? = null

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
            synchronized(this@PathMonitor) {
                since.getOrPut(n) { SystemClock.elapsedRealtime() }
                caps[n] = c
            }
            publish()
        }
        override fun onLinkPropertiesChanged(n: Network, l: LinkProperties) {
            synchronized(this@PathMonitor) { links[n] = l }
            publish()
        }
        override fun onLost(n: Network) {
            synchronized(this@PathMonitor) { caps.remove(n); links.remove(n); since.remove(n) }
            publish()
        }
    }

    fun start() {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        cm.registerNetworkCallback(request, callback)
        publish()
    }

    fun stop() {
        runCatching { cm.unregisterNetworkCallback(callback) }
        setCellular(false)
        synchronized(this) { caps.clear(); links.clear(); since.clear() }
    }

    /** Asks Android to keep mobile data up next to Wi-Fi so both can be used. */
    fun setCellular(enabled: Boolean) {
        if (enabled && cellularRequest == null) {
            val cb = object : ConnectivityManager.NetworkCallback() {}
            val request = NetworkRequest.Builder()
                .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            runCatching { cm.requestNetwork(request, cb); cellularRequest = cb }
        } else if (!enabled) {
            cellularRequest?.let { runCatching { cm.unregisterNetworkCallback(it) } }
            cellularRequest = null
        }
    }

    private fun publish() {
        val active = cm.activeNetwork
        val list: List<PathInfo>
        val vpn: Boolean
        synchronized(this) {
            vpn = caps.values.any { it.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
            list = caps.entries
                .filterNot { it.value.hasTransport(NetworkCapabilities.TRANSPORT_VPN) }
                .map { (n, c) ->
                    val l = links[n]
                    PathInfo(
                        id = n.toString(),
                        type = when {
                            c.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) -> "Wi-Fi"
                            c.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) -> "Cellular"
                            c.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET) -> "Ethernet"
                            else -> "Other"
                        },
                        iface = l?.interfaceName,
                        addresses = l?.linkAddresses?.mapNotNull { it.address.hostAddress }.orEmpty(),
                        dns = l?.dnsServers?.mapNotNull { it.hostAddress }.orEmpty(),
                        signalDbm = if (Build.VERSION.SDK_INT >= 29)
                            c.signalStrength.takeIf { it != NetworkCapabilities.SIGNAL_STRENGTH_UNSPECIFIED } else null,
                        linkDownKbps = c.linkDownstreamBandwidthKbps,
                        linkUpKbps = c.linkUpstreamBandwidthKbps,
                        validated = c.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                        metered = !c.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
                        isDefault = n == active,
                        sinceElapsed = since[n] ?: 0L,
                        network = n
                    )
                }
                .sortedBy { it.type }
        }
        onChange(list, vpn)
    }
}
