# Changelog

## 1.0.0-beta1, build 2 — 2026-12-15 (beta, not stable)
Fixes from the owner's test on a real phone:
- Rename, Create ZIP and New folder closed the app as soon as their dialog opened (focus was requested before the dialog window existed). Fixed and covered by `RealFlowsTest`, which drives the real menus on phone, tablet and two-pane layouts.
- ZIP create/extract now run outside the screen: they survive rotation and leaving the screen, show a progress bar with Cancel, and refresh the folder when done.
- Rename, trash, delete and new folder no longer get cancelled if the screen changes mid-way.
- Less freezing: folder listings skip three permission checks per file, the name check no longer lists the whole folder, the breadcrumb no longer stats every level, the indexer runs at background priority and writes in larger batches, search no longer re-runs on every index tick, and database queries are no longer re-created on every recomposition.

## 1.0.0-beta1 — 2026-12-14 (beta, not stable)
- Two flavors: `scoped` (folder access, no all-files permission) and `full` (all-files access).
- Access screen, Home with places/categories/recent, Browse with list/grid, sort, hidden files, selection and RTL.
- Safe copy/move engine with review, keep-both conflicts, verification, cancel/retry-failed, persistent log, crash recovery and a foreground service.
- Basket of references with saved collections.
- Recoverable trash (`.MoFileTrash`) with restore to a chosen folder; separate permanent delete.
- Arabic/English search with saved filters and a background index.
- Space analysis with confirmed duplicates (SHA-256 + byte compare).
- ZIP create/browse/selective extract with path-traversal and size guards; batch rename with preview.
- Two panes on wide windows (≥840dp) with separate folders and history, an active-pane border, and an option to turn it off; quick switch chip between the last two folders.
- Viewer for images, text and properties with on-demand SHA-256.
- Settings, allowed places, About with credit "Mohammed Hussein | iegy.net", third-party licenses.
- Known gaps: see docs/STATUS.md and docs/TESTS.md.
