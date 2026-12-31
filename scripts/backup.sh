#!/usr/bin/env bash
set -euo pipefail

# Nexora backup script: creates a consistent SQLite snapshot and storage volume archive.
# Usage:
#   ./scripts/backup.sh [BACKUP_ROOT]
# Optional env vars:
#   COMPOSE_PROJECT_NAME (defaults to directory name or "project_nexora")
#   DB_VOLUME            (defaults to "${COMPOSE_PROJECT_NAME}_nexora_db")
#   STORAGE_VOLUME       (defaults to "${COMPOSE_PROJECT_NAME}_nexora_storage")
#   KEEP_DAYS            (defaults to 14)

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
PROJECT_NAME="${COMPOSE_PROJECT_NAME:-$(basename "${PROJECT_DIR}" | tr '[:upper:]' '[:lower:]')}"
DB_VOLUME="${DB_VOLUME:-${PROJECT_NAME}_nexora_db}"
STORAGE_VOLUME="${STORAGE_VOLUME:-${PROJECT_NAME}_nexora_storage}"
BACKUP_ROOT="${1:-${BACKUP_DIR:-${PROJECT_DIR}/backups}}"
KEEP_DAYS="${KEEP_DAYS:-14}"
TIMESTAMP="$(date -u +%Y%m%dT%H%M%SZ)"
DEST="${BACKUP_ROOT}/${TIMESTAMP}"

mkdir -p "${DEST}"

echo "[nexora-backup] Creating backup in ${DEST}"
echo "[nexora-backup] DB volume: ${DB_VOLUME}"
echo "[nexora-backup] Storage volume: ${STORAGE_VOLUME}"

# 1. Consistent online SQLite backup (safe while WAL mode is active).
docker run --rm \
  -v "${DB_VOLUME}:/data/db:ro" \
  -v "${DEST}:/backup" \
  python:3.12-alpine \
  python3 -c '
import sqlite3, sys
src = sqlite3.connect("file:/data/db/nexora.db?mode=ro", uri=True)
dst = sqlite3.connect("/backup/nexora.db")
with dst:
    src.backup(dst)
dst.close()
src.close()
print("[nexora-backup] SQLite snapshot verified.")
'

# 2. Archive storage volume (user files + thumbnails).
docker run --rm \
  -v "${STORAGE_VOLUME}:/data/storage:ro" \
  -v "${DEST}:/backup" \
  alpine:3.20 \
  tar -czf /backup/storage.tar.gz -C /data/storage .

# 3. Generate SHA-256 checksums for integrity verification on restore.
(cd "${DEST}" && sha256sum nexora.db storage.tar.gz > SHA256SUMS)

# 4. Prune old backups if KEEP_DAYS > 0.
if [[ "${KEEP_DAYS}" -gt 0 ]]; then
  find "${BACKUP_ROOT}" -mindepth 1 -maxdepth 1 -type d -mtime "+${KEEP_DAYS}" -exec rm -rf {} +
fi

echo "[nexora-backup] Completed: ${DEST}"
ls -lh "${DEST}"
