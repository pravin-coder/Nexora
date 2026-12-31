# Nexora Capacity Notes & Native Kotlin Migration Path

## 1. Concurrency & Home-Server Capacity Planning (Debian 13 + Tailscale Funnel)

Because Tailscale Funnel relays traffic through DERP/Funnel edge nodes and a home server typically has limited CPU, RAM, and disk IOPS, Nexora applies **explicit backpressure** instead of crashing under load:

| Resource | Default Setting | Why |
|---|---|---|
| Concurrent Uploads | `MAX_CONCURRENT_UPLOADS=4` | Prevents disk thrashing and saturating home uplink bandwidth. |
| Upload Wait Queue | `UPLOAD_QUEUE_CAPACITY=16`, `3000ms` timeout | Excess uploads fail fast with `503 Service Unavailable` + `Retry-After: 5`. |
| Thumbnail Workers | `MAX_THUMBNAIL_WORKERS=2`, queue `128` | Keeps Java ImageIO CPU spikes bounded so API reads stay responsive. |
| Rate Limiting | `RATE_LIMIT_RPM=120`, auth `20`, upload `30` | Protects BCrypt CPU and disk I/O with `429 Too Many Requests` + `Retry-After`. |
| SQLite Pool | Hikari `max-pool-size=4`, `WAL` mode, `busy_timeout=5000` | SQLite allows many concurrent readers and serialized writers without lock storms. |
| JVM Memory | `-XX:MaxRAMPercentage=70.0` in `2g` container | Leaves headroom for page cache and OS while preventing OOM kills. |

### Rough Capacity Expectations (4 vCPU / 8 GiB RAM / SATA SSD)
- **Light usage (1–5 active users)**: Instant browsing, 4 simultaneous 500 MiB uploads, smooth 1080p HTTP Range video streaming.
- **Moderate usage (10–25 active users)**: Comfortable metadata/timeline browsing; uploads queue cleanly and return `503` with `Retry-After` during bursts.
- **When to switch to PostgreSQL**: When concurrent writers exceed ~15–20 simultaneous active uploaders or metadata grows beyond tens of millions of rows. Keep the exact same JDBC queries and swap `spring.datasource.url` + Flyway driver.

### Running the k6 Load Test
```bash
k6 run -e BASE_URL=http://127.0.0.1:8080 k6/load-test.js
```

## 2. Backup & Restore (SQLite + Storage Volume)

Because SQLite runs in `WAL` mode, **never copy `nexora.db` directly with `cp` while the backend is running**. Use the included scripts:

- **Backup** ([scripts/backup.sh](../scripts/backup.sh)):
  - Uses Python's `sqlite3.Connection.backup()` online snapshot API (safe during live reads/writes in WAL mode).
  - Archives the `nexora_storage` Docker volume into `storage.tar.gz`.
  - Writes `SHA256SUMS` and prunes backups older than `KEEP_DAYS` (default `14`).
  ```bash
  chmod +x scripts/backup.sh scripts/restore.sh
  ./scripts/backup.sh /mnt/backups/nexora
  ```
  Daily cron example (03:15 UTC):
  ```cron
  15 3 * * * cd /opt/nexora && ./scripts/backup.sh /mnt/backups/nexora >> /var/log/nexora-backup.log 2>&1
  ```

- **Restore** ([scripts/restore.sh](../scripts/restore.sh)):
  - Verifies `SHA256SUMS` before touching any data.
  - Stops `nexora-web` and `nexora-backend`, removes stale `-wal`/`-shm` sidecar files, restores `nexora.db` and `storage.tar.gz`, and restarts the stack.
  ```bash
  ./scripts/restore.sh /mnt/backups/nexora/20261231T031500Z
  ```

## 3. Mobile Client Strategy: Capacitor v1 → Native Kotlin Path

**Default v1 (`mobile-capacitor/`)**: Wraps the shared React 19 UI in a native Android WebView via Capacitor 7 for instant feature parity across Web, Desktop (Tauri), and Android.

**Future Native Kotlin Migration Path** (when background photo auto-backup or deep OS integration is needed):
1. **Networking**: Retrofit + OkHttp with a token-refresh `Authenticator` calling `POST /api/v1/auth/refresh`.
2. **Auth storage**: `EncryptedSharedPreferences` / Android Keystore for JWT access and refresh tokens.
3. **Background photo sync**: Android `WorkManager` (`PeriodicWorkRequest` with `NetworkType.UNMETERED` option) uploading camera roll deltas via `/api/v1/uploads/init` → `PUT /chunks/{index}` → `POST /complete`.
4. **UI**: Jetpack Compose + Paging 3 (`GET /api/v1/photos`) + Coil image loader (with `Authorization: Bearer` header interceptor) + ExoPlayer/Media3 for HTTP Range (`206`) video streaming.
5. **Zero backend changes required**: The REST API and OpenAPI spec already serve bearer JWTs, chunked uploads, thumbnails, and Range streaming.
