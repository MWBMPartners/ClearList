#!/bin/sh
# Builds the reader from the app's own source files, for Mac Catalyst (they import UIKit). No Xcode project involved.
set -e
here=$(cd "$(dirname "$0")" && pwd)
app="$here/../../../../ios/Clearlist"
out=${1:?usage: build.sh <output binary>}
sdk=$(xcrun --sdk macosx --show-sdk-path)
xcrun swiftc -O -parse-as-library -target arm64-apple-ios26.0-macabi -sdk "$sdk" \
  -F "$sdk/System/iOSSupport/System/Library/Frameworks" -I "$sdk/System/iOSSupport/usr/include" \
  -o "$out" "$here/main.swift" \
  "$app/ServicesInboxOCR.swift" "$app/ServicesInboxReadPolicy.swift" "$app/UtilitiesInboxMultipart.swift" "$app/UtilitiesTextBlocks.swift" "$app/UtilitiesAmountSigns.swift" "$app/ServicesInboxOutbox.swift" "$app/ModelsInboxStatus.swift" "$app/ServicesInboxURLSanitizer.swift" "$app/ServicesInboxImageMetadata.swift" "$app/UtilitiesAppGroup.swift" \
  "$app/ServicesPhotoRedactionLogic.swift" "$app/ServicesPhotoRedactionPainter.swift" "$app/ServicesPhotoRedactor.swift" \
  "$app/UtilitiesExtensions.swift"
