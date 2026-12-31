# Nexora Security and Reliability Review

Review date: 2027-01-01

## Scope and validation

Static workflow review covered the website, Windows/Linux desktop, Android app, backend/API, restore script, and upload lifecycle. This was not an exhaustive runtime penetration test.

`bash -n` checks for scripts, JSON parsing, Maven XML parsing, and `git diff --check` passed. Java/Maven, Node/npm, Rust/Cargo, and Docker are unavailable, so application builds, automated tests, and platform runtime tests were not run.

## Findings

| # | Severity | File | Lines | Vulnerability | Confidence |
|---|----------|------|-------|---------------|------------|
| 1 | 🟠 HIGH | `scripts/restore.sh` | 132-139, 143-147 | If restore fails before the live-volume swap, its exit trap can delete live storage while the backup location is empty. A corrupt archive or staging/permission failure could destroy existing files. | 10/10 |
| 2 | 🟡 MEDIUM | `web/src/lib/api.ts`, `backend/src/main/java/com/nexora/service/FileService.java` | `api.ts`: 421-463, 511-524; `FileService.java`: 474-476 | If chunked completion succeeds on the server but its response is lost, the client may discard the session mapping and start a new upload. Completion is not idempotent, so this can create a duplicate file. | 9/10 |
| 3 | 🟡 MEDIUM | `backend/src/main/java/com/nexora/service/UploadCleanupService.java`, `backend/src/main/java/com/nexora/repository/UploadSessionRepository.java` | `UploadCleanupService.java`: 52-68; `UploadSessionRepository.java`: 124-135 | The completion lease is not renewed during assembly. Cleanup can mark a long-running completion failed and delete its chunks once the 15-minute lease expires. | 9/10 |
| 4 | 🟡 MEDIUM | `web/src/lib/api.ts` | 117-137, 403-421 | Large-file resume identity samples only sixteen 64-KiB windows. A different file with matching metadata and sampled regions can reuse the session; old uploaded chunks are skipped and mixed file contents may be stored. | 8/10 |

## Recommended remediation

1. Make restore rollback conditional on a swap having started and on old storage being safely preserved. Stage and validate the archive before changing live volumes.
2. Make chunked completion idempotent by session ID and retain the client mapping until the server confirms completion or confirms the session is absent.
3. Use an atomic completion lease or heartbeat, and prevent cleanup from deleting chunks while assembly is active.
4. Bind resume reuse to a complete content digest or verify each already-uploaded chunk against the selected file before skipping it.

No claim is made that the application is bug-free; runtime and platform testing remain necessary.