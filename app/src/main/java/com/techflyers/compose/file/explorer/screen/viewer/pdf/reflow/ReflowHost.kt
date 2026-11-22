package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Reflow entry point used by the PDF viewer.
 *
 *  - native K2pdfopt (KOReader's engine) when it can be loaded on this device and the user has it enabled,
 *  - otherwise the Kotlin text reflow ([ReflowEngine] + [ReflowView]).
 */
@Composable
fun ReflowHost(
    sourceUri: Uri,
    settings: ReflowSettings,
    nativeAvailable: Boolean?,
    targetPage: Int?,
    onTargetConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onPageCount: (Int) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier = Modifier
) {
    when {
        nativeAvailable == null -> Box(
            modifier.background(MaterialTheme.colorScheme.background),
            contentAlignment = Alignment.Center
        ) { CircularProgressIndicator() }

        nativeAvailable && settings.useNativeEngine -> NativeReflowView(
            sourceUri = sourceUri,
            settings = settings,
            targetPage = targetPage,
            onTargetConsumed = onTargetConsumed,
            onPageChanged = onPageChanged,
            onPageCount = onPageCount,
            onTap = onTap,
            modifier = modifier
        )

        else -> TextReflowHost(
            sourceUri, settings, targetPage, onTargetConsumed, onPageChanged, onPageCount, onTap, modifier
        )
    }
}

/** Probes (once, off the main thread) whether the K2pdfopt engine can be used on this device. */
@Composable
fun rememberNativeReflowAvailable(): Boolean? {
    val value by produceState<Boolean?>(null) {
        value = withContext(Dispatchers.IO) { KoptNative.isAvailable() }
    }
    return value
}

@Composable
private fun TextReflowHost(
    sourceUri: Uri,
    settings: ReflowSettings,
    targetPage: Int?,
    onTargetConsumed: () -> Unit,
    onPageChanged: (Int) -> Unit,
    onPageCount: (Int) -> Unit,
    onTap: () -> Unit,
    modifier: Modifier
) {
    val context = LocalContext.current
    var snapshot by remember { mutableStateOf(ReflowSnapshot()) }

    LaunchedEffect(sourceUri, settings.maxColumns, settings.rtl) {
        snapshot = ReflowSnapshot()
        ReflowEngine.stream(context, sourceUri, settings.maxColumns, settings.rtl).collect { snapshot = it }
    }
    LaunchedEffect(snapshot.pageCount) { if (snapshot.pageCount > 0) onPageCount(snapshot.pageCount) }

    ReflowView(
        snapshot = snapshot,
        settings = settings,
        targetPage = targetPage,
        onTargetConsumed = onTargetConsumed,
        onPageChanged = onPageChanged,
        onTap = onTap,
        modifier = modifier
    )
}
