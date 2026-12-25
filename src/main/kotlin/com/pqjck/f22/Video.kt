package com.pqjck.f22

import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Build
import android.view.Surface
import java.io.FileDescriptor
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer

/** One picture's worth of compressed video. */
class Frame(val data: ByteArray, val isKey: Boolean, val hevc: Boolean, val config: ByteArray?, val clockUs: Long? = null)

/**
 * Turns the drone's byte stream into frames. Each frame is H.264 or H.265 with normal start codes, usually
 * after a 44 byte header that begins 00 00 01 A0. The A0 can never begin a real unit, so it is a safe marker.
 */
class VideoParser(private val out: (Frame) -> Unit) {
    private var buf = ByteArray(1 shl 18)
    private var len = 0
    private var scan = 0
    private var hevc: Boolean? = null
    private var vps: ByteArray? = null
    private var sps: ByteArray? = null
    private var pps: ByteArray? = null
    private val parts = ArrayList<ByteArray>()
    private var hasPicture = false
    private var hasKey = false
    private var header: ByteArray? = null
    private var sizeField = -1              // which header number holds the frame size, once proven
    private var guesses: List<Int>? = null
    private var agreed = 0
    private val sizesSeen = HashSet<Int>()
    private var frameBytes = 0
    var frames = 0; private set
    val codec get() = when (hevc) { null -> "unknown"; true -> "h265"; else -> "h264" }
    val quickFlush get() = sizeField >= 0

    fun feed(b: ByteArray, n: Int) {
        if (len + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, len + n))
        System.arraycopy(b, 0, buf, len, n); len += n
        parse()
        if (len > 4_000_000) { len = 0; scan = 0; parts.clear() } // not video: never grow without limit
    }

    private fun code(i: Int) = buf[i].toInt() == 0 && buf[i + 1].toInt() == 0 && buf[i + 2].toInt() == 1

    /** buf always starts at a start code (or has none yet); scan is how far we have looked for the next one. */
    private fun parse() {
        while (true) {
            var i = 0
            while (i + 2 < len && !code(i)) i++
            if (i > 0) { drop(i); scan = 0; frameBytes += i }
            if (len < 4) return
            if ((buf[3].toInt() and 0xFF) == 0xA0) {
                if (len < 48) return
                emit(true)
                header = buf.copyOfRange(4, 44); frameBytes = 0
                // Metadata may itself contain 00 00 01, so trust the fixed length when a unit follows it.
                val fixed = code(44) || (buf[44].toInt() == 0 && code(45))
                drop(if (fixed) 44 else 4); scan = 0
                continue
            }
            // With a proven size field the frame can go to the screen now, not when the next one begins.
            if (sizeField >= 0 && header != null) {
                val left = claimed(header!!, sizeField) - frameBytes
                if (left in 5..3_000_000) {
                    if (len < left) return
                    if (len >= left + 3 && !code(left)) { sizeField = -1; guesses = emptyList() }
                    else {
                        var at = 0
                        while (at < left) {
                            var next = at + 3
                            while (next < left && !(next + 2 < left && code(next))) next++
                            unit(at, next); at = next
                        }
                        frameBytes += left; drop(left); scan = 0
                        emit(false); header = null
                        continue
                    }
                }
            }
            // The start of the next picture proves this one is complete, so show it now.
            if (hasPicture && len >= 6 && startsPicture()) emit(false)
            var j = maxOf(3, scan)
            while (j + 2 < len && !code(j)) j++
            if (j + 2 >= len) { scan = maxOf(3, len - 2); return }
            unit(0, j); frameBytes += j
            drop(j); scan = 0
        }
    }

    private fun startsPicture(): Boolean {
        val h = buf[3].toInt() and 0xFF
        if (h and 0x80 != 0) return false
        return if (hevc == true) (h shr 1) >= 32 || buf[5].toInt() and 0x80 != 0
        else (h and 0x1F) !in 1..5 || buf[4].toInt() and 0x80 != 0
    }

    private fun drop(n: Int) { System.arraycopy(buf, n, buf, 0, len - n); len -= n }
    /** Guess number = place in the header, and whether that number also counts the header itself. */
    private fun claimed(h: ByteArray, guess: Int) = Protocol.intLE(h, guess / 3) - when (guess % 3) { 0 -> 0; 1 -> 44; else -> 40 }

    private fun unit(from: Int, to: Int) {
        var end = to
        while (end > from + 4 && buf[end - 1].toInt() == 0) end-- // zero bytes before the next start code
        if (end - from < 5) return
        val h = buf[from + 3].toInt() and 0xFF
        if (h and 0x80 != 0) return
        if (hevc == null) {
            if (h == 0x40 && buf[from + 4].toInt() == 1) hevc = true
            else if (h and 0x1F == 7 && h and 0x60 != 0) hevc = false
            else return // wait for the stream to introduce itself
        }
        val isHevc = hevc!!
        val type = if (isHevc) (h shr 1) and 0x3F else h and 0x1F
        val bytes = byteArrayOf(0) + buf.copyOfRange(from, end)
        val picture = if (isHevc) type < 32 else type in 1..5
        if (picture) {
            val at = from + if (isHevc) 5 else 4
            val firstSlice = at < end && buf[at].toInt() and 0x80 != 0
            if (hasPicture && firstSlice) emit(false)
            hasPicture = true
            if (if (isHevc) type in 16..21 else type == 5) hasKey = true
        } else {
            if (hasPicture) emit(false)
            if (isHevc) when (type) { 32 -> vps = bytes; 33 -> sps = bytes; 34 -> pps = bytes }
            else when (type) { 7 -> sps = bytes; 8 -> pps = bytes }
        }
        parts += bytes
    }

    private fun emit(atHeader: Boolean) {
        if (atHeader) learn()
        if (hasPicture) {
            val all = ByteArray(parts.sumOf { it.size })
            var at = 0
            for (p in parts) { p.copyInto(all, at); at += p.size }
            val s = sps; val p = pps; val v = vps
            val config = if (s == null || p == null) null else if (hevc == true) v?.let { it + s + p } else s + p
            frames++
            // The F22 stamps each header with microseconds since it was switched on.
            val clock = header?.let { java.nio.ByteBuffer.wrap(it, 28, 8).order(java.nio.ByteOrder.LITTLE_ENDIAN).long }
            out(Frame(all, hasKey, hevc == true, config, clock))
            parts.clear()
        }
        hasPicture = false; hasKey = false
    }

    /** Finds which header number always equals the frame size. Used only after 12 agreeing, varied frames. */
    private fun learn() {
        val h = header ?: return
        if (sizeField >= 0 || frameBytes == 0) return
        val now = (0 until 37 * 3).filter { claimed(h, it) == frameBytes }
        guesses = guesses?.intersect(now.toSet())?.toList() ?: now
        sizesSeen += frameBytes; agreed++
        if (guesses!!.isNotEmpty() && agreed >= 12 && sizesSeen.size >= 6) sizeField = guesses!!.first()
    }
}

/**
 * Reads the drone's own clock from the frame headers. It gives how long the drone has been on, which pictures
 * never arrived, and how far behind live we are compared with the best moment so far.
 */
class DroneClock {
    private var last: Long? = null
    private var best: Double? = null
    private var good = 0; private var bad = 0
    var behindMs = 0L; private set
    var onForSec: Int? = null; private set

    /** Returns how many pictures went missing just before this one. */
    fun see(clockUs: Long?, nowMs: Long): Int {
        if (clockUs == null || clockUs < 0) return 0
        val step = last?.let { clockUs - it } ?: 0L
        last = clockUs
        if (step in 10_000..10_000_000) good++ else if (step != 0L) bad++
        if (good < 20 || bad * 10 > good) { best = null; behindMs = 0; onForSec = null; return 0 }
        onForSec = (clockUs / 1_000_000).takeIf { it < 4 * 3600 }?.toInt()
        val d = nowMs - clockUs / 1000.0
        // The best slowly drifts up, because two clocks never run at exactly the same speed.
        val b = best?.let { minOf(d, it + 0.004) } ?: d
        best = b; behindMs = (d - b).toLong()
        return if (step > 60_000) maxOf(0, Math.round(step / 40_000.0).toInt() - 1) else 0
    }
}

/** Times saved video by the drone's clock, so WiFi hiccups don't make recordings stutter. */
class Pace {
    private var lastClock: Long? = null
    private var lastNow = 0L
    private var us = 0L
    fun next(clockUs: Long?, nowUs: Long): Long {
        val before = lastClock
        val step = when {
            lastNow == 0L -> 0L
            clockUs != null && before != null && clockUs - before in 5_000..10_000_000 -> clockUs - before
            else -> (nowUs - lastNow).coerceIn(1_000, 10_000_000)
        }
        lastClock = clockUs; lastNow = nowUs; us += step
        return us
    }
}

/** Always holds the last half minute, so a moment can be saved after it happened. */
class ClipBuffer(private val keepUs: Long = 30_000_000, private val maxBytes: Int = 40_000_000) {
    class Item(val frame: Frame, val us: Long)
    private val q = ArrayDeque<Item>()
    private var bytes = 0

    @Synchronized fun add(f: Frame, us: Long) {
        if (q.isEmpty() && !(f.isKey && f.config != null)) return
        if (q.isNotEmpty() && us - q.last().us > 5_000_000) clear().also { if (!f.isKey) return } // a long gap isn't one clip
        q.addLast(Item(f, us)); bytes += f.data.size
        while (q.size > 1) {
            var next = 1 // only ever drop whole groups, so what's left can still be played
            while (next < q.size && !q[next].frame.isKey) next++
            if (next == q.size) { if (bytes > maxBytes) clear(); return }
            if (us - q[next].us < keepUs && bytes <= maxBytes) return
            repeat(next) { bytes -= q.removeFirst().frame.data.size }
        }
    }
    @Synchronized fun clear() { q.clear(); bytes = 0 }
    @Synchronized fun copy(): List<Item> = q.toList()
    @get:Synchronized val seconds get() = if (q.size < 2) 0 else ((q.last().us - q.first().us) / 1_000_000).toInt()
}

/** Saves the drone's own compressed video straight to MP4, so there is no quality loss and almost no work. */
class Recorder(fd: FileDescriptor, private val width: Int, private val height: Int) {
    private val muxer = MediaMuxer(fd, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private var track = -1
    private var startUs = 0L
    private var lastUs = -1L
    private var closed = false
    @Volatile var frames = 0; private set
    @Volatile var bytes = 0L; private set

    @Synchronized fun add(f: Frame, us: Long) {
        if (closed) return
        if (track < 0) {
            if (!f.isKey || f.config == null) return
            track = muxer.addTrack(format(f, width, height)); muxer.start(); startUs = us
        }
        val t = maxOf(us - startUs, lastUs + 1000); lastUs = t
        val info = MediaCodec.BufferInfo().apply { set(0, f.data.size, t, if (f.isKey) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0) }
        muxer.writeSampleData(track, ByteBuffer.wrap(f.data), info); frames++; bytes += f.data.size
    }

    /** True if there is a playable file. */
    @Synchronized fun finish(): Boolean {
        if (closed) return false
        closed = true
        var ok = frames > 0
        try { if (track >= 0) muxer.stop() } catch (_: Exception) { ok = false }
        try { muxer.release() } catch (_: Exception) { }
        return ok
    }
}

private fun format(f: Frame, w: Int, h: Int): MediaFormat {
    val c = f.config!!
    val m = MediaFormat.createVideoFormat(if (f.hevc) MediaFormat.MIMETYPE_VIDEO_HEVC else MediaFormat.MIMETYPE_VIDEO_AVC, w, h)
    if (f.hevc) m.setByteBuffer("csd-0", ByteBuffer.wrap(c))
    else {
        var i = 4 // second start code divides the two parameter sets
        while (i + 3 < c.size && !(c[i].toInt() == 0 && c[i + 1].toInt() == 0 && c[i + 2].toInt() == 0 && c[i + 3].toInt() == 1)) i++
        m.setByteBuffer("csd-0", ByteBuffer.wrap(c.copyOfRange(0, i))); m.setByteBuffer("csd-1", ByteBuffer.wrap(c.copyOfRange(i, c.size)))
    }
    return m
}

/** Phone's hardware decoder, drawing straight to the screen. Always shows the newest picture and skips late ones. */
class Decoder(private var surface: Surface?, private val log: (String) -> Unit, private val onSize: (Int, Int) -> Unit) {
    private var codec: MediaCodec? = null
    private var drain: Thread? = null
    private var config: ByteArray? = null
    private var waitingForKey = true
    @Volatile private var running = false
    @Volatile private var failed = false
    @Volatile var shown = 0

    /** Moves the picture to another part of the screen, or nowhere. The old place is free to vanish once this returns. */
    @Synchronized fun moveTo(s: Surface?) { if (s !== surface) { stop(); surface = s } }

    /** False means the picture is broken until a new key frame arrives. With nowhere to draw, frames just pass by. */
    @Synchronized fun show(f: Frame): Boolean {
        val surface = surface ?: return true
        if (failed) { stop(); failed = false }
        if (waitingForKey && !f.isKey) return false
        try {
            if (f.isKey && (codec == null || !f.config.contentEquals(config))) { stop(); if (f.config == null) return false; start(f, surface) }
            val c = codec ?: return false
            val i = c.dequeueInputBuffer(if (f.isKey) 500_000 else 60_000)
            if (i < 0) { waitingForKey = true; return false }
            val b = c.getInputBuffer(i)!!
            if (b.capacity() < f.data.size) { c.queueInputBuffer(i, 0, 0, 0, 0); waitingForKey = true; return false }
            b.clear(); b.put(f.data)
            c.queueInputBuffer(i, 0, f.data.size, System.nanoTime() / 1000, 0)
            waitingForKey = false
            return true
        } catch (e: Exception) { log("DECODER $e"); stop(); return false }
    }

    private fun start(f: Frame, surface: Surface) {
        val m = format(f, 1280, 720)
        m.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2_000_000)
        m.setInteger(MediaFormat.KEY_PRIORITY, 0)
        val c = MediaCodec.createDecoderByType(m.getString(MediaFormat.KEY_MIME)!!)
        codec = c
        val low = Build.VERSION.SDK_INT >= 30 && try {
            c.codecInfo.getCapabilitiesForType(m.getString(MediaFormat.KEY_MIME)!!).isFeatureSupported("low-latency")
        } catch (_: Exception) { false }
        if (low) m.setInteger("low-latency", 1)
        c.configure(m, surface, null, 0); c.start()
        config = f.config; running = true
        log("DECODER started ${c.name} low-latency=$low")
        drain = Thread({ drain(c) }, "video-out").apply { start() }
    }

    private fun drain(c: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (running) {
                var i = c.dequeueOutputBuffer(info, 10_000)
                if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { size(c.outputFormat); continue }
                if (i < 0) continue
                while (true) { // already have a newer one? skip this one
                    val next = c.dequeueOutputBuffer(info, 0)
                    if (next == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) { size(c.outputFormat); continue }
                    if (next < 0) break
                    c.releaseOutputBuffer(i, false); i = next
                }
                c.releaseOutputBuffer(i, true); shown++
            }
        } catch (e: Exception) { if (running) { failed = true; log("DECODER OUTPUT $e") } }
    }

    private fun size(m: MediaFormat) {
        val crop = m.containsKey("crop-right") && m.containsKey("crop-bottom")
        val w = if (crop) m.getInteger("crop-right") - m.getInteger("crop-left") + 1 else m.getInteger(MediaFormat.KEY_WIDTH)
        val h = if (crop) m.getInteger("crop-bottom") - m.getInteger("crop-top") + 1 else m.getInteger(MediaFormat.KEY_HEIGHT)
        if (w > 0 && h > 0) onSize(w, h)
    }

    @Synchronized fun stop() {
        running = false
        if (drain != Thread.currentThread()) drain?.join(500)
        try { codec?.stop() } catch (_: Exception) { }
        try { codec?.release() } catch (_: Exception) { }
        codec = null; config = null; waitingForKey = true
    }
}

enum class VideoStatus { CONNECTING, WAITING, PLAYING, UNKNOWN_FORMAT }

/** Fetches live video. The only things it sends are "start/keep the video coming" messages. */
class VideoLink(
    private val ip: InetAddress, private val decoder: Decoder, private val log: (String) -> Unit,
    private val prepare: (Socket) -> Unit, private val askForKeyFrame: () -> Unit,
    private val onStatus: (VideoStatus) -> Unit, private val port: Int = 8888
) : Thread("video") {
    @Volatile private var running = true
    @Volatile private var socket: Socket? = null
    @Volatile var recorder: Recorder? = null
    /** Takes over from recorder at the next full picture, so a long recording can be split without a gap. */
    @Volatile var nextRecorder: Recorder? = null
    @Volatile var onHandover: (Recorder?) -> Unit = {}
    val clip = ClipBuffer()
    @Volatile var lastDataMs = 0L
    @Volatile var lastFrameMs = 0L
    @Volatile var behindMs = 0L
    @Volatile var onForSec: Int? = null
    @Volatile var fps = 0
    @Volatile var missing = 0
    private val clock = DroneClock()
    private val pace = Pace()
    private val recent = ArrayDeque<Long>()
    private var lastError = ""
    private var lastKeyAsk = 0L
    // Seen working on a sister drone. Its last two bytes alone are the F11's documented "start video" command.
    private val keepAlives = listOf(byteArrayOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 0x28, 0x28), byteArrayOf(0x28, 0x28))
    private var kind = 0
    private var empties = 0 // tries in a row that brought nothing

    fun close() { running = false; try { socket?.close() } catch (_: Exception) { }; interrupt() }

    override fun run() {
        try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY) } catch (_: Throwable) { }
        try {
            while (running) {
                onStatus(VideoStatus.CONNECTING)
                try { Socket().use { stream(it) } }
                catch (e: InterruptedException) { break }
                catch (e: Exception) { if (running && "$e" != lastError) { lastError = "$e"; log("VIDEO $e") } }
                if (running) sleep(500)
            }
        } catch (_: InterruptedException) {
        } finally { decoder.stop() }
    }

    private fun stream(s: Socket) {
        socket = s
        if (!running) return
        prepare(s)
        s.tcpNoDelay = true
        s.connect(InetSocketAddress(ip, port), 3000)
        s.soTimeout = 250
        if (empties < 3) log("VIDEO connected, start message ${kind + 1}")
        onStatus(VideoStatus.WAITING)
        var bytes = 0L; var statBytes = 0L
        var statAt = System.currentTimeMillis()
        var nextAlive = 0L; var lastData = statAt
        var statFrames = 0; var statShown = decoder.shown
        val parser = VideoParser { f -> statFrames++; frame(f) }
        val buf = ByteArray(65536)
        val input = s.getInputStream(); val output = s.getOutputStream()
        while (running) {
            val now = System.currentTimeMillis()
            if (now >= nextAlive) { output.write(keepAlives[kind]); output.flush(); nextAlive = now + 1000 }
            val n = try { input.read(buf) } catch (_: SocketTimeoutException) { 0 }
            if (n < 0) { if (bytes > 0 || empties < 3) log("VIDEO closed by drone after $bytes bytes"); if (bytes == 0L) { kind = 1 - kind; empties++ }; return }
            if (n > 0) {
                if (bytes == 0L) { log("VIDEO first bytes ${Protocol.hex(buf.copyOf(minOf(n, 120)), 120)}"); lastError = ""; empties = 0 }
                bytes += n; statBytes += n; lastData = now; lastDataMs = now
                parser.feed(buf, n)
                if (parser.frames == 0 && bytes > 1_000_000 && bytes - n <= 1_000_000) {
                    log("VIDEO not recognised, sample ${Protocol.hex(buf.copyOf(minOf(n, 200)), 200)}"); onStatus(VideoStatus.UNKNOWN_FORMAT)
                }
            } else if (now - lastData > 4000) {
                log("VIDEO silent for 4 seconds after $bytes bytes")
                if (bytes == 0L) kind = 1 - kind
                return
            }
            if (now - statAt >= 10_000) {
                val sec = (now - statAt) / 1000.0
                log("VIDEO %s %.0f fps in, %.0f shown, %.0f kbps, quick=%s, behind=%d ms, missing=%d".format(parser.codec, statFrames / sec, (decoder.shown - statShown) / sec, statBytes * 8 / 1000 / sec, parser.quickFlush, behindMs, missing))
                statAt = now; statBytes = 0; statFrames = 0; statShown = decoder.shown
            }
        }
    }

    private fun ask() {
        val now = System.currentTimeMillis()
        if (now - lastKeyAsk > 1500) { lastKeyAsk = now; askForKeyFrame() }
    }

    private fun frame(f: Frame) {
        val now = System.currentTimeMillis()
        val lost = clock.see(f.clockUs, now)
        missing += lost; behindMs = clock.behindMs; onForSec = clock.onForSec
        if (lost > 0) ask() // a fresh full picture clears up the tearing
        recent.addLast(now); while (now - recent.first() > 2000) recent.removeFirst()
        fps = recent.size / 2
        val us = pace.next(f.clockUs, System.nanoTime() / 1000)
        clip.add(f, us)
        val next = nextRecorder
        if (next != null && f.isKey && f.config != null) { val old = recorder; recorder = next; nextRecorder = null; onHandover(old) }
        try { recorder?.add(f, us) } catch (e: Exception) { log("RECORDING $e"); recorder = null }
        if (decoder.show(f)) { lastFrameMs = now; onStatus(VideoStatus.PLAYING) } else ask()
    }
}
