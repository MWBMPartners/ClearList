# Play Console answers (ClearList for Android)

Copy-and-paste answers for Play Console ▸ **App content** and the **Data safety** form, in the order Play asks. Refreshed 28 November 2026 against `main` (`ffd70a38`) from `docs/PLAY_DATA_SAFETY.md` (the reasoning and code citations), the Android code on `main`, and the website's `/privacy` and `/delete-account` pages (`web/src/pages/Legal.tsx`). Text in a code block is meant to be pasted as it is. New privacy-policy wording is still marked draft in `Legal.tsx` and is not owner-approved.

Owner decisions taken on 2026-11-06:
- Android sign-in is **Google only** (iPhone keeps Sign in with Apple).
- The AI agents feature is shelved and not mentioned.
- The developer is **MWBM Partners Ltd**, and the app is **ClearList** on Play and everywhere (the website takes both from `developerName` and `appName` in `web/src/lib/config.ts`).
- **Find Receipts in Photos is removed from Android**, with `READ_MEDIA_IMAGES` and the other photo permissions. Android picks receipt photos with the system photo picker and asks for no photo permission; the feature stays on iPhone.
- Email deletion requests are completed **within 30 days** of confirming ownership, and requests to delete **some** data (for example a personal list's backed-up copy) are honoured by email, which is why §2.1 answers "Yes" to partial deletion.
- Otherwise PLAY_DATA_SAFETY.md's conservative defaults: Open Food Facts declared as sharing, receipt photos not ephemeral, Device or other IDs required.

---

## Only the owner can decide or do these

Former steps 1, 3 and 4 are done: Android signs in with Google only, the release manifest has no photo permission, and the launcher name is ClearList (`app_name` in `:core:designsystem`). The in-app background-location disclosure is built (`BackgroundLocationDisclosure`).

Blocking, before the first submission for review:

1. **Deploy the website** (live docroot) with these pages, then open https://clearl1st.mwbm.io/privacy and https://clearl1st.mwbm.io/delete-account in a browser before entering them. Play checks that both load. The new policy wording is still marked `DRAFT, NOT YET APPROVED` in `web/src/pages/Legal.tsx`.

Should be confirmed, not blocking:

2. **Database backups and the deletion receipt.** The policy states the deletion receipt has no automatic expiry (the migration keeps it so a retry matches after an arbitrarily long time offline) and leaves the Supabase backup / PITR window as a placeholder. Fill both in once the plan's window is known.
3. **Anthropic retention.** Receipt photos are declared **not ephemeral** because Anthropic's API may keep inputs for a while. The same answer covers booking text, photos and PDFs (draft until the policy wording is approved). If you get zero data retention for the server's key, Photos (and Files and docs) can be marked ephemeral.
4. **Target audience** (§5.3): **18 and over**. The draft policy uses that age group. Don't tick any under-13 group, and don't tick 13–17.
5. **Messages ▸ Other in-app messages** (§2.3): not declared by default. Item notes reach other members as push alerts; if you read that as messaging, declare it with the same answers as Other user-generated content.
6. **Open Food Facts as sharing** (D-d): declared (conservative). The policy names it either way.
7. **Firebase at launch** (D-f): Device or other IDs is **Required** because Firebase makes an installation ID at every launch. Starting FCM only at sign-in would make it optional.
8. **Health apps** (§5.8): answered "no health features". Analytics shows nutrition for groceries bought, from Open Food Facts; if you see that as nutrition tracking, answer the Health declaration accordingly.
9. **Not Play, same policy:** iOS now has the same in-app Privacy Policy row (D-j, done).
10. **90-day usage records.** `clearlist_api_usage` is deleted after 90 days by the migration in this PR. Confirmed 28 Nov 2026 (relayed by the Eng Lead). The migration is applied only when Xavier runs the rollout.
11. **Company details.** The policy names MWBM Partners Ltd and leaves the postal address and company number as placeholders.

---

## 1. URLs

| Where | Paste |
|---|---|
| App content ▸ Privacy policy | `https://clearl1st.mwbm.io/privacy` |
| Data safety ▸ Delete account URL | `https://clearl1st.mwbm.io/delete-account` |
| Developer name (Play Console account) | `MWBM Partners Ltd` (the name both pages show) |
| App name (store listing) | `ClearList` |

The app links the policy at Settings ▸ About ▸ Privacy Policy (Android). The deletion page names ClearList and the developer (MWBM Partners Ltd), gives the in-app steps on Android (Settings ▸ Account ▸ Delete Account ▸ Delete Account ▸ Continue with Google) and iPhone, how to ask by email without the app, what is deleted, what is kept and for how long, and how long deletion takes.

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

Tick exactly these thirteen:

- Location: **Approximate location**, **Precise location**
- Personal info: **Name**, **Email address**, **User IDs**
- Financial info: **Purchase history**, **Other financial info**
- Photos and videos: **Photos**
- Files and docs: **Files and docs**
- App activity: **App interactions**, **Other user-generated content**
- App info and performance: **Diagnostics**
- Device or other IDs: **Device or other IDs**

Leave everything else unticked: Address, Phone number, Race and ethnicity, Political or religious beliefs, Sexual orientation, Other info, User payment info, Credit score, Health info, Fitness info, Emails, SMS or MMS, Other in-app messages (see owner item 5), Videos, all Audio, Calendar events, Contacts, In-app search history, Installed apps, Other actions, Web browsing history, Crash logs, Other app performance data. Why each is not collected: PLAY_DATA_SAFETY §2.2 (the phone's live position for arrival reminders, calendar events and audio stay on the phone; there is no crash reporter or analytics SDK). Place coordinates that do leave the phone are the two Location ticks below, not that live position. Booking text that might be an email is a draft Emails row in PLAY_DATA_SAFETY §2.1 and stays unticked until the owner approves that reading.

### 2.3 Data usage and handling, per type

For every type Play asks four things: collected, shared or both; processed ephemerally; required or optional; and the purposes. "Optional" is Play's "Users can choose whether this data is collected" (ClearList works fully without an account).

| Data type | Collected / shared | Ephemeral? | Required or optional | Why collected | Why shared |
|---|---|---|---|---|---|
| Approximate location | Collected | Yes | Optional | App functionality | — |
| Precise location | Collected | No | Optional | App functionality | — |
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

- **Approximate location:** the centre of an Android plan-place search, as Apple receives it. The phone sends the stop's coordinates to our server, which rounds them to 0.1° (about 11 km) before the Apple Maps Server API (`places/handler.ts`). That area is larger than Play's 3 km² threshold for approximate location. It is not stored as its own row, so the row is ephemeral. Apple Maps processes it for us, which is not sharing under Play's definition. The phone's live GPS is not this tick.
- **Precise location:** a place saved on an event, trip or plan, at the precision it was geocoded. Android writes `place_lat` and `place_lng` to Supabase with the list (`SyncedPlace.kt`), and iPhone does the same (`ModelsPlace.swift` `columns`, `ServicesSharedListItemMerge.swift`). A travel time sends those coordinates to our `places` function (`op: eta`); the server passes them to Apple at 6 decimal places (`places/handler.ts` `coord6`). Weather sends the same kind of place rounded to 2 decimal places, about 1.1 km (`Weather.kt` `WeatherRequest.rounded`). A cell of that size is finer than Play's 3 km² approximate threshold, so weather is Precise, not Approximate. The saved coordinates are kept with the list, so the row is not ephemeral. Apple Maps and WeatherKit process them for us, which is not sharing. Optional: a list works with no place. The phone's live position for store arrival is not this tick.
- **Name:** the display name from Google, shown to members of shared lists. **Email:** Google's address, kept by the sign-in service; never shown to others. **User IDs:** the account UUID on what the person writes, and the Google identity behind it.
- **Purchase history:** shared and backed-up list items with quantities, prices and ticks; receipt items read by AI. **Shared** because product names from saved receipts and scanned barcodes go to Open Food Facts, which isn't our processor.
- **Other financial info:** list budgets. **Draft, same type, not a new tick:** Monzo, PayPal and Revolut usernames (optional, shown only to co-members, deletable), settlements on shared lists (who paid whom, how much, when, and whether the recipient confirmed), and recurring shared bills. Personal payments stay on the phone. Frankfurter/ECB rates stored for everyone hold no information about the person; the request is a usage record (below). Policy wording for this is still the owner's draft in `Legal.tsx`.
- **Photos / Files and docs:** a receipt image the person chooses to read with AI (taken with the camera, picked with the system photo picker, or picked from Files), sent through `parse-receipt` to Anthropic, or straight to Anthropic with the person's own key. Not stored by our server. **Draft, same types:** a booking photo, and a booking PDF (or its first page as an image). Recognised OCR text goes with the image. Not ephemeral unless Anthropic zero-retention is confirmed (owner item 3).
- **App interactions:** the shared-list activity feed, "shopping now" presence, alert preferences and mutes, recipe imports, and each server call recorded in `clearlist_api_usage` (time, endpoint, model, token counts, success; linked to the account). Endpoints include receipt and booking reading, link preview, Apple place search, WeatherKit and Frankfurter (`fx`). Kept 90 days, then deleted (owner item 10). Not shared.
- **Other user-generated content:** shared and backed-up lists and their items, notes, events, RSVPs, memberships, invitations (hash only), and plan votes on a shared trip (visible to the trip's members, deleted when the person leaves or deletes the account).
- **Diagnostics:** Google ML Kit's device, app and performance information when scanning.
- **Device or other IDs:** the FCM token (stored by our server while signed in with notifications on), the Firebase installation ID (every launch), ML Kit's per-installation identifiers.

### 2.4 Android Auto Backup (`allowBackup`)

Declare this with the Data safety answers. It is not a new data type and it is not sharing.

`android:allowBackup="true"` is set on the app (`android/app/src/main/AndroidManifest.xml`), with `android:fullBackupContent="@xml/backup_rules"` and `android:dataExtractionRules="@xml/data_extraction_rules"`. Auto Backup and device transfer include only:

- the on-device database `clearlist.db` (personal lists, receipts, loyalty cards, household, store locations, and, until a restore drops them, shared-list copies that can include other members' names);
- the backed-up settings file `datastore/clearlist.settings.preferences_pb`.

The session and the personal Anthropic key are excluded. The copy sits in the person's Google Account under Android's backup. ClearList cannot read it. The privacy policy says this (`Legal.tsx`, "Your device's own backups"). PLAY_DATA_SAFETY treats it as the platform's backup rather than the app's collection, and VERIFICATION.md leaves the extra-tick question to Compliance. Until Compliance says otherwise, do not add ticks for the backup alone; the types the app itself sends are already ticked above. If the form has a notes field, paste: `Android Auto Backup is on (allowBackup=true). It includes clearlist.db and the backed-up settings in the user's Google Account. ClearList cannot read that backup. It is disclosed in the privacy policy and is not shared with ClearList.`

---

## 3. Location permissions (background location)

Play Console ▸ App content ▸ **Sensitive app permissions ▸ Location permissions**. `ACCESS_BACKGROUND_LOCATION` is requested by `core/platform` for store arrival reminders (geofences in Google Play services, `GmsGeofencing`; `StoreArrivalReceiver`).

The in-app disclosure, the paste-ready declaration and the demo-video script are in [BACKGROUND_LOCATION_PLAY_DECLARATION.md](BACKGROUND_LOCATION_PLAY_DECLARATION.md): [what the disclosure says](BACKGROUND_LOCATION_PLAY_DECLARATION.md#what-the-disclosure-says), the [declaration](BACKGROUND_LOCATION_PLAY_DECLARATION.md#declaration), and the [demo video script](BACKGROUND_LOCATION_PLAY_DECLARATION.md#demo-video-script).

The phone's live position for those arrival reminders is processed on the device. `FusedLocationProvider` reads it (`AndroidLocation.kt`) and Google Play services watches the saved stores (`GmsGeofencing`). That position is not sent to ClearList.

Place coordinates are a different path, and Data safety ticks both Location types for them (§2.2). Both rows are **Collected** only. Apple Maps and WeatherKit process them for us, so Shared is —. **Approximate:** the plan-place search centre Apple receives, about 11 km (0.1°), which is coarser than Play's 3 km² threshold. **Precise:** the saved place and a travel time, at the precision they were saved, and weather rounded to 2 decimal places (about 1.1 km). That weather cell is finer than 3 km², so it is Precise. Neither tick is the phone's live GPS.

### 3.4 Foreground location (no form)

`ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`: saving a store where the phone is (Add Store's Use Current Location; "Save Store Location?" after Finish) and a position as shopping starts. Covered by the same declaration if Play asks.

---

## 4. Photo and video permissions

**Nothing to declare.** The Android app requests no photo or video permission: no `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`, `READ_MEDIA_VISUAL_USER_SELECTED` or `READ_EXTERNAL_STORAGE` (Find Receipts in Photos is iPhone only; this check is done). A receipt photo is picked with the system photo picker (Scan Receipt ▸ Choose from Library), which needs no permission and gives the app only the photo chosen; Files uses the system document picker. If Play Console still shows the Photo and video permissions page, the uploaded bundle still has one of those permissions.

---

## 5. Other App content declarations

### 5.1 App access
**All or some functionality is restricted** (shared lists, cloud backup and AI receipt scans need sign-in). Instructions to paste:

```
Most of ClearList works without an account: choose "Continue Without Signing In". To test shared lists, cloud backup and AI receipt scanning, open Settings > Account > Sign In and sign in with any Google account. No ClearList username or password exists. To test joining a shared list, sign in on a second device or account and open an invitation link created from a list's Share button.
```

### 5.2 Ads
**No, my app does not contain ads.** (No ads SDK in the Android dependency graph; none in the iOS project either.)

**Advertising ID:** **No**, the app doesn't use the advertising ID (no `AD_ID` permission in the merged manifest; no analytics or ads SDK).

### 5.3 Target audience and content
- Target age groups: **18 and over**. Don't tick any under-13 group, and don't tick 13–17.
- Could the app unintentionally appeal to children? **No.**
- Store listing and app are not designed for children; not in Designed for Families.

### 5.4 Content rating (IARC questionnaire) hints
- Category: **All Other App Types** (a shopping list and household organiser; the "Utility, Productivity, Communication, or Other" type if the questionnaire offers it).
- Violence, fear, sexuality, nudity, profanity or crude humour, drugs, alcohol or tobacco references, gambling (real or simulated), horror: **No** to all. (Item names are the user's own text.)
- Does the app allow users to interact or exchange content with other users? **Yes**: invited members of a shared list see each other's items, notes, display names and activity. No public profiles, chat or open sharing.
- Does the app share the user's current physical location with other users? **No.** A saved place's coordinates can be on a shared list. That is the place the person set, not the phone's current position.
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
**My app does not have any health features** (see owner item 8 on the nutrition figures).

### 5.10 Data safety
Section 2.

### 5.11 Other declarations that may appear
- **Foreground service types:** none; the app declares no typed foreground service (WorkManager's service is never started in the foreground).
- **Exact alarms:** the app asks for `SCHEDULE_EXACT_ALARM` only, for reminders the user sets, and works with it refused. If Play asks, answer: `Reminders and due-date alerts the user schedules for list items.` Never add `USE_EXACT_ALARM`.
- **Full-screen intent:** not used.
- **App Actions / shortcuts** (M13c): Google reviews the custom intents in `shortcuts.xml` from the Play Console when the app bundle is uploaded.
- **Account deletion (Play's policy):** in-app path Settings ▸ Account ▸ Delete Account for every Android account (Google only); web path `https://clearl1st.mwbm.io/delete-account`. The `delete-account` function removes the auth user, signs out sessions, removes that account's storage objects, and hands items the person added to other people's lists over to those lists' owners.
