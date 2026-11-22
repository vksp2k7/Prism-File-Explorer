package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import java.io.File

/** A run of text sharing one inline style. */
data class StyledRun(val text: String, val bold: Boolean, val italic: Boolean)

/** Alignment detected in the original document (used by justification = "auto"). */
enum class OriginalAlign { LEFT, CENTER, JUSTIFY }

sealed interface ReflowBlock {
    val id: Int
    /** 0-based source page where the block starts; used to keep position when toggling reflow. */
    val page: Int
}

data class TextBlock(
    override val id: Int,
    override val page: Int,
    /** 0 = body paragraph, 1..3 = heading levels. */
    val headingLevel: Int,
    val runs: List<StyledRun>,
    val originalAlign: OriginalAlign,
    val isListItem: Boolean
) : ReflowBlock {
    val plainText: String get() = runs.joinToString("") { it.text }
}

/** A figure; its region (in PDF points, top-left origin) is rendered on demand from the page. */
data class ImageBlock(
    override val id: Int,
    override val page: Int,
    val x: Float,
    val y: Float,
    val width: Float,
    val height: Float
) : ReflowBlock

data class ReflowSnapshot(
    val blocks: List<ReflowBlock> = emptyList(),
    val pagesDone: Int = 0,
    val pageCount: Int = 0,
    val finished: Boolean = false,
    val error: String? = null,
    /** Local copy of the document, used by [ReflowImageRenderer]. */
    val sourceFile: File? = null
)
