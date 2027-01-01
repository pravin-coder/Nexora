# Nexora Full-Codebase Bug and Security Scan

Review date: 2027-01-01

## Scope and verification

Read-only static review covered web/frontend, Capacitor/Android configuration, Tauri desktop and Linux/Windows release workflows, backend/API, Docker, external-backup scripts and service documentation, OpenAPI, and relevant tests. No iOS or macOS native project/release target was present. Tests were reviewed but not run; Maven was unavailable. Shell syntax checks passed.

## Findings

| # | Severity | File | Lines | Vulnerability | Confidence |
|---|----------|------|-------|---------------|------------|
| 1 | 🟠 HIGH | `backend/src/main/java/com/nexora/service/FileService.java` | 148, 203 | `uploadMultipart` references `session.parentId()` where no `session` is defined in the method. This unresolved reference prevents backend compilation. | 10/10 |
| 2 | 🟠 HIGH | `scripts/sync-external-backup.sh`; `docs/INSTALLERS_AND_BACKUP_SYNC.md` | `sync-external-backup.sh`: 212, 222, 233; `INSTALLERS_AND_BACKUP_SYNC.md`: 48-70 | The bridge does not reject or canonicalize a symlink backup destination before running `rsync --delete`. If a mounted drive contains a crafted destination symlink and the documented root-run service is used, backup writes/deletions may be redirected outside the mount. This is conditional on the mount contents and service setup. | 8/10 |
| 3 | 🟡 MEDIUM | `scripts/sync-external-backup.sh`; `backend/src/main/java/com/nexora/service/ExternalBackupService.java` | `sync-external-backup.sh`: 283-304; `ExternalBackupService.java`: 28, 129-131 | The bridge reads `enabled` and `targetMount` but ignores the configured schedule. When enabled, the documented periodic timer syncs even when the schedule is `manual`, causing repeated mirror updates/deletions. | 10/10 |
| 4 | 🟡 MEDIUM | `backend/src/main/java/com/nexora/service/FileService.java` | 526-529 | Chunk completion validates that the parent is active and then inserts the file separately. If the same user's trash operation runs between those steps, completion can create a non-trashed file beneath a newly trashed folder. | 9/10 |

## Previously tracked topics

The current source also showed fixes for verified-email SSO linking, full-content upload identity, recursive-copy cleanup, LIKE wildcard escaping, export omission reporting, trashed-media access, and trash-search filtering. The chunk-completion parent-folder race is listed above. Permanent deletion now has a quarantine/rollback path, but the reviewed rollback test does not exercise a failed database commit, so that failure path remains unverified.

No other distinct actionable issues were confirmed in this static pass. Runtime behavior and platform builds remain unverified.