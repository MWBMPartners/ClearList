#!/usr/bin/env bash
# Captures iOS's Watch app (ios/ClearlistWatch Watch App/) as reference screenshots for Android's Wear OS app (M13d),
# on a watchOS simulator of its own (Apple Watch Series 11, 46 mm), deleted afterwards. Needs Xcode, python3 with
# Pillow.
#
# The Watch app shows only what the phone sends, so on a copy of ios/ (never ios/ itself; CLEARLIST_IOS_DIR, default
# `git archive HEAD ios`) tools/ios_gallery_watch.patch adds a debug gallery: `-ClearlistWatchGallery <screen>` gives
# WatchConnectivityManager the gallery's lists (Groceries with five items, two collected; Things to do with the LOML;
# Generic packing, empty) without a phone, and opens the screen:
#   home              Groceries featured, then Other Lists
#   home-empty        no lists: "Open Clearlist on your iPhone to sync"
#   detail            Groceries: 2 of 5, To Get, Done (2)
#   detail-done       every item collected: All Done!
#   detail-readonly   a view-only copy: the rows can't be tapped
#   detail-offline    no phone link: the rows can't be tapped
#   alert             Couldn't Sync Changes (the read-only refusal)
#   notfound          a list the phone no longer sends
#
# Usage: tools/capture_ios_watch.sh [screen …]   (default: every screen above)
# The images go to docs/ios-reference/watch/<screen>.png (the Watch is always dark).
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
work="$(mktemp -d)"
udid=""
cleanup() {
  [ -n "$udid" ] && { xcrun simctl shutdown "$udid" 2> /dev/null || true; xcrun simctl delete "$udid" || true; }
  rm -rf "$work"
}
trap cleanup EXIT
screens=("$@")
[ ${#screens[@]} -gt 0 ] || screens=(home home-empty detail detail-done detail-readonly detail-offline alert notfound)

if [ -n "${CLEARLIST_IOS_DIR:-}" ]; then
  cp -R "$CLEARLIST_IOS_DIR" "$work/ios"
else
  git -C "$android/.." archive HEAD ios | tar -x -C "$work"
fi
patch -p2 -s -d "$work/ios" < "$android/tools/ios_gallery_watch.patch"

udid="$(xcrun simctl create "ClearList-Watch-references" com.apple.CoreSimulator.SimDeviceType.Apple-Watch-Series-11-46mm \
  "$(xcrun simctl list runtimes | sed -n 's/.*\(com.apple.CoreSimulator.SimRuntime.watchOS-[0-9-]*\).*/\1/p' | tail -1)")"
xcodebuild -jobs 2 -project "$work/ios/Clearlist.xcodeproj" -scheme "ClearlistWatch Watch App" -configuration Debug \
  -destination "platform=watchOS Simulator,id=$udid" -derivedDataPath "$work/dd" build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES > "$work/build.log"

xcrun simctl boot "$udid"
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl install "$udid" "$work/dd/Build/Products/Debug-watchsimulator/ClearlistWatch Watch App.app"
out="$android/docs/ios-reference/watch"
mkdir -p "$out"
for screen in "${screens[@]}"; do
  xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist.watchkitapp -ClearlistWatchGallery "$screen" > /dev/null
  sleep "${CLEARLIST_IOS_SETTLE:-6}"
  xcrun simctl io "$udid" screenshot "$work/$screen.png" > /dev/null 2>&1
  # 256 colours: small enough to keep in git.
  python3 - "$work/$screen.png" "$out/$screen.png" <<'PY'
import sys
from PIL import Image
image = Image.open(sys.argv[1]).convert("RGB")
image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(sys.argv[2], optimize=True)
PY
  echo "$screen.png"
done
