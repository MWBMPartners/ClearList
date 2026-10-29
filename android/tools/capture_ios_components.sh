#!/usr/bin/env bash
# Captures the iOS screens that show the design-system components (item rows and checkboxes, chips, section titles,
# the add bar, header buttons, shopping rows, sheets at their detents) in every style, light and dark, into
# docs/ios-reference/components/, as the reference for Android's component screenshots. Needs Xcode, an iPhone
# simulator, python3 with Pillow.
#
# Like tools/capture_ios_styles.sh it uses only the debug style gallery's launch arguments
# (ios/Clearlist/UtilitiesStyleGallery.swift): `-ClearlistGallery <screen>` seeds the design's lists and opens
# `screen`, `-ClearlistStyle` and `-clearlist.colorScheme` pick the look. Nothing in the iOS code changes.
#   list     "Things to do with the LOML": unchecked rows, chips, add bar, header buttons
#   grocery  "Groceries": checked rows, the Collected section, Start Shopping
#   shopping Groceries in Shopping Mode (the swipe-to-confirm rows)
#   event    the Event sheet at its medium detent ([.medium, .large])
#   newlist  the New List sheet at its 0.68 detent ([.fraction(0.68), .large])
#   more     Groceries' Quick Add More sheet (large, the search field at the foot)
#   archive  the Archive sheet at its medium detent ([.medium, .large]) with the gallery's archived Weekend away
#   item     Item Details on the LOML list's first item, at its medium detent ([.medium, .large])
#   emoji    the Emoji sheet over it, with the system emoji keyboard up
#   signin   the sign-in screen the app opens on when nobody is signed in (`-clearlist.skippedAuth NO`, no gallery)
#
# Usage: tools/capture_ios_components.sh [simulator UDID] [screen …]   (default: iPhone 17 Pro, all ten screens)
# CLEARLIST_IOS_DIR builds another copy of ios/ (e.g. `git archive HEAD ios` when the working tree's won't build).
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ios="${CLEARLIST_IOS_DIR:-$android/../ios}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
udid="${1:-$(xcrun simctl list devices available | sed -n 's/^ *iPhone 17 Pro (\([0-9A-F-]*\)).*/\1/p' | head -1)}"
shift || true
screens=("$@")
[ ${#screens[@]} -gt 0 ] || screens=(list grocery shopping event newlist more archive item emoji signin)
out="$android/docs/ios-reference/components"
mkdir -p "$out"

xcodebuild -jobs 2 -project "$ios/Clearlist.xcodeproj" -scheme Clearlist -configuration Debug \
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath "$work/dd" build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES > "$work/build.log"

xcrun simctl boot "$udid" 2> /dev/null || true
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiBars 3 --cellularBars 4 \
  --batteryState charged --batteryLevel 100
xcrun simctl install "$udid" "$work/dd/Build/Products/Debug-iphonesimulator/Clearlist.app"

for screen in "${screens[@]}"; do
  for style in native ledger tint soft compact; do
    for mode in light dark; do
      if [ "$screen" = signin ]; then
        opens=(-clearlist.skippedAuth NO)
      else
        opens=(-clearlist.skippedAuth YES -ClearlistGallery "$screen")
      fi
      xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist \
        "${opens[@]}" -ClearlistStyle "$style" -clearlist.colorScheme "$mode" > /dev/null
      sleep 7
      xcrun simctl io "$udid" screenshot "$work/$screen-$style-$mode.png" > /dev/null 2>&1
      # 1000 px tall, 256 colours: small enough to keep in git.
      python3 - "$work/$screen-$style-$mode.png" "$out/$screen-$style-$mode.png" <<'PY'
import sys
from PIL import Image
image = Image.open(sys.argv[1]).convert("RGB")
image.thumbnail((1000, 1000))
image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(sys.argv[2], optimize=True)
PY
      echo "$screen-$style-$mode.png"
    done
  done
done

xcrun simctl status_bar "$udid" clear
xcrun simctl shutdown "$udid"
