package com.netfusion.app.tunnel

import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Mirrors server/protocol.go and server/schedule.go. */
const val TYPE_DATA = 1
const val TYPE_PING = 2
const val TYPE_PONG = 3
const val DIR_CLIENT = 1
const val DIR_SERVER = 2
const val HEADER = 17

class Box(key: ByteArray, private val session: Long) {
    private val secret = SecretKeySpec(key, "AES")
    private val sealer = Cipher.getInstance("AES/GCM/NoPadding")
    private val opener = Cipher.getInstance("AES/GCM/NoPadding")

    private fun nonce(dir: Int, counter: Long) =
        GCMParameterSpec(128, ByteBuffer.allocate(12).put(dir.toByte()).putInt(4, 0).putLong(4, counter).array())

    fun seal(dir: Int, type: Int, counter: Long, plain: ByteArray): ByteArray = synchronized(sealer) {
        val header = ByteBuffer.allocate(HEADER).put(type.toByte()).putLong(session).putLong(counter).array()
        sealer.init(Cipher.ENCRYPT_MODE, secret, nonce(dir, counter))
        sealer.updateAAD(header)
        header + sealer.doFinal(plain)
    }

    /** Returns (type, counter, plaintext), or null if the datagram is not authentic. */
    fun open(dir: Int, packet: ByteArray, length: Int): Triple<Int, Long, ByteArray>? = synchronized(opener) {
        if (length < HEADER + 16) return null
        val counter = ByteBuffer.wrap(packet, 9, 8).long
        try {
            opener.init(Cipher.DECRYPT_MODE, secret, nonce(dir, counter))
            opener.updateAAD(packet, 0, HEADER)
            Triple(packet[0].toInt(), counter, opener.doFinal(packet, HEADER, length - HEADER))
        } catch (e: java.security.GeneralSecurityException) {
            null
        }
    }
}

/** Rejects repeated sequence numbers. */
class Window {
    private var max = 0L
    private val seen = LongArray(4096)
    fun accept(seq: Long): Boolean {
        if (max > 4096 && seq < max - 4096) return false
        val slot = (seq % 4096).toInt()
        if (seen[slot] == seq + 1) return false
        seen[slot] = seq + 1
        if (seq > max) max = seq
        return true
    }
}

/** Releases packets in sequence, waiting briefly for gaps. */
class Reorder(private val deliver: (ByteArray) -> Unit) {
    private var next = 0L
    private val held = java.util.TreeMap<Long, ByteArray>()
    private var since = 0L

    @Synchronized fun push(seq: Long, packet: ByteArray, now: Long) {
        if (seq < next) return deliver(packet)
        held[seq] = packet
        drain(now)
    }

    @Synchronized fun drain(now: Long) {
        while (held.isNotEmpty()) {
            if (held.firstKey() == next) {
                deliver(held.pollFirstEntry()!!.value)
                next++
                since = 0
                continue
            }
            if (since == 0L) since = now
            if (now - since < 60 && held.size < 512) return
            next = held.firstKey()
            since = 0
        }
        since = 0
    }
}

open class PathLoad {
    var rtt = 0.0
    private var minRtt = 0.0
    var weight = 1.0
        private set
    var credit = 0.0
    var sent = 0L
    private var mark = 0L
    private var markReceived = 0L
    var lastSeen = 0L

    /** Changes this path's share from measured loss and delay growth. */
    fun adapt(sample: Double, peerReceived: Long) {
        if (sample > 0) {
            rtt = if (rtt == 0.0) sample else rtt * 0.7 + sample * 0.3
            if (minRtt == 0.0 || sample < minRtt) minRtt = sample
        }
        val delta = sent - mark
        if (delta > 20_000 && peerReceived >= markReceived) {
            val lost = 1 - (peerReceived - markReceived).toDouble() / delta
            weight = (weight * if (lost > 0.08 || rtt > 3 * minRtt + 100) 0.75 else 1.15).coerceIn(0.05, 20.0)
            mark = sent
            markReceived = peerReceived
        }
    }
}

object Scheduler {
    const val SMART = 0
    const val GAMING = 1
    const val SPEED = 2
    const val STABILITY = 3

    fun <T : PathLoad> choose(paths: Collection<T>, mode: Int, size: Int, now: Long): List<T> {
        val live = paths.filter { now - it.lastSeen < 4000 }.sortedBy { it.rtt }
        if (live.isEmpty()) return paths.maxByOrNull { it.lastSeen }?.let { listOf(it) }.orEmpty()
        if (live.size == 1 || mode == GAMING) return live.take(1)
        if (mode == STABILITY || (mode == SMART && size < 300)) return live
        var best = live[0]
        var total = 0.0
        for (p in live) {
            p.credit += p.weight
            total += p.weight
            if (p.credit > best.credit) best = p
        }
        best.credit -= total
        return listOf(best)
    }
}
