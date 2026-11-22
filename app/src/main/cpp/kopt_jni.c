#include <jni.h>
#include <stdint.h>
#include <stdlib.h>
#include <string.h>
#include "kopt_core.h"

#define FN(name) Java_com_techflyers_compose_file_explorer_screen_viewer_pdf_reflow_KoptNative_##name

JNIEXPORT jint JNICALL FN(nativeLoad)(JNIEnv *env, jclass cls) {
    (void)env; (void)cls;
    return kopt_load(NULL);
}

JNIEXPORT jstring JNICALL FN(nativeLastError)(JNIEnv *env, jclass cls) {
    (void)cls;
    return (*env)->NewStringUTF(env, kopt_last_error());
}

/*
 * rgba : direct ByteBuffer holding w*h*4 bytes (Bitmap.copyPixelsToBuffer of an ARGB_8888 bitmap = R,G,B,A)
 * ints : [trim, wrap, white_threshold, paint_white_threshold, indent, columns, dev_dpi, dev_width,
 *         dev_height, straighten, justification, writing_direction, cjkchar]
 * dbls : [zoom, margin, quality, contrast, defect_size, line_spacing, word_spacing, page_w_pts, page_h_pts]
 * returns an opaque handle (0 on failure)
 */
JNIEXPORT jlong JNICALL FN(nativeReflow)(JNIEnv *env, jclass cls, jobject rgba, jint w, jint h,
                                         jboolean color, jintArray ints, jdoubleArray dbls) {
    (void)cls;
    const uint8_t *src = (const uint8_t *)(*env)->GetDirectBufferAddress(env, rgba);
    if (!src || w <= 0 || h <= 0) return 0;

    jint iv[13];
    jdouble dv[9];
    if ((*env)->GetArrayLength(env, ints) < 13 || (*env)->GetArrayLength(env, dbls) < 9) return 0;
    (*env)->GetIntArrayRegion(env, ints, 0, 13, iv);
    (*env)->GetDoubleArrayRegion(env, dbls, 0, 9, dv);

    KoptParams p;
    memset(&p, 0, sizeof p);
    p.trim = iv[0]; p.wrap = iv[1]; p.white_threshold = iv[2]; p.paint_white_threshold = iv[3];
    p.indent = iv[4]; p.columns = iv[5]; p.dev_dpi = iv[6]; p.dev_width = iv[7]; p.dev_height = iv[8];
    p.straighten = iv[9]; p.justification = iv[10]; p.writing_direction = iv[11]; p.cjkchar = iv[12];
    p.zoom = dv[0]; p.margin = dv[1]; p.quality = dv[2]; p.contrast = dv[3]; p.defect_size = dv[4];
    p.line_spacing = dv[5]; p.word_spacing = dv[6]; p.page_w_pts = (float)dv[7]; p.page_h_pts = (float)dv[8];

    int comps = color ? 3 : 1;
    size_t npx = (size_t)w * (size_t)h;
    uint8_t *buf = (uint8_t *)malloc(npx * comps);
    if (!buf) return 0;
    if (comps == 1) {
        for (size_t i = 0; i < npx; i++, src += 4) buf[i] = (uint8_t)((src[0] * 77 + src[1] * 151 + src[2] * 28) >> 8);
    } else {
        for (size_t i = 0; i < npx; i++, src += 4) { buf[i * 3] = src[0]; buf[i * 3 + 1] = src[1]; buf[i * 3 + 2] = src[2]; }
    }
    KoptResult *r = kopt_reflow(&p, buf, w, h, comps);
    free(buf);
    return (jlong)(intptr_t)r;
}

JNIEXPORT jint JNICALL FN(nativeWidth)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls; return kopt_result_width((const KoptResult *)(intptr_t)h);
}
JNIEXPORT jint JNICALL FN(nativeHeight)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls; return kopt_result_height((const KoptResult *)(intptr_t)h);
}
JNIEXPORT jint JNICALL FN(nativeBpp)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls; return kopt_result_bpp((const KoptResult *)(intptr_t)h);
}

/* ARGB_8888 rows -> IntArray(width * nrows) */
JNIEXPORT jint JNICALL FN(nativeArgbRows)(JNIEnv *env, jclass cls, jlong h, jint row0, jint nrows, jintArray out) {
    (void)cls;
    const KoptResult *r = (const KoptResult *)(intptr_t)h;
    jsize need = (jsize)((int64_t)kopt_result_width(r) * nrows);
    if (!r || nrows <= 0 || (*env)->GetArrayLength(env, out) < need) return -1;
    uint32_t *tmp = (uint32_t *)malloc((size_t)need * 4);
    if (!tmp) return -3;
    int rc = kopt_result_argb(r, row0, nrows, tmp);
    if (rc == 0) (*env)->SetIntArrayRegion(env, out, 0, need, (const jint *)tmp);
    free(tmp);
    return rc;
}

/* ink mask rows (255 - gray) -> ByteArray(width * nrows) */
JNIEXPORT jint JNICALL FN(nativeAlphaRows)(JNIEnv *env, jclass cls, jlong h, jint row0, jint nrows, jbyteArray out) {
    (void)cls;
    const KoptResult *r = (const KoptResult *)(intptr_t)h;
    jsize need = (jsize)((int64_t)kopt_result_width(r) * nrows);
    if (!r || nrows <= 0 || (*env)->GetArrayLength(env, out) < need) return -1;
    uint8_t *tmp = (uint8_t *)malloc((size_t)need);
    if (!tmp) return -3;
    int rc = kopt_result_alpha(r, row0, nrows, tmp);
    if (rc == 0) (*env)->SetByteArrayRegion(env, out, 0, need, (const jbyte *)tmp);
    free(tmp);
    return rc;
}

JNIEXPORT void JNICALL FN(nativeFree)(JNIEnv *env, jclass cls, jlong h) {
    (void)env; (void)cls;
    kopt_result_free((KoptResult *)(intptr_t)h);
}
