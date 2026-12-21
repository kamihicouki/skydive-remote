#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_NAME="Skydive Remote.app"
BUNDLE_ID="${SKYDIVE_BUNDLE_ID:-jp.solutus.skydiveremote.machost}"
LOCAL_CERT_NAME="${SKYDIVE_LOCAL_SIGN_IDENTITY:-Skydive Remote Local Dev}"
DEST_DIR="${SKYDIVE_INSTALL_DIR:-$HOME/Applications}"
DEST_APP="${DEST_DIR}/${APP_NAME}"
STAGE_APP="$ROOT_DIR/dist/${APP_NAME}"
REBUILD="${1:-}"

echo "=== Skydive Remote Mac Setup & Install ==="

echo "[1/4] Setting up persistent local code-signing certificate..."
"$ROOT_DIR/scripts/setup-local-codesign.sh"

if [[ "$REBUILD" == "--rebuild" || ! -x "$STAGE_APP/Contents/MacOS/skydive-mac-host" ]]; then
  echo "[2/4] Building & signing ${APP_NAME}..."
  SKIP_DMG=1 "$ROOT_DIR/scripts/build-mac-dmg.sh"
else
  echo "[2/4] Signing pre-built ${APP_NAME} with \"${LOCAL_CERT_NAME}\"..."
  codesign --deep --force --sign "$LOCAL_CERT_NAME" \
    --requirements "=designated => identifier \"${BUNDLE_ID}\" and certificate leaf[subject.CN] = \"${LOCAL_CERT_NAME}\"" \
    "$STAGE_APP"
  codesign --verify --deep --strict --verbose=2 "$STAGE_APP"
fi

echo "[3/4] Installing to ${DEST_APP}..."
pkill -x skydive-mac-host 2>/dev/null || true
sleep 0.5
mkdir -p "$DEST_DIR"
rm -rf "$DEST_APP"
cp -R "$STAGE_APP" "$DEST_APP"

echo "[4/4] Verifying signature & launching..."
codesign -dv --requirements - "$DEST_APP" 2>&1 | grep -E '^(Identifier=|Authority=|designated =>)' || true
open "$DEST_APP"

echo ""
echo "Installed and launched: ${DEST_APP}"
