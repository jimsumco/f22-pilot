package com.pqjck.f22

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.SocketException
import java.net.SocketTimeoutException
import kotlin.math.roundToInt

/**
 * What the drone has told us. The F22 has only ever answered "ok" and "forceI", so the readings below are
 * expected to stay empty. They are kept because the app shows them by itself if any ever arrive.
 */
class DroneState {
    @Volatile var lastHeardMs = 0L
    @Volatile var droneBattery: Int? = null
    @Volatile var remoteBattery: Int? = null
    @Volatile var gpsSignal: Int? = null
    @Volatile var motion: Motion? = null
}

/** Says hello to the drone, keeps the link alive and notes what it answers. Cannot move it. */
class DroneSession(
    private val droneIp: InetAddress,
    private val myIp: InetAddress,
    private val state: DroneState,
    private val log: (String) -> Unit,
    private val prepare: (DatagramSocket) -> Unit = {},
    private val port: Int = 8080,
    private val clock: () -> Long = System::currentTimeMillis
) : Thread("drone") {
    @Volatile private var running = true
    @Volatile private var socket: DatagramSocket? = null
    private val lastSeen = HashMap<Int, String>()
    private val lastLogged = HashMap<Int, Long>()
    private val textSeen = HashSet<String>()
    private val motionReader = MotionReader()
    @Volatile private var keyFrameWanted = false
    fun askForKeyFrame() { keyFrameWanted = true }

    fun close() { running = false; socket?.close() }

    override fun run() {
        try {
            val s = openSocket()
            socket = s
            s.use { loop(it) }
        } catch (e: Exception) {
            if (running) log("CONNECTION ERROR $e")
        }
    }

    private fun openSocket(): DatagramSocket {
        val s = DatagramSocket(null)
        try { s.bind(InetSocketAddress(8080)) } catch (e: SocketException) {
            s.close()
            return DatagramSocket().also { log("port 8080 busy, using ${it.localPort}"); prepare(it) }
        }
        prepare(s)
        return s
    }

    private fun loop(s: DatagramSocket) {
        s.soTimeout = 200
        val ipBytes = myIp.address
        var wrapped = false
        var probes = 8
        var nextSend = 0L
        var formatSince = clock()
        var heard = false
        var sendError = ""
        val buf = ByteArray(4096)
        log("listening to ${droneIp.hostAddress} from ${myIp.hostAddress}")
        while (running) {
            val now = clock()
            if (now >= nextSend) {
                nextSend = now + 1000
                try {
                    if (probes > 0) { probes--; send(s, Protocol.whoAreYou()) }
                    if (probes == 7) { send(s, Protocol.RESOLUTION); send(s, Protocol.VERSION) }
                    send(s, if (wrapped) Protocol.stillHereWrapped(ipBytes.reversedArray()) else Protocol.stillHere(ipBytes))
                    if (keyFrameWanted) { keyFrameWanted = false; send(s, Protocol.KEY_FRAME) }
                    sendError = ""
                } catch (e: Exception) {
                    if (running && "$e" != sendError) { sendError = "$e"; log("SEND FAILED $e") }
                }
            }
            if (!heard && now - formatSince > 8000) {
                wrapped = !wrapped; formatSince = now; probes = 8
                log("no answer yet, trying the other hello format")
            }
            try {
                val p = DatagramPacket(buf, buf.size)
                s.receive(p)
                if (p.address != droneIp) continue
                heard = true
                handle(buf.copyOf(p.length))
            } catch (_: SocketTimeoutException) {
            } catch (e: java.io.IOException) {
                if (!running) return
                sleep(200)
            }
        }
    }

    private fun send(s: DatagramSocket, b: ByteArray) = s.send(DatagramPacket(b, b.size, droneIp, port))

    fun handle(data: ByteArray) {
        state.lastHeardMs = clock()
        val packets = Protocol.split(data)
        if (packets.isEmpty()) {
            val words = String(data, Charsets.ISO_8859_1).trim { it <= ' ' } // it ends its words with a zero byte
            if (words.isNotEmpty() && words.all { it in ' '..'~' }) {
                if (textSeen.add(words) && textSeen.size < 60) log("TEXT $words")
            } else changed(-1, Protocol.hex(data)) { log("OTHER $it") }
            return
        }
        for (p in packets) {
            if (!p.checksumOk) {
                changed(-2 - p.cmd, Protocol.hex(p.payload)) { log("BAD CHECKSUM cmd=%02x %s".format(p.cmd, it)) }
                continue
            }
            decode(p.cmd, p.payload)
        }
    }

    private inline fun changed(key: Int, value: String, then: (String) -> Unit) {
        if (lastSeen.put(key, value) != value) then(value)
    }

    /** Numbers change constantly, so log each kind at most once a second. */
    private fun logSlow(cmd: Int, line: String) {
        val now = clock()
        if (now - (lastLogged[cmd] ?: 0L) >= 1000) changed(cmd, line) { lastLogged[cmd] = now; log(it) }
    }

    private fun decode(cmd: Int, p: ByteArray) {
        when {
            cmd == 0x00 && p.size >= 2 -> {
                state.droneBattery = Protocol.u8(p, 0); state.remoteBattery = Protocol.u8(p, 1)
                logSlow(cmd, "BATTERY ${Protocol.hex(p)}")
            }
            cmd == 0x01 && p.size >= 9 -> {
                state.gpsSignal = Protocol.u8(p, 8)
                // Whole degrees only, so the log can be shared without giving away an exact spot.
                val lon = Protocol.intLE(p, 0) / 1e7
                val lat = Protocol.intLE(p, 4) / 1e7
                logSlow(cmd, "GPS about lat=${lat.roundToInt()} lon=${lon.roundToInt()} rest=${Protocol.hex(p.copyOfRange(8, p.size))}")
            }
            cmd == 0x02 -> {
                state.motion = motionReader.read(p)
                logSlow(cmd, "MOTION ${Protocol.hex(p)}")
            }
            else -> logSlow(cmd, "PACKET cmd=%02x %s text=%s".format(cmd, Protocol.hex(p), Protocol.text(p)))
        }
    }
}
