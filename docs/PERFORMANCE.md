# Performance

**Nothing has been measured on a reference phone yet.** The targets below are the spec's 1.0 goals, not results.

| Measure | 1.0 target | Status |
|---|---|---|
| Cold start | P95 first frame ≤ 1.2 s; usable Home ≤ 2 s without waiting for the index | NOT MEASURED |
| Local folder, 1000 items | P95 first 30 rows ≤ 350 ms | NOT MEASURED |
| Search, ready index of 50k items | P95 ≤ 250 ms for first 20 results | NOT MEASURED |
| Scroll 10k items with thumbnails | frameOverrunMs P95 ≤ 0 (API 31+) | NOT MEASURED |
| Large streamed copy | no OOM/ANR; transfer buffer ≤ 8 MiB per operation | Design: fixed 64 KiB stream buffer, one item at a time |
| Data safety | zero lost/modified source files | JVM fault matrix passes (see TESTS) |

Design choices that serve these targets: lists are lazy; folder listing runs off the main thread; the index is built in the background and Home never waits for it; search runs on the index with a 200 ms debounce; thumbnail cache size is configurable (16–1024 MB).

Emulator only (Android 14 AVD, `RealFlowsTest.largeFolder_opensAndScrolls`, build `0d9e259`): a folder of 3000 files (300 JPEGs) lists in ~650 ms and shows its first row after ~1.1 s. The emulator's software GPU makes frame timing meaningless (GPU P90 ~5 s), so scroll smoothness is still NOT MEASURED.

To measure: build a profileable release-like variant, use Macrobenchmark on a mid-range 6 GB / 60 Hz phone, 3 warm-up rounds then 30 runs per scenario, report P50/P95 and keep traces. Do not use emulator numbers.
