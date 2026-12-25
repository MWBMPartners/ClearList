# Handoff: Android Play internal testing, on `clearlist-v2` (25 December 2026)

Branch `clearlist-v2` (work done on `claude/android-play-testing`). No pull request. Nothing uploaded to any store.
- **Set up:** releases from the Mac (`android/scripts/play-testing.sh`), upload key, package `ltd.mwbmpartners.clearlist`, V2 offered to testers.
- **The 43 failing tests in app, widget and analytics (#44) are fixed** (25 December, night): old pictures recorded again, and three faults behind them put right (`docs/clearlist-v2/PROGRESS.md`). `./gradlew check` has run as a whole since, from a fresh copy; what it found is fixed.
- **Next:** the owner's Play Console steps, then a second Google sign-in client for Play's signing key (#41, `android/docs/PLAY_TESTING.md`).
- **Waiting on the owner:** whether to upload iOS build 16 to TestFlight (5 UI tests failed on it).
- **Standards that apply to this change:** B1, B2, B4, B6, B11, B12, B13, B14. Decisions: `docs/decisions/`.

---

## Earlier: the branch is finished apart from simulator runs (17 December 2026)

Branch `claude/gallant-faraday-dqickt` (PR #13). Everything in this file has been pushed. GitHub CI is not used: the owner ruled it out on 17 December, so everything below was verified on the Mac mini.

## Do this first, at the Mac (needs your password)

Xcode updated itself from 27.2 to 27.3 during the run. Xcode 27.3 needs a newer simulator framework (CoreSimulator 1215.3, while 1174.21 is installed), and installing it needs an admin password. Until then no simulator test can run, unit or UI. Building still works. To unblock:

```
sudo xcodebuild -runFirstLaunch
```

Then run `bash ios/scripts/check.sh` twice:
- once with `SIMULATOR_UDID` set to an iPhone 17 Pro on iOS 26.5;
- once with it set to an iPhone 18 Pro on iOS 27.2.

Also run the failing classes on the iPhone Duo (closed). See "Still to verify" below.

Until you do that, `xcrun simctl` waits on the same installer. `<scratchpad>/loop/shim` (see the run notes) calls the real simctl, and that's how this run worked around it.

## Done

- **Android:** `./gradlew check` is fully green with Temurin 21, with zero failures, including the right-to-left screenshots, which are now re-recorded on the Mac. `test_port_map.py --check` has 0 gaps across 1,952 iOS tests.
- **Backend:** 784/784 tests, `deno check` clean, and the website's tests and build pass.
- **iOS:** the test build, Release build and Watch build succeed at the final head. In the last full gate, before the final test-only fixes, all 1,952 unit tests passed on iOS 26.5 and on iOS 27.2.
- **Fresh-look pass 2:** 53 UI findings fixed on both apps, covering wording, contrast, tap targets, screen readers and flow. New ideas are in `docs/IDEAS.md` (#47–50).
- **App bugs fixed on iOS** (each with a test, and logged in `docs/IOS_RECOMMENDED_CHANGES.md`):
  - **1.46:** a new list's focused add field sat under the keyboard's suggestion bar on iOS 26 ("RMilk"). The keyboard's Done bar is now drawn by the screen.
  - **1.47:** AI suggestion cards could freeze a stop's All view. The agenda is now a plain stack with sticky headers.
  - **1.49:** on the closed iPhone Duo (iOS 27), Save disappeared from forms while typing. Bars no longer minimise.
  - **1.50:** at the largest text size, the stop agenda overflowed the screen and Accept was off screen.
  - **Rename:** pressing Return in Item Details' name field no longer stores a newline.
- **AI trip itineraries:** complete on server, iOS and Android. The server switch is **on** since 17 December, but no released app build has the AI screens yet.
  - Delegated trip admins, consent (Allow Once / Always Allow / revoke), a fixed questionnaire, and background generation through Claude.
  - Apple Maps places and travel times, a scheduler, and shared drafts with accept, edit, discard, undo and polls.
  - Drafts never reach calendars, Now/Next, reminders, widgets, Live Activities or the Watch.
  - An independent security review found 0 critical, 0 high, 2 medium and 8 low issues. All are fixed except one by-design point (see decisions).
  - Design: `docs/plans/designs/2026-12-16-ai-trip-itineraries.md` §12. Contract: `android/docs/API_CONTRACT.md` §2.14–§2.16, §3.22–§3.30. Runbook: `supabase/ROLLOUT.md`, "AI trip planning".
- **Membership rules (your rules of 17 December):** done on server, iOS and Android, with the Android check green.
  - Any admin changes non-admins between editor and viewer, and removes them.
  - Only the owner (the longest-serving admin, usually the creator) changes, appoints or removes admins, and transfers ownership.
  - Making a viewer an admin makes them an editor for good.
  - Anyone can leave, the owner too. If the owner leaves without handing over, the longest-serving admin becomes owner, or else the longest-standing member.
  - The last person can't just leave. Leave becomes "Delete list?" or "Delete trip?".
  - The settled details: the old owner's seniority restarts at a transfer, a handover revokes invite links, admins may step down, and the owner can't leave when only accounts being deleted remain.
  - Contract: `android/docs/API_CONTRACT.md` §2.3, §3.28, §3.31–§3.35. Runbook: `supabase/ROLLOUT.md`, "Membership authority, leaving and succession".
- **UI tests are sturdier:**
  - a warm-up launch, so the first test isn't sent to the sign-in screen;
  - one search-based helper that opens seeded lists, so leftovers from earlier tests can't hide them;
  - menu rows matched by identifier or title, because iOS 27 drops identifiers inside menu sections;
  - `reveal` follows the keyboard;
  - the AI test classes are in `check.sh`.

## Still to verify (needs the simulator unblocked)

The membership work on iOS. It compiles, but none of it has run:
- unit tests `MembershipRulesTests`, `MembershipWireTests`, `SharedListSyncEngineMembershipTests` and `MembershipActivityEntryTests`;
- `MembershipUITests` (4 tests, now in `check.sh`).

Test fixes made after the last gate. These compiled but have not been run:
- `ClearlistUITests/testDeletingFromItemDetailsOffersTheListsUndo`.
- The two `TripAIUITests` largest-text tests.
- `TripUITests/testScrollingAllMovesTheAddBarButNotTheChip`.
- Every class now using `listRow`: TripAI, TripAISheet, TripVotes, TripSetup, NowNext, ItineraryFirst, DayMap, Travel, Optimise, Booking and RecurringBills. Check RecurringBills first.
- TripSetup and TripUITests' menu lookups on iOS 27.
- The Watch tests: 12–13 expected.

Still failing or undiagnosed when the simulators were lost:
- **iOS 27, iPhone 18 Pro:**
  - `BookingUITests`, 7 tests: "Read" is below the keyboard after pasting (`BookingUITests.swift:285`). This may be an iOS 27 layout issue in the Import Booking form.
  - `ClearlistUITests:370` (sharing out).
  - `StylesAndKindsUITests:284` (the notes header).
- **iPhone Duo:** ScreenSmoke's Combined Shopping and Currency Picker ("Search currencies" isn't found). Store Locations hasn't been checked.

## Decisions for the owner

- **AI trips, before any beta:**
  - The model: `claude-sonnet-5-5` was chosen because it's cheaper.
  - The quota and retention constants (ROLLOUT, "Owner decisions still open for AI trips").
  - Delegated admins can raise a viewer to editor, by design.
  - A local upload still reaches the server after consent is revoked; nothing is stored or sent on.
  - Opening hours aren't checked.
  - Who's in the beta.
  - Confirm the live sign-up and anonymous-auth settings.
  - Run the concurrency checks on staging.
- **Deployed on 17 December at 15:19 UTC: the membership migration** `20261217120000_membership_succession`. You asked once the app release with the new wording was out.
  - Account deletion has changed: an owner's shared lists now pass to a successor instead of being deleted for everyone.
  - Checked afterwards: the five new membership functions are live and refuse callers without a session.
  - There's no staging project, so the two-people-at-once race checks weren't run. The check query is in ROLLOUT.
- **Deployed on 17 December:** the `20261216150000_trip_ai` migration is in production and the AI switch is **on** (your request), and every Edge function is current (ROLLOUT's opening note). Still needed from you: the Apple Maps and WeatherKit keys. Without them, place search, weather and the AI's travel times answer "not configured".
- **Arabic digits:** prices and plural counts come out Arabic-Indic, but plain counts stay Latin, on both apps. Localise all digits?
- **iPhone Duo:** the first tap right after typing is sometimes ignored in the simulator, while the sheet is still settling. It may be the simulator, not the app; check on a device.
- **Earlier items:** the website's `SFTP_*` secrets (PR #6 isn't merged), F8 §8's questions, and the device-only checks in `android/STATUS.md`.

## This Mac

- Temurin 21 is at `~/Library/Java/temurin-21`. It matches the screenshot rendering, so run Gradle with it.
- The external drive is linked at `~/ExternalDev`, which points at `/Volumes/External Drive/Developer`. It holds the Android emulator images and Xcode's DerivedData (Xcode is set to use it), so keep the drive plugged in.
- Simulators stay on the internal disk.
- The run's notes are in `~/.claude/projects/-Users-xavim-ClearList/run-notes/` (`loop-*`, `fresh-look-2-*`, `f1-security-review.md`, `loop-ai-trip-*`).
