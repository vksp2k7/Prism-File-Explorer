package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import android.net.Uri
import android.app.ActivityManager
import android.os.Debug
import android.util.Log
import com.techflyers.compose.file.explorer.App
import com.techflyers.compose.file.explorer.App.Companion.logger
import kotlinx.coroutines.CancellationException

/** Routes native reflow diagnostics to Logcat and the app's existing persistent Logs screen. */
internal object NativeReflowDiagnostics {
    private const val TAG = "PrismPdfReflow"
    private const val PREFIX = "[PDF reflow]"

    fun safeUri(uri: Uri): String = runCatching {
        uri.buildUpon().clearQuery().fragment(null).build().toString().take(200)
    }.getOrDefault("<unavailable>")

    fun memorySnapshot(): String = runCatching {
        val runtime = Runtime.getRuntime()
        val debugInfo = Debug.MemoryInfo()
        Debug.getMemoryInfo(debugInfo)
        val activityManager = App.appContext.getSystemService(ActivityManager::class.java)
        val systemMemory = ActivityManager.MemoryInfo().also { activityManager?.getMemoryInfo(it) }
        "memPssKb=${debugInfo.totalPss} javaUsedMb=${(runtime.totalMemory() - runtime.freeMemory()) / MB} " +
            "javaMaxMb=${runtime.maxMemory() / MB} nativeHeapMb=${Debug.getNativeHeapAllocatedSize() / MB} " +
            "systemAvailMb=${systemMemory.availMem / MB} lowMemory=${systemMemory.lowMemory}"
    }.getOrDefault("memSnapshot=unavailable")

    fun info(message: String) {
        Log.i(TAG, message)
        runCatching { logger.logInfo("$PREFIX $message") }
            .onFailure { Log.w(TAG, "Could not write info to the in-app log", it) }
    }

    /** Await the DataStore write for the few markers immediately preceding native work. */
    suspend fun infoAndWait(message: String) {
        Log.i(TAG, message)
        try {
            logger.logInfoAndWait("$PREFIX $message")
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (t: Throwable) {
            Log.w(TAG, "Could not persist crash-critical in-app log marker", t)
        }
    }

    fun warning(message: String, cause: Throwable? = null) {
        Log.w(TAG, message, cause)
        val fullMessage = buildString {
            append(PREFIX).append(' ').append(message)
            if (cause != null) append('\n').append(cause.stackTraceToString())
        }
        runCatching { logger.logWarning(fullMessage) }
            .onFailure { Log.w(TAG, "Could not write warning to the in-app log", it) }
    }

    fun error(message: String, cause: Throwable? = null) {
        Log.e(TAG, message, cause)
        val fullMessage = buildString {
            append(PREFIX).append(' ').append(message)
            if (cause != null) append('\n').append(cause.stackTraceToString())
        }
        runCatching { logger.logError(fullMessage) }
            .onFailure { Log.e(TAG, "Could not write error to the in-app log", it) }
    }

    private const val MB = 1024L * 1024L
}
