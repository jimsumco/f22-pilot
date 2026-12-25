package com.pqjck.f22

import android.Manifest
import android.app.Activity
import android.app.PictureInPictureParams
import android.content.ClipData
import android.content.ContentUris
import android.content.ContentValues
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.os.StatFs
import android.os.SystemClock
import android.provider.MediaStore
import android.speech.tts.TextToSpeech
import android.util.Rational
import android.util.Size
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.OrientationEventListener
import android.view.PixelCopy
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.ImageView
import java.io.File
import java.net.InetAddress
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

class MainActivity : Activity(), Actions {
    val state = AppState()
    val drone = DroneState()
    lateinit var ui: Ui
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    lateinit var connector: Connector
    private var session: DroneSession? = null
    private var target: Target? = null
    var video: VideoLink? = null
    private lateinit var surfaceView: SurfaceView
    private var surfaceReady = false
    @Volatile private var videoW = 1280
    @Volatile private var videoH = 720
    private var wasLinked = false
    private var lastLinkedMs = 0L
    private var lastFrameMs = 0L
    private var lastVideo: VideoLink? = null
    private var decoder: Decoder? = null
    private var stepAtMs = 0L

    private class Saving(val recorder: Recorder, val uri: Uri, val fd: ParcelFileDescriptor)
    private var saving: Saving? = null
    private var nextSaving: Saving? = null
    private var recAtMs = 0L; private var partAtMs = 0L

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var warnUntil = 0L; private var noticeUntil = 0L; private var noticeOpens: Uri? = null
    private var tone: ToneGenerator? = null
    private var saidPhoneLow = false
    private val prefs by lazy { getSharedPreferences("f22", MODE_PRIVATE) }
    val flight = FlightClock { speak(it) }
    private val watch = VideoWatch({ speak(it) }, { saveClip("lastseen") })

    // ---------- log ----------

    private val logFile get() = File(filesDir, "f22_log.txt")
    private val stamp = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    fun log(line: String) = synchronized(this) {
        try {
            if (logFile.length() > 2_000_000) logFile.renameTo(File(filesDir, "old_log.txt"))
            logFile.appendText("${stamp.format(Date())} $line\n")
        } catch (_: java.io.IOException) { }
    }

    // ---------- life of the screen ----------

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        val before = Thread.getDefaultUncaughtExceptionHandler()
        if (!catching) Thread.setDefaultUncaughtExceptionHandler { t, e -> log("CRASH in ${t.name}\n${e.stackTraceToString()}"); before?.uncaughtException(t, e) }
        catching = true
        log("=== app 1.0 opened ${Date()} on ${Build.MODEL}, Android ${Build.VERSION.RELEASE} ===")
        loadSettings()
        saved?.let { state.tab = Tab.entries[it.getInt("tab")]; state.step = it.getInt("step"); flight.startedMs = it.getLong("flight") }
        // A flight survives the app being closed by the phone. Anything over an hour old is just a forgotten timer.
        if (!flight.running) prefs.getLong("flying", 0).let { if (it > 0 && System.currentTimeMillis() - it < 3_600_000) flight.startedMs = it }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        connector = Connector(this, main, ::log) { linkChanged() }
        tts = TextToSpeech(this) { ok ->
            ttsReady = ok == TextToSpeech.SUCCESS
            if (!ttsReady) log("VOICE unavailable")
            // Counts as directions, so it lowers any music instead of fighting it.
            else tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
        }
        build()
    }

    private fun build() {
        Palette.dark = when (state.set.theme) { Theme.LIGHT -> false; Theme.DARK -> true
            Theme.AUTO -> resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES }
        surfaceView = SurfaceView(this).apply { holder.addCallback(surfaceWatcher); contentDescription = "Live video" }
        surfaceReady = false
        ui = Ui(this, state, this, surfaceView)
        ui.aspect.ratio = videoW / videoH.toFloat()
        setContentView(ui.root)
        moved(); bars()
    }

    private fun bars() {
        val full = state.mode == Mode.FULL
        window.navigationBarColor = Palette.CARD; window.statusBarColor = ui.barColor
        window.decorView.setBackgroundColor(Palette.PAGE)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (full) View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
            else if (!Palette.dark) View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR else 0
        window.attributes = window.attributes.apply { screenBrightness = if (full && state.set.bright) 1f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
    }

    override fun onConfigurationChanged(c: Configuration) {
        super.onConfigurationChanged(c)
        val night = c.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
        if (state.set.theme == Theme.AUTO && night != Palette.dark && state.mode == Mode.NORMAL) { decoder?.moveTo(null); build() }
    }

    override fun onSaveInstanceState(out: Bundle) {
        super.onSaveInstanceState(out); out.putInt("tab", state.tab.ordinal); out.putInt("step", state.step); out.putLong("flight", flight.startedMs)
    }

    override fun onStart() { super.onStart(); if (tilt.canDetectOrientation()) tilt.enable(); connector.start(); linkChanged(); main.removeCallbacks(ticker); main.post(ticker) }
    override fun onStop() {
        super.onStop(); tilt.disable()
        stopVideo(); stopSession(); connector.stop(); target = null; beep(false); main.removeCallbacks(ticker)
        wasLinked = false; lastFrameMs = 0 // leaving the app isn't losing the drone
        // The clock keeps counting on its own, so a flight in progress is still there on return.
    }
    override fun onDestroy() { connector.leave(); tts?.shutdown(); worker.shutdown(); super.onDestroy() }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() { if (!ui.back()) @Suppress("DEPRECATION") super.onBackPressed() }

    override fun onKeyDown(code: Int, e: KeyEvent): Boolean {
        val shutter = code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN
        if (!shutter || state.mode != Mode.FULL || !state.set.volumeKeys) return super.onKeyDown(code, e)
        if (e.repeatCount == 0) if (code == KeyEvent.KEYCODE_VOLUME_UP) photo() else record()
        return true
    }
    override fun onKeyUp(code: Int, e: KeyEvent): Boolean =
        if ((code == KeyEvent.KEYCODE_VOLUME_UP || code == KeyEvent.KEYCODE_VOLUME_DOWN) && state.mode == Mode.FULL && state.set.volumeKeys) true else super.onKeyUp(code, e)

    /** Turning the phone sideways on the Fly tab opens full screen, as long as the phone's own auto-rotate is on. */
    private var upright = false
    private val tilt by lazy { object : OrientationEventListener(this) { override fun onOrientationChanged(d: Int) = turned(d) } }
    fun turned(degrees: Int) {
        if (degrees < 0) return // lying flat
        if (degrees !in 31..329) { upright = true; return }
        if (!upright || (degrees !in 70..110 && degrees !in 250..290)) return
        upright = false
        val allowed = android.provider.Settings.System.getInt(contentResolver, android.provider.Settings.System.ACCELEROMETER_ROTATION, 0) == 1
        if (allowed && state.tab == Tab.FLY && state.mode == Mode.NORMAL && state.video == VideoStatus.PLAYING) mode(Mode.FULL)
    }

    // ---------- small picture in the corner ----------

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!state.set.corner || state.tab != Tab.FLY || state.video != VideoStatus.PLAYING || !packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        try { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(videoW, videoH)).build()) } catch (e: Exception) { log("CORNER $e") }
    }
    override fun onPictureInPictureModeChanged(on: Boolean, c: Configuration) {
        super.onPictureInPictureModeChanged(on, c)
        if (on) { state.mode = Mode.CORNER; ui.arrange(); ui.update() } else mode(Mode.NORMAL)
    }

    // ---------- connection ----------

    private fun linkChanged() {
        val t = connector.target
        if (t?.network != target?.network || t?.me != target?.me) {
            stopVideo(); stopSession(); target = t
            if (t != null) { log("WIFI drone found, my address ${t.me.hostAddress}, signal ${connector.signal()}"); startSession(DroneSession(t.drone, t.me, drone, ::log, { t.network.bindSocket(it) })); startVideo() }
        }
        if (::ui.isInitialized) tick()
    }

    fun startSession(s: DroneSession) { stopSession(); drone.lastHeardMs = 0; session = s; s.start() }
    private fun stopSession() { session?.close(); session = null }

    override fun connect() {
        if (state.conn == Conn.LINKED) return
        try { connector.join() } catch (e: Exception) { log("JOIN $e"); note("Couldn't open the list. Opening WiFi settings"); wifiSettings() }
    }
    override fun wifiSettings() { open(Intent(android.provider.Settings.ACTION_WIFI_SETTINGS)) }
    private fun open(i: Intent) { try { startActivity(i) } catch (e: Exception) { log("OPEN $e"); note("Your phone couldn't open that") } }

    // ---------- video ----------

    private val surfaceWatcher = object : SurfaceHolder.Callback {
        override fun surfaceCreated(h: SurfaceHolder) { if (h != surfaceView.holder) return; surfaceReady = true; decoder?.moveTo(h.surface) }
        override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, t: Int) { }
        override fun surfaceDestroyed(h: SurfaceHolder) { if (h != surfaceView.holder) return; surfaceReady = false; decoder?.moveTo(null) }
    }

    /** Runs whichever tab is open, so recordings and the last 30 seconds never have a hole in them. */
    fun startVideo(ip: InetAddress? = target?.drone, port: Int = 8888) {
        if (video != null || ip == null) return
        val t = target
        state.video = VideoStatus.CONNECTING
        val d = Decoder(if (surfaceReady) surfaceView.holder.surface else null, ::log) { w, h -> videoW = w; videoH = h; main.post { ui.aspect.ratio = w / h.toFloat() } }
        decoder = d
        video = VideoLink(ip, d, ::log, { t?.network?.bindSocket(it) }, { session?.askForKeyFrame() }, { state.video = it }, port).also { it.start() }
    }

    private fun stopVideo() {
        stopRecording()
        val v = video ?: return
        if (v.clip.seconds > 0) lastVideo = v // its last half minute may be the only clue to where the drone is
        video = null; decoder = null; v.close(); v.join(1200)
        state.video = VideoStatus.CONNECTING
    }

    // ---------- saving ----------

    private fun fileName(kind: String, ext: String) = "F22_${SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())}_$kind.$ext"
    private fun freeBytes() = try { StatFs(Environment.getExternalStorageDirectory().path).availableBytes } catch (_: Exception) { Long.MAX_VALUE }

    private fun newVideo(kind: String): Saving {
        val uri = contentResolver.insert(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName(kind, "mp4")); put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, "Movies/F22 Pilot"); put(MediaStore.MediaColumns.IS_PENDING, 1)
        }) ?: throw java.io.IOException("no space")
        val fd = contentResolver.openFileDescriptor(uri, "rw") ?: throw java.io.IOException("can't open the file")
        return Saving(Recorder(fd.fileDescriptor, videoW, videoH), uri, fd)
    }

    /** Closes the file properly. Returns its address if there's something in it worth keeping. */
    private fun finish(s: Saving): Uri? {
        val ok = s.recorder.finish()
        try { s.fd.close() } catch (_: java.io.IOException) { }
        if (ok) contentResolver.update(s.uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) else contentResolver.delete(s.uri, null, null)
        log("SAVED ok=$ok ${s.recorder.frames} frames, ${s.recorder.bytes / 1000} KB"); state.media = null
        return s.uri.takeIf { ok }
    }

    override fun record() { buzz(); if (saving != null) stopRecording() else startRecording(true) }

    private fun startRecording(tell: Boolean) {
        val v = video
        if (v == null || state.video != VideoStatus.PLAYING) { if (tell) note("There's no video to record yet"); return }
        if (freeBytes() < 300_000_000) { note("Your phone is almost full, so it can't record"); return }
        try { saving = newVideo("video").also { v.recorder = it.recorder } } catch (e: Exception) { log("RECORDING $e"); note("Couldn't start recording"); return }
        v.onHandover = { main.post { handover() } }
        recAtMs = System.currentTimeMillis(); partAtMs = recAtMs; session?.askForKeyFrame(); log("RECORDING started"); tick()
    }

    /** The next part has taken over, so close the last one. */
    private fun handover() { val old = saving ?: return; saving = nextSaving ?: return; nextSaving = null; worker.execute { finish(old) } }

    private fun stopRecording() {
        val s = saving ?: return
        video?.let { it.nextRecorder = null; it.recorder = null }
        val extra = nextSaving; saving = null; nextSaving = null
        extra?.let { finish(it) } // empty unless the handover had just happened
        val uri = finish(s)
        if (uri != null) note("Video saved. Tap to view", uri) else note("Nothing was recorded")
        tick()
    }

    override fun saveClip() { buzz(); saveClip("clip") }
    private fun saveClip(kind: String) {
        if (kind == "lastseen" && saving != null) return // the recording already has it
        val items = (video?.clip?.copy()?.takeIf { it.size >= 10 } ?: lastVideo?.clip?.copy()).orEmpty()
        if (items.size < 10) { if (kind == "clip") note("There's no video to save yet"); return }
        if (kind == "clip") note("Saving the last ${((items.last().us - items.first().us) / 1_000_000).coerceAtLeast(1)} seconds")
        worker.execute {
            val uri = try { val s = newVideo(kind); for (i in items) s.recorder.add(i.frame, i.us); finish(s) } catch (e: Exception) { log("CLIP $e"); null }
            main.post { when { uri == null -> note("Couldn't save the clip"); kind == "clip" -> note("Clip saved. Tap to view", uri); else -> note("Saved the last thing it saw. Tap to view", uri, 15_000) } }
        }
    }

    override fun photo() {
        if (state.video != VideoStatus.PLAYING) { note("There's no video to capture yet"); return }
        buzz(); ui.flash()
        val b = Bitmap.createBitmap(videoW, videoH, Bitmap.Config.ARGB_8888)
        try {
            PixelCopy.request(surfaceView, b, { result ->
                if (result != PixelCopy.SUCCESS) { log("PHOTO failed $result"); note("Couldn't take the photo"); return@request }
                worker.execute {
                    val uri = try {
                        contentResolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, ContentValues().apply {
                            put(MediaStore.MediaColumns.DISPLAY_NAME, fileName("photo", "jpg")); put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
                            put(MediaStore.MediaColumns.RELATIVE_PATH, "Pictures/F22 Pilot")
                        })!!.also { u -> contentResolver.openOutputStream(u)!!.use { b.compress(Bitmap.CompressFormat.JPEG, 95, it) } }
                    } catch (e: Exception) { log("PHOTO $e"); null }
                    state.media = null
                    main.post { if (uri != null) note("Photo saved. Tap to view", uri) else note("Couldn't save the photo") }
                }
            }, main)
        } catch (e: IllegalArgumentException) { log("PHOTO $e"); note("Couldn't take the photo") }
    }

    private fun buzz() { ui.root.performHapticFeedback(if (Build.VERSION.SDK_INT >= 30) HapticFeedbackConstants.CONFIRM else HapticFeedbackConstants.LONG_PRESS) }
    private fun note(s: String, opens: Uri? = null, ms: Long = 5000) { state.notice = s; noticeOpens = opens; noticeUntil = System.currentTimeMillis() + ms
        if (!(state.tab == Tab.FLY)) android.widget.Toast.makeText(this, s, android.widget.Toast.LENGTH_LONG).show(); ui.update() }
    override fun tapNotice() { val u = noticeOpens ?: return; state.notice = ""; view(u, contentResolver.getType(u)) }
    private fun view(u: Uri, type: String?) = open(Intent(Intent.ACTION_VIEW).setDataAndType(u, type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))

    // ---------- photos and videos ----------

    override fun loadMedia() {
        worker.execute {
            val found = ArrayList<Pair<Long, MediaItem>>()
            for ((base, isVideo) in listOf(MediaStore.Images.Media.EXTERNAL_CONTENT_URI to false, MediaStore.Video.Media.EXTERNAL_CONTENT_URI to true)) try {
                val cols = listOfNotNull("_id", "date_added", "_display_name", if (isVideo) "duration" else null).toTypedArray()
                contentResolver.query(base, cols, "relative_path LIKE ?", arrayOf("%F22 Pilot%"), "date_added DESC")?.use { q ->
                    while (q.moveToNext()) found += q.getLong(1) to MediaItem(ContentUris.withAppendedId(base, q.getLong(0)), isVideo, q.getString(2).orEmpty(), if (isVideo) (q.getLong(3) / 1000).toInt() else 0)
                }
            } catch (e: Exception) { log("MEDIA $e") }
            main.post { state.media = found.sortedByDescending { it.first }.take(60).map { it.second }; if (state.page == Page.MEDIA) ui.show() }
        }
    }
    override fun thumb(m: MediaItem, into: ImageView) {
        worker.execute { val b = try { contentResolver.loadThumbnail(m.uri, Size(480, 270), null) } catch (_: Exception) { null }; if (b != null) main.post { into.setImageBitmap(b) } }
    }
    override fun openMedia(m: MediaItem) = view(m.uri, if (m.video) "video/mp4" else "image/jpeg")

    // ---------- flights and alerts ----------

    override fun startFlight() {
        if (flight.running) return
        val now = System.currentTimeMillis(); flight.start(now); prefs.edit().putLong("flying", now).apply(); log("FLIGHT started, battery ${state.set.battery}"); buzz()
        if (state.set.autoRecord && saving == null) startRecording(false)
        tick()
    }
    override fun stopFlight() { buzz(); endFlight(System.currentTimeMillis()) }
    private fun endFlight(at: Long) {
        val f = flight.stop(at, state.set.battery); lastFrameMs = 0
        prefs.edit().remove("flying").apply(); log("FLIGHT stopped ${f?.seconds}")
        if (f != null) { state.flights = (listOf(f) + state.flights).take(300); prefs.edit().putString("flights2", Flight.save(state.flights)).apply(); note("Flight saved: ${Units.time(f.seconds)}") }
        if (state.set.autoRecord && saving != null) stopRecording()
        ui.update()
    }
    override fun clearFlights() { state.flights = emptyList(); prefs.edit().remove("flights2").apply() }

    private fun speak(s: String) {
        log("SAY $s"); state.warning = s; warnUntil = System.currentTimeMillis() + 7000
        if (state.set.voice && ttsReady) tts?.speak(s, TextToSpeech.QUEUE_ADD, null, "f22")
    }

    override fun beep(on: Boolean) {
        if (on == state.beeping) return
        state.beeping = on; main.removeCallbacks(beeper)
        if (on) { tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 90) } catch (_: RuntimeException) { null }; main.post(beeper) } else { tone?.release(); tone = null }
    }
    private val beeper = object : Runnable { override fun run() {
        if (!state.beeping) return
        val d = state.signal; if (d != null) tone?.startTone(ToneGenerator.TONE_PROP_BEEP, 60)
        main.postDelayed(this, if (d == null) 500L else (120 + (-d - 35).coerceIn(0, 55) * 24).toLong())
    } }

    // ---------- weather ----------

    override fun checkWeather() {
        if (checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) { requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION), 7); return }
        weatherNote("Finding where you are")
        val lm = getSystemService(LocationManager::class.java)!!
        val names = try { lm.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER } } catch (_: SecurityException) { emptyList() }
        val name = listOf("fused", LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER).firstOrNull { it in names }
        val last = (names + LocationManager.PASSIVE_PROVIDER).mapNotNull { try { lm.getLastKnownLocation(it) } catch (_: Exception) { null } }.maxByOrNull { it.elapsedRealtimeNanos }
        val fresh = last != null && SystemClock.elapsedRealtimeNanos() - last.elapsedRealtimeNanos < 3_600_000_000_000L
        if (fresh) { fetchWeather(last!!); return }
        if (name == null) { weatherNote("Turn on Location on your phone, then try again."); return }
        var done = false
        fun got(l: Location?) { if (done) return; done = true; val use = l ?: last; if (use != null) fetchWeather(use) else weatherNote("Couldn't find where you are. Try again outside.") }
        try {
            if (Build.VERSION.SDK_INT >= 30) lm.getCurrentLocation(name, null, mainExecutor) { got(it) }
            else @Suppress("DEPRECATION") lm.requestSingleUpdate(name, object : LocationListener { // spelled out in full because Android 10 needs every part
                override fun onLocationChanged(l: Location) = got(l)
                override fun onProviderEnabled(p: String) { }
                override fun onProviderDisabled(p: String) = got(null)
                @Deprecated("Deprecated in Java") override fun onStatusChanged(p: String?, s: Int, b: Bundle?) { }
            }, Looper.getMainLooper())
        } catch (e: Exception) { log("LOCATION $e"); got(null) }
        main.postDelayed({ got(null) }, 15_000)
    }
    override fun onRequestPermissionsResult(code: Int, p: Array<out String>, r: IntArray) {
        if (code == 7) if (r.firstOrNull() == PackageManager.PERMISSION_GRANTED) checkWeather() else weatherNote("The weather needs your rough location. You can allow it in your phone's settings for this app.")
    }
    private fun weatherNote(s: String) { state.weatherNote = s; ui.update() }
    var weatherSource: (Double, Double) -> String = Weather::url
    private fun fetchWeather(l: Location) {
        weatherNote("Checking the weather"); val url = weatherSource(l.latitude, l.longitude)
        Thread {
            val w = try { Weather.fetch(url) } catch (e: Exception) { log("WEATHER $e"); null }
            main.post { if (w == null) weatherNote("Couldn't get the weather. It needs internet, so try before you connect to the drone.") else { state.weather = w; state.weatherNote = ""; if (state.page == Page.WEATHER) ui.show() } }
        }.start()
    }
    override fun airspace() = open(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.faa.gov/uas/getting_started/b4ufly")))

    // ---------- settings and log ----------

    private fun loadSettings() = state.set.run {
        voice = prefs.getBoolean("voice", true); autoRecord = prefs.getBoolean("autoRecord", false); grid = prefs.getBoolean("grid", false); volumeKeys = prefs.getBoolean("volumeKeys", true)
        bright = prefs.getBoolean("bright", true); corner = prefs.getBoolean("corner", true); quick = prefs.getBoolean("quick", false); limitMin = prefs.getInt("limitMin", 12).coerceIn(4, 18); battery = prefs.getInt("battery", 1).coerceIn(1, 4)
        theme = Theme.entries.getOrElse(prefs.getInt("theme", 0)) { Theme.AUTO }; state.flights = Flight.parse(prefs.getString("flights2", ""))
    }
    override fun saveSettings(rebuild: Boolean) {
        state.set.run { prefs.edit().putBoolean("voice", voice).putBoolean("autoRecord", autoRecord).putBoolean("grid", grid).putBoolean("volumeKeys", volumeKeys).putBoolean("bright", bright)
            .putBoolean("corner", corner).putBoolean("quick", quick).putInt("limitMin", limitMin).putInt("battery", battery).putInt("theme", theme.ordinal).apply() }
        if (rebuild) { decoder?.moveTo(null); build() }
    }

    override fun shareLog() {
        try {
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, "f22_log.txt"); put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            }) ?: throw java.io.IOException("no space")
            contentResolver.openOutputStream(uri)!!.use { out -> synchronized(this) { for (f in listOf(File(filesDir, "old_log.txt"), logFile)) if (f.exists()) f.inputStream().use { it.copyTo(out) } } }
            open(Intent.createChooser(Intent(Intent.ACTION_SEND).apply { type = "text/plain"; putExtra(Intent.EXTRA_STREAM, uri); clipData = ClipData.newRawUri("log", uri); addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION) }, "Send the log"))
        } catch (e: Exception) { log("SHARE $e"); note("Couldn't save the log") }
    }
    override fun clearLog() { synchronized(this) { logFile.delete(); File(filesDir, "old_log.txt").delete() }; note("Log cleared") }

    // ---------- screen ----------

    override fun mode(m: Mode) {
        state.mode = m
        requestedOrientation = if (m == Mode.FULL) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        if (m != Mode.NORMAL) upright = false
        ui.arrange(); bars(); ui.update()
    }
    override fun moved() { stepAtMs = System.currentTimeMillis(); log("SCREEN ${state.tab} ${state.page ?: if (state.tab == Tab.STARTUP) "step ${state.step + 1}" else ""}"); if (state.page != Page.FIND) beep(false) }

    private val ticker = object : Runnable { override fun run() { tick(); main.postDelayed(this, 250) } }

    fun tick() {
        val now = System.currentTimeMillis(); val v = video
        val heard = maxOf(drone.lastHeardMs, v?.lastDataMs ?: 0L)
        state.conn = when {
            session != null && heard > 0 && now - heard < 4000 -> Conn.LINKED
            session != null && heard > 0 -> Conn.LOST
            session != null -> Conn.WAITING
            wasLinked && flight.running -> Conn.LOST
            connector.joining -> Conn.JOINING
            connector.onOtherWifi -> Conn.OTHER_WIFI
            else -> Conn.NONE
        }
        val linked = state.conn == Conn.LINKED
        if (linked && !wasLinked) { wasLinked = true; log("LINKED")
            // The step has done its job, so move along.
            if (state.tab == Tab.STARTUP && !state.set.quick && STEPS[state.step].kind == Kind.WIFI) main.postDelayed({ if (state.tab == Tab.STARTUP && !state.set.quick && STEPS[state.step].kind == Kind.WIFI) ui.step(state.step + 1) }, 1500) }
        if (!linked && !flight.running) wasLinked = false
        if (linked) lastLinkedMs = now
        if (v != null && v.lastFrameMs > 0) lastFrameMs = v.lastFrameMs
        // Landed and switched off without stopping the timer: end the flight when we last heard from the drone.
        if (flight.running && ((lastLinkedMs > flight.startedMs && now - lastLinkedMs > 120_000) || now - flight.startedMs > 3_600_000)) endFlight(if (lastLinkedMs > flight.startedMs) lastLinkedMs else now)
        state.frozenMs = if (v != null && v.lastFrameMs > 0) now - v.lastFrameMs else 0
        state.behindMs = v?.behindMs ?: 0; state.droneOnSec = v?.onForSec?.takeIf { linked }; state.clipSec = v?.clip?.seconds ?: 0
        state.signal = connector.signal(); state.stepSec = ((now - stepAtMs) / 1000).toInt()
        state.flightSec = if (flight.running) flight.seconds(now) else null
        state.recSec = if (saving != null) ((now - recAtMs) / 1000).toInt() else null
        val m = drone.motion
        state.readings = listOfNotNull(droneVolts(drone.droneBattery)?.let { "Drone %.1f V".format(it) }, m?.let { "${Units.feet(it.height)} high" }, m?.let { "${Units.feet(it.distance)} away" }, m?.let { Units.mph(it.speed) }, drone.gpsSignal?.let { "GPS $it of 3" }).joinToString("   ")
        flight.tick(now, state.set.limitMin, state.droneOnSec)
        watch.tick(now, lastFrameMs, flight.running)
        // Long recordings are split every five minutes, so a crash or dead phone can't lose the whole thing.
        if (saving != null && nextSaving == null && now - partAtMs > 300_000 && v != null) { partAtMs = now; try { nextSaving = newVideo("video").also { v.nextRecorder = it.recorder }; session?.askForKeyFrame() } catch (e: Exception) { log("RECORDING part $e") } }
        if (now / 1000 % 10 == 0L) slowTick()
        if (now > warnUntil) state.warning = ""
        if (now > noticeUntil) state.notice = ""
        if (state.mode == Mode.NORMAL && window.statusBarColor != ui.barColor) window.statusBarColor = ui.barColor
        ui.update()
    }

    private fun slowTick() {
        if (saving != null && freeBytes() < 150_000_000) { stopRecording(); speak("Your phone is full. Recording stopped.") }
        val pct = getSystemService(BatteryManager::class.java)?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: 100
        if (pct in 1..15 && flight.running && !saidPhoneLow) { saidPhoneLow = true; speak("Phone battery is at $pct percent.") }
        if (pct > 20) saidPhoneLow = false
    }

    private companion object { var catching = false }
}
