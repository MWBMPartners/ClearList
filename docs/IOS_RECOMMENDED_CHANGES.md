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

## 2. Better behaviour Android already has (bring iOS in line)

| # | What iOS does now | What Android does | Why it's better | Details |
|---|---|---|---|---|
| 2.1 | A new Apple Watch opens on "Couldn't Sync Changes" before the phone has sent any lists. | A new watch starts quietly with the "open Clearlist on your phone" empty state. | There's no failure to report yet; an error on first launch looks broken. | M13d |
| 2.2 | Tapping a notification while Settings is open pushes the list *under* the Settings sheet, which stays up until closed. New List does go away. | Every notification tap closes whatever sheet is up and shows the list. | The tap is a request to see that list; leaving Settings on top hides it, and the two sheets behave differently. | iteration 108 (under M12i) |
| 2.3 | About has no Privacy Policy row. | Settings ▸ About ▸ Privacy Policy opens `/privacy`. | Play requires it, and App Review guideline 5.1.1(i) asks for an easily reached policy link too. | M14d |
| 2.4 | Scan List's Select All / Deselect All is only its 13-point text in the section header, well under the 44-point minimum touch target. | Select All has a full 48 dp target. | Easier to hit, and meets Apple's own 44-point guideline. | M12q |
| 2.5 | Most text uses `Font.app(size:)`, which ignores Dynamic Type, so people who set large text get almost no enlargement. | Text grows with the system font size, and fits at its largest (2.0). | Large-text users can read the app; this is an accessibility gap, not just polish. | M14a, iteration 115 |
| 2.6 | Item Details' "Details", "Notes" and "Info" headers (ViewsItemDetailSheet.swift:600-607) and the Collected toggle (ViewsListDetailView.swift:1681-1693) aren't marked as headers. | They're headings, so screen-reader heading navigation reaches them. | Add `.accessibilityAddTraits(.isHeader)` so VoiceOver's headings rotor finds them. | iteration 115 |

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

## 4. iOS project setup

| # | Item | Details |
|---|---|---|
| 4.1 | Neither app nor the website has a terms page. Add one to all three, or link none. | M14d |
| 4.2 | Several symbols use fixed directions (`chevron.right`, `arrow.uturn.left`). Their semantic names (`chevron.forward`, `arrow.uturn.backward`) mirror automatically if a right-to-left language is ever added. Low priority while iOS is English only. | M14b |

## Not recommended

- **Speech that stops after a pause:** Android's speech recogniser ends a session after a pause, where iOS listens until the mic is tapped. iOS's behaviour is the better one; Android is limited by its recogniser.
- **Shared-list alerts grouped by list:** iOS groups them, Android can't yet. Matching it needs a backend change (`list-notify` sending data-only messages), not an iOS change.
