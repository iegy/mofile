# Acceptance tests (spec T01–T24)

Result states: **PASS**, **FAIL**, **BLOCKED**, **NOT RUN**. A test only counts as PASS when it was actually executed.

Where tests ran (2026-12-14):
- **JVM**: `:core:test` (25 tests) and `:storage:testDebugUnitTest` (25 tests) on every push in GitHub Actions (ubuntu-24.04, JDK 17), using synthetic files in temporary folders, a fixed clock/zone and fault-injecting test backends.
- **Emulator**: `connectedFullDebugAndroidTest` / `connectedScopedDebugAndroidTest` on an Android 14 (API 34, google_apis, x86_64) emulator in GitHub Actions, run manually via *workflow_dispatch*. Full flavor with all-files access granted by `appops`; scoped flavor skips file tests because a test cannot answer the system folder picker. Test data lives in a fresh `MoFileDeviceTest-*` folder that is deleted afterwards.
- **Real phone / tablet**: none yet. The emulator is not evidence of real-device behaviour or performance.

| ID | Status | Evidence | Gap |
|---|---|---|---|
| T01 | NOT RUN | Access screen renders in both languages (emulator screenshots). | Picker grant, refusal and reopen after restart need a person on a device. |
| T02 | PASS (JVM, engine) | `revokedSourceFailsWithoutWriting_T02` | UI part (results/thumbnails disappear, relink prompt) NOT RUN. |
| T03 | PASS (JVM + emulator) | `t03_basketDedupAndNesting`; device `t03_basketHoldsFourReferencesOnly` (4 refs, duplicate rejected, no files created) | App restart between steps and sharing to a real receiver NOT RUN. |
| T04 | PASS (JVM + emulator) | `folderIntoItselfIsBlockedBeforeAnyWrite_T04`, `t04_copyIntoSelfOrDescendantBlocked`; device `t04_copyIntoOwnChildIsRefused` | Via a second path to the same folder (SAF + local) NOT RUN. |
| T05 | PASS (JVM + emulator) | `keepBothNeverTruncatesExisting_T05`, `t05_keepBothNumbersBeforeExtension`; device `t05_conflictKeepsBoth` | Competing write at the exact moment of commit only simulated. |
| T06 | PASS (JVM, simulated) | `destinationFailureKeepsSourceAndRetriesOnlyFailed_T06`, `noSpaceIsReportedBeforeWriting` | Real full disk / removed SD card NOT RUN. |
| T07 | PASS (JVM) | `sourceChangingDuringReadIsNeverDeleted_T07`, `providerWithoutRenameWritesExclusiveFinalDocument` | Real provider without re-read NOT RUN. |
| T08 | PASS (JVM, simulated crash points) | four `crash*_T08` tests | Killing the real process mid-operation NOT RUN. |
| T09 | PASS (JVM) | `cancelAfter37ThenRetryFinishesRestWithoutDuplicates_T09` | — |
| T10 | PASS (JVM + emulator) | `restoreKeepsBothWhenNameIsTaken`, `restoreAsksForDestinationWhenParentIsGoneAndRefusesOtherSource`; device `t10_restoreToChosenFolderKeepsBoth` | UI flow (pick folder in Trash) NOT RUN. |
| T11 | PASS (JVM, partial) | `revokedSourceCannotBeTrashed`, `classifySeparatesUnrecoverableItems` | Real read-only provider NOT RUN. MediaStore trash dialog not used by design (see DECISIONS). |
| T12 | PASS (JVM, logic) | `classifySeparatesUnrecoverableItems` | Two-step confirmation UI NOT RUN. |
| T13 | PASS (JVM) | `t13_arabicVariantsMatchAndKeepOriginalNames`, `t13_digitsUnified`, `t13_sizeBoundaryIsStrictlyGreaterInDecimalBytes` | — |
| T14 | PASS (JVM) | `t14_yesterdayAtMidnightBoundaries`, `t14_dstTransitionDayLength`, `t14_savedFilterReevaluatedOnAnotherDay`, `zoneChangeShiftsDayBoundary` | — |
| T15 | PASS (JVM) | `t15_duplicatesConfirmedAndSavings` (3×40 MB → 80 MB savings, different middle excluded) | On-device duplicate scan UI NOT RUN. |
| T16 | PASS (JVM, partial) | `t16_misleadingExtension`, unknown size shown as unknown in engine | Long/mixed-direction names on screen NOT RUN. |
| T17 | PASS (JVM, arithmetic) | `t17_overflowSafeSums`; copy loop uses `Long` | Real file > 4 GiB NOT RUN. |
| T18 | PASS (JVM, guard) | `t18_zipGuard` | End-to-end extraction on device NOT RUN. |
| T19 | PASS (JVM, planner) | `t19_renameCyclesCaseAndDuplicates` | Failure midway with rollback on device NOT RUN. |
| T20 | PARTIAL PASS | Emulator (API 34): `PaneTest` checks two panes appear only on a ≥840dp window with the option on, each pane keeps its own folder and Back history, the quick switch goes to the last folder, and both panes survive activity recreation (rotation). Screenshots of the quick switch and of two panes in English and Arabic. | 200% font, TalkBack, external keyboard and a real tablet NOT RUN. |
| T21 | NOT RUN | — | Needs a device session. |
| T22 | NOT RUN | Database is at schema version 1; no earlier release exists. | Needs two signed builds with the same key. |
| T23 | PASS (CI) | Merged-manifest check on every push: no INTERNET/QUERY_ALL_PACKAGES/REQUEST_INSTALL_PACKAGES/accessibility; scoped without MANAGE_EXTERNAL_STORAGE. App writes no logs; backups excluded. | — |
| T24 | NOT RUN | No INTERNET permission, so the app cannot use the network at all. | Clearing history/index then using offline NOT RUN as a test. |

Extra device tests (emulator, PASS): `copyFromThreeFoldersMatchesBytes` (4 files from 3 folders, byte-identical, originals kept, no temp files left), `moveRemovesSourceOnlyAfterCopy`, `trashSurvivesReconcile`.

## What the owner should check first on a phone
T03 (basket), T06 (pull the SD card or fill the destination during a copy) and T10 (restore after deleting the original folder).
