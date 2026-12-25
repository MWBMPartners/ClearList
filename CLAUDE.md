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

## Product rules

- **Suggest, don't decide** (the owner, 10 December 2026). If it saves data, suggest it: show it as a suggestion (not by grey alone), let one tap accept it, keep changing it no harder than without the suggestion, and never replace what the user has set. If it only changes what you see, and Back undoes it, it can happen by itself. Three things the Smart Inbox saves without a tap in V2 (the owner, 25 December 2026): receipts, recipes, and things like those the person has said yes to after ClearList learned where they go; each can be undone. The audit and the patterns: `docs/plans/designs/F7-suggest-dont-decide.md` §0.

## Releasing Android to testers

Standing rule (docs/decisions/005): an Android test release is made with one command, on this Mac:
`cd android && scripts/play-testing.sh release phone` (or `watch`). It bumps the build number, commits, pushes the
working branch, builds, signs, uploads and rolls out to Play's **internal testing** testers. When the owner asks for
an Android release, run it; don't hand them upload steps. GitHub Actions (`android-play.yml`) is the fallback only.
Anything wider than internal testing needs the owner. Details: `android/docs/PLAY_TESTING.md`.

## Build and test

| Area | Command |
| --- | --- |
| iOS | `bash ios/scripts/check.sh` (details in `README.md`) |
| Android | `cd android && ./gradlew check` (JDK 21; Android SDK in `~/Library/Android/sdk`) |
| Backend | `npm ci --prefix supabase/tests --ignore-scripts && node --test --test-concurrency=1 supabase/tests/*.test.mjs` |
| Website | `npm test --prefix web && npm run build --prefix web` |

CI runs only when started by hand: Actions → CI (iOS, backend, website) or Android CI.

@.llm-rules/00-core-rules.md
