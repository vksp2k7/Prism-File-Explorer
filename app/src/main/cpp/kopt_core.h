/*
 * kopt_core – thin, JNI-free bridge to the *real* K2pdfopt reflow engine.
 *
 * Prism does not re-implement K2pdfopt. It loads the compiled libk2pdfopt that KOReader ships
 * (statically contained in libkoreader-monolibtic.so, exported symbols k2pdfopt_reflow_bmp, bmp_*, …)
 * with dlopen/dlsym and drives it exactly like KOReader's koptinterface.lua / koptcontext.lua do:
 *
 *   KOPTContext.new() -> set fields -> render page bitmap into kc.src -> k2pdfopt_reflow_bmp(kc)
 *   -> read the reflowed kc.dst bitmap -> free.
 *
 * The struct layouts below are a verbatim copy of KOReader's ffi/koptcontext_h.lua (== libk2pdfopt
 * lib/context.h + willuslib/willus.h). kopt_test.c checks them against the real headers.
 */
#ifndef KOPT_CORE_H
#define KOPT_CORE_H

#ifdef __cplusplus
extern "C" {
#endif

#include <stdint.h>

/* ---- parameters (mirrors KoptInterface:createContext) --------------------------------------- */
typedef struct {
    int trim;                 /* DKOPTREADER_CONFIG_TRIM_PAGE (1)            */
    int wrap;                 /* text_wrap: 1 = reflow                       */
    int white_threshold;      /* -1 = unset                                  */
    int paint_white_threshold;
    int indent;               /* detect_indent (1)                           */
    int columns;              /* max_columns (2)                             */
    int dev_dpi;
    int dev_width;
    int dev_height;
    int straighten;           /* auto_straighten (0)                         */
    int justification;        /* -1 auto, 0 left, 1 center, 2 right, 3 full  */
    int writing_direction;    /* 0 LTR, 1 RTL, 2 TB-LTR, 3 TB-RTL            */
    int cjkchar;
    double zoom;              /* already multiplied: 1.5*font*quality*dev_w/page_w */
    double margin;            /* page_margin (0.10)                          */
    double quality;           /* 1.0                                         */
    double contrast;          /* already 1/contrast                          */
    double defect_size;       /* 1.0                                         */
    double line_spacing;      /* 1.2                                         */
    double word_spacing;      /* -0.2 auto, 0.05 small, 0.375 large          */
    float  page_w_pts;        /* kc.bbox.x1                                  */
    float  page_h_pts;        /* kc.bbox.y1                                  */
} KoptParams;

typedef struct KoptResult KoptResult;

/* Loads libluajit.so + libkoreader-monolibtic.so (or the path in $KOPT_LIB / explicit path).
 * Returns 0 on success, otherwise a negative code (-1 not found, -2 missing symbol). */
int  kopt_load(const char *explicit_path);
const char *kopt_last_error(void);

/* Reflow one rendered page. pixels = tightly packed top-down rows, comps = 1 (gray) or 3 (RGB).
 * Returns NULL on failure. Thread-safe (serialised internally). */
KoptResult *kopt_reflow(const KoptParams *p, const uint8_t *pixels, int w, int h, int comps);

int  kopt_result_width(const KoptResult *r);
int  kopt_result_height(const KoptResult *r);
int  kopt_result_bpp(const KoptResult *r);
/* Converts rows [row0,row0+nrows) of the reflowed bitmap to ARGB_8888 (0xAARRGGBB). */
int  kopt_result_argb(const KoptResult *r, int row0, int nrows, uint32_t *out);
/* Ink-coverage mask rows (255 - luma), 1 byte/pixel – used to draw gray text as a themable ALPHA_8 mask. */
int  kopt_result_alpha(const KoptResult *r, int row0, int nrows, uint8_t *out);
void kopt_result_free(KoptResult *r);

#ifdef __cplusplus
}
#endif
#endif
