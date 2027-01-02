package app.boobplayer

import java.io.File
import org.junit.Assert.*
import org.junit.Test

class LogicTest {
    private val repo = File("../../").canonicalFile
    private fun tmp() = java.nio.file.Files.createTempDirectory("boob").toFile()

    private fun dcp(dir: File, cplExtra: String = "", path: String = "pic.mxf", title: String = "Test_TLR"): Dcp {
        File(dir, "ASSETMAP.xml").writeText("""<AssetMap xmlns="http://www.smpte-ra.org/schemas/429-9/2007/AM"><AssetList>
            <Asset><Id>urn:uuid:AA</Id><ChunkList><Chunk><Path>$path</Path></Chunk></ChunkList></Asset>
            <Asset><Id>urn:uuid:bb</Id><ChunkList><Chunk><Path>snd%20one.mxf</Path></Chunk></ChunkList></Asset>
            <Asset><Id>urn:uuid:cc</Id><ChunkList><Chunk><Path>cc.xml</Path></Chunk></ChunkList></Asset></AssetList></AssetMap>""")
        listOf("pic.mxf", "snd one.mxf").forEach { File(dir, it).writeText("x") }
        File(dir, "cc.xml").writeText("""<d:SubtitleReel xmlns:d="http://www.smpte-ra.org/schemas/428-7/2010/DCST"><d:TimeCodeRate>24</d:TimeCodeRate><d:SubtitleList><d:Font Italic="yes">
            <d:Subtitle TimeIn="00:00:00:00" TimeOut="00:00:01:00"><d:Text>gone</d:Text></d:Subtitle>
            <d:Subtitle TimeIn="00:00:03:12" TimeOut="00:00:05:00"><d:Text>Hello</d:Text><d:Text>there</d:Text></d:Subtitle>
            <d:Subtitle TimeIn="00:00:11:00" TimeOut="00:00:40:00"><d:Text>late</d:Text></d:Subtitle></d:Font></d:SubtitleList></d:SubtitleReel>""")
        fun reel() = """<Reel><Id>urn:uuid:1</Id><AssetList>
            <MainPicture><Id>urn:uuid:aa</Id><EditRate>24 1</EditRate><IntrinsicDuration>500</IntrinsicDuration><EntryPoint>195</EntryPoint><Duration>240</Duration></MainPicture>
            <MainSound><Id>urn:uuid:bb</Id><EntryPoint>191</EntryPoint><Duration>240</Duration></MainSound>
            <ClosedCaption><Id>urn:uuid:cc</Id><EntryPoint>48</EntryPoint></ClosedCaption></AssetList></Reel>"""
        File(dir, "CPL_1.xml").writeText("""<CompositionPlaylist xmlns="http://www.smpte-ra.org/schemas/429-7/2006/CPL"><ContentTitleText>$title</ContentTitleText>$cplExtra<ReelList>${reel()}${reel()}</ReelList></CompositionPlaylist>""")
        return DcpParser.parse(dir)
    }

    @Test fun `every asset starts at its entry point`() {
        val d = tmp(); val dcp = dcp(d)
        assertEquals(2, dcp.reels.size)
        val pic = File(d.canonicalFile, "pic.mxf"); val p = dcp.reels[0].picture!!.path
        assertEquals(pic.canonicalPath, File(p).canonicalPath)
        assertEquals("edl://%${p.length}%$p,8.125000,10.000000;%${p.length}%$p,8.125000,10.000000", DcpParser.pictureEdl(dcp))
        assertTrue(DcpParser.soundEdl(dcp)!!.contains("snd one.mxf,7.958333,10.000000"))
        assertFalse(dcp.isDolbyVision); assertFalse(dcp.unsqueeze)
    }

    @Test fun `captions follow the entry point and the reel`() {
        val srt = DcpSubtitles.srt(dcp(tmp()))!!
        // 3.5 s in the file, minus 2 s entry point; the second reel is 10 s later
        assertEquals("1\n00:00:01,500 --> 00:00:03,000\n<i>Hello</i>\n<i>there</i>\n\n2\n00:00:09,000 --> 00:00:10,000\n<i>late</i>\n\n" +
            "3\n00:00:11,500 --> 00:00:13,000\n<i>Hello</i>\n<i>there</i>\n\n4\n00:00:19,000 --> 00:00:20,000\n<i>late</i>\n\n", srt)
        assertEquals(1.5, DcpSubtitles.timecode("00:00:01:125", 24.0), 1e-9) // Interop ticks
    }

    @Test fun `a package is found when wrapped or renamed`() {
        val outer = tmp(); val pkg = File(outer, "pkg").apply { mkdirs() }
        assertNull(DcpParser.find(outer))
        dcp(pkg)
        assertEquals(pkg, DcpParser.find(pkg)); assertEquals(pkg, DcpParser.find(outer))
        File(pkg, "ASSETMAP.xml").renameTo(File(pkg, "ASSETMAP.txt"))
        assertEquals(2, DcpParser.parse(DcpParser.find(outer)!!).reels.size)
        File(outer, "other").mkdirs(); assertNull(DcpParser.find(outer)) // more than one thing: a plain folder
    }

    @Test fun `an asset map cannot reach outside the package`() {
        val d = File(tmp(), "pkg").apply { mkdirs() }
        File(d.parentFile, "secret.mxf").writeText("x")
        assertNull(dcp(d, path = "../secret.mxf").reels[0].picture)
    }

    @Test fun `flags from names and metadata`() {
        assertTrue(DcpParser.isSqueezed("Avengers-IMX_FTR-LS_F"))
        assertTrue(DcpParser.isSqueezed("Film_TLR-1_C-143_EN"))
        assertFalse(DcpParser.isSqueezed("FALLS_ELSE_C-1435"))
        assertTrue(dcp(tmp(), title = "Film_TLR-6-2D-DVis_F").isDolbyVision)
    }

    @Test fun `picture is always about 1K`() {
        assertEquals(listOf(2, 2, 1, 1, 0), listOf(4096, 3996, 2048, 1998, 1024).map { DcpParser.proxyLevels(it) })
        assertEquals(listOf(1, 1, 0, 0, 0), listOf(4096, 3996, 2048, 1998, 1024).map { DcpParser.proxyLevels(it, twoK = true) })
        assertEquals("lowres=2", DcpParser.decoderOptions(4096, Proxy.K1))
        assertEquals("lowres=1,skip_passes=6", DcpParser.decoderOptions(4096, Proxy.K15))
        assertEquals("lowres=0,skip_passes=6", DcpParser.decoderOptions(1998, Proxy.K15))
        assertEquals("lowres=0", DcpParser.decoderOptions(1024, Proxy.K15))
        val f = File(tmp(), "p.mxf")
        f.writeBytes(ByteArray(70000) + byteArrayOf(-1, 0x4F, -1, 0x51, 0, 47, 0, 3, 0, 0, 0x0F, 0x9C.toByte(), 0, 0, 8, 0x70))
        assertEquals(3996, DcpParser.codestreamWidth(f))
        f.writeBytes(ByteArray(70000)); assertNull(DcpParser.codestreamWidth(f))
    }

    @Test fun `queue order repeat and shuffle`() {
        assertEquals(listOf("e1", "E2", "e10", "x"), listOf("x", "e10", "E2", "e1").sortedWith(naturalOrder))
        val f = listOf("a", "b", "c").map { File(it) }
        val q = PlayQueue(kotlin.random.Random(1)).apply { set(f, f[1]) }
        assertEquals(f[2], q.next(false)); assertNull(q.next(false))
        q.repeat = Repeat.ALL; assertEquals(f[0], q.next(false))
        q.repeat = Repeat.ONE; assertEquals(f[0], q.next(false)); assertEquals(f[1], q.next(true))
        q.shuffle = true; repeat(50) { val was = q.current; assertNotEquals(was, q.next(true)) }
    }

    @Test fun `history and resume`() {
        val h = History(File(tmp(), "h.json"))
        assertTrue(h.all().isEmpty())
        h.record(Watched("/a", "a", 50.0, 100.0)); h.record(Watched("/b", "b", 97.0, 100.0)); h.record(Watched("/a", "a", 60.0, 100.0))
        assertEquals(listOf("/a", "/b"), h.all().map { it.path })
        assertEquals(60.0, h.positionOf("/a"), 0.0); assertEquals(0.0, h.positionOf("/b"), 0.0)
    }

    @Test fun `go to accepts time and frames`() {
        assertEquals(3723.0, parseGoTo("1:02:03", 24.0)!!, 0.0)
        assertEquals(1.5, parseGoTo("0:00:01:12", 24.0)!!, 0.0)
        assertEquals(10.0, parseGoTo("240", 24.0)!!, 0.0)
        listOf("", "x", "1:x", "-3").forEach { assertNull(parseGoTo(it, 24.0)) }
    }

    @Test fun `presets match their sources and shaders exist`() {
        assertEquals("dv_p20_sdr", Look.auto(20, "pq", "bt.2020", null).key)
        assertEquals("hdr10_sdr", Look.auto(8, "pq", "bt.2020", null).key)
        assertEquals("standard", Look.auto(null, "bt.1886", "bt.2020", null).key) // wide-gamut SDR
        assertEquals("dvis_sdr", Look.auto(null, "st428", null, dcp(tmp(), title = "X_DVis_F")).key)
        for (s in Look.ALL.mapNotNull { it.shader } + Look.PEAKS.map { "hdr_sdr_peak_$it" }) {
            assertTrue(Look.withWipe(File(repo, "shaders/$s.glsl").readText()).contains("> wipe"))
        }
    }

    @Test fun `real packages when they are on this machine`() {
        val roots = System.getenv("BOOB_DCP") ?: return
        for (root in roots.split(File.pathSeparator)) real(root)
    }

    private fun real(root: String) {
        val dcp = DcpParser.parse(File(root))
        println("${dcp.title} dv=${dcp.isDolbyVision} reels=${dcp.reels.map { listOf(it.pictureEntry, it.soundEntry, it.subtitleEntry, it.pictureFrames) }} " +
            "width=${dcp.reels[0].picture?.takeIf { it.isFile }?.let(DcpParser::codestreamWidth)} cues=${dcp.reels.sumOf { DcpSubtitles.cues(it, 0.0).size }}")
    }

    @Test fun `pinching keeps the picture under the fingers and its edges off the screen`() {
        // 1000 wide, doubled around x = 250: the picture must then start at -250, a quarter of the way
        assertEquals(-0.5f, alignFor(0f, 1000f, 1000f, 2000f, 250f, 250f), 1e-4f)
        assertEquals(0f, alignFor(-0.5f, 1000f, 2000f, 2000f, 250f, 0f), 1e-4f)      // two fingers 250 to the left
        assertEquals(-1f, alignFor(-0.5f, 1000f, 2000f, 2000f, 250f, 900f), 1e-4f)   // no further than the edge
        assertEquals(0f, alignFor(-0.5f, 1000f, 2000f, 900f, 250f, 250f), 1e-4f)     // smaller than the screen: centred
        assertEquals(0f, alignFor(0.7f, 1000f, 800f, 1600f, 500f, 500f), 1e-4f)      // an old alignment does not count
    }

    @Test fun `the language template has every text of the app and nothing else`() {
        val sources = File("src/main/java/app/boobplayer").listFiles()!!.associate { it.name to it.readText() }
        val info = sources["Player.kt"]!!.substringAfter("fun info()")
        val used = sources.values.flatMap { Regex("\\btr\\(\"([^\"]+)\"").findAll(it).map { m -> m.groupValues[1] } } +
            Regex("[A-Z]+\\(\"(\\w+)\", R\\.").findAll(sources["PlayerScreen.kt"]!!).map { it.groupValues[1] } + // the tabs
            Regex("\\n +\"([^\"]+)\" to ").findAll(info).map { it.groupValues[1] } +
            listOf("Brightness", "Contrast", "Gamma", "Saturation", "Hue") + Look.ALL.map { it.label } +
            SpdifCodec.entries.map { it.label } +
            Look.ASPECTS.map { it.first }.filter { it.any(Char::isLetter) }
        val template = parseLanguage(File("src/main/assets/en.json").readText())
        assertEquals(used.toSortedSet().joinToString("\n"), template.keys.toSortedSet().joinToString("\n"))
        template.forEach { (k, v) -> assertEquals(k, v) }
    }

    @Test fun `the delay slider follows a delay out of its reach`() {
        assertEquals(0f, delayCentre(0f, -5f)); assertEquals(3f, delayCentre(3f, 7.95f))
        assertEquals(12f, delayCentre(0f, 12.3f)); assertEquals(0f, delayCentre(-30f, 0f))
    }

    @Test fun `external app directories map back to public storage roots`() {
        assertEquals("/storage/emulated/0", externalStorageRoot("/storage/emulated/0/Android/data/app.boobplayer/files"))
        assertEquals("/storage/1A2B-3C4D", externalStorageRoot("/storage/1A2B-3C4D/Android/data/app.boobplayer/files"))
        assertNull(externalStorageRoot("/storage/emulated/0/Download"))
        assertNull(externalStorageRoot("/data/user/0/app.boobplayer/files"))
        assertNull(externalStorageRoot("/storage/Android/foo"))
    }

    @Test fun `audio pass-through lists the chosen codecs for mpv`() {
        assertEquals("", SpdifCodec.list(false, setOf(SpdifCodec.AC3)))
        assertEquals("", SpdifCodec.list(true, emptySet()))
        assertEquals("ac3,eac3,dts", SpdifCodec.list(true, SpdifCodec.DEFAULT))
        assertEquals("dts-hd,truehd", SpdifCodec.list(true, setOf(SpdifCodec.TRUEHD, SpdifCodec.DTS_HD))) // in mpv's order
        assertEquals(SpdifCodec.DEFAULT, SpdifCodec.parse("ac3,eac3,dts"))
        assertEquals(setOf(SpdifCodec.AC3, SpdifCodec.TRUEHD), SpdifCodec.parse("ac3,unknown,truehd"))
        assertTrue(SpdifCodec.parse("").isEmpty()); assertTrue(SpdifCodec.parse(null).isEmpty())
    }

    @Test fun `a language file replaces only what it translates`() {
        try {
            Lang.words = parseLanguage("\uFEFF{\"language\": \"Test\", \"Fill\": \"Rellenar\", \"Fit\": \" \", \"Off\": 3, \"{1} of {2}\": \"{2}: {1} {9}\"}")
            assertEquals("Rellenar", tr("Fill")); assertEquals("Fit", tr("Fit")); assertEquals("Off", tr("Off")); assertEquals("Close", tr("Close"))
            assertEquals("b: {2} {9}", tr("{1} of {2}", "{2}", "b"))
        } finally { Lang.words = emptyMap() }
        assertThrows(org.json.JSONException::class.java) { parseLanguage("{\"Fill\": ") }
    }
}
