# Architecture

Three Gradle modules:

| Module | Kind | Responsibility |
|---|---|---|
| `:core` | pure Kotlin/JVM | Models (`NodeRef`, `Entry`, `Source`), naming rules and conflict names, Arabic/English query parser and search ranking, date ranges with a fixed clock/zone, duplicate finder, space analysis, ZIP path guard, batch-rename planner. No Android types, fully unit tested on the JVM. |
| `:storage` | Android library | Storage backends (`LocalBackend` for `java.io.File`, `SafBackend` for SAF trees), `SourceRepository` (grants, access checks, scope wipe), Room database (sources, operations + items, trash records, basket/collections, index, saved filters, destination history), `OperationEngine`, `TrashManager`. |
| `:app` | Android app | Compose UI (Material 3), `AppContainer` (manual DI), foreground `FileOpsService`, indexer, ZIP and rename tools, settings, share provider. Flavors `scoped` and `full`. |

## Data flow for copy/move
1. `OperationEngine.preflight` stats every selected item, detects self/descendant targets (`INSIDE_SELF`), unknown relations across providers, name conflicts and free space, and returns a report with blockers. Nothing is written.
2. `enqueue` persists the operation and one row per item before any external effect.
3. `run` processes items one by one: stream into a hidden temp name in the destination, hash while reading, verify (size or full re-read), commit to a unique final name (never replace), and only then delete the source for a move. Every transition is written to Room before and after the side effect, so `recover()` can reconcile after a crash (T08).
4. `FileOpsService` (foreground, `dataSync`) drives queued operations and shows progress; the in-app Operations screen shows the same state from Room.

## Trash
`TrashManager` moves items with an atomic rename into `.MoFileTrash` at the root of the same source, writing a JSON sidecar per item and a `.nomedia` file. Records live in Room and can be rebuilt from sidecars. Restore goes back to the original folder with keep-both naming, or asks for a destination when the folder is gone. Items that cannot be moved atomically are reported as not recoverable and only deleted after a separate confirmation.

## Search and index
`Indexer` walks each granted source in the background into `index_entries` (no file contents). `QueryParser` turns a phrase into chips (type, size, date, path hint, literal); `SearchEngine` filters and ranks. Destructive words in a query are ignored and the user is told.

## UI
Single activity, Navigation Compose with string routes; transient arguments travel through `UiBus` StateFlows. Bottom bar: Home, Browse, Space. Basket bar appears whenever the basket is not empty. Locale switching uses `LocaleManager` on API 33+ and a wrapped context below.

## Sharing
`ShareProvider` serves `content://<app>.share/<token>` URIs for local files (full flavor) with read-only grants and random tokens valid for the current process only; SAF documents are shared with their own content URIs. No `file://` URI ever leaves the app.
