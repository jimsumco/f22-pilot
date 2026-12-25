package com.pqjck.f22

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class Tab { STARTUP, FLY, MORE }
enum class Page(val title: String) { WEATHER("Flying weather"), MEDIA("Photos and videos"), FLIGHTS("Flights"), FIND("Find my drone"), HELP("Fix a problem"), SETTINGS("Settings") }
enum class Conn { NONE, OTHER_WIFI, JOINING, WAITING, LINKED, LOST }
enum class Mode { NORMAL, FULL, CORNER }
enum class Theme { AUTO, LIGHT, DARK }

class Settings {
    var voice = true; var autoRecord = false; var grid = false; var volumeKeys = true; var bright = true; var corner = true
    var theme = Theme.AUTO; var limitMin = 12; var battery = 1; var quick = false
}

class MediaItem(val uri: android.net.Uri, val video: Boolean, val name: String, val seconds: Int)

/** Everything on screen comes from here. The activity fills it in, the Ui draws it. */
class AppState {
    var tab = Tab.STARTUP; var page: Page? = null; var step = 0; var openHelp = -1
    val ticked = BooleanArray(STEPS.size)
    var mode = Mode.NORMAL
    var conn = Conn.NONE; var video = VideoStatus.CONNECTING
    var frozenMs = 0L; var behindMs = 0L; var signal: Int? = null; var droneOnSec: Int? = null
    var flightSec: Int? = null; var recSec: Int? = null; var clipSec = 0; var stepSec = 0
    var warning = ""; var notice = ""; var readings = ""
    var weather: Weather? = null; var weatherNote = ""
    var flights: List<Flight> = emptyList(); var media: List<MediaItem>? = null
    var beeping = false
    val set = Settings()
}

interface Actions {
    fun connect(); fun wifiSettings(); fun startFlight(); fun stopFlight()
    fun photo(); fun record(); fun saveClip(); fun mode(m: Mode); fun tapNotice()
    fun checkWeather(); fun airspace(); fun openMedia(m: MediaItem); fun thumb(m: MediaItem, into: ImageView); fun loadMedia()
    fun beep(on: Boolean); fun shareLog(); fun clearLog(); fun clearFlights(); fun saveSettings(rebuild: Boolean); fun moved()
}

@SuppressLint("SetTextI18n", "ClickableViewAccessibility")
class Ui(private val c: Context, private val s: AppState, private val act: Actions, val picture: View) {
    val root = col()
    val aspect = AspectBox(c)
    private val bar = col(); private val barTitle = text("", 20f, Color.WHITE, true); private val barText = text("", 15f, Color.WHITE)
    private val videoBox = FrameLayout(c)
    private val grid = GridView3(c); private val flash = View(c)
    private val videoNote = text("", 17f, Color.WHITE)
    private val hud = pill(16f); private val rec = pill(16f); private val warn = pill(20f, Palette.RED); private val zoomPill = pill(16f); private val notice = pill(16f)
    private val side = col(); private val flightPill = pill(17f)
    private val row = row(); private val scroll = ScrollView(c); private val page = col(); private val foot = row(); private val tabs = row()
    private val tabButtons = HashMap<Tab, Button>()
    private lateinit var recButtons: List<IconButton>
    private lateinit var clipButtons: List<IconButton>
    private var live: () -> Unit = {}
    private var clean = false
    private var zoom = 1f; private var panX = 0f; private var panY = 0f

    // ---------- small parts ----------

    private fun dp(v: Int) = (v * c.resources.displayMetrics.density).toInt()
    private fun r(v: Int) = dp(v).toFloat()
    private fun col() = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    private fun row() = LinearLayout(c).apply { gravity = Gravity.CENTER_VERTICAL }
    private fun medium() = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    private fun text(t: String, size: Float, color: Int = Palette.INK, bold: Boolean = false) = TextView(c).apply {
        text = t; textSize = size; setTextColor(color); setLineSpacing(0f, 1.15f); if (bold) typeface = medium()
    }
    private fun pill(size: Float, back: Int = Palette.SHADE) = text("", size, Color.WHITE, true).apply {
        background = box(back, r(10)); setPadding(dp(12), dp(7), dp(12), dp(7)); visibility = View.GONE; gravity = Gravity.CENTER
    }
    private fun button(t: String, fill: Int, ink: Int, tap: () -> Unit) = Button(c, null, 0).apply {
        text = t; textSize = 18f; setTextColor(ink); isAllCaps = false; gravity = Gravity.CENTER; typeface = medium()
        background = tappable(fill, r(14)); minHeight = dp(58); isClickable = true; isFocusable = true
        setPadding(dp(12), dp(8), dp(12), dp(8)); setOnClickListener { tap() }
    }
    private fun main(t: String, tap: () -> Unit) = button(t, Palette.FILL, Color.WHITE, tap)
    private fun plain(t: String, tap: () -> Unit) = button(t, Palette.BUTTON, Palette.INK, tap)
    private fun LinearLayout.put(v: View, top: Int = 0, w: Int = MATCH_PARENT, weight: Float = 0f, left: Int = 0) =
        addView(v, LinearLayout.LayoutParams(w, WRAP_CONTENT, weight).apply { topMargin = dp(top); leftMargin = dp(left) })
    private fun TextView.say(t: String) { if (text.toString() != t) text = t; show(t.isNotEmpty()) }
    private fun View.show(on: Boolean) { val v = if (on) View.VISIBLE else View.GONE; if (visibility != v) visibility = v }
    private fun card() = col().apply { background = box(Palette.CARD, r(14)); setPadding(dp(16), dp(12), dp(14), dp(12)) }

    // ---------- frame ----------

    init {
        root.setBackgroundColor(Palette.PAGE)
        bar.setPadding(dp(20), dp(14), dp(20), dp(16)); bar.put(barTitle); bar.put(barText, 2)
        root.put(bar)
        buildVideo(); root.put(videoBox)
        buildRow(); root.put(row)
        page.setPadding(dp(20), dp(20), dp(20), dp(20))
        scroll.isFillViewport = true; scroll.addView(page)
        root.addView(scroll, LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f))
        foot.setPadding(dp(20), dp(10), dp(20), dp(14)); root.put(foot)
        tabs.setBackgroundColor(Palette.CARD); tabs.setPadding(dp(10), dp(8), dp(10), dp(8))
        for ((i, t) in Tab.entries.withIndex()) {
            val b = button(listOf("Startup", "Fly", "More")[i], Palette.CARD, Palette.SOFT) { go(t) }
            b.textSize = 17f; b.minHeight = dp(52); b.minWidth = 0; b.minimumWidth = 0
            tabButtons[t] = b; tabs.put(b, w = 0, weight = 1f, left = if (i > 0) 6 else 0)
        }
        root.put(tabs)
        show()
    }

    fun go(t: Tab, p: Page? = null) { s.tab = t; s.page = p; s.openHelp = -1; show(); act.moved() }
    fun step(i: Int) { s.step = i.coerceIn(STEPS.indices); s.stepSec = 0; show(); act.moved() }

    /** Goes back one level. False when there is nowhere left to go. */
    fun back(): Boolean = when {
        s.mode == Mode.FULL -> { act.mode(Mode.NORMAL); true }
        s.page != null -> { go(Tab.MORE); true }
        s.tab == Tab.STARTUP && !s.set.quick && s.step > 0 -> { step(s.step - 1); true }
        else -> false
    }

    /** Rebuilds the page. The video above it is left alone. */
    fun show() {
        page.removeAllViews(); foot.removeAllViews(); live = {}
        for ((t, b) in tabButtons) {
            val on = t == s.tab
            b.background = tappable(if (on) Palette.TINT else Palette.CARD, r(14)); b.setTextColor(if (on) Palette.ACCENT else Palette.SOFT); b.isSelected = on
        }
        arrange()
        when {
            s.tab == Tab.STARTUP -> if (s.set.quick) quickList() else stepPage()
            s.tab == Tab.FLY -> flyPage()
            else -> when (s.page) {
                null -> morePage(); Page.WEATHER -> weatherPage(); Page.MEDIA -> mediaPage(); Page.FLIGHTS -> flightsPage()
                Page.FIND -> findPage(); Page.HELP -> helpPage(); Page.SETTINGS -> settingsPage()
            }
        }
        scroll.scrollTo(0, 0)
        update()
    }

    /** Which parts are on screen. The video view itself never moves, so the picture doesn't restart. */
    fun arrange() {
        val n = s.mode == Mode.NORMAL
        bar.show(n); scroll.show(n); foot.show(n && s.tab == Tab.STARTUP); tabs.show(n); row.show(n && s.tab == Tab.FLY); videoBox.show(!n || s.tab == Tab.FLY)
        videoBox.layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, if (n) WRAP_CONTENT else MATCH_PARENT)
        if (n) { clean = false; setZoom(1f, 0f, 0f) }
    }

    fun flash() { flash.alpha = .8f; flash.visibility = View.VISIBLE; flash.animate().alpha(0f).setDuration(220).withEndAction { flash.visibility = View.GONE } }

    // ---------- video ----------

    private fun over(v: View, gravity: Int, w: Int = WRAP_CONTENT, h: Int = WRAP_CONTENT, m: Int = 10) =
        videoBox.addView(v, FrameLayout.LayoutParams(w, h, gravity).apply { setMargins(dp(m), dp(m), dp(m), dp(m)) })

    private fun buildVideo() {
        videoBox.setBackgroundColor(Color.BLACK)
        aspect.addView(picture, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        aspect.addView(grid, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        videoBox.addView(aspect, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        videoNote.gravity = Gravity.CENTER; videoNote.setPadding(dp(24), dp(12), dp(24), dp(12))
        videoBox.addView(videoNote, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT, Gravity.CENTER))
        val left = row(); left.put(hud, w = WRAP_CONTENT); rec.background = box(Palette.RED, r(10)); left.put(rec, w = WRAP_CONTENT, left = 6)
        over(left, Gravity.TOP or Gravity.START)
        over(warn, Gravity.TOP or Gravity.CENTER_HORIZONTAL, m = 52)
        over(zoomPill, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL); zoomPill.setOnClickListener { setZoom(1f, 0f, 0f) }
        over(notice, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL); notice.setOnClickListener { act.tapNotice() }
        over(flightPill, Gravity.BOTTOM or Gravity.START); flightPill.setPadding(dp(18), dp(13), dp(18), dp(13))
        flightPill.setOnClickListener { if (s.flightSec == null) act.startFlight() else act.stopFlight() }
        val w = Color.WHITE; val b = Palette.SHADE
        val fullRec = IconButton(c, Icon.RECORD, "Record", w, b) { act.record() }; val fullClip = IconButton(c, Icon.REWIND, "Save 30 s", w, b) { act.saveClip() }
        side.put(IconButton(c, Icon.PHOTO, "Photo", w, b) { act.photo() }, w = WRAP_CONTENT); side.put(fullRec, 8, WRAP_CONTENT); side.put(fullClip, 8, WRAP_CONTENT)
        side.put(IconButton(c, Icon.SHRINK, "Exit", w, b) { act.mode(Mode.NORMAL) }, 8, WRAP_CONTENT)
        over(side, Gravity.END or Gravity.CENTER_VERTICAL)
        flash.setBackgroundColor(Color.WHITE); flash.visibility = View.GONE; videoBox.addView(flash, FrameLayout.LayoutParams(MATCH_PARENT, 0))
        val ink = Palette.INK
        val rowRec = IconButton(c, Icon.RECORD, "Record", ink, Palette.CARD) { act.record() }; val rowClip = IconButton(c, Icon.REWIND, "Save 30 s", ink, Palette.CARD) { act.saveClip() }
        recButtons = listOf(fullRec, rowRec); clipButtons = listOf(fullClip, rowClip)
        videoBox.setOnTouchListener { _, e -> touch(e) }
    }

    private fun buildRow() {
        row.setPadding(dp(12), dp(10), dp(12), 0)
        val ink = Palette.INK; val k = Palette.CARD
        for ((i, b) in listOf(IconButton(c, Icon.PHOTO, "Photo", ink, k) { act.photo() }, recButtons[1], clipButtons[1],
            IconButton(c, Icon.EXPAND, "Full screen", ink, k) { act.mode(Mode.FULL) }).withIndex()) row.put(b, w = 0, weight = 1f, left = if (i > 0) 6 else 0)
    }

    private val pinch by lazy { ScaleGestureDetector(c, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            val z = (zoom * d.scaleFactor).coerceIn(1f, 4f); val k = z / zoom
            val fx = d.focusX - videoBox.width / 2f; val fy = d.focusY - videoBox.height / 2f
            setZoom(z, (panX - fx) * k + fx, (panY - fy) * k + fy); return true
        }
    }) }
    private val taps by lazy { GestureDetector(c, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true
        override fun onSingleTapConfirmed(e: MotionEvent): Boolean { if (s.mode == Mode.FULL) { clean = !clean; update() }; return true }
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (s.mode != Mode.FULL) act.mode(Mode.FULL)
            else if (zoom > 1f) setZoom(1f, 0f, 0f) else setZoom(2f, videoBox.width / 2f - e.x, videoBox.height / 2f - e.y)
            return true
        }
        override fun onScroll(a: MotionEvent?, b: MotionEvent, dx: Float, dy: Float): Boolean { if (zoom > 1f && s.mode == Mode.FULL) setZoom(zoom, panX - dx, panY - dy); return true }
    }) }
    private fun touch(e: MotionEvent): Boolean {
        if (s.mode == Mode.CORNER) return false
        if (s.mode == Mode.FULL) pinch.onTouchEvent(e)
        taps.onTouchEvent(e); return true
    }

    /** Zooms the picture on screen only. Photos and recordings still get all of it. */
    private fun setZoom(z: Float, x: Float, y: Float) {
        zoom = z
        val mx = maxOf(0f, (aspect.width * z - videoBox.width) / 2); val my = maxOf(0f, (aspect.height * z - videoBox.height) / 2)
        panX = x.coerceIn(-mx, mx); panY = y.coerceIn(-my, my)
        picture.scaleX = z; picture.scaleY = z; picture.translationX = panX; picture.translationY = panY
        zoomPill.say(if (z > 1.02f) "%.1fx".format(z) else "")
    }

    // ---------- live values, four times a second ----------

    private fun delay() = when { s.video != VideoStatus.PLAYING -> "--"; s.frozenMs > 700 -> "Frozen"; s.behindMs > 300 -> "%.1f s late".format(s.behindMs / 1000f); else -> "Smooth" }

    val barColor: Int get() = when (s.conn) {
        Conn.NONE, Conn.OTHER_WIFI, Conn.JOINING -> Palette.GREY
        Conn.LOST -> Palette.RED
        Conn.WAITING -> Palette.AMBER
        Conn.LINKED -> if (s.video == VideoStatus.PLAYING && s.frozenMs < 1500) Palette.GREEN else Palette.AMBER
    }

    fun update() {
        val (title, sub) = when (s.conn) {
            Conn.NONE -> "Not connected" to "Turn on the drone, then connect your phone."
            Conn.OTHER_WIFI -> "Not on the drone's WiFi" to "Turn on the drone, then connect your phone."
            Conn.JOINING -> "Looking for the drone" to "Pick it from the list when it shows up."
            Conn.WAITING -> "Waiting for the drone" to "Close the Contixo app if it's open."
            Conn.LOST -> "Lost contact" to "Look up and use the remote."
            Conn.LINKED -> when {
                s.video != VideoStatus.PLAYING -> "Connected, waiting for video" to "This usually takes a few seconds."
                s.frozenMs > 1500 -> "Video frozen" to "Last picture ${s.frozenMs / 1000} seconds ago."
                else -> "Connected" to listOfNotNull(s.flightSec?.let { "Flying for ${Units.time(it)}." }, "Signal ${Units.signal(s.signal).lowercase()}.".takeIf { s.signal != null }).joinToString(" ").ifEmpty { "Video is live." }
            }
        }
        bar.setBackgroundColor(barColor)
        if (barTitle.text.toString() != title) barTitle.text = title
        if (barText.text.toString() != sub) barText.text = sub
        val full = s.mode == Mode.FULL; val corner = s.mode == Mode.CORNER; val playing = s.video == VideoStatus.PLAYING
        grid.show(s.set.grid && playing && !corner && !clean)
        videoNote.textSize = if (corner) 12f else 17f
        videoNote.say(when {
            playing -> ""
            s.conn == Conn.LINKED && s.video == VideoStatus.UNKNOWN_FORMAT -> "The video is in a format I don't know. Please send the log."
            s.conn == Conn.LINKED -> "Waiting for video"
            s.conn == Conn.LOST -> "Lost contact"
            else -> "Live video shows here once your phone is connected to the drone."
        })
        hud.say(if (!full || clean) "" else listOfNotNull(s.flightSec?.let { "Flight ${Units.time(it)}" } ?: s.droneOnSec?.let { "Drone on ${Units.time(it)}" },
            s.signal?.let { "Signal ${Units.signal(it).lowercase()}" }, delay().takeIf { it.endsWith("late") }?.let { "Video $it" }, s.readings.ifEmpty { null }).joinToString("   "))
        rec.say(if (s.recSec != null && !corner) "\u25CF ${Units.time(s.recSec!!)}" else "")
        warn.textSize = if (full) 20f else 16f
        warn.say(if (corner) "" else s.warning.ifEmpty { if (playing && s.frozenMs > 700) "Video frozen for %.1f s".format(s.frozenMs / 1000f) else "" })
        notice.say(if (corner) "" else s.notice)
        side.show(full && !clean)
        flightPill.say(if (!full || clean) "" else if (s.flightSec == null) "Start flight timer" else "Stop flight timer")
        for (b in recButtons) { b.icon = if (s.recSec != null) Icon.STOP else Icon.RECORD; b.label = if (s.recSec != null) "Stop" else "Record" }
        for (b in clipButtons) b.label = if (s.clipSec in 1..28) "Save ${s.clipSec} s" else "Save 30 s"
        live()
    }

    // ---------- startup ----------

    private fun link(t: String, tap: () -> Unit) = text(t, 16f, Palette.ACCENT, true).apply {
        setPadding(dp(10), dp(12), 0, dp(12)); isClickable = true; isFocusable = true; setOnClickListener { tap() }
    }

    private fun stepPage() {
        val st = STEPS[s.step]
        page.put(row().apply {
            put(text("Step ${s.step + 1} of ${STEPS.size}", 16f, Palette.SOFT), w = 0, weight = 1f)
            put(link("Quick list") { s.set.quick = true; act.saveSettings(false); show() }, w = WRAP_CONTENT)
        }, -8)
        page.put(text(st.title, 30f, bold = true), -4)
        page.put(text(st.body, 20f), 10)
        if (st.sticks != Sticks.NONE) page.put(SticksView(c, st.sticks), 18)
        if (st.kind == Kind.WIFI) connectPart(18)
        if (st.lights.isNotEmpty()) {
            page.put(text("You should see", 16f, Palette.SOFT), 20)
            for (l in st.lights) page.put(row().apply { addView(LampView(c, l)); put(text("${l.name}: ${l.words}", 19f), w = 0, weight = 1f, left = 10) }, 6)
        }
        val tip = text(st.tip.orEmpty(), 17f, Palette.TIP); if (st.tip != null) page.put(tip, 18)
        if (st.kind == Kind.GPS) {
            val wait = text("", 19f, bold = true); page.put(wait, 18)
            val fix = plain("Still blinking?") { go(Tab.MORE, Page.HELP); s.openHelp = 0; show() }; page.put(fix, 12)
            live = { wait.say("Waiting for ${Units.time(s.stepSec)}"); fix.show(s.stepSec >= 300); if (s.stepSec >= 300) tip.say("Five minutes is longer than it should take under open sky.") }
        }
        foot.apply {
            if (s.step > 0) put(plain("Back") { step(s.step - 1) }, w = 0, weight = 1f)
            put(if (st.kind == Kind.FLY) main("Start flight timer") { act.startFlight(); s.step = 0; go(Tab.FLY) } else main("Next") { step(s.step + 1) },
                w = 0, weight = 2f, left = if (s.step > 0) 10 else 0)
        }
    }

    private fun connectPart(top: Int) {
        val connect = main("Connect to the drone") { act.connect() }; page.put(connect, top)
        val other = plain("Use WiFi settings instead") { act.wifiSettings() }; page.put(other, 10)
        val note = text("", 17f, Palette.SOFT); page.put(note, 14)
        val before = live
        live = {
            before()
            val linked = s.conn == Conn.LINKED
            connect.text = when { linked -> "Connected"; s.conn == Conn.JOINING -> "Looking for the drone"; else -> "Connect to the drone" }
            connect.isEnabled = !linked; connect.background = tappable(if (linked) Palette.GREEN else Palette.FILL, r(14)); other.show(!linked)
            note.setTextColor(if (linked) Palette.GOOD else Palette.SOFT)
            note.say(if (linked) "Your phone is talking to the drone." else "Your phone goes back to its normal WiFi when you close this app.")
        }
    }

    private fun quickList() {
        page.put(row().apply {
            put(text("Quick startup", 28f, bold = true), w = 0, weight = 1f)
            put(link("Step by step") { s.set.quick = false; act.saveSettings(false); show() }, w = WRAP_CONTENT)
        }, -6)
        val ticks = ArrayList<TickView>()
        for ((i, st) in STEPS.withIndex()) {
            val t = TickView(c, i + 1); ticks += t
            page.put(row().apply {
                background = tappable(Palette.CARD, r(14)); setPadding(dp(12), dp(10), dp(12), dp(10)); minimumHeight = dp(56)
                addView(t)
                put(col().apply {
                    put(text(st.short, 18f, bold = true))
                    val want = st.lights.joinToString(", ") { "${it.name.lowercase()} ${it.words}" }
                    if (want.isNotEmpty()) put(text(want.replaceFirstChar { it.uppercase() }, 15f, Palette.SOFT), 1)
                }, w = 0, weight = 1f, left = 12)
                isClickable = true; isFocusable = true
                setOnClickListener { if (st.kind == Kind.WIFI && s.conn != Conn.LINKED) act.connect() else { s.ticked[i] = !s.ticked[i]; update() } }
            }, if (i == 0) 10 else 6)
        }
        live = { for ((i, t) in ticks.withIndex()) { val on = if (STEPS[i].kind == Kind.WIFI) s.conn == Conn.LINKED else s.ticked[i]; if (t.done != on) t.done = on } }
        foot.put(main("Start flight timer") { s.ticked.fill(false); act.startFlight(); go(Tab.FLY) })
    }

    // ---------- fly ----------

    private fun flyPage() {
        fun stat(name: String): Pair<View, TextView> { val v = text("--", 24f, bold = true).apply { maxLines = 1 }; return card().apply { put(text(name, 15f, Palette.SOFT)); put(v, 2) } to v }
        val time = stat("Flight time"); val on = stat("Drone on"); val sig = stat("Signal"); val vid = stat("Video")
        for ((i, p) in listOf(time to on, sig to vid).withIndex()) page.put(row().apply { put(p.first.first, w = 0, weight = 1f); put(p.second.first, w = 0, weight = 1f, left = 8) }, if (i > 0) 8 else -4)
        val picker = row(); picker.put(text("Battery", 17f), w = 0, weight = 1f)
        val chips = (1..4).map { n -> plain("$n") { s.set.battery = n; act.saveSettings(false); update() }.apply { minWidth = dp(52); minimumWidth = dp(52); minHeight = dp(48); contentDescription = "Battery $n"; picker.put(this, w = WRAP_CONTENT, left = 6) } }
        page.put(picker, 12)
        val go = main("Start flight timer") { if (s.flightSec == null) act.startFlight() else act.stopFlight() }; page.put(go, 14)
        val under = text("", 16f, Palette.SOFT); page.put(under, 10)
        val more = text("", 17f); page.put(more, 12)
        live = {
            val f = s.flightSec
            time.second.say(if (f != null) Units.time(f) else "0:00"); on.second.say(s.droneOnSec?.let { Units.time(it) } ?: "--")
            sig.second.say(Units.signal(s.signal)); vid.second.say(delay())
            go.text = if (f == null) "Start flight timer" else "Stop flight timer"
            go.background = tappable(if (f == null) Palette.FILL else Palette.GREY, r(14))
            val left = s.set.limitMin * 60 - (f ?: 0)
            under.setTextColor(if (f != null && left <= 120) Palette.WARN else Palette.SOFT)
            under.say(when { f == null -> "It warns you out loud before ${s.set.limitMin} minutes is up. The drone can't report its battery, so the timer is your warning."
                left <= 0 -> "Time's up. Land now."; left <= 120 -> "${Units.time(left)} left. Start heading back."; else -> "${Units.time(left)} left of your ${s.set.limitMin} minutes." })
            picker.show(f == null)
            for ((i, b) in chips.withIndex()) { val sel = i + 1 == s.set.battery; b.background = tappable(if (sel) Palette.TINT else Palette.CARD, r(14)); b.setTextColor(if (sel) Palette.ACCENT else Palette.INK); b.isSelected = sel }
            more.say(s.readings)
        }
    }

    // ---------- more ----------

    private fun morePage() {
        fun item(title: String, sub: String, top: Int = 8, tap: () -> Unit) = page.put(row().apply {
            background = tappable(Palette.CARD, r(14)); setPadding(dp(16), dp(13), dp(16), dp(14)); isClickable = true; isFocusable = true; setOnClickListener { tap() }
            put(col().apply { put(text(title, 19f, bold = true)); put(text(sub, 15f, Palette.SOFT), 1) }, w = 0, weight = 1f)
            put(text("\u203A", 26f, Palette.LINE), w = WRAP_CONTENT, left = 8)
        }, top)
        fun open(p: Page, sub: String, top: Int = 8) = item(p.title, sub, top) { go(Tab.MORE, p) }
        open(Page.WEATHER, "Wind, rain and daylight where you are", -4)
        open(Page.MEDIA, "Everything you've saved from the drone")
        open(Page.FLIGHTS, if (s.flights.isEmpty()) "None yet" else "${count(s.flights.size, "flight")}, ${s.flights.sumOf { it.seconds } / 60} minutes in the air")
        open(Page.FIND, "Follow its WiFi signal if it goes down")
        open(Page.HELP, "Blinking lights, no video, drifting and more")
        open(Page.SETTINGS, "Alerts, recording, theme")
        item("Send the log", "What the app recorded, for fixing bugs") { act.shareLog() }
    }

    private fun count(n: Int, w: String) = if (n == 1) "1 $w" else "$n ${w}s"
    private fun heading(p: Page) {
        page.put(link("\u2039  More") { go(Tab.MORE) }.apply { setPadding(0, dp(8), dp(20), dp(10)) }, -10, WRAP_CONTENT)
        page.put(text(p.title, 28f, bold = true))
    }

    private fun weatherPage() {
        heading(Page.WEATHER)
        val w = s.weather
        if (w == null) page.put(text("Compares the weather where you are with what the F22 can handle. It needs internet, so check before you connect to the drone.", 18f), 10)
        else {
            val (level, head, why) = w.verdict()
            page.put(col().apply {
                background = box(when (level) { Weather.Level.GO -> Palette.GREEN; Weather.Level.CAREFUL -> Palette.AMBER; else -> Palette.RED }, r(14)); setPadding(dp(18), dp(16), dp(18), dp(18))
                put(text(head, 26f, Color.WHITE, true)); put(text(why, 17f, Color.WHITE), 3)
            }, 12)
            page.put(card().apply {
                for ((i, x) in w.rows().withIndex()) put(row().apply { put(text(x.first, 16f, Palette.SOFT), w = 0, weight = 2f); put(text(x.second, 18f, bold = true), w = 0, weight = 3f, left = 8) }, if (i > 0) 10 else 0)
            }, 10)
        }
        val note = text("", 16f, Palette.TIP); page.put(note, 14)
        page.put(main(if (w == null) "Check the weather here" else "Check again") { act.checkWeather() }, 14)
        page.put(plain("Can I fly here? FAA map") { act.airspace() }, 10)
        if (w != null) page.put(text("Weather from Open-Meteo. Limits from the F22 manual.", 14f, Palette.SOFT), 14)
        live = { note.say(s.weatherNote) }
    }

    private fun mediaPage() {
        heading(Page.MEDIA)
        val list = s.media
        if (list == null) { page.put(text("Loading", 18f, Palette.SOFT), 14); act.loadMedia(); return }
        if (list.isEmpty()) { page.put(text("Nothing here yet. Photos, recordings and saved clips from the Fly tab show up here and in your phone's gallery.", 18f), 10); return }
        page.put(text("Tap one to open it. You can share or delete it from there.", 16f, Palette.SOFT), 4)
        for (group in list.chunked(2)) page.put(row().apply {
            gravity = Gravity.TOP
            for (i in 0..1) {
                val m = group.getOrNull(i)
                val cell = FrameLayout(c)
                if (m != null) {
                    val pic = ImageView(c).apply { scaleType = ImageView.ScaleType.CENTER_CROP; background = box(Palette.BUTTON, r(12)); clipToOutline = true }
                    cell.addView(pic, FrameLayout.LayoutParams(MATCH_PARENT, dp(98))); act.thumb(m, pic)
                    if (m.video) cell.addView(text("\u25B6 ${Units.time(m.seconds)}", 13f, Color.WHITE, true).apply { background = box(Palette.SHADE, r(7)); setPadding(dp(7), dp(3), dp(7), dp(3)) },
                        FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.START).apply { setMargins(dp(6), 0, 0, dp(6)) })
                    cell.contentDescription = "${if (m.video) "Video" else "Photo"} ${m.name}"; cell.isClickable = true; cell.isFocusable = true; cell.setOnClickListener { act.openMedia(m) }
                }
                put(cell, w = 0, weight = 1f, left = if (i > 0) 8 else 0)
            }
        }, 8)
    }

    private fun flightsPage() {
        heading(Page.FLIGHTS)
        if (s.flights.isEmpty()) { page.put(text("No flights yet. Tap Start flight timer when you take off, and each flight gets saved here with the battery you used.", 18f), 10); return }
        page.put(card().apply {
            put(text("${count(s.flights.size, "flight")}, ${Units.time(s.flights.sumOf { it.seconds })} in the air", 20f, bold = true))
            for ((b, l) in s.flights.groupBy { it.battery }.toSortedMap()) put(text("Battery $b: ${count(l.size, "flight")}, about ${Units.time(l.sumOf { it.seconds } / l.size)} each", 16f, Palette.SOFT), 4)
        }, 12)
        val day = SimpleDateFormat("EEE, MMM d, h:mm a", Locale.US)
        for (f in s.flights.take(50)) page.put(row().apply {
            put(col().apply { put(text(day.format(Date(f.startedMs)), 17f)); put(text("Battery ${f.battery}", 15f, Palette.SOFT)) }, w = 0, weight = 1f); put(text(Units.time(f.seconds), 20f, bold = true), w = WRAP_CONTENT)
        }, 14)
        var sure = false; lateinit var b: Button
        b = button("Clear flights", Palette.PAGE, Palette.WARN) { if (!sure) { sure = true; b.text = "Tap again to clear them all" } else { act.clearFlights(); show() } }
        page.put(b, 20)
    }

    private fun findPage() {
        heading(Page.FIND)
        page.put(text("This works while the drone's battery still has power. Walk slowly and give it a few seconds to catch up. The bars fill up as you get closer.", 18f), 8)
        val meter = MeterView(c); page.put(meter, 22)
        val word = text("", 26f, bold = true); page.put(word, 14); val sub = text("", 17f, Palette.SOFT); page.put(sub, 2)
        val beep = main("") { act.beep(!s.beeping); update() }; page.put(beep, 18)
        val connect = plain("Connect to the drone") { act.connect() }; page.put(connect, 10)
        page.put(text("If the video cuts out while the flight timer is running, the app saves the last 30 seconds. Look in Photos and videos to see where it was.", 16f, Palette.SOFT), 18)
        live = {
            val d = s.signal
            meter.level = if (d == null) -1f else ((d + 90) / 55f).coerceIn(.04f, 1f)
            word.say(when { d == null -> "No signal"; d >= -42 -> "Right here"; d >= -55 -> "Very close"; d >= -67 -> "Close"; d >= -78 -> "Getting warmer"; else -> "Far away" })
            sub.say(if (d == null) "Connect to the drone, or walk toward where you last saw it." else "$d dBm")
            beep.text = if (s.beeping) "Stop beeping" else "Beep faster as I get closer"; beep.show(d != null || s.beeping); connect.show(d == null)
        }
    }

    private fun helpPage() {
        heading(Page.HELP)
        for ((i, h) in HELP.withIndex()) page.put(card().apply {
            background = tappable(Palette.CARD, r(14))
            put(text(h.question, 18f, bold = true)); if (s.openHelp == i) put(text(h.answer, 17f), 8)
            isClickable = true; isFocusable = true; setOnClickListener { val y = scroll.scrollY; s.openHelp = if (s.openHelp == i) -1 else i; show(); scroll.post { scroll.scrollTo(0, y) } }
        }, if (i == 0) 12 else 8)
    }

    private fun settingsPage() {
        heading(Page.SETTINGS)
        val set = s.set
        fun section(t: String) = page.put(text(t, 16f, Palette.SOFT, true), 22)
        fun toggle(title: String, sub: String, get: () -> Boolean, put: (Boolean) -> Unit) {
            val sw = SwitchView(c).apply { on = get() }
            page.put(row().apply {
                background = tappable(Palette.CARD, r(14)); setPadding(dp(16), dp(12), dp(14), dp(13)); isClickable = true; isFocusable = true
                put(col().apply { put(text(title, 18f, bold = true)); put(text(sub, 15f, Palette.SOFT), 1) }, w = 0, weight = 1f)
                put(sw, w = WRAP_CONTENT, left = 12); describeAsSwitch(this, get)
                setOnClickListener { put(!get()); sw.on = get(); act.saveSettings(false); update() }
            }, 8)
        }
        section("Alerts")
        toggle("Spoken alerts", "Battery time, lost video and low phone battery", { set.voice }) { set.voice = it }
        page.put(card().apply {
            put(text("Flight time per battery", 18f, bold = true)); put(text("The manual says about 18 minutes. Older batteries give less.", 15f, Palette.SOFT), 1)
            val n = text("${set.limitMin} min", 20f, bold = true).apply { gravity = Gravity.CENTER }
            fun change(by: Int) { set.limitMin = (set.limitMin + by).coerceIn(4, 18); n.text = "${set.limitMin} min"; act.saveSettings(false) }
            put(row().apply { put(plain("\u2212") { change(-1) }.apply { contentDescription = "One minute less" }, w = 0, weight = 1f); put(n, w = 0, weight = 1.4f); put(plain("+") { change(1) }.apply { contentDescription = "One minute more" }, w = 0, weight = 1f) }, 10)
        }, 8)
        section("Camera")
        toggle("Record every flight", "Starts and stops with the flight timer", { set.autoRecord }) { set.autoRecord = it }
        toggle("Volume buttons", "In full screen, up takes a photo and down records", { set.volumeKeys }) { set.volumeKeys = it }
        toggle("Grid lines", "Helps line up shots. They don't show in photos", { set.grid }) { set.grid = it }
        section("Screen")
        toggle("Brightest in full screen", "Easier to see in the sun, but uses more battery", { set.bright }) { set.bright = it }
        toggle("Keep video in the corner", "When you switch to another app", { set.corner }) { set.corner = it }
        page.put(card().apply {
            put(text("Theme", 18f, bold = true))
            put(row().apply { for ((i, t) in Theme.entries.withIndex()) { val sel = t == set.theme
                put(button(listOf("Auto", "Light", "Dark")[i], if (sel) Palette.TINT else Palette.BUTTON, if (sel) Palette.ACCENT else Palette.INK) { set.theme = t; act.saveSettings(true) }.apply { textSize = 16f; minHeight = dp(48); isSelected = sel }, w = 0, weight = 1f, left = if (i > 0) 8 else 0) } }, 10)
        }, 8)
        page.put(button("Clear the log", Palette.PAGE, Palette.SOFT) { act.clearLog() }, 18)
    }
}
