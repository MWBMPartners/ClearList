# Clearlist

Team status (snapshot, updated by the Eng Lead): [docs/TEAM_STATUS.md](docs/TEAM_STATUS.md).

Clearlist is a local-first shopping and household-list app for iPhone, with an Apple Watch companion, widgets, Siri shortcuts, and a share extension. It supports shared shopping lists, reusable templates, receipt capture, purchase history, and spending insights.

This repository holds both apps and what they share: the iPhone app in `ios/`, the Android app in `android/` (a Kotlin and Jetpack Compose port of the iOS app; Firebase, Google sign-in and Play remain owner steps, see [its README](android/README.md)), and the Supabase backend, website and project docs at the top level.

## Build and test (iOS)

Open `ios/Clearlist.xcodeproj` in Xcode. The iPhone app requires iOS 26.2 or later; this review uses Xcode 26.6. There are no third-party Swift package dependencies.

For a simulator build:

```sh
xcodebuild -project ios/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'generic/platform=iOS Simulator' \
build CODE_SIGNING_ALLOWED=NO
```

Run the same Apple checks used in CI with `bash ios/scripts/check.sh`. It selects an available iPhone running iOS 26.2 or newer, runs the unit and core UI tests, and builds iOS Release and the Watch app. The tests run with less stack than a phone has (`ios/scripts/phone-stack.sh`), so a screen too big for a phone fails there. Simulator tests use ad-hoc signing to preserve App Group entitlements; no paid signing identity is required. Each test has a 180-second execution timeout. Set `SIMULATOR_UDID` to choose a specific simulator and `CHECK_OUTPUT_DIR` to choose where logs and result bundles are retained. The GitHub workflow uses macOS 26 with Xcode 26.6 and does not deploy or sign releases.

Find an available iPhone simulator using `xcrun simctl list devices available`, then run the shared unit/UI test scheme with its UUID:

```sh
xcodebuild -project ios/Clearlist.xcodeproj \
  -scheme Clearlist -destination 'platform=iOS Simulator,id=<SIMULATOR_UUID>' \
  -parallel-testing-enabled NO \
  -test-timeouts-enabled YES -default-test-execution-time-allowance 180 \
  -maximum-test-execution-time-allowance 180 \
  test CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES
```

Use `-only-testing:ClearlistTests` for the model/service suite. The Watch target can be built independently:

```sh
xcodebuild -project ios/Clearlist.xcodeproj \
  -scheme 'ClearlistWatch Watch App' \
  -destination 'generic/platform=watchOS Simulator' \
  build CODE_SIGNING_ALLOWED=NO
```

## Configuration

- **Local use:** choose “Continue without signing in.” Lists remain usable without a Supabase account.
- **Apple capabilities:** device distribution needs matching provisioning for Sign in with Apple, CloudKit container `iCloud.com.mwbm.Clearlist`, App Group `group.com.mwbm.Clearlist`, notifications, and the app/extension bundle identifiers. Validate the signed archive, not just the simulator build.
- **CloudKit:** deploy the model schema to the intended CloudKit environment before distribution. The app records CloudKit container failures and falls back to local storage; fallback does not prove cloud sync works.
- **Supabase:** the client configuration lives in `ServicesSupabaseManager.swift`. Public client keys belong in the client; service-role and AI provider secrets must remain server-side. Verify the intended project before any CLI linking or deployment.
- **Account deletion:** deploying `supabase/functions/delete-account` requires server-only Apple revocation credentials matching the native client. Configure them through the secret store using [the endpoint instructions](supabase/functions/delete-account/README.md); tests with mock Apple responses do not establish real provider revocation.
- **Receipt parsing:** the supported shared service is `supabase/functions/parse-receipt`. Configure its server environment and authenticated quota backend before enabling it for users. Do not deploy the legacy `proxy/` worker as an unauthenticated alternative.
- **Invites:** the app declares `applinks:clearl1st.mwbm.io`. That host must serve the matching Apple App Site Association file and public join/get pages. The reviewed public site and AASA are in `web/`; configure a real release URL and verify signed-device handling after deployment.
- **Permissions:** camera, photos, microphone, speech, calendar, and location features require user consent. Exercise their denied-permission paths on a device.

## Backend reproducibility and release status

The historical SQL chain omitted manually created objects. The exact recovered baseline and 22 historical migration records are now in `supabase/bootstrap/`, with a guarded transactional fresh-environment restore. Follow [its instructions](supabase/bootstrap/README.md); do not replay the incomplete historical chain or overwrite live migration history. Embedded PostgreSQL regressions cover the recovered application schema, while hosted platform configuration still needs staging validation.

Account-scoped collaboration preserves personal device/iCloud data across sign-out. Account deletion uses fresh Apple authorization and resumable cleanup. Pending companion edits are durable, scope-bound and recoverable from Settings. Current code is `dbbfe48`. On 26 Sep, build 15 (`f06cbfe`) recorded 133 Swift unit tests, four UI cases, 23 backend tests, 18 website tests and a development-signed archive. That record was not re-run. Static counts at `dbbfe48`, checked in the tree: iOS unit 122 files / 1,806 cases, iOS UI 21 classes, Watch 12, web 31, proxy 3, Supabase 58 test files, Android 748 JVM test files, 2,893 screenshot goldens and 6 androidTest files. The `dbbfe48` commit message's Android 7,824 and backend 556 are author-reported, no CI run. Real-device, cloud and deployment gates remain in [VERIFICATION.md](VERIFICATION.md). **Production release remains blocked.**

```sh
npm ci --prefix supabase/tests --ignore-scripts
node --test proxy/*.test.mjs supabase/tests/*.test.mjs
bash ios/scripts/check-inbox.sh
npm ci --prefix web --ignore-scripts
npm test --prefix web
npm run build --prefix web
```

The [public website](web/README.md) provides invitation/get/privacy/support pages. Live builds require a validated `VITE_RELEASE_URL`; no placeholder destination is shipped by the new source. Browser signup/editing is withdrawn pending lifecycle verification. Deployment requires verified SFTP host keys and the correct docroot; this review has not deployed it.

See [PROJECT.md](PROJECT.md) for architecture and scope, [VERIFICATION.md](VERIFICATION.md) for evidence/release gates, and [supabase/BACKEND_REVIEW.md](supabase/BACKEND_REVIEW.md) for backend details. Local tests do not prove signed authentication, cloud sharing, receipt providers or App Store distribution.

## Repository layout

| Path | Purpose |
| --- | --- |
| `ios/Clearlist/` | Main app, SwiftData models, views, services, App Intents |
| `ios/ClearlistTests/` | Swift Testing regression suite |
| `ios/ClearlistUITests/` | XCTest end-to-end tests |
| `ios/ClearlistWidget/` | Widgets and Live Activities |
| `ios/ClearlistShare/` | Incoming share extension |
| `ios/ClearlistWatch Watch App/` | Watch companion |
| `ios/scripts/` | Apple checks run by CI |
| `android/` | Android app (Kotlin, Jetpack Compose). Firebase, Google sign-in and Play remain owner steps |
| `supabase/` | Database migrations and edge functions, shared by both apps |
| `proxy/` | Retired receipt proxy and regressions |
| `web/` | Public website, invitation handoff and guarded deployment |
| `supabase/bootstrap/` | Recovered authoritative schema and guarded fresh restore |

Follow `ios/CLAUDE.md` for platform-safe SwiftUI conventions. Keep credentials and local tooling configuration out of commits.
