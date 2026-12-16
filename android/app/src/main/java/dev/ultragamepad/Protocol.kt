package dev.ultragamepad

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

object Protocol {
    const val DEFAULT_PORT = 26760
    const val MAGIC: Byte = 0x47
    const val PROTOCOL_VERSION = 1
    const val INPUT_PACKET_LEN = 16
    const val MAX_SERVER_NAME_LEN = 48

    const val MSG_INPUT_STATE: Byte = 0x11
    const val MSG_DISCOVER_REQ: Byte = 0x12
    const val MSG_DISCOVER_ACK: Byte = 0x13
    const val MSG_PING: Byte = 0x14
    const val MSG_PONG: Byte = 0x15
    const val MSG_DISCONNECT: Byte = 0x16

    // 1:1 XInput XUSB_BUTTON bitmask
    const val BTN_DPAD_UP = 0x0001
    const val BTN_DPAD_DOWN = 0x0002
    const val BTN_DPAD_LEFT = 0x0004
    const val BTN_DPAD_RIGHT = 0x0008
    const val BTN_START = 0x0010
    const val BTN_BACK = 0x0020
    const val BTN_L3 = 0x0040
    const val BTN_R3 = 0x0080
    const val BTN_LB = 0x0100
    const val BTN_RB = 0x0200
    const val BTN_A = 0x1000
    const val BTN_B = 0x2000
    const val BTN_X = 0x4000
    const val BTN_Y = 0x8000

    data class DiscoverAck(val nonce: Int, val name: String)

    fun encodeInputState(
        seq: Int,
        buttons: Int,
        lt: Int,
        rt: Int,
        lx: Int,
        ly: Int,
        rx: Int,
        ry: Int,
        out: ByteArray,
    ) {
        out[0] = MAGIC
        out[1] = MSG_INPUT_STATE
        out[2] = (seq and 0xFF).toByte()
        out[3] = ((seq ushr 8) and 0xFF).toByte()
        out[4] = (buttons and 0xFF).toByte()
        out[5] = ((buttons ushr 8) and 0xFF).toByte()
        out[6] = (lt and 0xFF).toByte()
        out[7] = (rt and 0xFF).toByte()
        out[8] = (lx and 0xFF).toByte()
        out[9] = ((lx ushr 8) and 0xFF).toByte()
        out[10] = (ly and 0xFF).toByte()
        out[11] = ((ly ushr 8) and 0xFF).toByte()
        out[12] = (rx and 0xFF).toByte()
        out[13] = ((rx ushr 8) and 0xFF).toByte()
        out[14] = (ry and 0xFF).toByte()
        out[15] = ((ry ushr 8) and 0xFF).toByte()
    }

    fun encodeDiscoverReq(nonce: Int, out: ByteArray) {
        out[0] = MAGIC
        out[1] = MSG_DISCOVER_REQ
        out[2] = (nonce and 0xFF).toByte()
        out[3] = ((nonce ushr 8) and 0xFF).toByte()
    }

    fun encodePing(clientTsMs: Long, out: ByteArray) {
        out[0] = MAGIC
        out[1] = MSG_PING
        out[2] = (clientTsMs and 0xFFL).toByte()
        out[3] = ((clientTsMs ushr 8) and 0xFFL).toByte()
        out[4] = ((clientTsMs ushr 16) and 0xFFL).toByte()
        out[5] = ((clientTsMs ushr 24) and 0xFFL).toByte()
    }

    fun encodeDisconnect(out: ByteArray) {
        out[0] = MAGIC
        out[1] = MSG_DISCONNECT
    }

    fun decodeDiscoverAck(buf: ByteArray, length: Int): DiscoverAck? {
        if (length < 5 || length > buf.size) return null
        if (buf[0] != MAGIC || buf[1] != MSG_DISCOVER_ACK) return null
        val nonce = (buf[2].toInt() and 0xFF) or ((buf[3].toInt() and 0xFF) shl 8)
        val nameLen = buf[4].toInt() and 0xFF
        if (nameLen > MAX_SERVER_NAME_LEN || length != 5 + nameLen) return null
        val name = try {
            Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, 5, nameLen))
                .toString()
        } catch (_: CharacterCodingException) {
            return null
        }
        return DiscoverAck(nonce, name)
    }

    fun decodePong(buf: ByteArray, length: Int): Long? {
        if (length != 6 || length > buf.size) return null
        if (buf[0] != MAGIC || buf[1] != MSG_PONG) return null
        val b0 = buf[2].toLong() and 0xFFL
        val b1 = (buf[3].toLong() and 0xFFL) shl 8
        val b2 = (buf[4].toLong() and 0xFFL) shl 16
        val b3 = (buf[5].toLong() and 0xFFL) shl 24
        return b0 or b1 or b2 or b3
    }
}
