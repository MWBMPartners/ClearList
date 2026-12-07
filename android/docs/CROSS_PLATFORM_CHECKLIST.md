# Cross-platform checklist (PLAN §8.3)

The manual acceptance run for M8 (sign-in and sharing): an iPhone running the iOS app and the Android emulator (or an
Android phone) sharing lists through the same Supabase project. Items 11–16 need M9 (assignees, push, events) and
M12 (account deletion) and come with them.

Everything here was checked before on each side alone, against a scripted server (STATUS.md M8a–M8g). This run is the
first time both apps meet on the real backend, so record what you see, not what should happen.

## Before you start

- **D4 in place** (STATUS.md, M8b): the Google web and Android OAuth clients set up on Supabase's Google provider.
  Android signs in with Google only (owner decision 2026-11-06: no Sign in with Apple on Android). The Android build
  needs the web client ID at build time:
  ```sh
  cd android
  ./gradlew :app:installDebug -Pclearlist.googleWebClientId=<web client id>
  ```
  (or the same key in the git-ignored `local.properties`). Google sign-in on a debug build needs the Android OAuth
  client to list the **debug** key's SHA-1 (`./gradlew :app:signingReport`); on the emulator it also needs a Google
  account on the AVD (Settings → Passwords & accounts).
- **Accounts across platforms:** account I on the iPhone may sign in with Apple; account A on Android is a Google
  account. Sharing between them goes through invites as below, never through signing in to the same account. Check
  once that Android's sign-in screen offers only Sign in with Google and Continue without signing in.
- **Two test accounts**, one per phone, never personal ones: account **I** on the iPhone, account **A** on Android.
  Both apps talk to the project in `SupabaseConfig.PRODUCTION` / iOS `SupabaseManager.Config.supabaseURL`
  (`awflqeelefizohkgcopn`); a separate staging project would need both builds pointed at it. Give each account a
  display name when the app asks ("What should others call you?"), so the feed and "who's shopping" read clearly.
- **Fresh state:** delete and reinstall the iOS app; on Android `adb shell pm clear com.mwbm.clearlist`.
- **Item 1's App Link:** an https invite opens the Android app by itself only once `assetlinks.json` is published
  with the certificate of the installed build (`docs/APP_LINKS.md`). A debug build is signed with the debug key, so
  either install a Play-signed build (internal testing) or, for everything else in item 1, allow the link by hand:
  `adb shell pm set-app-links-user-selection --user cur --package com.mwbm.clearlist true clearl1st.mwbm.io`
  (then item 1's "App Link opens the app" is not yet verified: note it).
- **Moving a link between the phones:** the emulator shares the Mac's clipboard (copy on one, paste on the other).
  From the iPhone, Copy Link then Universal Clipboard (same Apple ID as the Mac), or AirDrop / Messages to the Mac. To
  open a link on Android as a tap from another app would (App Links routing):
  `adb shell am start -a android.intent.action.VIEW -c android.intent.category.BROWSABLE -d '<link>'`
  (quote it: the token is in the query). Typing it in Chrome's address bar keeps it in Chrome.
- **Where to look:**
  - The apps themselves first. Android logs little (`adb logcat -s ClearlistStartup`); keep
    `adb logcat -b crash` open for crashes.
  - Supabase dashboard → Table editor: `grocery_lists`, `list_items`, `list_shares`, `share_invites`,
    `list_activity`. Read-only SQL in the SQL editor where a step says so.
  - Android's local data: Android Studio → App Inspection → Database Inspector (`clearlist.db`), and
    `adb shell run-as com.mwbm.clearlist cat files/datastore/clearlist.settings.device.preferences_pb | strings`
    for settings such as `clearlist.pendingInviteToken`.
- **Going offline on Android:** `adb shell cmd connectivity airplane-mode enable` (and `disable`). On a phone, the
  quick settings. Keep the iPhone online throughout.

Both apps open a list's live channel only while the list is on screen, so "within ~1 s" holds with the same list open
on both.

## 1. iPhone shares a list; Android joins through the https link

1. iPhone (account I): New List "Cross 1" with two items, Milk and Eggs. Open it, tap **Share list** (the share
   glyph, top right). Under "New members can" keep **Add & check items**, tap **Share This List**.
2. In **Invite Links**, long-press the Editor link → **Copy Link**. Get it to the Mac.
3. Android (signed in as A): open the link (adb command above, or tap it in an email/message on the emulator).

**Expect:** the Android app opens (not Chrome: with the published `assetlinks.json` and a matching build), asks to
confirm ("Join this shared list", or "Join list Cross 1 shared by …" when the names are known), and only after
Confirm joins (A has a name, so no name prompt) and shows "Cross 1" with Milk and Eggs. Cancel joins nothing. On the
iPhone, Share List's Members shows A's name ("Online now" while A has the list open), and Recent Activity "A joined
the list".
**Also:** opening the same link again on Android says "Couldn't Join List" / "This invite has already been used"
(each link is single use).
**Also, with a new link each time** (Invite Links → New Invite Link): after `adb shell pm clear com.mwbm.clearlist`,
open it on Android's sign-in screen: nothing shows, and signing in asks to confirm before it joins and opens the
list. Again, but tap Continue without signing in first: "Couldn't Join List" / "Sign in to join this shared list —
open Settings → Account to sign in. You'll be asked to confirm before you join."; sign in from any list's Share →
**Sign In** (Android's Settings → Account comes with M12), confirm, and it joins.
**Look:** `list_shares` has a row for A on the list, role `editor`; `share_invites` shows the link used.

## 2. Android shares a list; the iPhone joins

1. Android (A): New List "Cross 2" with Bread. Open it, **Share** (top right) → **Share This List** (Add & check
   items).
2. In **Invite Links**, tap the send button on the Editor link (Android's share sheet: Copy, or a messaging app), or
   long-press → **Copy Link**. Get it to the iPhone (paste into Messages to yourself and tap it, or Notes).
3. iPhone (I): tap the link.

**Expect:** the iOS app opens (universal link), joins, and shows "Cross 2" with Bread. Android's Share List lists I
under Members and "I joined the list" in Recent Activity.
**Look:** `grocery_lists` row for "Cross 2" with `user_id` = A; `list_shares` rows for A (`owner`) and I (`editor`).

## 3. Edits appear on the other phone within about a second

With "Cross 1" open on both phones:

| On | Do | Expect on the other phone |
|---|---|---|
| iPhone | add "Apples" | Apples appears (and "I added … Apples" in Android's More → Activity) |
| Android | rename Milk to "Oat milk" (tap the row → Item Details → name) | the name changes |
| iPhone | quantity of Eggs to 12 (Item Details stepper) | 12 shows |
| Android | tick Apples | Apples moves to the collected group, ticked by A |
| iPhone | untick Apples | Apples is back to get |

Then repeat each row from the other phone. Each change should show within about a second.
**Look:** the matching `list_items` row's columns and `updated_at`.

## 4. Different fields of one item at the same moment

1. Both phones on "Cross 1", Item Details open on Eggs on both.
2. At the same moment: iPhone sets the quantity to 6; Android writes the note "free range".

**Expect:** after a second or two both phones show Eggs with quantity 6 **and** the note "free range" (a per-field
merge; neither edit is lost).
**Look:** the Eggs row has both values.

## 5. Android offline: three edits and a delete, the iPhone edits meanwhile

1. Both on "Cross 1" with at least Oat milk, Eggs, Apples and a new "Butter". Android: airplane mode on.
2. Android, offline: Oat milk quantity 2; rename Apples to "Green apples"; Eggs note "large"; delete Butter (swipe
   left → Delete; let the Undo bar run out).
3. iPhone, online, meanwhile: Eggs quantity 10 (another field of an item Android edited); and the note of Butter
   "salted" (an item Android deleted).
4. Android: airplane mode off, bring the app to the foreground.

**Expect** (SYNC_SPEC §4.3, §6.1), on both phones once Android is back:
- Butter is gone everywhere (the delete wins; the iPhone's later note doesn't bring it back).
- Oat milk 2, "Green apples", Eggs with quantity 10 **and** the note "large".
- Nothing is duplicated, and nothing comes back after closing and reopening the list on either phone.
**Look:** Butter's `list_items` row has `deleted_at` set (it stays, soft-deleted); the others have the merged values.

## 6. The owner deletes an item while a member has an unsent edit

1. "Cross 1" (I owns it): add "Cheese". Android: airplane mode on, change Cheese's quantity to 3.
2. iPhone: delete Cheese (swipe → Delete; let the Undo bar run out).
3. Android: airplane mode off, foreground.

**Expect:** Cheese stays deleted on both phones; Android's quantity edit doesn't revive it.
**Look:** Cheese's row keeps `deleted_at`; no new row named Cheese.

## 7. Viewer role on Android, and a demotion mid-session

1. iPhone: New List "Cross 7", Share list → "New members can" **View only** → Share This List; send the View-only link
   to Android and join it there.
2. Android: open "Cross 7".

**Expect:** the footer "View only — ask the owner for edit access" where the add bar was; ticking, swiping, the item
menus, reordering and Item Details' edits are not offered; Share List shows the role "View only".

Then the demotion:

3. Make Android an editor of "Cross 1" (it is, from item 1). Android: airplane mode on; change two items (a rename
   and a tick).
4. iPhone: Share list → Members → A's role capsule → **View only**.
5. Android: airplane mode off, foreground (or close and reopen the list).

**Expect:** Android's two offline edits never reach the iPhone; Android's "Cross 1" turns view-only (the footer) and,
after the next foreground or reopening, shows the server's values (its own edits gone).
**Look:** the two items' rows unchanged on the server; A's `list_shares.role` is `viewer`.
Put A back to **Add & check items** afterwards.

## 8. The owner stops sharing: the member's copy becomes read-only in the Archive (both directions)

1. iPhone owns "Cross 1": Share list → **Stop Sharing** → confirm **Stop Sharing**.
2. Android: wait a moment (or foreground).

**Expect:** "Cross 1" leaves Android's Home and shows in the Archive (Home's archive button), still with its items;
opened, it is read-only with "View only — ask the owner for edit access". On the iPhone, "Cross 1" stays as a
personal list with its items (no longer shared).
**Look:** no `list_shares` or `share_invites` rows for the list.

Then the other way: Android owns "Cross 2": Share → **Stop Sharing** → confirm. **Expect** the same on the iPhone
(the archived read-only copy) and Android keeping "Cross 2" as its own list, still open if it was.

## 9. A member leaves

1. Share a new list "Cross 9" from the iPhone and join it on Android (as item 1).
2. Android: open it → Share → **Leave List** → confirm **Leave List**.

**Expect:** "Cross 9" disappears from Android (not in the Archive either). The iPhone keeps it; Share List's Members
no longer lists A, and its Recent Activity (and More → **Activity**) shows "A left the list".
Repeat with the iPhone leaving a list Android owns.
**Look:** `list_activity` has the `left` row by A; A's `list_shares` row is gone.

## 10. Text at the bounds is cut the same on both

Names are capped at 1000 Unicode scalars, cut at a character boundary (API_CONTRACT §2.10), on each phone before it
sends. On the Mac:

```sh
python3 -c "print('a'*998 + '\U0001F468\u200d\U0001F469\u200d\U0001F467' + 'b'*5, end='')" | pbcopy  # crosses 1000
python3 -c "print('a'*995 + '\U0001F468\u200d\U0001F469\u200d\U0001F467' + 'b', end='')" | pbcopy    # ends on 1000
```

The family emoji is 5 scalars. The first string is 1008 scalars, the emoji straddling 1000; the second is 1001, the
emoji ending exactly at 1000.

1. With the first string on the clipboard: on Android, add it as an item to a shared list (paste into the add bar).
   On the iPhone, paste it as a second item.
2. Repeat with the second string, and once as a list name (Home → long-press the list → Rename List).

**Expect:** for the first string both phones show 998 `a`s with no emoji and no broken glyph (the whole emoji goes);
for the second, 995 `a`s and the whole family emoji. The item each phone added and the copy each received are
identical, including the item each phone added itself: both keep their own copy cut as they sent it (iOS
`outgoingFields`, ServicesSharedListSyncEngine.swift:1486-1494; Android since M8i).
3. Optional, personal lists: add the first string to a personal list on each phone. Both keep the full text until the
   backup takes the list (the next time the app comes to the foreground while signed in), then show it cut as the
   backup sent it (iOS `SupabaseSyncService.Snapshot`, ServicesSupabaseService.swift:30-32).
**Look** (SQL editor, read-only):

```sql
select id, char_length(name) as scalars, right(name, 6) as ending
from list_items
where list_id = '<the list id>' and char_length(name) > 900
order by updated_at desc;
```

Expect `998` ending in `aaaaaa` for the first string and `1000` ending in the emoji for the second, the same for the
row each phone created.

## 11. Who's getting what, both ways (M9a; the push needs M9g and D3)

1. Share a new list "Cross 11" from the iPhone with "Milk" and "Bread" on it, and join it on Android (as item 1).
2. iPhone: Milk's person button (the dashed circle) → **Give To** → A (Android's account).
3. Android: Bread's person button → **I'll Get It**; then Milk's → **Nobody**; then long-press Bread → **Who's
   Getting It** → **Someone Else…** → "Grandma" → **Add**.

**Expect:** after step 2 Android shows Milk's avatar and "Yours" under it, the people filter bar ("Everyone 2", A,
"Up for Grabs 1") and "1 yours" on Home's row. After step 3 the iPhone shows Bread as A's, then Grandma's, and Milk as
nobody's. More → **Activity** on both reads "gave Milk to A" (iOS's words), "is getting Bread", "unassigned Milk",
"gave Bread to Grandma". Picking a person in the filter bar shows only their items on each phone.
**Look:** `list_items` for "Cross 11": `assignee_id` and `assignee_name` change together (Grandma's `assignee_id` is
null); `list_activity` has `assigned`, `claimed`, `unassigned`, `assigned` with `target_name`. Twenty seconds after
step 2 the iPhone called `list-notify` with `kind` `given` (Supabase's Edge Function logs); the push itself waits for
M9g (FCM, D3).

## 13. Notes, and the alert a note on someone's item sends (M9d; due dates come with M9e, events and RSVPs with M9f; the push needs M9g and D3)

1. On "Cross 11" from item 11, give Milk to A (Android's account) and Bread to I (the iPhone's), and leave Eggs with
   nobody (add it if it isn't there).
2. Android: tap Bread → Item Details → Notes "wholemeal" → **Done**. Then Eggs → Notes "free range" → **Done**.
3. iPhone: tap Milk → Item Details → Notes "the oat one" → **Done**. Then Milk again, and change it to "the oat one,
   please" within twenty seconds.
4. Android: tap Milk → its own note: add " x2" → **Done**.

**Expect:** each note shows on the other phone's Item Details within about a second. Eggs (nobody's) reads "💬 free
range" under its name on both phones; Milk and Bread show whose they are there instead (iOS's row puts the person
first). Twenty seconds after step 2's Bread note Android called `list-notify` with `kind` `noted` and Bread's id; the
iPhone called it once for step 3 (its second change started the twenty seconds again). Step 4 (a note on A's own item)
and Eggs (nobody's) call nothing.
**Look:** `list_items.notes` for the three items; Supabase's Edge Function logs for `list-notify` (`noted`, the item
ids). The push itself waits for M9g (FCM, D3).

### 13b. Due dates both ways, and who is reminded (M9e)

Both phones allow notifications (Android asks the first time a shared list opens; iOS the same).

1. On "Cross 11", Android: tap Eggs (nobody's) → Item Details → **Due** on → "Due by": today, the time three minutes
   from now → **Done**.
2. iPhone: tap Bread (I's) → **Due** on → today, four minutes from now → **Done**. Then Milk (A's) → **Due** on →
   today, five minutes from now → **Done**.
3. Android: tap Bread → change the time to six minutes from now → **Done**.
4. Wait six minutes, both phones locked.

**Expect:** each due date shows on the other phone within about a second, as "Due today, HH:MM" under the item's
name (Bread and Milk after their person: "I · Due today, …"), and in Item Details with the same date and time (whole
minutes). At Eggs' minute both phones show "⏰ Eggs" / "Due now · {emoji} Cross 11" (nobody's item reminds everyone);
at Milk's only Android does (A's); at Bread's (step 3's time) only the iPhone does. Tapping the notice opens Cross 11.
After its time a row reads "Overdue · today, HH:MM" in red.
**Look:** `list_items.due_at` for the three items (whole seconds, `Z`); switching Due off on either phone sends `null`
and the other phone's row loses its date.

### 13c. An event and who's coming, both ways (M9f)

1. On "Cross 11", iPhone: More ▸ **Add Event Details** → **Date & Time** on → "Starts": the day after tomorrow, 19:00;
   "Place or address": "Southbank Centre, London" → **Done**.
2. Android: the card at the top of Cross 11 → the Event sheet → **Your Reply**: Going.
3. iPhone: the card → **Your Reply**: Maybe. Then Android: More ▸ **Event Details** → change "Starts" to 20:30 →
   **Done**.
4. Android: **Open in Maps**. Then Android: More ▸ Event Details → **Remove Event Details**.

**Expect:** step 1's card shows on Android within about a second: the countdown ("1d …"), "{weekday} {day} {month} at
19:00" and the place; its sheet shows the date and time the iPhone chose. After step 2 the iPhone's card reads "1
going" once its sheet or the list opens again (replies aren't live; each phone reads them as the list or the sheet
opens), and after step 3 Android's reads "1 going · 1 maybe" and its Who's Coming shows A Going and I Maybe. Step 3's
new time shows on the iPhone as "… at 20:30". Step 4 opens a maps app searching for the place, then the card goes on
both phones.
**Look:** `grocery_lists.event_at` (whole seconds, `Z`) and `event_place`; `list_rsvps` rows for A and I; Remove sends
`null` for both columns.

## 14. Pushes both ways, Shared List Alerts and Mute (M9g; PLAN §8.3 items 11, 12 and 14; needs D3)

Set up D3 first (`docs/PUSH_SETUP.md`: ClearList PR #3's backend, the Firebase project, `android/app/google-services.json`
before building, the FCM secrets on Supabase). Both phones allow notifications; Android's Settings ▸ Shared List
Alerts shows no "Turn On Notifications" row. Lock each phone after its step unless the step says otherwise.

1. On "Cross 11", iPhone: give Bread to A.
2. Android: tick Milk and Eggs, then wait.
3. Android: Settings ▸ Shared List Alerts ▸ **Items Given to Me** off. iPhone: give Eggs to A.
4. Android: turn **Items Given to Me** back on. Then Android: Cross 11 ▸ More ▸ **Mute Alerts**. iPhone: give Milk to A.
5. Android: More ▸ **Unmute Alerts**; open Cross 11 and keep it on screen. iPhone: give Eggs to nobody, then to A.
6. Tap the alert from step 1 (or any) in Android's notification shade; then Android Settings ▸ **Sign Out**.

**Expect:** about twenty seconds after step 1 the Android phone shows "{list emoji} Cross 11" / "I gave you Bread" on
the Shared lists channel. About ninety seconds after step 2's last tick the iPhone shows "A collected Milk and Eggs"
(five seconds if that finished the list). Step 3 and step 4 send Android nothing. Step 5's alert shows while the app is
open, as a heads-up banner. Step 6's tap opens Cross 11; after Sign Out, a give to A reaches no Android phone.
**Look:** `clearlist_push_devices` has A's `fcm` row from sign-in until step 6; `clearlist_notification_prefs` for A
after step 3; `list_shares.alerts_muted` for A during step 4; the Edge Function logs for each send and skip.

## 16. Account deletion on Android (M12e; PLAN §8.3 item 16)

Needs ClearList PR #3's `delete-account` deployed with `GOOGLE_CLIENT_IDS` (the web client ID) and a third, throwaway
account **G** that signs in to Android with Google; never delete I or A. Before: on Android as G, make a personal list
"Keep me" and share a list "Cross 16" (iPhone joins as I and adds Bread); on the iPhone, share "Cross 16b" and have G
join it on Android and add Eggs.

1. Android: Settings ▸ **Delete Account** ▸ the confirmation ("…You will confirm with Google before deletion.") ▸
   **Delete Account** ▸ **Continue with Google**, choosing a *different* Google account in Google's sheet.
2. Then the same with G's own Google account, airplane mode on just before choosing it.
3. Leave Settings and come back (or force-stop and reopen the app): **Resume Account Deletion** ▸ **Retry Account
   Deletion**, online.
4. On the iPhone, open Cross 16 and Cross 16b.

**Expect:** step 1 shows "Deletion couldn't be completed. Your personal device data is preserved. Supabase error 409:
Use the Google account linked to this ClearList account." and Continue with Google again. Step 2 shows a network error,
Sign Out turns off and Resume Account Deletion appears; nothing shared syncs meanwhile. Step 3 signs Android out: the
gate or signed-out Settings, "Keep me" still there, the shared copies gone. Step 4: the iPhone loses Cross 16, which
G owned (record what it shows); Cross 16b stays, Eggs kept and now its owner's. (No Apple step: Android accounts sign
in with Google only.)
**Look:** `auth.users` has no G; `clearlist_account_deletions` has one `complete` row with no user; G's
`grocery_lists`, `list_shares` and `clearlist_push_devices` rows are gone; Cross 16b's Eggs row has the owner's
`user_id`; the Edge Function logs show two requests (step 2's never left the phone; step 3 sent the proof it stored).

## Results

| # | Date | iOS build | Android build | Result | Notes |
|---|---|---|---|---|---|
| 1 | | | | | |
| 2 | | | | | |
| 3 | | | | | |
| 4 | | | | | |
| 5 | | | | | |
| 6 | | | | | |
| 7 | | | | | |
| 8 | | | | | |
| 9 | | | | | |
| 10 | | | | | |
| 11 | | | | | |
| 13 | | | | | |
| 13c | | | | | |
| 14 | | | | | |
| 16 | | | | | |

Record anything that differs from **Expect** in STATUS.md under M8 with the phone, the step and what was seen.
