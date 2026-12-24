#!/usr/bin/env bash
set -euo pipefail

# Generates a permanent release keystore for Openmi Android so every future
# release APK shares the exact same signing certificate and updates in-place
# without "App not installed as package conflicts with an existing package".

KEYSTORE_FILE="${1:-openmi-release.jks}"
KEY_ALIAS="${OPENMI_KEY_ALIAS:-openmi}"
STORE_PASS="${OPENMI_STORE_PASSWORD:-}"
KEY_PASS="${OPENMI_KEY_PASSWORD:-}"

if [[ -f "$KEYSTORE_FILE" ]]; then
  echo "Keystore already exists at: $KEYSTORE_FILE"
  echo "Refusing to overwrite an existing signing key (keep it safe!)."
  exit 1
fi

if [[ -z "$STORE_PASS" ]]; then
  STORE_PASS="$(openssl rand -base64 24 | tr -dc 'A-Za-z0-9' | head -c 24)"
fi
if [[ -z "$KEY_PASS" ]]; then
  KEY_PASS="$STORE_PASS"
fi

keytool -genkeypair \
  -v \
  -storetype PKCS12 \
  -keystore "$KEYSTORE_FILE" \
  -alias "$KEY_ALIAS" \
  -keyalg RSA \
  -keysize 4096 \
  -validity 10000 \
  -storepass "$STORE_PASS" \
  -keypass "$KEY_PASS" \
  -dname "CN=Openmi Android, OU=Openmi, O=LOWENDLAGANI, L=Kuala Lumpur, S=MY, C=MY"

cat > keystore.properties <<EOF
storeFile=$KEYSTORE_FILE
storePassword=$STORE_PASS
keyAlias=$KEY_ALIAS
keyPassword=$KEY_PASS
EOF

B64="$(base64 -w0 "$KEYSTORE_FILE" 2>/dev/null || base64 "$KEYSTORE_FILE" | tr -d '\n')"

echo ""
echo "=================================================================="
echo "Permanent Openmi release keystore created:"
echo "  Keystore file : $KEYSTORE_FILE  (gitignored — back this up!)"
echo "  Local config  : keystore.properties (gitignored)"
echo "  Key alias     : $KEY_ALIAS"
echo "=================================================================="
echo ""
echo "Set these 4 GitHub Repository Secrets so CI signs every release"
echo "with this exact same certificate:"
echo ""
echo "  gh secret set OPENMI_KEYSTORE_BASE64  --body \"\$(base64 -w0 $KEYSTORE_FILE)\""
echo "  gh secret set OPENMI_STORE_PASSWORD   --body \"$STORE_PASS\""
echo "  gh secret set OPENMI_KEY_ALIAS        --body \"$KEY_ALIAS\""
echo "  gh secret set OPENMI_KEY_PASSWORD     --body \"$KEY_PASS\""
echo ""
echo "SHA-256 certificate fingerprint:"
keytool -list -v -keystore "$KEYSTORE_FILE" -alias "$KEY_ALIAS" -storepass "$STORE_PASS" | grep -E "SHA256:" || true
