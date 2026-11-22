# PDF Reflow in Prism (KOReader's K2pdfopt engine)

Prism reflows PDFs with the **real K2pdfopt**, the engine KOReader uses, driven the same way KOReader drives it.
When the native engine can't be loaded (x86_64 devices, 16 KB-page-size devices where the 4 KB-aligned KOReader
libraries are refused, load errors) it automatically falls back to a Kotlin text re-flow (described further down).

## Why native, and how

K2pdfopt is ~100k lines of C (Willus' bitmap analysis, built on Leptonica). There is no Java/Kotlin port of it
(searched; none exists), and a faithful rewrite is not realistic. KOReader already ships it compiled for Android
(statically inside `libkoreader-monolibtic.so`, exported symbols `k2pdfopt_reflow_bmp`, `bmp_*`, …), so Prism bundles
those binaries (`app/src/main/jniLibs/<abi>/`, see `NOTICE-KOREADER.md`) and calls them:

```
PdfRenderer  --bitmap-->  libkoptjni.so (app/src/main/cpp)  --dlopen/dlsym-->  libkoreader-monolibtic.so
 (Kotlin)                 kopt_core.c  = KOPTContext + k2pdfopt_reflow_bmp()                 (K2pdfopt)
        reflowed bitmap (ink mask tinted with the theme colour, or RGB)  <--  kc.dst
```

Per page (`NativeReflowEngine`), mirroring `koptinterface.lua`:
1. `zoom = 1.5 * font_size * quality * dev_width / page_width`; render the page at that size (`page:getPagePix`)
2. fill a `KOPTContext` (same fields as `createContext`: columns, margin, justification, word/line spacing, contrast = 1/contrast, indent, trim, writing direction, dev dpi/size…)
3. `k2pdfopt_reflow_bmp(kc)` → `kc.dst`, a single-column page `dev_width` px wide
4. slice (≤1024 px) and display; gray output is an `ALPHA_8` ink mask tinted with the text colour (dark mode for free), colour output is ARGB.

Everything is lazy and cached: only visible pages (+1 prefetched) are reflowed, on one dedicated thread (K2pdfopt isn't re-entrant).

### How the glue was verified (no Android toolchain was available in the sandbox)
* `kopt_core.c` struct copy vs the real `libk2pdfopt` headers: **identical** `sizeof` (1848) and field offsets.
* libk2pdfopt was built from KOReader's source on the host and the same `kopt_core.c` was run against it with real
  PDF pages (two-column paper with figure): correct reading order, merged columns, headers/footers dropped,
  figure kept (gray and RGB input), OCR-checked text integrity, sliced = full reads, ASan/UBSan clean (the only
  leak is ~12 KB inside libk2pdfopt itself, same as in KOReader).
* **Not** verified here: Gradle/CMake build, the Kotlin sources, and loading KOReader's ARM binaries on a device.

### Findings from testing
* `dev_dpi` barely matters; **quality 1.5** removes the rare split words seen at 1.0 (default stays KOReader's 1.0, "high" in *More*).
* Cost on a desktop core: 0.2 s/page (q 1.0), 0.5 s (q 1.5).

### Limitations
* APK size: +~20 MB per ABI (arm64 19.8 MB, armv7 14 MB, x86 20.8 MB); universal APK +~55 MB.
* KOReader's libraries are 4 KB ELF-aligned → may be rejected on devices running a 16 KB page-size kernel (then the Kotlin fallback is used).
* Word boxes (`k2pdfopt_get_reflowed_word_boxes`) aren't hooked up yet, so no text selection/search inside native-reflowed pages.
* Output is bitmap, like KOReader's: text can't be re-coloured except gray mode's ink tint.

---

# Kotlin text reflow (fallback engine)


## How KOReader does it (research summary)

Source: `frontend/ui/data/koptoptions.lua`, `defaults.lua`, `apps/reader/modules/readerkoptlistener.lua`,
`readerpaging.lua`, `document/koptinterface.lua`.

* The bottom bar in the screenshot is the **kopt config bar**. The "Font Size / Word Gap / Reflow" panel is the
  text tab (`appbar.textsize`). Every option except *Reflow* has `enabled_func = text_wrap == 1`, so it is
  greyed out while reflow is off.
* **Reflow** = `text_wrap` 0/1, event `ReflowUpdated` -> `ReaderPaging:onReflowUpdated` redraws the page,
  restores the zoom mode (reflow forces "page" zoom) and re-inits scroll state. The position is kept via page mapping.
* **Font size row** = `font_size`, presets `{0.2 … 2.0}` drawn at display sizes `{12 … 35}`; exact match is underlined.
  **Font Size decrease/increase** = event `FineTuningFontSize`, delta ±0.05 (range 0.1–3.0).
* **Word Gap** = `word_spacing`, `{0.05, -0.2, 0.375}` = small / auto / large.
* Other reflow settings: `line_spacing {1.0,1.2,1.4}`, `justification {-1 auto,0,1,2,3}`,
  `max_columns 1..3`, `writing_direction LTR/RTL`, `quality {0.5,1.0,1.5}`; all stored per document with global defaults.
* Engine: each page bitmap goes through **K2pdfopt** (C): region/column detection by white-space projection,
  line + word cutting, re-layout to screen width, figures kept as bitmaps.

## How it maps onto Prism

K2pdfopt can't be built here and works on pixels, whereas Prism already depends on PDFBox which gives exact glyph
boxes. The same pipeline is therefore done on glyph geometry:

| K2pdfopt stage | Prism (`screen/viewer/pdf/reflow/ReflowEngine.kt`) |
|---|---|
| line / word cutting | glyphs -> baseline rows -> words (gap based, explicit spaces honoured, fake-bold dedupe, ligatures) |
| column detection (`max_columns`) | vertical coverage histogram, widest empty gutters, ≤ max_columns-1, share-of-words sanity check |
| XY-cut reading order | bands split by full-width lines / figures, columns read top-down, L→R (R→L for RTL) |
| re-layout | Compose text engine (live): font scale, word gap, line spacing, alignment, hyphenation |
| (implicit by cropping) | repeated header/footer + page-number removal (sampled over 12 pages) |
| paragraphs | indent, leading, short-line, heading (size/bold), list-marker heuristics, de-hyphenation, merging across columns/pages |
| figures as bitmaps | image XObject boxes -> region cropped from `PdfRenderer` on demand; scanned pages shown as page bitmap |
| `justification = auto` | per-paragraph detection of original alignment (justified / left / centred) |

Files:

* `ReflowSettings.kt` – settings (= `kopt` configurable), `WordGap`, per-document + global persistence.
* `ReflowEngine.kt` – streaming analysis (`Flow<ReflowSnapshot>`, cancellable, progressive: text appears after ~3 pages).
* `ReflowView.kt` – continuous reflowed view; long-press copies a paragraph.
* `ReflowConfigBar.kt` – KOReader style bottom bar (3 tabs: Text / Layout / More).
* `ReflowImageRenderer.kt` – cropped figure rendering with LRU cache.
* Hooks: `EnhancedPdfViewerContent` (state, overlay, bar), `DocumentTopBar` (overflow menu: "Reflow text", "Reflow settings").
  The obsolete `PdfReflowView` stub was removed.

Behaviour differences from KOReader (intentional / known limits)

* Continuous scroll instead of fixed pages (page chip still shows the source page).
* Works from the PDF text layer; scanned pages without text fall back to the page image (no OCR / bitmap re-cutting).
* Vector-only figures (no image XObject) and tables are linearised as text; images on rotated pages are skipped.
* Contrast / render DPI / "speckle size" options are not ported (they only apply to bitmap reflow).
* Strings are hard-coded English like the rest of the viewer UI (avoids MissingTranslation lint for 9 locales).
