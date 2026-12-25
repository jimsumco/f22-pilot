package com.pqjck.f22
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaCodec
import java.io.File
import java.net.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w360dp-h740dp-xhdpi")
class AppTest {
    private val lo = InetAddress.getLoopbackAddress()
    @Before fun codec() = ShadowMediaCodec.addDecoder("video/avc", ShadowMediaCodec.CodecConfig(2_000_000, 2_000_000) { i, o -> o.put(i) })
    private fun space(blocks: Int) = org.robolectric.shadows.ShadowStatFs.registerStats(android.os.Environment.getExternalStorageDirectory(), blocks, blocks, blocks)
    private fun idle(ms: Long) = Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(ms))
    private fun live(ms: Long) { var t = 0L; while (t < ms) { Thread.sleep(50); idle(50); t += 50 } }
    private fun log(a: MainActivity) = File(a.filesDir, "f22_log.txt").readText()
    private fun words(v: View): List<String> = if (v.visibility != View.VISIBLE) emptyList() else if (v is TextView) listOf(v.text.toString()) else if (v is IconButton) listOf(v.label) else if (v is ViewGroup) (0 until v.childCount).flatMap { words(v.getChildAt(it)) } else emptyList()
    private fun find(v: View, s: String): View? = if (v.visibility != View.VISIBLE) null else if ((v is TextView && v.text.toString() == s) || (v is IconButton && v.label == s)) v else if (v is ViewGroup) (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it), s) } else null
    private fun tap(a: MainActivity, s: String) { var v: View? = find(a.ui.root, s) ?: error("no '$s' in ${words(a.ui.root)}"); while (v != null && !v.hasOnClickListeners()) v = v.parent as? View; v!!.performClick(); idle(50) }
    private fun draw(v: View) { if (v.visibility == View.VISIBLE && v.width > 0) { if (v !is ViewGroup) v.draw(Canvas(Bitmap.createBitmap(800, 400, Bitmap.Config.ARGB_8888))); if (v is ViewGroup) for (i in 0 until v.childCount) draw(v.getChildAt(i)) } }

    /** Behaves like the F22: header with its own clock, "ok" and "forceI", and nothing else. */
    private inner class FakeF22 { val udp = DatagramSocket(0, lo); val tcp = ServerSocket(0, 9, lo); val sent = java.util.Collections.synchronizedSet(HashSet<String>())
        @Volatile var play = true; @Volatile var off = false
        val frames = ArrayList<ByteArray>().also { l -> val p = VideoParser { f -> l += f.data }; val b = File("vid/264.raw").readBytes(); p.feed(b, b.size) }
        init {
            Thread { val b = ByteArray(99); try { while (true) { val p = DatagramPacket(b, 99); udp.receive(p); val m = Protocol.hex(b.copyOf(p.length)); sent += m; if (off) continue
                val r = (if (m == "27") "forceI" else "ok\u0000").toByteArray(); udp.send(DatagramPacket(r, r.size, p.socketAddress)) } } catch (_: SocketException) { } }.start()
            Thread { try { while (true) { val s = tcp.accept(); Thread { try { s.getInputStream().read(ByteArray(50)); var i = 0
                while (!off) { if (play) { val f = frames[i % frames.size]; val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN); h.putInt(-0x5FFF0000).putInt(1).putInt(0x19000000).putInt(0x400).putInt(f.size).putInt(0).putShort(720).putShort(1280).putInt(0).putLong(60_000_000L + i * 40_000L)
                    s.getOutputStream().write(h.array() + f) }; i++; Thread.sleep(40) }; s.close() } catch (_: Exception) { } }.start() } } catch (_: SocketException) { } }.start() }
        fun link(a: MainActivity) { a.startSession(DroneSession(lo, lo, a.drone, a::log, {}, udp.localPort)); a.startVideo(lo, tcp.localPort) }
        fun close() { off = true; udp.close(); tcp.close() } }

    @Test fun everyScreenBuildsAndDraws() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val s = a.state
        fun check() { a.ui.root.measure(View.MeasureSpec.makeMeasureSpec(720, 1 shl 30), View.MeasureSpec.makeMeasureSpec(1480, 1 shl 30)); a.ui.root.layout(0, 0, 720, 1480); draw(a.ui.root) }
        for (dark in listOf(Theme.LIGHT, Theme.DARK)) { s.set.theme = dark; a.saveSettings(true); assertEquals(dark == Theme.DARK, Palette.dark)
            a.ui.go(Tab.STARTUP); for (i in STEPS.indices) { a.ui.step(i); check() }
            s.set.quick = true; a.ui.show(); check(); s.set.quick = false; a.ui.go(Tab.FLY); check(); a.ui.go(Tab.MORE); check(); for (p in Page.entries) { a.ui.go(Tab.MORE, p); idle(200); check() } }
        for (i in HELP.indices) { s.page = Page.HELP; s.openHelp = i; a.ui.show(); check() }
        a.ui.go(Tab.MORE, Page.SETTINGS); tap(a, "+"); assertEquals(13, s.set.limitMin); tap(a, "Grid lines"); assertTrue(s.set.grid); tap(a, "Record every flight"); assertTrue(s.set.autoRecord)
        a.onBackPressed(); assertNull(s.page); assertFalse(a.isFinishing)
        c.pause().stop().destroy()
        val d = Robolectric.buildActivity(MainActivity::class.java).setup(); assertEquals(13, d.get().state.set.limitMin); assertTrue(d.get().state.set.autoRecord); assertEquals(Theme.DARK, d.get().state.set.theme); d.pause().stop().destroy()
    }

    @Test fun wholeFlight() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val s = a.state; val f = FakeF22()
        a.ui.step(2); live(300); assertEquals(Conn.NONE, s.conn); f.link(a); live(1500)
        assertEquals(Conn.LINKED, s.conn); assertEquals(VideoStatus.PLAYING, s.video); live(1500); assertEquals("moves on by itself", 3, s.step)
        assertEquals(60 + 2, s.droneOnSec!!, 3); assertTrue("${s.behindMs}", s.behindMs < 200); assertTrue("${s.frozenMs}", s.frozenMs < 300)
        a.ui.step(7); tap(a, "Start flight timer"); assertEquals(Tab.FLY, s.tab); live(1200); assertTrue(s.flightSec!! >= 1); println("FLY ${words(a.ui.root)}")
        // still collecting while another tab is open
        a.ui.go(Tab.MORE, Page.FIND); val before = s.clipSec; live(2200); assertTrue(s.clipSec > before); tap(a, "‹  More"); a.ui.go(Tab.FLY)
        a.mode(Mode.FULL); live(300); println("FULL ${words(a.ui.root)}"); a.onBackPressed(); assertEquals(Mode.NORMAL, s.mode); assertFalse(a.isFinishing)
        // picture stops but the link stays
        f.play = false; live(3600); assertEquals("Video lost. Look up and use the remote.", s.warning); println("FROZEN ${words(a.ui.root).take(5)}")
        f.play = true; live(2500); assertTrue("comes back ${s.frozenMs}", s.frozenMs < 500)
        // drone gone entirely
        f.off = true; live(5000); assertEquals(Conn.LOST, s.conn); println("GONE ${words(a.ui.root).take(3)}")
        tap(a, "Stop flight timer"); assertNull(s.flightSec); assertEquals(1, s.flights.size); a.ui.go(Tab.MORE, Page.FLIGHTS); println("FLIGHTS ${words(a.ui.root)}")
        println("SENT ${f.sent}"); assertEquals(setOf("5a 55 03 04 01 07 01", "0f", "28 42 47 2c", "09 7f 00 00 01", "27"), f.sent + "27")
        val l = log(a); println(l.lines().filter { "VIDEO" in it || "SAY" in it || "CLIP" in it || "SAVED" in it || "TEXT" in it || "DECODER" in it }.joinToString("\n") { it.take(170) })
        assertFalse(l, "CRASH" in l); f.close(); c.pause().stop().destroy()
    }
    private fun assertEquals(want: Int, got: Int, by: Int) = assertTrue("$got", kotlin.math.abs(want - got) <= by)

    @Test fun nothingWorksWithoutVideoButNothingBreaks() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); a.ui.go(Tab.FLY)
        for (b in listOf("Photo", "Record", "Save 30 s")) { tap(a, b); assertTrue(a.state.notice, a.state.notice.startsWith("There's no video")) }
        tap(a, "Full screen"); assertEquals(Mode.FULL, a.state.mode); tap(a, "Exit"); assertEquals(Mode.NORMAL, a.state.mode); tap(a, "3"); assertEquals(3, a.state.set.battery)
        a.turned(0); a.turned(90); assertEquals("no video, no full screen", Mode.NORMAL, a.state.mode)
        a.ui.go(Tab.MORE, Page.FIND); a.beep(true); live(1200); a.beep(false); a.shareLog(); a.airspace(); a.wifiSettings()
        a.onPictureInPictureModeChanged(true, a.resources.configuration); live(300); a.onPictureInPictureModeChanged(false, a.resources.configuration); assertEquals(Mode.NORMAL, a.state.mode)
        assertFalse("CRASH" in log(a)); c.pause().stop().destroy()
    }

    private fun caps(internet: Boolean) = org.robolectric.shadows.ShadowNetworkCapabilities.newInstance().also { Shadows.shadowOf(it).addTransportType(1); if (internet) Shadows.shadowOf(it).addCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) }
    private fun links(me: String) = android.net.LinkProperties().apply { val la = Class.forName("android.net.LinkAddress").getConstructor(InetAddress::class.java, Int::class.java).newInstance(InetAddress.getByName(me), 16); javaClass.getMethod("addLinkAddress", la.javaClass).invoke(this, la) }

    @Test fun findsOnlyTheDrone() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val cm = Shadows.shadowOf(a.getSystemService(android.net.ConnectivityManager::class.java))
        val cb = cm.networkCallbacks.single(); val home = org.robolectric.shadows.ShadowNetwork.newInstance(1); val dr = org.robolectric.shadows.ShadowNetwork.newInstance(2); val work = org.robolectric.shadows.ShadowNetwork.newInstance(3)
        cb.onAvailable(home); cb.onCapabilitiesChanged(home, caps(false)); cb.onLinkPropertiesChanged(home, links("192.168.1.20")); live(300); assertEquals(Conn.OTHER_WIFI, a.state.conn)
        cb.onAvailable(work); cb.onCapabilitiesChanged(work, caps(true)); cb.onLinkPropertiesChanged(work, links("172.16.4.9")); live(300); assertFalse("a normal 172.16 network has internet", log(a).contains("listening"))
        // the drone, alongside home WiFi
        cb.onAvailable(dr); cb.onCapabilitiesChanged(dr, caps(false)); cb.onLinkPropertiesChanged(dr, links("172.16.142.153")); live(400); assertTrue(log(a), log(a).contains("listening to 172.16.10.1 from 172.16.142.153")); assertEquals(Conn.WAITING, a.state.conn)
        cb.onCapabilitiesChanged(dr, caps(false)); live(200); assertEquals("signal updates must not restart it", 1, Regex("listening").findAll(log(a)).count())
        cb.onLost(dr); live(300); assertEquals(Conn.OTHER_WIFI, a.state.conn)
        // away and back
        cb.onAvailable(dr); cb.onLinkPropertiesChanged(dr, links("172.16.142.153")); live(200); c.pause().stop(); live(100); assertTrue(cm.networkCallbacks.isEmpty()); c.restart().start().resume(); val again = cm.networkCallbacks.single()
        again.onAvailable(dr); again.onCapabilitiesChanged(dr, caps(false)); again.onLinkPropertiesChanged(dr, links("172.16.142.153")); live(300); assertEquals(3, Regex("listening").findAll(log(a)).count())
        c.pause().stop().destroy()
    }

    @Test fun joinFromInsideTheApp() {
        val p = android.os.PatternMatcher(Connector.ANY_NAME, android.os.PatternMatcher.PATTERN_ADVANCED_GLOB)
        for (n in listOf("Contixo-F22-1a2b", "SJ-GPS-PRO-3c071a", "F22", "contixo f22_5", "7S20")) assertTrue(n, p.match(n)); assertFalse(p.match("")); assertFalse(p.match(".*"))
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val cm = Shadows.shadowOf(a.getSystemService(android.net.ConnectivityManager::class.java)); val dr = org.robolectric.shadows.ShadowNetwork.newInstance(2)
        a.ui.step(2); tap(a, "Connect to the drone"); assertTrue(log(a), "JOIN asked" in log(a)); live(300); assertEquals(Conn.JOINING, a.state.conn); assertEquals(2, cm.networkCallbacks.size)
        val general = cm.networkCallbacks.first(); val join = a.connector.javaClass.getDeclaredField("joined").apply { isAccessible = true }.get(a.connector) as android.net.ConnectivityManager.NetworkCallback
        join.onUnavailable(); live(300); assertEquals(Conn.NONE, a.state.conn)
        a.connect(); val j2 = a.connector.javaClass.getDeclaredField("joined").apply { isAccessible = true }.get(a.connector) as android.net.ConnectivityManager.NetworkCallback
        j2.onAvailable(dr); j2.onCapabilitiesChanged(dr, caps(false)); j2.onLinkPropertiesChanged(dr, links("172.16.142.153")); live(300); assertEquals(Conn.WAITING, a.state.conn)
        // Stays joined while another app is open, and picks up again by itself.
        val n = Regex("listening").findAll(log(a)).count(); c.pause().stop(); live(200); c.restart().start().resume(); live(400); assertEquals(n + 1, Regex("listening").findAll(log(a)).count())
        c.pause().stop().destroy(); assertTrue("gives the phone its WiFi back", cm.networkCallbacks.none { it === j2 })
    }

    @Test fun weatherFromServer() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val body = """{"latitude":39.5,"current":{"time":"2026-12-25T14:15","temperature_2m":47.8,"precipitation":0.00,"weather_code":2,"wind_speed_10m":6.3,"wind_gusts_10m":12.1},"daily":{"time":["2026-12-25"],"sunrise":["2026-12-25T00:01"],"sunset":["2026-12-25T23:59"]}}"""
        val web = ServerSocket(0, 5, lo); Thread { try { while (true) web.accept().use { it.getInputStream().read(ByteArray(2000)); it.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: ${body.length}\r\nConnection: close\r\n\r\n$body".toByteArray()) } } catch (_: Exception) { } }.start()
        a.ui.go(Tab.MORE, Page.WEATHER); a.weatherSource = { _, _ -> "http://127.0.0.1:${web.localPort}/" }
        a.checkWeather(); a.onRequestPermissionsResult(7, arrayOf(""), intArrayOf(-1)); assertTrue(a.state.weatherNote.contains("rough location"))
        Shadows.shadowOf(a.application).grantPermissions(android.Manifest.permission.ACCESS_COARSE_LOCATION)
        val lm = a.getSystemService(android.location.LocationManager::class.java); Shadows.shadowOf(lm).setProviderEnabled("network", true); Shadows.shadowOf(lm).setLastKnownLocation("network", android.location.Location("network").apply { latitude = 39.5; longitude = -119.8; time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos() })
        a.checkWeather(); live(1200); println("WEATHER ${words(a.ui.root)}"); assertNotNull(a.state.weather); web.close()
        a.weatherSource = { _, _ -> "http://127.0.0.1:1/" }; a.checkWeather(); live(800); assertTrue(a.state.weatherNote, a.state.weatherNote.startsWith("Couldn't get the weather")); c.pause().stop().destroy()
    }

    @Test fun recordingAndClipsReachTheGallery() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val s = a.state; val f = FakeF22(); f.link(a); a.ui.go(Tab.FLY); live(1500); assertEquals(VideoStatus.PLAYING, s.video)
        space(0); tap(a, "Record"); assertEquals("Your phone is almost full, so it can't record", s.notice); assertNull(s.recSec); space(1_000_000)
        tap(a, "Record"); live(400); assertNotNull(log(a), s.recSec); assertTrue(find(a.ui.root, "Stop") != null); a.ui.go(Tab.MORE); live(1200); a.ui.go(Tab.FLY); tap(a, "Stop"); assertNull(s.recSec); assertEquals("Video saved. Tap to view", s.notice)
        a.saveClip(); live(1200); assertEquals("Clip saved. Tap to view", s.notice)
        // drone vanishes mid-flight: the last half minute is kept
        a.startFlight(); live(500); f.off = true; live(3800); println(log(a).lines().filter { "SAVED" in it || "CLIP" in it || "SAY" in it || "RECORD" in it }.joinToString("\n")); assertEquals("Saved the last thing it saw. Tap to view", s.notice)
        assertEquals(3, Regex("SAVED ok=true").findAll(log(a)).count()); a.stopFlight()
        android.provider.Settings.System.putInt(a.contentResolver, "accelerometer_rotation", 1); f.close(); c.pause().stop().destroy()
    }
    @Test fun recordEveryFlightAndTurnSideways() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup(); val a = c.get(); val s = a.state; val f = FakeF22(); f.link(a); a.ui.go(Tab.FLY); live(1500); s.set.autoRecord = true; space(1_000_000)
        a.startFlight(); live(300); assertNotNull(s.recSec); a.stopFlight(); assertNull(s.recSec)
        android.provider.Settings.System.putInt(a.contentResolver, "accelerometer_rotation", 1); a.turned(5); a.turned(45); assertEquals(Mode.NORMAL, s.mode); a.turned(-1); a.turned(92); assertEquals(Mode.FULL, s.mode)
        tap(a, "Exit"); a.turned(92); assertEquals("Exit sticks until it's upright again", Mode.NORMAL, s.mode); a.turned(0); a.turned(270); assertEquals(Mode.FULL, s.mode)
        assertTrue(a.onKeyDown(android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent(0, android.view.KeyEvent.KEYCODE_VOLUME_DOWN))); live(200); assertNotNull(s.recSec); s.set.volumeKeys = false; assertFalse(a.onKeyDown(android.view.KeyEvent.KEYCODE_VOLUME_DOWN, android.view.KeyEvent(0, android.view.KeyEvent.KEYCODE_VOLUME_DOWN)))
        f.close(); c.pause().stop().destroy(); assertFalse("CRASH" in log(a))
    }
    @Test fun pictureMovesBetweenTabs() {
        val said = ArrayList<String>(); val d = Decoder(null, { said += it }) { _, _ -> }; val got = ArrayList<Frame>(); val b = File("vid/264.raw").readBytes(); VideoParser { got += it }.feed(b, b.size)
        assertTrue("no screen: frames pass by", got.take(3).all { d.show(it) }); val s1 = android.view.Surface(android.graphics.SurfaceTexture(0)); d.moveTo(s1); assertFalse("needs a full picture first", d.show(got[4])); assertTrue(d.show(got[25])); assertTrue(d.show(got[26]))
        d.moveTo(null); assertTrue(d.show(got[27])); d.moveTo(android.view.Surface(android.graphics.SurfaceTexture(1))); assertFalse(d.show(got[28])); assertTrue(d.show(got[50])); d.stop(); println(said); assertEquals(2, said.count { "started" in it })
    }
}
