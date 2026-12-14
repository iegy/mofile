# Changelog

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
