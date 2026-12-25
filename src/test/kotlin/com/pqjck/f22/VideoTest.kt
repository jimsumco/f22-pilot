package com.pqjck.f22
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.*

class VideoTest {
    private val dir = File("vid")
    private fun split(b: ByteArray, hevc: Boolean): List<ByteArray> { // independent, simple frame splitter
        val at = (0 until b.size - 4).filter { b[it].toInt() == 0 && b[it + 1].toInt() == 0 && b[it + 2].toInt() == 1 }.map { if (it > 0 && b[it - 1].toInt() == 0) it - 1 else it }
        val out = ArrayList<ByteArray>(); var start = 0; var pic = false
        for (p in at) {
            val h = if (b[p + 2].toInt() == 0) p + 4 else p + 3
            val t = if (hevc) (b[h].toInt() shr 1) and 63 else b[h].toInt() and 31
            val vcl = if (hevc) t < 32 else t in 1..5
            val first = !vcl || b[h + if (hevc) 2 else 1].toInt() and 0x80 != 0
            if (pic && first) { out += b.copyOfRange(start, p); start = p; pic = false }
            if (vcl) pic = true
        }
        return out + b.copyOfRange(start, b.size)
    }
    private fun run(frames: List<ByteArray>, wrap: (ByteArray, Int) -> ByteArray, seed: Long): Pair<List<Frame>, VideoParser> {
        val got = ArrayList<Frame>(); val p = VideoParser { got += it }
        val all = java.io.ByteArrayOutputStream(); frames.forEachIndexed { i, f -> all.write(wrap(f, i)) }
        val b = all.toByteArray(); val r = java.util.Random(seed); var at = 0
        while (at < b.size) { val n = minOf(b.size - at, 1 + r.nextInt(if (seed % 2 == 0L) 1460 else 40000)); p.feed(b.copyOfRange(at, at + n), n); at += n }
        return got to p
    }
    private fun header(size: Int, i: Int, off: Int, add: Int): ByteArray {
        val h = ByteArray(44); java.util.Random(i.toLong()).nextBytes(h); h[0] = 0; h[1] = 0; h[2] = 1; h[3] = 0xA0.toByte()
        h[20] = 0; h[21] = 0; h[22] = 1; h[23] = 0x65 // nasty: looks like a picture inside the header
        if (off >= 0) ByteBuffer.wrap(h).order(ByteOrder.LITTLE_ENDIAN).putInt(4 + off, size + add)
        return h
    }
    @Test fun allStreamShapes() {
        for (name in listOf("264", "265", "264s")) {
            val frames = split(File(dir, "$name.raw").readBytes(), name == "265")
            for ((what, off, add) in listOf(Triple("bare", -2, 0), Triple("header", -1, 0), Triple("size", 8, 0), Triple("sizeplus", 28, 44))) for (seed in 1L..4L) {
                val (got, p) = run(frames, { f, i -> if (off == -2) f else header(f.size, i, off, add) + f }, seed)
                val tag = "$name $what $seed"
                assertTrue("$tag got ${got.size} of ${frames.size}", got.size >= frames.size - 1)
                assertEquals(tag, name == "265", got[0].hevc); assertTrue(tag, got[0].isKey && got[0].config != null)
                assertEquals(tag, off >= 0, p.quickFlush)
                if (p.quickFlush) assertEquals(tag, frames.size, got.size) // last frame arrives without waiting for another
                val keys = got.withIndex().filter { it.value.isKey }.map { it.index }; assertEquals(tag, (0 until got.size step 25).toList(), keys)
                if (seed == 1L) File(dir, "out_${name}_$what.raw").outputStream().use { o -> got.forEach { o.write(it.data) } }
            }
        }
    }
    @Test fun garbageAndCorruption() {
        val r = java.util.Random(5); val p = VideoParser { }
        repeat(300) { val b = ByteArray(r.nextInt(60000)) { if (r.nextInt(3) == 0) 0 else r.nextInt(4).toByte() }; p.feed(b, b.size) }
        val f = split(File(dir, "264.raw").readBytes(), false)
        val (got, _) = run(f, { x, i -> header(x.size, i, 8, 0) + if (i == 40) x.copyOf(x.size / 2) else x }, 2) // a frame cut short
        assertTrue("${got.size}", got.size >= f.size - 3)
    }
    @Test fun motionByteOrder() {
        for (order in listOf(ByteOrder.LITTLE_ENDIAN, ByteOrder.BIG_ENDIAN)) { val m = MotionReader(); var last: Motion? = null
            for (i in 0..600) { val b = ByteBuffer.allocate(9).order(order); b.putShort((i * 2).toShort()).putShort(i.toShort()).putShort((i % 90).toShort()).putShort(-5).put(1); last = m.read(b.array()) }
            assertEquals(60f, last!!.height, .01f) }
    }
    @Test fun packets() {
        assertEquals("5a 55 03 04 01 07 01", Protocol.hex(Protocol.whoAreYou())); val r = java.util.Random(1)
        repeat(200000) { val b = ByteArray(r.nextInt(30)); r.nextBytes(b); if (b.size > 2) { b[0] = 0x5A; b[1] = 0x55 }; Protocol.split(b) }
        val s = DroneSession(java.net.InetAddress.getLoopbackAddress(), java.net.InetAddress.getLoopbackAddress(), DroneState(), {})
        for (cmd in 0..255) for (n in 0..16) { val p = ByteArray(n); r.nextBytes(p); s.handle(Protocol.build(cmd, p)) }
    }
    /** The clock values are the four real ones from the F22's own log, with the time each arrived. */
    @Test fun realClockValues() {
        val real = listOf(0x02ad7adaL, 0x01636de9L, 0x02b394b7L, 0x0322aa37L)
        assertEquals(listOf(44, 23, 45, 52), real.map { (it / 1_000_000).toInt() }); assertEquals(7.3, (real[3] - real[2]) / 1e6, .1) // 17:30:09 to 17:30:17
        val c = DroneClock(); var t = 1_000_000L; var lost = 0
        for (i in 0 until 100) { lost += c.see(real[0] + i * 40_000L, t + i * 40L) }; assertEquals(0, lost); assertEquals(48, c.onForSec); assertTrue(c.behindMs < 5)
        lost = c.see(real[0] + 110 * 40_000L, t + 100 * 40L + 1900); assertEquals(10, lost); assertTrue("${c.behindMs}", c.behindMs in 1400..1600)
        val junk = DroneClock(); val r = java.util.Random(4); for (i in 0 until 200) { junk.see(r.nextLong(), t + i * 40); junk.see(null, t) }; assertNull(junk.onForSec); assertEquals(0, junk.behindMs)
    }
    @Test fun savedVideoIsSmooth() {
        val p = Pace(); val r = java.util.Random(2); var now = 5_000_000L; var last = -1L
        for (i in 0 until 500) { now += r.nextInt(80_000); val us = p.next(70_000_000L + i * 40_000L, now); if (last >= 0) assertEquals(40_000, us - last); last = us }
        val q = Pace(); q.next(null, 0L + 1); assertEquals(40_000L, q.next(null, 40_001L)) // no clock: use arrival times
        assertTrue(p.next(3, now + 40_000) > last) // drone restarted, time must never run backwards
    }
    @Test fun clipHoldsTheLastHalfMinute() {
        val b = ClipBuffer(); fun f(key: Boolean, n: Int = 1000) = Frame(ByteArray(n), key, false, if (key) ByteArray(3) else null)
        b.add(f(false), 0); assertEquals(0, b.copy().size)
        for (i in 0 until 3000) b.add(f(i % 50 == 0), i * 40_000L)
        val c = b.copy(); assertTrue(c[0].frame.isKey); assertTrue("${b.seconds}", b.seconds in 30..32); assertEquals(2999 * 40_000L, c.last().us)
        b.add(f(false), 3000 * 40_000L + 9_000_000); assertEquals(0, b.copy().size) // long gap, and can't start mid-picture
        for (i in 0 until 400) b.add(f(i % 50 == 0, 300_000), 1_000_000_000L + i * 40_000L); assertTrue(b.copy().sumOf { it.frame.data.size } <= 40_000_000); assertTrue(b.copy()[0].frame.isKey)
    }
    @Test fun flightTimer() {
        val said = ArrayList<Pair<Int, String>>(); var t = 1_000_000L; val c = FlightClock { said += ((t - 1_000_000) / 1000).toInt() to it }
        c.start(t); repeat(900 * 4) { t += 250; c.tick(t, 12, null) }
        assertEquals(360 to "Half your flight time is used.", said[0]); assertEquals(600 to "2 minutes left. Start heading back.", said[1]); assertEquals(720 to "Time's up. Land now.", said[2]); assertEquals(750, said[3].first)
        repeat(3600 * 4) { t += 250; c.tick(t, 12, null) }; assertEquals("must give up nagging", 10, said.size)
        assertEquals(4500, c.stop(t, 2)!!.seconds); c.start(t); assertNull("a tap by mistake isn't a flight", c.stop(t + 4000, 1))
        said.clear(); for (s in 0..1500) { t += 1000; c.tick(t, 12, s) }; assertEquals(1, said.size); assertEquals("The drone has been on for 15 minutes. Its battery may be low.", said[0].second)
        val l = listOf(Flight(5, 60, 1), Flight(9, 70, 2)); assertEquals("5,60,1;9,70,2", Flight.save(l)); assertEquals(2, Flight.parse(Flight.save(l) + ";junk;1,2").size)
    }
    @Test fun lostVideo() {
        var said = 0; var saved = 0; val w = VideoWatch({ said++ }, { saved++ }); var t = 1_000_000L; var frame = t
        repeat(100) { t += 250; frame = t; w.tick(t, frame, true) }; repeat(10) { t += 250; w.tick(t, frame, true) }; assertEquals("short stall stays quiet", 0, said)
        repeat(4) { t += 250; w.tick(t, frame, true) }; assertEquals(1, said); assertEquals(1, saved); repeat(120) { t += 250; w.tick(t, frame, true) }; assertEquals(2, said); assertEquals(1, saved)
        frame = t; w.tick(t, frame, true); repeat(20) { t += 250; w.tick(t, frame, true) }; assertEquals("no pile of clips", 1, saved); w.tick(t, 0, true); repeat(20) { t += 250; w.tick(t, frame, false) }; assertEquals(1, saved)
    }
    @Test fun weatherVerdicts() {
        val rise = java.time.LocalDateTime.of(2026, 12, 25, 7, 17); val set = rise.withHour(16).withMinute(40)
        fun w(wind: Double = 5.0, gust: Double = 9.0, t: Double = 60.0, code: Int = 1, wet: Double = 0.0, h: Int = 13, m: Int = 0) = Weather(t, wind, gust, wet, code, rise, set, rise.withHour(h).withMinute(m)).verdict().let { it.first to it.second }
        assertEquals(Weather.Level.GO to "Good to fly", w()); assertEquals("Too windy", w(gust = 22.0).second); assertEquals("Windy, so be careful", w(wind = 14.0).second); assertEquals("Too cold", w(t = 31.0).second); assertEquals("Too hot", w(t = 105.0).second)
        for (c in listOf(45, 61, 73, 80, 86)) assertEquals("Don't fly", w(code = c).second); assertEquals("Don't fly", w(wet = .1).second); assertEquals("It's dark", w(h = 18).second); assertEquals("It's dark", w(h = 6).second); assertEquals("Getting dark", w(h = 16, m = 20).second); assertEquals("Cold, so be careful", w(t = 38.0).second)
        assertTrue(Weather.url(39.5296, -119.8138).contains("latitude=39.53&longitude=-119.81"))
    }
}
