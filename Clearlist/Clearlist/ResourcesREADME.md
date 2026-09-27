# Resources

Static resources bundled with the app.

## Contents
- `Assets.xcassets` — app icon and accent colour
- `AppIconMinimal@2x.png` / `@3x.png` — loose icon images (not referenced by code or Info.plist)
- `PrivacyInfo.xcprivacy` — privacy manifest

The app ships no JSON data files. The item catalog (names, keywords, emoji and
aisle for autocomplete, suggestion chips and receipts) is code in
`ServicesEmojiService.swift`; the per-list-type suggestion banks in
`ServicesSuggestionBankService.swift` list names only and resolve through it.
