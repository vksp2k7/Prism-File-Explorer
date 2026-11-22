# Bundled KOReader native libraries

Files in `arm64-v8a/`, `armeabi-v7a/` and `x86/`:

| file | what it is |
|---|---|
| `libkoreader-monolibtic.so` | KOReader's statically combined native libraries. Prism only uses the **K2pdfopt** part (`k2pdfopt_reflow_bmp`, `bmp_*`, `wrectmaps_*`) |
| `libluajit.so` | LuaJIT, a `DT_NEEDED` dependency of the monolib (never executed by Prism) |

* Extracted unmodified from the official release APKs
  `https://github.com/koreader/koreader/releases/tag/v2026.07.1`
  (`koreader-android-{arm64,arm,x86}-v2026.07.1.apk`, `lib/<abi>/`).
* KOReader is AGPL-3.0; K2pdfopt (Willus.com) is GPL-3.0+. Corresponding source:
  https://github.com/koreader/koreader , https://github.com/koreader/koreader-base ,
  https://github.com/koreader/libk2pdfopt . Prism is GPL-3.0; the combination is distributed under the
  GPL-3.0 / AGPL-3.0 terms (compatible via GPLv3 §13), so keep this notice and the source offer with any release.
* No x86_64 build is published by KOReader; on x86_64 devices Prism automatically uses its Kotlin text reflow.

SHA-256 of the bundled files:

```
30beab2623c0e20681d2a9a65fbace839bb1b642c2b853a65ba0e9c022fb4bb5  arm64-v8a/libkoreader-monolibtic.so
b8d2121b281464a5dc57993d183b8b09b5e3302bb71a45cf40f8a0235e0c8d40  armeabi-v7a/libkoreader-monolibtic.so
0a4f5b32af249945eb45b367ce60c1fa7389a5cbb73ef613d10cf3edef27f0f1  x86/libkoreader-monolibtic.so
6c45cd5bb6f1666f44ebf1c6b2767ac120c55c6bdb4a7c144b986aab6bd2b2bb  arm64-v8a/libluajit.so
1e460de8c64427786b005ba97a14e4b86e603b03deefb2dda6bc9bb002b308f8  armeabi-v7a/libluajit.so
0b5eff1c8811921d1e85ff13bd9f1f479c3f2c972c476e00d124cc7dc7547fa8  x86/libluajit.so
```

## Updating
Replace the files with the ones from a newer KOReader Android APK. The bridge (`app/src/main/cpp`) only relies on
these exported symbols: `bmp_init bmp_free bmp_alloc bmp_bytewidth wrectmaps_init wrectmaps_free k2pdfopt_reflow_bmp`
(+ optional `boxaDestroy numaDestroy`) and on the `KOPTContext` layout from `koreader-base/ffi/koptcontext_h.lua`.
If KOReader ever changes that struct, update `kopt_core.c` accordingly (`docs/REFLOW.md` explains how to verify it).
