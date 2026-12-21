#!/usr/bin/env bash
set -euo pipefail

ROOT_DIR="$(cd "$(dirname "$0")/.." && pwd)"
APP_NAME="Skydive Remote"
BUNDLE_ID="${SKYDIVE_BUNDLE_ID:-jp.solutus.skydiveremote.machost}"
VERSION="${SKYDIVE_VERSION:-1.2.1}"
OUT_DIR="${OUT_DIR:-$ROOT_DIR/dist}"
APK_PATH="${APK_PATH:-}"
SIGN_IDENTITY="${APPLE_SIGN_IDENTITY:-}"
NOTARY_PROFILE="${APPLE_NOTARY_PROFILE:-}"

mkdir -p "$OUT_DIR"

STAGE_DIR="$(mktemp -d)"
trap 'rm -rf "$STAGE_DIR"' EXIT

echo "[1/5] Building SkydiveMacHost (release)..."
BIN_PATH=""
if swift build --package-path "$ROOT_DIR/mac-host" -c release >/dev/null 2>&1; then
  CANDIDATE="$(swift build --package-path "$ROOT_DIR/mac-host" -c release --show-bin-path)/skydive-mac-host"
  if [[ -x "$CANDIDATE" ]]; then
    BIN_PATH="$CANDIDATE"
    echo "      Built via SwiftPM: $BIN_PATH"
  fi
fi

if [[ -z "$BIN_PATH" ]]; then
  echo "      SwiftPM build unavailable (CLT PackageDescription workaround); compiling directly via swiftc -O..."
  SWIFTC_DIR="$STAGE_DIR/swiftc-build"
  mkdir -p "$SWIFTC_DIR"
  swiftc -O -parse-as-library -module-name SkydiveAnnotationCore \
    -emit-module -emit-module-path "$SWIFTC_DIR/SkydiveAnnotationCore.swiftmodule" \
    -emit-library -static -o "$SWIFTC_DIR/libSkydiveAnnotationCore.a" \
    "$ROOT_DIR"/mac-host/Sources/SkydiveAnnotationCore/*.swift
  swiftc -O -I "$SWIFTC_DIR" -L "$SWIFTC_DIR" -lSkydiveAnnotationCore \
    -o "$SWIFTC_DIR/skydive-mac-host" \
    "$ROOT_DIR"/mac-host/Sources/SkydiveMacHost/*.swift
  BIN_PATH="$SWIFTC_DIR/skydive-mac-host"
  echo "      Built via swiftc -O: $BIN_PATH"
fi

echo "[2/5] Assembling ${APP_NAME}.app bundle..."
APP_DIR="$STAGE_DIR/${APP_NAME}.app"
mkdir -p "$APP_DIR/Contents/MacOS" "$APP_DIR/Contents/Resources"
cp "$BIN_PATH" "$APP_DIR/Contents/MacOS/skydive-mac-host"
chmod +x "$APP_DIR/Contents/MacOS/skydive-mac-host"

# Auto-bundle Android APK if provided or present in dist/
if [[ -z "$APK_PATH" ]]; then
  for candidate in \
    "$ROOT_DIR/dist/skydive-remote.apk" \
    "$ROOT_DIR/android-app/app/build/outputs/apk/release/app-release.apk" \
    "$ROOT_DIR/android-app/app/build/outputs/apk/debug/app-debug.apk"; do
    if [[ -f "$candidate" ]]; then
      APK_PATH="$candidate"
      break
    fi
  done
fi

if [[ -n "$APK_PATH" && -f "$APK_PATH" ]]; then
  cp "$APK_PATH" "$APP_DIR/Contents/Resources/skydive-remote.apk"
  echo "      Bundled Android APK: $APK_PATH"
else
  echo "      No local APK found; QR setup page will redirect to GitHub Releases."
fi

cat > "$APP_DIR/Contents/Info.plist" <<PLIST
<?xml version="1.0" encoding="UTF-8"?>
<!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
<plist version="1.0">
<dict>
    <key>CFBundleDevelopmentRegion</key>
    <string>ja</string>
    <key>CFBundleDisplayName</key>
    <string>${APP_NAME}</string>
    <key>CFBundleExecutable</key>
    <string>skydive-mac-host</string>
    <key>CFBundleIdentifier</key>
    <string>${BUNDLE_ID}</string>
    <key>CFBundleInfoDictionaryVersion</key>
    <string>6.0</string>
    <key>CFBundleName</key>
    <string>${APP_NAME}</string>
    <key>CFBundlePackageType</key>
    <string>APPL</string>
    <key>CFBundleShortVersionString</key>
    <string>${VERSION}</string>
    <key>CFBundleVersion</key>
    <string>${VERSION}</string>
    <key>LSMinimumSystemVersion</key>
    <string>14.0</string>
    <key>LSUIElement</key>
    <true/>
    <key>NSLocalNetworkUsageDescription</key>
    <string>Skydive Remote uses your local network to discover and pair with your Android device and serve the QR setup page.</string>
    <key>NSBonjourServices</key>
    <array>
        <string>_skydive-remote._tcp</string>
    </array>
    <key>NSMicrophoneUsageDescription</key>
    <string>Skydive Remote switches macOS audio input to your virtual microphone while Android Push-to-Talk is active.</string>
    <key>NSScreenCaptureUsageDescription</key>
    <string>Skydive Remote streams your Mac display and audio to your Android device.</string>
</dict>
</plist>
PLIST

echo "[3/5] Code signing..."
LOCAL_CERT_NAME="${SKYDIVE_LOCAL_SIGN_IDENTITY:-Skydive Remote Local Dev}"
if [[ -n "$SIGN_IDENTITY" ]]; then
  codesign --deep --force --options runtime --timestamp --sign "$SIGN_IDENTITY" "$APP_DIR"
  codesign --verify --deep --strict --verbose=2 "$APP_DIR"
  echo "      Signed with Developer ID: $SIGN_IDENTITY"
elif security find-identity -v -p codesigning 2>/dev/null | grep -Fq "\"${LOCAL_CERT_NAME}\""; then
  codesign --deep --force --sign "$LOCAL_CERT_NAME" \
    --requirements "=designated => identifier \"${BUNDLE_ID}\" and certificate leaf[subject.CN] = \"${LOCAL_CERT_NAME}\"" \
    "$APP_DIR"
  codesign --verify --deep --strict --verbose=2 "$APP_DIR"
  echo "      Signed with persistent local certificate: $LOCAL_CERT_NAME (preserves macOS TCC permissions across updates)"
else
  codesign --deep --force --sign - "$APP_DIR"
  echo "      Ad-hoc signed (run scripts/setup-local-codesign.sh once to prevent macOS TCC permission duplication)."
fi

# Also emit standalone .app in dist/ for direct local launch
rm -rf "$OUT_DIR/${APP_NAME}.app"
cp -R "$APP_DIR" "$OUT_DIR/${APP_NAME}.app"

if [[ "${SKIP_DMG:-0}" == "1" ]]; then
  echo "[4/5] Skipped DMG packaging (SKIP_DMG=1). App bundle ready at: $OUT_DIR/${APP_NAME}.app"
  exit 0
fi

echo "[4/5] Building DMG..."
DMG_STAGE="$STAGE_DIR/dmg-root"
mkdir -p "$DMG_STAGE"
cp -R "$APP_DIR" "$DMG_STAGE/"
ln -s /Applications "$DMG_STAGE/Applications"

DMG_OUT="$OUT_DIR/SkydiveRemote-${VERSION}.dmg"
rm -f "$DMG_OUT"
hdiutil create \
  -volname "$APP_NAME" \
  -srcfolder "$DMG_STAGE" \
  -ov \
  -format UDZO \
  "$DMG_OUT"

if [[ -n "$SIGN_IDENTITY" ]]; then
  codesign --force --timestamp --sign "$SIGN_IDENTITY" "$DMG_OUT"
fi

echo "[5/5] Notarization..."
if [[ -n "$SIGN_IDENTITY" && -n "$NOTARY_PROFILE" ]]; then
  xcrun notarytool submit "$DMG_OUT" --keychain-profile "$NOTARY_PROFILE" --wait
  xcrun stapler staple "$DMG_OUT"
  xcrun stapler validate "$DMG_OUT"
  echo "      Notarized & stapled: $DMG_OUT"
else
  echo "      Skipped notarization (set APPLE_SIGN_IDENTITY and APPLE_NOTARY_PROFILE to notarize)."
fi

echo "Done: $DMG_OUT"
