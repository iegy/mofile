# STATUS

Last updated: 2026-12-14 · version **1.0.0-beta1** (beta, not stable)

| Milestone | State | Evidence |
|---|---|---|
| M0 Foundation | Done | Clean CI builds of both flavors, manifest check, adaptive icon, RTL, credit, light/dark |
| M1 First use | Done (code), device check partial | Access screen, SAF + local sources, open/share/create/rename; emulator screenshots |
| M2 Transfer | Done (code + JVM fault tests) | 17 engine tests incl. T04–T09; emulator copy/move tests |
| M3 Recovery | Done (code + JVM + emulator) | Trash/restore tests incl. T10; emulator T10 |
| M4 Search & space | Done (code + JVM) | T13–T15 on JVM; search/space screens on emulator |
| M5 Tools | Partial | ZIP and batch rename done (JVM tests). **Two-pane mode for wide screens (≥840dp) is not built yet**; tablets/TalkBack NOT RUN |
| M6 Delivery | Partial | CI, debug APKs, unsigned release APK/AAB, docs. No reference-phone measurements, no signed release, no upgrade test |

## Last tested
- CI (every push): unit tests (core 25, storage 25), lint for both flavors, assemble debug + release (unsigned) APKs and AABs, merged-manifest permission check — all green.
- Emulator (Android 14, API 34, manual run): 7 device flow tests + screenshot capture in English and Arabic for both flavors — passed.

## Not done / open
- No test on a real phone or tablet yet; no performance measurement (see PERFORMANCE.md).
- Release builds are **unsigned** (no owner key in CI); only debug APKs are installable.
- T01, T20, T21, T22, T24 not run; several others only at logic level (see TESTS.md).
- Two-pane mode (spec S06/M5) is not built yet; wide screens use the single-pane layout. Quick switch between the last two folders is also missing.
- Emulator screenshots are 320×640 (small AVD); phone and tablet screenshots from real hardware are still needed.
- Repository license not chosen by the owner.

## Next step
Install the debug APK on a phone and run T03, T06 and T10 by hand, then T01/T20/T21.
