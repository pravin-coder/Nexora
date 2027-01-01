# Nexora

Self-hosted Google Drive / Google Photos-style bidirectional file platform backed by a Debian 13 home server behind Tailscale Funnel (`https://homeserver.tail9f57bb.ts.net` -> `127.0.0.1:8080`).

## Monorepo Layout

```text
Project_Nexora/
├── backend/                  # Java 21, Spring Boot 3.4, Security, JDBC, SQLite (WAL), Flyway, Actuator
├── web/                      # React 19, TypeScript, Vite, TanStack Query, Tailwind CSS v4 + Nginx reverse proxy
├── desktop-tauri/            # Tauri v2 (Rust) desktop shell (.deb, NSIS .exe, .msi)
├── mobile-capacitor/         # Capacitor 7 Android wrapper (.apk)
├── openapi/nexora-api.yaml   # OpenAPI 3.1 contract
├── k6/load-test.js           # k6 concurrency/backpressure load test
├── docs/CAPACITY_AND_MIGRATION.md
├── .github/workflows/release-installers.yml
├── .env.example
└── docker-compose.yml        # Nginx (127.0.0.1:8080) -> internal Spring Boot backend:8080
```

## Quick Start (Debian 13 Home Server)

1. Copy and edit environment variables (generate strong values for **both** `JWT_SECRET` and `ADMIN_PASSWORD` before first boot):
   ```bash
   cp .env.example .env
   openssl rand -base64 64   # paste into JWT_SECRET
   openssl rand -base64 24   # paste into ADMIN_PASSWORD
   ```
   Verify your Docker Compose bridge subnet on Debian 13 and update `NEXORA_TRUSTED_PROXIES` in `.env` if it falls outside `172.16.0.0/12`:
   ```bash
   docker network inspect project_nexora_default --format '{{range .IPAM.Config}}{{.Subnet}}{{end}}'
   ```
2. Build and start the stack (`nexora-web` serves the React SPA on `127.0.0.1:8080` and proxies `/api` and `/actuator` to internal `nexora-backend:8080`):
   ```bash
   docker compose up -d --build
   curl -fsS http://127.0.0.1:8080/actuator/health
   curl -fsSI http://127.0.0.1:8080/
   ```
3. Expose via Tailscale Funnel:
   ```bash
   tailscale funnel --bg 8080
   ```

Now opening `https://homeserver.tail9f57bb.ts.net/` serves the built React web app directly, while `/api/*` and `/actuator/*` proxy to the internal Spring Boot service with `X-Forwarded-Proto`, `X-Forwarded-For`, streaming uploads (`client_max_body_size 10250m`, `proxy_request_buffering off`), and HTTP Range (`206`) downloads preserved. Set a strong `JWT_SECRET` in `.env` before starting the production stack.

## Local Development

**Web UI** (proxies `/api` to `http://127.0.0.1:8080`):
```bash
npm --prefix web install
npm --prefix web run dev
```

**Backend tests** (requires Java 21 + Maven):
```bash
mvn -f backend/pom.xml test
```

## Exact Build Commands for Installers

### 1. Linux Mint / Debian (`.deb`)
```bash
sudo apt-get update && sudo apt-get install -y \
  libwebkit2gtk-4.1-dev libappindicator3-dev librsvg2-dev patchelf build-essential libssl-dev libgtk-3-dev
export VITE_API_BASE_URL=https://homeserver.tail9f57bb.ts.net
npm --prefix web run build
npm --prefix desktop-tauri install
cd desktop-tauri && npx tauri build --bundles deb
# Output: desktop-tauri/src-tauri/target/release/bundle/deb/*.deb
```

### 2. Windows Installer (NSIS `.exe` / `.msi`)
Recommended: push a tag (`git tag v1.0.0 && git push --tags`) or trigger **Release Installers** in GitHub Actions (`windows-latest`).

Local Windows PowerShell build:
```powershell
# Prerequisites: Node.js 22+, Rust (rustup), Visual Studio C++ Build Tools, WebView2
$env:VITE_API_BASE_URL="https://homeserver.tail9f57bb.ts.net"
npm --prefix web install
npm --prefix web run build
npm --prefix desktop-tauri install
cd desktop-tauri
npx tauri build --bundles nsis,msi
# Output:
#   desktop-tauri\src-tauri\target\release\bundle\nsis\*.exe
#   desktop-tauri\src-tauri\target\release\bundle\msi\*.msi
```

### 3. Android APK (`.apk` via Capacitor v1)
```bash
# Prerequisites: Node.js 22+, JDK 21, Android SDK
VITE_API_BASE_URL=https://homeserver.tail9f57bb.ts.net npm --prefix web run build
npm --prefix mobile-capacitor install
cd mobile-capacitor
npx cap add android   # first time only
npx cap sync android
cd android && ./gradlew assembleDebug
# Output: mobile-capacitor/android/app/build/outputs/apk/debug/app-debug.apk
```

> **CORS for Capacitor / Desktop shells**: `mobile-capacitor/capacitor.config.ts` uses `androidScheme: 'https'`, so Android WebView sends `Origin: https://localhost`. Ensure `CORS_ALLOWED_ORIGINS` in `.env` includes `https://localhost` (as well as `capacitor://localhost` for iOS/legacy Capacitor and `http://tauri.localhost`, `https://tauri.localhost` for Tauri). The defaults in `application.yml` and `.env.example` already include these origins.

See [docs/CAPACITY_AND_MIGRATION.md](docs/CAPACITY_AND_MIGRATION.md) for concurrency sizing, k6 load testing, and the native Kotlin migration path.

## Account Security & Recovery

- **Change password** (authenticated): `POST /api/v1/auth/change-password` with `{ "currentPassword", "newPassword" }`. Revokes all prior refresh tokens and returns fresh tokens for the current device.
- **Log out all devices** (authenticated): `POST /api/v1/auth/logout-all`. Revokes all refresh tokens for the current user and clears auth cookies.
- **Admin password reset** (`ROLE_ADMIN` recovery path): `POST /api/v1/admin/users/{id}/reset-password` with `{ "newPassword" }`. Resets the target account password, revokes all of their active sessions, and writes an `ADMIN_RESET_PASSWORD` audit log entry.
- **Production `JWT_SECRET` check**: When running with `prod` (or any non-`dev`/`test` profile), startup fails fast if `JWT_SECRET` is blank, shorter than 32 characters, or contains placeholder markers (`CHANGE_ME`, `dev-only-insecure`, `placeholder`, `your-secret`).
