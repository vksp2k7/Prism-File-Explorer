package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.content.Context
import android.net.Uri
import java.io.File

/** Local file copy of the PDF being reflowed (PdfRenderer / PDFBox both need a real file). */
internal object ReflowSource {
    fun prepare(context: Context, uri: Uri): File {
        val dir = File(context.cacheDir, "reflow").apply { mkdirs() }
        val now = System.currentTimeMillis()
        dir.listFiles()?.forEach { if (now - it.lastModified() > 24L * 3600_000L) it.delete() }
        val out = File(dir, "src_${uri.toString().hashCode().toUInt().toString(16)}.pdf")
        context.contentResolver.openInputStream(uri)?.use { input ->
            out.outputStream().use { input.copyTo(it) }
        } ?: throw IllegalStateException("cannot open $uri")
        return out
    }
}
