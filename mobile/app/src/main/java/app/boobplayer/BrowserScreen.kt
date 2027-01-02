package app.boobplayer

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private class Entry(val file: File, val dcp: File?) {
    val plays get() = dcp != null || file.isFile
    val target get() = dcp ?: file
}

private fun list(folder: File): List<Entry> = folder.listFiles().orEmpty()
    .filter { !it.name.startsWith(".") && (it.isDirectory || it.extension.lowercase() in MEDIA_EXTENSIONS) }
    .map { Entry(it, DcpParser.find(it)) }
    .sortedWith(compareBy<Entry> { it.plays }.thenBy(naturalOrder) { it.file.name })

@Composable
fun PermissionScreen(ask: () -> Unit) {
    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(24.dp), verticalArrangement = Arrangement.Center) {
        Text(tr("Allow access to your files"), style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(8.dp))
        Text(tr("Cinema Player plays files straight from your storage. A DCP is a whole folder, so it needs access to all files. It has no internet access."),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(24.dp))
        Button(ask, modifier = Modifier.tvFocusRing()) { Text(tr("Open settings")) }
    }
}

@Composable
fun BrowserScreen(path: String?, go: (String?) -> Unit) {
    val context = LocalContext.current
    var roots by remember { mutableStateOf(storageRoots(context)) }
    val folder = path?.let(::File)
    var entries by remember { mutableStateOf<List<Entry>?>(null) }
    var recent by remember { mutableStateOf(emptyList<Watched>()) }
    val firstFocus = remember(path) { FocusRequester() }
    var gaveFocus by remember(path) { mutableStateOf(false) }
    LaunchedEffect(path, folder) {
        entries = null
        withContext(Dispatchers.IO) {
            if (folder != null) entries = list(folder)
            else recent = Player.history.all().filter { File(it.path).exists() }
        }
    }
    LaunchedEffect(path, entries, recent, roots) {
        val ready = if (folder == null) roots.isNotEmpty() else entries != null
        if (!gaveFocus && ready) {
            runCatching { firstFocus.requestFocus() }
            gaveFocus = true
        }
    }
    val up = { go(if (roots.any { it.directory == folder }) null else folder?.parent) }
    BackHandler(path != null) { up() }

    fun open(file: File, around: List<Entry> = file.parentFile?.let(::list).orEmpty()) {
        // the whole folder becomes the queue
        val siblings = around.filter { it.plays }.map { it.target }
        Player.play(if (file in siblings) siblings else listOf(file), file)
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            if (path != null) IconButton(up) { Icon(painterResource(R.drawable.ic_back), tr("Back")) } else Spacer(Modifier.width(12.dp))
            Text(roots.firstOrNull { it.directory == folder }?.name ?: folder?.name ?: "Cinema Player", Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (path == null) {
                TextButton({ roots = storageRoots(context) }, modifier = Modifier.tvFocusRing()) { Text(tr("Refresh")) }
                LanguageButton(Modifier.tvFocusRing())
            }
        }
        LazyColumn(Modifier.weight(1f)) {
            if (path == null) {
                itemsIndexed(roots) { i, root ->
                    Line(R.drawable.ic_folder, root.name, root.directory.path,
                        if (i == 0) Modifier.focusRequester(firstFocus) else Modifier) { go(root.directory.path) }
                }
                if (recent.isNotEmpty()) item {
                    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Recent"), Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                        TextButton({ Player.history.clear(); recent = emptyList() }, modifier = Modifier.tvFocusRing()) { Text(tr("Clear")) }
                    }
                }
                items(recent) { w ->
                    val at = resumable(w.position, w.duration)
                    Line(R.drawable.ic_film, w.title, if (at > 0) tr("{1} of {2}", clock(at), clock(w.duration)) else clock(w.duration)) { open(File(w.path)) }
                }
            } else {
                val shown = entries
                if (shown?.isEmpty() == true) item {
                    Text(tr("No videos or folders here"), Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                if (shown.orEmpty().any { it.file.extension.equals("mxf", true) }) item {
                    Text(tr("If this is a DCP, its ASSETMAP file is missing from this folder, so it can't play as one. Copy the whole package again."),
                        Modifier.padding(16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(shown.orEmpty(), key = { _, e -> e.file.path }) { i, e ->
                    Line(if (e.plays) R.drawable.ic_film else R.drawable.ic_folder, e.file.name, if (e.dcp != null) "DCP" else null,
                        if (i == 0) Modifier.focusRequester(firstFocus) else Modifier) {
                        if (e.plays) open(e.target, shown.orEmpty()) else go(e.file.path)
                    }
                }
            }
        }
        Player.message?.let { Note(it, Modifier.padding(16.dp)) }
    }
}

@Composable
private fun Line(icon: Int, title: String, detail: String?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp).tvFocusRing(RoundedCornerShape(10.dp), focusedFill = Color(0xFF272833))
        .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.width(16.dp))
        Column {
            Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (detail != null) Text(detail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** A short message that goes away by itself; longer ones stay longer. */
@Composable
fun Note(text: String, modifier: Modifier = Modifier) {
    LaunchedEffect(text) { kotlinx.coroutines.delay(2000L + text.length * 50); Player.message = null }
    Surface(modifier, color = MaterialTheme.colorScheme.surfaceContainerHighest, shape = MaterialTheme.shapes.medium) {
        Text(text, Modifier.padding(horizontal = 16.dp, vertical = 12.dp))
    }
}
