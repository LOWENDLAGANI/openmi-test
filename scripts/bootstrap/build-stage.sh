#!/usr/bin/env bash
set -euo pipefail

# Builds a list of Termux packages for a single architecture inside the
# termux-package-builder Docker container, mounting a host directory at /data
# so compiled sysroot & .built-packages markers persist across CI stages.

TERMUX_DIR="termux-packages"
DATA_DIR=""
ARCH="aarch64"
STAGE="base"
PACKAGES_CSV=""
LOG_DIR="build-logs"

while (($# > 0)); do
  case "$1" in
    --termux-dir) TERMUX_DIR="$2"; shift 2 ;;
    --data-dir) DATA_DIR="$2"; shift 2 ;;
    --arch) ARCH="$2"; shift 2 ;;
    --stage) STAGE="$2"; shift 2 ;;
    --packages) PACKAGES_CSV="$2"; shift 2 ;;
    --log-dir) LOG_DIR="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

if [ -z "$DATA_DIR" ]; then
  echo "ERROR: --data-dir is required" >&2
  exit 1
fi

mkdir -p "$DATA_DIR" "$LOG_DIR"
DATA_DIR="$(realpath "$DATA_DIR")"
LOG_DIR="$(realpath "$LOG_DIR")"
TERMUX_DIR="$(realpath "$TERMUX_DIR")"

# Mount host DATA_DIR as /data inside the Termux builder container so
# /data/data/app.openmi and /data/data/.built-packages persist.
export TERMUX_DOCKER_RUN_EXTRA_ARGS="--volume ${DATA_DIR}:/data"

IFS=',' read -ra PKG_LIST <<< "$PACKAGES_CSV"
SUMMARY_ROWS=()
FAILED_PKG=""
FAILED_CODE=0

format_duration() {
  local secs="$1"
  printf "%dm %02ds" $((secs / 60)) $((secs % 60))
}

cd "$TERMUX_DIR"

for raw in "${PKG_LIST[@]}"; do
  pkg="$(echo "$raw" | xargs)"
  [ -z "$pkg" ] && continue

  pkg_log="${LOG_DIR}/${STAGE}-${ARCH}-${pkg}.log"
  start_ts="$(date +%s)"
  echo ""
  echo "============================================================"
  echo "[*] [${STAGE}/${ARCH}] Building '${pkg}'..."
  echo "============================================================"

  set +e
  ./scripts/run-docker.sh ./build-package.sh -a "$ARCH" "$pkg" 2>&1 | tee "$pkg_log"
  rc="${PIPESTATUS[0]}"
  set -e

  end_ts="$(date +%s)"
  elapsed=$((end_ts - start_ts))
  dur="$(format_duration "$elapsed")"

  if [ "$rc" -eq 0 ]; then
    echo "[*] [${STAGE}/${ARCH}] '${pkg}' succeeded in ${dur}"
    SUMMARY_ROWS+=("| \`${pkg}\` | OK | ${dur} |")
  else
    echo "[!] [${STAGE}/${ARCH}] '${pkg}' FAILED (exit ${rc}) after ${dur}" >&2
    SUMMARY_ROWS+=("| \`${pkg}\` | **FAILED (exit ${rc})** | ${dur} |")
    FAILED_PKG="$pkg"
    FAILED_CODE="$rc"
    break
  fi
done

DEB_COUNT="$(find "$TERMUX_DIR/output" -maxdepth 1 -name '*.deb' 2>/dev/null | wc -l | xargs)"

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### Stage \`${STAGE}\` (\`${ARCH}\`)"
    echo ""
    echo "- **Built .deb files in output/:** ${DEB_COUNT}"
    echo ""
    echo "| Package | Status | Duration |"
    echo "| --- | --- | --- |"
    printf '%s\n' "${SUMMARY_ROWS[@]}"
    echo ""
    if [ -n "$FAILED_PKG" ]; then
      echo "#### Last 60 lines of \`${FAILED_PKG}\` failure log"
      echo '```text'
      tail -n 60 "${LOG_DIR}/${STAGE}-${ARCH}-${FAILED_PKG}.log" || true
      echo '```'
    fi
  } >> "$GITHUB_STEP_SUMMARY"
fi

if [ -n "$FAILED_PKG" ]; then
  exit "$FAILED_CODE"
fi

echo "[*] Stage '${STAGE}' (${ARCH}) completed successfully (${DEB_COUNT} .deb files)."
