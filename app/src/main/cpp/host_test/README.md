# Host-side verification of the native bridge (not part of the Android build)

Builds libk2pdfopt from KOReader's source on a PC and runs `kopt_core.c` against it.

```sh
# 1. real library (same exported API as KOReader's Android monolib)
git clone --depth 1 https://github.com/koreader/libk2pdfopt && sudo apt install cmake libleptonica-dev libtesseract-dev libpng-dev libjpeg-dev poppler-utils
cmake -S libk2pdfopt/lib -B k2build -DCMAKE_BUILD_TYPE=Release && cmake --build k2build -j8
export KOPT_LIB=$PWD/k2build/libk2pdfopt.so.2
# 2. struct layout must match the real headers
gcc -w $(pkg-config --cflags lept) -Ilibk2pdfopt/lib -Ilibk2pdfopt/k2pdfoptlib -Ilibk2pdfopt/willuslib real_layout.c -o real_layout && gcc -w my_layout.c -o my_layout -ldl -lpthread && diff <(./real_layout) <(./my_layout) && echo IDENTICAL
# 3. reflow a page (args: in out devW devH dpi font quality pageWpts pageHpts wordSpacing - columns justification)
pdftoppm -gray -f 1 -l 1 -scale-to-x 1620 -scale-to-y -1 test2col.pdf src
gcc -O1 kopt_test.c ../kopt_core.c -o kopt_test -ldl -lpthread && ./kopt_test src-1.pgm out.ppm 1080 2000 420 1.0 1.0 595.276 841.89 -0.2 x 2 3
```
`sample_original_vs_reflowed.png`: original two-column page (left) and K2pdfopt's reflowed output (right).
