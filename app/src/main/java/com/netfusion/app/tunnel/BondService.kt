package com.netfusion.app.tunnel

import android.app.*
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.util.Base64
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.netfusion.app.MainActivity
import com.netfusion.app.core.Mode
import com.netfusion.app.data.Store
import com.netfusion.app.net.PathInfo
import com.netfusion.app.net.PathMonitor
import java.io.FileInputStream
import java.io.FileOutputStream
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong
import kotlin.concurrent.thread
import kotlinx.coroutines.*

enum class Phase { OFF, CONNECTING, ON, RECONNECTING }

data class LinkStat(val type: String, val rttMs: Double, val alive: Boolean, val sent: Long, val received: Long)

/** What the UI shows about the tunnel. Written on the main thread only. */
object Tunnel {
    var phase by mutableStateOf(Phase.OFF)
    var links by mutableStateOf<List<LinkStat>>(emptyList())
    var error by mutableStateOf<String?>(null)
}

/**
 * Sends every IPv4 packet of the phone to the bonding server over all usable networks.
 * IPv6 is routed into the tunnel and dropped, so it cannot leak around it.
 */
class BondService : VpnService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    @Volatile private var session: Session? = null
    private var monitor: PathMonitor? = null
    @Volatile private var networks: List<PathInfo> = emptyList()

    private class Link(val id: Int, val info: PathInfo, val socket: DatagramSocket) : PathLoad() {
        @Volatile var received = 0L
    }

    private inner class Session(val box: Box, val tun: ParcelFileDescriptor, val server: InetSocketAddress) {
        val links = ConcurrentHashMap<String, Link>()
        val counter = AtomicLong()
        private var sequence = 0L
        private val output = FileOutputStream(tun.fileDescriptor)
        private val replay = Window()
        private val dataSeen = Window()
        val reorder = Reorder { packet -> runCatching { output.write(packet) } }
        @Volatile var closed = false
        @Volatile var lastPong = 0L
        private val store = Store(applicationContext)

        @Volatile private var modeNow = readMode()

        private fun readMode() = when (store.mode) {
            Mode.SMART -> Scheduler.SMART
            Mode.GAMING -> Scheduler.GAMING
            Mode.DOWNLOAD -> Scheduler.SPEED
            Mode.STABILITY -> Scheduler.STABILITY
        }

        private fun transmit(link: Link, type: Int, plain: ByteArray) {
            val packet = box.seal(DIR_CLIENT, type, counter.incrementAndGet(), plain)
            link.sent += packet.size
            runCatching { link.socket.send(DatagramPacket(packet, packet.size)) }
        }

        @Synchronized fun sync(current: List<PathInfo>) {
            val ids = current.map { it.id }.toSet()
            links.keys.filter { it !in ids }.forEach { links.remove(it)?.socket?.close() }
            current.filter { !links.containsKey(it.id) }.forEach { info ->
                val socket = DatagramSocket()
                try {
                    check(protect(socket))
                    info.network.bindSocket(socket)
                    socket.connect(server)
                    socket.receiveBufferSize = 4 shl 20
                } catch (e: Exception) {
                    Log.w("NetFusion", "cannot use ${info.type} for the tunnel: $e")
                    socket.close()
                    return@forEach
                }
                Log.i("NetFusion", "path ${info.type} bound, server $server")
                val used = links.values.map { it.id }.toSet()
                val id = (1..250).first { it !in used }
                val link = Link(id, info, socket)
                links[info.id] = link
                thread(name = "nf-rx-$id") { receive(link) }
            }
            setUnderlyingNetworks(current.map { it.network }.toTypedArray())
        }

        private fun receive(link: Link) {
            val buffer = ByteArray(2048)
            val datagram = DatagramPacket(buffer, buffer.size)
            while (!closed && !link.socket.isClosed) {
                try {
                    datagram.length = buffer.size
                    link.socket.receive(datagram)
                    val (type, number, plain) = box.open(DIR_SERVER, buffer, datagram.length) ?: continue
                    if (!synchronized(replay) { replay.accept(number) }) continue
                    val now = SystemClock.elapsedRealtime()
                    link.received += datagram.length
                    link.lastSeen = now
                    if (type == TYPE_PONG && plain.size >= 17) {
                        val b = ByteBuffer.wrap(plain, 1, 16)
                        val stamp = b.long
                        link.adapt((now - stamp).toDouble().coerceAtLeast(1.0), b.long)
                        lastPong = now
                        if (link.received < 500) Log.i("NetFusion", "pong on ${link.info.type}")
                    } else if (type == TYPE_DATA && plain.size > 5) {
                        val seq = ByteBuffer.wrap(plain, 1, 4).int.toLong() and 0xffffffffL
                        if (synchronized(dataSeen) { dataSeen.accept(seq) }) reorder.push(seq, plain.copyOfRange(5, plain.size), now)
                    }
                } catch (e: Exception) {
                    if (link.socket.isClosed) break
                    Thread.sleep(50) // e.g. ICMP unreachable while a network changes
                }
            }
        }

        fun start() {
            thread(name = "nf-tx") {
                val input = FileInputStream(tun.fileDescriptor)
                val buffer = ByteArray(2048)
                while (!closed) {
                    val n = try { input.read(buffer) } catch (e: Exception) { break }
                    if (n <= 0) continue
                    if ((buffer[0].toInt() and 0xf0) != 0x40) continue
                    val chosen = synchronized(this) {
                        Scheduler.choose(links.values, modeNow, n, SystemClock.elapsedRealtime())
                    }
                    if (chosen.isEmpty()) continue
                    val plain = ByteBuffer.allocate(5 + n).put(0).putInt(sequence.toInt()).put(buffer, 0, n).array()
                    sequence++
                    chosen.forEach { plain[0] = it.id.toByte(); transmit(it, TYPE_DATA, plain) }
                }
            }
            thread(name = "nf-ping") {
                var ticks = 0
                while (!closed) {
                    if (ticks % 50 == 0) modeNow = readMode()
                    if (ticks % 50 == 0) links.values.forEach { link ->
                        val ping = ByteBuffer.allocate(21).put(link.id.toByte()).put(modeNow.toByte()).put(1)
                            .putShort(link.rtt.toInt().coerceIn(0, 30000).toShort())
                            .putLong(SystemClock.elapsedRealtime()).putLong(link.received).array()
                        transmit(link, TYPE_PING, ping)
                    }
                    reorder.drain(SystemClock.elapsedRealtime())
                    ticks++
                    Thread.sleep(20)
                }
            }
        }

        fun close() {
            closed = true
            links.values.forEach { it.socket.close() }
            links.clear()
            runCatching { tun.close() }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            shutdown(null)
            return START_NOT_STICKY
        }
        startForegroundNotice()
        if (job == null) job = scope.launch { run() }
        return START_STICKY
    }

    private suspend fun run() {
        Tunnel.phase = Phase.CONNECTING
        Tunnel.error = null
        val account = Account(this)
        val server = account.server ?: return shutdown("No server code")
        monitor = PathMonitor(this) { list, _ ->
            networks = list
            scope.launch(Dispatchers.IO) { session?.sync(list) }
        }.also {
            it.start()
            if (Store(this).bondCellular) it.setCellular(true)
        }
        delay(1500)
        var first = true
        while (true) {
            val current = session
            val now = SystemClock.elapsedRealtime()
            if (current == null || now - current.lastPong > 10_000) {
                if (current != null) Tunnel.phase = Phase.RECONNECTING
                try {
                    connect(account, server)
                    first = false
                } catch (e: CancellationException) {
                    throw e
                } catch (e: ApiError) {
                    if (e.status in listOf(401, 402, 403)) return shutdown(e.message)
                    if (first) return shutdown(e.message)
                    delay(3000)
                } catch (e: Exception) {
                    if (first) return shutdown(e.message ?: "cannot reach the server")
                    delay(3000)
                }
            }
            session?.let { s ->
                Tunnel.links = s.links.values.sortedBy { it.id }.map {
                    LinkStat(it.info.type, it.rtt, SystemClock.elapsedRealtime() - it.lastSeen < 4000, it.sent, it.received)
                }
            }
            delay(1000)
        }
    }

    private suspend fun connect(account: Account, server: ServerCode) {
        val network = networks.firstOrNull { it.isDefault && it.validated }
            ?: networks.firstOrNull { it.validated } ?: networks.firstOrNull()
            ?: throw java.io.IOException("no internet connection")
        val reply = Api(server, account.token, network.network).call("/api/session", org.json.JSONObject())
        val address = withContext(Dispatchers.IO) {
            InetSocketAddress(network.network.getByName(server.host), reply.getInt("port"))
        }
        val builder = Builder().setSession("NetFusion")
            .addAddress(reply.getString("ip"), 32).addRoute("0.0.0.0", 0)
            .addAddress("fd00:6e66::2", 128).addRoute("::", 0)
            .addDnsServer(reply.getString("dns")).setMtu(reply.getInt("mtu"))
            .setBlocking(true)
        // Lets the app measure each network directly, outside the tunnel.
        builder.allowBypass()
        if (Build.VERSION.SDK_INT >= 29) builder.setMetered(false)
        val tun = builder.establish() ?: throw java.io.IOException("VPN permission is missing")
        val key = Base64.decode(reply.getString("key"), Base64.DEFAULT)
        val id = java.lang.Long.parseUnsignedLong(reply.getString("session"), 16)
        session?.close()
        val s = Session(Box(key, id), tun, address)
        session = s
        withContext(Dispatchers.IO) { s.sync(networks) }
        Log.i("NetFusion", "session up, ${s.links.size} link(s), server $address")
        s.start()
        val deadline = SystemClock.elapsedRealtime() + 8000
        while (s.lastPong == 0L && SystemClock.elapsedRealtime() < deadline) delay(100)
        if (s.lastPong == 0L) throw java.io.IOException("server UDP port is not reachable")
        Tunnel.phase = Phase.ON
        Tunnel.error = null
    }

    private fun shutdown(error: String?) {
        job?.cancel()
        job = null
        session?.close()
        session = null
        monitor?.stop()
        monitor = null
        Tunnel.phase = Phase.OFF
        Tunnel.links = emptyList()
        Tunnel.error = error
        @Suppress("DEPRECATION")
        stopForeground(true)
        stopSelf()
    }

    override fun onRevoke() = shutdown(null)

    override fun onDestroy() {
        if (job != null) shutdown(null)
        scope.cancel()
        super.onDestroy()
    }

    private fun startForegroundNotice() {
        val manager = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            manager.createNotificationChannel(NotificationChannel("tunnel", "Tunnel", NotificationManager.IMPORTANCE_LOW))
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, BondService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        @Suppress("DEPRECATION")
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "tunnel") else Notification.Builder(this)
        @Suppress("DEPRECATION")
        val notice = builder.setSmallIcon(android.R.drawable.stat_sys_upload_done).setContentTitle("NetFusion")
            .setContentText("VPN / bonding active").setContentIntent(open).setOngoing(true)
            .addAction(0, "Disconnect", stop).build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notice, ServiceInfo.FOREGROUND_SERVICE_TYPE_SYSTEM_EXEMPTED)
        } else {
            startForeground(1, notice)
        }
    }

    companion object {
        private const val ACTION_STOP = "com.netfusion.app.STOP"
        fun start(context: Context) {
            val intent = Intent(context, BondService::class.java)
            if (Build.VERSION.SDK_INT >= 26) context.startForegroundService(intent) else context.startService(intent)
        }
        fun stop(context: Context) {
            context.startService(Intent(context, BondService::class.java).setAction(ACTION_STOP))
        }
    }
}
