package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import kotlin.math.roundToInt

private class PageState(val rendered: NativeReflowEngine.Rendered?, val failed: Boolean)

/**
 * KOReader style reflow view: every source page is reflowed by the real K2pdfopt and shown as the
 * resulting bitmap, pages one after another in a continuous scroll.
 *
 * Gray text is drawn as an ink mask tinted with the theme's text colour (so dark mode just works);
 * colour mode ([ReflowSettings.colorOutput]) draws the reflowed RGB bitmap as is.
 */
@Composable
fun NativeReflowView(
    sourceUri: Uri,
    settings: ReflowSettings,
    targetPage: Int?,
    onTargetConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onPageCount: (Int) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val sessionId = remember(sourceUri) { UUID.randomUUID().toString().take(8) }

    LaunchedEffect(sourceUri, sessionId) {
        NativeReflowDiagnostics.info(
            "sid=$sessionId stage=viewer-open native=true uri=${NativeReflowDiagnostics.safeUri(sourceUri)}"
        )
    }

    val fileResult by produceState<Result<File>?>(null, sourceUri) {
        val result = withContext(Dispatchers.IO) {
            runCatching { ReflowSource.prepare(context, sourceUri) }
        }
        result.onSuccess { file ->
            NativeReflowDiagnostics.info(
                "sid=$sessionId stage=source-ready uri=${NativeReflowDiagnostics.safeUri(sourceUri)} bytes=${file.length()}"
            )
        }.onFailure { error ->
            NativeReflowDiagnostics.error(
                "sid=$sessionId stage=source-prepare failed uri=${NativeReflowDiagnostics.safeUri(sourceUri)}",
                error
            )
        }
        value = result
    }
    val file = fileResult?.getOrNull()
    val engine = remember(file, sessionId) { file?.let { NativeReflowEngine(it, sessionId) } }
    DisposableEffect(engine) { onDispose { engine?.close() } }

    // null = still opening, 0 = could not be opened
    val pageCount by produceState<Int?>(null, engine, fileResult) {
        value = when {
            fileResult?.isFailure == true -> 0
            engine == null -> null
            else -> engine.pageCount()
        }
    }

    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val nav = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
    val ink = MaterialTheme.colorScheme.onBackground
    val paper = MaterialTheme.colorScheme.background

    Box(
        modifier = modifier
            .background(paper)
            .pointerInput(Unit) { detectTapGestures(onTap = { onTap() }) }
    ) {
        val count = pageCount
        when {
            count == null -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }

            count == 0 || engine == null -> Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
                Text(
                    "This document can't be reflowed (it may be password protected).",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error
                )
            }

            else -> BoxWithConstraints(Modifier.fillMaxSize()) {
                val devW = constraints.maxWidth
                val devH = constraints.maxHeight
                val dpi = (density.density * 160f).roundToInt()
                val params = remember(settings, devW, devH, dpi) { NativeReflowEngine.Params(settings, devW, devH, dpi) }
                val paramsState = rememberUpdatedState(params)
                val onPageChangedState = rememberUpdatedState(onPageChanged)
                val viewportH = with(density) { devH.toDp() }

                LaunchedEffect(count) { onPageCount(count) }

                LaunchedEffect(targetPage, count) {
                    val t = targetPage ?: return@LaunchedEffect
                    listState.scrollToItem(t.coerceIn(0, count - 1))
                    onTargetConsumed()
                }

                // report the visible page and warm up the next one (the engine is single threaded, FIFO)
                LaunchedEffect(listState) {
                    snapshotFlow { listState.firstVisibleItemIndex }.collect { i ->
                        onPageChangedState.value(i)
                        if (i + 1 < count) scope.launch { engine.render(i + 1, paramsState.value) }
                    }
                }

                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(top = status + 64.dp, bottom = nav + 150.dp),
                    verticalArrangement = Arrangement.spacedBy(0.dp)
                ) {
                    items(count, key = { it }) { index ->
                        // keeps the previous bitmap on screen while a settings change is being re-reflowed
                        val state by produceState(PageState(null, false), params.key, index) {
                            val r = engine.render(index, params)
                            value = if (r != null) PageState(r, false) else PageState(value.rendered, value.rendered == null)
                        }
                        val rendered = state.rendered
                        when {
                            rendered != null -> Column(Modifier.fillMaxWidth()) {
                                rendered.slices.forEach { bmp ->
                                    val image = remember(bmp) { bmp.asImageBitmap() }
                                    Image(
                                        bitmap = image,
                                        contentDescription = null,
                                        contentScale = ContentScale.FillWidth,
                                        colorFilter = if (rendered.isMask) ColorFilter.tint(ink) else null,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                }
                            }

                            state.failed -> Box(Modifier.fillMaxWidth().height(120.dp), contentAlignment = Alignment.Center) {
                                Text(
                                    "Page ${index + 1} couldn't be reflowed",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }

                            else -> Box(Modifier.fillMaxWidth().height(viewportH), contentAlignment = Alignment.Center) {
                                CircularProgressIndicator(strokeWidth = 2.dp)
                            }
                        }
                    }
                }
            }
        }
    }
}
