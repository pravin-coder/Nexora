# External HDD / Pendrive Sync & Native Installers

This guide covers configuring physical external drive backups on `homeserver` (Linux Mint / Debian 13) and verifying production installers for Android (`.apk`), Linux (`.deb`), and Windows (`.exe` / `.msi`).

## 1. Mount External HDD / Pendrive by UUID

Always mount external backup drives by **UUID** so device letters (`/dev/sdb1`, `/dev/sdc1`) never drift after reboots.

```bash
# 1. Identify UUID and filesystem
lsblk -o NAME,LABEL,UUID,FSTYPE,SIZE,MOUNTPOINT

# 2. Create a stable mount point
sudo mkdir -p /media/nexora-backup

# 3. Add to /etc/fstab (replace YOUR-UUID and fstype)
# UUID=YOUR-UUID  /media/nexora-backup  ext4  defaults,nofail,noatime  0  2

# 4. Mount and verify
sudo mount -a
findmnt /media/nexora-backup
```

## 2. Host-Side Sync Script & Shared JSON Bridge

`nexora-backend` **never** runs privileged or mounts host block devices directly. Instead, it communicates with the host via the shared `nexora_backup_sync` volume (`/data/backup-sync`):

- `disks.json` — written by the host script (`lsblk -J` discovery)
- `config.json` — written by Admin UI (`enabled`, `targetMount`, `schedule`)
- `request.json` — written by Admin UI (`dry_run` / `sync_now`)
- `status.json` — written by the host script (`Connected`, `Disconnected`, `Syncing`, `Error`, `lastSyncAt`, `lastSyncBytes`)

Run manually:
```bash
chmod +x scripts/sync-external-backup.sh

# Discover connected USB/external disks
./scripts/sync-external-backup.sh --discover

# Test without writing anything
./scripts/sync-external-backup.sh --source ./backups --target /media/nexora-backup --dry-run

# Perform checksum-verified mirror
./scripts/sync-external-backup.sh --source ./backups --target /media/nexora-backup
```

### Symlink Safety & Least-Privilege Timer
- `scripts/sync-external-backup.sh` canonicalizes both the mount path and `<mount>/nexora-backups`, refuses symlinks at any component along the path, and aborts if the resolved destination escapes the verified mount point before running `rsync --delete`.
- `schedule: "manual"` is strictly a no-op during periodic timer runs; `hourly` (3600s) and `daily` (86400s) check `status.json`'s `lastSyncAt` before executing.
- Prefer running the systemd service as a dedicated non-root user with write access only to the backup mount and bridge volume (avoid running as unrestricted `root` when possible).

### Enable Automatic Host Timer (systemd)

Create `/etc/systemd/system/nexora-external-sync.service`:
```ini
[Unit]
Description=Nexora External HDD Backup Sync Bridge
After=docker.service local-fs.target

[Service]
Type=oneshot
ExecStart=/bin/bash /home/pravin_jr/Desktop/Project_Nexora/scripts/sync-external-backup.sh \
  --bridge \
  --bridge-dir /var/lib/docker/volumes/project_nexora_nexora_backup_sync/_data \
  --source /home/pravin_jr/Desktop/Project_Nexora/backups
```

Create `/etc/systemd/system/nexora-external-sync.timer`:
```ini
[Unit]
Description=Run Nexora External Backup Bridge every 15 minutes

[Timer]
OnBootSec=2min
OnUnitActiveSec=15min

[Install]
WantedBy=timers.target
```

Enable:
```bash
sudo systemctl daemon-reload
sudo systemctl enable --now nexora-external-sync.timer
```

## 3. Verifying Native Installers (`.apk`, `.deb`, `.exe` / `.msi`)

All production builds in `.github/workflows/release-installers.yml`:
- Use strict `npm ci` (ensure `desktop-tauri/package-lock.json` and `mobile-capacitor/package-lock.json` are committed).
- Bake `VITE_API_BASE_URL=https://homeserver.tail9f57bb.ts.net` (or override via `workflow_dispatch` input `api_base_url` / repo var `NEXORA_API_BASE_URL`).
- **Fail the build** if `localhost` or `127.0.0.1` is detected or if the target API URL is missing from `web/dist/assets/`.
- Align Tauri CSP (`desktop-tauri/src-tauri/tauri.conf.json`) and Capacitor `allowNavigation` (`mobile-capacitor/capacitor.config.ts`) to the target host.

### Manual Verification Checklist
1. **Web**: `npm --prefix web run typecheck && npm --prefix web run build`
2. **Backend tests**: `mvn -f backend/pom.xml test`
3. **Sync script tests**: `bash scripts/test-sync-external-backup.sh`
4. **Android APK**: install `app-debug.apk`, verify login over HTTPS to `homeserver.tail9f57bb.ts.net`, batch upload, Photos/Videos/Audio tabs, Folder Tree drawer, and light/dark toggle.
5. **Linux `.deb` / Windows `.exe`**: install, sign in, verify Downloads, Settings ZIP export, and resume/pause/cancel in the upload queue.
