# Nexora Full Security and Bug Review

Review date: 2027-01-01

## Findings

| # | Severity | File | Lines | Vulnerability | Confidence |
|---|----------|------|-------|---------------|------------|
| 1 | 🟡 MEDIUM | [AuthService.java](backend/src/main/java/com/nexora/service/AuthService.java#L185), [AdminController.java](backend/src/main/java/com/nexora/controller/AdminController.java#L143) | `AuthService.java:185-208, 223-249`; `AdminController.java:143-164, 175-186` | A self-service password change can race an administrator disabling the account or resetting its password. The self-service flow verifies an earlier password/account state, then updates credentials and issues tokens without a conditional check that the account is still enabled and unchanged. It can overwrite an admin reset or leave a refresh token issued after disable/revocation. | 8/10 |
| 2 | 🟡 MEDIUM | [api.ts](web/src/lib/api.ts#L117) | 117-178, 368-369 | Resumable upload identity for large files is based on up to sixteen sampled 64-KiB windows, not the entire content. Two same-sized files with matching metadata and sampled windows can reuse a session; already-uploaded chunks from the first file may be combined with chunks from the second. | 8/10 |

### Recommended remediation

- Make self-service password changes transactional with account disable/reset. Use a conditional update against the expected password hash, token version, and enabled state; issue replacement tokens only if the update succeeds. Add deterministic concurrent tests for password change versus admin disable and reset.
- For resumable uploads, bind session reuse to a complete content digest or verify each reused chunk against the selected file before skipping it. Keep the tradeoff for hashing large files explicit.

## Changes that appear to address prior findings

- Refresh-token rotation and account disable now use transactional revocation and conditional token insertion; the prior refresh/disable race appears addressed.
- The upload cleanup variable is initialized, avoiding the previously suspected Java definite-assignment build issue.
- WebP is no longer advertised as thumbnail-supported without an ImageIO reader.
- The Linux build instructions export `VITE_API_BASE_URL` for the Tauri rebuild.
- The Capacitor web build script no longer uses POSIX-only environment assignment.
- The web sidebar now has a mobile menu instead of permanently consuming narrow-screen width.
- Missing photo URLs now display an unavailable/error state rather than remaining in a loading shimmer.

These are source-level observations, not verified runtime results.

## Review scope

Static review covered backend authentication, account administration, file and upload flows, web UI, Tauri Linux/Windows packaging, Capacitor Android configuration, and repository scripts/configuration. No iOS or macOS targets are present in this repository.

## Validation limits

Parsed 135 JSON files and `backend/pom.xml`; `bash -n` passed for backup/restore scripts; `git diff --check` passed. Java/javac, Maven, Node.js/npm, Cargo/Rust, and Docker are unavailable, so backend tests/builds, frontend typecheck/build, native installer builds, and device/runtime testing could not be run. The added concurrency test was not executed. This review cannot guarantee the software is bug-free.