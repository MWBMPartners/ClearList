# Play Console answers (ClearList for Android)

Copy-and-paste answers for Play Console ▸ **App content** and the **Data safety** form, in the order Play asks. Written 2026-11-06 from `docs/PLAY_DATA_SAFETY.md` (the reasoning and code citations behind every answer; on the `android/app-build` branch until it merges), the Android code on `android/app-build`, and the website's `/privacy` and `/delete-account` pages (`web/src/pages/Legal.tsx`). Text in a code block is meant to be pasted as it is.

Owner decisions taken on 2026-11-06: Android sign-in is **Google only** (iPhone keeps Sign in with Apple); the AI agents feature is shelved and not mentioned; otherwise PLAY_DATA_SAFETY.md's conservative defaults (Open Food Facts declared as sharing, receipt photos not ephemeral, Device or other IDs required).

---

## Only the owner can decide or do these

Blocking, before the first submission for review:

1. **Ship Google-only sign-in on Android.** The policy and the answers below say Android signs in with Google only, but the build on `android/app-build` still offers Sign in with Apple (`SupabaseOAuth`, the sign-in sheet; `settings_sign_in` comment in `feature/settings` strings) and Delete Account's Apple stopgap (`AppleAccountDeletion.NotYet`). Remove both before submitting, or the listing, the policy and the app disagree. (This also settles PLAY_DATA_SAFETY D-g: with no Apple accounts on Android, every Android account can be deleted in the app.)
2. **Add the background-location disclosure to the app** (PLAY_DATA_SAFETY D-h). It doesn't exist yet: Enable Location goes straight from the foreground prompt to Android's "Allow all the time" page. Play rejects background location without a prominent in-app disclosure right before that request. Proposed wording and placement in §3.1; then record the video in §3.3.
3. **Decide Find Receipts in Photos on Android** (D-i, §4). Either submit the `READ_MEDIA_IMAGES` declaration in §4 (refusal is likely: Play keeps broad photo access for apps whose core purpose is photos), or drop the three photo permissions and hide the setting on Android (PLAY_DATA_SAFETY's recommendation; the receipt scanner's library button already uses the system photo picker). If you drop it, also change the policy's Find Receipts in Photos paragraph to say "on iPhone".
4. **Confirm the developer name.** The website shows "MWBM Partners" (inferred from the GitHub organisation and the `mwbm.io` domain; no page named a developer before). It must match the developer name on the Play listing. Change `developerName` in `web/src/lib/config.ts` if it differs.
5. **Deploy the website** (live docroot) with these pages, then open https://clearl1st.mwbm.io/privacy and https://clearl1st.mwbm.io/delete-account in a browser before entering them. Play checks that both load.
6. **Accept the commitments the pages make:** email deletion requests completed **within 30 days** of confirming ownership; requests to delete **some** data (for example a personal list's backed-up copy) honoured by email, which is why §2.1 answers "Yes" to partial deletion.

Should be confirmed, not blocking:

7. **Database backups.** The deletion page says data is removed from a backup "when that backup expires". Check the Supabase plan's backup retention (none on Free; daily backups kept for days on paid plans; longer with PITR) and, if you like, add the period to the page.
8. **Anthropic retention.** Receipt photos are declared **not ephemeral** because Anthropic's API may keep inputs for a while. If you get zero data retention for the server's key, Photos (and Files and docs) can be marked ephemeral; the policy's "may keep it for a limited time" sentence would then change.
9. **App name.** The launcher label is "Clearlist" (`app_name`); the website says "ClearList". Use one spelling on the Play listing, and the deletion page should name the app as listed.
10. **Target audience** (§5.3): pick the age groups. 18+ (or 13+) keeps the app out of the Families policy.
11. **Messages ▸ Other in-app messages** (§2.3): not declared by default. Item notes reach other members as push alerts; if you read that as messaging, declare it with the same answers as Other user-generated content.
12. **Open Food Facts as sharing** (D-d): declared (conservative). The policy names it either way.
13. **Firebase at launch** (D-f): Device or other IDs is **Required** because Firebase makes an installation ID at every launch. Starting FCM only at sign-in would make it optional.
14. **Health apps** (§5.8): answered "no health features". Analytics shows nutrition for groceries bought, from Open Food Facts; if you see that as nutrition tracking, answer the Health declaration accordingly.
15. **Not Play, same policy:** iOS has no in-app Privacy Policy row (D-j), and the website's landing page still says "Made for iPhone" (`web/src/pages/Landing.tsx`, `web/index.html`).

---

## 1. URLs

| Where | Paste |
|---|---|
| App content ▸ Privacy policy | `https://clearl1st.mwbm.io/privacy` |
| Data safety ▸ Delete account URL | `https://clearl1st.mwbm.io/delete-account` |

The app links the policy at Settings ▸ About ▸ Privacy Policy (Android). The deletion page names ClearList and the developer, gives the in-app steps on Android (Settings ▸ Account ▸ Delete Account ▸ Delete Account ▸ Continue with Google) and iPhone, how to ask by email without the app, what is deleted, what is kept and for how long, and how long deletion takes.

---

## 2. Data safety form

### 2.1 Data collection and security

| Question | Answer |
|---|---|
| Does your app collect or share any of the required user data types? | **Yes** |
| Is all of the user data collected by your app encrypted in transit? | **Yes** |
| Which of the following methods of account creation does your app support? | **OAuth** (only). Sign in with Google. An account is optional. |
| Add a link that users can use to request that their account and associated data is deleted | `https://clearl1st.mwbm.io/delete-account` |
| Do you provide a way for users to request that some or all of their data is deleted, without requiring them to delete their account? | **Yes** (by email to feedback@clearlist.app; the deletion page's "Delete some data without deleting your account") |
| Independent security review (if asked) | **No** |

### 2.2 Data types to tick

Tick exactly these eleven:

- Personal info: **Name**, **Email address**, **User IDs**
- Financial info: **Purchase history**, **Other financial info**
- Photos and videos: **Photos**
- Files and docs: **Files and docs**
- App activity: **App interactions**, **Other user-generated content**
- App info and performance: **Diagnostics**
- Device or other IDs: **Device or other IDs**

Leave everything else unticked: Location (both), Address, Phone number, Race and ethnicity, Political or religious beliefs, Sexual orientation, Other info, User payment info, Credit score, Health info, Fitness info, Emails, SMS or MMS, Other in-app messages (see owner item 11), Videos, all Audio, Calendar events, Contacts, In-app search history, Installed apps, Other actions, Web browsing history, Crash logs, Other app performance data. Why each is not collected: PLAY_DATA_SAFETY §2.2 (location, calendar events and audio stay on the phone; there is no crash reporter or analytics SDK).

### 2.3 Data usage and handling, per type

For every type Play asks four things: collected, shared or both; processed ephemerally; required or optional; and the purposes. "Optional" is Play's "Users can choose whether this data is collected" (ClearList works fully without an account).

| Data type | Collected / shared | Ephemeral? | Required or optional | Why collected | Why shared |
|---|---|---|---|---|---|
| Name | Collected | No | Optional | App functionality; Account management | — |
| Email address | Collected | No | Optional | Account management | — |
| User IDs | Collected | No | Optional | App functionality; Account management; Fraud prevention, security, and compliance | — |
| Purchase history | **Collected and shared** | No | Optional | App functionality | App functionality |
| Other financial info | Collected | No | Optional | App functionality | — |
| Photos | Collected | **No** | Optional | App functionality | — |
| Files and docs | Collected | No | Optional | App functionality | — |
| App interactions | Collected | No | Optional | App functionality; Fraud prevention, security, and compliance | — |
| Other user-generated content | Collected | No | Optional | App functionality | — |
| Diagnostics | Collected | No | Optional | Analytics | — |
| Device or other IDs | Collected | No | **Required** | App functionality; Analytics | — |

What each covers (for your own check against the policy; not pasted):

- **Name:** the display name from Google, shown to members of shared lists. **Email:** Google's address, kept by the sign-in service; never shown to others. **User IDs:** the account UUID on what the person writes, and the Google identity behind it.
- **Purchase history:** shared and backed-up list items with quantities, prices and ticks; receipt items read by AI. **Shared** because product names from saved receipts and scanned barcodes go to Open Food Facts, which isn't our processor.
- **Other financial info:** list budgets.
- **Photos / Files and docs:** a receipt image the person chooses to read with AI (camera, photo picker, Files, or Find Receipts in Photos), sent through `parse-receipt` to Anthropic, or straight to Anthropic with the person's own key. Not stored by our server.
- **App interactions:** the shared-list activity feed, "shopping now" presence, alert preferences and mutes, recipe imports, each AI scan's outcome and token counts (`clearlist_api_usage`).
- **Other user-generated content:** shared and backed-up lists and their items, notes, events, RSVPs, memberships, invitations (hash only).
- **Diagnostics:** Google ML Kit's device, app and performance information when scanning.
- **Device or other IDs:** the FCM token (stored by our server while signed in with notifications on), the Firebase installation ID (every launch), ML Kit's per-installation identifiers.

---

## 3. Location permissions (background location)

Play Console ▸ App content ▸ **Sensitive app permissions ▸ Location permissions**. `ACCESS_BACKGROUND_LOCATION` is requested by `core/platform` for store arrival reminders (geofences in Google Play services, `GmsGeofencing`; `StoreArrivalReceiver`).

### 3.1 The in-app disclosure (owner step 2; must be in the build first)

Show it as a dialog **after** foreground location is granted and **immediately before** the app asks for "Allow all the time" (both from Enable Location / Turn On Arrival Alerts on Settings ▸ Features ▸ Store Locations, and nowhere else). Continue starts the background request; Not Now asks for nothing and leaves arrival reminders off. Play's guidance wants it to say what is accessed, that it is used when the app is closed or not in use, and for which feature. Proposed (Play's template wording, plus what happens to the data):

```
Allow location in the background?

ClearList collects location data to enable store arrival reminders, even when the app is closed or not in use. When you arrive at a store you saved, ClearList reminds you of the list linked to it. Your location stays on your phone and is never sent to us.

On the next screen, choose "Allow all the time".

[Not Now]  [Continue]
```

### 3.2 Declaration answers

| Field | Paste |
|---|---|
| Does your app access location in the background? | **Yes** |
| Feature that uses location in the background (name) | `Store arrival reminders` |
| Describe the feature and why it needs location in the background | see block below (435 characters) |
| Is this feature core to the app / does the user expect it? | Yes: it is an opt-in feature the user turns on in Settings ▸ Features ▸ Store Locations, after a prominent disclosure |
| Video | the YouTube link (unlisted) of the video in §3.3 |

```
Store arrival reminders: when the user arrives at a store they saved in ClearList, the app shows a notification reminding them of the shopping list linked to that store. It is off until the user turns it on in Settings > Features > Store Locations. Android reports a geofence entry only to an app allowed location all the time, and arrivals happen when the app is closed. Locations stay on the device and are never sent to our servers.
```

### 3.3 Video script (about 40 seconds, phone screen recording)

Record on a real phone or the emulator with a fresh install (data cleared), signed out, with a list called "Groceries". Add the captions in brackets as on-screen text. On the emulator, set the starting position away from the store, and keep Google Maps open in the background so Play services' geofencer receives the moves (STATUS M12i).

1. **[Store arrival reminders in ClearList]** ClearList's Lists screen. Tap **Settings** (sliders, top right).
2. Scroll to **Features**, tap **Store Locations**. The banner "Location Access Required" shows.
3. Tap **Enable Location**. Android's notification prompt: **Allow**.
4. Android's location prompt: **Precise**, **While using the app**.
5. **[In-app disclosure]** ClearList's disclosure dialog (§3.1) appears. Hold for 3 seconds so it can be read. Tap **Continue**.
6. Android's location permission page for ClearList: choose **Allow all the time**, then go back. The banner is gone.
7. Tap **+**, name the store "Tesco Extra", tap **Use Current Location**. The store appears under Saved Stores. Set its **Linked List** to Groceries.
8. **[The app is closed]** Go to the home screen, open Recents and swipe ClearList away.
9. Move the device's location away and then to the store (emulator: Extended controls ▸ Location, a route or two points). **[Arriving at the saved store]**
10. The notification "You're at Tesco Extra" / "Start shopping for Groceries?" arrives on the lock or home screen.
11. Tap it: ClearList opens on Groceries. End.

### 3.4 Foreground location (no form)

`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`: saving a store where the phone is (Add Store's Use Current Location; "Save Store Location?" after Finish) and a position as shopping starts. Covered by the same declaration if Play asks.

---

## 4. Photo and video permissions (`READ_MEDIA_IMAGES`)

Play Console ▸ App content ▸ **Photo and video permissions**. Only if owner step 3 keeps Find Receipts in Photos on Android. Requested by `feature/receipts` (`MediaStoreReceiptPhotoLibrary`), with `READ_MEDIA_VISUAL_USER_SELECTED` (Android 14's "Select photos") and `READ_EXTERNAL_STORAGE` (max SDK 32).

| Field | Paste |
|---|---|
| Which permission | `READ_MEDIA_IMAGES` (frequent / broad access) |
| Describe your app's use (core functionality) | see block below (246 characters) |
| Why the Android photo picker isn't enough | see second block (248 characters) |

```
ClearList tracks grocery spending from receipts. Find Receipts in Photos, an opt-in setting, checks the last 7 days of photos on the device for receipt pictures and offers to scan them, so purchases are recorded without the user hunting for them.
```

```
The feature finds receipt photos the user hasn't picked: it reads recent photos on the device with on-device text recognition. A picker would need the user to find each receipt first, which is what it replaces. Photos picked to scan use the picker.
```

Expect this to be the weakest declaration: receipt tracking is one feature of a shopping-list app, and Play's policy names photo galleries and editors as the core uses it accepts. If it is refused, drop the three permissions and hide the setting on Android (PLAY_DATA_SAFETY §8.2 (b)); the Data safety answers don't change, because receipt photos are still sent for AI reading from the picker and the camera.

---

## 5. Other App content declarations

### 5.1 App access
**All or some functionality is restricted** (shared lists, cloud backup and AI receipt scans need sign-in). Instructions to paste:

```
Most of ClearList works without an account: choose "Continue without signing in". To test shared lists, cloud backup and AI receipt scanning, open Settings > Account > Sign In and sign in with any Google account. No ClearList username or password exists. To test joining a shared list, sign in on a second device or account and open an invitation link created from a list's Share button.
```

### 5.2 Ads
**No, my app does not contain ads.** (No ads SDK in the Android dependency graph; none in the iOS project either.)

**Advertising ID:** **No**, the app doesn't use the advertising ID (no `AD_ID` permission in the merged manifest; no analytics or ads SDK).

### 5.3 Target audience and content
- Target age groups: **owner decision**; recommended **18 and over** (or 13+). Don't tick any under-13 group.
- Could the app unintentionally appeal to children? **No.**
- Store listing and app are not designed for children; not in Designed for Families.

### 5.4 Content rating (IARC questionnaire) hints
- Category: **All Other App Types** (a shopping list and household organiser; the "Utility, Productivity, Communication, or Other" type if the questionnaire offers it).
- Violence, fear, sexuality, nudity, profanity or crude humour, drugs, alcohol or tobacco references, gambling (real or simulated), horror: **No** to all. (Item names are the user's own text.)
- Does the app allow users to interact or exchange content with other users? **Yes**: invited members of a shared list see each other's items, notes, display names and activity. No public profiles, chat or open sharing.
- Does the app share the user's current physical location with other users? **No.**
- Does the app allow users to purchase digital goods? **No.**
- Unrestricted web access or web browser? **No** (a pasted recipe link is fetched to read its ingredients; no browsing).
- Expected result: Everyone / PEGI 3 / USK 0, with the "Users Interact" descriptor.

### 5.5 News apps
**No**, ClearList is not a news app.

### 5.6 COVID-19 contact tracing and status apps
**My app is not a publicly available COVID-19 contact tracing or status app.**

### 5.7 Government apps
**No**, the app is not developed by or on behalf of a government.

### 5.8 Financial features
**My app doesn't provide any financial features.** (Budgets and spending figures are the user's own notes; no payments, loans, banking or crypto.)

### 5.9 Health apps
**My app does not have any health features** (see owner item 14 on the nutrition figures).

### 5.10 Data safety
Section 2.

### 5.11 Other declarations that may appear
- **Foreground service types:** none; the app declares no typed foreground service (WorkManager's service is never started in the foreground).
- **Exact alarms:** the app asks for `SCHEDULE_EXACT_ALARM` only, for reminders the user sets, and works with it refused. If Play asks, answer: `Reminders and due-date alerts the user schedules for list items.` Never add `USE_EXACT_ALARM`.
- **Full-screen intent:** not used.
- **App Actions / shortcuts** (M13c): Google reviews the custom intents in `shortcuts.xml` from the Play Console when the app bundle is uploaded.
- **Account deletion (Play's policy):** in-app path Settings ▸ Account ▸ Delete Account for every Android account (Google only, after owner step 1); web path `https://clearl1st.mwbm.io/delete-account`.
