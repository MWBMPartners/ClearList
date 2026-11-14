# iOS changes recommended by the Android port

Building the Android app feature by feature against the iOS app found places where iOS has a bug, or where Android ended up behaving better. This list keeps the ones worth changing on iOS. The Android side copies iOS by default, so a change here usually means changing both apps together.

Each entry names the Android STATUS task (`android/STATUS.md`) that has the details and the iOS file references.

## 1. Security and bugs (fix these)

| # | What iOS does now | Change | Android | Details |
|---|---|---|---|---|
| 1.1 | `RecipeImportService.isPublicHost` checks the host *name*. An IPv4-mapped IPv6 host such as `[::ffff:127.0.0.1]`, or a name that resolves to a private address, gets through. That is an SSRF gap in recipe import. | Check the *resolved* addresses on every redirect hop before connecting, as Android's `RecipePageFetcher` does. | Fixed | STATUS M7h follow-up, M12k |
| 1.2 | A list's reset notices and reminders aren't cancelled when the list is archived or deleted. The reconcile pass skips archived lists, so the notifications still arrive. | Cancel them when a list is archived or deleted. | Cancels them | M12n |
| 1.3 | The Retry Account Deletion label is the same colour as its capsule in the Ledger and Tint styles, so it can't be read. | Use the fill's contrasting ink for the label in those styles. | Readable | M12e |
| 1.4 | The receipt view hangs at its foot in the Tint style. | Find and fix the hang. | Not affected | M11a |
| 1.5 | Nothing opens the Basket Tracker until a basket exists. The Overview card only shows once there is one, so nobody can create their first basket (only the debug gallery reaches it). | Show the card, or another way in, with no baskets. | Same as iOS for now | M11f |
| 1.6 | Arrival alerts are identified by store *name*, so two stores with the same name share one alert. | Identify them by the store's id. | Same as iOS for now | M12i |
| 1.7 | An arrival alert can name a list this account can't see, and tapping it opens nothing. | Only link lists the account can open, or fall back to Home. | Same as iOS for now | M12i |
| 1.8 | The Linked List picker for a store also offers grocery templates. | Offer real lists only. | Same as iOS for now | M12i |
| 1.9 | The "Checked off" reply from Siri has a double space ("Checked off  Bread.") when the item has no emoji. | Drop the space with the emoji. | Same as iOS (word for word) | M13c |
| 1.10 | Several Siri replies don't handle a count of one: "You have 1 items left on your grocery list." (AppIntentsGroceryCountIntent.swift:29, :34; AppIntentsReadGroceryListIntent.swift:32; AppIntentsReadListIntent.swift:33, :36; AppIntentsGetListSummaryIntent.swift:32; AppIntentsCreateListIntent.swift:36). Only Add to Grocery List and Add Items to List get one right. | Use "1 item" for one, in every reply. | Same as iOS (word for word); seen on the emulator | iteration 113 |
| 1.11 | On Scan List's "No Text Found", the Try Again label is unreadable in Ledger: black on black in light mode, white on white in dark (ViewsOCRScanSheet.swift:218-220), as 1.3. | Use the fill's contrasting ink. | Readable | M12q |
| 1.12 | Scan Receipt shows on a grocery *template* (ViewsListDetailView.swift:992-996), and the review then checks off the template's items (ViewsReceiptReviewView.swift:753-757). | Hide Scan Receipt on templates. | Same as iOS for now | parity audit |
| 1.13 | On a view-only copy the checkbox still bounces, plays its haptic and shows confetti (ViewsComponentsItemRow.swift:256-267, before the guard at ViewsListDetailView.swift:1388). | Check the guard before the animation and haptic. | Same as iOS for now | parity audit |
| 1.14 | "Couldn't change alerts…" plays the *success* haptic (ViewsListDetailView.swift:1428 → `showTemplateToast`, :1071). | Play the error haptic. | Same as iOS for now | parity audit |
| 1.15 | A shake with nothing to suggest still plays the haptic and starts the cooldown (ViewsListDetailView.swift:1625-1646). | Do nothing when there's nothing to suggest. | Same as iOS for now | parity audit |
| 1.16 | Export's From date can be set after To, which exports nothing (ViewsExportSheet.swift:110-114). | Keep From ≤ To (limit each picker by the other). | Same as iOS for now | parity audit |
| 1.17 | Loyalty Cards' Save and Household's Add accept a name of only spaces (ViewsLoyaltyCardsView.swift:285, ViewsHouseholdView.swift:267). | Trim before the empty check. | Same as iOS for now | parity audit |
| 1.18 | Add Loyalty Card's Custom keeps the last template's colour and barcode format (ViewsLoyaltyCardsView.swift:211-219). | Reset them when Custom is chosen. | Same as iOS for now | parity audit |
| 1.19 | A receipt with no lines saves as fully verified, because `allSatisfy` on an empty list is true (ViewsReceiptReviewView.swift:621). | Treat an empty receipt as unverified. | Same as iOS for now | parity audit |
| 1.20 | Shopping under a person filter counts the filtered rows over the whole list's total (ViewsShoppingModeView.swift:170-174, :198-199). | Count both from the same rows. | Same as iOS for now | parity audit |
| 1.21 | Clearing the Anthropic key shows "Saved ✓" (ViewsSettingsView.swift:616-617), and its 2 s timer isn't cancelled (:657). | Say "Cleared" (or nothing), and restart the timer on each save. | Restarts the timer | parity audit |
| 1.22 | "Add 1 Items to {list}" in Import Recipe (ViewsRecipeImportSheet.swift:200). | "Add 1 Item". | Same as iOS for now | parity audit |
| 1.23 | The phone's alert for a refused Watch tick says "Reopen this action and try again" (UtilitiesAppGroup.swift:349, ContentView.swift:206-212), which makes no sense on the phone. | Word it for the Watch ("Try again on your Watch"). | Same as iOS for now | parity audit |
| 1.24 | The echo rule's comments still say a bill row's `updated_at` is `now()`, the transaction's start, with a "known limit" that overlapping writes can commit out of stamp order (ServicesSharedBills.swift:159-160, :245-247). Since 7397ad08 every bill guard stamps with `clock_timestamp()` under the row lock, so one row's stamps follow commit order and the limit is gone. | Update the comments. | Comments say `clock_timestamp()` | M7 sync fix |
| 1.25 | `forget(listIDs:)` leaves a pull the echo rule requested for the list (`pullsRequested`, ServicesSharedBills.swift:1358-1366, :1578-1591): if it hasn't started yet, it pulls the forgotten list again and writes its (empty) cache file back. | Drop the forgotten lists from `pullsRequested` too, or skip a forgotten list when the requested pull starts. | Same as iOS for now | M7 sync fix |
| 1.26 | `flush()` clears `flushTask` whenever a run ends, its own or not (ServicesSharedBills.swift:969-972, ServicesSharedVotes.swift:258-261). A run cancelled by an account transition that ends after the next run started clears that run's handle, so a third flush can run beside it and send the same op twice (harmless for a vote, which is an absolute value; a bill op is idempotent too, but it's two requests and two replies to order). | Clear it only when it's still the run's own task. | Clears only its own job (`if (flushJob === job)`, SharedBills.kt:1431, SharedVotes.kt:405) | M9c review (T14) |
| 1.27 | The 413 PDF-too-long retry (`ServicesBookingImportService.swift:202`) keys on the exact server text "This PDF is too long to read in one scan." (`booking-scan.ts:26`), and nothing checks the two against each other. | Key on the status and an error code the server sends, or pin the text in a test on both sides. | Keys on the exact text too (same gap, open) | M9b T8 #9 |
| 1.28 | After the server's 413 retry the review never says only page 1 was read (`read.firstPageOnly` is shown nowhere in the review phase, `ViewsBookingReviewView.swift`). | Show the sheet's "only its first page" line in the review as well. Needs a new string on both apps. | Same gap (open) | M9b T8 #10 |
| 1.29 | A shared import never sends `tripStart`/`tripEnd` (`BookingImportModel.read`), because the trip is chosen after the read (`rootList` is nil for a shared import until then). | Read the trip first, or send the dates once it's chosen and re-read. | Same gap (open) | M9b T8 #11 |
| 1.30 | A queued booking whose PDF is gone (swept after 7 days, e.g. kept for later) opens an empty import sheet (`BookingImportModel.init`). | Show "This PDF is no longer available" and drop the entry. | Not checked (to confirm) | M9b T8 #12 |
| 1.31 | In the share extension, a PDF whose copy fails (`.failed`, or no URL from the provider) falls back to the item-import form, seeded with the file name, with no message (`ShareViewController.swift` `copyPDF` → `booking.isPDF == false`). | Say the PDF couldn't be read, and offer only Cancel, rather than a text form. | Not checked (to confirm) | M9b T8 #13 |

## 2. Better behaviour Android already has (bring iOS in line)

| # | What iOS does now | What Android does | Why it's better | Details |
|---|---|---|---|---|
| 2.1 | A new Apple Watch opens on "Couldn't Sync Changes" before the phone has sent any lists. | A new watch starts quietly with the "open Clearlist on your phone" empty state. | There's no failure to report yet; an error on first launch looks broken. | M13d |
| 2.2 | Tapping a notification while Settings is open pushes the list *under* the Settings sheet, which stays up until closed. New List does go away. | Every notification tap closes whatever sheet is up and shows the list. | The tap is a request to see that list; leaving Settings on top hides it, and the two sheets behave differently. | iteration 108 (under M12i) |
| 2.3 | About has no Privacy Policy row. | Settings ▸ About ▸ Privacy Policy opens `/privacy`. | Play requires it, and App Review guideline 5.1.1(i) asks for an easily reached policy link too. | M14d |
| 2.4 | Scan List's Select All / Deselect All is only its 13-point text in the section header, well under the 44-point minimum touch target. | Select All has a full 48 dp target. | Easier to hit, and meets Apple's own 44-point guideline. | M12q |
| 2.5 | Most text uses `Font.app(size:)`, which ignores Dynamic Type, so people who set large text get almost no enlargement. | Text grows with the system font size, and fits at its largest (2.0). | Large-text users can read the app; this is an accessibility gap, not just polish. | M14a, iteration 115 |
| 2.6 | Item Details' "Details", "Notes" and "Info" headers (ViewsItemDetailSheet.swift:600-607) and the Collected toggle (ViewsListDetailView.swift:1681-1693) aren't marked as headers. | They're headings, so screen-reader heading navigation reaches them. | Add `.accessibilityAddTraits(.isHeader)` so VoiceOver's headings rotor finds them. | iteration 115 |
| 2.7 | A shake fires under Schedule & Reminders: `isPresentingSomething` (ViewsListDetailView.swift:102-110) leaves that sheet out. | The shake guard counts every sheet. | A suggestion sheet popping over another sheet is confusing. | parity audit |
| 2.8 | `clearlist://addItems` matches list ids only in iOS's upper-case spelling (ContentView.swift:737). | Matches ids in any case. | UUIDs are case-insensitive; the backend writes them lower-case. | parity audit |
| 2.9 | The Receipts tab's camera button has no accessibility label (ViewsReceiptsHistoryView.swift:82-84). | Reads "Scan Receipt". | VoiceOver users hear an unnamed button. | parity audit |
| 2.10 | A checkbox tap plays two haptics (ViewsComponentsItemRow.swift:259 and ViewsListDetailView.swift:1391). | Plays one. | A double buzz feels like an error. | parity audit |
| 2.11 | The Watch's empty state is a plain `VStack` under the large title (WatchHomeView.swift:66-76), so at the largest watch text sizes its words may be cut off (not checked on a watch). | The empty Home scrolls, by touch and by the crown, when large text needs more room. | Large-text watch users can read the whole message. | M13f, iteration 122 |
| 2.12 | The Live Activity changes from "Leave in" to "Time to leave" at leave-by only when the app next runs, or when the system updates it. There is no push, so it can show a stale phase. | The ongoing notification (Android) changes phase at leave-by from the background, with an alarm. | The phase is right at leave-by with the app closed. iOS would need ActivityKit push updates, which means a backend change (`list-notify`). | M9a, design §10 (the Android ongoing notification) |
| 2.13 | A leave reminder whose time has already passed is dropped: nothing is scheduled less than 5 s ahead (`LeaveNotices.minAhead`), so a late plan gets no reminder. | A late leave reminder still goes off, worded "Leave in N min for {plan}" or "Time to leave for {plan}", worked out when it fires (an inexact alarm may fire late). | The person still hears about a plan they must leave for, and the words are true when it fires. (to confirm: whether iOS should send late reminders too, with the same words.) | M9a, design §10 |
| 2.14 | A booking shared from another app waits in the app-group queue until the person opens ClearList; an extension can't open its app. | The share target opens the import screen at once, through the booking inbox (`ShareActivity` `openApp` with `EXTRA_ID`; `MainActivity.onStart` also drains the inbox). | The review is one step from the share sheet, and nothing waits unseen. | M9b D11 |
| 2.15 | Nothing tested that an extras-only probe answer leaves the bills path alone. The bills probe's `onAvailable` (rebind every channel, pull every list) runs only when the bills or balances answer is new; `probeIfNeeded` gets that right, but no test pinned it, so a change could re-run the path unseen. | Pin it: `extrasWaitForTheProbe` counts `onAvailable` on an M7-balances server and on an M8 server, and expects 0. Android's `extras wait for the probe` does this. | Pinned (`SharedBillsExtrasTest`). Fixed on iOS in 473400aa (M9d review). | M9d T15 (Android review #3) |

## 3. Both apps: decide once, change both

| # | Today (both apps) | Recommendation | Details |
|---|---|---|---|
| 3.1 | Switching a list's completion reminder on arms nothing until its time is changed: the default "an hour from now" isn't stored. | Store the default time as soon as the switch is turned on. | M12n |
| 3.2 | Calendar Scanning is on by default, but calendar access is only asked for when the switch is turned *on*. A new install never asks, so nothing is scanned until the person turns it off and on again. | Ask when Home first shows a trip prompt, or default the switch to off. | M12j |
| 3.3 | The AI export writes dates as seconds since 2001 (Apple's reference date). An AI reading the export can take them for 1994-ish Unix times. | Write ISO 8601 dates in the export. | M12o |
| 3.4 | Only the 20 most recently visited stores are watched for arrival, so a newly added store that hasn't been visited may never be watched. | Pick the 20 nearest to the current location, or always include stores added recently. | M12i |
| 3.5 | Loyalty cards have no edit screen, and the screen doesn't brighten when showing the barcode. | Add an edit screen, and raise brightness while a card's code is shown, as wallet apps do. | M12g |
| 3.6 | Adding a store links no list, and swiping a store away deletes it without asking. | Offer the list link while adding, and give delete an undo. | M12i |
| 3.7 | A line Scan List misreads can't be corrected before adding: it has to be added, then renamed. | Let each line be edited in the preview (the model's `name` is already a `var`). | M12q |
| 3.8 | Several colours fall below the 4.5:1 contrast minimum: the placeholder (1.7:1), Item Details' tertiary text (1.7:1), `textTertiary` (3.1:1), white on systemGreen for Done Shopping (2.2:1), half-strength captions (4.0:1). Play's pre-launch report will likely flag them on Android. | Darken them on both apps, or accept the report's warnings. | iteration 115 |
| 3.9 | Item Details' Add Photo shows a camera glyph but opens only the photo library (ViewsItemDetailSheet.swift:125-126, ViewsComponentsImagePicker.swift:14). | Offer Take a Photo too, or use a photo glyph. | parity audit |
| 3.10 | A full swipe on an invite link revokes it with no question and no undo (ViewsShareListSheet.swift:341-355). | Ask first, or offer Undo. | parity audit |
| 3.11 | Combined shopping (several lists at once) has no Tell everyone, Scan Receipt, Save Store Location or "shopping now" (ViewsCombinedShoppingModeView.swift:97-198). | Bring it in line with single-list shopping. | parity audit |
| 3.12 | Any other app on the phone can open `clearlist://addItems` (and, on Android, the shortcut links) to add items, create lists or check items off, limited only by the AI & Automation switches. | Accept links that write only from the system's own surfaces (Siri/Shortcuts, the launcher, Assistant), or ask before writing. | parity audit; Android task M14h |

## 4. iOS project setup

| # | Item | Details |
|---|---|---|
| 4.1 | Neither app nor the website has a terms page. Add one to all three, or link none. | M14d |
| 4.2 | Several symbols use fixed directions (`chevron.right`, `arrow.uturn.left`). Their semantic names (`chevron.forward`, `arrow.uturn.backward`) mirror automatically if a right-to-left language is ever added. Low priority while iOS is English only. | M14b |

## Not recommended

- **Speech that stops after a pause:** Android's speech recogniser ends a session after a pause, where iOS listens until the mic is tapped. iOS's behaviour is the better one; Android is limited by its recogniser.
- **Shared-list alerts grouped by list:** iOS groups them, Android can't yet. Matching it needs a backend change (`list-notify` sending data-only messages), not an iOS change.
