# High-value ideas (not built: each adds behaviour)

| # | Idea | Why it helps | Size | Found in |
|---|---|---|---|---|
| 1 | Undo for Delete Stop (the trip's undo toast) instead of the confirmation dialog | One tap fewer, and safer: a mistake is one tap to undo | Medium: restores the stop and its plans, shared-trip sync | Pass 1, trips |
| 2 | "Directions" for the whole day from the Day map (the plans as waypoints in Apple/Google Maps) | One tap for the day's route instead of one per plan | Small to medium | Pass 1, trips |
| 3 | Undo after deleting a plan (today a plan is deleted at once, with no question and no undo) | A mis-tap can't lose a plan; matches the undo bar everywhere else | Small to medium | Pass 2, trips |
| 4 | Search finds archived lists too, in their own section on Home | Old lists found without opening Archive | Small to medium | Pass 2, home |
| 5 | Android tablet layout: the wide two-pane Home that iOS has on iPad ("Choose a List") | Parity on large screens | Medium | Pass 2, home |
| 6 | Archive at once with the undo toast (pick a reason afterwards, or never) instead of the reason dialog | Archive is reversible, so the dialog costs a tap every time (2 → 1) | Small to medium | Pass 4, taps |
| 7 | "Restored “X” · Open" toast after Restore in the Archive list | One tap to the list just brought back (4 → 3) | Small | Pass 4, taps |
| 8 | Search in Settings | 40-odd rows in 14 sections: find an option without scrolling | Small to medium | Pass 4, taps |
| 9 | The Day screen's time button on the stop agenda's add bar too | Both plan add bars work the same | Small | Pass 4, taps |
| 10 | "Import Booking" on an empty trip's first card, beside Add Dates and Place | For many trips the booking is the first thing added (2 → 1) | Small | Pass 4, taps |
| 11 | A new multi-place trip opens on its first stop with the add bar focused, as a one-place trip does | The first plan in 1 tap instead of 3 | Small | Pass 4, taps |
| 12 | "Save Store Location?" pre-filled with the list's store-layout name, as a suggestion | No typing when the list already has a store | Small | Pass 4, taps |
| 13 | New List suggests Trip (a dashed chip, not chosen) when the name is a known place ("Lisbon") | Fewer itineraries made as plain lists | Medium (place lookup) | Pass 4, taps |
| 14 | ~~A Privacy Policy row in iOS Settings ▸ About (Android has one)~~ Done in round 4 (P-1) | Parity, and easy to find | Tiny | Pass 4, parity |
| 15 | Half-folded (foldable) layouts on Android: Shopping Mode's focus panel, the scanner's list, the recipe split pane | Parity on foldables | Medium | Pass 4, parity |
| 16 | Tap-outside closes the combined shopping summary, as the solo one's dimmed background does | The same way out of both summaries | Small | Round 4, TC15 |
| 17 | A Restore button on Android's read-only archived trip (iOS has one) | Parity: a trip comes back from Archive the same way on both | Small | Round 4, TC16 |
| 18 | Reword "Tap Done Shopping when you're ready.", which now shows only after Keep Shopping | The card speaks to the moment it appears in | Tiny (wording, owner's call) | Round 4, TC15 |
| 19 | A visible word ("Check") beside the receipt review's warning triangle, not the symbol alone | The warning reads without knowing the symbol | Small | Round 4, M4 |
| 20 | Leave out the AI fallback banner's reason when it is the connection sentence | The banner doesn't say "Check" twice ("Check the items. Check your connection…") | Tiny | Round 4, M11 |
| 21 | Black letters on Nutri-Score A and E (5.1:1 instead of white's 3:1) | The grade letter reads on its colour | Tiny | Round 4, contrast |
| 22 | A `.tactile` style on Share Out so a disabled button isn't dimmed twice | Disabled looks the same as elsewhere | Tiny | Round 4, contrast |
| 23 | A high-contrast variant that also lifts dark mode's `field` pairs to 4.5:1 | Readable fields for people who turn on Increase Contrast | Medium | Round 4, contrast |
| 24 | Read a shared booking PDF at once, as a shared photo is read | One step fewer when sharing a booking from Mail | Small | Round 4, TC9 |
| 25 | Trip wording for "Sign in to share lists" and the activity feed's "joined/left the list" on a trip | The trip's own word where people share trips | Small | Round 4, TC10 |
| 26 | Count the add-bar tip as shown only when it is on screen (`tipShownCount`) | An empty list opened doesn't use up the tip's five showings | Tiny | Round 4, pass 4 |
| 27 | Open a matched item straight from search (its details in its list) | One tap instead of three | Small to medium | Fresh look 1, lists |
| 28 | Undo on the voice "Added N items" banner, removing the whole batch | A misheard dictation is one tap to undo | Small to medium | Fresh look 1, lists |
| 29 | A Paste button beside the recipe link field that fills it and imports | Three taps become one, with no clipboard prompt on iOS | Small | Fresh look 1, lists |
| 30 | Edit a misread line in place (long press) before adding it in Scan List | Items go in right, not renamed afterwards | Small to medium | Fresh look 1, lists |
| 31 | "Scan Receipt…" on the combined shopping summary when a source is a grocery list | The receipt is one tap away, as after a solo shop | Small | Fresh look 1, shopping |
| 32 | Tap a Most Purchased or Shopping Frequency row to open it in Item Lookup | An item's stats in one tap, no typing | Small | Fresh look 1, analytics |
| 33 | Spoken labels for the 1W/1M/3M/6M/1Y pills ("1 week", "3 months"…) | VoiceOver and TalkBack say the period, not letters | Tiny | Fresh look 1, analytics |
| 34 | The Monthly Summary CSV's columns and description say "shop" like Analytics (an owner decision: it renames a file format's columns) | The file and the app use one word | Tiny | Fresh look 1, export |
| 35 | "Settle Up…" beside a bill's owe line, opening Settle Up for that pair | About 4 taps become 1, where the debt is shown | Small | Fresh look 1, bills |
| 36 | Swipe a recurring bill to Pause or Resume it | 1 swipe instead of 3 taps | Small | Fresh look 1, bills |
| 37 | Name the signed-in account (email, or Apple/Google) under "Signed In" | People can check which account backs their lists before Sign Out or Delete | Small | Fresh look 1, settings |
| 38 | Colour choice for Custom loyalty cards (Household's swatches) | Custom cards told apart at a glance | Small | Fresh look 1, settings |
| 39 | Full brightness while a loyalty card's barcode shows, restored on close (as Wallet does) | The barcode scans first time at the till | Small | Fresh look 1, settings |
| 40 | One "Open Shortcuts App" for the AI Shortcuts Pack page instead of one per card (iOS) | No two buttons for the same action on one screen (§14) | Small | Fresh look 1, settings |
| 41 | Rename a saved store in Store Locations | A typo in a store's name no longer means delete and add again | Small | Fresh look 1, settings |
| 42 | Select All / None over the share extension's Items to Add | A long recipe's ingredients chosen in one tap | Small | Fresh look 1, settings |
| 43 | An "All settled" message on Balances when nothing is owed, with a link to the settle-up history | The screen says the good news instead of showing an almost empty list | Small | Fresh look 1, trips |
| 44 | Optimise Day keeps working out travel times after its sheet is swiped away, and offers the result on the Day screen | A slow fetch isn't lost by closing the sheet | Small to medium | Fresh look 1, trips |
| 45 | Separate words for a refused microphone and refused Speech Recognition in the voice alert (iOS asks for both; Android only for the microphone) | People are sent to the switch that is actually off | Tiny (wording, owner's call) | Fresh look 1, lists |
| 46 | New List's kinds grid grows with Dynamic Type and font scale, so long kind names take two lines at large sizes (DT-2) | Kind names stay whole at the largest sizes instead of the fixed 78 pt/dp cell | Small | Fresh look 1, lists |
| 47 | The iPhone barcode scanner keeps scanning (the list of scanned products as the folded layout has, "Add 3 Products") instead of closing after each code | Scanning a basket of 10 things is one visit instead of ten (it is already so on a folded phone) | Small to medium | Fresh look 2, shop |
| 48 | A "Not Here" swipe in Shopping Mode that moves an item to the end (or to a "Couldn't Find" row) | An out-of-stock item stops being the focus item without being collected | Small to medium | Fresh look 2, shop |
| 49 | Receipts History: filter chips for Store and Month (from the Analytics periods) | Find "Tesco in October" without typing and scrolling | Small to medium | Fresh look 2, receipts |
| 50 | Undo on Mark All Verified in Receipt Review (a toast, as the list's Undo) | A mis-tap on the bar next to Save no longer clears every "needs review" flag | Small | Fresh look 2, receipts |
| 51 | **First update after V2 (the owner, 23 December 2026):** what the Smart Inbox has learned about where a person files things is kept with their account, so it is there after signing out, on a new phone, and on their iPhone and Android alike. Goes with Delete Smart Inbox Data and account deletion, and is in Download My Data; never sent to the AI. Needs one server table, both phones and a line in the privacy page | Learning no longer starts again from nothing (after 10 choices 85% go to the right list, 41% before any) | Large | Owner's decision |

## Under the hood (no visible change, makes consistency easier to keep)

- A readable green text colour (`Color.successText` and an Android twin) so "Connected"/"Saved" can be green words, not only a green symbol.
- One Android `EmptyState` composable for every port of `ContentUnavailableView`.
- Android `MenuEntry` with a `role` (so "destructive last, in its own section" can't be got wrong).
- `StyleSectionTitle` returning sizes rather than a `Font`, so section titles can scale with Dynamic Type too.
- A tool that re-cites the Swift lines quoted in `strings.xml` comments and Kotlin KDocs (about 200 citations, mostly ranges, still point at old lines; the single-line ones whose text appears once were fixed on 16 December 2026).
- A parity test pinning the Settings section order on both platforms (TC4 moved it on both by hand).
- Apply `ink` / `onBase` (text on a list colour) at the remaining sites the contrast round left out of scope.
- Inflect "calorie" in the Siri nutrition reply (it can say "1 calories"), once a test pins how `AttributedString(localized:)` formats a four-digit count.
- One minimum width for Receipt Review's Store Details labels, so the pickers line up now that "Loyalty Card" is wider than 70 pt.
- `ScheduleSheet.kt`'s KDoc near line 280 is over 140 characters (ktlint leaves KDoc alone); wrap it when the file is next touched.

## Testing (planned, not started)

The owner chose these four on 20 Dec 2026 and asked to keep them for later. Each one starts from `main`, keeps its build output on the external drive (`~/ExternalDev/ClearList-builds/…`, not the internal disk), and must prove it catches a deliberate break before merging.

| # | Test area | Why | Approach | Size |
|---|---|---|---|---|
| T1 | **iOS screenshot tests** for widgets, Live Activities, the Dynamic Island and Watch screens, in all five styles, light and dark | Android compares goldens. iOS only attaches gallery screenshots, so a style regression on iOS goes unnoticed: 35 iOS `G` cells in `docs/STYLE_COVERAGE.md` | `ImageRenderer` at a fixed size and scale in the unit-test host (and in the Watch test target). Reference PNGs live under `ios/ClearlistTests/__Snapshots__/`, compared with a tight pixel diff that writes a diff image on failure. Pinned date, locale, time zone and Dynamic Type. Record mode behind `CLEARLIST_RECORD_SNAPSHOTS=1`. Reuse the sample data in `UtilitiesWidgetGallery.swift`. No new dependency | 3–5 h |
| T2 | **Real two-app sync tests**: the iOS and Android sync code against a real local backend, both directions | Each app is tested only against its own fake server, so a mismatch between the two clients, or against the real RLS and triggers, can slip through | A local Postgres 18 cluster plus PostgREST (both in Homebrew; no Docker), with every migration except step B, the backend suite's role and auth stubs, and JWTs minted with a local secret. Opt-in iOS and Android test targets (`CLEARLIST_E2E_URL`). Scenarios: share and accept; add and tick with attribution; List Rules approval and rejection; history and restore; group share and list-only member; leaver's items; an old app's refused delete. In `supabase/e2e/` | 5–8 h |
| T3 | **CodeQL on the Swift and Kotlin code** | The pre-merge scan (`~/ExternalDev/tools/codeql-scan.sh`) covers JavaScript and TypeScript, Python and workflows, not the apps' own code | Trace an `xcodebuild` (Swift) and a `./gradlew --no-daemon assembleDebug` (java-kotlin) under the shared locks. Run the default "code-scanning" suites, triage every finding, and fix or justify each. Add an opt-in `--native` flag to a versioned `scripts/codeql-scan.sh`. Document it in `docs/security/CODEQL_NATIVE.md` | 2–4 h, plus fixes |
| T4 | **Fuzz and property tests** for `link-preview/parse.ts`, the `_shared/pii` layer, the parse-receipt and inbox parsers, redact-plan spans and `_shared/money` | Example tests miss hostile input: script-tag variants, entity floods, deep JSON-LD, Unicode look-alikes and zero-width characters around personal details | A seeded PRNG helper (`supabase/tests/fuzz/gen.mjs`); no new dependency. Fixed seeds in the normal suite, a soak via `FUZZ_ITERATIONS`, and each failure prints its seed. Properties: never throws and bounded time; `restore(tokenise(x)) == x`; SECRET is never restored; no persona canary survives beyond the known residue; spans stay in bounds; money never gives NaN. The GDPR ratchets may only go down | 2–3 h |
