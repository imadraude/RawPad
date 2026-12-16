package dev.ultragamepad

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ProtocolTest {

    @Test
    fun inputStateMatchesRustWireVector() {
        val out = ByteArray(Protocol.INPUT_PACKET_LEN)
        val buttons = Protocol.BTN_DPAD_UP or
            Protocol.BTN_DPAD_LEFT or
            Protocol.BTN_LB or
            Protocol.BTN_A or
            Protocol.BTN_Y
        assertEquals(0x9105, buttons)

        Protocol.encodeInputState(
            seq = 0x1234,
            buttons = buttons,
            lt = 200,
            rt = 255,
            lx = -32768,
            ly = 32767,
            rx = 1234,
            ry = -5678,
            out = out,
        )

        val expected = byteArrayOf(
            0x47, 0x11,
            0x34, 0x12,
            0x05, 0x91.toByte(),
            200.toByte(), 255.toByte(),
            0x00, 0x80.toByte(),
            0xFF.toByte(), 0x7F,
            0xD2.toByte(), 0x04,
            0xD2.toByte(), 0xE9.toByte(),
        )
        assertArrayEquals(expected, out)
    }

    @Test
    fun discoverReqPingDisconnectWireVectors() {
        val req = ByteArray(4)
        Protocol.encodeDiscoverReq(0xBEEF, req)
        assertArrayEquals(
            byteArrayOf(0x47, 0x12, 0xEF.toByte(), 0xBE.toByte()),
            req,
        )

        val ping = ByteArray(6)
        Protocol.encodePing(0x01020304L, ping)
        assertArrayEquals(
            byteArrayOf(0x47, 0x14, 0x04, 0x03, 0x02, 0x01),
            ping,
        )

        val disc = ByteArray(2)
        Protocol.encodeDisconnect(disc)
        assertArrayEquals(byteArrayOf(0x47, 0x16), disc)
    }

    @Test
    fun decodeDiscoverAckAndPongValidAndMalformed() {
        val nameBytes = "ПК-Ігри".toByteArray(Charsets.UTF_8)
        val ackBuf = ByteArray(5 + nameBytes.size)
        ackBuf[0] = 0x47
        ackBuf[1] = 0x13
        ackBuf[2] = 0xEF.toByte()
        ackBuf[3] = 0xBE.toByte()
        ackBuf[4] = nameBytes.size.toByte()
        nameBytes.copyInto(ackBuf, 5)

        val ack = Protocol.decodeDiscoverAck(ackBuf, ackBuf.size)
        assertEquals(Protocol.DiscoverAck(0xBEEF, "ПК-Ігри"), ack)

        // Unsigned 32-bit timestamp > Int.MAX_VALUE
        val highTs = 0xF000_0001L
        val pongBuf = byteArrayOf(
            0x47, 0x15,
            0x01, 0x00, 0x00, 0xF0.toByte(),
        )
        assertEquals(highTs, Protocol.decodePong(pongBuf, pongBuf.size))

        // Malformed cases
        assertNull(Protocol.decodeDiscoverAck(byteArrayOf(0x47, 0x13, 1, 2), 4))
        assertNull(Protocol.decodeDiscoverAck(byteArrayOf(0x47, 0x13, 1, 2, 10, 65), 6))
        assertNull(Protocol.decodeDiscoverAck(byteArrayOf(0x47, 0x13, 1, 2, 49), 5))
        assertNull(
            Protocol.decodeDiscoverAck(
                byteArrayOf(0x47, 0x13, 1, 2, 2, 0xFF.toByte(), 0xFE.toByte()),
                7,
            ),
        )
        assertNull(Protocol.decodeDiscoverAck(byteArrayOf(0x00, 0x13, 1, 2, 0), 5))
        assertNull(Protocol.decodePong(byteArrayOf(0x47, 0x25, 1, 2, 3, 4), 6))
        assertNull(Protocol.decodePong(byteArrayOf(0x47, 0x15, 1, 2, 3), 5))
    }
}
