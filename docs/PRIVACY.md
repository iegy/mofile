# Privacy

- **No INTERNET permission**, no analytics, no ads, no crash reporting, no accounts. CI checks the merged manifests and fails if `INTERNET`, `QUERY_ALL_PACKAGES` or an accessibility service appears, and fails if the scoped flavor requests `MANAGE_EXTERNAL_STORAGE` or `REQUEST_INSTALL_PACKAGES`.
- **Send with Jisr** hands chosen files to the owner's Jisr app on the same phone (package `net.iegy.jisr`) through Android's share intent with a temporary read grant. MoFile itself sends nothing over a network; the manifest declares visibility of that one package only.
- **What is stored on the device** (Room database, app-private): the places you allowed, a file-name index (names, sizes, dates, paths — never contents), operations log, trash records, basket references and saved collections, saved search filters, destination history (can be turned off), thumbnail cache.
- **Backups**: app data is excluded from cloud backup and device transfer (`dataExtractionRules`), so file names do not leave the device through backups.
- **Removing a place** erases its index, destination history and basket references. Settings has separate buttons to clear the index, destination history, saved filters, finished operations and the thumbnail cache. None of these touch your files.
- **Logs**: MoFile does not write to the system log.
- **Sharing** uses read-only content URIs granted to the receiving app only.
- **Permissions**: full flavor — `MANAGE_EXTERNAL_STORAGE` (and legacy read/write up to API 29), `POST_NOTIFICATIONS`, `FOREGROUND_SERVICE` + `FOREGROUND_SERVICE_DATA_SYNC`, and `REQUEST_INSTALL_PACKAGES` so that an APK can be opened (Android asks the person and shows its own install screen). Scoped flavor — the same without storage permissions; access is per folder through the system picker.
- `manifest-permissions-*.txt` in CI outputs also lists `android.permission.DUMP`: that is the *protection* on AndroidX ProfileInstaller's receiver (only the system can call it), not a permission MoFile requests.
