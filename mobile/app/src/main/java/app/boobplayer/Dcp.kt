package app.boobplayer

import java.io.File
import java.io.RandomAccessFile
import java.net.URLDecoder
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.w3c.dom.Node

/** One reel of a composition. Entry points and durations are in frames; every asset starts at its entry point. */
data class Reel(
    val index: Int,
    val picture: File?, val fps: Double, val pictureEntry: Int, val pictureFrames: Int,
    val sound: File?, val soundEntry: Int, val soundFrames: Int,
    val subtitle: File?, val subtitleEntry: Int,
) {
    val seconds get() = pictureFrames / fps
}

data class Dcp(
    val folder: File, val title: String, val reels: List<Reel>,
    val isDolbyVision: Boolean, val unsqueeze: Boolean, val is3d: Boolean, val encrypted: Boolean,
)

enum class Proxy(val label: String) { K1("1K"), K15("1.5K") }

class DcpException(message: String) : Exception(message)

/** Port of core/dcp_parser.py: only what playback needs. */
object DcpParser {
    // copying to a phone can add an ending to the name, such as ASSETMAP.txt; the plainest name wins
    private fun assetMap(folder: File) = folder.listFiles().orEmpty()
        .filter { it.isFile && it.name.substringBefore('.').equals("assetmap", true) }.minByOrNull { it.name.length }

    fun isDcp(folder: File) = folder.isDirectory && assetMap(folder) != null

    /** The package this folder stands for: itself, or the only thing in it, as unpacked archives often are. */
    fun find(folder: File): File? =
        if (isDcp(folder)) folder
        else folder.listFiles().orEmpty().filter { !it.name.startsWith(".") }.singleOrNull()?.takeIf { isDcp(it) }

    fun parse(folder: File): Dcp {
        val map = assetMap(folder) ?: throw DcpException(tr("No ASSETMAP in this folder"))
        val assets = HashMap<String, File>()
        for (asset in xml(map.inputStream().use { it.readBytes() }).all("Asset")) {
            val id = uuid(asset.text("Id"))
            val path = asset.all("Path").firstOrNull()?.textContent?.trim().orEmpty()
            if (id.isEmpty() || path.isEmpty()) continue
            // '+' is a plain character in these paths, not a space
            val file = File(folder, URLDecoder.decode(path.replace("+", "%2B"), "UTF-8").removePrefix("file://"))
            // an asset map can come from anywhere: never follow it out of the package
            if (file.canonicalPath.startsWith(folder.canonicalPath + File.separator)) assets[id] = file
        }
        val cpls = (assets.values + folder.listFiles().orEmpty())
            .filter { it.extension.equals("xml", true) && it.isFile }
            .distinctBy { it.canonicalPath }
            .sortedBy { it.name }
        for (file in cpls) {
            val root = try { xml(file.readBytes()) } catch (_: Exception) { continue }
            if (root.tag() == "CompositionPlaylist") return parseCpl(folder, file, root, assets)
        }
        throw DcpException(tr("No composition playlist (CPL) in this package"))
    }

    private fun parseCpl(folder: File, file: File, root: Element, assets: Map<String, File>): Dcp {
        val title = root.text("ContentTitleText").ifEmpty { folder.name }
        val note = root.text("AnnotationText")
        val rootRate = rate(root.text("EditRate"))
        val reels = root.all("Reel").mapIndexed { i, reel ->
            val list = reel.children().firstOrNull { it.tag() == "AssetList" } ?: reel
            fun find(vararg names: String) = names.firstNotNullOfOrNull { n -> list.children().firstOrNull { it.tag() == n } }
            val picture = find("MainPicture", "MainStereoscopicPicture")
            val sound = find("MainSound")
            val subtitle = find("MainSubtitle", "MainClosedCaption", "ClosedCaption")
            fun Element?.file() = this?.let { assets[uuid(it.text("Id"))] }
            fun Element?.entry() = this?.text("EntryPoint")?.toIntOrNull() ?: 0
            fun Element?.frames(): Int {
                if (this == null) return 0
                return text("Duration").toIntOrNull()
                    ?: ((text("IntrinsicDuration").toIntOrNull() ?: 0) - entry()).coerceAtLeast(0)
            }
            Reel(
                i + 1,
                picture.file(), rate(picture?.text("EditRate").orEmpty()) ?: rootRate ?: 24.0, picture.entry(), picture.frames(),
                sound.file(), sound.entry(), sound.frames(),
                subtitle.file(), subtitle.entry(),
            )
        }
        val names = listOf(folder.name, file.path, title, note, root.text("Issuer")) +
            reels.flatMap { listOfNotNull(it.picture?.path, it.sound?.path) }
        return Dcp(
            folder, title, reels,
            isDolbyVision = root.all("Luminance").any { (it.textContent.trim().toIntOrNull() ?: 0) >= 100 } ||
                root.all("ExtensionMetadata").any { "edr-metadata" in it.getAttribute("scope").lowercase() } ||
                listOf("dvis", "dolbyvision", "dolby vision", "dolby-vision").any { it in "$title $note ${file.path}".lowercase() },
            unsqueeze = isSqueezed(names.joinToString(" ")),
            is3d = root.all("MainStereoscopicPicture").isNotEmpty(),
            encrypted = root.all("KeyId").isNotEmpty(),
        )
    }

    /** IMAX laser-squeezed (-LS-) and 1.43:1 (C-143) naming tokens. */
    fun isSqueezed(text: String) =
        Regex("(?:^|[-_])(?:LS|C-?143|AR143)(?:[-_]|$)").containsMatchIn(text.uppercase())

    /**
     * Width of the JPEG 2000 frames in a picture MXF, read from the first codestream header,
     * or null when there is none near the start (an encrypted or MPEG-2 picture).
     */
    fun codestreamWidth(mxf: File): Int? {
        RandomAccessFile(mxf, "r").use { f ->
            val data = ByteArray(minOf(f.length(), 16L shl 20).toInt())
            f.readFully(data)
            for (i in 0 until data.size - 12) {
                if (data[i] == 0xFF.toByte() && data[i + 1] == 0x4F.toByte() &&
                    data[i + 2] == 0xFF.toByte() && data[i + 3] == 0x51.toByte()
                ) {
                    return (0..3).fold(0) { acc, k -> (acc shl 8) or (data[i + 8 + k].toInt() and 0xFF) }
                }
            }
        }
        return null
    }

    /** Wavelet levels to leave out for a picture about 1K or 2K wide. Each level halves it. */
    fun proxyLevels(width: Int, twoK: Boolean = false): Int {
        var levels = 0
        while (width shr levels > (if (twoK) 2200 else 1100) && levels < 5) levels++
        return levels
    }

    /**
     * What the JPEG 2000 decoder is told. There is no 1.5K in the file: it is the 2K picture without the two finest
     * layers (three passes each) of its last level, which costs about half as much on top of 1K as real 2K does.
     */
    fun decoderOptions(width: Int, proxy: Proxy): String {
        val levels = proxyLevels(width, proxy != Proxy.K1)
        val partial = proxy == Proxy.K15 && levels < proxyLevels(width) // a picture that is 1K already stays whole
        return "lowres=$levels" + if (partial) ",skip_passes=6" else ""
    }

    /** One mpv timeline over all reels: "edl://%len%path,start,length;..." */
    fun edl(parts: List<Triple<File, Double, Double>>): String = "edl://" + parts.joinToString(";") { (file, start, length) ->
        "%${file.path.toByteArray().size}%${file.path},${"%.6f".format(java.util.Locale.ROOT, start)}," +
            "%.6f".format(java.util.Locale.ROOT, length)
    }

    fun pictureEdl(dcp: Dcp): String {
        dcp.reels.forEach {
            if (it.picture?.isFile != true) throw DcpException(tr("Reel {1} has no picture file", it.index))
        }
        return edl(dcp.reels.map { Triple(it.picture!!, it.pictureEntry / it.fps, it.seconds) })
    }

    /** Null when a reel has no sound: a shorter sound timeline would put later reels out of sync. */
    fun soundEdl(dcp: Dcp): String? {
        if (dcp.reels.isEmpty() || dcp.reels.any { it.sound?.isFile != true }) return null
        return edl(dcp.reels.map { Triple(it.sound!!, it.soundEntry / it.fps, it.seconds) })
    }

    private fun uuid(s: String) = s.trim().lowercase().removePrefix("urn:uuid:")

    private fun rate(s: String): Double? {
        val p = s.trim().split(Regex("\\s+")).mapNotNull { it.toDoubleOrNull() }
        return when {
            p.size == 2 && p[1] > 0 && p[0] > 0 -> p[0] / p[1]
            p.size == 1 && p[0] > 0 -> p[0]
            else -> null
        }
    }
}

/** Port of core/dcp_subtitle_engine.py: SMPTE and Interop timed text to one SRT for the whole composition. */
object DcpSubtitles {
    data class Cue(val start: Double, val end: Double, val text: String)

    private val TIME = Regex("(\\d+):(\\d+):(\\d+)([:.,])(\\d+)")

    fun timecode(tc: String, fps: Double): Double {
        val (h, m, s, sep, f) = TIME.matchEntire(tc.trim())?.destructured ?: return 0.0
        val base = h.toInt() * 3600 + m.toInt() * 60 + s.toDouble()
        return base + when {
            sep != ":" -> "0.$f".toDouble()
            f.length == 3 -> f.toInt() / 250.0 // Interop: 250 ticks a second
            else -> f.toInt() / fps
        }
    }

    fun cues(reel: Reel, offset: Double): List<Cue> {
        val file = reel.subtitle?.takeIf { it.isFile } ?: return emptyList()
        val bytes = file.readBytes()
        val doc = if (file.extension.equals("mxf", true)) xmlInside(bytes) ?: return emptyList() else bytes
        return parse(doc, reel.fps, offset - reel.subtitleEntry / reel.fps, offset, offset + reel.seconds)
    }

    /** Cues moved by [shift] and cut to the reel, which runs from [from] to [to]. */
    fun parse(doc: ByteArray, fps: Double, shift: Double, from: Double, to: Double): List<Cue> {
        val root = try { xml(doc) } catch (_: Exception) { return emptyList() }
        // the document's own frame rate, when it has one, is what its timecodes count in
        val rate = root.text("TimeCodeRate").toDoubleOrNull()?.takeIf { it > 0 } ?: fps
        return root.all("Subtitle").mapNotNull { sub ->
            val start = maxOf(timecode(sub.getAttribute("TimeIn"), rate) + shift, from)
            val end = minOf(timecode(sub.getAttribute("TimeOut"), rate) + shift, to)
            val text = sub.all("Text").joinToString("\n") { styled(it) }.trim()
            if (text.isEmpty() || end <= start) null else Cue(start, end, text)
        }
    }

    fun srt(dcp: Dcp): String? {
        var offset = 0.0
        val all = dcp.reels.flatMap { reel -> cues(reel, offset).also { offset += reel.seconds } }.sortedBy { it.start }
        if (all.isEmpty()) return null
        return all.withIndex().joinToString("") { (i, c) -> "${i + 1}\n${stamp(c.start)} --> ${stamp(c.end)}\n${c.text}\n\n" }
    }

    fun stamp(sec: Double): String {
        val ms = Math.round(sec * 1000).coerceAtLeast(0)
        return "%02d:%02d:%02d,%03d".format(java.util.Locale.ROOT, ms / 3600000, ms / 60000 % 60, ms / 1000 % 60, ms % 1000)
    }

    /** Text with italics and bold, including those inherited from the enclosing Font elements. */
    private fun styled(text: Element): String {
        fun yes(e: Element, name: String) = e.getAttribute(name).lowercase() in setOf("yes", "true", "1")
        fun bold(e: Element) = e.getAttribute("Weight").lowercase().startsWith("bold") || yes(e, "Bold")
        fun walk(n: Node, italic: Boolean, bold: Boolean): String = buildString {
            for (c in generateSequence(n.firstChild) { it.nextSibling }) {
                if (c is Element) append(walk(c, italic || yes(c, "Italic"), bold || bold(c)))
                else if (c.nodeType == Node.TEXT_NODE || c.nodeType == Node.CDATA_SECTION_NODE) {
                    var s = c.nodeValue.trim('\r', '\n')
                    if (s.isNotBlank()) {
                        if (italic) s = "<i>$s</i>"
                        if (bold) s = "<b>$s</b>"
                    }
                    append(s)
                }
            }
        }
        val parents = generateSequence(text as Node) { it.parentNode }.filterIsInstance<Element>().toList()
        return walk(text, parents.any { yes(it, "Italic") }, parents.any { bold(it) })
            .replace(Regex("</i>(\\s*)<i>"), "$1").replace(Regex("</b>(\\s*)<b>"), "$1").trim()
    }

    private fun xmlInside(data: ByteArray): ByteArray? {
        val s = String(data, Charsets.ISO_8859_1) // one char per byte, so indexes are byte offsets
        val start = listOf("<?xml", "<SubtitleReel", "<DCSubtitle").map { s.indexOf(it) }.firstOrNull { it >= 0 } ?: return null
        for (tag in listOf("SubtitleReel>", "DCSubtitle>")) {
            val m = Regex("</(?:\\w+:)?$tag").find(s, start) ?: continue
            return data.copyOfRange(start, m.range.last + 1)
        }
        return null
    }
}

private fun xml(data: ByteArray): Element {
    val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true; isExpandEntityReferences = false }
    val builder = factory.newDocumentBuilder()
    // packages come from anywhere: never load anything a document points at
    builder.setEntityResolver { _, _ -> org.xml.sax.InputSource(java.io.StringReader("")) }
    return builder.parse(data.inputStream()).documentElement
}

private fun Element.tag(): String = localName ?: tagName.substringAfter(':')
private fun Element.children(): List<Element> = generateSequence(firstChild) { it.nextSibling }.filterIsInstance<Element>().toList()
private fun Element.text(name: String): String = children().firstOrNull { it.tag() == name }?.textContent?.trim().orEmpty()
private fun Element.all(name: String): List<Element> =
    children().flatMap { (if (it.tag() == name) listOf(it) else emptyList()) + it.all(name) }
