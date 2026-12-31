# Decisions log

| Date | Decision | Why |
|---|---|---|
| 2026-12-14 | `compileSdk`/`targetSdk` 36, `minSdk` 26 | Newest SDK supported by the pinned AGP 8.10 toolchain. Re-check Play's target requirement and move to API 37 (Android 17) before a public release. |
| 2026-12-14 | Two flavors, `scoped` default for the store | Keeps `MANAGE_EXTERNAL_STORAGE` out of the store build (see PLAY-ACCESS). |
| 2026-12-14 | Own trash folder `.MoFileTrash` on the same source instead of `MediaStore.createTrashRequest` | Works the same for SAF trees, local folders and all file types, is reachable by an atomic rename, and keeps records rebuildable from sidecars. MediaStore trash only covers media rows and auto-deletes after 30 days. |
| 2026-12-14 | Conflicts never replace | "Replace" requests are mapped to keep-both inside the engine; users rename or delete afterwards. Removes the main data-loss path. |
| 2026-12-14 | Custom `ShareProvider` instead of `FileProvider` | `FileProvider` needs fixed path roots, which would expose the whole shared storage root in the full flavor. Random per-process tokens expose only the chosen files. |
| 2026-12-14 | Duplicate hashes cached in memory for the session | Lets a cancelled duplicate scan resume quickly without storing content hashes on disk. Deletion always re-hashes and byte-compares at the moment of action. |
| 2026-12-14 | Manual DI (`AppContainer`) | Small app, no annotation processing beyond Room; easy to reason about in tests. |
| 2026-12-14 | Navigation arguments through `UiBus` | Keeps file paths out of navigation routes and saved state. After process death the affected screen shows "not found" instead of acting on stale data. |
| 2026-12-14 | Release builds unsigned in CI | No owner signing key is available to CI. Debug APKs are the installable test builds; no shared release key was created. |
| 2026-12-31 | Separate lanes for copy/move and for small actions | One shared lane made trash and rename wait silently for a long copy. The engine re-checks its source and never replaces a name, so running beside it is safe. |
| 2026-12-31 | `REQUEST_INSTALL_PACKAGES` in the full flavor only | Without it Android refuses to open an APK from a file manager. Google Play restricts it, so the store build doesn't have it. |
| 2026-12-31 | Own reader for the ZIP directory | `ZipInputStream` reads the whole archive to list it and fails on names in old code pages; `ZipFile` needs a path and hides the password flag. |
| 2026-12-31 | One owner signing key, kept outside the repository | CI reads it from four `MOFILE_*` secrets. Without them builds are signed with a throwaway key, as before. |
| 2026-12-31 | Source code is private, all rights reserved | The owner's decision; replaces "license not chosen" of 2026-12-14. |
| 2026-12-31 | Media3 ExoPlayer for video and audio, Android's PdfRenderer for PDF | ExoPlayer opens more formats than the system player and stays offline: its network-state permission is removed from the manifest. |
