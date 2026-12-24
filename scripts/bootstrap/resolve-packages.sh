#!/usr/bin/env bash
set -euo pipefail

# Preflight validator & package resolver for Openmi Termux bootstrap builds.
# - Validates every requested package exists in termux-packages/packages/
# - Auto-resolves subpackages (e.g. "curl" -> "libcurl") before spending CI time
# - Deduplicates extra packages that are already in the base bootstrap list

TERMUX_DIR="termux-packages"
EXTRA_CSV=""
GITHUB_OUT="${GITHUB_OUTPUT:-}"

while (($# > 0)); do
  case "$1" in
    --termux-dir) TERMUX_DIR="$2"; shift 2 ;;
    --extra) EXTRA_CSV="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

# Base bootstrap packages (mirrors upstream termux-packages/scripts/build-bootstraps.sh)
BASE_PACKAGES=(
  apt
  bash
  libbz2
  command-not-found
  coreutils
  dash
  diffutils
  findutils
  gawk
  grep
  gzip
  less
  procps
  psmisc
  sed
  tar
  termux-core
  termux-exec
  termux-keyring
  termux-tools
  util-linux
  ed
  debianutils
  dos2unix
  inetutils
  lsof
  nano
  net-tools
  patch
  unzip
)

is_in_array() {
  local needle="$1"; shift
  local item
  for item in "$@"; do
    [[ "$item" == "$needle" ]] && return 0
  done
  return 1
}

resolve_one() {
  local pkg="$1"
  if [ -f "$TERMUX_DIR/packages/${pkg}/build.sh" ]; then
    echo "DIRECT:${pkg}"
    return 0
  fi

  # Check if it's a subpackage (e.g., packages/libcurl/curl.subpackage.sh)
  local sub
  sub="$(find "$TERMUX_DIR/packages" -maxdepth 2 -type f -name "${pkg}.subpackage.sh" | head -n 1 || true)"
  if [ -n "$sub" ]; then
    local parent
    parent="$(basename "$(dirname "$sub")")"
    echo "SUBPKG:${parent}"
    return 0
  fi

  echo "MISSING:"
  return 1
}

echo "[*] Validating ${#BASE_PACKAGES[@]} base packages..."
MISSING=0
for pkg in "${BASE_PACKAGES[@]}"; do
  if ! res="$(resolve_one "$pkg")"; then
    echo "ERROR: Base package '$pkg' not found in $TERMUX_DIR/packages/" >&2
    MISSING=1
  fi
done

RESOLVED_EXTRAS=()
SUMMARY_ROWS=()

if [ -n "$EXTRA_CSV" ]; then
  IFS=',' read -ra RAW_EXTRAS <<< "$EXTRA_CSV"
  for raw in "${RAW_EXTRAS[@]}"; do
    # Trim whitespace
    pkg="$(echo "$raw" | xargs)"
    [ -z "$pkg" ] && continue

    if res="$(resolve_one "$pkg")"; then
      kind="${res%%:*}"
      target="${res#*:}"
      if is_in_array "$target" "${BASE_PACKAGES[@]}"; then
        echo "[*] Extra '$pkg' -> '$target' is already in base packages (skipping duplicate)"
        SUMMARY_ROWS+=("| \`$pkg\` | \`$target\` | Already in base (skipped) |")
      elif is_in_array "$target" "${RESOLVED_EXTRAS[@]:-}"; then
        echo "[*] Extra '$pkg' -> '$target' already queued (skipping duplicate)"
        SUMMARY_ROWS+=("| \`$pkg\` | \`$target\` | Duplicate (skipped) |")
      else
        RESOLVED_EXTRAS+=("$target")
        if [ "$kind" = "SUBPKG" ]; then
          echo "[*] Resolved subpackage '$pkg' -> parent package '$target'"
          SUMMARY_ROWS+=("| \`$pkg\` | \`$target\` | Resolved subpackage |")
        else
          echo "[*] Validated extra package '$target'"
          SUMMARY_ROWS+=("| \`$pkg\` | \`$target\` | Validated |")
        fi
      fi
    else
      echo "ERROR: Extra package '$pkg' not found in $TERMUX_DIR/packages/ (neither build.sh nor *.subpackage.sh)" >&2
      SUMMARY_ROWS+=("| \`$pkg\` | — | **NOT FOUND** |")
      MISSING=1
    fi
  done
fi

BASE_JOINED="$(IFS=,; echo "${BASE_PACKAGES[*]}")"
EXTRAS_JOINED="$(IFS=,; echo "${RESOLVED_EXTRAS[*]:-}")"

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "### Preflight Package Validation"
    echo ""
    echo "- **Base packages (${#BASE_PACKAGES[@]}):** \`${BASE_JOINED}\`"
    echo "- **Resolved extra packages (${#RESOLVED_EXTRAS[@]}):** \`${EXTRAS_JOINED:-none}\`"
    echo ""
    if [ ${#SUMMARY_ROWS[@]} -gt 0 ]; then
      echo "| Requested | Resolved Package | Status |"
      echo "| --- | --- | --- |"
      printf '%s\n' "${SUMMARY_ROWS[@]}"
      echo ""
    fi
  } >> "$GITHUB_STEP_SUMMARY"
fi

if [ "$MISSING" -ne 0 ]; then
  echo "ERROR: Package validation failed. Fix package names above before building." >&2
  exit 1
fi

if [ -n "$GITHUB_OUT" ]; then
  {
    echo "base_packages=${BASE_JOINED}"
    echo "resolved_extras=${EXTRAS_JOINED}"
    echo "has_extras=$([ ${#RESOLVED_EXTRAS[@]} -gt 0 ] && echo true || echo false)"
  } >> "$GITHUB_OUT"
fi

echo "[*] Preflight OK. Base=${#BASE_PACKAGES[@]}, Extras=${#RESOLVED_EXTRAS[@]} (${EXTRAS_JOINED:-none})"
