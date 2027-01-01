#!/usr/bin/env bash
set -euo pipefail

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
SYNC_SCRIPT="${SCRIPT_DIR}/sync-external-backup.sh"
TMP_ROOT="$(mktemp -d)"
trap 'rm -rf "${TMP_ROOT}"' EXIT

mkdir -p "${TMP_ROOT}/backups" "${TMP_ROOT}/unmounted" "${TMP_ROOT}/bridge"
echo "hello" > "${TMP_ROOT}/backups/sample.txt"

echo "[test] 1. Syntax check..."
bash -n "${SYNC_SCRIPT}"

echo "[test] 2. Reject unmounted target directory (expect exit 2)..."
set +e
"${SYNC_SCRIPT}" \
  --source "${TMP_ROOT}/backups" \
  --target "${TMP_ROOT}/unmounted" \
  --bridge-dir "${TMP_ROOT}/bridge" \
  --lock-file "${TMP_ROOT}/sync.lock"
CODE=$?
set -e
if [[ "${CODE}" -ne 2 ]]; then
  echo "[test] FAIL: expected exit code 2 for unmounted path, got ${CODE}" >&2
  exit 1
fi

echo "[test] 3. Reject missing source directory (expect exit 4)..."
set +e
"${SYNC_SCRIPT}" \
  --source "${TMP_ROOT}/does-not-exist" \
  --target "${TMP_ROOT}/unmounted" \
  --bridge-dir "${TMP_ROOT}/bridge" \
  --lock-file "${TMP_ROOT}/sync.lock"
CODE=$?
set -e
if [[ "${CODE}" -ne 4 ]]; then
  echo "[test] FAIL: expected exit code 4 for missing source, got ${CODE}" >&2
  exit 1
fi

echo "[test] 4. Reject symlink target path (expect exit 2)..."
ln -s "${TMP_ROOT}/unmounted" "${TMP_ROOT}/symlink-target"
set +e
"${SYNC_SCRIPT}" \
  --source "${TMP_ROOT}/backups" \
  --target "${TMP_ROOT}/symlink-target" \
  --bridge-dir "${TMP_ROOT}/bridge" \
  --lock-file "${TMP_ROOT}/sync.lock"
CODE=$?
set -e
if [[ "${CODE}" -ne 2 ]]; then
  echo "[test] FAIL: expected exit code 2 for symlink target, got ${CODE}" >&2
  exit 1
fi

echo "[test] 5. Bridge mode skips automatic sync when schedule is manual..."
cat > "${TMP_ROOT}/bridge/config.json" <<JSON
{"enabled": true, "schedule": "manual", "targetMount": "${TMP_ROOT}/unmounted"}
JSON
OUT="$("${SYNC_SCRIPT}" --bridge --source "${TMP_ROOT}/backups" --bridge-dir "${TMP_ROOT}/bridge" --lock-file "${TMP_ROOT}/sync.lock")"
if [[ "${OUT}" != *"manual"* ]]; then
  echo "[test] FAIL: expected manual schedule skip log, got: ${OUT}" >&2
  exit 1
fi

echo "[test] 6. Discover command outputs valid JSON array..."
DISCOVER_OUT="$("${SYNC_SCRIPT}" --discover)"
python3 -c 'import json, sys; data = json.loads(sys.argv[1]); assert isinstance(data, list)' "${DISCOVER_OUT}"

echo "[test] ALL PASSED"
