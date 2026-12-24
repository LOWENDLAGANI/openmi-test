#!/usr/bin/env bash
set -euo pipefail

# Patches a checked-out termux-packages directory for app.openmi
# and applies known upstream mirror fixes for GitHub Actions runners.

TERMUX_DIR="${1:-termux-packages}"
APP_PACKAGE="${2:-app.openmi}"

if [ ! -f "$TERMUX_DIR/scripts/properties.sh" ]; then
  echo "ERROR: $TERMUX_DIR/scripts/properties.sh not found" >&2
  exit 1
fi

echo "[*] Configuring termux-packages at '$TERMUX_DIR' for package '$APP_PACKAGE'..."

sed -i "s/TERMUX_APP__PACKAGE_NAME=\"com.termux\"/TERMUX_APP__PACKAGE_NAME=\"${APP_PACKAGE}\"/g" \
  "$TERMUX_DIR/scripts/properties.sh"
sed -i "s/TERMUX_APP_PACKAGE=\"com.termux\"/TERMUX_APP_PACKAGE=\"${APP_PACKAGE}\"/g" \
  "$TERMUX_DIR/scripts/properties.sh"

# nano-editor.org frequently times out from GitHub runners; use official GNU mirror instead.
if [ -f "$TERMUX_DIR/packages/nano/build.sh" ]; then
  sed -i 's|https://nano-editor.org/dist/latest/|https://ftp.gnu.org/gnu/nano/|g' \
    "$TERMUX_DIR/packages/nano/build.sh"
fi

echo "[*] Verifying patches:"
grep -n "TERMUX_APP__PACKAGE_NAME=" "$TERMUX_DIR/scripts/properties.sh"
if ! grep -q "TERMUX_APP__PACKAGE_NAME=\"${APP_PACKAGE}\"" "$TERMUX_DIR/scripts/properties.sh"; then
  echo "ERROR: Failed to patch TERMUX_APP__PACKAGE_NAME in scripts/properties.sh" >&2
  exit 1
fi

if [ -f "$TERMUX_DIR/packages/nano/build.sh" ]; then
  grep -n "TERMUX_PKG_SRCURL=" "$TERMUX_DIR/packages/nano/build.sh"
fi
