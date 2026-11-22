package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.content.Context
import android.net.Uri
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.contentstream.PDFStreamEngine
import com.tom_roush.pdfbox.contentstream.operator.DrawObject
import com.tom_roush.pdfbox.contentstream.operator.Operator
import com.tom_roush.pdfbox.contentstream.operator.state.Concatenate
import com.tom_roush.pdfbox.contentstream.operator.state.Restore
import com.tom_roush.pdfbox.contentstream.operator.state.Save
import com.tom_roush.pdfbox.contentstream.operator.state.SetGraphicsStateParameters
import com.tom_roush.pdfbox.contentstream.operator.state.SetMatrix
import com.tom_roush.pdfbox.cos.COSBase
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.encryption.InvalidPasswordException
import com.tom_roush.pdfbox.pdmodel.graphics.form.PDFormXObject
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import java.io.File
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Reflow engine – the Prism port of KOReader's PDF reflow.
 *
 * KOReader (frontend/document/koptinterface.lua) hands each page bitmap to K2pdfopt, which
 *   1. finds text regions / columns with white-space projection ("XY cut"),
 *   2. cuts them into text lines and words,
 *   3. re-lays the words out into lines that fit the device width at the chosen zoom, word
 *      spacing, line spacing and justification,
 *   4. keeps figures as bitmaps.
 *
 * On Android we already have exact glyph geometry from PDFBox, so the same pipeline is done
 * on glyph rectangles instead of pixels (which also makes it exact and OCR-free for text PDFs):
 *   rows -> words -> column gutters (vertical white-space projection, up to `maxColumns`)
 *   -> bands / reading order (XY-cut) -> paragraphs (indent, leading, short-line and list
 *   heuristics) -> de-hyphenation -> cross column / cross page paragraph merging.
 * Re-wrapping to the screen is done by Compose ([ReflowView]) using [ReflowSettings].
 *
 * Extra clean-up K2pdfopt does implicitly by cropping: running headers, footers and page numbers
 * are detected (repeated margin text) and dropped.
 */
object ReflowEngine {

    private const val SAMPLE_PAGES = 12
    private const val MARGIN_ZONE = 0.085f

    fun stream(context: Context, uri: Uri, maxColumns: Int, rtl: Boolean): Flow<ReflowSnapshot> = flow {
        val app = context.applicationContext
        runCatching { PDFBoxResourceLoader.init(app) }
        emit(ReflowSnapshot())

        val src: File = try {
            copyToCache(app, uri)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            emit(ReflowSnapshot(error = "Unable to read document: ${e.message}", finished = true))
            return@flow
        }

        var doc: PDDocument? = null
        try {
            doc = PDDocument.load(src)
            val n = doc.numberOfPages
            if (n == 0) {
                emit(ReflowSnapshot(error = "Document has no pages", finished = true, sourceFile = src))
                return@flow
            }
            emit(ReflowSnapshot(pageCount = n, sourceFile = src))

            // ── Pass 1: document statistics from evenly spaced sample pages ────────────────
            val sample = sampleIndices(n, SAMPLE_PAGES)
            val marginCounts = HashMap<String, Int>()
            val fsHist = HashMap<Int, Int>()
            for (p in sample) {
                currentCoroutineContext().ensureActive()
                val raw = extractPage(doc, p, withImages = false) ?: continue
                raw.glyphs.forEach { g -> if (!g.isSpace) fsHist.merge((g.fs * 2f).toInt(), 1, Int::plus) }
                val seen = HashSet<String>()
                raw.rows.forEach { r -> if (r.inMarginZone(raw.pageH)) seen += r.key }
                seen.forEach { marginCounts.merge(it, 1, Int::plus) }
            }
            val threshold = max(2, Math.ceil(sample.size * 0.25).toInt())
            val repeated: Set<String> = if (sample.size < 2) emptySet()
            else marginCounts.filter { it.value >= threshold }.keys
            val bodyFs = weightedMedianKey(fsHist)?.let { it / 2f } ?: 10f

            // ── Pass 2: stream every page ─────────────────────────────────────────────────
            val builder = ParagraphBuilder(bodyFs)
            for (p in 0 until n) {
                currentCoroutineContext().ensureActive()
                val raw = extractPage(doc, p, withImages = true)
                if (raw != null) {
                    val flowItems = buildPageFlow(raw, p, maxColumns, rtl, repeated, bodyFs)
                    flowItems.forEach { builder.add(it) }
                }
                val done = p + 1
                if (done <= 3 || done % 4 == 0 || done == n) {
                    val last = done == n
                    if (last) builder.finish()
                    emit(
                        ReflowSnapshot(
                            blocks = if (last) builder.blocks() else builder.snapshot(),
                            pagesDone = done,
                            pageCount = n,
                            finished = last,
                            sourceFile = src
                        )
                    )
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: InvalidPasswordException) {
            emit(ReflowSnapshot(error = "This document is password protected. Unlock it first to use reflow.", finished = true))
        } catch (e: Throwable) {
            emit(ReflowSnapshot(error = "Reflow failed: ${e.message ?: e.javaClass.simpleName}", finished = true))
        } finally {
            runCatching { doc?.close() }
        }
    }.flowOn(Dispatchers.Default)

    // ──────────────────────────────────────────────────────────────────────────────────────
    // Source copy
    // ──────────────────────────────────────────────────────────────────────────────────────

    private fun copyToCache(context: Context, uri: Uri): File = ReflowSource.prepare(context, uri)

    private fun sampleIndices(n: Int, k: Int): List<Int> =
        if (n <= k) (0 until n).toList()
        else (0 until k).map { (it.toLong() * (n - 1) / (k - 1)).toInt() }.distinct()

    private fun weightedMedianKey(hist: Map<Int, Int>): Int? {
        if (hist.isEmpty()) return null
        val total = hist.values.sum()
        var acc = 0
        for (k in hist.keys.sorted()) {
            acc += hist.getValue(k)
            if (acc * 2 >= total) return k
        }
        return null
    }

    // ──────────────────────────────────────────────────────────────────────────────────────
    // Raw page extraction (PDFBox glyphs -> rows of words)
    // ──────────────────────────────────────────────────────────────────────────────────────

    internal class Glyph(
        val ch: String, val left: Float, val right: Float, val base: Float,
        val fs: Float, val bold: Boolean, val italic: Boolean, val dir: Int
    ) {
        val isSpace: Boolean get() = ch == " "
    }

    internal class Word(
        val text: String, val left: Float, val right: Float, val fs: Float,
        val bold: Boolean, val italic: Boolean
    ) {
        val center: Float get() = (left + right) / 2f
    }

    internal class Row(val words: List<Word>, val base: Float, val fs: Float) {
        val left: Float = words.minOf { it.left }
        val right: Float = words.maxOf { it.right }
        val key: String = normalizeKey(words.joinToString(" ") { it.text })
        fun inMarginZone(pageH: Float) = base < pageH * MARGIN_ZONE || base > pageH * (1f - MARGIN_ZONE)
    }

    internal class ImageRect(val x: Float, val y: Float, val w: Float, val h: Float)

    internal class RawPage(
        val pageW: Float, val pageH: Float,
        val glyphs: List<Glyph>, val rows: List<Row>, val images: List<ImageRect>
    )

    private class GlyphStripper : PDFTextStripper() {
        val positions = ArrayList<TextPosition>()
        override fun processTextPosition(text: TextPosition) {
            positions.add(text)
        }
    }

    private class ImageLocator : PDFStreamEngine() {
        val found = ArrayList<FloatArray>() // x, y, w, h in user space (bottom-left origin)

        init {
            addOperator(Concatenate())
            addOperator(DrawObject())
            addOperator(SetGraphicsStateParameters())
            addOperator(Save())
            addOperator(Restore())
            addOperator(SetMatrix())
        }

        override fun processOperator(operator: Operator, operands: List<COSBase>) {
            if (operator.name == "Do" && operands.isNotEmpty()) {
                val name = operands[0] as? COSName
                val xobj = name?.let { resources.getXObject(it) }
                if (xobj is PDImageXObject) {
                    val m = graphicsState.currentTransformationMatrix
                    found.add(floatArrayOf(m.translateX, m.translateY, m.scalingFactorX, m.scalingFactorY))
                } else if (xobj is PDFormXObject) {
                    showForm(xobj)
                }
            } else {
                super.processOperator(operator, operands)
            }
        }
    }

    private val LIGATURES = mapOf(
        '\uFB00' to "ff", '\uFB01' to "fi", '\uFB02' to "fl",
        '\uFB03' to "ffi", '\uFB04' to "ffl", '\uFB05' to "st", '\uFB06' to "st"
    )

    private fun cleanUnicode(u: String?): String {
        if (u.isNullOrEmpty()) return ""
        val sb = StringBuilder(u.length + 2)
        for (c in u) {
            when {
                c == '\u00AD' || c == '\u0000' -> {}
                c == '\u00A0' || c == '\u2007' || c == '\u202F' -> sb.append(' ')
                LIGATURES.containsKey(c) -> sb.append(LIGATURES.getValue(c))
                c.isISOControl() -> if (c == '\t') sb.append(' ')
                else -> sb.append(c)
            }
        }
        return sb.toString()
    }

    internal fun extractPage(doc: PDDocument, index: Int, withImages: Boolean): RawPage? {
        val page: PDPage = doc.getPage(index)
        val rotation = page.rotation
        val box = page.cropBox ?: page.mediaBox ?: return null
        val rotated = rotation == 90 || rotation == 270
        val pageW = if (rotated) box.height else box.width
        val pageH = if (rotated) box.width else box.height
        if (pageW <= 0f || pageH <= 0f) return null

        val stripper = GlyphStripper().apply {
            startPage = index + 1
            endPage = index + 1
        }
        runCatching { stripper.getText(doc) }

        val glyphs = ArrayList<Glyph>(stripper.positions.size)
        for (tp in stripper.positions) {
            val ch = cleanUnicode(tp.unicode)
            if (ch.isEmpty()) continue
            val isSpace = ch.isBlank()
            val fs = tp.fontSizeInPt.takeIf { it.isFinite() && it > 0.5f }
                ?: tp.yScale.takeIf { it.isFinite() && it > 0.5f } ?: tp.height.coerceAtLeast(1f)
            val fname = runCatching { tp.font?.name }.getOrNull()?.lowercase() ?: ""
            val fd = runCatching { tp.font?.fontDescriptor }.getOrNull()
            val bold = fd?.isForceBold == true || fname.contains("bold") || fname.contains("black") ||
                fname.contains("heavy") || fname.contains("semibold")
            val italic = fd?.isItalic == true || fname.contains("italic") || fname.contains("oblique")
            val x = tp.xDirAdj
            val w = tp.widthDirAdj.takeIf { it.isFinite() && it >= 0f } ?: 0f
            glyphs.add(
                Glyph(
                    if (isSpace) " " else ch, x, x + w, tp.yDirAdj, fs, bold, italic,
                    Math.round(tp.dir) % 360
                )
            )
        }
        if (glyphs.isEmpty() && !withImages) return RawPage(pageW, pageH, glyphs, emptyList(), emptyList())

        // keep only the dominant text direction (drops rotated margin text such as arXiv stamps)
        val kept: List<Glyph> = run {
            val byDir = glyphs.filter { !it.isSpace }.groupingBy { it.dir }.eachCount()
            val dom = byDir.maxByOrNull { it.value }?.key ?: 0
            glyphs.filter { it.dir == dom }
        }

        val rows = buildRows(kept)

        val images = ArrayList<ImageRect>()
        if (withImages && rotation == 0) {
            runCatching {
                val loc = ImageLocator()
                loc.processPage(page)
                for (f in loc.found) {
                    val w = abs(f[2]); val h = abs(f[3])
                    if (w < 36f || h < 28f) continue
                    val x = f[0] - box.lowerLeftX
                    val y = box.height - (f[1] - box.lowerLeftY) - h
                    if (x + w < 0 || y + h < 0 || x > pageW || y > pageH) continue
                    if (images.none { abs(it.x - x) < 2 && abs(it.y - y) < 2 && abs(it.w - w) < 2 }) {
                        images.add(ImageRect(x.coerceAtLeast(0f), y.coerceAtLeast(0f), min(w, pageW), min(h, pageH)))
                    }
                }
            }
        }
        return RawPage(pageW, pageH, kept, rows, images)
    }

    /** Group glyphs into text rows (same baseline) and split each row into words. */
    internal fun buildRows(glyphs: List<Glyph>): List<Row> {
        if (glyphs.isEmpty()) return emptyList()
        val sorted = glyphs.sortedBy { it.base }
        class Acc(var sum: Float, var n: Int, var fs: Float, val g: ArrayList<Glyph>)
        val accs = ArrayList<Acc>()
        for (g in sorted) {
            val last = accs.lastOrNull()
            if (last != null && abs(g.base - last.sum / last.n) <= 0.4f * max(g.fs, last.fs)) {
                last.g.add(g); last.sum += g.base; last.n++
                if (!g.isSpace) last.fs = max(last.fs, g.fs)
            } else {
                accs.add(Acc(g.base, 1, g.fs, arrayListOf(g)))
            }
        }
        val rows = ArrayList<Row>()
        for (a in accs) {
            val words = buildWords(a.g)
            if (words.isNotEmpty()) rows.add(Row(words, a.sum / a.n, medianOf(words.map { it.fs })))
        }
        return rows
    }

    private fun buildWords(rowGlyphs: List<Glyph>): List<Word> {
        val sorted = rowGlyphs.sortedBy { it.left }
        val words = ArrayList<Word>()
        val sb = StringBuilder()
        var wl = 0f; var wr = 0f; var fsMax = 0f; var boldN = 0; var itN = 0; var n = 0
        var prevRight = Float.NaN
        var lastCh = ""; var lastLeft = Float.NaN

        fun flush() {
            if (n > 0 && sb.isNotEmpty()) {
                words.add(Word(sb.toString(), wl, wr, fsMax, boldN * 2 > n, itN * 2 > n))
            }
            sb.setLength(0); n = 0; boldN = 0; itN = 0; fsMax = 0f
        }

        for (g in sorted) {
            if (g.isSpace) { flush(); prevRight = Float.NaN; continue }
            // fake-bold: the same glyph drawn twice at (almost) the same place
            if (g.ch == lastCh && !lastLeft.isNaN() && abs(g.left - lastLeft) < 0.25f * g.fs) continue
            if (!prevRight.isNaN() && g.left - prevRight > 0.22f * g.fs) flush()
            if (n == 0) wl = g.left
            sb.append(g.ch)
            n++
            if (g.bold) boldN++
            if (g.italic) itN++
            fsMax = max(fsMax, g.fs)
            wr = max(g.right, g.left)
            prevRight = if (prevRight.isNaN()) g.right else max(prevRight, g.right)
            lastCh = g.ch; lastLeft = g.left
        }
        flush()
        return words
    }

    // ──────────────────────────────────────────────────────────────────────────────────────
    // Layout analysis (K2pdfopt region / column detection on glyph boxes)
    // ──────────────────────────────────────────────────────────────────────────────────────

    internal class Line(
        val runs: List<StyledRun>,
        val text: String,
        val left: Float, val right: Float, val base: Float, val fs: Float,
        val allBold: Boolean, val wordCount: Int,
        val page: Int
    ) {
        var col = 0
        var band = 0
        var spanning = false
        var colLeft = left
        var colRight = right
        var pitchRef = fs * 1.2f
        val top: Float get() = base - fs * 0.8f
    }

    internal sealed interface FlowItem {
        class Text(val line: Line) : FlowItem
        class Img(val page: Int, val rect: ImageRect, val spanning: Boolean) : FlowItem
    }

    private class Item(val top: Float, val line: Line?, val img: ImageRect?, val col: Int, val spanning: Boolean)

    private fun lineFrom(words: List<Word>, base: Float, page: Int): Line {
        val runs = ArrayList<StyledRun>()
        var sb = StringBuilder()
        var cb = words[0].bold
        var ci = words[0].italic
        words.forEachIndexed { i, w ->
            if (i > 0) {
                sb.append(' ')
                if (w.bold != cb || w.italic != ci) {
                    runs.add(StyledRun(sb.toString(), cb, ci))
                    sb = StringBuilder()
                    cb = w.bold; ci = w.italic
                }
            }
            sb.append(w.text)
        }
        runs.add(StyledRun(sb.toString(), cb, ci))
        return Line(
            runs = runs,
            text = words.joinToString(" ") { it.text },
            left = words.first().left, right = words.last().right,
            base = base, fs = medianOf(words.map { it.fs }),
            allBold = words.all { it.bold }, wordCount = words.size, page = page
        )
    }

    /** Finds vertical white-space gutters (up to maxCols-1) using a coverage histogram over rows. */
    private fun detectGutters(rows: List<Row>, maxCols: Int): List<ClosedFloatingPointRange<Float>> {
        if (maxCols < 2 || rows.size < 8) return emptyList()
        val lefts = rows.flatMap { r -> r.words.map { it.left } }.sorted()
        val rights = rows.flatMap { r -> r.words.map { it.right } }.sorted()
        val totalWords = lefts.size
        if (totalWords < 40) return emptyList()
        val extL = lefts[(totalWords * 0.01f).toInt()]
        val extR = rights[min(totalWords - 1, (totalWords * 0.99f).toInt())]
        val extW = extR - extL
        if (extW < 100f) return emptyList()

        val bin = 2f
        val nBins = (extW / bin).toInt() + 2
        val diff = IntArray(nBins + 1)
        for (r in rows) for (w in r.words) {
            val a = ((w.left - extL) / bin).toInt().coerceIn(0, nBins - 1)
            val b = ((w.right - extL) / bin).toInt().coerceIn(0, nBins - 1)
            diff[a]++; diff[b + 1]--
        }
        val cover = IntArray(nBins)
        var run = 0
        for (i in 0 until nBins) { run += diff[i]; cover[i] = run }

        val maxCover = max(1, (rows.size * 0.05f).toInt())
        val minBins = max(4, (max(8f, extW * 0.02f) / bin).toInt())
        val from = (extW * 0.12f / bin).toInt()
        val to = nBins - from

        data class Cand(val a: Int, val b: Int)
        val cands = ArrayList<Cand>()
        var s = -1
        for (i in from until to) {
            if (cover[i] <= maxCover) { if (s < 0) s = i }
            else if (s >= 0) { if (i - s >= minBins) cands.add(Cand(s, i - 1)); s = -1 }
        }
        if (s >= 0 && to - s >= minBins) cands.add(Cand(s, to - 1))

        val chosen = ArrayList<Cand>()
        for (c in cands.sortedByDescending { it.b - it.a }) {
            if (chosen.size >= maxCols - 1) break
            if (chosen.none { it.a <= c.b && c.a <= it.b }) chosen.add(c)
        }
        chosen.sortBy { it.a }
        val gutters = chosen.map { (extL + it.a * bin)..(extL + (it.b + 1) * bin) }

        // each resulting column must carry a meaningful share of the words
        val centers = rows.flatMap { r -> r.words.map { it.center } }
        val edges = listOf(-Float.MAX_VALUE) + gutters.map { (it.start + it.endInclusive) / 2f } + listOf(Float.MAX_VALUE)
        for (i in 0 until edges.size - 1) {
            val cnt = centers.count { it >= edges[i] && it < edges[i + 1] }
            if (cnt < totalWords * 0.12f) return emptyList()
        }
        return gutters
    }

    internal fun buildPageFlow(
        raw: RawPage, pageIdx: Int, maxCols: Int, rtl: Boolean,
        repeatedMargin: Set<String>, bodyFs: Float
    ): List<FlowItem> {
        val textGlyphs = raw.glyphs.count { !it.isSpace }
        val pageArea = raw.pageW * raw.pageH

        // Scanned page without a usable text layer: show the page bitmap (K2pdfopt would re-cut the bitmap).
        if (textGlyphs < 15) {
            val big = raw.images.maxByOrNull { it.w * it.h }
            if (big != null && big.w * big.h > pageArea * 0.5f) {
                return listOf(FlowItem.Img(pageIdx, ImageRect(0f, 0f, raw.pageW, raw.pageH), true))
            }
            if (raw.rows.isEmpty() && raw.images.isEmpty()) return emptyList()
        }

        // drop running headers / footers / page numbers
        val rows = raw.rows.filter { r ->
            if (!r.inMarginZone(raw.pageH)) return@filter true
            val k = r.key
            !(isPageNumberKey(k) || k in repeatedMargin)
        }

        val images = raw.images.filter { im ->
            val frac = (im.w * im.h) / pageArea
            !(frac > 0.85f && textGlyphs >= 15)
        }

        val gutters = detectGutters(rows, maxCols)
        val nCols = gutters.size + 1
        fun colOf(x: Float): Int = gutters.count { (it.start + it.endInclusive) / 2f < x }

        val textW = run {
            val l = rows.minOfOrNull { it.left } ?: 0f
            val r = rows.maxOfOrNull { it.right } ?: raw.pageW
            r - l
        }

        val items = ArrayList<Item>()
        for (r in rows) {
            val spanning = gutters.any { g -> r.words.any { w -> w.left < g.endInclusive - 1f && w.right > g.start + 1f } }
            if (spanning || nCols == 1) {
                val ln = lineFrom(r.words, r.base, pageIdx).also { it.spanning = spanning && nCols > 1 }
                items.add(Item(ln.top, ln, null, 0, ln.spanning))
            } else {
                r.words.groupBy { colOf(it.center) }.forEach { (c, ws) ->
                    val ln = lineFrom(ws, r.base, pageIdx).also { it.col = c }
                    items.add(Item(ln.top, ln, null, c, false))
                }
            }
        }
        for (im in images) {
            val spanning = nCols > 1 && (im.w > textW * 0.6f ||
                gutters.any { g -> im.x < g.endInclusive - 1f && im.x + im.w > g.start + 1f })
            val c = if (spanning || nCols == 1) 0 else colOf(im.x + im.w / 2f)
            items.add(Item(im.y, null, im, c, spanning))
        }
        items.sortBy { it.top }

        // column geometry (for indent / short-line tests)
        val colBounds = Array(nCols) { FloatArray(2) }
        for (c in 0 until nCols) {
            val ls = items.filter { it.line != null && !it.spanning && it.col == c }.mapNotNull { it.line }
            if (ls.isEmpty()) { colBounds[c][0] = 0f; colBounds[c][1] = raw.pageW; continue }
            val lefts = ls.map { it.left }.sorted()
            val rights = ls.map { it.right }.sorted()
            colBounds[c][0] = lefts[(lefts.size * 0.1f).toInt().coerceAtMost(lefts.size - 1)]
            colBounds[c][1] = rights[(rights.size * 0.9f).toInt().coerceAtMost(rights.size - 1)]
        }
        val pageL = rows.minOfOrNull { it.left } ?: 0f
        val pageR = rows.maxOfOrNull { it.right } ?: raw.pageW

        // Bands: spanning lines / wide images split the page vertically (XY-cut); inside a band
        // each column is read top to bottom, columns left to right (right to left for RTL).
        val out = ArrayList<FlowItem>()
        var band = 0
        val bandCols = Array(nCols) { ArrayList<Item>() }
        fun flushBand() {
            val order = if (rtl) (nCols - 1 downTo 0) else (0 until nCols)
            for (c in order) {
                bandCols[c].sortBy { it.top }
                for (entry in bandCols[c]) {
                    val ln = entry.line
                    if (ln != null) {
                        ln.col = c; ln.band = band
                        ln.colLeft = colBounds[c][0]; ln.colRight = colBounds[c][1]
                        out.add(FlowItem.Text(ln))
                    } else out.add(FlowItem.Img(pageIdx, entry.img!!, false))
                }
                bandCols[c].clear()
            }
            band++
        }
        for (entry in items) {
            if (entry.spanning) {
                flushBand()
                val ln = entry.line
                if (ln != null) {
                    ln.col = 0; ln.band = band; ln.spanning = true
                    ln.colLeft = pageL; ln.colRight = pageR
                    out.add(FlowItem.Text(ln))
                } else out.add(FlowItem.Img(pageIdx, entry.img!!, true))
                band++
            } else bandCols[entry.col].add(entry)
        }
        flushBand()

        // leading estimate for this page
        val pitches = ArrayList<Float>()
        var prev: Line? = null
        for (fi in out) {
            if (fi is FlowItem.Text) {
                val p = prev
                val l = fi.line
                if (p != null && p.col == l.col && p.band == l.band) {
                    val d = l.base - p.base
                    if (d > 0.8f * l.fs && d < 2.0f * l.fs) pitches.add(d)
                }
                prev = l
            } else prev = null
        }
        val pitch = if (pitches.size >= 3) medianOf(pitches) else bodyFs * 1.2f
        out.forEach { if (it is FlowItem.Text) it.line.pitchRef = pitch }
        return out
    }

    // ──────────────────────────────────────────────────────────────────────────────────────
    // Paragraph reconstruction
    // ──────────────────────────────────────────────────────────────────────────────────────

    private class RunAcc(val sb: StringBuilder, val bold: Boolean, val italic: Boolean)

    private class ParaAcc(val page: Int, val heading: Int, val listItem: Boolean) {
        val lines = ArrayList<Line>()
        val last: Line get() = lines.last()
        var adjacentBreak = false
    }

    private val BULLET = Regex("^(?:[\\u2022\\u25AA\\u25CF\\u25E6\\u2023\\u2043\\u00B7\\u2013\\u2014*-]\\s|\\(?\\d{1,2}[.)]\\s|\\(?[a-z]\\)\\s)")

    internal class ParagraphBuilder(private val bodyFs: Float) {
        private val out = ArrayList<ReflowBlock>()
        private var nextId = 0
        private var cur: ParaAcc? = null
        private val deferred = ArrayList<ImageBlock>()
        private var justVotes = 0
        private var leftVotes = 0

        fun add(item: FlowItem) {
            when (item) {
                is FlowItem.Img -> addImage(item)
                is FlowItem.Text -> addLine(item.line)
            }
        }

        private fun addImage(i: FlowItem.Img) {
            val b = ImageBlock(-1, i.page, i.rect.x, i.rect.y, i.rect.w, i.rect.h)
            cur?.adjacentBreak = true
            if (cur != null) deferred.add(b) else out.add(b.copy(id = nextId++))
        }

        private fun headingLevel(l: Line): Int {
            val ratio = l.fs / bodyFs
            val endsPunct = l.text.lastOrNull()?.let { it in ".,;:!?" } == true
            val short = l.right - l.left < (l.colRight - l.colLeft) * 0.92f
            return when {
                ratio >= 1.7f -> 1
                ratio >= 1.35f -> 2
                ratio >= 1.18f -> 3
                l.allBold && l.wordCount <= 16 && !endsPunct && short && ratio >= 0.92f -> 3
                else -> 0
            }
        }

        private fun endsTerminal(s: String): Boolean {
            val c = s.trimEnd().lastOrNull() ?: return true
            return c in ".?!:;\"\u201D\u2019\u00BB)\u2026\u3002\uFF01\uFF1F"
        }

        private fun addLine(l: Line) {
            val level = headingLevel(l)
            val c = cur
            if (c == null) { start(l, level); return }
            val p = c.last
            val em = bodyFs.coerceAtLeast(6f)

            val adjacent = !c.adjacentBreak && p.page == l.page && p.col == l.col && p.band == l.band
            val newPara: Boolean = if (!adjacent) {
                // different column / page / after a figure: merge only if it clearly continues the sentence
                val continues = c.heading == 0 && level == 0 &&
                    !endsTerminal(p.text) && l.text.firstOrNull()?.isLowerCase() == true &&
                    abs(p.fs - l.fs) < 0.15f * p.fs && !BULLET.containsMatchIn(l.text)
                !continues
            } else when {
                level != c.heading -> true
                level > 0 -> abs(l.fs - p.fs) > 0.08f * p.fs || (l.base - p.base) > 1.8f * p.fs
                abs(l.fs - p.fs) > 0.12f * p.fs -> true
                (l.base - p.base) > l.pitchRef * 1.45f -> true
                BULLET.containsMatchIn(l.text) -> true
                (l.left - l.colLeft) > 0.8f * em && (p.left - p.colLeft) < 0.5f * em -> true
                p.right < p.colRight - 3.5f * em && endsTerminal(p.text) -> true
                else -> false
            }
            if (newPara) { flushCurrent(); start(l, level) } else c.lines.add(l)
        }

        private fun start(l: Line, level: Int) {
            cur = ParaAcc(l.page, level, level == 0 && BULLET.containsMatchIn(l.text)).also { it.lines.add(l) }
        }

        private fun flushCurrent() {
            val c = cur ?: return
            out.add(finalize(c, nextId++, vote = true))
            deferred.forEach { out.add(it.copy(id = nextId++)) }
            deferred.clear()
            cur = null
        }

        fun finish() = flushCurrent()

        fun blocks(): List<ReflowBlock> = ArrayList(out)

        /** Blocks so far including the (still growing) current paragraph. */
        fun snapshot(): List<ReflowBlock> {
            val res = ArrayList<ReflowBlock>(out)
            val c = cur ?: return res
            var id = nextId
            res.add(finalize(c, id++, vote = false))
            deferred.forEach { res.add(it.copy(id = id++)) }
            return res
        }

        private fun finalize(c: ParaAcc, id: Int, vote: Boolean): TextBlock {
            val runs = ArrayList<RunAcc>()
            fun append(text: String, bold: Boolean, italic: Boolean) {
                val last = runs.lastOrNull()
                if (last != null && last.bold == bold && last.italic == italic) last.sb.append(text)
                else runs.add(RunAcc(StringBuilder(text), bold, italic))
            }
            c.lines.forEachIndexed { i, line ->
                if (i > 0) {
                    val first = line.text.firstOrNull() ?: ' '
                    val lastRun = runs.last()
                    val lastCh = lastRun.sb.lastOrNull() ?: ' '
                    val hyphenEnd = lastCh == '-' || lastCh == '\u2010' || lastCh == '\u2011'
                    val prevBeforeHyphen = if (lastRun.sb.length >= 2) lastRun.sb[lastRun.sb.length - 2] else ' '
                    if (hyphenEnd && first.isLowerCase() && prevBeforeHyphen.isLetter()) {
                        lastRun.sb.setLength(lastRun.sb.length - 1) // de-hyphenate
                    } else if (!(isCjk(lastCh) && isCjk(first))) {
                        lastRun.sb.append(' ')
                    }
                }
                line.runs.forEach { append(it.text, it.bold, it.italic) }
            }
            val styled = runs.map { StyledRun(it.sb.toString(), it.bold, it.italic) }.filter { it.text.isNotEmpty() }

            val first = c.lines.first()
            val colW = (first.colRight - first.colLeft).coerceAtLeast(1f)
            val align: OriginalAlign
            if (c.heading > 0) {
                val center = (first.left + first.right) / 2f
                val colC = (first.colLeft + first.colRight) / 2f
                align = if (abs(center - colC) < 0.03f * colW && first.left - first.colLeft > 0.06f * colW)
                    OriginalAlign.CENTER else OriginalAlign.LEFT
            } else {
                val body = c.lines.dropLast(1)
                if (body.size >= 2) {
                    val flush = body.count { abs(it.right - it.colRight) < 0.025f * colW }
                    align = if (flush >= body.size * 0.7f) OriginalAlign.JUSTIFY else OriginalAlign.LEFT
                    if (vote) { if (align == OriginalAlign.JUSTIFY) justVotes++ else leftVotes++ }
                } else if (body.size == 1) {
                    align = if (abs(body[0].right - body[0].colRight) < 0.025f * colW)
                        OriginalAlign.JUSTIFY else OriginalAlign.LEFT
                } else {
                    align = if (justVotes > 0 && justVotes >= leftVotes) OriginalAlign.JUSTIFY else OriginalAlign.LEFT
                }
            }
            return TextBlock(id, c.page, c.heading, styled, align, c.listItem)
        }

        private fun isCjk(c: Char): Boolean =
            c.code in 0x2E80..0x9FFF || c.code in 0xAC00..0xD7AF || c.code in 0xFF00..0xFFEF
    }

    // ──────────────────────────────────────────────────────────────────────────────────────
    // helpers
    // ──────────────────────────────────────────────────────────────────────────────────────

    internal fun normalizeKey(s: String): String =
        s.lowercase().replace(Regex("\\d+"), "#").replace(Regex("\\s+"), " ").trim()

    private val PAGE_NUM = Regex("^(?:[-\u2013\u2014\\s]*(?:page\\s*)?(?:#|[ivxlc]{1,6})(?:\\s*(?:of|/)\\s*#)?[-\u2013\u2014\\s]*)$")

    internal fun isPageNumberKey(k: String): Boolean = k.length <= 16 && PAGE_NUM.matches(k)

    private fun medianOf(v: List<Float>): Float {
        if (v.isEmpty()) return 0f
        val s = v.sorted()
        return s[s.size / 2]
    }
}
