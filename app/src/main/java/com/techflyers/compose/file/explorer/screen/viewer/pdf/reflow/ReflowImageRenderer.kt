package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.os.ParcelFileDescriptor
import android.util.LruCache
import java.io.File
import kotlin.math.max
import kotlin.math.min

/**
 * Renders figure regions of the source PDF on demand. K2pdfopt keeps figures as bitmap
 * regions of the page; this crops the same region out of a [PdfRenderer] page, so vector
 * graphics, charts and scanned pages come out exactly as in the original.
 */
class ReflowImageRenderer(private val file: File) : AutoCloseable {

    private val lock = Any()
    private var pfd: ParcelFileDescriptor? = null
    private var renderer: PdfRenderer? = null

    private val cache = object : LruCache<String, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private fun ensureOpen(): PdfRenderer? {
        renderer?.let { return it }
        return runCatching {
            val d = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY)
            pfd = d
            PdfRenderer(d).also { renderer = it }
        }.getOrNull()
    }

    /** @param targetWidthPx desired bitmap width; the height follows the region's aspect ratio. */
    fun render(block: ImageBlock, targetWidthPx: Int): Bitmap? {
        if (block.width <= 1f || block.height <= 1f || targetWidthPx <= 0) return null
        val key = "${block.page}:${block.x.toInt()}:${block.y.toInt()}:${block.width.toInt()}:${block.height.toInt()}:$targetWidthPx"
        synchronized(lock) {
            cache.get(key)?.let { if (!it.isRecycled) return it }
            val r = ensureOpen() ?: return null
            if (block.page !in 0 until r.pageCount) return null
            var scale = targetWidthPx / block.width
            val maxDim = 4096f
            scale = min(scale, maxDim / block.height)
            scale = min(scale, maxDim / block.width)
            val w = max(1, (block.width * scale).toInt())
            val h = max(1, (block.height * scale).toInt())
            return runCatching {
                val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                bmp.eraseColor(Color.WHITE)
                val m = Matrix().apply {
                    setScale(scale, scale)
                    postTranslate(-block.x * scale, -block.y * scale)
                }
                r.openPage(block.page).use { page ->
                    page.render(bmp, null, m, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                }
                cache.put(key, bmp)
                bmp
            }.getOrNull()
        }
    }

    override fun close() {
        synchronized(lock) {
            runCatching { renderer?.close() }
            runCatching { pfd?.close() }
            renderer = null
            pfd = null
            cache.evictAll()
        }
    }
}
