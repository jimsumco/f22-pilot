package com.pqjck.f22

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.Charset

/** Packet: 5A 55, length, command, payload, XOR of everything after the 5A 55. */
class Packet(val cmd: Int, val payload: ByteArray, val checksumOk: Boolean)

object Protocol {
    private val GBK: Charset = Charset.forName("GBK")

    // Everything this app can send on the command port. None of it can move the drone.
    fun whoAreYou() = build(0x04, byteArrayOf(1, 7))
    /** Plain form seen on a sister drone. The wrapped form is from the F11 notes, used only if this gets no answer. */
    fun stillHere(ip: ByteArray) = byteArrayOf(9) + ip
    fun stillHereWrapped(ip: ByteArray) = build(0x09, ip)
    val RESOLUTION = byteArrayOf(0x0F)
    val VERSION = byteArrayOf(0x28, 0x42, 0x47, 0x2C)
    val KEY_FRAME = byteArrayOf(0x27)

    fun build(cmd: Int, payload: ByteArray): ByteArray {
        val body = byteArrayOf((payload.size + 1).toByte(), cmd.toByte()) + payload
        return byteArrayOf(0x5A, 0x55) + body + byteArrayOf(xor(body, 0, body.size))
    }

    private fun xor(b: ByteArray, from: Int, to: Int): Byte {
        var x = 0
        for (i in from until to) x = x xor b[i].toInt()
        return x.toByte()
    }

    private fun findMagic(b: ByteArray, from: Int): Int {
        for (i in from until b.size - 1) if (b[i] == 0x5A.toByte() && b[i + 1] == 0x55.toByte()) return i
        return -1
    }

    fun split(b: ByteArray): List<Packet> {
        val out = ArrayList<Packet>()
        var i = findMagic(b, 0)
        while (i >= 0 && i + 4 < b.size) {
            val n = b[i + 2].toInt() and 0xFF
            val end = i + n + 4
            if (n < 1 || end > b.size) { i = findMagic(b, i + 2); continue }
            out += Packet(b[i + 3].toInt() and 0xFF, b.copyOfRange(i + 4, end - 1), xor(b, i + 2, end - 1) == b[end - 1])
            i = findMagic(b, end)
        }
        return out
    }

    fun text(p: ByteArray) = String(p, GBK).trim('\u0000', '\r', '\n', ' ')
    fun hex(p: ByteArray, max: Int = 80) =
        p.take(max).joinToString(" ") { "%02x".format(it) } + if (p.size > max) " ..." else ""
    fun u8(p: ByteArray, i: Int) = p[i].toInt() and 0xFF
    fun intLE(p: ByteArray, at: Int) = ByteBuffer.wrap(p, at, 4).order(ByteOrder.LITTLE_ENDIAN).int
}
