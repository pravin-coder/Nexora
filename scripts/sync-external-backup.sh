#!/usr/bin/env bash
set -euo pipefail

# Nexora External HDD / Pendrive Backup Sync Script (Host-side)
# Safely mirrors verified backups to a physically mounted external drive on homeserver (Linux Mint).
#
# Exit codes:
#   0  Success
#   1  General / usage / missing dependency error
#   2  Target mount point is not mounted or invalid
#   3  Another sync is already running (lockfile held)
#   4  Source backup directory missing
#   5  Sync (rsync) failed
#
# Usage:
#   ./scripts/sync-external-backup.sh --discover [--output /path/to/disks.json]
#   ./scripts/sync-external-backup.sh --target /media/user/NEXORA_BACKUP [--source ./backups] [--dry-run]
#   ./scripts/sync-external-backup.sh --bridge-dir /path/to/backup-sync [--source ./backups]

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
PROJECT_DIR="$(cd "${SCRIPT_DIR}/.." && pwd)"
SOURCE_DIR="${BACKUP_DIR:-${PROJECT_DIR}/backups}"
TARGET_MOUNT=""
BRIDGE_DIR="${BACKUP_SYNC_DIR:-${PROJECT_DIR}/data/backup-sync}"
LOCK_FILE="${SYNC_LOCK_FILE:-/tmp/nexora-external-sync.lock}"
DRY_RUN="false"
MODE="sync"
DISCOVER_OUTPUT=""

while [[ $# -gt 0 ]]; do
  case "$1" in
    --discover)
      MODE="discover"
      shift
      ;;
    --output)
      DISCOVER_OUTPUT="${2:-}"
      shift 2
      ;;
    --source)
      SOURCE_DIR="${2:-}"
      shift 2
      ;;
    --target)
      TARGET_MOUNT="${2:-}"
      shift 2
      ;;
    --bridge-dir)
      BRIDGE_DIR="${2:-}"
      shift 2
      ;;
    --bridge)
      MODE="bridge"
      shift
      ;;
    --lock-file)
      LOCK_FILE="${2:-}"
      shift 2
      ;;
    --dry-run)
      DRY_RUN="true"
      shift
      ;;
    -h|--help)
      sed -n '3,19p' "$0"
      exit 0
      ;;
    *)
      echo "[nexora-sync] Unknown option: $1" >&2
      exit 1
      ;;
  esac
done

write_status() {
  local state="$1"
  local msg="$2"
  local target="${3:-}"
  local last_bytes="${4:-0}"
  local last_sync="${5:-}"
  local status_file="${BRIDGE_DIR}/status.json"
  mkdir -p "${BRIDGE_DIR}"
  python3 - "$status_file" "$state" "$msg" "$target" "$last_bytes" "$last_sync" <<'PY'
import json, sys, datetime
path, state, msg, target, last_bytes, last_sync = sys.argv[1:7]
data = {
    "state": state,
    "message": msg,
    "targetMount": target,
    "lastSyncBytes": int(last_bytes) if last_bytes.isdigit() else 0,
    "lastSyncAt": last_sync or None,
    "updatedAt": datetime.datetime.now(datetime.timezone.utc).isoformat()
}
tmp = path + ".tmp"
with open(tmp, "w", encoding="utf-8") as f:
    json.dump(data, f, indent=2)
import os
os.replace(tmp, path)
PY
}

discover_disks() {
  if ! command -v lsblk >/dev/null 2>&1; then
    echo "[]"
    return 0
  fi
  python3 - <<'PY'
import json, os, shutil, subprocess

res = subprocess.run(
    ["lsblk", "-J", "-o", "NAME,LABEL,UUID,FSTYPE,SIZE,MOUNTPOINT,TRAN,RM,TYPE"],
    capture_output=True, text=True, check=False
)
if res.returncode != 0:
    print("[]")
    raise SystemExit(0)

tree = json.loads(res.stdout or "{}")
out = []

def walk(node, parent_tran=None, parent_rm=False):
    tran = node.get("tran") or parent_tran
    rm = bool(node.get("rm")) or parent_rm
    mp = node.get("mountpoint")
    ntype = node.get("type")
    if mp and ntype in ("part", "disk") and mp not in ("/", "/boot", "/boot/efi", "/home", "[SWAP]"):
        # Include removable/USB drives and anything mounted under /media or /mnt
        if rm or tran == "usb" or mp.startswith("/media/") or mp.startswith("/mnt/"):
            free_bytes = 0
            total_bytes = 0
            try:
                usage = shutil.disk_usage(mp)
                free_bytes = usage.free
                total_bytes = usage.total
            except OSError:
                pass
            out.append({
                "name": node.get("name") or "",
                "label": node.get("label") or os.path.basename(mp),
                "uuid": node.get("uuid") or "",
                "filesystem": node.get("fstype") or "",
                "mountPath": mp,
                "size": node.get("size") or "",
                "totalBytes": total_bytes,
                "freeBytes": free_bytes,
                "transport": tran or "",
                "removable": rm,
            })
    for child in node.get("children") or []:
        walk(child, tran, rm)

for dev in tree.get("blockdevices") or []:
    walk(dev)

print(json.dumps(out, indent=2))
PY
}

verify_mount_point() {
  local mp="$1"
  if [[ -z "${mp}" || ! -d "${mp}" ]]; then
    echo "[nexora-sync] ERROR: Target path '${mp}' does not exist or is not a directory." >&2
    return 2
  fi
  if command -v findmnt >/dev/null 2>&1; then
    if ! findmnt -T "${mp}" >/dev/null 2>&1; then
      echo "[nexora-sync] ERROR: '${mp}' is not an active mount point." >&2
      return 2
    fi
    local resolved
    resolved="$(findmnt -n -o TARGET --target "${mp}" 2>/dev/null || true)"
    if [[ "${resolved}" == "/" || "${resolved}" == "/boot" || "${resolved}" == "/boot/efi" ]]; then
      echo "[nexora-sync] ERROR: Refusing to sync to system mount '${resolved}'." >&2
      return 2
    fi
  fi
  if command -v mountpoint >/dev/null 2>&1; then
    if ! mountpoint -q "${mp}"; then
      echo "[nexora-sync] ERROR: '${mp}' is not a mounted filesystem (refusing to write to root disk)." >&2
      return 2
    fi
  else
    echo "[nexora-sync] ERROR: Neither mountpoint nor findmnt is available to verify '${mp}'." >&2
    return 2
  fi
  return 0
}

verify_safe_destination() {
  local mp="$1"
  local dest="$2"
  if [[ -L "${mp}" ]]; then
    echo "[nexora-sync] ERROR: Target mount '${mp}' must not be a symlink." >&2
    return 2
  fi
  if [[ -L "${dest}" ]]; then
    echo "[nexora-sync] ERROR: Backup destination '${dest}' must not be a symlink." >&2
    return 2
  fi
  local real_mp real_dest
  if command -v realpath >/dev/null 2>&1; then
    real_mp="$(realpath -e "${mp}")" || return 2
    real_dest="$(realpath -m "${dest}")" || return 2
  elif command -v readlink >/dev/null 2>&1; then
    real_mp="$(readlink -f "${mp}")" || return 2
    real_dest="$(readlink -f "${dest}")" || return 2
  else
    echo "[nexora-sync] ERROR: realpath or readlink is required for symlink safety." >&2
    return 2
  fi
  if [[ "${real_dest}" != "${real_mp}/"* ]]; then
    echo "[nexora-sync] ERROR: Resolved destination '${real_dest}' escapes mount '${real_mp}'." >&2
    return 2
  fi
  # Walk path components relative to real_mp and reject any symlink.
  local rel="${real_dest#"${real_mp}/"}"
  local cur="${real_mp}"
  local IFS='/'
  for seg in ${rel}; do
    [[ -z "${seg}" ]] && continue
    cur="${cur}/${seg}"
    if [[ -L "${cur}" ]]; then
      echo "[nexora-sync] ERROR: Symlink component detected at '${cur}'." >&2
      return 2
    fi
  done
  return 0
}

run_sync() {
  local target="$1"
  local dry="$2"

  if [[ ! -d "${SOURCE_DIR}" ]]; then
    echo "[nexora-sync] ERROR: Source backup directory '${SOURCE_DIR}' does not exist." >&2
    write_status "Error" "Source backup directory missing: ${SOURCE_DIR}" "${target}" 0 ""
    exit 4
  fi

  if [[ -L "${target}" ]]; then
    echo "[nexora-sync] ERROR: Target mount path '${target}' is a symlink; aborting." >&2
    write_status "Error" "Refusing symlink target mount: ${target}" "${target}" 0 ""
    exit 2
  fi

  if ! verify_mount_point "${target}"; then
    write_status "Disconnected" "Target path is not mounted: ${target}" "${target}" 0 ""
    exit 2
  fi

  # Acquire exclusive non-blocking lockfile
  mkdir -p "$(dirname "${LOCK_FILE}")"
  exec 9>"${LOCK_FILE}"
  if ! flock -n 9; then
    echo "[nexora-sync] ERROR: Another external backup sync is already running (lock: ${LOCK_FILE})." >&2
    exit 3
  fi

  local dest="${target%/}/nexora-backups"
  if ! verify_safe_destination "${target}" "${dest}"; then
    write_status "Error" "Unsafe backup destination (symlink or escapes mount): ${dest}" "${target}" 0 ""
    exit 2
  fi
  local state_label="Syncing"
  if [[ "${dry}" == "true" ]]; then
    echo "[nexora-sync] Running DRY-RUN sync: ${SOURCE_DIR} -> ${dest}"
  else
    echo "[nexora-sync] Running sync: ${SOURCE_DIR} -> ${dest}"
    mkdir -p "${dest}"
  fi
  write_status "${state_label}" "$( [[ "${dry}" == "true" ]] && echo "Dry-run in progress" || echo "Syncing backups to external drive" )" "${target}" 0 ""

  local -a rsync_args=(-a --checksum --delete --human-readable --stats)
  if [[ "${dry}" == "true" ]]; then
    rsync_args+=(--dry-run --itemize-changes)
  fi

  if ! command -v rsync >/dev/null 2>&1; then
    echo "[nexora-sync] ERROR: rsync is not installed." >&2
    write_status "Error" "rsync command not found on host" "${target}" 0 ""
    exit 1
  fi

  if rsync "${rsync_args[@]}" "${SOURCE_DIR%/}/" "${dest}/"; then
    local now_iso
    now_iso="$(date -u +%Y-%m-%dT%H:%M:%SZ)"
    local size_bytes=0
    if [[ -d "${dest}" ]]; then
      size_bytes="$(du -sb "${dest}" 2>/dev/null | awk '{print $1}' || echo 0)"
    else
      size_bytes="$(du -sb "${SOURCE_DIR}" 2>/dev/null | awk '{print $1}' || echo 0)"
    fi
    local msg
    if [[ "${dry}" == "true" ]]; then
      msg="Dry-run completed successfully (no files written)"
    else
      msg="Sync completed successfully"
    fi
    echo "[nexora-sync] ${msg}"
    write_status "Connected" "${msg}" "${target}" "${size_bytes}" "${now_iso}"
    exit 0
  else
    echo "[nexora-sync] ERROR: rsync failed." >&2
    write_status "Error" "rsync exited with error" "${target}" 0 ""
    exit 5
  fi
}

if [[ "${MODE}" == "discover" ]]; then
  json="$(discover_disks)"
  if [[ -n "${DISCOVER_OUTPUT}" ]]; then
    mkdir -p "$(dirname "${DISCOVER_OUTPUT}")"
    printf '%s\n' "${json}" > "${DISCOVER_OUTPUT}.tmp"
    mv "${DISCOVER_OUTPUT}.tmp" "${DISCOVER_OUTPUT}"
  else
    printf '%s\n' "${json}"
  fi
  exit 0
fi

if [[ "${MODE}" == "bridge" ]]; then
  mkdir -p "${BRIDGE_DIR}"
  # Always refresh connected disks inventory for Admin UI
  disks_json="$(discover_disks)"
  printf '%s\n' "${disks_json}" > "${BRIDGE_DIR}/disks.json.tmp"
  mv "${BRIDGE_DIR}/disks.json.tmp" "${BRIDGE_DIR}/disks.json"

  config_file="${BRIDGE_DIR}/config.json"
  req_file="${BRIDGE_DIR}/request.json"
  if [[ ! -f "${config_file}" ]]; then
    exit 0
  fi

  read -r cfg_enabled cfg_schedule cfg_target < <(python3 -c '
import json, sys
c = json.load(open(sys.argv[1]))
enabled = "true" if c.get("enabled") else "false"
schedule = (c.get("schedule") or "manual").strip().lower()
target = c.get("targetMount") or ""
print(enabled, schedule, target)
' "${config_file}")

  req_action=""
  if [[ -f "${req_file}" ]]; then
    req_action="$(python3 -c '
import json, sys
r = json.load(open(sys.argv[1]))
print(r.get("action") or "")
' "${req_file}")"
    rm -f "${req_file}"
  fi

  if [[ "${req_action}" == "dry_run" ]]; then
    run_sync "${cfg_target}" "true"
  elif [[ "${req_action}" == "sync_now" ]]; then
    run_sync "${cfg_target}" "false"
  elif [[ "${cfg_enabled}" == "true" && -n "${cfg_target}" ]]; then
    if [[ "${cfg_schedule}" == "manual" ]]; then
      echo "[nexora-sync] Schedule is 'manual'; skipping automatic timer sync."
      exit 0
    fi
    min_interval=0
    case "${cfg_schedule}" in
      hourly) min_interval=3600 ;;
      daily)  min_interval=86400 ;;
      *)
        echo "[nexora-sync] Unknown schedule '${cfg_schedule}'; skipping automatic sync." >&2
        exit 0
        ;;
    esac
    should_run="$(python3 -c '
import json, os, sys, datetime
status_file = sys.argv[1]
min_sec = int(sys.argv[2])
if not os.path.isfile(status_file):
    print("yes")
    raise SystemExit(0)
try:
    s = json.load(open(status_file))
    last = s.get("lastSyncAt")
    if not last:
        print("yes")
        raise SystemExit(0)
    dt = datetime.datetime.fromisoformat(last.replace("Z", "+00:00"))
    elapsed = (datetime.datetime.now(datetime.timezone.utc) - dt).total_seconds()
    print("yes" if elapsed >= min_sec else "no")
except Exception:
    print("yes")
' "${BRIDGE_DIR}/status.json" "${min_interval}")"
    if [[ "${should_run}" == "yes" ]]; then
      run_sync "${cfg_target}" "false"
    else
      echo "[nexora-sync] Schedule '${cfg_schedule}' interval not yet elapsed; skipping sync."
    fi
  fi
  exit 0
fi

if [[ -z "${TARGET_MOUNT}" ]]; then
  echo "[nexora-sync] ERROR: --target <mount-path> is required (or use --discover / --bridge-dir)." >&2
  exit 1
fi

run_sync "${TARGET_MOUNT}" "${DRY_RUN}"
