#!/usr/bin/env bash
set -euo pipefail

# Creates a persistent self-signed Code Signing certificate in the macOS login keychain
# so rebuilding/reinstalling Skydive Remote.app keeps the EXACT same Designated Requirement
# and NEVER duplicates entries in macOS Privacy & Security (Accessibility / Screen Recording).

CERT_NAME="${SKYDIVE_LOCAL_SIGN_IDENTITY:-Skydive Remote Local Dev}"
LOGIN_KEYCHAIN="${HOME}/Library/Keychains/login.keychain-db"

if security find-identity -v -p codesigning "$LOGIN_KEYCHAIN" 2>/dev/null | grep -Fq "\"${CERT_NAME}\""; then
  echo "Certificate \"${CERT_NAME}\" already exists in login keychain."
  exit 0
fi

TMP_DIR="$(mktemp -d)"
trap 'rm -rf "$TMP_DIR"' EXIT

cat > "$TMP_DIR/cert.cfg" <<EOF
[ req ]
distinguished_name = req_dn
x509_extensions = codesign_ext
prompt = no

[ req_dn ]
CN = ${CERT_NAME}

[ codesign_ext ]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature
extendedKeyUsage = critical,codeSigning
EOF

OPENSSL_BIN="/usr/bin/openssl"
if [[ ! -x "$OPENSSL_BIN" ]]; then
  OPENSSL_BIN="openssl"
fi

echo "[1/3] Generating self-signed code signing certificate: ${CERT_NAME}..."
"$OPENSSL_BIN" req -x509 -newkey rsa:2048 -nodes \
  -keyout "$TMP_DIR/key.pem" \
  -out "$TMP_DIR/cert.pem" \
  -days 3650 \
  -config "$TMP_DIR/cert.cfg" >/dev/null 2>&1

"$OPENSSL_BIN" pkcs12 -export \
  -inkey "$TMP_DIR/key.pem" \
  -in "$TMP_DIR/cert.pem" \
  -out "$TMP_DIR/cert.p12" \
  -passout pass:skydive-local >/dev/null 2>&1

echo "[2/3] Importing into login keychain..."
security import "$TMP_DIR/cert.p12" \
  -k "$LOGIN_KEYCHAIN" \
  -P "skydive-local" \
  -T /usr/bin/codesign \
  -T /usr/bin/security

echo "[3/3] Trusting certificate for Code Signing (macOS will prompt for your password/Touch ID once)..."
security add-trusted-cert -p codeSign -k "$LOGIN_KEYCHAIN" "$TMP_DIR/cert.pem"

echo "Done! Verify with: security find-identity -v -p codesigning"
echo "Future builds via scripts/build-mac-dmg.sh will automatically sign with \"${CERT_NAME}\"."
