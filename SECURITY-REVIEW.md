# Nexora Security Review

Review date: 2027-01-01

## Scope and verification

Read-only review of the current backend, web/mobile-facing application, authentication/SSO, uploads, file operations, deployment configuration, and external-backup protections. Findings are conditional where noted. The frontend typecheck and production build passed in the current workspace; backend integration tests were not run because Java and Maven were unavailable.

## Findings

| # | Severity | File | Lines | Vulnerability | Confidence |
|---|----------|------|-------|---------------|------------|
| 1 | 🟠 HIGH | [application.yml](backend/src/main/resources/application.yml#L69) | 69 | If `JWT_SECRET` is not overridden, the public development fallback allows an attacker to mint valid HS256 tokens and impersonate users. Remove the fallback, require a strong deployment secret at startup, and rotate the secret to invalidate existing sessions. | 9/10 |
| 2 | 🟡 MEDIUM | [SsoService.java](backend/src/main/java/com/nexora/service/SsoService.java#L246) | 246–307 | SSO checks `email_verified` when linking an existing account but does not require a verified email before auto-provisioning a new user. Require a verified email before either action, or disable auto-provisioning for unverified identities. | 9/10 |

## Functional configuration mismatch

The requested 10 GB per-file upload limit was not present in the reviewed configuration: the backend default was 500 MiB (524,288,000 bytes), enforced in both multipart and chunked upload paths.

References: [application.yml](backend/src/main/resources/application.yml#L33), [FileService.java](backend/src/main/java/com/nexora/service/FileService.java#L172).

## Remediation status

- JWT fallback removed from application and Java defaults; Docker Compose now requires `JWT_SECRET`, and startup validation rejects missing, weak, or placeholder values outside the explicit `test` profile.
- SSO now rejects unverified email claims before both account linking and auto-provisioning. Focused tests cover both paths.
- Upload defaults now support 10 GiB (10,737,418,240 bytes) with a 10 GiB + 10 MiB multipart envelope. Chunk-count validation, temporary/staging disk checks, and Nginx limits/timeouts were aligned.
- Drive and folder-tree views now use server-side paging; upload duplicate checks use bounded exact-name lookups instead of downloading every sibling item.
- Frontend typecheck and production build pass. Backend tests could not be run because Java and Maven are unavailable in this environment.

## Protection status

- SSO `email_verified` is required for both existing-account linking and new-account provisioning.
- Backup symlink and path protections remain present in [sync-external-backup.sh](scripts/sync-external-backup.sh#L193) and [sync-external-backup.sh](scripts/sync-external-backup.sh#L241).
- Backup schedule validation remains present in [ExternalBackupService.java](backend/src/main/java/com/nexora/service/ExternalBackupService.java#L125) and [sync-external-backup.sh](scripts/sync-external-backup.sh#L358).

Runtime behavior and backend integration tests were not verified in this environment.