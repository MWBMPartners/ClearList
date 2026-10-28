#!/usr/bin/env bash
# Captures the iOS Lists screen in every style, light and dark, into docs/ios-reference/styles/, as the reference
# for Android's style screenshots. Needs Xcode, an iPhone simulator, python3 with Pillow.
#
# The iOS debug build has a style gallery (ios/Clearlist/UtilitiesStyleGallery.swift): `-ClearlistGallery home`
# seeds the design's lists into an empty store, `-ClearlistStyle <name>` and `-clearlist.colorScheme <light|dark>`
# pick the look, `-clearlist.skippedAuth YES` skips sign-in. Nothing in the iOS code changes.
#
# Usage: tools/capture_ios_styles.sh [simulator UDID]   (default: the first available iPhone 17 Pro)
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ios="$android/../ios"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
udid="${1:-$(xcrun simctl list devices available | sed -n 's/^ *iPhone 17 Pro (\([0-9A-F-]*\)).*/\1/p' | head -1)}"
out="$android/docs/ios-reference/styles"
mkdir -p "$out"

xcodebuild -jobs 2 -project "$ios/Clearlist.xcodeproj" -scheme Clearlist -configuration Debug \
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath "$work/dd" build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES > "$work/build.log"

xcrun simctl boot "$udid" 2> /dev/null || true
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiBars 3 --cellularBars 4 \
  --batteryState charged --batteryLevel 100
xcrun simctl install "$udid" "$work/dd/Build/Products/Debug-iphonesimulator/Clearlist.app"

for style in native ledger tint soft compact; do
  for mode in light dark; do
    xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist \
      -clearlist.skippedAuth YES -ClearlistGallery home -ClearlistStyle "$style" -clearlist.colorScheme "$mode" > /dev/null
    sleep 6
    xcrun simctl io "$udid" screenshot "$work/$style-$mode.png" > /dev/null 2>&1
    # 1000 px tall, 256 colours: small enough to keep in git.
    python3 - "$work/$style-$mode.png" "$out/lists-$style-$mode.png" <<'PY'
import sys
from PIL import Image
image = Image.open(sys.argv[1]).convert("RGB")
image.thumbnail((1000, 1000))
image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(sys.argv[2], optimize=True)
PY
    echo "lists-$style-$mode.png"
  done
done

xcrun simctl status_bar "$udid" clear
xcrun simctl shutdown "$udid"
