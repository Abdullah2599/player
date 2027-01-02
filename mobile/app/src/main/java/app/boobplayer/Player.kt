package app.boobplayer

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.BitmapFactory
import android.hardware.display.DisplayManager
import android.os.Build
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Environment
import android.provider.OpenableColumns
import android.system.Os
import android.view.Display
import android.view.Surface
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.*
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.concurrent.thread
import kotlin.math.abs
import kotlin.math.roundToInt

/** Ten minutes. */
const val MAX_DELAY = 600f

/** The seconds the fine slider for [delay] is centred on: it moves only when the delay is out of the slider's reach. */
fun delayCentre(centre: Float, delay: Float) = if (abs(delay - centre) <= 5) centre else delay.roundToInt().toFloat()

data class Track(val id: String, val type: String, val label: String, val selected: Boolean)

/** mpv's -1..1 alignment that moves the picture point at [from] to [to] while the picture grows from [before] to [after], along one side. */
fun alignFor(align: Float, screen: Float, before: Float, after: Float, from: Float, to: Float): Float {
    if (after <= screen) return 0f
    val start = (screen - before) * ((if (before > screen) align else 0f) + 1) / 2
    val moved = to - (from - start) / before * after
    return (2 * moved / (screen - after) - 1).coerceIn(-1f, 1f)
}

/** A compressed codec mpv can send untouched as IEC 61937. [mpv] is its name in mpv's audio-spdif option. */
enum class SpdifCodec(val mpv: String, val label: String) {
    AC3("ac3", "Dolby Digital (AC-3)"),
    EAC3("eac3", "Dolby Digital Plus (E-AC-3)"),
    DTS("dts", "DTS"),
    DTS_HD("dts-hd", "DTS-HD"),
    TRUEHD("truehd", "Dolby TrueHD");

    companion object {
        val DEFAULT = setOf(AC3, EAC3, DTS)

        fun parse(names: String?): Set<SpdifCodec> =
            names.orEmpty().split(",").mapNotNull { n -> entries.find { it.mpv == n } }.toSet()

        /** The chosen codecs in mpv's order, for storing in the preferences. */
        fun names(chosen: Set<SpdifCodec>): String = entries.filter { it in chosen }.joinToString(",") { it.mpv }

        /** mpv's audio-spdif value. Empty when off or when nothing is chosen. */
        fun list(on: Boolean, chosen: Set<SpdifCodec>): String = if (on) names(chosen) else ""
    }
}

/** Everything the screens show and do. Lives as long as the process, like mpv itself. */
object Player {
    lateinit var app: Application; private set
    lateinit var history: History; private set
    val queue = PlayQueue()

    var item by mutableStateOf<File?>(null); private set
    var title by mutableStateOf(""); private set
    var position by mutableDoubleStateOf(0.0); private set
    var duration by mutableDoubleStateOf(0.0); private set
    var paused by mutableStateOf(false); private set
    var tracks by mutableStateOf(emptyList<Track>()); private set
    var chapters by mutableIntStateOf(0); private set
    var portrait by mutableStateOf(false); private set
    var message by mutableStateOf<String?>(null)
    var closed by mutableStateOf(false) // the queue ran out

    var dcp by mutableStateOf<Dcp?>(null); private set
    var look by mutableStateOf(Look.of("standard")); private set
    var badge by mutableStateOf<String?>(null); private set // what kind of picture the source is
    var autoLook by mutableStateOf(true); private set
    var curve by mutableStateOf<String?>(null); private set
    var peak by mutableStateOf<Int?>(null); private set
    var lut by mutableStateOf<File?>(null); private set
    var wipe by mutableStateOf<Float?>(null); private set
    var aspect by mutableStateOf("no"); private set
    var fill by mutableStateOf(false); private set
    var zoom by mutableFloatStateOf(1f); private set
    private var alignX = 0f; private var alignY = 0f // which part of a picture larger than the screen is seen, -1..1
    val picture = mutableStateMapOf<String, Float>()
    val sync = mutableStateMapOf("speed" to 1f, "audio-delay" to 0f, "sub-delay" to 0f)
    val captions = mutableStateMapOf("sub-pos" to 100f, "sub-scale" to 1f)

    var passthrough by mutableStateOf(false); private set
    var audioPassthrough by mutableStateOf(false); private set // sends the chosen codecs untouched
    var audioCodecs by mutableStateOf(SpdifCodec.DEFAULT); private set
    var hardware by mutableStateOf(true); private set // MediaCodec hardware decoding; mpv copies frames for its colour path
    var isTelevision by mutableStateOf(false); private set
    var vulkan by mutableStateOf(true); private set
    var proxy by mutableStateOf(Proxy.K1); private set
    var repeat by mutableStateOf(Repeat.OFF); private set
    var shuffle by mutableStateOf(false); private set

    private val prefs by lazy { app.getSharedPreferences("settings", Context.MODE_PRIVATE) }
    private val applied = HashMap<String, String>()
    private var audioSpdif = "" // the audio-spdif value mpv has now
    private val shaderDir by lazy { File(app.filesDir, "shaders") }
    private var hasSurface = false
    private var waiting: String? = null // to load as soon as there is a surface
    private var loading = 0 // so that a slow DCP cannot replace what was opened after it
    private var savedAt = 0.0

    val displayHdrTypes: List<Int> by lazy {
        val display = app.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        @Suppress("DEPRECATION")
        (display?.hdrCapabilities?.supportedHdrTypes ?: intArrayOf()).toList()
    }

    val displayIsHdr: Boolean get() = displayHdrTypes.any {
        it == Display.HdrCapabilities.HDR_TYPE_HDR10 || it == Display.HdrCapabilities.HDR_TYPE_HLG ||
            it == Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION
    }

    /** True when the TV/display reports Dolby Vision in its EDID/HDR capabilities. */
    val displayIsDolbyVision: Boolean get() = Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in displayHdrTypes

    fun start(application: Application) {
        if (::app.isInitialized) return
        app = application
        val uiMode = app.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK
        isTelevision = uiMode == Configuration.UI_MODE_TYPE_TELEVISION ||
            app.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEVISION) ||
            app.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK)
        Lang.start()
        history = History(File(app.filesDir, "history.json"))
        // Android 9 TV GPUs often advertise Vulkan while their vendor build cannot present mpv's
        // gpu-next frames. Start with the OpenGL renderer on those sets; it can be switched in More.
        val legacyTv = isTelevision && Build.VERSION.SDK_INT <= 28
        vulkan = prefs.getBoolean("vulkan", !legacyTv)
        hardware = prefs.getBoolean("hardware-decoding", true)
        proxy = if (prefs.getInt("proxy", 0) > 0) Proxy.K15 else Proxy.K1
        // Signal HDR when the display can do it and the renderer is known to support the handoff.
        val hdrDefault = displayIsHdr && vulkan
        passthrough = (if (prefs.contains("passthrough")) prefs.getBoolean("passthrough", false) else hdrDefault) && displayIsHdr
        // A TV with optical/HDMI audio needs compressed formats left intact. Phones keep PCM by default.
        audioPassthrough = if (prefs.contains("audio-passthrough")) prefs.getBoolean("audio-passthrough", false) else isTelevision
        audioCodecs = if (prefs.contains("audio-passthrough-codecs")) SpdifCodec.parse(prefs.getString("audio-passthrough-codecs", null)) else SpdifCodec.DEFAULT
        if (audioPassthrough && audioCodecs.isEmpty()) audioCodecs = SpdifCodec.DEFAULT
        audioSpdif = SpdifCodec.list(audioPassthrough, audioCodecs)
        repeat = Repeat.entries.getOrElse(prefs.getInt("repeat", 0)) { Repeat.OFF }
        shuffle = prefs.getBoolean("shuffle", false)
        queue.repeat = repeat; queue.shuffle = shuffle
        captions.keys.toList().forEach { captions[it] = prefs.getFloat(it, captions[it]!!) }

        shaderDir.mkdirs()
        app.assets.list("")!!.filter { it.endsWith(".glsl") }.forEach { name ->
            val source = app.assets.open(name).use { it.readBytes().decodeToString() }
            File(shaderDir, name).writeText(if ("vec4 hook() {" in source) Look.withWipe(source) else source)
        }
        // used when a subtitle names no font of its own
        File("/system/fonts/Roboto-Regular.ttf").takeIf { it.canRead() }?.copyTo(File(app.filesDir, "subfont.ttf"), true)

        check(Mpv.create(app)) { "mpv could not be created" }
        mapOf(
            "config" to "yes", "config-dir" to app.filesDir.path, "gpu-shader-cache-dir" to app.cacheDir.path,
            "profile" to "fast", "vo" to "null", "idle" to "yes", "force-window" to "no",
            // "fast" measures HDR brightness a frame late, which gives a paused picture the wrong colours after a jump
            "allow-delayed-peak-detect" to "no",
            "gpu-context" to if (vulkan) "androidvk,android" else "android",
            // MediaCodec is the hardware decoder on the RTD2851. The copy path hands frames to mpv so
            // that shaders, 10-bit colour and its Dolby Vision RPU handling still work on the TV.
            "hwdec" to if (hardware) "mediacodec-copy" else "no",
            "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1",
            // audiotrack must stay first: it is the only AO that can send IEC 61937 pass-through (OpenSL ES cannot)
            "ao" to "audiotrack,opensles", "audio-set-media-role" to "yes", "audio-spdif" to audioSpdif,
            "demuxer-max-bytes" to "64MiB", "demuxer-max-back-bytes" to "32MiB",
            "keep-open" to "no", "sub-auto" to "fuzzy", "ytdl" to "no", "input-default-bindings" to "no",
            "video-recenter" to "yes", "sub-pos" to captions["sub-pos"].toString(), "sub-scale" to captions["sub-scale"].toString(),
        ).forEach { (k, v) -> Mpv.set(k, v) }
        Mpv.listener = ::onEvent
        check(Mpv.init() >= 0) { "mpv could not be started" }
        Mpv.watch("time-pos", "duration", "pause", "track-list", "chapters", "video-params/gamma",
            "video-params/primaries", "video-params/aspect", "current-tracks/video/dolby-vision-profile")
    }

    // ---------------------------------------------------------------- opening

    fun play(files: List<File>, file: File) { queue.set(files, file); open(file) }

    private fun open(file: File) {
        save()
        val ticket = ++loading
        closed = false; item = file; title = file.name
        position = 0.0; duration = 0.0; savedAt = 0.0; dcp = null; tracks = emptyList()
        if (!file.isDirectory) return load(file.path, null, null, null)
        Mpv.cmd("stop")
        thread {
            val result = runCatching {
                val d = DcpParser.parse(file)
                if (d.encrypted) throw DcpException(tr("This DCP is encrypted. Keys (KDM) are not supported yet."))
                if (d.is3d) throw DcpException(tr("This is a 3D DCP. The mobile player only plays 2D."))
                val url = DcpParser.pictureEdl(d)
                val width = DcpParser.codestreamWidth(d.reels.first().picture!!)
                    ?: throw DcpException(tr("This DCP's picture is not JPEG 2000"))
                val srt = DcpSubtitles.srt(d)?.let { text -> File(app.cacheDir, "Captions.srt").apply { writeText(text) } }
                Triple(d, url, width) to srt
            }
            android.os.Handler(app.mainLooper).post {
                if (ticket != loading) return@post
                result.onSuccess { (info, srt) ->
                    title = info.first.title
                    load(info.second, info.first, info.third, srt)
                }.onFailure { fail(it.message ?: tr("This DCP could not be read")) }
            }
        }
    }

    private fun load(url: String, d: Dcp?, width: Int?, srt: File?) {
        dcp = d; readBadge()
        autoLook = true; wipe = null; picture.clear()
        sync.putAll(mapOf("speed" to 1f, "audio-delay" to 0f, "sub-delay" to 0f)); sync.forEach { (k, v) -> Mpv.set(k, v.toString()) }
        aspect = if (d?.unsqueeze == true) "1.43" else "no"
        // The proxy: JPEG 2000 stores halvings of the picture, so the big ones are simply not decoded
        dcpWidth = width; setProxy()
        Mpv.set("hwdec", if (d != null || !hardware) "no" else "mediacodec-copy")
        // A DCP too heavy for the phone skips pictures to stay with the sound
        Mpv.set("framedrop", if (d != null) "decoder+vo" else "vo")
        Mpv.set("container-fps-override", (d?.reels?.first()?.fps ?: 0.0).toString()) // mpv skips none without a frame rate, and a list of reels has none
        Mpv.set("video-aspect-override", aspect)
        chooseFill(false); chooseZoom(1f, 0f, 0f) // they can cut into the picture, so never without asking
        Mpv.set("vid", "auto"); videoTrack = "auto"
        Mpv.set("af", ""); Mpv.set("ab-loop-a", "no"); Mpv.set("ab-loop-b", "no")
        Mpv.cmd("change-list", "audio-files", "clr", ""); Mpv.cmd("change-list", "sub-files", "clr", "")
        d?.let { DcpParser.soundEdl(it) }?.let { Mpv.cmd("change-list", "audio-files", "append", it) }
        srt?.let { Mpv.cmd("change-list", "sub-files", "append", it.path) }
        val from = item?.let { history.positionOf(it.path) } ?: 0.0
        position = from // so that leaving before playback begins does not lose the place
        Mpv.set("start", if (from > 0) from.toString() else "none")
        if (d != null) pickLook()
        Mpv.set("pause", "no")
        if (hasSurface) Mpv.cmd("loadfile", url) else waiting = url
    }

    private var dcpWidth: Int? = null
    private fun setProxy() { Mpv.set("vd-lavc-o", dcpWidth?.let { DcpParser.decoderOptions(it, proxy) }.orEmpty()) }

    fun chooseProxy(p: Proxy) {
        proxy = p
        prefs.edit().putInt("proxy", p.ordinal).apply()
        if (dcp == null) return
        // the decoder only reads this when it starts
        if (hasSurface) dropVideo()
        setProxy()
        if (hasSurface) restoreVideo()
    }

    private fun fail(why: String) { message = "$title: $why"; closed = true }

    fun stop() { save(); loading++; waiting = null; Mpv.cmd("stop"); item = null }

    /** Remember where we are. */
    fun save() {
        val file = item ?: return
        if (duration > 0) history.record(Watched(file.path, title, position, duration))
    }

    fun next() { queue.next(true)?.let(::open) }
    fun previous() { if (position > 5) seek(0.0) else queue.previous()?.let(::open) }
    fun playAt(i: Int) { queue.select(i)?.let(::open) }

    // ---------------------------------------------------------------- events

    private fun onEvent(id: Int, name: String?, value: String?) {
        when (id) {
            Mpv.PROPERTY -> when (name) {
                "time-pos" -> value?.toDoubleOrNull()?.let {
                    position = it
                    if (abs(it - savedAt) > 15) { savedAt = it; save() }
                }
                "duration" -> duration = value?.toDoubleOrNull() ?: 0.0
                "pause" -> { paused = value == "yes"; if (paused) save() }
                "chapters" -> chapters = value?.toIntOrNull() ?: 0
                "track-list" -> readTracks()
                "video-params/aspect" -> portrait = (value?.toDoubleOrNull() ?: 1.0) < 1
                else -> if (value != null) { readBadge(); if (autoLook) pickLook() }
            }
            Mpv.FILE_LOADED -> { Mpv.set("start", "none"); readTracks(); if (dcp != null) mapCinemaSound() }
            Mpv.END_FILE -> when (name) {
                "error" -> fail(tr("could not be played ({1})", value ?: tr("unknown error")))
                "eof" -> {
                    item?.let { history.record(Watched(it.path, title, 0.0, duration)) }
                    item = null
                    queue.next(false)?.let(::open) ?: run { closed = true }
                }
            }
        }
    }

    private fun readTracks() {
        val n = Mpv.get("track-list/count")?.toIntOrNull() ?: 0
        fun again(i: Int) = item != null && Mpv.get("track-list/$i/external-filename") == item?.path
        val seconds = (0 until n).filter(::again).associate { Mpv.get("track-list/$it/ff-index") to it }
        val pairs = mutableMapOf<String, String>()
        tracks = (0 until n).mapNotNull { i ->
            fun p(k: String) = Mpv.get("track-list/$i/$k")
            val type = p("type") ?: return@mapNotNull null
            if (again(i)) return@mapNotNull null
            val second = seconds[p("ff-index")]?.takeIf { type == "audio" && p("external") != "yes" }
            if (second != null) pairs[p("id").orEmpty()] = Mpv.get("track-list/$second/id").orEmpty()
            val details = listOfNotNull(if (p("external-filename")?.startsWith("edl:") == true) tr("DCP sound") else p("title"), p("lang"), p("codec"),
                p("demux-channel-count")?.let { tr("{1} ch", it) })
            Track(p("id") ?: return@mapNotNull null, type, details.joinToString(" · "),
                p("selected") == "yes" || second != null && Mpv.get("track-list/$second/selected") == "yes")
        }
        secondReader = pairs
    }

    /**
     * DCP channels are only numbered: L R C LFE Ls Rs, with a 7.1 mix's rear pair on 11 and 12.
     * Without this mpv would keep the first two and lose the dialogue.
     */
    private fun mapCinemaSound() {
        val n = Mpv.get("current-tracks/audio/demux-channel-count")?.toIntOrNull() ?: return
        if (n < 6) return
        val rear = if (n >= 12) listOf("+c10", "+c11") else listOf("", "")
        Mpv.set("af", "lavfi=[pan=5.1|c0=c0|c1=c1|c2=c2|c3=c3|c4=c4${rear[0]}|c5=c5${rear[1]}]")
    }

    // ---------------------------------------------------------------- transport

    fun togglePause() { Mpv.cmd("cycle", "pause") }
    fun pause() { Mpv.set("pause", "yes") }
    fun seek(to: Double, exact: Boolean = true) { Mpv.cmd("seek", to.toString(), if (exact) "absolute+exact" else "absolute+keyframes") }
    fun skip(by: Int) { Mpv.cmd("seek", by.toString(), "relative+exact") }
    fun step(forward: Boolean) { Mpv.cmd(if (forward) "frame-step" else "frame-back-step") }
    fun chapter(by: Int) { Mpv.cmd("add", "chapter", by.toString()) }
    fun goTo(text: String): Boolean {
        val fps = Mpv.get("container-fps")?.toDoubleOrNull() ?: 0.0
        val to = parseGoTo(text, fps) ?: return false
        if (duration > 0 && to > duration) return false
        seek(to)
        return true
    }
    /** First tap sets A, second sets B, third clears. */
    fun abRepeat() {
        Mpv.cmd("ab-loop")
        val a = Mpv.get("ab-loop-a"); val b = Mpv.get("ab-loop-b")
        message = when {
            a == null || a == "no" -> tr("A-B repeat off")
            b == null || b == "no" -> tr("A set. Tap again at the end point")
            else -> tr("Repeating A to B")
        }
    }
    fun setSync(name: String, value: Float) { sync[name] = value; Mpv.set(name, value.toString()) }
    /** Kept for every film, unlike the delays: how large captions must be depends on the viewer. */
    fun setCaptions(name: String, value: Float) { captions[name] = value; prefs.edit().putFloat(name, value).apply(); Mpv.set(name, value.toString()) }
    fun chooseRepeat(r: Repeat) { repeat = r; queue.repeat = r; prefs.edit().putInt("repeat", r.ordinal).apply() }
    fun chooseShuffle(on: Boolean) { shuffle = on; queue.shuffle = on; prefs.edit().putBoolean("shuffle", on).apply() }
    fun toggleStats() { Mpv.cmd("script-binding", "stats/display-stats-toggle") }

    fun selectTrack(type: String, id: String) { if (type == "audio") Mpv.set("aid", secondReader[id] ?: id) else Mpv.set("sid", id) }

    /** The film's own audio tracks to the same tracks in the second reader, see [setAudioDelay]. */
    private var secondReader = emptyMap<String, String>()
    private val main by lazy { android.os.Handler(app.mainLooper) }
    // mpv works off a changed delay by freezing or rushing the picture for as long; a jump to the same place starts in sync
    private val resync = Runnable { if (item != null) Mpv.cmd("seek", "0", "relative+exact") }

    /** Sends the chosen codecs untouched as IEC 61937; mpv restarts the audio chain when the list changes. */
    private fun applyAudioPassThrough() {
        val value = SpdifCodec.list(audioPassthrough, audioCodecs)
        if (value == audioSpdif) return
        audioSpdif = value
        Mpv.set("audio-spdif", value)
        if (item != null) { main.removeCallbacks(resync); main.postDelayed(resync, 300) }
    }

    fun chooseAudioPassThrough(on: Boolean) {
        if (on && audioCodecs.isEmpty()) audioCodecs = SpdifCodec.DEFAULT
        audioPassthrough = on
        prefs.edit().putBoolean("audio-passthrough", on)
            .putString("audio-passthrough-codecs", SpdifCodec.names(audioCodecs)).apply()
        applyAudioPassThrough()
    }

    fun chooseAudioCodec(codec: SpdifCodec, on: Boolean) {
        audioCodecs = if (on) audioCodecs + codec else audioCodecs - codec
        if (audioPassthrough && audioCodecs.isEmpty()) audioPassthrough = false // nothing left to pass through
        prefs.edit().putBoolean("audio-passthrough", audioPassthrough)
            .putString("audio-passthrough-codecs", SpdifCodec.names(audioCodecs)).apply()
        applyAudioPassThrough()
    }

    fun setAudioDelay(seconds: Float) {
        val value = seconds.coerceIn(-MAX_DELAY, MAX_DELAY)
        setSync("audio-delay", value)
        // Sound inside the film's file is read along with the picture: far apart, one fills the memory while the other
        // starves, and every jump decodes the picture for the whole delay. So the sound gets a reader of its own.
        if (abs(value) > 1 && dcp == null && secondReader.isEmpty()) item?.let { file ->
            val playing = tracks.find { it.type == "audio" && it.selected }
            if (tracks.any { it.type == "audio" } && Mpv.cmd("audio-add", file.path, "auto")) {
                readTracks()
                playing?.let { selectTrack("audio", it.id) }
            }
        }
        main.removeCallbacks(resync); main.postDelayed(resync, 300)
    }

    fun addTrack(type: String, uri: Uri) {
        val path = pathOf(uri) ?: run { message = tr("That file could not be opened"); return }
        if (!Mpv.cmd(if (type == "audio") "audio-add" else "sub-add", path, "select")) message = tr("That file could not be loaded")
    }

    fun screenshot() {
        val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "Cinema Player")
        dir.mkdirs()
        val file = File(dir, SimpleDateFormat("yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(Date()) + ".png")
        thread { // writing a PNG takes a moment
            // the whole picture at its own size, whatever the zoom and the screen, with captions and the colours on screen
            if (Mpv.cmd("screenshot-to-file", file.path, "subtitles") && file.isFile) {
                MediaScannerConnection.scanFile(app, arrayOf(file.path), null, null)
                val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }.also { BitmapFactory.decodeFile(file.path, it) }
                message = tr("Saved {1} x {2} to {3}", size.outWidth, size.outHeight, "Pictures/Cinema Player")
            } else message = tr("The screenshot could not be saved")
        }
    }

    // ---------------------------------------------------------------- colour

    private fun readBadge() {
        badge = when {
            dcp?.isDolbyVision == true -> "Dolby Vision DCP"
            dcp != null -> "DCP"
            Mpv.get("current-tracks/video/dolby-vision-profile") != null -> "Dolby Vision"
            Mpv.get("video-params/gamma") == "pq" -> "HDR"
            Mpv.get("video-params/gamma") == "hlg" -> "HLG"
            else -> null
        }
    }

    private fun pickLook() {
        val dovi = Mpv.get("current-tracks/video/dolby-vision-profile")?.toIntOrNull()
        look = Look.auto(dovi, Mpv.get("video-params/gamma"), Mpv.get("video-params/primaries"), dcp)
        curve = null; peak = null
        applyColour()
    }

    /** Null goes back to choosing by source. */
    fun chooseLook(l: Look?) {
        autoLook = l == null
        if (l == null) return pickLook()
        look = l; curve = null; peak = null
        applyColour()
    }

    fun chooseCurve(c: String?) { curve = c; applyColour() }
    fun choosePeak(p: Int?) { peak = p; applyColour() }
    fun setPicture(name: String, value: Float) { picture[name] = value; applyColour() }
    fun resetPicture() { picture.clear(); chooseZoom(1f, 0f, 0f); applyColour() }
    fun chooseWipe(at: Float?) { wipe = at?.coerceIn(0.05f, 0.95f); applyColour() }
    fun chooseAspect(a: String) { aspect = a; Mpv.set("video-aspect-override", a) }
    /** Enlarges the picture until no side of the screen is empty. Hides bars that are part of the picture, as in a scope film in a flat DCP. */
    fun chooseFill(on: Boolean) { fill = on; Mpv.set("panscan", if (on) "1" else "0") }
    /** 1 is the normal size; mpv counts in doublings. */
    fun chooseZoom(z: Float, x: Float = alignX, y: Float = alignY) {
        zoom = z; alignX = x; alignY = y
        Mpv.set("video-zoom", kotlin.math.log2(z).toString()); Mpv.set("video-align-x", x.toString()); Mpv.set("video-align-y", y.toString())
    }

    /** The screen, and the picture on it at 100%. Null when there is no picture. */
    fun pictureSize(): Pair<Size, Size>? {
        fun p(k: String) = Mpv.get("osd-dimensions/$k")?.toFloatOrNull() ?: 0f
        val screen = Size(p("w"), p("h"))
        return if (screen.isEmpty()) null else screen to Size(screen.width - p("ml") - p("mr"), screen.height - p("mt") - p("mb")) / zoom
    }

    /** What was under the fingers at [from] is under them at [to] afterwards. */
    fun pinch(by: Float, from: Offset, to: Offset, screen: Size, picture: Size) {
        val z = (zoom * by).coerceIn(ZOOM)
        chooseZoom(z, alignFor(alignX, screen.width, picture.width * zoom, picture.width * z, from.x, to.x),
            alignFor(alignY, screen.height, picture.height * zoom, picture.height * z, from.y, to.y))
    }
    val ZOOM = 0.5f..4f

    fun choosePassthrough(on: Boolean) {
        passthrough = on
        prefs.edit().putBoolean("passthrough", on).apply()
        applyColour()
    }

    fun chooseVulkan(on: Boolean) {
        vulkan = on
        prefs.edit().putBoolean("vulkan", on).apply()
        if (hasSurface) dropVideo() // first, as mpv acts on a new gpu-context at once
        Mpv.set("gpu-context", if (on) "androidvk,android" else "android")
        if (hasSurface) { Mpv.set("vo", "null"); Mpv.set("vo", "gpu-next"); restoreVideo() }
    }

    fun chooseHardware(on: Boolean) {
        hardware = on
        prefs.edit().putBoolean("hardware-decoding", on).apply()
        if (dcp != null) return // DCP uses its own software JPEG 2000 path
        if (hasSurface) dropVideo()
        Mpv.set("hwdec", if (on) "mediacodec-copy" else "no")
        if (hasSurface) restoreVideo()
    }

    /** A short, device-derived description for the TV information panel. */
    fun displayCapabilities(): String {
        val names = buildList {
            if (Display.HdrCapabilities.HDR_TYPE_HDR10 in displayHdrTypes) add("HDR10")
            if (Display.HdrCapabilities.HDR_TYPE_HLG in displayHdrTypes) add("HLG")
            if (Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION in displayHdrTypes) add("Dolby Vision")
        }
        return if (names.isEmpty()) tr("SDR") else names.joinToString(", ")
    }

    fun loadLut(uri: Uri?) {
        lut?.delete()
        lut = uri?.let {
            val name = nameOf(it)
            if (name.substringAfterLast('.').lowercase() !in setOf("cube", "3dl")) { message = tr("Choose a .cube or .3dl file"); return@let null }
            // mpv reads LUTs by path, and a picked document may not have one
            val copy = File(app.filesDir, "lut-" + File(name).name)
            runCatching { app.contentResolver.openInputStream(it)!!.use { i -> copy.outputStream().use { o -> i.copyTo(o) } }; copy }
                .getOrElse { message = tr("That LUT could not be read"); null }
        }
        applyColour()
    }

    private fun applyColour() {
        val hdrSource = Mpv.get("video-params/gamma") in setOf("pq", "hlg") || dcp?.isDolbyVision == true
        // Sending HDR through replaces the automatic SDR preset; a preset picked by hand wins
        val direct = passthrough && autoLook && hdrSource
        val shown = if (direct && dcp != null) Look.of("dvis_hdr") else look
        val p = (if (direct && dcp == null) Look.BASE + ("target-colorspace-hint" to "yes") else shown.properties).toMutableMap()
        curve?.let { p["tone-mapping"] = it }
        peak?.let { p["target-peak"] = it.toString() }
        for (name in listOf("brightness", "contrast", "gamma", "saturation", "hue")) {
            val base = p[name]?.toFloat() ?: 0f
            p[name] = (base + (picture[name] ?: 0f)).coerceIn(-100f, 100f).toString()
        }
        val shader = when {
            direct && dcp == null -> null
            peak != null && !shown.needsHdr && !(shown.shader?.startsWith("d") == true && peak == 100) -> "hdr_sdr_peak_$peak"
            else -> shown.shader
        }
        p["glsl-shaders"] = shader?.let { File(shaderDir, "$it.glsl").path }.orEmpty()
        p["glsl-shader-opts"] = if (shader != null) "wipe=${wipe ?: 1f}" else ""
        p["lut"] = lut?.path.orEmpty()
        p.forEach { (k, v) -> if (applied[k] != v && Mpv.set(k, v)) applied[k] = v }
    }

    // ---------------------------------------------------------------- surface and files

    fun surface(s: Surface?) {
        hasSurface = s != null
        if (s == null) dropVideo()
        Mpv.surface(s)
        if (s != null) waiting?.let { Mpv.cmd("loadfile", it); waiting = null } ?: restoreVideo()
    }

    // Replacing the renderer restarts the decoder, and a hardware decoder that starts between
    // keyframes can hang for good. So the picture is off meanwhile and then starts from a keyframe.
    private var videoTrack = "auto"
    private fun dropVideo() { Mpv.get("vid")?.takeUnless { it == "no" }?.let { videoTrack = it }; Mpv.set("vid", "no") }
    private fun restoreVideo() { Mpv.set("vid", videoTrack) }

    fun surfaceSize(w: Int, h: Int) { Mpv.set("android-surface-size", "${w}x$h") }

    /** A real path when there is one, or mpv's fd:// for documents that only exist behind an app. */
    fun pathOf(uri: Uri): String? = try {
        if (uri.scheme == "file") uri.path
        else app.contentResolver.openFileDescriptor(uri, "r")?.let { fd ->
            val path = runCatching { Os.readlink("/proc/self/fd/${fd.fd}") }.getOrNull()
            if (path != null && File(path).canRead()) { fd.close(); path } else "fd://${fd.detachFd()}"
        }
    } catch (_: Exception) { null }

    fun openUri(uri: Uri) {
        val path = pathOf(uri) ?: run { message = tr("That file could not be opened"); return }
        if (path.startsWith("fd://")) {
            save(); loading++
            queue.set(emptyList(), File(path)); item = null; closed = false; title = uri.lastPathSegment.orEmpty()
            load(path, null, null, null)
        } else File(path).canonicalFile.let { play(listOf(it), it) } // /sdcard and /storage/emulated/0 are one place
    }

    val version: String get() = app.packageManager.getPackageInfo(app.packageName, 0).versionName.orEmpty()

    fun nameOf(uri: Uri): String = app.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
        ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }.orEmpty()

    fun info(): List<Pair<String, String>> {
        fun p(k: String) = Mpv.get(k)
        val v = dcp
        return listOf(
            "File" to (item?.path ?: title),
            "Video" to listOfNotNull(p("video-codec"), p("current-tracks/video/dolby-vision-profile")?.let { tr("Dolby Vision profile {1}", it) }).joinToString(", "),
            "Decoder" to (p("hwdec-current")?.takeUnless { it == "no" || it.isEmpty() } ?: tr("software")),
            "Size" to "${p("video-params/w") ?: "?"} x ${p("video-params/h") ?: "?"}",
            "Format" to listOfNotNull(p("video-params/hw-pixelformat") ?: p("video-params/pixelformat"), p("video-params/colormatrix"),
                p("video-params/primaries"), p("video-params/gamma")).joinToString(", "),
            "Frame rate" to (p("container-fps") ?: "?"),
            "Audio" to listOfNotNull(p("audio-codec"), p("audio-params/samplerate")?.let { "$it Hz" }, p("audio-params/channels")).joinToString(", "),
            "Audio output" to listOfNotNull(p("current-ao"), p("audio-out-params/format"),
                p("audio-out-params/samplerate")?.let { "$it Hz" }, p("audio-out-params/channels")).joinToString(", "),
            "Renderer" to listOfNotNull(p("current-gpu-context")?.let { if (it == "androidvk") "Vulkan" else "OpenGL" }, p("video-target-params/gamma")?.let { tr("output {1}", it) }).joinToString(", "),
            "Preset" to tr(look.label),
            "DCP" to (v?.let { tr("{1} reel(s), entry points {2}", it.reels.size, it.reels.map { r -> r.pictureEntry }) + if (it.unsqueeze) ", " + tr("laser-squeezed") else "" } ?: "no"),
            "App version" to version,
        ).filter { it.second.isNotBlank() && it.second != "no" }.map { tr(it.first) to it.second }
    }
}
