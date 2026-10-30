#!/usr/bin/env bash
# Captures the iOS home-screen widget (ios/ClearlistWidget/) and the share extension's sheet (ios/ClearlistShare/) as
# reference screenshots for Android's widget (M13a) and share target (M13b), light and dark. Needs Xcode, an iPhone
# simulator, python3 with Pillow.
#
# Neither runs inside the app, and the simulator can't place a widget or open a share sheet from a script, so on a
# copy of ios/ (never ios/ itself) the script copies the widget's views (ClearlistWidget.swift,
# ClearlistWidgetViews.swift, SelectListIntent.swift) and ShareView.swift into the app's folder, which the app target
# compiles as it finds them, and applies tools/ios_gallery_extensions.patch: the debug gallery (`#if DEBUG`,
# `-ClearlistGallery <screen>`) then shows them over Home, signed out, with the gallery's lists.
#
# The widget: its three views (SmallWidgetView, MediumWidgetView, LargeWidgetView, unchanged) at an iPhone Pro Max's
# widget sizes (170 × 170, 364 × 170, 364 × 382 pt) with the system's 16 pt margins, on the `.fill.tertiary` container
# background over the system background, from the widget's own sample (Groceries, 🛒, eight items, two collected),
# as the app writes a list the user can change (`isReadOnly: false`) unless said otherwise:
#   widget            the sample
#   widget-preview    the sample exactly as the widget's placeholder and previews use it: it doesn't say the list can
#                     be changed, so the large widget's rows are off
#   widget-budget     a £40 budget with £34 to spend: the small ring "85%" "budget", orange
#   widget-over       £36.60 of £30: "122%", red
#   widget-countdown  an event 2 days 14 hours away (ClearList PR #3's countdown row, which the patch adds to the views
#                     from the PR, `git diff main origin/claude/trusting-carson-0rj9kp -- ios/ClearlistWidget`)
#   widget-timer      an event 5 hours away: the final day's ticking timer
#   widget-time       an event 10 minutes ago: "It's time!"
#   widget-viewonly   a view-only copy: the large widget's rows can't be ticked
#   widget-done       everything collected
#   widget-empty      no list yet: "Open Clearlist to sync lists"
#   widget-texts      not a widget: the countdown row's two system texts, `Text(date, style: .relative)` from a day
#                     to 400 days out and `Text(timerInterval:countsDown:)` from 9 s to the final day's start
# The share sheet (ShareView, unchanged but for two `#if DEBUG` states), as a sheet over Home:
#   sharetarget-items     "Milk, Eggs, Sourdough\nBananas" shared as text: four items, Groceries chosen
#   sharetarget-recipe    a page title with its URL: one item, the URL's host as the recipe
#   sharetarget-travel    a flight booking: the Travel Booking form, Barcelona, City
#   sharetarget-nolists   no lists on the phone: "No lists found. Open Clearlist first to sync your lists."
#   sharetarget-unticked  the items with Eggs ticked off by hand
#
# Usage: tools/capture_ios_extensions.sh [simulator UDID] [screen …]   (default: iPhone 17 Pro, every screen above)
# CLEARLIST_IOS_DIR builds another copy of ios/ (e.g. `git archive HEAD ios`). The images go to
# docs/ios-reference/widget/ and docs/ios-reference/share/ as <screen>-<mode>.png.
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ios="${CLEARLIST_IOS_DIR:-$android/../ios}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
udid="${1:-$(xcrun simctl list devices available | sed -n 's/^ *iPhone 17 Pro (\([0-9A-F-]*\)).*/\1/p' | head -1)}"
shift || true
screens=("$@")
[ ${#screens[@]} -gt 0 ] || screens=(widget widget-preview widget-budget widget-over widget-countdown widget-timer
  widget-time widget-viewonly widget-done widget-empty widget-texts sharetarget-items sharetarget-recipe sharetarget-travel sharetarget-nolists
  sharetarget-unticked)

cp -R "$ios" "$work/ios"
cp "$work/ios/ClearlistWidget/ClearlistWidget.swift" "$work/ios/ClearlistWidget/ClearlistWidgetViews.swift" \
  "$work/ios/ClearlistWidget/SelectListIntent.swift" "$work/ios/ClearlistShare/ShareView.swift" "$work/ios/Clearlist/"
patch -p2 -s -d "$work/ios" < "$android/tools/ios_gallery_extensions.patch"

xcodebuild -jobs 2 -project "$work/ios/Clearlist.xcodeproj" -scheme Clearlist -configuration Debug \
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath "$work/dd" build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES > "$work/build.log"

xcrun simctl boot "$udid" 2> /dev/null || true
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiBars 3 --cellularBars 4 \
  --batteryState charged --batteryLevel 100
xcrun simctl install "$udid" "$work/dd/Build/Products/Debug-iphonesimulator/Clearlist.app"
if [ -n "${CLEARLIST_IOS_WARMUP:-}" ]; then
  xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist -clearlist.skippedAuth YES \
    -ClearlistGallery "${screens[0]}" > /dev/null
  sleep "$CLEARLIST_IOS_WARMUP"
fi

for screen in "${screens[@]}"; do
  case "$screen" in widget*) out="$android/docs/ios-reference/widget" ;; *) out="$android/docs/ios-reference/share" ;; esac
  mkdir -p "$out"
  for mode in light dark; do
    # Dates in the travel form read as in Britain, as the Android screenshots are taken.
    xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist -clearlist.skippedAuth YES \
      -ClearlistGallery "$screen" -ClearlistStyle native -clearlist.colorScheme "$mode" \
      -AppleLanguages "(en-GB)" -AppleLocale en_GB > /dev/null
    sleep "${CLEARLIST_IOS_SETTLE:-7}"
    xcrun simctl io "$udid" screenshot "$work/$screen-$mode.png" > /dev/null 2>&1
    # 1000 px tall, 256 colours: small enough to keep in git.
    python3 - "$work/$screen-$mode.png" "$out/$screen-$mode.png" <<'PY'
import sys
from PIL import Image
image = Image.open(sys.argv[1]).convert("RGB")
image.thumbnail((1000, 1000))
image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(sys.argv[2], optimize=True)
PY
    echo "$screen-$mode.png"
  done
done

xcrun simctl status_bar "$udid" clear
xcrun simctl shutdown "$udid"
