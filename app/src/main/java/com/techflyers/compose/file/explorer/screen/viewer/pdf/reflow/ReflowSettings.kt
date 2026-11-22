package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.content.Context
import android.net.Uri
import kotlin.math.abs

/**
 * Port of KOReader's "kopt" (K2pdfopt) reflow configuration
 * (frontend/ui/data/koptoptions.lua + defaults.lua `DKOPTREADER_CONFIG_*`).
 *
 * KOReader name      -> field
 * text_wrap          -> [enabled]            (Reflow off/on)
 * font_size          -> [fontScale]          (presets + fine tuning, 0.1..3.0)
 * word_spacing       -> [wordGap]            (small / auto / large)
 * line_spacing       -> [lineSpacing]        (1.0 / 1.2 / 1.4)
 * justification      -> [justification]      (-1 auto, 0 left, 1 center, 2 right, 3 justify)
 * max_columns        -> [maxColumns]         (1..3)
 * writing_direction  -> [rtl]                (LTR / RTL)
 * quality            -> [quality]            (0.5 / 1.0 / 1.5)
 */
data class ReflowSettings(
    val enabled: Boolean = false,
    val fontScale: Float = 1.0f,
    val wordGap: WordGap = WordGap.AUTO,
    val lineSpacing: Float = 1.2f,
    val justification: Int = JUSTIFY_FULL,
    val maxColumns: Int = 2,
    val rtl: Boolean = false,
    val quality: Float = 1.0f,
    val useSerif: Boolean = true,
    /** true = real K2pdfopt (KOReader's compiled engine), false = Kotlin text re-flow fallback. */
    val useNativeEngine: Boolean = true,
    val pageMargin: Float = 0.10f,
    val contrast: Float = 1.0f,
    val detectIndent: Boolean = true,
    val pageCrop: Boolean = true,
    val colorOutput: Boolean = false
) {
    companion object {
        /** KOReader `FONT_SCALE_FACTORS`. */
        val FONT_SCALE_PRESETS = listOf(0.2f, 0.4f, 0.5f, 0.6f, 0.7f, 0.8f, 0.9f, 1.0f, 1.1f, 1.3f, 1.6f, 2.0f)

        /** KOReader `FONT_SCALE_DISPLAY_SIZE` (size each preset label is drawn at, in sp). */
        val FONT_SCALE_DISPLAY_SP = listOf(12, 14, 15, 16, 17, 18, 19, 20, 22, 25, 30, 35)

        const val FONT_STEP = 0.05f          // FineTuningFontSize delta
        const val FONT_MIN = 0.1f            // DKOPTREADER_CONFIG_FONT_SIZE: "range from 0.1 to 3.0"
        const val FONT_MAX = 3.0f

        const val JUSTIFY_AUTO = -1
        const val JUSTIFY_LEFT = 0
        const val JUSTIFY_CENTER = 1
        const val JUSTIFY_RIGHT = 2
        const val JUSTIFY_FULL = 3

        val LINE_SPACINGS = listOf(1.0f, 1.2f, 1.4f)
        val QUALITIES = listOf(0.5f, 1.0f, 1.5f)
        val PAGE_MARGINS = listOf(0.05f, 0.10f, 0.25f, 0.40f)
        val CONTRASTS = listOf(0.8f, 1.0f, 1.5f, 2.0f)
        val JUSTIFICATIONS = listOf(JUSTIFY_AUTO, JUSTIFY_LEFT, JUSTIFY_CENTER, JUSTIFY_RIGHT, JUSTIFY_FULL)
    }

    /** "FineTuningFontSize" event. */
    fun withFontDelta(delta: Float): ReflowSettings {
        val v = ((fontScale + delta) * 100f).let { Math.round(it) / 100f }
        return copy(fontScale = v.coerceIn(FONT_MIN, FONT_MAX))
    }

    /** Index of the preset equal to the current scale (underlined in the UI), or -1 after fine tuning. */
    fun presetIndex(): Int = FONT_SCALE_PRESETS.indexOfFirst { abs(it - fontScale) < 0.025f }

    /** Only the parameters that change page *analysis* of the Kotlin engine (not just drawing). */
    fun analysisKey(): Pair<Int, Boolean> = maxColumns to rtl
}

/**
 * KOReader `DKOPTREADER_CONFIG_WORD_SPACINGS = {0.05, -0.2, 0.375}` (small / auto / large) is passed
 * verbatim to K2pdfopt ([k2Value]). [spaceEm] is the equivalent extra space advance used by the Kotlin
 * fallback engine.
 */
enum class WordGap(val label: String, val k2Value: Double, val spaceEm: Float) {
    SMALL("small", 0.05, -0.10f),
    AUTO("auto", -0.2, 0f),
    LARGE("large", 0.375, 0.20f)
}

/**
 * Persistence equivalent of KOReader's per-document sidecar settings with a global fallback:
 * settings are saved for the document and also remembered as the defaults for the next document.
 */
class ReflowSettingsStore(context: Context) {

    private val prefs = context.applicationContext.getSharedPreferences("pdf_reflow_settings", Context.MODE_PRIVATE)

    fun load(docKey: String): ReflowSettings {
        val base = loadWithPrefix(GLOBAL, ReflowSettings())
        // `enabled` is strictly per document (KOReader keeps text_wrap per book, default off).
        val perDoc = loadWithPrefix(docKey, base.copy(enabled = false))
        return perDoc
    }

    fun save(docKey: String, s: ReflowSettings) {
        prefs.edit().apply {
            write(docKey, s)
            write(GLOBAL, s.copy(enabled = false))
        }.apply()
    }

    private fun loadWithPrefix(p: String, fallback: ReflowSettings): ReflowSettings {
        if (!prefs.contains("$p.fontScale") && p != GLOBAL) return fallback
        if (!prefs.contains("$p.fontScale")) return fallback
        return ReflowSettings(
            enabled = prefs.getBoolean("$p.enabled", fallback.enabled),
            fontScale = prefs.getFloat("$p.fontScale", fallback.fontScale),
            wordGap = WordGap.entries.getOrElse(prefs.getInt("$p.wordGap", fallback.wordGap.ordinal)) { WordGap.AUTO },
            lineSpacing = prefs.getFloat("$p.lineSpacing", fallback.lineSpacing),
            justification = prefs.getInt("$p.justification", fallback.justification),
            maxColumns = prefs.getInt("$p.maxColumns", fallback.maxColumns).coerceIn(1, 4),
            rtl = prefs.getBoolean("$p.rtl", fallback.rtl),
            quality = prefs.getFloat("$p.quality", fallback.quality),
            useSerif = prefs.getBoolean("$p.useSerif", fallback.useSerif),
            useNativeEngine = prefs.getBoolean("$p.native", fallback.useNativeEngine),
            pageMargin = prefs.getFloat("$p.pageMargin", fallback.pageMargin),
            contrast = prefs.getFloat("$p.contrast", fallback.contrast),
            detectIndent = prefs.getBoolean("$p.detectIndent", fallback.detectIndent),
            pageCrop = prefs.getBoolean("$p.pageCrop", fallback.pageCrop),
            colorOutput = prefs.getBoolean("$p.color", fallback.colorOutput)
        )
    }

    private fun android.content.SharedPreferences.Editor.write(p: String, s: ReflowSettings) {
        putBoolean("$p.enabled", s.enabled)
        putFloat("$p.fontScale", s.fontScale)
        putInt("$p.wordGap", s.wordGap.ordinal)
        putFloat("$p.lineSpacing", s.lineSpacing)
        putInt("$p.justification", s.justification)
        putInt("$p.maxColumns", s.maxColumns)
        putBoolean("$p.rtl", s.rtl)
        putFloat("$p.quality", s.quality)
        putBoolean("$p.useSerif", s.useSerif)
        putBoolean("$p.native", s.useNativeEngine)
        putFloat("$p.pageMargin", s.pageMargin)
        putFloat("$p.contrast", s.contrast)
        putBoolean("$p.detectIndent", s.detectIndent)
        putBoolean("$p.pageCrop", s.pageCrop)
        putBoolean("$p.color", s.colorOutput)
    }

    companion object {
        private const val GLOBAL = "global"

        fun keyFor(uri: Uri): String = "doc_" + uri.toString().hashCode().toUInt().toString(16)
    }
}
