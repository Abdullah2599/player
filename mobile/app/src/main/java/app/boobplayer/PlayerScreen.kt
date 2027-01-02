package app.boobplayer

import android.media.AudioManager
import android.view.KeyEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.Window
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Not a plain string: showing the same text again must restart the timer that hides it. */
private class Hint(val text: String)

@Composable
fun PlayerScreen(window: Window, audio: AudioManager, leave: () -> Unit) {
    var controls by remember { mutableStateOf(true) }
    var panel by remember { mutableStateOf<Panel?>(null) }
    var hint by remember { mutableStateOf<Hint?>(null) }
    var touched by remember { mutableIntStateOf(0) } // restarts the auto-hide timer
    val rootFocus = remember { FocusRequester() }
    val playFocus = remember { FocusRequester() }
    val topFocus = remember { FocusRequester() }
    val panelFocus = remember { FocusRequester() }

    LaunchedEffect(controls, panel, Player.paused, touched) {
        if (controls && panel == null && !Player.paused) { delay(4000); controls = false }
    }
    LaunchedEffect(hint) { if (hint != null) { delay(800); hint = null } }
    BackHandler(panel != null) { panel = null }

    // D-pad: seek while controls are hidden, and navigate the visible controls normally.
    LaunchedEffect(Unit) { runCatching { rootFocus.requestFocus() } }
    LaunchedEffect(controls, panel) {
        delay(1) // wait for the next composition to attach the focus targets
        runCatching {
            when {
                panel != null -> panelFocus.requestFocus()
                controls -> playFocus.requestFocus()
                else -> rootFocus.requestFocus()
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black).focusRequester(rootFocus).focusable()
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown || panel != null) return@onKeyEvent false
            fun seek(by: Int) {
                Player.skip(by)
                hint = Hint(tr("{1} s", if (by > 0) "+$by" else "$by"))
            }
            when (event.nativeKeyEvent.keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> if (!controls) { seek(-10); true } else false
                KeyEvent.KEYCODE_DPAD_RIGHT -> if (!controls) { seek(10); true } else false
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_INFO, KeyEvent.KEYCODE_MENU -> {
                    if (!controls) { controls = true; touched++; true } else false
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { Player.togglePause(); touched++; true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { if (Player.paused) Player.togglePause(); touched++; true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (!Player.paused) Player.togglePause(); touched++; true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { Player.next(); true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { Player.previous(); true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seek(10); true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seek(-10); true }
                else -> false
            }
        }) {
        AndroidView({ context ->
            SurfaceView(context).apply {
                holder.addCallback(object : SurfaceHolder.Callback {
                    override fun surfaceCreated(h: SurfaceHolder) = Player.surface(h.surface)
                    override fun surfaceChanged(h: SurfaceHolder, f: Int, w: Int, he: Int) = Player.surfaceSize(w, he)
                    override fun surfaceDestroyed(h: SurfaceHolder) = Player.surface(null)
                })
            }
        }, Modifier.fillMaxSize())

        Box(Modifier.fillMaxSize()
            .pointerInput(Unit) {
                detectTapGestures(
                    onTap = { if (panel != null) panel = null else controls = !controls },
                    onDoubleTap = {
                        when {
                            it.x < size.width / 3 -> { Player.skip(-10); hint = Hint(tr("{1} s", "-10")) }
                            it.x > size.width * 2 / 3 -> { Player.skip(10); hint = Hint(tr("{1} s", "+10")) }
                            else -> Player.togglePause()
                        }
                    },
                )
            }
            .pointerInput(Unit) {
                var sideways: Boolean? = null
                var left = false
                var level = 0f
                detectDragGestures(
                    onDragStart = { sideways = null; left = it.x < size.width / 2 },
                ) { change, drag ->
                    if (sideways == null) {
                        sideways = abs(drag.x) > abs(drag.y)
                        level = if (left) window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
                        else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
                    }
                    if (sideways == true) {
                        if (Player.wipe != null) Player.chooseWipe(change.position.x / size.width)
                    } else {
                        level = (level - drag.y / size.height).coerceIn(0f, 1f)
                        if (left) {
                            window.attributes = window.attributes.apply { screenBrightness = level.coerceAtLeast(0.01f) }
                            hint = Hint(tr("Brightness {1}%", (level * 100).roundToInt()))
                        } else {
                            audio.setStreamVolume(AudioManager.STREAM_MUSIC, (level * audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)).roundToInt(), 0)
                            hint = Hint(tr("Volume {1}%", (level * 100).roundToInt()))
                        }
                    }
                }
            }
            // last, so that it sees a second finger first and can take the touch away from the two above
            .pointerInput(Unit) {
                awaitEachGesture {
                    awaitFirstDown()
                    var pinching = false
                    val sizes by lazy { Player.pictureSize() }
                    do {
                        val e = awaitPointerEvent()
                        if (e.changes.count { it.pressed && it.previousPressed } > 1) {
                            pinching = true
                            sizes?.let { (screen, picture) ->
                                Player.pinch(e.calculateZoom(), e.calculateCentroid(useCurrent = false), e.calculateCentroid(), screen, picture)
                                hint = Hint(tr("Zoom {1}%", (Player.zoom * 100).roundToInt()))
                            }
                        }
                        if (pinching) e.changes.forEach { it.consume() }
                    } while (e.changes.any { it.pressed })
                    if (pinching && abs(Player.zoom - 1) < 0.05f) Player.chooseZoom(1f) // hard to hit by hand
                }
            })

        hint?.let {
            Text(it.text, Modifier.align(Alignment.Center).background(Color(0xCC14151A), MaterialTheme.shapes.medium).padding(horizontal = 20.dp, vertical = 12.dp),
                style = MaterialTheme.typography.titleLarge)
        }

        if (controls && panel == null) Controls(playFocus, topFocus, { touched++ }, { panel = it }, leave)

        panel?.let { open ->
            Surface(Modifier.align(Alignment.CenterEnd).fillMaxHeight().widthIn(max = 380.dp).fillMaxWidth(0.9f), color = Color(0xF014151A)) {
                Column(Modifier.safeDrawingPadding()) {
                    PrimaryScrollableTabRow(open.ordinal, containerColor = Color.Transparent, edgePadding = 4.dp) {
                        Panel.entries.forEach { p ->
                            Tab(p == open, { panel = p },
                                modifier = (if (p == open) Modifier.focusRequester(panelFocus) else Modifier).tvFocusRing(RoundedCornerShape(8.dp)),
                                text = { Text(tr(p.label)) })
                        }
                    }
                    key(open) {
                        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 16.dp, vertical = 8.dp)) {
                            when (open) {
                                Panel.COLOUR -> ColourPanel()
                                Panel.PICTURE -> PicturePanel()
                                Panel.TRACKS -> TracksPanel()
                                Panel.QUEUE -> QueuePanel()
                                Panel.MORE -> MorePanel()
                            }
                        }
                    }
                }
            }
        }
        Player.message?.let { Note(it, Modifier.align(Alignment.BottomCenter).padding(bottom = 112.dp)) }
    }
}

private enum class Panel(val label: String, val icon: Int) {
    COLOUR("Colour", R.drawable.ic_colour), PICTURE("Picture", R.drawable.ic_picture), TRACKS("Tracks", R.drawable.ic_tracks),
    QUEUE("Queue", R.drawable.ic_queue), MORE("More", R.drawable.ic_more)
}

@Composable
private fun IconLabel(icon: Int, label: String, modifier: Modifier = Modifier.widthIn(max = 80.dp), onClick: () -> Unit) {
    val shape = MaterialTheme.shapes.small
    Column(modifier.tvFocusRing(shape).clip(shape).clickable(role = Role.Button, onClick = onClick)
        .widthIn(min = 56.dp).padding(horizontal = 6.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(painterResource(icon), null)
        Text(label, Modifier.padding(top = 2.dp), style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun Pill(label: String, onClick: () -> Unit) {
    OutlinedButton(onClick, modifier = Modifier.tvFocusRing(CircleShape), border = BorderStroke(1.dp, Color(0x66FFFFFF)),
        contentPadding = PaddingValues(horizontal = 14.dp),
        colors = ButtonDefaults.outlinedButtonColors(containerColor = Color(0x33000000), contentColor = Color.White)) { Text(label, maxLines = 1) }
}

@Composable
private fun BoxScope.Controls(playFocus: FocusRequester, topFocus: FocusRequester, touch: () -> Unit, open: (Panel) -> Unit, leave: () -> Unit) {
    val shade = Color(0xCC000000)
    BoxWithConstraints(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(shade, Color(0x99000000), Color.Transparent)))
        .safeDrawingPadding().padding(start = 4.dp, end = 8.dp, top = 4.dp, bottom = 16.dp)) {
        val wide = maxWidth > 600.dp
        val buttons: @Composable (Modifier) -> Unit = { size ->
            IconLabel(if (Player.fill) R.drawable.ic_fit else R.drawable.ic_fill, if (Player.fill) tr("Fit") else tr("Fill"),
                size.focusRequester(topFocus).focusProperties { down = playFocus }) { touch(); Player.chooseFill(!Player.fill) }
            Panel.entries.forEach { p -> IconLabel(p.icon, tr(p.label), size) { open(p) } }
        }
        Column {
            Row {
                IconButton(leave, modifier = Modifier.tvFocusRing(CircleShape)) { Icon(painterResource(R.drawable.ic_back), tr("Close")) }
                Column(Modifier.weight(1f).padding(top = 10.dp, end = 12.dp)) {
                    Text(Player.title, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.titleMedium)
                    Player.badge?.let {
                        Text(it, Modifier.padding(top = 6.dp).border(1.dp, Color(0x99FFFFFF), MaterialTheme.shapes.extraSmall).padding(horizontal = 6.dp, vertical = 1.dp),
                            style = MaterialTheme.typography.labelMedium)
                    }
                }
                IconLabel(R.drawable.ic_camera, tr("Screenshot")) { touch(); Player.screenshot() }
                if (wide) buttons(Modifier.widthIn(max = 80.dp))
            }
            if (!wide) Row(Modifier.fillMaxWidth().padding(top = 4.dp)) { buttons(Modifier.weight(1f)) }
        }
    }
    BoxWithConstraints(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000), shade)))
        .safeDrawingPadding().padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 8.dp)) {
        val wide = maxWidth > 600.dp
        var dragged by remember { mutableStateOf<Float?>(null) }
        val length = Player.duration.toFloat().coerceAtLeast(0.1f)
        val chapters = @Composable {
            if (Player.chapters > 1) {
                val reels = Player.dcp != null
                Pill(if (reels) tr("Reel -") else tr("Chapter -")) { touch(); Player.chapter(-1) }
                Pill(if (reels) tr("Reel +") else tr("Chapter +")) { touch(); Player.chapter(1) }
            }
        }
        val back = @Composable { Pill(tr("Frame -")) { touch(); Player.step(false) } }
        val forward = @Composable { Pill(tr("Frame +")) { touch(); Player.step(true) } }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(clock((dragged ?: Player.position.toFloat()).toDouble()))
                Slider((dragged ?: Player.position.toFloat()).coerceIn(0f, length), { dragged = it; touch(); Player.seek(it.toDouble(), exact = false) },
                    Modifier.weight(1f).padding(horizontal = 12.dp).focusProperties { up = topFocus; down = playFocus }
                        .tvFocusRing(), valueRange = 0f..length,
                    onValueChangeFinished = { dragged?.let { Player.seek(it.toDouble()) }; dragged = null })
                Text(clock(Player.duration))
            }
            // the two sides weigh the same, so that play stays in the middle
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp, Alignment.End)) { if (wide) { if (Player.chapters > 1) chapters() else back() } }
                Row(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    IconButton({ touch(); Player.previous() }, modifier = Modifier.tvFocusRing(CircleShape)) { Icon(painterResource(R.drawable.ic_previous), tr("Previous"), Modifier.size(28.dp)) }
                    FilledIconButton({ touch(); Player.togglePause() }, Modifier.size(60.dp).focusRequester(playFocus)
                        .focusProperties { up = topFocus }.tvFocusRing(CircleShape)) {
                        Icon(painterResource(if (Player.paused) R.drawable.ic_play else R.drawable.ic_pause), if (Player.paused) tr("Play") else tr("Pause"), Modifier.size(34.dp))
                    }
                    IconButton({ touch(); Player.next() }, modifier = Modifier.tvFocusRing(CircleShape)) { Icon(painterResource(R.drawable.ic_next), tr("Next"), Modifier.size(28.dp)) }
                }
                Row(Modifier.weight(1f), Arrangement.spacedBy(8.dp)) { if (wide) { if (Player.chapters > 1) back(); forward() } }
            }
            @OptIn(ExperimentalLayoutApi::class)
            if (!wide) FlowRow(Modifier.fillMaxWidth().padding(top = 8.dp), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally)) { chapters(); back(); forward() }
        }
    }
}

// -------------------------------------------------------------------- panels

@Composable
private fun Head(text: String) = Text(text, Modifier.padding(top = 12.dp, bottom = 4.dp), style = MaterialTheme.typography.titleSmall)

@Composable
fun Pick(label: String, chosen: Boolean, enabled: Boolean = true, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(8.dp), focusedFill = Color(0xFF272833))
        .selectable(chosen, enabled, role = Role.RadioButton, onClick = onClick).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        RadioButton(chosen, null, enabled = enabled)
        Text(label, Modifier.padding(start = 12.dp), color = if (enabled) Color.Unspecified else MaterialTheme.colorScheme.outline)
    }
}

@Composable
private fun Toggle(label: String, on: Boolean, enabled: Boolean = true, note: String? = null, set: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().tvFocusRing(RoundedCornerShape(8.dp), focusedFill = Color(0xFF272833))
        .toggleable(on, enabled, role = Role.Switch, onValueChange = set).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (note != null) Text(note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(on, null, enabled = enabled)
    }
}

@Composable
private fun <T> Chips(options: List<Pair<T, String>>, chosen: T, set: (T) -> Unit) {
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (v, label) ->
            FilterChip(v == chosen, { set(v) }, { Text(label) }, modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)))
        }
    }
}

@Composable
private fun Level(label: String, value: Float, range: ClosedFloatingPointRange<Float>, show: (Float) -> String, set: (Float) -> Unit) {
    Row(Modifier.fillMaxWidth()) { Text(label, Modifier.weight(1f)); Text(show(value)) }
    Slider(value, set, modifier = Modifier.tvFocusRing(), valueRange = range)
}

@Composable
private fun ColourPanel() {
    Pick(if (Player.autoLook) tr("Automatic ({1})", tr(Player.look.label)) else tr("Automatic"), Player.autoLook) { Player.chooseLook(null) }
    Look.ALL.forEach { l ->
        // the DVis shaders undo cinema PQ, which nothing but a DCP carries
        val enabled = (!l.needsHdr || Player.displayIsHdr) && (!l.key.startsWith("dvis") || Player.dcp != null)
        Pick(tr(l.label), !Player.autoLook && Player.look == l, enabled) { Player.chooseLook(l) }
    }
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Toggle(tr("HDR pass-through"), Player.passthrough, Player.displayIsHdr && Player.vulkan,
        when {
            !Player.displayIsHdr -> tr("This screen does not report HDR10 support")
            !Player.vulkan -> tr("Needs the Vulkan renderer")
            else -> tr("Sends HDR to the screen instead of converting it")
        }) { Player.choosePassthrough(it) }
    Head(tr("Tone-mapping curve"))
    Chips(listOf<Pair<String?, String>>(null to tr("Preset")) + Look.CURVES.map { it to it }, Player.curve) { Player.chooseCurve(it) }
    Head(tr("Target peak (nits)"))
    Chips(listOf<Pair<Int?, String>>(null to tr("Preset")) + Look.PEAKS.map { it to "$it" }, Player.peak) { Player.choosePeak(it) }
    Head(tr("3D LUT"))
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { it?.let(Player::loadLut) }
    Player.lut?.let { Text(it.name.removePrefix("lut-"), color = MaterialTheme.colorScheme.onSurfaceVariant) }
    Row {
        TextButton({ pick.launch(arrayOf("*/*")) }, modifier = Modifier.tvFocusRing()) { Text(tr("Load .cube or .3dl")) }
        if (Player.lut != null) TextButton({ Player.loadLut(null) }, modifier = Modifier.tvFocusRing()) { Text(tr("Remove")) }
    }
}

@Composable
private fun PicturePanel() {
    Head(tr("Shape"))
    Look.ASPECTS.forEach { (label, value) -> Pick(tr(label), Player.aspect == value) { Player.chooseAspect(value) } }
    Level(tr("Zoom"), Player.zoom, Player.ZOOM, { "${(it * 100).roundToInt()}%" }) { Player.chooseZoom((it * 100).roundToInt() / 100f) }
    Head(tr("DCP sharpness"))
    Chips(Proxy.entries.map { it to it.label }, Player.proxy) { Player.chooseProxy(it) }
    Text(tr("Sharper takes more work to decode. Go down a step if playback stutters."), Modifier.padding(bottom = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    for (name in listOf("brightness", "contrast", "gamma", "saturation", "hue"))
        Level(tr(name.replaceFirstChar { it.uppercase() }), Player.picture[name] ?: 0f, -100f..100f, { "${it.roundToInt()}" }) { Player.setPicture(name, it.roundToInt().toFloat()) }
    TextButton({ Player.resetPicture() }, modifier = Modifier.tvFocusRing()) { Text(tr("Reset")) }
    Toggle(tr("A/B wipe"), Player.wipe != null, Player.look.shader != null || Player.peak != null,
        tr("Right of the line is without the preset's shader. Drag across the picture to move it.")) { Player.chooseWipe(if (it) 0.5f else null) }
}

@Composable
private fun TracksPanel() {
    var adding by remember { mutableStateOf("sub") }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { Player.addTrack(adding, it) } }
    for ((type, name) in listOf("audio" to tr("Audio"), "sub" to tr("Subtitles"))) {
        val list = Player.tracks.filter { it.type == type }
        Head(name)
        Pick(tr("Off"), list.none { it.selected }) { Player.selectTrack(type, "no") }
        list.forEach { t -> Pick(t.label.ifEmpty { tr("Track {1}", t.id) }, t.selected) { Player.selectTrack(type, t.id) } }
        TextButton({ adding = type; pick.launch(arrayOf("*/*")) }, modifier = Modifier.tvFocusRing()) { Text(tr("Add from a file")) }
        if (type == "audio") { AudioDelay(); AudioPassThrough() }
        else Level(tr("Delay"), Player.sync["sub-delay"]!!, -5f..5f, { tr("{1} s", "%.2f".format(it)) }) { Player.setSync("sub-delay", (it * 20).roundToInt() / 20f) }
    }
    Head(tr("Subtitle position and size"))
    Level(tr("Position"), 100 - Player.captions["sub-pos"]!!, 0f..100f, { if (it == 0f) tr("Bottom") else tr("{1}% up", it.roundToInt()) }) { Player.setCaptions("sub-pos", 100f - it.roundToInt()) }
    Level(tr("Size"), Player.captions["sub-scale"]!!, 0.5f..3f, { "${(it * 100).roundToInt()}%" }) { Player.setCaptions("sub-scale", (it * 20).roundToInt() / 20f) }
}

/** A slider for the last 5 seconds either way, and buttons that carry it as far as needed. */
@Composable
private fun AudioDelay() {
    val delay = Player.sync["audio-delay"]!!
    var centre by remember(Player.item) { mutableFloatStateOf(0f) }
    centre = delayCentre(centre, delay)
    Level(tr("Delay"), delay, centre - 5..centre + 5, { tr("{1} s", "%+.2f".format(it)) }) { Player.setAudioDelay((it * 20).roundToInt() / 20f) }
    Text(tr("Plus plays the sound later, minus earlier."), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(-10, -1, 1, 10).forEach { by ->
            AssistChip({ centre = (centre + by).coerceIn(-MAX_DELAY, MAX_DELAY); Player.setAudioDelay(delay + by) },
                { Text(tr("{1} s", "%+d".format(by))) }, modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)))
        }
        AssistChip({ centre = 0f; Player.setAudioDelay(0f) }, { Text(tr("Reset")) },
            modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)), enabled = delay != 0f)
    }
}

/** Sends compressed codecs untouched so that the TV or a receiver can decode them. */
@Composable
private fun AudioPassThrough() {
    HorizontalDivider(Modifier.padding(vertical = 8.dp))
    Toggle(tr("Audio pass-through"), Player.audioPassthrough,
        note = tr("Sends compressed sound to the TV or receiver without decoding it")) { Player.chooseAudioPassThrough(it) }
    if (!Player.audioPassthrough) return
    @OptIn(ExperimentalLayoutApi::class)
    FlowRow(Modifier.padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        SpdifCodec.entries.forEach { codec ->
            val on = codec in Player.audioCodecs
            FilterChip(on, { Player.chooseAudioCodec(codec, !on) }, { Text(tr(codec.label)) },
                modifier = Modifier.tvFocusRing(RoundedCornerShape(8.dp)))
        }
    }
    Text(tr("Optical carries AC-3, E-AC-3 and DTS only. DTS-HD and TrueHD need HDMI."), Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text(tr("The TV's own digital audio output must also be set to bitstream, not PCM."), Modifier.padding(top = 4.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
}

@Composable
private fun QueuePanel() {
    Chips(listOf(Repeat.OFF to tr("No repeat"), Repeat.ALL to tr("Repeat all"), Repeat.ONE to tr("Repeat one")), Player.repeat) { Player.chooseRepeat(it) }
    Toggle(tr("Shuffle"), Player.shuffle) { Player.chooseShuffle(it) }
    Player.queue.items.forEachIndexed { i, f -> Pick(f.name, f == Player.item) { Player.playAt(i) } }
}

@Composable
private fun MorePanel() {
    Level(tr("Speed"), Player.sync["speed"]!!, 0.25f..3f, { "%.2fx".format(it) }) { Player.setSync("speed", (it * 20).roundToInt() / 20f) }
    var goTo by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val focus = LocalFocusManager.current
    val go = { wrong = !Player.goTo(goTo); if (!wrong) focus.clearFocus() }
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(goTo, { goTo = it; wrong = false }, Modifier.weight(1f), singleLine = true, isError = wrong,
            label = { Text(tr("Go to time or frame")) }, placeholder = { Text(tr("{1} or {2}", "1:02:03", "1440")) },
            keyboardActions = KeyboardActions { go() })
        TextButton(go, modifier = Modifier.tvFocusRing()) { Text(tr("Go")) }
    }
    TextButton({ Player.abRepeat() }, modifier = Modifier.tvFocusRing()) { Text(tr("A-B repeat: set A, set B, off")) }
    TextButton({ Player.toggleStats() }, modifier = Modifier.tvFocusRing()) { Text(tr("Playback statistics")) }
    Toggle(tr("Hardware decoding"), Player.hardware,
        note = tr("Uses the TV's MediaCodec decoder. mpv copies the frames for HDR and Dolby Vision colour processing.")) { Player.chooseHardware(it) }
    Toggle(tr("Vulkan renderer"), Player.vulkan, note = tr("Turn off if the picture is black or broken. HDR looks best with it, and pass-through needs it.")) { Player.chooseVulkan(it) }
    Text(tr("Display reports: {1}", Player.displayCapabilities()), Modifier.padding(top = 8.dp),
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    LanguageButton(Modifier.tvFocusRing())
    Head(tr("About this file"))
    val info by produceState(emptyList<Pair<String, String>>()) { while (true) { value = Player.info(); delay(1000) } }
    info.forEach { (k, v) ->
        Column(Modifier.padding(vertical = 4.dp)) {
            Text(k, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(v)
        }
    }
}
