package app.boobplayer

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** The app's text in the chosen language. [english] is the key in the language file; {1}, {2}... stand for [values]. */
fun tr(english: String, vararg values: Any): String {
    val text = Lang.words[english] ?: english
    // in one pass, as a film's title may itself contain {2}
    return if (values.isEmpty()) text
    else Regex("\\{(\\d)\\}").replace(text) { values.getOrNull(it.groupValues[1].toInt() - 1)?.toString() ?: it.value }
}

/** A language file is one flat JSON object: English text to translation, and its own name under "language". Blanks count as missing. */
fun parseLanguage(json: String): Map<String, String> {
    val o = JSONObject(json.removePrefix("\uFEFF")) // Notepad puts that in front
    return o.keys().asSequence().mapNotNull { k -> (o.opt(k) as? String)?.takeIf { it.isNotBlank() }?.let { k to it } }.toMap()
}

/** [error] says what is wrong with a file that cannot be used. */
class Language(val file: String, val name: String, val error: String? = null)

object Lang {
    const val PLACE = "Cinema Player/Languages"
    private val folder by lazy { File(Environment.getExternalStorageDirectory(), PLACE) }
    private val prefs by lazy { Player.app.getSharedPreferences("settings", Context.MODE_PRIVATE) }

    internal var words by mutableStateOf(emptyMap<String, String>())
    var chosen by mutableStateOf<String?>(null); private set // a file name; null is the built-in English

    private fun read(name: String): Map<String, String> {
        val file = File(folder, name)
        require(file.length() < 1 shl 20) { "The file is too large" }
        return parseLanguage(file.readText())
    }

    /** A file that is gone or broken leaves the app in English. */
    fun start() { prefs.getString("language", null)?.let { name -> runCatching { words = read(name); chosen = name } } }

    fun choose(name: String?) {
        words = name?.let { runCatching { read(it) }.getOrNull() ?: return }.orEmpty()
        chosen = name
        prefs.edit().putString("language", name).apply()
    }

    /** A file without a name of its own is a template nobody has filled in yet. */
    fun all(): List<Language> = folder.listFiles().orEmpty().filter { it.isFile && it.extension.equals("json", true) }.mapNotNull { f ->
        runCatching { read(f.name)["language"]?.let { Language(f.name, it) } }
            .getOrElse { Language(f.name, f.name, it.message.orEmpty().lineSequence().first().take(120)) }
    }.sortedBy { it.name.lowercase() }

    /** Copies a file into the folder and chooses it. Returns what to tell the user. */
    fun add(uri: Uri): String {
        val text = runCatching { Player.app.contentResolver.openInputStream(uri)!!.use { it.readNBytesCompat(1 shl 20) }.decodeToString() }
            .getOrElse { return tr("That file could not be opened") }
        val name = runCatching { parseLanguage(text)["language"] }.getOrNull() ?: return tr("That is not a language file")
        val file = File(folder, File(Player.nameOf(uri).ifEmpty { name }).name.removeSuffix(".json") + ".json")
        return runCatching {
            folder.mkdirs()
            // someone may have edited the one that is there
            if (file.exists() && file.readText() != text) file.copyTo(File(file.path + ".bak"), true)
            file.writeText(text)
            choose(file.name)
            tr("Added {1}", name)
        }.getOrElse { tr("That file could not be saved") }
    }

    /** Never replaces one that is there: a translation may have been started in it. */
    fun saveTemplate(): String = runCatching {
        val file = File(folder, "template-${Player.version}.json")
        folder.mkdirs()
        if (!file.exists()) Player.app.assets.open("en.json").use { i -> file.outputStream().use { i.copyTo(it) } }
        tr("The template is {1}", "$PLACE/${file.name}")
    }.getOrElse { tr("That file could not be saved") }

    private fun java.io.InputStream.readNBytesCompat(limit: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream(); val part = ByteArray(8192)
        while (true) { val n = read(part); if (n < 0) return out.toByteArray(); out.write(part, 0, n); check(out.size() < limit) }
    }
}

@Composable
fun LanguageButton(modifier: Modifier = Modifier) {
    var open by remember { mutableStateOf(false) }
    TextButton({ open = true }, modifier = modifier) {
        Icon(painterResource(R.drawable.ic_language), null, Modifier.size(20.dp))
        Text(tr("Language"), Modifier.padding(start = 8.dp), maxLines = 1)
    }
    if (!open) return
    var note by remember { mutableStateOf<String?>(null) }
    val files by produceState(emptyList<Language>(), note, Lang.chosen) { value = withContext(Dispatchers.IO) { Lang.all() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> uri?.let { note = Lang.add(it) } }
    AlertDialog({ open = false }, { TextButton({ open = false }) { Text(tr("Close")) } }, title = { Text(tr("Language")) }, text = {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Pick("English", Lang.chosen == null) { Lang.choose(null) }
            files.forEach { l ->
                Pick(l.name, Lang.chosen == l.file, l.error == null) { Lang.choose(l.file) }
                l.error?.let { Text(it, Modifier.padding(start = 48.dp), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            Text(tr("Anyone can make a language: save the template, translate the right-hand side, and put the language's name at the top. Files in {1} show up here.", Lang.PLACE),
                style = MaterialTheme.typography.bodySmall)
            TextButton({ pick.launch(arrayOf("*/*")) }) { Text(tr("Add a language file")) }
            TextButton({ note = Lang.saveTemplate() }) { Text(tr("Save the template")) }
            note?.let { Text(it) }
        }
    })
}
