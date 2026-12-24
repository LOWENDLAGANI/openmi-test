#!/usr/bin/env bash
set -euo pipefail

# Natively assembles and verifies a Termux bootstrap-<arch>.zip from built .deb files.
# Runs directly on Ubuntu (no Docker required), reproducing termux-packages/scripts/build-bootstraps.sh
# extraction, dpkg database generation, second-stage script templating, and SYMLINKS.txt creation.

TERMUX_DIR="termux-packages"
DEBS_DIR=""
ARCH="aarch64"
OUT_DIR="bootstrap-out"
EXPECTED_BINS="bash,apt"

while (($# > 0)); do
  case "$1" in
    --termux-dir) TERMUX_DIR="$2"; shift 2 ;;
    --debs-dir) DEBS_DIR="$2"; shift 2 ;;
    --arch) ARCH="$2"; shift 2 ;;
    --out-dir) OUT_DIR="$2"; shift 2 ;;
    --expected-bins) EXPECTED_BINS="$2"; shift 2 ;;
    *) echo "Unknown arg: $1" >&2; exit 1 ;;
  esac
done

for cmd in ar awk grep gzip find sed tar xargs xz zip unzip sha256sum md5sum; do
  if ! command -v "$cmd" >/dev/null 2>&1; then
    echo "ERROR: Required tool '$cmd' not found in PATH" >&2
    exit 1
  fi
done

TERMUX_DIR="$(realpath "$TERMUX_DIR")"
DEBS_DIR="$(realpath "$DEBS_DIR")"
mkdir -p "$OUT_DIR"
OUT_DIR="$(realpath "$OUT_DIR")"

export TERMUX_SCRIPTDIR="$TERMUX_DIR"
: "${TERMUX_TOPDIR:="$HOME/.termux-build"}"
: "${TERMUX_PACKAGE_MANAGER:="apt"}"
# shellcheck source=/dev/null
. "${TERMUX_SCRIPTDIR}/scripts/properties.sh"

echo "[*] Packing bootstrap for arch='${ARCH}', package='${TERMUX_APP__PACKAGE_NAME}', prefix='${TERMUX_PREFIX}'"

WORK_TMPDIR="$(mktemp -d "${TMPDIR:-/tmp}/openmi-bootstrap-pack.XXXXXXXX")"
trap 'rm -rf "$WORK_TMPDIR"' EXIT

BOOTSTRAP_ROOTFS="${WORK_TMPDIR}/rootfs-${ARCH}"
BOOTSTRAP_PKGDIR="${WORK_TMPDIR}/packages-${ARCH}"
mkdir -p "$BOOTSTRAP_ROOTFS" "$BOOTSTRAP_PKGDIR"

mkdir -p \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/etc/apt/apt.conf.d" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/etc/apt/preferences.d" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/info" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/triggers" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/updates" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/log/apt" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/tmp"
touch \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/available" \
  "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/status"

shopt -s nullglob
DEB_FILES=("${DEBS_DIR}"/*.deb)
shopt -u nullglob

if [ ${#DEB_FILES[@]} -eq 0 ]; then
  echo "ERROR: No .deb files found in ${DEBS_DIR}" >&2
  exit 1
fi

EXTRACTED_PACKAGES=()
EXTRACTED_COUNT=0

for deb_path in "${DEB_FILES[@]}"; do
  deb="$(basename "$deb_path")"
  current_package_name="$(echo "$deb" | sed -E 's/^([^_]+).*/\1/')"
  current_package_arch="$(echo "$deb" | sed -E 's/.*_(aarch64|all|arm|i686|x86_64)\.deb$/\1/')"

  if [[ "$current_package_arch" != "$ARCH" ]] && [[ "$current_package_arch" != "all" ]]; then
    continue
  fi
  if [[ "$current_package_name" == *"-static" ]]; then
    continue
  fi
  if [[ " ${EXTRACTED_PACKAGES[*]:-} " == *" ${current_package_name} "* ]]; then
    continue
  fi

  EXTRACTED_PACKAGES+=("$current_package_name")
  EXTRACTED_COUNT=$((EXTRACTED_COUNT + 1))

  package_tmpdir="${BOOTSTRAP_PKGDIR}/${current_package_name}"
  mkdir -p "$package_tmpdir"
  rm -rf "${package_tmpdir:?}"/*

  (
    cd "$package_tmpdir"
    ar x "$deb_path"

    if [ -f "./data.tar.xz" ]; then
      data_archive="data.tar.xz"
    elif [ -f "./data.tar.gz" ]; then
      data_archive="data.tar.gz"
    elif [ -f "./data.tar.zst" ]; then
      data_archive="data.tar.zst"
    else
      echo "ERROR: No data.tar.* found in '$deb'" >&2
      exit 1
    fi

    if [ -f "./control.tar.xz" ]; then
      control_archive="control.tar.xz"
    elif [ -f "./control.tar.gz" ]; then
      control_archive="control.tar.gz"
    elif [ -f "./control.tar.zst" ]; then
      control_archive="control.tar.zst"
    else
      echo "ERROR: No control.tar.* found in '$deb'" >&2
      exit 1
    fi

    tar xf "$data_archive" -C "$BOOTSTRAP_ROOTFS"

    tar tf "$data_archive" | sed -E -e 's@^\./@/@' -e 's@^/$@/.@' -e 's@^([^./])@/\1@' \
      > "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/info/${current_package_name}.list"

    tar xf "$data_archive"
    if [ -d data ]; then
      find data -type f -print0 | xargs -0 -r md5sum | sed 's@^\.$@@g' \
        > "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/info/${current_package_name}.md5sums"
    fi

    tar xf "$control_archive"
    {
      cat control
      echo "Status: install ok installed"
      echo
    } >> "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/status"

    for file in conffiles postinst postrm preinst prerm; do
      if [ -f "${PWD}/${file}" ]; then
        cp "$file" "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}/var/lib/dpkg/info/${current_package_name}.${file}"
      fi
    done
  )
done

echo "[*] Extracted ${EXTRACTED_COUNT} packages into bootstrap rootfs."

# Install Termux bootstrap second-stage scripts
echo "[*] Installing Termux bootstrap second-stage scripts..."
mkdir -p "${BOOTSTRAP_ROOTFS}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR}"
mkdir -p "${BOOTSTRAP_ROOTFS}/${TERMUX__PREFIX__PROFILE_D_DIR}"

sed -e "s|@TERMUX_PREFIX@|${TERMUX_PREFIX}|g" \
  -e "s|@TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR@|${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR}|g" \
  -e "s|@TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE@|${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}|g" \
  -e "s|@TERMUX_PACKAGE_MANAGER@|${TERMUX_PACKAGE_MANAGER}|g" \
  -e "s|@TERMUX_PACKAGE_ARCH@|${ARCH}|g" \
  -e "s|@TERMUX_APP__NAME@|${TERMUX_APP__NAME}|g" \
  -e "s|@TERMUX_ENV__S_TERMUX@|${TERMUX_ENV__S_TERMUX}|g" \
  "${TERMUX_SCRIPTDIR}/scripts/bootstrap/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}" \
  > "${BOOTSTRAP_ROOTFS}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}"
chmod 700 "${BOOTSTRAP_ROOTFS}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}"

sed -e "s|@TERMUX_PREFIX@|${TERMUX_PREFIX}|g" \
  -e "s|@TERMUX__PREFIX__PROFILE_D_DIR@|${TERMUX__PREFIX__PROFILE_D_DIR}|g" \
  -e "s|@TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR@|${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR}|g" \
  -e "s|@TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE@|${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}|g" \
  "${TERMUX_SCRIPTDIR}/scripts/bootstrap/01-termux-bootstrap-second-stage-fallback.sh" \
  > "${BOOTSTRAP_ROOTFS}/${TERMUX__PREFIX__PROFILE_D_DIR}/01-termux-bootstrap-second-stage-fallback.sh"
chmod 600 "${BOOTSTRAP_ROOTFS}/${TERMUX__PREFIX__PROFILE_D_DIR}/01-termux-bootstrap-second-stage-fallback.sh"

# Convert symlinks to SYMLINKS.txt and create bootstrap-<arch>.zip
ZIP_PATH="${OUT_DIR}/bootstrap-${ARCH}.zip"
rm -f "$ZIP_PATH"

echo "[*] Creating ${ZIP_PATH}..."
SYMLINK_COUNT=0
(
  cd "${BOOTSTRAP_ROOTFS}/${TERMUX_PREFIX}"
  : > SYMLINKS.txt
  while read -r -d '' link; do
    echo "$(readlink "$link")←${link}" >> SYMLINKS.txt
    rm -f "$link"
  done < <(find . -type l -print0)

  zip -q -r9 "$ZIP_PATH" ./*
)

# Verify archive integrity & expected binaries
echo "[*] Verifying ${ZIP_PATH}..."
ZIP_LIST="$(unzip -Z1 "$ZIP_PATH")"
SYMLINKS_CONTENT="$(unzip -p "$ZIP_PATH" SYMLINKS.txt)"
SYMLINK_COUNT="$(printf '%s\n' "$SYMLINKS_CONTENT" | sed '/^$/d' | wc -l | xargs)"

if [ "$SYMLINK_COUNT" -eq 0 ]; then
  echo "ERROR: SYMLINKS.txt is empty in ${ZIP_PATH}" >&2
  exit 1
fi

SECOND_STAGE_REL="${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_DIR#"${TERMUX_PREFIX}/"}/${TERMUX_BOOTSTRAP__BOOTSTRAP_SECOND_STAGE_ENTRY_POINT_SUBFILE}"
SECOND_STAGE_BODY="$(unzip -p "$ZIP_PATH" "$SECOND_STAGE_REL")"
if ! grep -q "${TERMUX_APP__PACKAGE_NAME}" <<< "$SECOND_STAGE_BODY"; then
  echo "ERROR: Second-stage script does not reference ${TERMUX_APP__PACKAGE_NAME}" >&2
  exit 1
fi

MISSING_BINS=()
IFS=',' read -ra BIN_CHECK <<< "$EXPECTED_BINS"
for raw_bin in "${BIN_CHECK[@]}"; do
  b="$(echo "$raw_bin" | xargs)"
  [ -z "$b" ] && continue
  if ! grep -qx "bin/${b}" <<< "$ZIP_LIST" && ! grep -q "←./bin/${b}$" <<< "$SYMLINKS_CONTENT"; then
    MISSING_BINS+=("$b")
  fi
done

if [ ${#MISSING_BINS[@]} -gt 0 ]; then
  echo "ERROR: Expected binaries missing from bootstrap-${ARCH}.zip: ${MISSING_BINS[*]}" >&2
  exit 1
fi

ZIP_SIZE="$(du -h "$ZIP_PATH" | awk '{print $1}')"
ZIP_SHA="$(sha256sum "$ZIP_PATH" | awk '{print $1}')"

echo "[*] Verified bootstrap-${ARCH}.zip: ${ZIP_SIZE}, ${EXTRACTED_COUNT} pkgs, ${SYMLINK_COUNT} symlinks, sha256=${ZIP_SHA}"

if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then
  {
    echo "| \`bootstrap-${ARCH}.zip\` | ${ZIP_SIZE} | ${EXTRACTED_COUNT} | ${SYMLINK_COUNT} | \`${ZIP_SHA:0:16}…\` |"
  } >> "$GITHUB_STEP_SUMMARY"
fi
