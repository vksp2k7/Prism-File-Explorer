package com.techflyers.compose.file.explorer.screen.viewer.pdf.reflow

import kotlinx.coroutines.runBlocking
import java.nio.ByteBuffer

/**
 * JNI facade for the real K2pdfopt engine (KOReader's compiled `libkoreader-monolibtic.so`).
 * `libkoptjni.so` (app/src/main/cpp) dlopen()s that library; if it can't be loaded on this device
 * [isAvailable] is false and Prism falls back to the Kotlin text reflow.
 */
object KoptNative {
    @Volatile
    private var state = 0 // 0 = not tried, 1 = ready, -1 = unavailable

    @JvmStatic external fun nativeLoad(): Int
    @JvmStatic external fun nativeLastError(): String
    @JvmStatic external fun nativeReflow(
        rgba: ByteBuffer, w: Int, h: Int, color: Boolean, ints: IntArray, dbls: DoubleArray
    ): Long
    @JvmStatic external fun nativeWidth(handle: Long): Int
    @JvmStatic external fun nativeHeight(handle: Long): Int
    @JvmStatic external fun nativeBpp(handle: Long): Int
    @JvmStatic external fun nativeArgbRows(handle: Long, row0: Int, nrows: Int, out: IntArray): Int
    @JvmStatic external fun nativeAlphaRows(handle: Long, row0: Int, nrows: Int, out: ByteArray): Int
    @JvmStatic external fun nativeFree(handle: Long)

    /** Loads the engine once (blocking, ~100 ms: maps ~20 MB) – call off the main thread. */
    @Synchronized
    fun isAvailable(): Boolean {
        if (state == 0) {
            state = try {
                runBlocking { NativeReflowDiagnostics.infoAndWait("stage=System.loadLibrary(koptjni) begin") }
                System.loadLibrary("koptjni")
                runBlocking { NativeReflowDiagnostics.infoAndWait("stage=System.loadLibrary(koptjni) success") }
                runBlocking { NativeReflowDiagnostics.infoAndWait("stage=nativeLoad begin") }
                val rc = nativeLoad()
                if (rc == 0) {
                    runBlocking {
                        NativeReflowDiagnostics.infoAndWait("stage=nativeLoad success rc=0 engine=K2pdfopt")
                    }
                    1
                } else {
                    val detail = runCatching { nativeLastError() }.getOrDefault("unavailable")
                    NativeReflowDiagnostics.error("stage=nativeLoad failed rc=$rc detail=$detail")
                    -1
                }
            } catch (t: Throwable) {
                NativeReflowDiagnostics.error("stage=native-library-init threw; using Kotlin fallback", t)
                -1
            }
        }
        return state == 1
    }
}
