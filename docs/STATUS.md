# STATUS

Last updated: 2026-12-31 · version **1.0.0-beta4, build 6** (beta, not stable)

| Milestone | State | Evidence |
|---|---|---|
| M0 Foundation | Done | Clean CI builds of both flavors, manifest check, adaptive icon, RTL, credit, light/dark |
| M1 First use | Done (code), device check partial | Access screen, SAF + local sources, open/share/create/rename; emulator screenshots |
| M2 Transfer | Done (code + JVM fault tests) | Engine tests incl. T04–T09 and build 4's; emulator copy/move tests |
| M3 Recovery | Done (code + JVM + emulator) | Trash/restore tests incl. T10 and crash rescue; emulator T10 |
| M4 Search & space | Done (code + JVM) | T13–T15 on JVM; search/space screens on emulator |
| M5 Tools | Partial | ZIP and batch rename done. TalkBack, 200% font and a real tablet NOT RUN |
| M6 Delivery | Partial | CI, signed release for direct install, docs. No reference-phone measurements, no upgrade test |

## Build 6 (2026-12-31): vault, tabs, RAR and 7z
- **Emulator** (Android 14, run 53037595011 on `2db29ad`): all 26 full-edition tests and the scoped ones passed, among them the whole life of a file in the vault, tabs with paste, and locked archives. The shrunk release build opened a RAR and a 7z, made a vault, and opened it with a fingerprint on the emulator's sensor.
- **Not tested:** a real phone and its sensor, a vault with thousands of files or very large ones, RAR parts of real size, SD card.

## Build 5 (2026-12-31), the viewer
- **Emulator** (Android 14, run 52991329897 on `9464a50`): all 8 screen-flow tests passed, one of them opening pictures, a video with subtitles, a song, a PDF, a broken PDF and old Arabic text. The shrunk release build played a clip.
- The full set ran on `c8fbf47` (run 52986468217): everything passed but the new viewer test, which found that Trash inside the viewer lost the list. Fixed and rerun since.
- **Not tested:** a real phone, long or 4K videos, large PDFs, SD card.

## Build 4 (2026-12-31), repairs after a full review
What changed is in [CHANGELOG](../CHANGELOG.md). Tested on:
- **JVM:** 49 core and 55 storage tests.
- **Emulator** (Android 14, run 52895126370 on `c625c66`): 22 full-edition tests; 2 scoped tests ran and 20 full-only ones were skipped.
- **Release build** (shrunk, run on `07cc609`, same app code): `.github/smoke-release.sh` opened every screen, a category, a picture and went back.
- **Copy speed on that emulator:** 1000 small files 18.0 s, 200 files 4.1 s. Before the database writes were reduced: 37.3 s and 9.0 s.

**Not tested:** any real phone, a real SD card or USB drive, installing an APK by hand, and folders added through the system picker (their dates can't be kept).

## Build 3 (2026-12-15), the owner's six ideas
- **Home:** storage card with a usage ring and an Analyze button, categories with size and count, shortcuts the owner can add, remove and reorder, recent files grouped by day, places.
- **Large files:** a screen of the biggest files with size filters (50 MB to 1 GB), select and move to the trash.
- **Favourites:** pinned folders now live on their own screen.
- **Text editor:** edit text files up to 512 KB from the viewer; strict UTF-8 (BOM kept), refuses binary files, saves through a temporary file and an atomic move, warns before overwriting a file that changed meanwhile, and asks before leaving with unsaved changes.
- **Send with Jisr:** files go to the owner's Jisr app on the same phone with a temporary read grant. MoFile still has no INTERNET permission; it can see only the Jisr package.
- **Look:** softer navy and turquoise colours, rounder shapes, fade and scale transitions between screens.
- **Fixed during review:** the index never removed rows for deleted files when Android kept one folder closed (like Android/data); it now cleans up whenever the storage root was read and the walk wasn't cut short.

## Owner's first phone test (2026-12-15) and what changed
- **Rename and Create ZIP "did not work":** opening the Rename, Create ZIP or New folder dialog closed the app (focus was requested before the dialog window existed). Fixed in `0c2f2bd`. `RealFlowsTest` now drives the real menus (long-press, ⋮, dialog, confirm) on a phone layout, a portrait tablet and a landscape tablet with two panes; all pass on the emulator.
- **Freezes:** seven causes fixed (listing syscalls per file, indexer priority and batch size, search re-running on every index tick, database queries re-created on every recomposition, ZIP tied to the screen, rename check listing the whole folder, breadcrumb stat per level), plus cheaper rows while scrolling (allocation-free natural sort, cached date format).
- **Measured on the emulator (Android 14), not a phone:** a folder of 3000 files lists in about 0.65 s and its first row shows after about 1.1 s; rename inside it works. Scroll smoothness can't be judged on this emulator (software GPU, GPU frame times in seconds), so it still needs a real phone.

## Last tested before build 4
- CI (every push): unit tests (core 39, storage 25), lint for both flavors, assemble debug + release (unsigned) APKs and AABs, merged-manifest permission check — all green.
- Emulator (Android 14, API 34, run 49503728739 on `9e0f313`): full flavor 17 device tests passed (incl. the editor and large-files flows), scoped flavor 17 run with 15 full-only tests skipped and 2 passed; screenshots in English and Arabic for both flavors.

## Not done / open
- Build 3 features (new Home, large files, favourites, text editor, Send with Jisr) are checked on the emulator only. Send with Jisr was not tried with Jisr installed (the emulator has no Jisr).
- Only one quick owner test on a real phone so far; the fixes above are verified on the emulator only. No performance measurement on a reference phone (see PERFORMANCE.md).
- ZIP create/extract run in the app process, not in the foreground service, so Android can stop them if the app is left in the background for long.
- CI signs with the owner's key only after the four `MOFILE_*` secrets are added; until then its builds can't update an installed MoFile.
- T01, T20, T21, T22, T24 not run; several others only at logic level (see TESTS.md).
- Two panes and the quick switch were checked on the emulator only (a wide window made with `wm size`), not on a real tablet or a foldable; keyboard focus moving between panes is not tested.
- Emulator screenshots are 320×640 (small AVD); phone and tablet screenshots from real hardware are still needed.

## Next step
Install the debug APK on a phone and run T03, T06 and T10 by hand, then T01/T20/T21.
