package com.pqjck.f22

import kotlin.math.abs

class Motion(val distance: Float, val height: Float, val speed: Float) // metres, metres per second

/** The notes don't say which byte comes first, so let the drone's own numbers decide: the wrong order gives absurd ones. */
class MotionReader {
    private var bigVotes = 0L
    fun read(p: ByteArray): Motion? {
        if (p.size < 9 || Protocol.u8(p, 8) == 0x0F) return null
        val little = IntArray(4) { ((Protocol.u8(p, it * 2 + 1) shl 8) or Protocol.u8(p, it * 2)).toShort().toInt() }
        val big = IntArray(4) { ((Protocol.u8(p, it * 2) shl 8) or Protocol.u8(p, it * 2 + 1)).toShort().toInt() }
        val l = little.sumOf { abs(it) }; val b = big.sumOf { abs(it) }
        if (l < b) bigVotes-- else if (b < l) bigVotes++
        val v = if (bigVotes > 0) big else little
        return Motion(maxOf(0f, v[0] / 10f), maxOf(0f, v[1] / 10f), maxOf(0f, v[2] / 10f))
    }
}

class Flight(val startedMs: Long, val seconds: Int, val battery: Int) {
    override fun toString() = "$startedMs,$seconds,$battery"
    companion object {
        fun parse(s: String?): List<Flight> = s.orEmpty().split(";").mapNotNull { f ->
            val c = f.split(","); if (c.size != 3) null else try { Flight(c[0].toLong(), c[1].toInt(), c[2].toInt()) } catch (_: NumberFormatException) { null }
        }
        fun save(f: List<Flight>) = f.joinToString(";")
    }
}

/** Flight timer. The F22 can't tell the app its battery level, so time is the best warning there is. */
class FlightClock(private val speak: (String) -> Unit) {
    var startedMs = 0L
    private val done = HashSet<String>()
    private var lastNag = 0L
    private var nags = 0
    val running get() = startedMs > 0
    fun seconds(now: Long) = if (running) ((now - startedMs) / 1000).toInt() else 0
    fun start(now: Long) { startedMs = now; done.clear(); lastNag = 0; nags = 0 }
    fun stop(now: Long, battery: Int): Flight? {
        if (!running) return null
        val f = Flight(startedMs, seconds(now), battery); startedMs = 0
        return f.takeIf { it.seconds >= 10 }
    }

    private fun once(key: String, words: String) { if (done.add(key)) speak(words) }

    fun tick(now: Long, limitMin: Int, droneOnSec: Int?) {
        if (!running) {
            // The timer is easy to forget. The drone's own clock isn't.
            if (droneOnSec == null || droneOnSec < 60) done.remove("on")
            else if (droneOnSec >= limitMin * 60 + 180) once("on", "The drone has been on for ${droneOnSec / 60} minutes. Its battery may be low.")
            return
        }
        val s = seconds(now); val left = limitMin * 60 - s
        when {
            left <= 0 -> if (now - lastNag >= 30_000 && nags < 8) { lastNag = now; nags++; speak("Time's up. Land now.") }
            left <= 120 -> once("two", "2 minutes left. Start heading back.")
            left <= limitMin * 30 && limitMin >= 6 -> once("half", "Half your flight time is used.")
        }
    }
}

/** Decides when the picture is really gone rather than just late. */
class VideoWatch(private val speak: (String) -> Unit, private val onLost: () -> Unit) {
    private var lost = false
    private var lastSaid = 0L; private var lastSaved = 0L
    fun tick(now: Long, lastFrameMs: Long, flying: Boolean) {
        if (lastFrameMs == 0L || now - lastFrameMs < 3000) { lost = false; return }
        if (!flying) return
        if (!lost) { lost = true; if (now - lastSaved >= 120_000) { lastSaved = now; onLost() } }
        if (now - lastSaid >= 30_000) { lastSaid = now; speak("Video lost. Look up and use the remote.") }
    }
}

object Units {
    fun feet(m: Float) = "%,d ft".format(Math.round(m * 3.28084f))
    fun mph(ms: Float) = "%d mph".format(Math.round(ms * 2.23694f))
    fun time(s: Int) = if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    fun signal(dbm: Int?) = when { dbm == null -> "--"; dbm >= -60 -> "Strong"; dbm >= -70 -> "OK"; dbm >= -80 -> "Weak"; else -> "Very weak" }
}
/** Raw number is tenths of a volt per the notes. Outside what these batteries can be, we don't know what it is. */
fun droneVolts(raw: Int?) = raw?.takeIf { it in 55..90 }?.let { it / 10f }
