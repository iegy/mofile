# Changelog

## 1.0.0-beta4, build 6 — 2026-12-31 (beta, not stable)
- **Vault:** move files and whole folders into an encrypted vault (AES-256-GCM, password through Argon2id, names hidden too). Every file is read back and compared before its original is deleted. Pictures, videos, songs, PDF and text open from inside it without being written to the phone unlocked. Fingerprint, automatic lock, recovery key, no screenshots, growing waits after wrong passwords. In the full edition the vault stays on the phone if MoFile is removed.
- **Tabs:** up to 10 folders open at once, each with its own history. "Open in new tab" on any folder.
- **Copy, cut and paste** straight between folders and tabs, with progress on every screen. The review screen only appears when there is something to decide. "Copy to…" and "Move to…" are still in the ⋮ menu.
- **RAR** (old and new, in parts, with passwords) and **7z** (with passwords) open and extract.
- The archive size limit of 4 GB is gone; free space is checked instead.

## 1.0.0-beta3, build 5 — 2026-12-31 (beta, not stable)
- **Pictures** fill the screen: swipe to the next one in the same list, pinch or double tap to zoom to full sharpness, animated GIF and WebP.
- **Video player:** seek, 10 seconds back and forward (also by double tap), speed, screen rotation, subtitles from an SRT or VTT file next to the video, and it continues where it stopped while the app stays open.
- **Audio player:** cover, title and artist, next and previous in the same list. It pauses when MoFile leaves the screen.
- **PDF** inside the app: zoom, jump to a page, dark pages.
- **Text** opens line by line, reads old Arabic Windows files, and wraps long lines (can be switched off).
- **Properties** moved to their own sheet, with picture size, date taken, camera and media length.
- **Trash** from inside the viewer, with undo.
- **Search** understands common misspellings and possessives: «فديوهات»، «صوري»، «اغانينا», "vedio".
- The phone's own storage is named in the app's language. The licence screen says the source code is private.

## 1.0.0-beta2, build 4 — 2026-12-31 (beta, not stable)
Repairs after a full review. Includes everything from `fix/storage-integrity` (pull request 1).
- **Your files:** copies, moves and extracted files keep their date (local storage; the system folder picker has no way to set it). A move writes the copy to the card before the original is deleted. A file caught by a crash on its way to the trash is found again, including ones lost by earlier builds.
- **Speed:** copying many files no longer lists the destination again for each one. Trash, rename and new folder no longer wait for a long copy. ZIP files open from their own list instead of being read to the end. Sorting a folder no longer blocks the screen.
- **ZIP:** Arabic names from old Windows archives; password and free space are checked before anything is written; up to 100,000 entries; a new archive never contains itself.
- **Search:** no 500-result limit, a word such as "camera" also finds files with that name, categories list exactly their kind, and going back keeps the search.
- **Lists** update after a copy, move, undo, rename or restore finishes, together with everything inside a moved folder.
- **Install APKs** from the full edition (new permission; Android still asks each time).
- **Messages** say how many items really were deleted or restored.
- **Updates:** builds can be signed with one fixed key. Earlier test builds each had their own, so they have to be uninstalled once.

## Storage and file safety fixes

- Register each grant in one Room transaction. Older duplicate records remain addressable by ID for recovery. Home, search, large files and analysis use one representative per known overlapping root. A picked folder can still be selected on its own.
- Refresh both sides of transfers and remove obsolete descendants by parent key. Never delete user files to correct an index count.
- Bound memory for reports and search, group duplicate candidates by size and check their identity and content again before trashing. Only permanent deletion frees trash space.
- Keep originals when a streamed move cannot be verified. A document provider without atomic empty-directory removal can leave an empty source folder and report a partial move.
- Protect restored files against repeat restore and purge, keep Undo visible, and guard against delayed navigation results. Improve mixed Arabic and Latin filename sorting.
- Add JVM regressions and an Android scenario for concurrent registration, overlapping grants, real duplicates, trash and restore.

## 1.0.0-beta1, build 3 — 2026-12-15 (beta, not stable)
New, from the owner's review of build 2:
- New Home: a storage card with an animated usage ring and an Analyze button, category tiles with the size and count of each kind, shortcuts the owner can pick and reorder (favourites, large files, downloads, hidden files, trash, basket, operations, free up space), recent files grouped by day with thumbnails, and the places list.
- Large files screen: size filter (50 MB to 1 GB), select several, see how much space they free, move them to the trash or send them with Jisr.
- Favourites screen for pinned folders.
- Text editor for small UTF-8 files (up to 512 KB): local files are saved through a temporary file and swapped in one step, a byte-order mark is kept, binary or non-UTF-8 files are refused, and it warns before overwriting a file another app changed.
- Send with Jisr: files go to the owner's Jisr app with a temporary read grant, from the selection menu, the basket and the large files screen. MoFile still has no INTERNET permission; only the Jisr package is visible to it.
- Softer look: rounder shapes, colour per category, fade-and-zoom transitions between screens (the same in Arabic and English).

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
