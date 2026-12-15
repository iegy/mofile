# STATUS

Last updated: 2026-12-15 · version **1.0.0-beta1, build 2** (beta, not stable)

| Milestone | State | Evidence |
|---|---|---|
| M0 Foundation | Done | Clean CI builds of both flavors, manifest check, adaptive icon, RTL, credit, light/dark |
| M1 First use | Done (code), device check partial | Access screen, SAF + local sources, open/share/create/rename; emulator screenshots |
| M2 Transfer | Done (code + JVM fault tests) | 17 engine tests incl. T04–T09; emulator copy/move tests |
| M3 Recovery | Done (code + JVM + emulator) | Trash/restore tests incl. T10; emulator T10 |
| M4 Search & space | Done (code + JVM) | T13–T15 on JVM; search/space screens on emulator |
| M5 Tools | Partial | ZIP and batch rename done (JVM tests). Two panes on wide windows (≥840dp, can be turned off in Settings) with independent history per pane, and a quick switch between the last two folders on phones (emulator tests). TalkBack, 200% font and a real tablet NOT RUN |
| M6 Delivery | Partial | CI, debug APKs, unsigned release APK/AAB, docs. No reference-phone measurements, no signed release, no upgrade test |

## Owner's first phone test (2026-12-15) and what changed
- **Rename and Create ZIP "did not work":** opening the Rename, Create ZIP or New folder dialog closed the app (focus was requested before the dialog window existed). Fixed in `0c2f2bd`. `RealFlowsTest` now drives the real menus (long-press, ⋮, dialog, confirm) on a phone layout, a portrait tablet and a landscape tablet with two panes; all pass on the emulator.
- **Freezes:** seven causes fixed (listing syscalls per file, indexer priority and batch size, search re-running on every index tick, database queries re-created on every recomposition, ZIP tied to the screen, rename check listing the whole folder, breadcrumb stat per level), plus cheaper rows while scrolling (allocation-free natural sort, cached date format).
- **Measured on the emulator (Android 14), not a phone:** a folder of 3000 files lists in about 0.65 s and its first row shows after about 1.1 s; rename inside it works. Scroll smoothness can't be judged on this emulator (software GPU, GPU frame times in seconds), so it still needs a real phone.

## Last tested
- CI (every push): unit tests (core 25, storage 25), lint for both flavors, assemble debug + release (unsigned) APKs and AABs, merged-manifest permission check — all green.
- Emulator (Android 14, API 34, run on `0d9e259`): full flavor 14 device tests passed (incl. the 4 `RealFlowsTest` flows), scoped flavor 14 run with 12 full-only tests skipped and 2 passed; screenshots in English and Arabic for both flavors.

## Not done / open
- Only one quick owner test on a real phone so far; the fixes above are verified on the emulator only. No performance measurement on a reference phone (see PERFORMANCE.md).
- ZIP create/extract run in the app process, not in the foreground service, so Android can stop them if the app is left in the background for long.
- Release builds are **unsigned** (no owner key in CI); only debug APKs are installable.
- T01, T20, T21, T22, T24 not run; several others only at logic level (see TESTS.md).
- Two panes and the quick switch were checked on the emulator only (a wide window made with `wm size`), not on a real tablet or a foldable; keyboard focus moving between panes is not tested.
- Emulator screenshots are 320×640 (small AVD); phone and tablet screenshots from real hardware are still needed.
- Repository license not chosen by the owner.

## Next step
Install the debug APK on a phone and run T03, T06 and T10 by hand, then T01/T20/T21.
