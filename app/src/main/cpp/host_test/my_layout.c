#include <stddef.h>
#include <stdio.h>
#include "../kopt_core.c"
#define P(f) printf(#f " %zu\n", offsetof(KOPTContext, f))
int main(void){
 printf("sizeof %zu\nWILLUSBITMAP %zu\nWRECTMAPS %zu\nPAGEREGIONS %zu\n",sizeof(KOPTContext),sizeof(WILLUSBITMAP),sizeof(WRECTMAPS),sizeof(PAGEREGIONS));
 P(trim);P(dev_dpi);P(writing_direction);P(zoom);P(word_spacing);P(shrink_factor);P(precache);P(rboxa);P(rectmaps);P(pageregions);P(bbox);P(language);P(dst);P(src);
 printf("bmp.type %zu\nbmp.data %zu\n",offsetof(WILLUSBITMAP,type),offsetof(WILLUSBITMAP,data));
 return 0;}
