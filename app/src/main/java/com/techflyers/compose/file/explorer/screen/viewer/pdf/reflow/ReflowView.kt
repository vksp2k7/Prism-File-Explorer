package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.Hyphens
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 1.0 font scale == this many sp (KOReader's scale 1.0 == the document's own size). */
private const val BASE_FONT_SP = 17f

/**
 * The re-wrapped document. Equivalent to what K2pdfopt's output pages look like in KOReader,
 * except that wrapping is done live by the text engine (so every setting is instant) and the
 * document scrolls continuously instead of paging.
 *
 * @param targetPage page to jump to as soon as the extraction has reached it (null = none).
 */
@Composable
fun ReflowView(
    snapshot: ReflowSnapshot,
    settings: ReflowSettings,
    targetPage: Int?,
    onTargetConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val listState = rememberLazyListState()
    val blocksState = rememberUpdatedState(snapshot.blocks)
    val onPageChangedState = rememberUpdatedState(onPageChanged)
    val onConsumedState = rememberUpdatedState(onTargetConsumed)

    // report the page of the first visible block (keeps the top bar page chip and the
    // "toggle reflow off" position in sync, like KOReader's page mapping)
    LaunchedEffect(listState) {
        snapshotFlow { listState.firstVisibleItemIndex }.collect { i ->
            blocksState.value.getOrNull(i)?.let { onPageChangedState.value(it.page) }
        }
    }

    LaunchedEffect(targetPage, snapshot.pagesDone, snapshot.blocks.size, snapshot.finished) {
        val t = targetPage ?: return@LaunchedEffect
        if (t <= 0) { onConsumedState.value(); return@LaunchedEffect }
        val idx = snapshot.blocks.indexOfFirst { it.page >= t }
        if (idx >= 0 && (snapshot.pagesDone > t || snapshot.finished)) {
            listState.scrollToItem(idx)
            onConsumedState.value()
        } else if (snapshot.finished) {
            onConsumedState.value()
        }
    }

    val renderer = remember(snapshot.sourceFile) { snapshot.sourceFile?.let { ReflowImageRenderer(it) } }
    DisposableEffect(renderer) { onDispose { renderer?.close() } }

    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(
        modifier = modifier
            .background(MaterialTheme.colorScheme.background)
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
    ) {
        when {
            snapshot.error != null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(snapshot.error, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.error)
            }

            snapshot.blocks.isEmpty() && snapshot.finished -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "No readable text could be found in this PDF.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            snapshot.blocks.isEmpty() -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    CircularProgressIndicator()
                    Text("Reflowing…", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }

            else -> LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = 20.dp, end = 20.dp,
                    top = status + 84.dp,
                    bottom = nav + 150.dp
                )
            ) {
                items(snapshot.blocks, key = { it.id }) { block ->
                    when (block) {
                        is TextBlock -> ReflowTextBlock(block, settings, onTap)
                        is ImageBlock -> ReflowImageBlock(block, settings, renderer, onTap)
                    }
                }
            }
        }

        if (!snapshot.finished && snapshot.pageCount > 0 && snapshot.error == null) {
            LinearProgressIndicator(
                progress = { snapshot.pagesDone.toFloat() / snapshot.pageCount },
                modifier = Modifier
                    .fillMaxWidth()
                    .align(Alignment.TopCenter)
                    .padding(top = status + 76.dp)
            )
        }
    }
}

@Composable
private fun ReflowTextBlock(block: TextBlock, settings: ReflowSettings, onTap: () -> Unit) {
    val context = LocalContext.current
    val haptics = LocalHapticFeedback.current
    val color = MaterialTheme.colorScheme.onBackground

    val base = BASE_FONT_SP * settings.fontScale
    val size = when (block.headingLevel) {
        1 -> base * 1.45f
        2 -> base * 1.28f
        3 -> base * 1.10f
        else -> base
    }
    val lineHeight = size * 1.15f * settings.lineSpacing

    val text: AnnotatedString = remember(block, settings.wordGap) {
        val full = block.plainText
        buildAnnotatedString {
            block.runs.forEach { run ->
                val start = length
                append(run.text)
                if (run.bold || run.italic) {
                    addStyle(
                        SpanStyle(
                            fontWeight = if (run.bold) FontWeight.Bold else null,
                            fontStyle = if (run.italic) FontStyle.Italic else null
                        ),
                        start, length
                    )
                }
            }
            // "Word Gap": extra advance on every space (small / auto / large)
            if (settings.wordGap != WordGap.AUTO) {
                val sp = SpanStyle(letterSpacing = settings.wordGap.spaceEm.em)
                full.forEachIndexed { i, ch -> if (ch == ' ') addStyle(sp, i, i + 1) }
            }
        }
    }

    val align = when (settings.justification) {
        ReflowSettings.JUSTIFY_AUTO -> when (block.originalAlign) {
            OriginalAlign.JUSTIFY -> TextAlign.Justify
            OriginalAlign.CENTER -> TextAlign.Center
            OriginalAlign.LEFT -> if (settings.rtl) TextAlign.Right else TextAlign.Left
        }
        ReflowSettings.JUSTIFY_LEFT -> TextAlign.Left
        ReflowSettings.JUSTIFY_CENTER -> TextAlign.Center
        ReflowSettings.JUSTIFY_RIGHT -> TextAlign.Right
        else -> if (block.headingLevel > 0) TextAlign.Left else TextAlign.Justify
    }

    val topGap = if (block.headingLevel > 0) (size * 0.7f).dp else 0.dp
    val bottomGap = if (block.headingLevel > 0) (size * 0.35f).dp else (size * 0.45f).dp
    val startIndent = if (block.isListItem) 10.dp else 0.dp

    Text(
        text = text,
        style = TextStyle(
            color = color,
            fontSize = size.sp,
            lineHeight = lineHeight.sp,
            fontFamily = if (settings.useSerif) FontFamily.Serif else FontFamily.SansSerif,
            fontWeight = if (block.headingLevel > 0) FontWeight.Bold else FontWeight.Normal,
            textAlign = align,
            textDirection = if (settings.rtl) TextDirection.Rtl else TextDirection.Content,
            lineBreak = LineBreak.Paragraph,
            hyphens = Hyphens.Auto
        ),
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = startIndent, top = topGap, bottom = bottomGap)
            .pointerInput(block) {
                detectTapGestures(
                    onTap = { onTap() },
                    onLongPress = {
                        haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                        copyToClipboard(context, block.plainText)
                    }
                )
            }
    )
}

@Composable
private fun ReflowImageBlock(
    block: ImageBlock,
    settings: ReflowSettings,
    renderer: ReflowImageRenderer?,
    onTap: () -> Unit
) {
    val density = LocalDensity.current
    BoxWithConstraints(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 8.dp)
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) },
        contentAlignment = Alignment.Center
    ) {
        // figures scale with the font size, like K2pdfopt scales the reflowed bitmaps with the zoom
        val maxW: Dp = maxWidth
        val widthDp: Dp = (block.width * 1.4f * settings.fontScale).dp.coerceAtMost(maxW).coerceAtLeast(24.dp)
        val aspect = block.width / block.height
        val targetPx = with(density) { (widthDp.toPx() * settings.quality).toInt().coerceAtLeast(32) }

        val bitmap: Bitmap? by produceState<Bitmap?>(null, block, targetPx, renderer) {
            value = if (renderer == null) null else withContext(Dispatchers.IO) { renderer.render(block, targetPx) }
        }
        val bmp = bitmap
        if (bmp != null) {
            Image(
                bitmap = bmp.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.FillWidth,
                modifier = Modifier.width(widthDp).aspectRatio(aspect.coerceIn(0.05f, 20f))
            )
        } else {
            Box(Modifier.width(widthDp).aspectRatio(aspect.coerceIn(0.05f, 20f)).background(MaterialTheme.colorScheme.surfaceVariant))
        }
    }
}

private fun copyToClipboard(context: Context, text: String) {
    runCatching {
        val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        cm.setPrimaryClip(ClipData.newPlainText("Reflowed text", text))
        Toast.makeText(context, "Paragraph copied", Toast.LENGTH_SHORT).show()
    }
}
