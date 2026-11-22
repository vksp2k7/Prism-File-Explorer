#include "kopt_core.h"

#include <dlfcn.h>
#include <pthread.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, "KoptCore", __VA_ARGS__)
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, "KoptCore", __VA_ARGS__)
#else
#define LOGE(...) do { fprintf(stderr, "KoptCore: " __VA_ARGS__); fputc('\n', stderr); } while (0)
#define LOGI(...) do { fprintf(stderr, "KoptCore: " __VA_ARGS__); fputc('\n', stderr); } while (0)
#endif

/* ------------------------------------------------------------------------------------------------
 * Struct layouts: copied from KOReader koreader-base/ffi/koptcontext_h.lua
 * ---------------------------------------------------------------------------------------------- */
typedef struct { float x0, y0; float x1, y1; } BBox;
typedef struct Boxa BOXA;
typedef struct Numa NUMA;
typedef struct { double x, y; } POINT2D;
typedef struct {
    int srcpageno; int srcwidth; int srcheight; double srcdpiw; double srcdpih; int srcrot;
    POINT2D coords[3];
} WRECTMAP;
typedef struct { WRECTMAP *wrectmap; int n, na; } WRECTMAPS;
typedef struct {
    unsigned char red[256]; unsigned char green[256]; unsigned char blue[256];
    unsigned char *data; int width; int height; int bpp; int size_allocated; int type;
} WILLUSBITMAP;

/* PAGEREGIONS is only ever used as an opaque, zero-initialised member by the reflow path;
 * its real size is {pointer, int, int}. */
typedef struct { void *pageregion; int n, na; } PAGEREGIONS;

typedef struct KOPTContext {
    int trim; int wrap; int white_threshold; int paint_white_threshold; int indent; int rotate;
    int columns; int offset_x; int offset_y; int dev_dpi; int dev_width; int dev_height;
    int page_width; int page_height; int straighten; int justification;
    int read_max_width; int read_max_height; int writing_direction;
    double zoom; double margin; double quality; double contrast; double defect_size;
    double line_spacing; double word_spacing; double shrink_factor;
    int precache; int debug; int cjkchar;
    BOXA *rboxa; NUMA *rnai; BOXA *nboxa; NUMA *nnai;
    WRECTMAPS rectmaps;
    PAGEREGIONS pageregions;
    BBox bbox;
    char *language;
    WILLUSBITMAP dst;
    WILLUSBITMAP src;
} KOPTContext;

#define WILLUSBITMAP_TYPE_WIN32 1

/* exported symbols we need */
typedef void (*fn_bmp_void)(WILLUSBITMAP *);
typedef int  (*fn_bmp_int)(WILLUSBITMAP *);
typedef void (*fn_wrm_void)(WRECTMAPS *);
typedef void (*fn_reflow)(KOPTContext *);
typedef void (*fn_boxa_destroy)(BOXA **);
typedef void (*fn_numa_destroy)(NUMA **);

static struct {
    void *h;
    fn_bmp_void bmp_init, bmp_free;
    fn_bmp_int  bmp_alloc, bmp_bytewidth;
    fn_wrm_void wrectmaps_init, wrectmaps_free;
    fn_reflow   reflow;
    fn_boxa_destroy boxaDestroy;
    fn_numa_destroy numaDestroy;
} api;

static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static char g_err[256];

const char *kopt_last_error(void) { return g_err; }

static void set_err(const char *fmt, const char *a) { snprintf(g_err, sizeof g_err, fmt, a ? a : ""); LOGE("%s", g_err); }

static void *sym(const char *name) {
    void *s = dlsym(api.h, name);
    if (!s) s = dlsym(RTLD_DEFAULT, name);
    return s;
}

int kopt_load(const char *explicit_path) {
    pthread_mutex_lock(&g_lock);
    int rc = 0;
    if (api.h) goto out;

    const char *env = getenv("KOPT_LIB");
    const char *candidates[4];
    int n = 0;
    if (explicit_path && *explicit_path) candidates[n++] = explicit_path;
    if (env && *env) candidates[n++] = env;
    candidates[n++] = "libkoreader-monolibtic.so";
    candidates[n++] = "libk2pdfopt.so.2";

#ifdef __ANDROID__
    /* KOReader's monolib has libluajit.so as a DT_NEEDED; preloading makes failures explicit. */
    dlopen("libluajit.so", RTLD_NOW | RTLD_GLOBAL);
#endif
    for (int i = 0; i < n && !api.h; i++) {
        api.h = dlopen(candidates[i], RTLD_LAZY | RTLD_LOCAL);
        if (!api.h) LOGI("dlopen(%s) failed: %s", candidates[i], dlerror());
    }
    if (!api.h) { set_err("cannot load K2pdfopt library (%s)", dlerror()); rc = -1; goto out; }

    api.bmp_init = (fn_bmp_void)sym("bmp_init");
    api.bmp_free = (fn_bmp_void)sym("bmp_free");
    api.bmp_alloc = (fn_bmp_int)sym("bmp_alloc");
    api.bmp_bytewidth = (fn_bmp_int)sym("bmp_bytewidth");
    api.wrectmaps_init = (fn_wrm_void)sym("wrectmaps_init");
    api.wrectmaps_free = (fn_wrm_void)sym("wrectmaps_free");
    api.reflow = (fn_reflow)sym("k2pdfopt_reflow_bmp");
    api.boxaDestroy = (fn_boxa_destroy)sym("boxaDestroy");   /* optional (leptonica) */
    api.numaDestroy = (fn_numa_destroy)sym("numaDestroy");   /* optional (leptonica) */
    if (!api.bmp_init || !api.bmp_free || !api.bmp_alloc || !api.bmp_bytewidth ||
        !api.wrectmaps_init || !api.wrectmaps_free || !api.reflow) {
        set_err("K2pdfopt library is missing required symbols%s", "");
        dlclose(api.h); memset(&api, 0, sizeof api); rc = -2; goto out;
    }
    LOGI("K2pdfopt engine loaded");
out:
    pthread_mutex_unlock(&g_lock);
    return rc;
}

/* ------------------------------------------------------------------------------------------------ */

struct KoptResult { KOPTContext kc; };

static unsigned char *row_ptr(WILLUSBITMAP *b, int row, int bw) {
    /* == willus bmp_rowptr_from_top() */
    if (b->type == WILLUSBITMAP_TYPE_WIN32) return b->data + (size_t)bw * (b->height - 1 - row);
    return b->data + (size_t)bw * row;
}

static void ctx_free(KOPTContext *kc) {
    /* == KOPTContext:free() */
    if (api.numaDestroy) { if (kc->rnai) api.numaDestroy(&kc->rnai); if (kc->nnai) api.numaDestroy(&kc->nnai); }
    if (api.boxaDestroy) { if (kc->rboxa) api.boxaDestroy(&kc->rboxa); if (kc->nboxa) api.boxaDestroy(&kc->nboxa); }
    free(kc->language); kc->language = NULL;
    api.bmp_free(&kc->src);
    api.bmp_free(&kc->dst);
    if (kc->rectmaps.n != 0) api.wrectmaps_free(&kc->rectmaps);
}

KoptResult *kopt_reflow(const KoptParams *p, const uint8_t *pixels, int w, int h, int comps) {
    if (!api.h || !p || !pixels || w <= 0 || h <= 0 || (comps != 1 && comps != 3)) return NULL;

    KoptResult *res = (KoptResult *)calloc(1, sizeof *res);
    if (!res) return NULL;
    KOPTContext *kc = &res->kc;

    /* KOPTContext.new() defaults */
    kc->trim = 1; kc->wrap = 1; kc->white_threshold = -1; kc->paint_white_threshold = 0;
    kc->indent = 1; kc->rotate = 0; kc->columns = 2; kc->dev_dpi = 160; kc->dev_width = 600;
    kc->dev_height = 800; kc->page_width = 600; kc->page_height = 800; kc->straighten = 0;
    kc->justification = -1; kc->read_max_width = 3000; kc->read_max_height = 4000;
    kc->writing_direction = 0;
    kc->zoom = 1.0; kc->margin = 0.06; kc->quality = 1.0; kc->contrast = 1.0; kc->defect_size = 1.0;
    kc->line_spacing = 1.2; kc->word_spacing = -1; kc->shrink_factor = 0.9;

    /* KoptInterface:createContext() */
    kc->trim = p->trim; kc->wrap = p->wrap;
    kc->white_threshold = p->white_threshold; kc->paint_white_threshold = p->paint_white_threshold;
    kc->indent = p->indent; kc->columns = p->columns;
    kc->dev_dpi = p->dev_dpi; kc->dev_width = p->dev_width; kc->dev_height = p->dev_height;
    kc->straighten = p->straighten; kc->justification = p->justification;
    kc->writing_direction = p->writing_direction; kc->cjkchar = p->cjkchar;
    kc->zoom = p->zoom; kc->margin = p->margin; kc->quality = p->quality;
    kc->contrast = p->contrast; kc->defect_size = p->defect_size;
    kc->line_spacing = p->line_spacing; kc->word_spacing = p->word_spacing;
    kc->bbox.x0 = 0; kc->bbox.y0 = 0; kc->bbox.x1 = p->page_w_pts; kc->bbox.y1 = p->page_h_pts;
    kc->language = strdup("eng");

    api.bmp_init(&kc->src);
    api.bmp_init(&kc->dst);
    api.wrectmaps_init(&kc->rectmaps);

    /* page:getPagePix(): fill kc.src (8 bit gray with identity palette, or 24 bit RGB) */
    kc->src.width = w; kc->src.height = h; kc->src.bpp = (comps == 1) ? 8 : 24;
    if (!api.bmp_alloc(&kc->src) || !kc->src.data) { set_err("bmp_alloc(src) failed%s", ""); goto fail; }
    if (comps == 1) for (int i = 0; i < 256; i++) kc->src.red[i] = kc->src.green[i] = kc->src.blue[i] = (unsigned char)i;
    {
        int bw = api.bmp_bytewidth(&kc->src);
        for (int r = 0; r < h; r++) memcpy(row_ptr(&kc->src, r, bw), pixels + (size_t)r * w * comps, (size_t)w * comps);
    }
    kc->page_width = w;
    kc->page_height = 1;   /* KOReader uses the source height here, which only sets a *minimum* dst height */

    pthread_mutex_lock(&g_lock);
    api.reflow(kc);   /* k2pdfopt_reflow_bmp */
    pthread_mutex_unlock(&g_lock);

    if (!kc->dst.data || kc->dst.width <= 0 || kc->dst.height <= 0) { set_err("reflow produced no output%s", ""); goto fail; }
    return res;

fail:
    ctx_free(kc);
    free(res);
    return NULL;
}

int kopt_result_width(const KoptResult *r)  { return r ? r->kc.dst.width : 0; }
int kopt_result_height(const KoptResult *r) { return r ? r->kc.dst.height : 0; }
int kopt_result_bpp(const KoptResult *r)    { return r ? r->kc.dst.bpp : 0; }

int kopt_result_argb(const KoptResult *r, int row0, int nrows, uint32_t *out) {
    if (!r || !out) return -1;
    WILLUSBITMAP *b = (WILLUSBITMAP *)&r->kc.dst;
    if (row0 < 0 || nrows <= 0 || row0 + nrows > b->height) return -1;
    int bw = api.bmp_bytewidth(b);
    for (int y = 0; y < nrows; y++) {
        const unsigned char *s = row_ptr(b, row0 + y, bw);
        uint32_t *d = out + (size_t)y * b->width;
        if (b->bpp == 8) {
            /* NB: like KOReader's dstToBlitBuffer (TYPE_BB8) the bytes are raw gray; dst's palette is never filled. */
            for (int x = 0; x < b->width; x++) { unsigned v = s[x]; d[x] = 0xFF000000u | (v << 16) | (v << 8) | v; }
        } else if (b->bpp == 24) {
            for (int x = 0; x < b->width; x++, s += 3) d[x] = 0xFF000000u | (s[0] << 16) | (s[1] << 8) | s[2];
        } else if (b->bpp == 32) {
            for (int x = 0; x < b->width; x++, s += 4) d[x] = 0xFF000000u | (s[0] << 16) | (s[1] << 8) | s[2];
        } else return -2;
    }
    return 0;
}

int kopt_result_alpha(const KoptResult *r, int row0, int nrows, uint8_t *out) {
    if (!r || !out) return -1;
    WILLUSBITMAP *b = (WILLUSBITMAP *)&r->kc.dst;
    if (row0 < 0 || nrows <= 0 || row0 + nrows > b->height) return -1;
    int bw = api.bmp_bytewidth(b);
    for (int y = 0; y < nrows; y++) {
        const unsigned char *s = row_ptr(b, row0 + y, bw);
        uint8_t *d = out + (size_t)y * b->width;
        if (b->bpp == 8) {
            for (int x = 0; x < b->width; x++) d[x] = (uint8_t)(255 - s[x]);
        } else if (b->bpp == 24 || b->bpp == 32) {
            int step = b->bpp / 8;
            for (int x = 0; x < b->width; x++, s += step) d[x] = (uint8_t)(255 - ((s[0] * 77 + s[1] * 151 + s[2] * 28) >> 8));
        } else return -2;
    }
    return 0;
}

void kopt_result_free(KoptResult *r) {
    if (!r) return;
    ctx_free(&r->kc);
    free(r);
}
