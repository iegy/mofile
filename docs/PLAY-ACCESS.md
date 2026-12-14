# All-files access and Google Play

MoFile ships two flavors so the store build never depends on a broad permission:

- **scoped** (`net.iegy.mofile.scoped`) — no `MANAGE_EXTERNAL_STORAGE`. Works through SAF folder grants (`ACTION_OPEN_DOCUMENT_TREE`) with persistable permissions. This is the build intended for Google Play.
- **full** (`net.iegy.mofile`) — requests *All files access*. File managers are a permitted core use case in Play's policy, but approval is a manual review and is not guaranteed; until the owner decides to submit a declaration, this build is for direct distribution only.

Limits that apply to both: Android/data and Android/obb of other apps are not accessible; on Android 11+ the system picker does not allow choosing the storage root or the Download folder itself.

Declaration notes for the owner if the full flavor is ever submitted: core purpose is file management (browse, copy, move, organise, trash/restore across shared storage); the permission is requested only after the user picks "Manage device files" on the access screen and can be withdrawn in system settings; the scoped alternative is offered first.
