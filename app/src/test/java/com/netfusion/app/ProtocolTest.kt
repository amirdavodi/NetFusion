package com.netfusion.app

import com.netfusion.app.tunnel.*
import org.junit.Assert.*
import org.junit.Test

class ProtocolTest {
    @Test fun matchesTheServerVector() {
        val box = Box(ByteArray(32), 7)
        val packet = box.seal(DIR_CLIENT, TYPE_DATA, 1, "hello".toByteArray())
        assertEquals(
            "0100000000000000070000000000000001f8b9f16da0e7a717631652d7a28c9812589360bd0a",
            packet.joinToString("") { "%02x".format(it) }
        )
        assertArrayEquals("hello".toByteArray(), box.open(DIR_CLIENT, packet, packet.size)!!.third)
        assertNull(box.open(DIR_SERVER, packet, packet.size))
    }

    @Test fun reorderAndReplay() {
        val got = mutableListOf<Int>()
        val r = Reorder { got += it[0].toInt() }
        r.push(1, byteArrayOf(1), 0)
        r.push(0, byteArrayOf(0), 0)
        r.push(3, byteArrayOf(3), 0)
        r.drain(1000)
        r.drain(2000)
        assertEquals(listOf(0, 1, 3), got)
        val w = Window()
        assertTrue(w.accept(0)); assertFalse(w.accept(0))
    }

    @Test fun serverCode() {
        assertNotNull(ServerCode.parse("1.2.3.4:8443#" + "a".repeat(64)))
        assertNull(ServerCode.parse("http://x"))
    }
}
