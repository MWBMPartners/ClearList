# ClearList

One repository for the iOS app, the Android app and everything they share.

| Path | What | Read first |
| --- | --- | --- |
| `ios/` | iPhone app, Watch app, widgets, share extension (Xcode project `ios/Clearlist.xcodeproj`) | `ios/CLAUDE.md` |
| `android/` | Android app (Kotlin, Jetpack Compose); the Gradle root is `android/` | `android/CLAUDE.md`, `android/PLAN.md`, `android/STATUS.md` |
| `supabase/` | Shared backend: migrations, Edge functions, tests | `supabase/BACKEND_REVIEW.md` |
| `web/` | Public website and invite-link handling | `web/README.md` |
| `proxy/` | Retired receipt proxy, kept for its regressions | |
| `PROJECT.md`, `VERIFICATION.md`, `docs/` | Architecture, decisions, release gates | |

## Working across platforms

- The iOS app is the reference product. The Android app ports it feature for feature and must sync with it through the same backend (`android/PLAN.md`).
- A change to `supabase/` affects both apps. Check both clients against it, and update `android/docs/API_CONTRACT.md` in the same change when the wire contract moves.
- When a feature needs app and backend changes, make them together in one commit or PR.
- Commit messages use Conventional Commit prefixes (`feat:`, `fix:`, `perf:`, `test:`, `docs:`, `ci:`). Name the platform in the scope when a commit touches only one: `feat(android): …`, `fix(ios): …`, `feat(supabase): …`.

## Build and test

| Area | Command |
| --- | --- |
| iOS | `bash ios/scripts/check.sh` (details in `README.md`) |
| Android | `cd android && ./gradlew check` (JDK 21; Android SDK in `~/Library/Android/sdk`) |
| Backend | `npm ci --prefix supabase/tests --ignore-scripts && node --test --test-concurrency=1 supabase/tests/*.test.mjs` |
| Website | `npm test --prefix web && npm run build --prefix web` |

CI runs only when started by hand: Actions → CI (iOS, backend, website) or Android CI.
