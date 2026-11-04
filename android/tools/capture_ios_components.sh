#!/usr/bin/env bash
# Captures the iOS screens that show the design-system components (item rows and checkboxes, chips, section titles,
# the add bar, header buttons, shopping rows, sheets at their detents) in every style, light and dark, into
# docs/ios-reference/components/, as the reference for Android's component screenshots. Needs Xcode, an iPhone
# simulator, python3 with Pillow.
#
# Like tools/capture_ios_styles.sh it uses only the debug style gallery's launch arguments
# (ios/Clearlist/UtilitiesStyleGallery.swift): `-ClearlistGallery <screen>` seeds the design's lists and opens
# `screen`, `-ClearlistStyle` and `-clearlist.colorScheme` pick the look. Nothing in the iOS code changes.
#   list     "Things to do with the LOML": unchecked rows, chips, add bar, header buttons
#   grocery  "Groceries": checked rows, the Collected section, Start Shopping
#   shopping Groceries in Shopping Mode (the swipe-to-confirm rows)
#   event    the Event sheet at its medium detent ([.medium, .large])
#   newlist  the New List sheet at its 0.68 detent ([.fraction(0.68), .large])
#   more     Groceries' Quick Add More sheet (large, the search field at the foot)
#   archive  the Archive sheet at its medium detent ([.medium, .large]) with the gallery's archived Weekend away
#   item     Item Details on the LOML list's first item, at its medium detent ([.medium, .large])
#   emoji    the Emoji sheet over it, with the system emoji keyboard up
#   signin   the sign-in screen the app opens on when nobody is signed in (`-clearlist.skippedAuth NO`, no gallery)
#   share    the LOML list's Share List sheet signed out ("Sign in to share lists"), saved as share-signin-*
#   combine  Groceries' Start Shopping sheet (iOS `CombineShoppingSheet`; the gallery has no other grocery list to combine)
#   recipe   Groceries' Import Recipe sheet as More opens it (iOS `RecipeImportSheet`), nothing typed
#
# Import Recipe's other states: CLEARLIST_IOS_PATCH=tools/ios_gallery_recipe.patch sets the sheet's state from the
# gallery (`#if DEBUG` only), over Groceries:
#   recipe-error    "example.com/pasta" typed and "No recipe data found on this page." under it
#   recipe-preview  Pesto pasta as if just read (4, Prep: 10m, Cook: 15m; six ingredients, all chosen)
#   recipe-some     four of the six chosen ("4 of 6 selected", Select All, "Add 4 Items to Groceries")
#   recipe-rows     Groceries after adding three of them through the sheet's own add (once; later launches find them
#                   and close the sheet): each row's "Pesto pasta" second line
#
# Shopping mode's other states: CLEARLIST_IOS_PATCH=tools/ios_gallery_shopping.patch adds them the same way:
#   shopping-summary  the summary over shopping mode, as Done Shopping opens it ("3 of 4", Scan Receipt, Finish)
#   shopping-basket   shopping mode with prices, a budget, notes, amounts, Milk's chosen 🥛, a confident learned route
#                     and Show Collected open (the basket total, "Sorted by your usual path"); run it last, as it
#                     leaves the prices in the simulator's store
# Combined shopping: CLEARLIST_IOS_PATCH=tools/ios_gallery_combined.patch adds a second grocery list, Party (Milk,
# Crisps, Lemonade), for these (start from an app with no data, e.g. `xcrun simctl uninstall <udid> com.mwbm.Clearlist`,
# and capture combine-two first: the combined screens collect Crisps):
#   combine-two        the Start Shopping sheet with Party under Combine With, chosen (Start Combined, "Just Groceries")
#   combine-two-large  the same at the large detent: the merge rule and the Summary in view
#   combined           combined shopping mode over Groceries and Party, Milk merged, Crisps collected
#   combined-summary   its summary after Done Shopping ("Shopping Complete!", "From 2 lists")
#
# The sheet's signed-in states need sample data the gallery doesn't have: CLEARLIST_IOS_PATCH=tools/ios_gallery_sharing.patch
# adds them to the debug gallery (`#if DEBUG` / `StyleGallery.screen` only), patching a copy of ios/, never ios/ itself:
#   share-new          the Share List sheet signed in, the list not shared yet (role picker, Share This List)
#   name               the display-name prompt ("What should others call you?") over it, as Share This List opens it
#   share-owner        the shared list's sheet as its owner: two invite links, three members (one online), recent activity
#   share-owner-large  the same at the large detent
#   share-member       the same as an editor member: members, recent activity and Leave List, no invite links
# CLEARLIST_IOS_PATCH=tools/ios_gallery_members.patch instead adds the list screen as a shared copy (signed out, the
# copy is treated as this account's; the alerts permission prompt and the first opens' mic tip are skipped):
#   viewer             the LOML list as the view-only copy Aleesha shared: her in the header, shopping it now
#   revoked            the same copy once access ended (as restored from the Archive): read-only, nobody named
#   activity           an editor's copy with More ▸ Activity open: one entry of each kind, 2 minutes to a week old
#   activity-empty     the same with nothing in the feed yet
#   muted              an editor's copy just after Mute Alerts: "Alerts muted for this list" above the add bar
# CLEARLIST_IOS_PATCH=tools/ios_gallery_assign.patch gives the gallery's Example list out in a household of Sam and Jo
# (no account, so the user is "You"): "Book the hall" yours, "Order the cake" Sam's, "Send invites" Jo's and
# collected, "Balloons" nobody's. Capture these on a simulator of their own (the patch seeds only a fresh store):
#   assign             the Example list: the people filter bar, each row's person button, "Yours" and the names
#   assign-filter      the same showing only Sam's items, his chip chosen
#   assign-item        Item Details on "Order the cake", with "Who's getting it: Sam"
#   assign-home        Home, the Example row's "1 yours"
# The receipt scanner: CLEARLIST_IOS_PATCH=tools/ios_gallery_scanner.patch opens ReceiptScannerView over Analytics
# (signed out; the gallery supplies the allowance, a drawn till receipt, and the camera button the simulator lacks):
#   scanner            "Add Receipt" with "AI scans: 3 of 4 left this month"
#   scanner-limit      the same with "No AI scans left · Resets 1 Nov"
#   scanner-ai         reading with AI: the photo, the sparkles, "Analysing with AI…"
#   scanner-ocr        reading on the device after the AI read failed: the spinner and the fallback banner
#   scanner-empty      "No Items Found"
# The receipt review: CLEARLIST_IOS_PATCH=tools/ios_gallery_review.patch opens the scanner over Analytics on a receipt
# as if just read (Tesco, 28 Oct 2026, Contactless; five lines coming to £10.75 against a read total of £11.50; the
# bananas to check; milk 21% dearer and eggs 12% cheaper than their six-month medians), in British English:
#   review             "Review Receipt" as it opens: Store Details and the items with their price alerts
#   review-edit        the same with the first line's editor open (Name, Qty, Unit Price, Category, Verified, Remove Item)
#   review-bottom      scrolled to the foot: the totals, "Items total … doesn't match" with Add Difference
#   review-fallback    the review after the AI read failed: the fallback banner over Store Details
#   review-checkoff    "Check off grocery items?" as Save Receipt asks it (its count and list set by the patch)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_shareout.patch gives the Example list out as ios_gallery_assign.patch does,
# reseeding the store on every launch (Take Turns and a tick change it); the chores screens make it a to-do list:
#   shareout           More ▸ Share Out Items… as it opens: everyone helping, By Category, claims kept ("Share Out 1 Item")
#   shareout-evenly    the same dealt out Evenly, nobody's items kept ("Share Out 3 Items")
#   shareout-one       Sam and Jo left out: "Choose at least two people." and the button off
#   taketurns          the list just after More ▸ Take Turns, its toast held up
#   chores-done        "Book the hall" ticked: "🌟 You finished all your jobs!" held up
#   chores-done-sam    "Order the cake" ticked: "🌟 Sam finished every job!" held up
# CLEARLIST_IOS_PATCH=tools/ios_gallery_due.patch gives the LOML list due dates and notes, reseeding the store on every
# launch (the dates are relative to now): "The play that goes wrong" due tomorrow at 9, "South African restaurant" at 8
# this morning (overdue), "Thailand" a note, "Titanique" tonight at 19:30 with a note. Capture before 19:30:
#   due                the LOML list: "Due tomorrow, 09:00", "Overdue · today, 08:00" in red, the notes
#   due-item           Item Details on "The play that goes wrong": Due on, "Due by" with its date and time
# CLEARLIST_IOS_PATCH=tools/ios_gallery_event.patch gives the LOML list an event three days from today at 19:00 at
# "Southbank Centre, London", reseeding the store on every launch (the countdown is relative to now; the mic tip is
# skipped):
#   event-card         the LOML list with its event card: the countdown, "Sun 1 Nov at 19:00", the place
#   event-details      the Event sheet on it (medium): Starts, the place, Open in Maps, Remove Event Details
#   event-shared       the list as an editor's copy Aleesha shared, Sam and Jo on it too (signed out, it's treated as
#                      this account's; no alerts prompt): the card's "2 going · 1 maybe"
#   event-rsvp         its Event sheet at the large detent: Who's Coming, Your reply Going, Jo not replied
# CLEARLIST_IOS_PATCH=tools/ios_gallery_buyagain.patch stores receipts beside the gallery's Groceries, replacing them
# on every launch, in British English: Tesco on 28 Oct 2026 (Semi Skimmed Milk, Sourdough Bread, 2 Free Range Eggs,
# Bananas, Mature Cheddar, 3 Greek Yoghurt and a Clubcard Price saving of 50p: £12.80), Sainsbury's on 21 Oct (Whole
# Milk, Penne Pasta, 2 Cherry Tomatoes: £4.45) and Corner Shop on 14 Oct (Butter, Apples: £4.14), all Contactless.
# The lines show as printed (SwiftData keeps them in no order). Home's Buy Again sheet, unless said otherwise:
#   buyagain           at its medium detent ([.medium, .large]): the three receipts, Tesco's five new items ticked
#                      (Bananas is on the list, the saving isn't a product), "Add 5 Items to List"
#   buyagain-large     the same at the large detent
#   buyagain-some      Mature Cheddar and Greek Yoghurt unticked: "Add 3 Items to List"
#   buyagain-added     just after adding (nothing added here): "5 items added" over a grey "Add 0 Items to List"
#   buyagain-receipt   as the receipt detail opens it on the Tesco receipt (no picker), in Groceries' own green
#   buyagain-empty     no receipts: "No Receipts Yet"
#   buyagain-onlist    only a Co-op receipt on 28 Oct of Milk, Sourdough and Eggs: "All items already on list"
#   buyagain-nolist    the receipt detail's "No List to Add To" at its medium detent ([.medium])
# CLEARLIST_IOS_PATCH=tools/ios_gallery_export.patch opens Analytics' Export Data sheet (the dates are a year ago to
# today), in British English:
#   export             as it opens: Date Range, All Receipts, Monthly Summary, Item Prices
#   export-preparing   the "Preparing export..." overlay
#   export-failed      the "Export Failed" alert (a full disk)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_settings_data.patch gives Settings what the gallery lacks, replaced on every
# launch, in British English: three learned routes (Tesco, 8 trips, 92%; Sainsbury's, 4 trips, 67%; corner shop, 3 trips,
# 45%), twelve check-offs on Groceries (and two receipt lines, which aren't counted), AI scans 3 of 4 resetting on
# 1 Nov, and a placeholder personal key (masked, so "Active" shows). Capture with CLEARLIST_IOS_OUT=docs/ios-reference/
# settings, beside the other Settings references:
#   settings-routes    Settings scrolled to Learned Shopping Routes: the three routes and their badges
#   settings-receiptai the same scrolled to Receipt AI: "AI scans", "3 of 4 left this month", "Resets 1 Nov", the key
#   settings-data      the same scrolled to Data: "12 records", "5 lists", iCloud Sync
#   settings-credits   About ▸ Credits pushed
#   settings-clear     "Clear Purchase History?" as the Data row asks it
# ("Reset Learned Route?" hangs off the routes' section, and a Form row's alert can't be raised from the gallery.)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_basket.patch opens the Basket Tracker on the Analytics tab, pushed as the
# overview's Basket Tracker card pushes it, replacing every receipt and basket on every launch, in British English:
# Tesco on 27 Oct 2026 (the ten Weekly Essentials, 2 pasta and a Clubcard Price saving of 50p: £18.24), Sainsbury's on
# 13 Oct (seven lines with Orange Juice: £13.30), Tesco on 15 Sep (£16.04) and Aldi on 18 Aug (£10.24), all
# Contactless; the baskets Weekly Essentials 🛒 (the template's ten items, made 20 Oct) and Party 🎉 (crisps and
# lemonade, which no receipt has, made 1 Oct). A basket's items show in that order (SwiftData keeps them in no order).
# Capture with CLEARLIST_IOS_OUT=docs/ios-reference/analytics, beside the other Analytics references:
#   basket                 the tracker: Weekly Essentials "10 items" £17.79 (each item's newest price), Party "2 items"
#                          with no cost
#   basket-empty           no baskets: "Track Basket Costs" and Create Basket
#   basket-create          the Create Basket sheet as it opens over the tracker, the Quick Start template offered
#   basket-create-template the same after "Use "Weekly Essentials" template": the name, "Items (10)" and ten chips
#   basket-create-search   "mi" in "Search receipt items...": one match, 🥛 Milk (no keyboard)
#   basket-detail          Weekly Essentials' detail at the top, 3M: £11.20, up 9% on 18 Aug's £10.24 (like for like:
#                          the seven items Aldi priced), the chart's four points (£0–£15; 31 Aug to 12 Oct), the items
#                          at Tesco's 27 Oct prices
#   basket-detail-bottom   the same scrolled to the foot: Highlights, "Biggest increase: 🥛 Milk +15%" and "Best saving:
#                          🍚 Rice -16%" (the period's later half, from 22 Sep, against its earlier)
#   basket-detail-trend    Party's detail: "Need more receipts to show trend", its items with "—"
#   basket-delete          the tracker with "Delete "Weekly Essentials"?" up, as the row's swipe action asks it (iOS 26
#                          draws it as a popover with Delete only)
#   basket-overview        the Analytics overview, nothing pushed: This Month, This Year (both relative to today) and
#                          "Basket Tracker, 2 baskets tracked"
# CLEARLIST_IOS_PATCH=tools/ios_gallery_receiptphoto.patch shows Home's receipt-detected banner, in British English.
# Capture it on an app with no receipts (before the Basket Tracker's or Buy Again's screens, or after `xcrun simctl
# uninstall <udid> com.mwbm.Clearlist`), or Home shows a Buy Again card too:
#   receipt-detected       Home with the gallery's lists (as `home` shows them) under "Receipt detected", "Found a
#                          receipt in your photos", Scan and the dismiss button, its thumbnail a drawn till receipt
#                          (the scanner patch's TESCO one, its middle filling the square); no photo scan runs (so no
#                          Photos prompt) and Auto-detect Receipts stays off
# CLEARLIST_IOS_PATCH=tools/ios_gallery_loyalty.patch opens Settings with Loyalty Cards pushed, replacing the cards on
# every launch with four, newest first: Tesco Clubcard (EAN-13 5012345678900, 1 point a pound, 1p a point), Sainsbury's
# Nectar (Code 128 9826300012345678, 0.5p a point), Lidl Plus (QR code 4821773019, no points) and a custom Boots
# Advantage card without a number (4 points a pound), in British English. Capture with CLEARLIST_IOS_OUT=docs/
# ios-reference/loyalty:
#   loyalty                 the four cards
#   loyalty-empty           no cards: "No Loyalty Cards" and Add Card
#   loyalty-add             Add Loyalty Card as it opens: the templates, Custom, Card Details and Points System
#   loyalty-add-tesco       Tesco Clubcard chosen and its number typed
#   loyalty-add-tesco-foot  the same scrolled to the foot (Points System)
#   loyalty-detail-ean13    Tesco's card: the EAN-13 drawn, its number, "1.0 per £1 spent", "1.0p per point"
#   loyalty-detail-code128  Nectar's: the Code 128 Core Image generates, "0.5p per point"
#   loyalty-detail-qr       Lidl Plus's QR code
#   loyalty-detail-none     the custom card: no number, no barcode
#   loyalty-delete          "Delete "Tesco Clubcard"?" as a row's Delete asks it
# CLEARLIST_IOS_PATCH=tools/ios_gallery_household.patch opens Settings with Household pushed, replacing the household on
# every launch with You (since 1 Mar 2026), Sam (👦, Coral, since 14 Jun 2026) and Jo (👩, Indigo, since 2 Sep 2026),
# in British English. Capture with CLEARLIST_IOS_OUT=docs/ios-reference/household:
#   household               the three members, You's capsule, each one's colour
#   household-you           only You, as a new household is
#   household-add           Add Member as it opens: 🧑 and Coral chosen, Add off
#   household-add-chosen    "Grandma" typed, 👵 and Violet chosen
#   household-delete        "Delete "Sam"?" as his row's Delete asks it
# (Both captured with the Mac otherwise idle and CLEARLIST_IOS_SETTLE=10 CLEARLIST_IOS_WARMUP=20: beside a Gradle build
# the push into Settings was missed or the screen still blank when the capture was taken.)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_voice.patch opens Groceries for voice input (the simulator can't dictate):
#   voice                  the mic recording, "Milk, eggs and bread" heard so far (red, mid-pulse)
#   voice-added            "Added 3 items" held up above the add bar
#   voice-tip              the first opens' "Tip: Tap [mic] to add multiple items at once" under the add bar
#   voice-denied           "Microphone Access Required" over the list
# CLEARLIST_IOS_PATCH=tools/ios_gallery_ocr.patch opens Groceries' Scan List (the add bar's Scan text with camera, iOS
# `OCRScanSheet`), the camera button forced on as the simulator has none; the preview's lines are parsed by the sheet's
# own `parseItems` from a shopping list as if just read, milk's emoji 🥛 saved first (it stays in the simulator's store):
#   ocr                    "Scan a List": Take a Photo and Choose from Library
#   ocr-reading            "Reading text…"
#   ocr-preview            "6 items found", Deselect All, every line chosen, "Add 6 Items"
#   ocr-some               only Milk chosen: Select All, "Add 1 Item"
#   ocr-none               none chosen: "Select Items to Add"
#   ocr-notext             "No Text Found" and Try Again
# CLEARLIST_IOS_PATCH=tools/ios_gallery_shake.patch shakes Groceries (calls its `handleShake`), its purchase history and
# the shake's cooldown and dismissals replaced on every launch:
#   shake                  "Forgotten something?" from purchase history (coffee 5 times this week, yoghurt 4, pasta 3,
#                          apples 2)
#   shake-common           no history: the commonly forgotten not on Groceries
#   shake-added            the first two chips added: "Done · 2 added"
# CLEARLIST_IOS_PATCH=tools/ios_gallery_schedule.patch sets the LOML list's schedule on every launch before More ▸
# Schedule & Reminders opens (`schedule` itself needs no patch), in British English:
#   schedule               nothing set: Repeat Off, Remind me to finish off
#   schedule-weekly        resetting weekly on Mondays at 08:00, reminding at 07:30, with both footers
#   schedule-once          a one-time reminder on 2 Nov 2026 at 18:00
#   schedule-shared        as a member of a shared list sees it: no Recurring reset, the owner-only footnote
# (On a freshly erased simulator, let it sit booted for a couple of minutes first: a system notification banner
# shows over the first launches.)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_stores.patch opens Settings with Store Locations pushed, replacing the stores on
# every launch with Tesco Extra (linked to Groceries, visited 2 h 30 min before the launch), Sainsbury's Local (no list,
# visited 3 days 4 h before) and Corner Shop (linked to a list that doesn't exist, never visited), in British English.
# Location access is the gallery's, whatever the simulator's. Capture with CLEARLIST_IOS_OUT=docs/ios-reference/stores:
#   stores                 Always: the three stores, no banner ("2 hrs, 30 min", "3 days, 4 hrs"; Linked List Groceries,
#                          None and "Unavailable list")
#   stores-required        not asked yet: "Location Access Required" and Enable Location above them
#   stores-alerts-off      While Using: "Arrival Alerts Off" and Turn On Arrival Alerts above them
#   stores-empty           no stores: "No saved stores"
#   stores-add             "Add Store" as the + button raises it, nothing typed (the keyboard up)
#   stores-denied          denied: "Location Unavailable" with the denied message, as Enable Location raises it then
# and, with the default CLEARLIST_IOS_OUT:
#   save-store             Groceries' shopping summary ("3 of 4") with "Save Store Location?" over it, as Finish raises
#                          it (nothing typed, Save off; no location fix needed)
# (The gallery pushes the page and only then fills it: pushed straight from the gallery, its filtered list query kept it
# from showing. A tap on the Store Locations row isn't affected.)
# CLEARLIST_IOS_PATCH=tools/ios_gallery_travel.patch shows travel detection, in British English. Home with the gallery's
# lists under one pending trip, replaced on every launch (capture it on an app with no receipts, as receipt-detected, or
# a Buy Again card shows above it):
#   trip                   "Trip to Lisbon detected!", "12 Nov 2026 – 16 Nov 2026 · City", Create Packing List
# and, with CLEARLIST_IOS_OUT=docs/ios-reference/settings, calendar access treated as granted and Calendar Scanning on:
#   settings-travel        Settings scrolled to Travel: Calendar Scanning, Scan Calendar Now enabled
#   settings-travel-scan   the same with "Calendar Scan Complete" up: "Found 1 new upcoming trip."
# CLEARLIST_IOS_PATCH=tools/ios_gallery_account.patch draws Settings ▸ Account as a signed-in account sees it (nobody
# is signed in: the section is forced signed in, the display name field holds "Xavier", a pending deletion is the
# gallery's), in British English. Capture with CLEARLIST_IOS_OUT=docs/ios-reference/settings:
#   settings-account          the account section: Back Up Unassigned Personal Lists, Sign Out, Delete Account
#   settings-account-pending  the same with a deletion pending: Sign Out off, Resume Account Deletion and its note
#   settings-delete-confirm   "Delete your Clearlist account permanently?" as Delete Account asks it
#   settings-delete           the Delete Account sheet as it opens (Sign in with Apple's Continue)
#   settings-delete-deleting  the same while the request is sent ("Deleting account…")
#   settings-delete-pending   the sheet with a deletion pending (Retry Account Deletion and its note)
#   settings-delete-error     the same after a retry failed (the server's message in red)
#   settings-backup           "Back up unassigned personal lists?" as Back Up Unassigned Personal Lists asks it
# CLEARLIST_IOS_PATCH=tools/ios_gallery_ai.patch draws AI & Automation's screens as with it on (the hints read the
# switch from the gallery; nothing is stored), in British English. The Settings ones go in CLEARLIST_IOS_OUT=docs/
# ios-reference/settings, hint-list in components and hint-analytics in analytics:
#   settings-aishortcuts       Settings with AI Shortcuts Pack pushed, at the top
#   settings-aishortcuts-open  the same with AI Meal Planner's "How to set up" open
#   settings-aishortcuts-end   the same at its foot (Budget Check)
#   hint-list                  the LOML list with its AI hint under the header (as after its first five opens: no mic tip)
#   hint-analytics             the Analytics tab with its AI hint (no receipts)
# (The two patches touch the same files: to capture both in one build, apply them in turn to one copy of ios/, adding
# AIGallery's case to Home's switch by hand, and pass it as CLEARLIST_IOS_DIR.)
#
# Usage: tools/capture_ios_components.sh [simulator UDID] [screen …]   (default: iPhone 17 Pro, the first ten screens)
# CLEARLIST_IOS_DIR builds another copy of ios/ (e.g. `git archive HEAD ios` when the working tree's won't build).
# CLEARLIST_IOS_OUT writes the images elsewhere (default docs/ios-reference/components; relative to android/).
set -euo pipefail

android="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
ios="${CLEARLIST_IOS_DIR:-$android/../ios}"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
udid="${1:-$(xcrun simctl list devices available | sed -n 's/^ *iPhone 17 Pro (\([0-9A-F-]*\)).*/\1/p' | head -1)}"
shift || true
screens=("$@")
[ ${#screens[@]} -gt 0 ] || screens=(list grocery shopping event newlist more archive item emoji signin)
out="${CLEARLIST_IOS_OUT:-$android/docs/ios-reference/components}"
# A relative CLEARLIST_IOS_OUT is under android/.
case "$out" in /*) ;; *) out="$android/$out" ;; esac
mkdir -p "$out"
if [ -n "${CLEARLIST_IOS_PATCH:-}" ]; then
  # Patched in a copy, so the checkout's ios/ (and anything uncommitted in it) is never touched.
  patch_file="$(cd "$(dirname "$CLEARLIST_IOS_PATCH")" && pwd)/$(basename "$CLEARLIST_IOS_PATCH")"
  cp -R "$ios" "$work/ios"
  patch -p2 -s -d "$work/ios" < "$patch_file"
  ios="$work/ios"
fi

xcodebuild -jobs 2 -project "$ios/Clearlist.xcodeproj" -scheme Clearlist -configuration Debug \
  -destination "platform=iOS Simulator,id=$udid" -derivedDataPath "$work/dd" build \
  CODE_SIGN_IDENTITY=- CODE_SIGNING_ALLOWED=YES > "$work/build.log"

xcrun simctl boot "$udid" 2> /dev/null || true
xcrun simctl bootstatus "$udid" -b > /dev/null
xcrun simctl status_bar "$udid" override --time 9:41 --dataNetwork wifi --wifiBars 3 --cellularBars 4 \
  --batteryState charged --batteryLevel 100
xcrun simctl install "$udid" "$work/dd/Build/Products/Debug-iphonesimulator/Clearlist.app"
# The first launch after an install can take longer than a capture waits (its screen came out blank, or a page Settings
# pushes from the gallery wasn't pushed yet): with CLEARLIST_IOS_WARMUP=<seconds> the first screen is opened once and
# left that long before the captures start.
if [ -n "${CLEARLIST_IOS_WARMUP:-}" ]; then
  xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist -clearlist.skippedAuth YES \
    -ClearlistGallery "${screens[0]}" > /dev/null
  sleep "$CLEARLIST_IOS_WARMUP"
fi

for screen in "${screens[@]}"; do
  for style in native ledger tint soft compact; do
    for mode in light dark; do
      if [ "$screen" = signin ]; then
        opens=(-clearlist.skippedAuth NO)
      else
        opens=(-clearlist.skippedAuth YES -ClearlistGallery "$screen")
      fi
      # Dates and money in the review, Buy Again, Export, Settings, the Basket Tracker and the receipt-detected banner read
      # as in Britain, as the Android screenshots are taken.
      case "$screen" in
        review*|buyagain*|export*|settings-*|basket*|receipt-detected|schedule*|stores*|save-store*|trip*|hint-*) opens+=(-AppleLanguages "(en-GB)" -AppleLocale en_GB) ;;
      esac
      xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist \
        "${opens[@]}" -ClearlistStyle "$style" -clearlist.colorScheme "$mode" > /dev/null
      # The name prompt opens over the share sheet, a second presentation; the Basket Tracker's screens push it, then
      # open a sheet, a detail or a dialog over it.
      case "$screen" in name) sleep 10 ;; basket*) sleep 9 ;; *) sleep 7 ;; esac
      # Dates and money in the review, Buy Again, Export, Settings, loyalty cards and the household read as in Britain,
      # as the Android screenshots are taken.
      case "$screen" in review*|buyagain*|export*|settings-*|loyalty*|household*|schedule*|stores*|save-store*|trip*|hint-*) opens+=(-AppleLanguages "(en-GB)" -AppleLocale en_GB) ;; esac
      xcrun simctl launch --terminate-running-process "$udid" com.mwbm.Clearlist \
        "${opens[@]}" -ClearlistStyle "$style" -clearlist.colorScheme "$mode" > /dev/null
      # The name prompt opens over the share sheet, a second presentation; CLEARLIST_IOS_SETTLE waits longer for every
      # screen (a page pushed in Settings with a sheet over it, on a busy machine).
      if [ "$screen" = name ]; then sleep 10; else sleep "${CLEARLIST_IOS_SETTLE:-7}"; fi
      name="$screen"
      [ "$screen" = share ] && name=share-signin
      xcrun simctl io "$udid" screenshot "$work/$name-$style-$mode.png" > /dev/null 2>&1
      # 1000 px tall, 256 colours: small enough to keep in git.
      python3 - "$work/$name-$style-$mode.png" "$out/$name-$style-$mode.png" <<'PY'
import sys
from PIL import Image
image = Image.open(sys.argv[1]).convert("RGB")
image.thumbnail((1000, 1000))
image.quantize(colors=256, method=Image.Quantize.MEDIANCUT, dither=Image.Dither.NONE).save(sys.argv[2], optimize=True)
PY
      echo "$name-$style-$mode.png"
    done
  done
done

xcrun simctl status_bar "$udid" clear
xcrun simctl shutdown "$udid"
