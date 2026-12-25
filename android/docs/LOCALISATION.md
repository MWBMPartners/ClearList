# Localisation: languages, strings, right to left, formats

What M14b set up and checked. The iOS app is the reference: it is written in English only, so Android is too, but its strings, plurals and layouts are kept ready for a translation, and dates, numbers and money follow the person's region as iOS's do.

## 1. Languages

**iOS ships English only.** `ios/Clearlist.xcodeproj` has `developmentRegion = en` and `knownRegions = (en, Base)`; there is no String Catalog (`.xcstrings`), `.strings` file or `.lproj` folder for another language, and its Swift text is written in place (`Text("Lists")`, `"\(n) item\(n == 1 ? "" : "s")"`). An app with one localisation has no Language row in iOS's Settings, so iOS offers no language choice.

**Android mirrors that** (`AppLanguagesTest` fails when iOS gains a language):

- The app's strings are in `values/` only (English), as before.
- `app/build.gradle.kts` sets `androidResources.localeFilters` to `en`, so the libraries' own translations (Compose's "Selected", Material's, AndroidX's) stay out: a German phone sees English throughout, as an iPhone shows an English-only app. The release APK has no other locale at all (`aapt2 dump configurations`), and is 0.8 MB smaller for it (70.8 MB unsigned). Debug builds add their pseudo-locales (§4) to the filter, and ar-XB's keeps the libraries' Arabic with it; the app's locale (below) still shows them in English.
- No `android:localeConfig`, so Android 13's per-app language list doesn't offer the app: it would list English alone.

**The app's locale** (`AppLocale` in `:core:common`, applied by `AppLocales` in `:core:designsystem`). iOS runs an English-only app with `Locale.current` set to English *with the person's region*: "en_DE" on a German iPhone, whose dates read "30 Oct 2026" and whose amounts take a decimal comma, and "en_EG" on an Arabic one, laid out left to right. Android would format with the device's own locale (German month names beside English words) and lay an Arabic phone out right to left with English words. So:

| Device's first locale | App's locale | Why |
|---|---|---|
| any English (`en-GB`, `en-US`, `en-IE`) | kept whole | a language the app is written in |
| `de-DE`, `fr-FR` (with `en-GB` second), `ar-EG`, `zh-Hant-TW` | `en-DE`, `en-FR`, `en-EG`, `en-TW` | English with the first locale's region (Android has no separate Region setting); its script and variant go, its Android 14 regional preferences (`-u-fw-mon`, `-u-mu-celsius`) stay |
| `en-XA`, `ar-XB` (pseudo-locales) | kept whole | debug builds have strings for them (§4) |
| none, or no region | `en` | |

Each Activity (`MainActivity`, `ShareActivity`, the widget's `SelectListActivity`) calls `AppLocales.applyTo` from `attachBaseContext`, which overrides the locale (and with it the layout direction) of its resources, Compose's `LocalConfiguration` and its dialogs; `ClearlistApp` sets the process's default locale at start and after each configuration change, so `Locale.getDefault()`, which the JVM modules format with, follows too. Nothing changes on a phone set to English.

## 2. The strings audit

`StringResourcesTest` (`:app`) reads every module's `res/values/strings*.xml` (1,096 strings, plurals and arrays at M14b; Scan List's 15 joined them in M12q) and fails on:

1. **A string that isn't iOS's text.** Each string's nearest comment cites the Swift file it comes from with a line (`ViewsHomeView.swift:280`, or `:308` after a file named before), and the test finds the string, as a whole Swift string literal, in that file: `"` written `\"`, `\n` as Swift writes it, each `%1$s` as an interpolation `\(…)`, comment lines left out, `\u{201C}` escapes resolved, emoji compared as code points. Info.plist's permission prompts are found in its `<string>`s. A `<plurals>` passes when either form is found, or iOS's inline ending (`item\(n == 1 ? "" : "s")`) or inline noun (`\(n == 1 ? "item" : "items")`).
   - `ASSEMBLED` lists 24 strings iOS builds rather than writes whole, each with the Swift that builds it (Home's headers and rows, VoiceOver's "Double-tap to" hints, the crown and star a people chip reads as "Leader, " and "stars ").
   - `ANDROID_ONLY` lists 74 strings iOS doesn't have, each with its reason: words iOS's system controls say for themselves (UIKit's "Back", a confirmation dialog's Cancel, `onDelete`'s Delete, a symbol's own label, Swift Charts' readings), Android's own things (notification channels, Google sign-in, Credits), and iOS's words for iCloud, Siri and Apple Shortcuts reworded for Android, each an owner decision recorded where it was made (M12e, M12o, M13c, M13e, M14d).
2. **A format argument that isn't numbered** (`%d`): plurals included, so a translation can reorder them. 15 plurals were renumbered (`%1$d`).
3. **A piece meant to be joined to another**: a string starting or ending with a space, or starting with "·" or ",". Home's row lines were three such suffixes (`" · 2 yours"`, `" · with Aleesha"`, `" · shared"`) added to a count; each part is now a whole phrase and `home_row_join` ("%1$s · %2$s") sets the separator between two, so a translation can order them; the line reads as before ("1 to get · with Aleesha · 2 yours"). Allowed: texts iOS sets as views of their own beside another, the gap or separator in the text (`SET_BESIDE_ANOTHER`: Ledger's "Suggested: ", Analytics' "· Tesco" and "· Every 7 days", an item row's "· Due Fri" and "· 💬 note").
4. **A count that isn't pluralised or marked as one iOS doesn't pluralise.** A `<string>` with `%1$d` before a word needs `tools:ignore="PluralsCandidate"` (with iOS's reason in its comment: "1 of 1 items", "Check Off 1 Items" are iOS's own); `plurals` are used exactly where iOS varies the noun with the count (31). Each `<plurals>` has `one` and `other` with the same arguments.
5. **`translatable="false"`** on strings with nothing to translate (emoji, digits, dashes, the brand alone, the API key's shape), and only those: 14 strings. A placeholder "0.00" stays as iOS writes it in every region.

**Text left in Kotlin.** `no screen sets its words in Kotlin` scans the Android modules (`:app`, `:widget`, `:core:designsystem`, `:core:platform`, `:feature:*`) for a literal with letters given to `Text`/`BasicText`, `contentDescription`, `stateDescription`, `onClickLabel`, `paneTitle` or a `CustomAccessibilityAction`. The audit moved the last ones into strings: an item row's "· {due}" and "💬 {note}" (ViewsComponentsItemRow.swift:167, :181) and a people chip's "Leader, " and "stars " (ViewsListDetailView.swift:2093).

**Text the JVM modules build.** As iOS writes these in Swift, the JVM modules write them in Kotlin; they stay English with the app and would move to string resources (or the modules return keys and arguments) when a second language comes:

| Module | What | Note |
|---|---|---|
| `:core:model` | aisle categories' and units' display names ("Produce", "Dairy & Eggs"), list types, accent colour names, trip types, project types, link roles and suggested project tasks, loyalty templates, nutrition labels | the raw values (`produce`) are what's stored and synced, never the display names |
| `:core:catalog` | the 335-item catalog, 36 list kinds, suggestion bank, seasonal chips, packing items | item names become user data once added |
| `:core:features-logic` | due dates ("Due Fri, 18:00", "Overdue · Mon, 18:00"), countdowns, quantities ("6 each"), V2 recipe amounts ("about 1 tbsp", "(optional)"), packing lists (`Travel.kt`), shopping notices, analytics captions, basket and style gallery samples, a cooking timer's alert (`CookAlertText`), why something is likely at home (`AtHome.kt`, `Pantry.detail`), trip text (`TripText.kt`: "Day 2 · Sun 2 Jun", plan labels, "1 h 30 min free", "Overlaps …", "Now · … · until 12:00", "Moved 2 plans to Ideas"), CSV headers | CSV headers stay fixed: they're a file format |
| `:core:data` | App Actions' replies (`AppIntents.kt`), activity feed entries ("added Milk"), undo and sharing errors | the feed sets the name and the entry side by side, as iOS's HStack does |
| `:core:network` | server and sign-in errors shown in alerts, project link and recipe sharing refusals, the choices of what a plan's members may read | |

## 3. Right to left

Nothing ships right to left (iOS has no right-to-left language either), but the layouts are kept mirror-ready, and the ar-XB screenshots (§4) show each main screen mirrored. Found and fixed:

- **Icons.** No drawable mirrored. The symbols that point the way a line reads, or stand for lines of text, now do (`android:autoMirrored`, `tools/generate_icons.py`'s `MIRRORED`), as Material mirrors its own: the disclosure chevron, undo, bulleted lists and checklists, open-in and sign-out arrows, a running figure, the question mark, books and a branch (16 SF names, 15 drawables). Carts, clocks, charts, up-and-down arrows and everything else stay as drawn (`RightToLeftComponentsTest` checks the list). iOS draws `chevron.right` and `arrow.uturn.left`, which SF Symbols keeps as drawn; its semantic names (`chevron.forward`, `arrow.uturn.backward`) turn round, which iOS would want if it ships a right-to-left language (**owner note**).
- **AI Shortcuts Pack's disclosure chevron** turned up, not down, when open right to left (it is drawn mirrored): it now turns the other way.
- **Swipe rows.** Home's and the lists' swipe actions moved the row the wrong way right to left (the offset was mirrored twice, so the start side's buttons were covered); shopping mode's swipe collected on a swipe to the right whatever the direction, the row moving against the finger. Both now mirror: the start-side actions open from the right, a shopping row collects on a swipe towards its end (the left) and follows the finger.
- **Analytics' section picker** scrolled the chosen section out of view right to left (it measured the chips from the left, where the scroll counts from the start); it now measures from the start.
- **Sheets' bars** (iteration 115, found in Scan List on the emulator in ar-XB): seven modules' bars placed Cancel and Done from the left whatever the direction (custom layouts with `place`), so right to left Cancel stayed on the left and Done on the right, where UIKit swaps them; `RightToLeftScreensTest`'s Item Details and Settings had recorded it. Every custom layout now places by the direction (`placeRelative`): the bars, Share Out's segmented control (its thumb would have sat under the wrong option) and card grid, a list's avatars, Settings' Default List Type row and the style swatches' rows. `RightToLeftSourcesTest` fails on any `place(` in the Android modules, and `RightToLeftBarsTest` checks the bars in ar-XB.
- Checked and fine: start/end padding everywhere (no `absolutePadding`, `absoluteOffset` or left/right alignment in the app), switches, steppers, progress bars, the tab bar, sheets, chips' seasonal dots, the kind picker's scroll.

Not changed, for a right-to-left translation later: counts drawn from Kotlin string templates (Home's row counts) use Latin digits where a string's `%1$d` uses the locale's (Arabic-Indic in ar-XB; never on a shipped build, whose locale is English); the analytics donut keeps iOS's clockwise order.

## 4. Pseudo-locales

Every module's debug build has `isPseudoLocalesEnabled` (build-logic's `AndroidConventions`): **en-XA** ("[Ļîšţš one]", accented and longer) and **ar-XB** (right to left, each word reversed), made from the English strings at build time. Release builds never include them. On a device or emulator, turn on Developer options, then add "English (XA)" or "Arabic (XB)" in Settings ▸ System ▸ Languages.

`RightToLeftScreensTest` (`:app`, on the app's Hilt graph) opens the main screens in ar-XB and records them in `app/src/test/screenshots/rtl/`: Home, a list, Item Details, Settings, shopping mode and Analytics (Categories). Words the strings didn't make (list and item names, aisle names, catalog chips) show unreversed, which is how a string left in code would show; the JVM modules' text (§2) is the only such text.

## 5. Formats

Dates, numbers and money follow the app's locale (§1) wherever iOS follows `Locale.current`, and stay fixed where iOS fixes them:

| | iOS | Android |
|---|---|---|
| Amounts (`asCurrency`), quantities, list ages ("1 hr ago"), dates ("30 Oct 2026"), the Analytics charts' months, CSV summary months | `Locale.current` | the app's locale (`Locale.getDefault()` / `LocalConfiguration`) |
| A currency's decimals | `en_US_POSIX` (UtilitiesCurrency.swift:86) | `Currency.defaultFractionDigits` |
| CSV dates, receipts' and the server's timestamps | `en_US_POSIX` (ServicesExportService.swift:151, ServicesSupabaseManager.swift:436) | `Locale.ROOT` / ISO |
| Receipt dates read by OCR and the AI | `en_GB` (ServicesReceiptScannerService.swift:147, ServicesClaudeReceiptService.swift:203) | `Locale.UK` (`ReceiptParser`) |
| Countdowns ("1d 2h 03m"), analytics percentages, nutrition figures | `String(format:)`, not localised | `Locale.ROOT`, `AnalyticsText.fixed` |
| The schedule's weekday initials | fixed English array (ViewsListScheduleSheet.swift:17) | `schedule_weekdays` |
| Typed amounts | `Locale.current.decimalSeparator` (ViewsItemDetailSheet.swift:176) | the app's locale's |

`AppLocaleTest` pins what the app's locale formats, on the JDK and on ART: "30 Oct 2026" and "1.234,5" for a German phone, its amounts in "1.234,50" with the currency's symbol, "1,234.5" and "Oct" for an Arabic one, "£1,234.50" in Britain.

**Amounts take the locale's own separators.** On ART, English with a European region keeps English's "." in its money symbols while its numbers use the region's (en-DE: `DecimalFormatSymbols` decimal ",", monetary decimal "."), so `NumberFormat.getCurrencyInstance` wrote "£57.82" on the emulator set to German, beside quantities in "2,5 kg" and a price field that reads "2,50"; the JDK and Apple write "57,82 £". `CurrencyFormat.string` now writes the amount with the locale's number format, between the currency format's prefix and suffix for its sign: "£57,82" on ART, "57,82 £" on the JDK. Where the symbol goes still follows each platform's data, which differ: for en-DE ART puts it first, the JDK and Apple last; for en-FR ART and Apple write "£57,82" alike. Dates differ the same way: Apple writes en_DE's medium date "30. Oct 2026" and en_EG's "30 Oct 2026", Android "30 Oct 2026" and "Oct 30, 2026" (checked with macOS 26's Foundation, which has iOS 26's data).

## 6. On a device (iteration 115)

Checked on the API 37 emulator, the debug-signed release build, with `adb shell cmd locale set-device-locale`:

- **German** (`de-DE`): English throughout, Home's Buy Again "From Tesco · 27 Oct 2026", Item Details' "Created 9 May 2026 at 0:59", Analytics' "£57,82" (after the fix in §5; "£57.82" before).
- **French** (`fr-FR`), changed **while the app was open** on Item Details: the Activity came back with the sheet still open, English, "27 Oct 2026", amounts "£57,82" (as Apple's en_FR writes them).
- **Arabic** (`ar-EG`): left to right, English and Latin digits, while the system's status bar mirrored; "Oct 27, 2026", "£57.82".
- **The pseudo-locales** on the debug build, set the same way (Developer options aren't needed for the shell's command): en-XA accented and bracketed, list names as typed; ar-XB mirrored, each word reversed, the chevrons and back arrow pointing the other way, the words §2's JVM modules build left as written (aisles, chips, a list's "items 4"), as `RightToLeftScreensTest`'s images show. TalkBack read ar-XB's words. Scan List's Cancel stayed on the left: the sheets' bars, fixed in §3 (`rtl/item-details.png` and `rtl/settings.png` re-recorded, Done now on the left).
- **`:compat:device`** ran `AppLocaleTest` on ART: its pinned "1.234,50" for German euros failed ("€1,234.50"), the finding above; with the fix all 1343 JVM-module tests pass on ART.

Not checked on a device: an Android 14 regional preference (`-u-fw-mon`), which the shell can't set with `set-device-locale`.

## 7. Balances, bills and payments (M8)

Most of M8's sentences are built in code, not kept in `strings.xml` (T10's deviation, as the iOS sentences are built in `UtilitiesBalanceText.swift`, `UtilitiesBalancePending.swift`, `UtilitiesBalances.swift` and `UtilitiesExpenseForm.swift`). They are English literals in `core/features-logic` (`BalanceText.kt`, `BalancePending.kt` with `PaymentRows`, `Balances.kt`, `ExpenseForm.kt`, `SettleUpForm.kt`, `Recurrence.kt`, `PaymentLinks.kt`), each citing its Swift line, and pinned against the Swift by `BalanceTextSourcesTest` (`:app`) and `BalanceSourcesTest` (`feature/bills`). A translation would move them into resources with their numbers and plurals; that is not done (the app is English only, §1). The sentences, as shown:

- **Balances:** "You owe Sam £10.00", "Sam owes you £10.00", "Sam owes Alex £10.00"; "You're owed £20.00", "You owe £10.00", "You're all settled up"; "In total you're owed ≈ £27.99", "In total you're even"; "≈ £8.36" and, read aloud, "about £8.36"; "Left the list"; "Everyone's settled up."; "Former members owe you £7.00", "You owe former members £7.00"; "Their accounts were deleted, so this can't be settled in ClearList."; "£5.00 still unclaimed isn't counted."; "One bill has no payer, so it isn't counted." and "3 bills have no payer, so they aren't counted."; "You paid Sam £23.40", "Sam paid you £23.40"; "Settled together as £27.99"; "Rates from the European Central Bank, 12 Nov 2026"; "No exchange rate for AED, KWD."; "Calculated from the receipts; check before paying."
- **Waiting to Be Confirmed:** "£23.40 sent, waiting for Sam to confirm"; "Settled up as £27.99, waiting for Sam to confirm"; "Confirm it once the money has arrived." / "Confirm it if that's right."; "Tell Alex you haven't received it?" / "Tell Alex you're not settled up?"; the buttons "I haven't received it" (or "Not Yet") and "I Haven't Received It" (or "Not Settled").
- **Settle Everything switch (§9.9):** its state, then the total: "On, Total £27.99" and "Off, Total £27.99" (`BalanceText.convertValue`, iOS `convertValue`). The text is built, so it is not in `strings.xml`.
- **Alert titles built beyond design §9.6** (iOS-only texts Android copies from the Swift, in `strings.xml` with their Swift line cited): "Couldn't Save This Expense", "Couldn't Change This Recurring Bill", "Couldn't Save This Recurring Bill", "Bills Aren't Available".

Each of these is checked against its Swift source by the tests named above, and a change to the wording changes both platforms or neither (to confirm: the list is the M8 set at the 14 November review, not an audit of every M8 literal).

## 8. Grocery splits and "I didn't have any" (holiday M9.9 and M9.10)

The words are in `strings.xml` with their Swift source cited, as the rest: receipts 8 (the offer, "This receipt is already split.", Open Split, OK, Not Now), analytics 5 (Split This Receipt, Split With, the already-split alert), bills 13 in `strings_grocery_split.xml` (matching, Who Had What, the matched and offline footers, the assignment words) and the None strings in `feature/bills` `strings.xml`. The English is the iOS text, and `StringResourcesTest` checks it. `StringResourcesTest` has one decision for this work: `bill_assign_hint` is "choose who had it", a hint after TalkBack's "Double-tap to". The form's assignment (one, two or shared) is a sealed value that `WhoHadWhat.kt` turns into words from `strings.xml` (iOS builds the words in the form); no Kotlin holds English text for it.

Android names that differ from design M9d §2.6 (the words are iOS's, verbatim): `bill_none` (None), `bill_none_mine` (I Didn't Have Any), `bill_none_theirs` (`%1$s Didn't Have Any`), `bill_none_undo` (Undo Didn't Have Any), `bill_had_none_caption` (Didn't have any: `%1$s`), `bill_nobody_had_this` (Nobody had this), `bill_line_none_mine` (You didn't have any), `bill_line_none_theirs` (`%1$s didn't have any`), `bill_split_rest_message_leaving_out` (the leaving-out sentence) and `bill_split_rest_stays` (`%1$s that nobody had stays unclaimed.`). `bill_share_among_had_none` ("Didn't have any") is as designed. The M9.9 names follow §1.8, plus `bill_split_open`, `bill_split_already` and `bill_split_already_ok` (the bills screen's copy of the already-split alert).

The "I Didn't Have Any" wording is the spoken label of the None capsule as well: Voice Access answers to it, because Compose has no input-label API (iOS adds "None" as an input label; see `docs/IOS_RECOMMENDED_CHANGES.md` and the inventory §6).
