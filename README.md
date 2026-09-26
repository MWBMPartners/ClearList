# Clearlist

Clearlist is a local-first shopping and household-list app for iPhone, with an Apple Watch companion, widgets, Siri shortcuts, and a share extension. It supports shared shopping lists, reusable templates, receipt capture, purchase history, and spending insights.

## Build and test

Open `Clearlist/Clearlist.xcodeproj` in Xcode. The iPhone app requires iOS 26.2 or later; this review uses Xcode 26.6. There are no third-party Swift package dependencies.

For a simulator build:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'generic/platform=iOS Simulator' \
build CODE_SIGNING_ALLOWED=NO
```

Run the same Apple checks used in CI with `bash scripts/check.sh`. It selects an available iPhone running iOS 26.2 or newer, runs the unit and core UI tests, and builds iOS Release and the Watch app. Set `SIMULATOR_UDID` to choose a specific simulator and `CHECK_OUTPUT_DIR` to choose where logs and result bundles are retained. The GitHub workflow uses macOS 26 with Xcode 26.6 and does not deploy or sign releases.

Find an available iPhone simulator using `xcrun simctl list devices available`, then run the shared unit/UI test scheme with its UUID:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'platform=iOS Simulator,id=<SIMULATOR_UUID>' \
  -parallel-testing-enabled NO test CODE_SIGNING_ALLOWED=NO
```

Use `-only-testing:ClearlistTests` for the model/service suite. The Watch target can be built independently:

```sh
xcodebuild -project Clearlist/Clearlist.xcodeproj \
  -scheme 'ClearlistWatch Watch App' \
  -destination 'generic/platform=watchOS Simulator' \
  build CODE_SIGNING_ALLOWED=NO
```

## Configuration

- **Local use:** choose “Continue without signing in.” Lists remain usable without a Supabase account.
- **Apple capabilities:** device distribution needs matching provisioning for Sign in with Apple, CloudKit container `iCloud.com.mwbm.Clearlist`, App Group `group.com.mwbm.Clearlist`, notifications, and the app/extension bundle identifiers. Validate the signed archive, not just the simulator build.
- **CloudKit:** deploy the model schema to the intended CloudKit environment before distribution. The app records CloudKit container failures and falls back to local storage; fallback does not prove cloud sync works.
- **Supabase:** the client configuration lives in `ServicesSupabaseManager.swift`. Public client keys belong in the client; service-role and AI provider secrets must remain server-side. Verify the intended project before any CLI linking or deployment.
- **Receipt parsing:** the supported shared service is `supabase/functions/parse-receipt`. Configure its server environment and authenticated quota backend before enabling it for users. Do not deploy the legacy `proxy/` worker as an unauthenticated alternative.
- **Invites:** the app declares `applinks:clearl1st.mwbm.io`. That host must serve the matching Apple App Site Association file and public join/get pages. Their source is not present in this checkout.
- **Permissions:** camera, photos, microphone, speech, calendar, and location features require user consent. Exercise their denied-permission paths on a device.

## Backend reproducibility and release status

**Do not treat the checked-in migrations as a complete fresh-install database.** The audit found missing historical collaboration schema referenced by subsequent migrations. Recover the authoritative baseline from the intended deployed project and prove a clean migration replay before provisioning another environment.

See [PROJECT.md](PROJECT.md) for the architecture and review scope and [VERIFICATION.md](VERIFICATION.md) for checks, confirmed fixes, and outstanding release blockers. Local builds and tests alone do not establish production readiness for authentication, cloud sharing, receipt AI, universal links, or App Store distribution.

The retired proxy's regression checks run with `node --test proxy/*.test.mjs`. The SQL security regression in `supabase/tests/` executes the vulnerable and fixed function in an isolated PostgreSQL fixture; it does not prove that the incomplete migration history can initialize a complete database.

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test supabase/tests/*.test.mjs
```

## Repository layout

| Path | Purpose |
| --- | --- |
| `Clearlist/Clearlist/` | Main app, SwiftData models, views, services, App Intents |
| `Clearlist/ClearlistTests/` | Swift Testing regression suite |
| `Clearlist/ClearlistUITests/` | XCTest end-to-end tests |
| `Clearlist/ClearlistWidget/` | Widgets and Live Activities |
| `Clearlist/ClearlistShare/` | Incoming share extension |
| `Clearlist/ClearlistWatch Watch App/` | Watch companion |
| `supabase/` | Database migrations and edge functions |
| `proxy/` | Legacy receipt proxy |

Follow `Clearlist/CLAUDE.md` for platform-safe SwiftUI conventions. Keep credentials and local tooling configuration out of commits.
