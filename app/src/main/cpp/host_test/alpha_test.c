#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include "../kopt_core.h"
static uint8_t *rd(const char*f,int*w,int*h){FILE*fp=fopen(f,"rb");char m[3];int mx;fscanf(fp,"%2s %d %d %d",m,w,h,&mx);fgetc(fp);size_t n=(size_t)*w**h;uint8_t*p=malloc(n);fread(p,1,n,fp);fclose(fp);return p;}
int main(void){
  int w,h; uint8_t*px=rd("src1-1.pgm",&w,&h);
  if(kopt_load(NULL))return 2;
  KoptParams p; memset(&p,0,sizeof p); p.trim=1;p.wrap=1;p.white_threshold=-1;p.indent=1;p.columns=2;p.dev_dpi=420;p.dev_width=1080;p.dev_height=2000;p.justification=3;
  p.quality=1.0;p.zoom=1620.0/595.276;p.margin=0.1;p.contrast=1;p.defect_size=1;p.line_spacing=1.2;p.word_spacing=-0.2;p.page_w_pts=595.276f;p.page_h_pts=841.89f;
  KoptResult*r=kopt_reflow(&p,px,w,h,1); if(!r)return 3;
  int rw=kopt_result_width(r),rh=kopt_result_height(r);
  uint32_t*a=malloc((size_t)rw*rh*4); uint8_t*m=malloc((size_t)rw*rh);
  if(kopt_result_argb(r,0,rh,a)||kopt_result_alpha(r,0,rh,m))return 4;
  long bad=0,ink=0; for(size_t i=0;i<(size_t)rw*rh;i++){ if((255-(a[i]&255))!=m[i])bad++; if(m[i]>128)ink++; }
  /* sliced access (what the app does) must equal full access */
  uint8_t*sl=malloc((size_t)rw*1024); long sbad=0;
  for(int row=0;row<rh;row+=1024){int n=rh-row<1024?rh-row:1024; if(kopt_result_alpha(r,row,n,sl))return 5; if(memcmp(sl,m+(size_t)row*rw,(size_t)rw*n))sbad++;}
  printf("%dx%d: alpha-vs-argb mismatches=%ld, sliced mismatches=%ld, ink pixels=%ld\n",rw,rh,bad,sbad,ink);
  printf("out-of-range request rc=%d (expect -1)\n",kopt_result_alpha(r,rh-1,5,sl));
  kopt_result_free(r); return 0;}
