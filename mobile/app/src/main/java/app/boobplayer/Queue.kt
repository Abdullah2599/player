package app.boobplayer

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import org.json.JSONArray
import org.json.JSONObject

val MEDIA_EXTENSIONS = setOf(
    "mp4", "m4v", "mkv", "avi", "mov", "webm", "ts", "m2ts", "mts", "wmv", "flv",
    "mpg", "mpeg", "mxf", "3gp", "hevc", "h265", "264", "ivf", "mp3", "flac", "wav", "m4a",
)

/** Orders embedded numbers by value: E2 before E10. */
val naturalOrder = Comparator<String> { a, b ->
    val split = Regex("\\d+|\\D+")
    val x = split.findAll(a.lowercase()).map { it.value }.toList()
    val y = split.findAll(b.lowercase()).map { it.value }.toList()
    for (i in 0 until minOf(x.size, y.size)) {
        val p = x[i]; val q = y[i]
        val c = if (p[0].isDigit() && q[0].isDigit()) p.toBigInteger().compareTo(q.toBigInteger())
        else if (p[0].isDigit() != q[0].isDigit()) (if (p[0].isDigit()) -1 else 1)
        else p.compareTo(q)
        if (c != 0) return@Comparator c
    }
    x.size - y.size
}

enum class Repeat { OFF, ALL, ONE }

/** The play queue. Items are media files or DCP folders. */
class PlayQueue(private val random: kotlin.random.Random = kotlin.random.Random.Default) {
    var items: List<File> = emptyList(); private set
    var index = -1; private set
    var repeat = Repeat.OFF
    var shuffle = false

    val current get() = items.getOrNull(index)

    fun set(files: List<File>, start: File) {
        items = files
        index = files.indexOf(start)
    }

    fun select(i: Int): File? { if (i in items.indices) index = i; return current }

    /** [manual] is a tap on Next, which moves on even when repeating one item. Null at the end of the queue. */
    fun next(manual: Boolean): File? {
        if (items.isEmpty()) return null
        if (repeat == Repeat.ONE && !manual) return current
        if (shuffle && items.size > 1) return select((index + 1 + random.nextInt(items.size - 1)) % items.size)
        if (index + 1 < items.size) return select(index + 1)
        return if (repeat == Repeat.ALL) select(0) else null
    }

    fun previous(): File? =
        if (index > 0) select(index - 1) else if (repeat == Repeat.ALL) select(items.lastIndex) else current
}

/** Where to continue from, or 0 to start over. */
fun resumable(position: Double, duration: Double): Double =
    if (duration <= 0 || position < 5 || position >= duration - 10 || position >= duration * 0.95) 0.0 else position

data class Watched(val path: String, val title: String, val position: Double, val duration: Double)

/** Recently watched files with their positions, in one small JSON file. */
class History(private val file: File) {
    fun all(): List<Watched> = try {
        val a = JSONArray(file.readText())
        (0 until a.length()).map { a.getJSONObject(it) }
            .map { Watched(it.getString("path"), it.getString("title"), it.getDouble("position"), it.getDouble("duration")) }
    } catch (_: Exception) { emptyList() }

    fun record(entry: Watched) = write((listOf(entry) + all().filter { it.path != entry.path }).take(30))

    fun clear() = write(emptyList())

    fun positionOf(path: String) = all().firstOrNull { it.path == path }?.let { resumable(it.position, it.duration) } ?: 0.0

    private fun write(list: List<Watched>) {
        val a = JSONArray()
        list.forEach {
            a.put(JSONObject().put("path", it.path).put("title", it.title).put("position", it.position).put("duration", it.duration))
        }
        val tmp = File(file.path + ".tmp")
        try {
            tmp.writeText(a.toString())
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (_: java.io.IOException) { } // losing history must not stop playback
    }
}

/** Go To: "1:02:03", "2:03.5", "1:02:03:12" (frames last) or a plain frame number. Seconds, or null. */
fun parseGoTo(text: String, fps: Double): Double? {
    val t = text.trim()
    if (t.isEmpty()) return null
    if (':' !in t) return t.toLongOrNull()?.takeIf { it >= 0 && fps > 0 }?.let { it / fps }
    val parts = t.split(':').map { it.toDoubleOrNull()?.takeIf { v -> v >= 0 } ?: return null }
    return when (parts.size) {
        2 -> parts[0] * 60 + parts[1]
        3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
        4 -> if (fps > 0) parts[0] * 3600 + parts[1] * 60 + parts[2] + parts[3] / fps else null
        else -> null
    }
}

fun clock(sec: Double): String {
    val s = sec.toLong().coerceAtLeast(0)
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
