# Handoff: round 4 and the fresh-look passes (16 December 2026)

Branch `claude/gallant-faraday-dqickt` (PR #13). Pushed in full on 16 December 2026, at the user's request, so work can continue on another device. The tests after `16d0ebf9` are not all run yet (see below).

## Continue on another device

1. Get the branch:
   ```
   git clone https://github.com/MWBMPartners/ClearList.git   # or: git fetch && git checkout claude/gallant-faraday-dqickt
   cd ClearList && git checkout claude/gallant-faraday-dqickt
   ```
2. Install the tools:
   - **iOS:** Xcode 27.1 (with an iPhone simulator on iOS 26.2 or newer).
   - **Android:** Android Studio's SDK in `~/Library/Android/sdk`, plus **Temurin 21** (`brew install --cask temurin@21`). Run Gradle with it: `JAVA_HOME=$(/usr/libexec/java_home -v 21)`. Android Studio's own JDK 25 draws the screenshots differently from CI.
   - **Backend tests:** Node, then `npm ci --prefix supabase/tests --ignore-scripts`.
3. Tell Claude: "Read HANDOFF.md and continue from 'Not verified yet'".
4. Each of the last commits records its state in its own message:
   - `dd4cfaf7` is another session's unfinished **AI trip itineraries** work, committed as it was. It has not been compiled or tested, and the `20261216150000_trip_ai` migration isn't applied to production. The design is in `docs/plans/designs/2026-12-16-ai-trip-itineraries.md`.
   - `c3de5e50` holds the screenshot goldens recorded before the fresh-look merges, so re-record them.
5. **App Store Connect export compliance:** answer "None of the algorithms mentioned above". The app uses only Apple's own encryption: CryptoKit hashing, the Keychain and HTTPS.

## Done locally

- The cloud session's round-4 bundle is merged, with review fixes on both platforms (`9c1ad678` iOS, `e37266f6` Android).
- Android CI uploads its reports and Roborazzi outputs when it fails (`201fc011`).
- `docs/IDEAS.md` is updated (ideas #16–#46 and the "Under the hood" list).
- Fresh-look pass 1 is merged in four branches (lists; shopping, receipts and analytics; trips and bills; settings, sign-in and the extensions). It made 56 clean-ups.
- The last commits hold the fixes from the iOS UI run:
  - **Duo empty-list bug (fixed).** On the closed iPhone Duo, an empty list's message pushed the add bar under the keyboard's suggestion bar. The message now scrolls when it doesn't fit (iOS `ViewThatFits`, Android `verticalScroll`). Round 4's TC14 auto-focus exposed it, and it caused most of the failing UI tests.
  - `FewerTapsUITests` now checks that a new list's add field has the keyboard and stands above it.
  - Receipt Review's "Found N matching items in <list>": the list name is kept out of the Markdown.
  - Android: the accent row's first and last circles keep their 48 dp target (`Modifier.scrollEdgeReach`, plus a test).
  - Android: the bill quantity stepper's halves are 48 dp wide.
  - `AnalyticsUITests` finds Back wherever the system puts it (the side strip on the closed Duo).

## Verified

- **iOS:**
  - `build-for-testing` succeeds on the merged code.
  - The two new-list UI tests and the probe pass on the Duo (folds).
- **Android, before the fresh-look merges (`e37266f6`):**
  - the full record run with Temurin 21 passed;
  - all JVM and Robolectric tests passed.
- **Android, after the merges:** `assembleDebug`, `compileDebugUnitTestKotlin` and `ktlintCheck` pass with Temurin 21. The tests, screenshots and Lint are not yet run.

## Not verified yet: do these first

1. **Android full check on the merged code**, with Temurin 21, which is CI's JDK. Android Studio's JDK 25 renders differently:
   ```
   cd android
   JAVA_HOME=<Temurin 21> ./gradlew recordRoborazziDebug --continue -Proborazzi.test.verify=false
   JAVA_HOME=<Temurin 21> ./gradlew check --continue
   ```
   - Fix whatever fails.
   - Look at a sample of the re-recorded screenshots.
   - Commit them as `test(android): …`.
   - The goldens committed in `c3de5e50` were recorded at `e37266f6`, before the fresh-look merges; the new record run replaces them.
2. **iOS full check:** `bash ios/scripts/check.sh`.
   - It picks the "iPhone Duo (folds)" simulator.
   - Run it with the machine idle; the UI tests flake while Gradle runs.
3. **Tests still failing on the Duo** after the empty-list fix (from a partial rerun):
   - `BillUITests`, several tests: the price field `bill-line-total-0` stays under the keyboard and the form won't scroll further (`BillUITests.swift:376`). This may be a real Duo layout bug like the empty list's. Check it with a screenshot.
   - `BalancesUITests.testBalancesAtLargestTextSize`: `expense-add-guest` can't be reached with `app.swipeUp()`.
   - `BookingUITests` and `DayMapUITests`: "Lists' search field" isn't found (`UITestReveal.swift:48`, `revealOnLists`).
   - These tests were written in mid-November for the iPhone 18 Pro and may never have run on the Duo. Run them on the iPhone 18 Pro with `SIMULATOR_UDID=<18 Pro>` to separate Duo-only failures from real ones.
4. **`:app` RightToLeftScreensTest goldens:** done, re-recorded on this Mac (Temurin 21).
   - Digits are not host-dependent: the amounts and counts come from the JDK's bundled CLDR data (`ar` writes Arabic-Indic), and Robolectric bundles its own fonts. Both Temurin 21 and Homebrew openjdk 21 give them; the test now asserts the zero digit, so a JDK without it fails with a clear message.
   - The old goldens (recorded at `e37266f6`) were stale, not Mac-specific: they predate string changes (Settings) and show Latin digits; HEAD writes Arabic-Indic.
   - Seen in the images (not changed): numbers written with `Text(count.toString())` (list rows, "items 4") stay Latin, while plurals and prices are Arabic-Indic, so one screen mixes both. Real Arabic users would see the same mix; making the app consistent is an owner decision.
5. **Then:**
   - push;
   - add a "UI clean-up" section to PR #13's description;
   - run both CI workflows by hand.
6. **Fresh-look pass 2** was started and stopped before it reported.
   - Its script is `fresh-look-pass-2` in the session's workflows folder.
   - Run it again until a pass finds nothing.
   - Add new ideas to `docs/IDEAS.md`.

## Open owner items

- **Website:** fix the org `SFTP_USER` and `SFTP_PASSWORD` secrets, or upload by hand. PR #6 is not merged.
- **F8 §8:** the owner questions.
- **Device-only checks:** listed under "Unverified Android code" in `android/STATUS.md`.
