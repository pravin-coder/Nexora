#!/usr/bin/env bash
set -euo pipefail

# Nexora restore script: verifies checksums, stops stack, restores SQLite DB and storage volume.
# Usage:
#   ./scripts/restore.sh /path/to/backups/20261231T120000Z

if [[ $# -lt 1 ]]; then
  echo "Usage: $0 <backup-directory>" >&2
  exit 1
fi

BACKUP_DIR_PATH="$(cd "$1" && pwd)"
SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
PROJECT_NAME="${COMPOSE_PROJECT_NAME:-$(basename "${PROJECT_DIR}" | tr '[:upper:]' '[:lower:]')}"
DB_VOLUME="${DB_VOLUME:-${PROJECT_NAME}_nexora_db}"
STORAGE_VOLUME="${STORAGE_VOLUME:-${PROJECT_NAME}_nexora_storage}"

if [[ ! -f "${BACKUP_DIR_PATH}/nexora.db" || ! -f "${BACKUP_DIR_PATH}/storage.tar.gz" ]]; then
  echo "[nexora-restore] Backup directory must contain nexora.db and storage.tar.gz" >&2
  exit 1
fi

if [[ -f "${BACKUP_DIR_PATH}/SHA256SUMS" ]]; then
  echo "[nexora-restore] Verifying SHA256SUMS..."
  (cd "${BACKUP_DIR_PATH}" && sha256sum -c SHA256SUMS)
fi

SERVICES_STOPPED="false"
RESTORE_COMPLETE="false"
on_exit() {
  local exit_code=$?
  if [[ "${exit_code}" -ne 0 && "${SERVICES_STOPPED}" == "true" && "${RESTORE_COMPLETE}" != "true" ]]; then
    echo "[nexora-restore] ERROR: Restore failed (exit ${exit_code}) after stopping Nexora containers." >&2
    echo "[nexora-restore] Containers remain stopped to avoid running against a partial restore." >&2
    echo "[nexora-restore] Re-run this restore script with a valid backup, then start services with:" >&2
    echo "[nexora-restore]   docker compose -f \"${PROJECT_DIR}/docker-compose.yml\" up -d" >&2
  fi
}
trap on_exit EXIT

echo "[nexora-restore] Stopping Nexora containers..."
docker compose -f "${PROJECT_DIR}/docker-compose.yml" stop nexora-web nexora-backend
SERVICES_STOPPED="true"

resolve_backend_owner() {
  if [[ -n "${NEXORA_UID:-}" && -n "${NEXORA_GID:-}" ]]; then
    echo "${NEXORA_UID}:${NEXORA_GID}"
    return
  fi
  local detected=""
  detected="$(docker compose -f "${PROJECT_DIR}/docker-compose.yml" run --rm --no-deps --entrypoint sh nexora-backend -c 'printf "%s:%s" "$(id -u)" "$(id -g)"' 2>/dev/null || true)"
  if [[ "${detected}" =~ ^[0-9]+:[0-9]+$ ]]; then
    echo "${detected}"
    return
  fi
  echo "999:999"
}

NEXORA_OWNER="$(resolve_backend_owner)"
echo "[nexora-restore] Restoring volume ownership as ${NEXORA_OWNER}..."

echo "[nexora-restore] Restoring SQLite database into ${DB_VOLUME}..."
docker run --rm \
  -e "NEXORA_OWNER=${NEXORA_OWNER}" \
  -v "${DB_VOLUME}:/data/db" \
  -v "${BACKUP_DIR_PATH}:/backup:ro" \
  alpine:3.20 \
  sh -c '
    set -e
    rm -f /data/db/nexora.db /data/db/nexora.db-wal /data/db/nexora.db-shm
    cp /backup/nexora.db /data/db/nexora.db
    for suffix in -wal -shm; do
      if [ -f "/backup/nexora.db${suffix}" ]; then
        cp "/backup/nexora.db${suffix}" "/data/db/nexora.db${suffix}"
      fi
    done
    chown -R "${NEXORA_OWNER}" /data/db
    chmod 750 /data/db
    chmod 640 /data/db/nexora.db
    for suffix in -wal -shm; do
      if [ -f "/data/db/nexora.db${suffix}" ]; then
        chmod 640 "/data/db/nexora.db${suffix}"
      fi
    done
  '

echo "[nexora-restore] Restoring storage files into ${STORAGE_VOLUME}..."
docker run --rm \
  -e "NEXORA_OWNER=${NEXORA_OWNER}" \
  -v "${STORAGE_VOLUME}:/data/storage" \
  -v "${BACKUP_DIR_PATH}:/backup:ro" \
  alpine:3.20 \
  sh -c '
    set -e
    find /data/storage -mindepth 1 -delete
    tar -xzf /backup/storage.tar.gz -C /data/storage
    chown -R "${NEXORA_OWNER}" /data/storage
    find /data/storage -type d -exec chmod 750 {} +
    find /data/storage -type f -exec chmod 640 {} +
  '

echo "[nexora-restore] Starting Nexora containers..."
docker compose -f "${PROJECT_DIR}/docker-compose.yml" up -d
RESTORE_COMPLETE="true"

echo "[nexora-restore] Done. Check health with: curl -fsS http://127.0.0.1:8080/actuator/health"
