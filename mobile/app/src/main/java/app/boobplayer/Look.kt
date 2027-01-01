package app.boobplayer

/**
 * One colour preset: mpv properties and an optional shader. The values are those of the desktop
 * player's core/tonemap_engine.py; [BASE] is applied first so nothing is left over from the last one.
 */
class Look(val key: String, val label: String, val shader: String? = null, val needsHdr: Boolean = false, private vararg val set: Pair<String, String>) {
    val properties: Map<String, String> get() = BASE + set

    companion object {
        val BASE = mapOf(
            "tone-mapping" to "auto", "target-prim" to "auto", "target-trc" to "auto", "target-peak" to "auto",
            "hdr-compute-peak" to "no", "hdr-contrast-recovery" to "0", "gamut-mapping-mode" to "auto",
            "target-colorspace-hint" to "no", "contrast" to "0", "saturation" to "0", "dovi-trim" to "no", "vf" to "",
        )
        private val SDR = arrayOf("target-prim" to "bt.709", "target-trc" to "gamma2.2", "target-peak" to "100")
        private val HDR = arrayOf(
            "target-prim" to "bt.2020", "target-trc" to "pq", "target-peak" to "1000",
            "gamut-mapping-mode" to "clip", "target-colorspace-hint" to "yes",
        )
        // Hands the stored PQ values to the shader. mpv would otherwise convert them as if they
        // were ordinary 48-nit cinema XYZ. The raw_xyz part is our patch to mpv.
        private const val RAW_XYZ = "format=colormatrix=rgb:primaries="

        private fun sdr(key: String, label: String, curve: String) = Look(
            key, label, "hdr_sdr_peak_100", false, *SDR,
            "tone-mapping" to curve, "hdr-compute-peak" to "yes", "hdr-contrast-recovery" to "0.35",
        )

        val ALL = listOf(
            Look("standard", "Standard (Rec.709)", null, false, "tone-mapping" to "clip", "target-prim" to "bt.709", "target-trc" to "gamma2.2"),
            sdr("hdr10_sdr", "HDR10 / HDR10+ to SDR", "spline"),
            Look("hlg_sdr", "HLG to SDR", "cinema_contrast_punch", false, *SDR, "tone-mapping" to "bt.2390",
                "hdr-compute-peak" to "yes", "gamut-mapping-mode" to "perceptual", "contrast" to "10", "saturation" to "12"),
            Look("dv_p5_sdr", "Dolby Vision P5 to SDR", "cinema_contrast_punch", false, *SDR, "tone-mapping" to "spline",
                "hdr-compute-peak" to "yes", "gamut-mapping-mode" to "perceptual", "contrast" to "8", "saturation" to "10"),
            Look("dv_p20_sdr", "Dolby Vision P20 to SDR (RPU trim)", null, false, *SDR, "tone-mapping" to "spline",
                "gamut-mapping-mode" to "perceptual", "dovi-trim" to "yes"),
            Look("dci", "DCP cinema", "dci_monitor_look", false, *SDR, "tone-mapping" to "clip",
                "gamut-mapping-mode" to "absolute"), // no vf=format=rgb48le: here it would convert XYZ twice
            Look("dvis_sdr", "DVis DCP to SDR", "dvis_dcp_to_sdr", false, *SDR, "tone-mapping" to "clip",
                "gamut-mapping-mode" to "clip", "vf" to "${RAW_XYZ}bt.709:gamma=gamma2.2"),
            sdr("hable", "Filmic (Hable)", "hable"),
            sdr("mobius", "Mobius", "mobius"),
            sdr("reinhard", "Reinhard", "reinhard"),
            Look("hdr10_hdr", "HDR10 output", null, true, *HDR, "tone-mapping" to "clip"),
            Look("dvis_hdr", "DVis DCP to HDR10 output", "dvis_dcp_to_hdr10", true, *HDR, "tone-mapping" to "clip",
                "vf" to "${RAW_XYZ}bt.2020:gamma=pq"),
        )

        fun of(key: String) = ALL.first { it.key == key }

        /** The preset for a source, as the desktop player picks it for an SDR display. */
        fun auto(doviProfile: Int?, gamma: String?, primaries: String?, dcp: Dcp?): Look = of(
            when {
                dcp != null -> if (dcp.isDolbyVision) "dvis_sdr" else "dci"
                doviProfile == 20 -> "dv_p20_sdr"
                doviProfile == 5 -> "dv_p5_sdr"
                gamma == "hlg" -> "hlg_sdr"
                gamma == "pq" -> "hdr10_sdr"
                else -> "standard"
            }
        )

        val CURVES = listOf("auto", "spline", "bt.2390", "st2094-40", "mobius", "reinhard", "hable", "clip")
        val PEAKS = listOf(80, 100, 150, 200, 300, 400, 600, 1000)
        val ASPECTS = listOf("Default" to "no", "1.43:1 (IMAX unsqueeze)" to "1.43", "16:9" to "1.7778", "4:3" to "1.3333", "2.39:1" to "2.39", "1.85:1" to "1.85")

        /**
         * A shader that leaves the right-hand part of the picture alone, for the A/B wipe:
         * [wipe] is where the split is, 1.0 being off.
         */
        fun withWipe(source: String): String {
            val hook = "vec4 hook() {"
            require(source.split(hook).size == 2) { "unexpected shader" }
            return "//!PARAM wipe\n//!DESC Everything right of this is left as it was\n//!TYPE float\n" +
                "//!MINIMUM 0.0\n//!MAXIMUM 1.0\n1.0\n\n" +
                source.replace(hook, "$hook\n    if (HOOKED_pos.x > wipe) return HOOKED_tex(HOOKED_pos);")
        }
    }
}
