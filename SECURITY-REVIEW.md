# Nexora Security and Cross-Platform Review

Review date: 2027-01-01

## Security review

No current exploitable vulnerability was reported by the static security-review pass. The earlier concern about refresh tokens surviving an administrative account disable appears fixed in [AdminController.java](backend/src/main/java/com/nexora/controller/AdminController.java#L157), and a disable/re-enable regression test is present in [TokenVersionRevocationTest.java](backend/src/test/java/com/nexora/TokenVersionRevocationTest.java#L209). That test could not be executed in this environment.

## Functional and packaging findings

| # | Severity | File | Lines | Issue and user impact | Confidence |
|---|----------|------|-------|----------------------|------------|
| 1 | 🟠 HIGH | [tauri.conf.json](desktop-tauri/src-tauri/tauri.conf.json#L9), [release-installers.yml](.github/workflows/release-installers.yml#L60), [api.ts](web/src/lib/api.ts#L175) | `tauri.conf.json:9`; workflow `60-71`, `90-101` | The Linux and Windows installer jobs build the web bundle with `VITE_API_BASE_URL` in one workflow step, then Tauri's `beforeBuildCommand` runs another Vite build without that step-scoped variable. The packaged frontend therefore uses an empty API base and sends API requests to the Tauri app origin instead of the Nexora server. | 9/10 |
| 2 | 🟠 HIGH | [tauri.conf.json](desktop-tauri/src-tauri/tauri.conf.json#L31) | 31 | The configured `icons/icon.png` exists in this worktree but is untracked. A clean CI checkout will not contain it, so Tauri packaging is expected to fail unless the icon is committed or generated during the workflow. | 9/10 |
| 3 | 🟡 MEDIUM | [PhotosView.tsx](web/src/components/PhotosView.tsx#L235), [FileController.java](backend/src/main/java/com/nexora/controller/FileController.java#L120) | `PhotosView.tsx:235-260`; `FileController.java:120` | Photos signs all loaded image URLs in one batch, while the backend rejects batches over 120 entries. After loading more than 120 images, the signing query fails and image previews show errors. | 10/10 |
| 4 | 🟡 MEDIUM | [api.ts](web/src/lib/api.ts#L117) | 117-137, 368-369 | For large files, resumable-upload identity uses sampled windows rather than the full content. Two large files with matching sampled bytes and metadata can reuse a session and combine old and new chunks, corrupting the uploaded file. | 8/10 |
| 5 | ⚪ LOW | [App.tsx](web/src/App.tsx#L59) | 59 | The mobile UI retains a fixed 240-pixel sidebar, leaving little room for Drive and Photos on typical phone screens. | 9/10 |
| 6 | ⚪ LOW | [package.json](mobile-capacitor/package.json#L6) | 6 | The `build:web` script uses POSIX inline environment-variable syntax and fails under the usual Windows npm shell. | 10/10 |
| 7 | ⚪ LOW | [restore.sh](scripts/restore.sh#L31) | 31, 91 | If a restore command fails after the services are stopped, `set -e` exits before the final `docker compose up`, leaving the stack stopped until an operator restarts it. | 9/10 |

## Review scope

Static source/configuration review covered the backend, web frontend, Tauri Linux and Windows packaging, Capacitor Android configuration, Docker Compose, and backup/restore scripts. This repository does not include iOS or macOS build targets.

## Validation limits

JSON and Maven XML parsing, shell syntax checks, and `git diff --check` passed. Java, Maven, Node.js, npm, Docker, Cargo, and Gradle were unavailable, so backend tests, frontend builds, installer builds, and device/runtime tests were not run. These results do not prove the application is bug-free.
