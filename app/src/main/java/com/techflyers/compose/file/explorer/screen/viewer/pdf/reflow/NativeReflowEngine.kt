package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Page-by-page reflow with the real K2pdfopt, driven like KOReader's `KoptInterface:reflowPage`:
 *
 *   1. kc.zoom   = (1.5 * font_size * quality * dev_width) / page_width      (koptinterface.lua:309)
 *   2. render the page at that zoom into a bitmap                             (page:getPagePix)
 *   3. k2pdfopt_reflow_bmp(kc)                                                (libk2pdfopt)
 *   4. the reflowed bitmap (dst) is the page as it is shown.
 *
 * Rendering is done with Android's PdfRenderer instead of MuPDF. K2pdfopt is not re-entrant, so all work
 * runs on one dedicated thread (with a big stack, K2pdfopt recurses) and results are cached.
 */
class NativeReflowEngine(
    private val file: File,
    private val sessionId: String = "unknown"
) : AutoCloseable {

    /** Everything that changes the reflowed output; [key] is the cache key. */
    class Params(val s: ReflowSettings, val devW: Int, val devH: Int, val dpi: Int) {
        val key: String = listOf(
            s.fontScale, s.wordGap.ordinal, s.lineSpacing, s.justification, s.maxColumns, s.rtl, s.quality,
            s.pageMargin, s.contrast, s.detectIndent, s.pageCrop, s.colorOutput, devW, devH, dpi
        ).joinToString("|")
    }

    /** A reflowed page, cut into slices (GPU textures are limited to ~4096 px). */
    class Rendered(val width: Int, val height: Int, val slices: List<Bitmap>, val isMask: Boolean) {
        val bytes: Int = slices.sumOf { it.allocationByteCount }
    }

    private val executor: ExecutorService = Executors.newSingleThreadExecutor { r ->
        Thread(null, r, "kopt-reflow", 16L * 1024 * 1024)
    }
    private val dispatcher = executor.asCoroutineDispatcher()

    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null
    private var buffer: ByteBuffer? = null

    private val cache = object : LruCache<String, Rendered>(72 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Rendered): Int = value.bytes
    }

    private fun ensureRenderer(): PdfRenderer? {
        renderer?.let { return it }
        return try {
            val descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = descriptor
            PdfRenderer(descriptor).also {
                renderer = it
                NativeReflowDiagnostics.info(
                    "sid=$sessionId stage=pdf-open success pages=${it.pageCount} fileBytes=${file.length()}"
                )
            }
        } catch (t: Throwable) {
            runCatching { pfd?.close() }
            pfd = null
            NativeReflowDiagnostics.error(
                "sid=$sessionId stage=pdf-open failed fileBytes=${file.length()}", t
            )
            null
        }
    }

    /** 0 when the document can't be opened (e.g. password protected). */
    suspend fun pageCount(): Int = withContext(dispatcher) {
        try {
            NativeReflowDiagnostics.infoAndWait("sid=$sessionId stage=pdf-open begin fileBytes=${file.length()}")
            val count = ensureRenderer()?.pageCount ?: 0
            if (count > 0) {
                NativeReflowDiagnostics.info("sid=$sessionId stage=pdf-open pageCount=$count")
            } else {
                NativeReflowDiagnostics.warning("sid=$sessionId stage=pdf-open returned no pages")
            }
            count
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            NativeReflowDiagnostics.error("sid=$sessionId stage=pdf-open/pageCount threw", t)
            0
        }
    }

    suspend fun render(index: Int, p: Params): Rendered? = withContext(dispatcher) {
        val key = "$index#${p.key}"
        cache.get(key)?.let { return@withContext it }
        try {
            compute(index, p)?.also { cache.put(key, it) }
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            NativeReflowDiagnostics.error(
                "sid=$sessionId page=${index + 1} stage=render threw settings=${p.key}", t
            )
            null
        }
    }

    private suspend fun compute(index: Int, p: Params): Rendered? {
        val pdf = ensureRenderer() ?: return null
        if (index !in 0 until pdf.pageCount) {
            NativeReflowDiagnostics.warning(
                "sid=$sessionId page=${index + 1} stage=page-open invalid-index pageCount=${pdf.pageCount}"
            )
            return null
        }

        NativeReflowDiagnostics.infoAndWait("sid=$sessionId page=${index + 1} stage=page-open begin")
        val page = try {
            pdf.openPage(index)
        } catch (t: Throwable) {
            NativeReflowDiagnostics.error("sid=$sessionId page=${index + 1} stage=page-open failed", t)
            return null
        }
        val pw = page.width.toFloat()
        val ph = page.height.toFloat()
        if (pw <= 0f || ph <= 0f) {
            page.close()
            NativeReflowDiagnostics.warning(
                "sid=$sessionId page=${index + 1} stage=page-open invalid-size=${pw}x$ph"
            )
            return null
        }

        // kc.zoom = 1.5 * zoom * quality * dev_width / bbox.x1 == rendered width / page width.
        var rw = (1.5 * p.s.fontScale * p.s.quality * p.devW).roundToInt().coerceAtLeast(64)
        var rh = (rw * ph / pw).roundToInt().coerceAtLeast(64)
        if (max(rw, rh) > MAX_SIDE) {
            val scale = MAX_SIDE.toFloat() / max(rw, rh)
            rw = (rw * scale).roundToInt()
            rh = (rh * scale).roundToInt()
        }

        NativeReflowDiagnostics.infoAndWait(
            "sid=$sessionId page=${index + 1} stage=pdf-render begin pagePx=${page.width}x${page.height} " +
                "bitmap=${rw}x$rh bitmapBytes=${rw.toLong() * rh * 4L} color=${p.s.colorOutput}"
        )
        val bmp = try {
            Bitmap.createBitmap(rw, rh, Bitmap.Config.ARGB_8888)
        } catch (t: Throwable) {
            page.close()
            NativeReflowDiagnostics.error(
                "sid=$sessionId page=${index + 1} stage=bitmap-create failed bitmap=${rw}x$rh", t
            )
            return null
        }
        try {
            bmp.eraseColor(Color.WHITE)
            val renderStartedNs = System.nanoTime()
            page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
            NativeReflowDiagnostics.info(
                "sid=$sessionId page=${index + 1} stage=pdf-render done bitmap=${rw}x$rh " +
                    "elapsedMs=${elapsedMs(renderStartedNs)}"
            )
        } catch (t: Throwable) {
            bmp.recycle()
            NativeReflowDiagnostics.error("sid=$sessionId page=${index + 1} stage=pdf-render failed", t)
            throw t
        } finally {
            page.close()
        }

        val need = rw * rh * 4
        var buf = buffer
        if (buf == null || buf.capacity() < need) {
            buffer = null
            buf = try {
                ByteBuffer.allocateDirect(need)
            } catch (t: Throwable) {
                bmp.recycle()
                NativeReflowDiagnostics.error(
                    "sid=$sessionId page=${index + 1} stage=direct-buffer allocation failed requestedBytes=$need", t
                )
                return null
            }
            buffer = buf
        }
        try {
            buf.clear()
            bmp.copyPixelsToBuffer(buf)
        } catch (t: Throwable) {
            NativeReflowDiagnostics.error("sid=$sessionId page=${index + 1} stage=bitmap-copy failed", t)
            throw t
        } finally {
            bmp.recycle()
        }

        val s = p.s
        val ints = intArrayOf(
            if (s.pageCrop) 1 else 0,        // trim
            1,                               // wrap (reflow)
            -1, 0,                           // white_threshold / paint_white_threshold
            if (s.detectIndent) 1 else 0,    // indent
            s.maxColumns,                    // columns
            p.dpi, p.devW, p.devH,           // dev_dpi, dev_width, dev_height
            0,                               // straighten
            s.justification,                 // justification
            if (s.rtl) 1 else 0,             // writing_direction
            0                                // cjkchar
        )
        val dbls = doubleArrayOf(
            rw.toDouble() / pw,              // zoom
            s.pageMargin.toDouble(),         // margin
            s.quality.toDouble(),            // quality
            1.0 / s.contrast,                // KOReader: kc:setContrast(1 / contrast)
            1.0,                             // defect_size
            s.lineSpacing.toDouble(),        // line_spacing
            s.wordGap.k2Value,               // word_spacing
            pw.toDouble(), ph.toDouble()     // bbox x1 / y1
        )

        val inputBytes = rw.toLong() * rh * 4L
        NativeReflowDiagnostics.infoAndWait(
            "sid=$sessionId page=${index + 1} stage=nativeReflow begin input=${rw}x$rh inputBytes=$inputBytes " +
                "direct=${buf.isDirect} capacity=${buf.capacity()} color=${s.colorOutput} " +
                "columns=${s.maxColumns} dev=${p.devW}x${p.devH} dpi=${p.dpi} " +
                NativeReflowDiagnostics.memorySnapshot()
        )
        val nativeStartedNs = System.nanoTime()
        val handle = KoptNative.nativeReflow(buf, rw, rh, s.colorOutput, ints, dbls)
        val nativeElapsedMs = elapsedMs(nativeStartedNs)
        if (handle == 0L) {
            NativeReflowDiagnostics.infoAndWait(
                "sid=$sessionId page=${index + 1} stage=nativeReflow returned handle=0 elapsedMs=$nativeElapsedMs"
            )
            val nativeError = runCatching { KoptNative.nativeLastError() }.getOrDefault("unavailable")
            NativeReflowDiagnostics.error(
                "sid=$sessionId page=${index + 1} stage=nativeReflow failed handle=0 error=$nativeError"
            )
            return null
        }

        try {
            NativeReflowDiagnostics.infoAndWait(
                "sid=$sessionId page=${index + 1} stage=nativeReflow returned handle=$handle elapsedMs=$nativeElapsedMs"
            )
            val w = KoptNative.nativeWidth(handle)
            val h = KoptNative.nativeHeight(handle)
            val bpp = KoptNative.nativeBpp(handle)
            NativeReflowDiagnostics.infoAndWait(
                "sid=$sessionId page=${index + 1} stage=native-output dimensions=${w}x$h bpp=$bpp"
            )
            if (w <= 0 || h <= 0) {
                NativeReflowDiagnostics.error(
                    "sid=$sessionId page=${index + 1} stage=native-output invalid-dimensions=${w}x$h bpp=$bpp"
                )
                return null
            }
            val mask = !s.colorOutput
            val slices = ArrayList<Bitmap>((h + SLICE_ROWS - 1) / SLICE_ROWS)
            var row = 0
            while (row < h) {
                val n = min(SLICE_ROWS, h - row)
                if (mask) {
                    val bytes = ByteArray(w * n)
                    val rc = KoptNative.nativeAlphaRows(handle, row, n, bytes)
                    if (rc != 0) {
                        NativeReflowDiagnostics.error(
                            "sid=$sessionId page=${index + 1} stage=nativeAlphaRows failed rc=$rc row=$row rows=$n output=${w}x$h"
                        )
                        return null
                    }
                    val b = Bitmap.createBitmap(w, n, Bitmap.Config.ALPHA_8)
                    b.copyPixelsFromBuffer(ByteBuffer.wrap(bytes))
                    slices.add(b)
                } else {
                    val px = IntArray(w * n)
                    val rc = KoptNative.nativeArgbRows(handle, row, n, px)
                    if (rc != 0) {
                        NativeReflowDiagnostics.error(
                            "sid=$sessionId page=${index + 1} stage=nativeArgbRows failed rc=$rc row=$row rows=$n output=${w}x$h"
                        )
                        return null
                    }
                    slices.add(Bitmap.createBitmap(px, w, n, Bitmap.Config.ARGB_8888))
                }
                row += n
            }
            NativeReflowDiagnostics.info(
                "sid=$sessionId page=${index + 1} stage=render-complete output=${w}x$h bpp=$bpp " +
                    "slices=${slices.size} color=${s.colorOutput} nativeMs=$nativeElapsedMs"
            )
            return Rendered(w, h, slices, mask)
        } finally {
            NativeReflowDiagnostics.info("sid=$sessionId page=${index + 1} stage=nativeFree begin handle=$handle")
            KoptNative.nativeFree(handle)
        }
    }

    override fun close() {
        NativeReflowDiagnostics.info("sid=$sessionId stage=engine-close requested")
        executor.execute {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            renderer = null
            pfd = null
            buffer = null
        }
        executor.shutdown()
        cache.evictAll()
    }

    private fun elapsedMs(startedNs: Long): Long = (System.nanoTime() - startedNs) / 1_000_000L

    private companion object {
        const val SLICE_ROWS = 1024
        const val MAX_SIDE = 5000
    }
}
