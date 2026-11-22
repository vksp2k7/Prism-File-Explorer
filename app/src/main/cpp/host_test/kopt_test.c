#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "../kopt_core.h"

/* usage: kopt_test in.pnm out.ppm devw devh dpi font quality pagewpts pagehpts wordspacing columns justification */
static uint8_t *read_pnm(const char *f, int *w, int *h, int *c) {
    FILE *fp = fopen(f, "rb"); if (!fp) return NULL; char m[3]; int mx;
    if (fscanf(fp, "%2s %d %d %d", m, w, h, &mx) != 4) return NULL; fgetc(fp);
    *c = m[1] == '5' ? 1 : 3; size_t n = (size_t)*w * *h * *c; uint8_t *p = malloc(n);
    if (fread(p, 1, n, fp) != n) return NULL; fclose(fp); return p;
}
int main(int argc, char **argv) {
    if (argc < 14) return 2;
    int w, h, c; uint8_t *px = read_pnm(argv[1], &w, &h, &c); if (!px) { fprintf(stderr, "read fail\n"); return 3; }
    if (kopt_load(NULL) != 0) { fprintf(stderr, "load: %s\n", kopt_last_error()); return 4; }
    KoptParams p; memset(&p, 0, sizeof p);
    p.trim = 1; p.wrap = 1; p.white_threshold = -1; p.indent = 1;
    p.columns = atoi(argv[12]); p.dev_width = atoi(argv[3]); p.dev_height = atoi(argv[4]); p.dev_dpi = atoi(argv[5]);
    p.justification = atoi(argv[13]); p.writing_direction = 0;
    double font = atof(argv[6]); p.quality = atof(argv[7]);
    p.page_w_pts = atof(argv[8]); p.page_h_pts = atof(argv[9]);
    p.zoom = (1.5 * font * p.quality * p.dev_width) / p.page_w_pts;
    p.margin = 0.10; p.contrast = 1.0; p.defect_size = 1.0; p.line_spacing = 1.2; p.word_spacing = atof(argv[10]);
    KoptResult *r = kopt_reflow(&p, px, w, h, c);
    if (!r) { fprintf(stderr, "reflow failed: %s\n", kopt_last_error()); return 5; }
    int rw = kopt_result_width(r), rh = kopt_result_height(r);
    fprintf(stderr, "src %dx%d comps=%d -> reflowed %dx%d bpp=%d\n", w, h, c, rw, rh, kopt_result_bpp(r));
    uint32_t *argb = malloc((size_t)rw * rh * 4);
    if (kopt_result_argb(r, 0, rh, argb) != 0) return 6;
    FILE *o = fopen(argv[2], "wb"); fprintf(o, "P6\n%d %d\n255\n", rw, rh);
    fclose(o);
    o = fopen(argv[2], "wb"); fprintf(o, "P6\n%d %d\n255\n", rw, rh);
    for (size_t i = 0; i < (size_t)rw * rh; i++) { fputc((argb[i] >> 16) & 255, o); fputc((argb[i] >> 8) & 255, o); fputc(argb[i] & 255, o); }
    fclose(o); kopt_result_free(r); return 0;
}
