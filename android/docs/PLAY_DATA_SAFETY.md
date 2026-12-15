# Play Data safety answers (ClearList for Android)

**Superseded for the form.** Paste the Play Console answers from `PLAY_CONSOLE_ANSWERS.md`. This file is the code-cited reasoning behind those answers, not the sheet to copy into the form.

The answer sheet for Play Console ▸ App content ▸ **Data safety**, derived from what the Android code sends, not from what it is meant to send. Every row cites the code that does it; paths are under `android/` unless they start with `supabase/`, `web/` or `ios/`. Written in M14d (2026-10-30) against the build branch at 02740ed3, plus two features still on their branches when this was written: store locations (M12i, `android/m12ij` at ec91e40a) and travel detection (M12j, `wip/m12j` at e980526d). Re-check §2 and §5 whenever a feature, a library or a backend function changes what leaves the phone: `PlayDataSafetyTest` (`app/src/test`) fails when the merged manifest asks for a permission §5 doesn't list.

Play's terms, as this sheet uses them (Play Console Help, "Provide information for Google Play's Data safety section"):
- **Collected:** sent off the phone by the app or a library in it, to anyone. Data that stays on the phone isn't collected, and needn't be declared.
- **Shared:** handed to a third party. Not sharing: a **service provider** processing it for us (Supabase, Anthropic through our `parse-receipt`, Google's Firebase), a transfer the person starts and expects (sharing an invite link or an export through the share sheet, using their own Anthropic key), and data shown to people the person invited to a list.
- **Ephemeral:** kept in memory only as long as one request needs it. Declared, but not shown on the listing.
- **Optional:** the person can use the app without it (ClearList works fully signed out: "Continue Without Signing In").

---

## 1. Form, first page

| Question | Answer | Why (code) |
|---|---|---|
| Privacy policy URL (App content ▸ Privacy policy, and the Data safety form) | **https://clearl1st.mwbm.io/privacy** | The website's `PrivacyPage` (`web/src/pages/Legal.tsx`, routed in `web/src/App.tsx`). The app links it at Settings ▸ About ▸ Privacy Policy (`ShareLinks.PRIVACY`, core/network ShareLinks.kt; `SettingsSections.kt` `aboutSection`), as Play's User Data policy asks for a link inside the app. **The policy doesn't cover Android yet: §7.** |
| Does your app collect or share any of the required user data types? | **Yes** | §2. |
| Is all of the user data collected by your app encrypted in transit? | **Yes** | Every destination is HTTPS or WSS: Supabase REST, Auth, Edge functions and Realtime (`SupabaseConfig.PRODUCTION`, core/network SupabaseConfig.kt:16, `wss://` realtime), Anthropic (`AnthropicReceipts.ENDPOINT`, AnthropicReceipts.kt:67), Open Food Facts (`OpenFoodFacts.SEARCH_ENDPOINT`, OpenFoodFacts.kt:46; `BarcodeLookup.BASE_URL`, BarcodeLookup.kt:29), recipe pages (`RecipePageFetcher.fetch` refuses anything but https to a public host, RecipePageFetcher.kt:90-97), Firebase and ML Kit (HTTPS, per Google's disclosures). No `networkSecurityConfig` and target SDK 37, so Android refuses cleartext. |
| Which methods of account creation does your app support? | **OAuth** (Sign in with Google) | Google through Credential Manager (`AuthClient.signInWithIdToken`; API_CONTRACT §1.7), the only sign-in on Android (owner decision 2026-11-06: no Sign in with Apple on Android). No passwords. An account is optional. |
| Delete account URL | **Owner step, §6.3.** Until the website has an Android-ready page, enter https://clearl1st.mwbm.io/support (it names only the iPhone app today, so Play may refuse it). | Play wants a page naming the app as listed, how to ask for deletion without the app, and what is deleted and kept. |
| Do you provide a way for users to request that some or all of their data is deleted, without requiring them to delete their account? | **Owner decision, §9 D-c.** Recommended: **Yes, by email** (the policy already offers "access requests, corrections, or help with deletion" at feedback@clearlist.app). If the owner won't handle such requests, answer **No**. | In the app, deleting a personal list or item deletes the phone's copy only: the personal backup only ever upserts, so the server copy stays until the account goes (API_CONTRACT §8; `PersonalBackup.upload`, PersonalBackup.kt:151; pinned by `ListRepositoryTest` "personal lists change here and tell the server nothing" and "deleting one item of a personal list tells the server nothing"). An owner deleting a shared list soft-deletes it on the server (`deleted_at`, `SupabaseRest.softDeleteList`, SupabaseRest.kt:129): the row stays. |
| Independent security review | No | |

---

## 2. Data types

One row per Play data type. "—" in Collected means not collected; the reason is in §4.

### 2.1 Declared

| Play type | Collected | Shared | Ephemeral | Required or optional | Purposes | What exactly, and where it goes (code) |
|---|---|---|---|---|---|---|
| **Personal info ▸ Name** | Yes | No | No | Optional (signed in only) | App functionality; Account management | The display name: Google's name fills an empty profile at sign-in (`AuthClient.upsertProfile`, the PATCH with `display_name=is.null`); the person sets it with `set_display_name` (`SupabaseRest.setDisplayName`, SupabaseRest.kt:309), which also writes it on every list membership (`list_shares.display_name`). It is shown to the members of lists the person shares or joins (realtime presence `name`, RealtimeClient.kt:481-489; `list_activity.user_name`; `list_items.added_by`, `checked_by` and `assignee_name` carry the name as text). Supabase Auth also keeps the provider's profile claims (name, and for Google a profile-picture URL) in the auth user's metadata; the app never reads the picture. |
| **Personal info ▸ Email address** | Yes | No | No | Optional | Account management | The sign-in provider's email, kept by Supabase Auth and copied to `clearlist_profiles.email` (`upsertProfile`, AuthClient.kt:457; the `handle_new_user` trigger, API_CONTRACT §1.3). Apple's may be a relay address. Never shown to other people. |
| **Personal info ▸ User IDs** | Yes | No | No | Optional | App functionality; Account management; Fraud prevention, security, and compliance | The Supabase account id (a UUID) on every row the person writes (`user_id`, `invited_by`, `last_modified_by`), in presence (`user_id`), and in the receipt-scan allowance (`clearlist_scan_balance`, SupabaseRpc.kt:141; `parse-receipt` reserves scans per account, `supabase/functions/parse-receipt/handler.ts:134-144`). Supabase Auth keeps the Google or Apple account's subject id as the identity behind it. Deleting the account sends a fresh Google ID token to prove it's the owner (`AccountDeletion`, core/network AccountDeletion.kt:43; API_CONTRACT §3.11). |
| **Financial info ▸ Purchase history** | Yes | **Yes: Open Food Facts** (owner may argue otherwise, §9 D-d) | No | Optional | App functionality | (a) Shopping-list items with quantities, prices and ticks, for lists the person shares (SYNC_SPEC; `SupabaseRest.upsertListItemRows`/`patchListItemRow`, SupabaseRest.kt:87-103) and for personal lists backed up while signed in (`PersonalBackup.syncAll`, PersonalBackup.kt:92, run at launch and foreground, AppStartupSteps.kt:67-72). (b) Receipt photos read by AI (§ Photos), whose reply is the receipt's items and prices; the receipts themselves are kept on the phone (Room `receipts`). (c) **Shared:** item names from saved receipts, Analytics' nutrition and the AI export are sent as search terms to Open Food Facts (`NutritionRepository.nutrition`, NutritionRepository.kt:33-60, over `OpenFoodFacts.searchUrl`, OpenFoodFacts.kt:52), and a scanned barcode's number to its product API (`BarcodeLookup`, BarcodeLookup.kt:29). No account id goes with them, but Open Food Facts sees the phone's IP address and isn't our processor. |
| **Financial info ▸ Other financial info** | Yes | No | No | Optional | App functionality | A list's budget (`grocery_lists.budget`), sent with shared and backed-up lists (API_CONTRACT §2.1). Loyalty cards stay on the phone (§4). |
| **Financial info ▸ Other financial info** (**DRAFT, M8, not yet approved by the owner**) | Yes | No | No | Optional | App functionality | Payment usernames (Monzo, PayPal, Revolut: optional, set by the person, shown only to co-members of a shared list through `clearlist_payment_links`, deletable; API_CONTRACT §1.8). Settlements on shared lists: who paid whom, how much, when, and whether the recipient confirmed it (API_CONTRACT §2.11, §5.21). Recurring bills on shared lists: their amounts, shares and schedules (API_CONTRACT §2.12). Personal payments and personal bills stay on the phone (§4). The ECB rates fetched through our `fx` function carry no data about the person; the request is counted against the account (to confirm: whether that count is a data type, and its retention). |
| **Photos and videos ▸ Photos** | Yes | No | **No** (recommended; §9 D-e) | Optional | App functionality | A receipt the person scans, picks with the system photo picker or from Files, sent as a JPEG to read it with AI: to our `parse-receipt` function, which passes it to Anthropic and keeps nothing of it (`SupabaseRpc.parseReceipt`, SupabaseRpc.kt:148; `supabase/functions/parse-receipt/handler.ts:155-224`: no storage, only a usage row, §2.1 App interactions), or, with the person's own Anthropic key (Settings ▸ Receipt AI), straight to Anthropic (`AnthropicReceipts`, AnthropicReceipts.kt:67; `ReceiptScanning`, core/data ReceiptScanning.kt). Our server holds it only for the request, but Anthropic's API keeps inputs for a while under its own terms, so "ephemeral" is safe only if the owner confirms zero retention with Anthropic. Item photos stay on the phone (§4). **DRAFT (M9b, owner to confirm):** a booking photo the person takes or picks goes the same way, as a JPEG with `mode: "booking"` (`SupabaseRpc.parseBooking`); the server keeps nothing of it (§9 D-e and D-n). |
| **Files and docs** | Yes (conservative) | No | No | Optional | App functionality | A receipt picked from Files (`ActivityResultContracts.OpenDocument`, feature/receipts ReceiptScannerScreen.kt:184) is sent the same way, as an image. If the owner reads that as Photos only, answer No here. **DRAFT (M9b, owner to confirm):** a booking PDF picked from Files, or shared from another app (`ShareActivity`, feature/share), is sent the same way: as `pdfBase64` when it has at most 10 pages and 4.5 MB, else page 1 as a JPEG (`SupabaseRpc.parseBooking`). |
| **Messages ▸ Emails** (M9b) | **DRAFT: Yes** (owner to decide, §9 D-m) | No | **No** (§9 D-n) | Optional | App functionality | Booking text the person pastes, or shares from a mail app, which can be an email's content. It is sent as a plain-text document to our `parse-receipt` function (`SupabaseRpc.parseBooking`, `BookingImporter`), which passes it to Anthropic and keeps nothing of it, as for receipts: only a usage row (§2.1 App interactions). If the owner doesn't read pasted email text as "Emails", remove this row and keep the Files and Photos answers. |
| **App activity ▸ App interactions** | Yes | No | No | Optional | App functionality; Fraud prevention, security, and compliance | Shared lists' activity feed: who added, ticked, gave or deleted what, joined or left (`SupabaseRest.logActivity`, SupabaseRest.kt:261; `list_activity`). "Is shopping now" presence (RealtimeClient.kt:481-489). Alert reports that start pushes to other members (`list-notify`, `SupabaseRpc.notifyList`, SupabaseRpc.kt:123). Alert preferences and per-list mutes (`clearlist_set_notification_prefs`, `clearlist_set_list_muted`, SupabaseRpc.kt:81-107). Recipe imports (`recipe_imports`, `SupabaseRest.recordRecipeImport`, SupabaseRest.kt:323). Each AI receipt scan's outcome, model, token counts and time, kept for the monthly allowance and abuse limits (`clearlist_api_usage`, `handler.ts:160-171`). Booking scans (M9b) are recorded the same way, in the same allowance. |
| **App activity ▸ Other user-generated content** | Yes | No | No | Optional | App functionality | Shared and backed-up lists: names, emoji, colours, items, quantities, units, aisles, notes, due dates, who an item is given to, event date and place, RSVPs (`clearlist_set_rsvp`, SupabaseRpc.kt:109), memberships and roles, invite links (only a hash of the token is kept, API_CONTRACT §2.4). Shown only to the people the person invited. Ideas-board votes on a shared trip (M9c; `clearlist_set_plan_vote`, `SupabaseRest.setPlanVote`, `core/network` `VoteRows.kt`): the person's thumbs-up on a plan, with their account id, visible to the trip's members (viewers included) and to no one else; the server deletes them when the person leaves or is removed from the trip, or deletes the account (API_CONTRACT §2.12). Not shared with third parties. Item notes reach other members' phones as push alerts ("X on milk: …", API_CONTRACT §3.12); if the owner reads that as messaging, also declare Messages ▸ Other in-app messages with the same answers. |
| **App info and performance ▸ Diagnostics** | Yes | No | No | Optional | Analytics | **ML Kit** (text recognition for receipts and Scan List, barcode scanning) sends Google device and app information, per-installation identifiers, API configuration and latency "for diagnostics and usage analytics", over HTTPS, and doesn't pass it on (Google, "ML Kit: data disclosure", developers.google.com/ml-kit/android-data-disclosure). It runs only when the person scans. No crash reporter or analytics SDK is in the app (the release dependency graph, `app/build/reports/licensee/androidRelease/artifacts.json`, has no Crashlytics, Analytics or measurement library). |
| **Device or other IDs** | Yes | No | No | **Required** in a build with Firebase (§9 D-f) | App functionality; Analytics | (a) The FCM registration token, from Firebase (`FirebasePushMessaging.token`, app push/FirebasePushMessaging.kt:27), stored by our server for shared-list alerts while signed in with notifications allowed (`ListAlerts.uploadToken`, core/sync ListAlerts.kt:173; `clearlist_register_push_device`, SupabaseRpc.kt:60; `clearlist_push_devices`), removed at sign-out (`unregisterPushDevice`, :76). (b) The Firebase installation ID that Firebase Installations makes for FCM, sent to Firebase at launch in a build given a `google-services.json` (D3), signed in or not: Firebase's auto-init isn't turned off. (c) ML Kit's per-installation identifiers (Diagnostics above). |

### 2.2 Not collected

| Play type | Answer | Why |
|---|---|---|
| Location ▸ Approximate, Precise | **Collected, not shared.** The form ticks are in `PLAY_CONSOLE_ANSWERS.md` §2.2–2.3, which supersede this row. | The phone's live position for store arrival stays on the device (`LocationService.kt`, `FusedLocationProvider`, `GmsGeofencing` in `AndroidLocation.kt`). Place coordinates do leave it. Weather rounded to 2 decimal places (about 1.1 km) is Precise, because that cell is finer than Play's 3 km² threshold. The plan-place search centre Apple receives (about 11 km) is Approximate. Apple Maps and WeatherKit process them for us, so Shared is —. Background location still needs Play's declaration: §8. |
| Calendar ▸ Calendar events | **Not collected** | Travel detection (M12j) reads the next 60 days' events on the phone (`AndroidCalendarEvents`, `TravelDetectionService.scanCalendar`, wip/m12j) and keeps the trips it finds in Room for Home's card. A packing list the person then makes is a list like any other (user content above), named after the destination. |
| Audio ▸ Voice or sound recordings | **Not collected** | The add bar's mic hands the audio to Android's speech recogniser, on the device where Android 12+ has one for the language, else the phone's default recognition service (`AndroidSpeechRecognition`, core/platform AndroidSpeechRecognition.kt:13-51). The app gets text back and never has the audio. A network recogniser is the platform's (Google's), under the person's own settings, as Apple's is on iOS. |
| Photos (item photos, the library) | Covered above | An item's photo is kept on the phone and never sent, shared lists included (`ItemDetailViewModelTest` "a picked photo is kept on this device, shown, and removed, and none of it is sent"). The app never reads the photo library itself: photos come one at a time through the system photo picker, which needs no permission. (Find Receipts in Photos is iPhone-only, §8.2.) |
| Personal info ▸ Address, Phone number, Race and ethnicity, Political or religious beliefs, Sexual orientation, Other info | Not collected | Household members (a name, an emoji and a colour each) and loyalty cards (numbers, points) are Room only (`RoomHouseholdStore`, `RoomLoyaltyCardStore`). |
| Financial info ▸ User payment info, Credit score | Not collected | No payments. Receipts' payment method stays in Room. |
| Health and fitness | Not collected | Nutrition figures come *from* Open Food Facts and stay in Room's cache. |
| Messages ▸ Emails, SMS or MMS | Not collected, **except booking text (M9b, DRAFT: §2.1 Messages ▸ Emails)** | Send Feedback opens the person's mail app (`FEEDBACK_MAIL`); nothing is sent by the app. |
| Contacts | Not collected | Invites go out through the share sheet; the app never reads contacts. |
| App activity ▸ In-app search history, Installed apps, Other actions | Not collected | Searches run on the phone. The manifest's `<queries>` names only the speech-recognition service so Android 11+ shows it to the app. |
| Web browsing history | Not collected | A recipe link the person pastes is fetched by the phone from that site (`RecipePageFetcher`); the address isn't sent to us. |
| App info and performance ▸ Crash logs, Other app performance data | Not collected | No crash reporter. |

---

## 3. Where data goes

| Recipient | Role | What | When |
|---|---|---|---|
| Supabase (our backend: Postgres with row-level security, Auth, Realtime, Edge functions) | Service provider | Account, profile, shared and backed-up lists, memberships, invites, feed, RSVPs, push tokens and preferences, scan usage | Signed in; signed out, only a shared recipe fetched by its code, with the public key (`SupabaseRpc.fetchRecipe`, SupabaseRpc.kt:167-193) |
| Anthropic | Service provider (through `parse-receipt`); the person's own processor with their own key | Receipt images; **DRAFT (M9b): booking text, PDFs and photos** (the person's own key is not used for bookings) | When the person reads a receipt or a booking with AI |
| Open Food Facts | **Third party** | Product names (from receipts, analytics, the AI export) and scanned barcodes | Receipt save, Analytics' nutrition, a barcode scan |
| Google: Credential Manager / Sign in with Google | Sign-in provider | The person's Google account, chosen in Google's own sheet | Sign-in and account deletion |
| Google: Firebase Cloud Messaging and Installations | Service provider | Installation id, FCM token, app version | Launch, in a build with Firebase (D3) |
| Google: ML Kit | SDK provider (diagnostics) | Device and app information, per-installation ids, performance | Receipt and barcode scanning |
| OpenFreeMap (`tiles.openfreemap.org`: the Day map's style and tiles) | **Third party** (DRAFT, M9a: owner to confirm) | The device's IP address and the map area viewed, in tile requests; nothing from the app's data | While the Day map is open (Android) |
| Recipe websites | The site the person chose | An HTTPS GET from the phone | Recipe import from a link |
| Android backup (the person's Google account) | Platform, not us | `clearlist.db` and the backed-up settings (`res/xml/data_extraction_rules.xml`, `backup_rules.xml`; `BackupRulesTest`) | Android's schedule, if the person has backup on |

Android's own backup: Auto Backup and device transfer carry the database (lists, receipts, loyalty cards, household, store locations) and the backed-up settings to the person's Google account, end-to-end encrypted with the screen lock where the phone has one; secrets and sync state never go (STATUS M5d). We can't read it; this sheet doesn't declare it as our collection (as iOS doesn't declare iCloud), but the privacy policy should say it happens (§7). `disableIfNoEncryptionCapabilities` is off, so a phone without a screen lock backs up without that encryption (owner decision noted in M5d).

---

## 4. Kept on the phone only

Not declared, because none of it leaves the phone through the app: personal lists while signed out (and every list before Back Up Unassigned Personal Lists adopts it); receipts, their lines and their photos (Android never stores a receipt photo); purchase history and learned store routes; loyalty cards; household members; store locations and visits (M12i); calendar events and detected trips (M12j); leave reminders and their records, the Now and next widget and its ongoing notification, and the Day map's tile cache (DRAFT, M9a; to confirm where MapLibre keeps the cache); item photos; remembered emoji and learned custom items; the nutrition cache; settings; the session and the personal Anthropic key (sealed with a Keystore key in the no-backup directory, `EncryptedSecretStore`); speech (handed to the platform, above). Booking import (M9b) keeps two more things on the phone: the **booking inbox** (shared booking text and PDFs wait in `filesDir/booking-inbox`, which the backup rules don't include, until the person adds or discards them, and are swept 7 days after they were shared: `BookingInboxStore.SWEEP_AFTER`), and the **calendar export** (a `.ics` written to `cacheDir/exports`, which the person shares from the share sheet; nothing sends it). (To confirm: nothing sweeps exported `.ics` files, so the system clears them with the cache.)

---

## 5. Permissions in the manifest

Every permission in the release build's merged manifest (`app/build/intermediates/merged_manifest/release/…`, the debug one is the same), with its reason. `PlayDataSafetyTest` reads this table: a permission the manifest gains fails it until a row is added here. The last two location rows and `READ_CALENDAR` arrive with M12i and M12j.

| Permission | From | Why | Asked | Play declaration or risk |
|---|---|---|---|---|
| `android.permission.INTERNET` | app (declared since M14d; also Firebase, Play services) | Every request above | Install-time | None |
| `android.permission.ACCESS_NETWORK_STATE` | firebase-messaging, play-services-cloud-messaging; org.maplibre.gl:android-sdk-opengl (M9a) | FCM checks connectivity; the Day map's MapLibre checks it before loading tiles | Install-time | None |
| `android.permission.ACCESS_WIFI_STATE` | org.maplibre.gl:android-sdk-opengl (M9a Day map) | MapLibre reads whether the connection is Wi-Fi for its tile requests; the app reads no Wi-Fi details | Install-time | None |
| `android.permission.WAKE_LOCK` | firebase-messaging, play-services-cloud-messaging | FCM delivers a message while the phone sleeps | Install-time | None |
| `com.google.android.c2dm.permission.RECEIVE` | firebase-messaging | Receiving FCM messages | Install-time | None |
| `android.permission.POST_NOTIFICATIONS` | core/platform; firebase-messaging | Reminders, due items, shared-list alerts, store arrival, shopping progress (`ClearlistNotifications`) | Runtime (13+): the first shared list, the Schedule sheet, Shared List Alerts, store arrival setup (inventory §5.31) | None |
| `android.permission.POST_PROMOTED_NOTIFICATIONS` | core/platform | The shopping notification as an Android 16 Live Update (M10c) | Install-time | None |
| `android.permission.SCHEDULE_EXACT_ALARM` | core/platform | Due reminders and list reminders at their minute (`AlarmManagerDueReminderAlarms`); Android 14+ denies it until the person allows "Alarms & reminders", and an inexact window is used meanwhile | Settings page (14+) | **Low.** A user-facing reminder justifies it; no Play form. Not `USE_EXACT_ALARM`, which Play keeps for alarm-clock and calendar apps. |
| `android.permission.RECEIVE_BOOT_COMPLETED` | app; work-runtime | Re-arming reminders (`RearmRemindersReceiver`) and, with M12i, geofences (`StoreArrivalReceiver`) after a reboot | Install-time | None |
| `android.permission.FOREGROUND_SERVICE` | work-runtime | WorkManager's `SystemForegroundService`; the app never calls `setForeground`, and declares no `FOREGROUND_SERVICE_*` type | Install-time | **None needed:** Play's foreground-service declaration is for typed foreground services, which the app has none of. Revisit if a worker ever runs in the foreground. |
| `android.permission.RECORD_AUDIO` | core/platform | The add bar's mic (M12l, `AndroidSpeechRecognition`) | Runtime, at the first tap of the mic | **Low.** No Play form. Data safety: Audio not collected (§2.2). Don't add audio recording elsewhere without revisiting §2. |
| `android.permission.CAMERA` | feature/barcode, feature/receipts | The barcode scanner, Scan Paper Receipt and Scan List's Take a Photo (CameraX; Scan List's photo is read on the phone by ML Kit and never leaves it) | Runtime, when one opens | None. `uses-feature` camera entries are `required="false"`, so phones without a camera still install. |
| `android.permission.USE_BIOMETRIC` | androidx.biometric, through androidx.credentials | Credential Manager may confirm a passkey with the screen lock | Install-time | None; the app never asks for biometrics itself. |
| `android.permission.USE_FINGERPRINT` | androidx.biometric | Its pre-Android 9 twin | Install-time | None. |
| `com.mwbm.clearlist.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | androidx.core | AndroidX's guard for receivers registered at run time (signature-level, this app only) | — | None |
| `android.permission.ACCESS_FINE_LOCATION` | core/platform (M12i) | Saving a store where the person stands and its geofence | Runtime, Enable Location on Store Locations | Part of §8.1. |
| `android.permission.ACCESS_COARSE_LOCATION` | core/platform (M12i) | Asked with fine, as Android 12+ requires | With fine | Part of §8.1. |
| `android.permission.ACCESS_BACKGROUND_LOCATION` | core/platform (M12i) | Arrival alerts: Android reports a geofence entry only to an app allowed location all the time | Runtime, second step ("Allow all the time"), Android 10+ | **High (§8.1).** Location permissions declaration, a video, and a prominent in-app disclosure. |
| `android.permission.READ_CALENDAR` | core/platform (M12j) | Travel detection reads the next 60 days' events on the phone | Runtime, when Settings ▸ Calendar Scanning is turned on | **Low (§8.4).** Not a restricted permission; no form. |

---

## 6. Deletion

### 6.1 In the app

Every delete iOS offers on user data has its Android twin with tests (audited in M14d against `ios/Clearlist`): lists (Home swipe and menu, with Undo), templates, archived lists, items (swipe, menu, Item Details, Clear Collected), a shared list's Stop Sharing, Leave List, Remove Member and Revoke Invite, an RSVP's "No Reply", event details, budgets, assignments, item photos and emoji, receipts, Clear Purchase History, Reset Learned Route, loyalty cards, household members, store locations (M12i), tracked baskets, the personal Anthropic key, Sign Out and **Delete Account**. What each reaches:

| Action | On the phone | On the server |
|---|---|---|
| Delete a personal list or item | Gone (after the Undo window) | **Nothing is sent.** The personal backup only upserts (API_CONTRACT §8), so a backed-up copy stays until the account is deleted. Same on iOS. |
| Owner deletes a shared list | Gone | Stop Sharing, then `deleted_at` on the list (a soft delete: the row stays, members lose it) (`SharedListSyncEngine.deleteList`, SharedListSyncEngine.kt:824-846) |
| Delete a shared item, Clear Collected on a shared list | Gone | `deleted_at` on each item (a tombstone; the row stays so other phones learn of it) |
| Leave List, Remove Member | The copy goes | The membership row is deleted; the person's assignments on that list are cleared by trigger, and their ideas-board votes on the trip's lists are deleted by trigger (`list_shares_release_votes`, M9c) |
| Revoke Invite | — | `revoked_at` set |
| Clear the Anthropic key | Removed from the sealed store | — |
| Sign Out | Session replaced with a signed-out record; shared copies hidden (kept in Room for the next sign-in to the same account) | This phone's push token unregistered |
| **Delete Account** (Settings ▸ Account) | The account's shared copies, queues and journals removed (`SharedListSyncEngine.kt:238-256`); personal lists, receipts and the rest stay on the phone, still marked as the deleted account's so no other account backs them up | `delete-account` (§6.2) |

Delete Account confirms with Google (M12e). Android signs in with Google only (owner decision 2026-11-06), so every account the Android app lets people create or use has this in-app path, as Play requires. An account that signs in only with Apple (made on an iPhone) can't sign in on Android and is deleted in the iPhone app or by email (§6.3).

### 6.2 What `delete-account` removes (`supabase/functions/delete-account/index.ts`)

It checks the fresh Google proof (Apple's, from the iPhone), records a deletion ledger row, signs out every session, removes the account's storage objects, hands the person's items in **other people's** lists over to those lists' owners (`clearlist_handover_shared_items`, `supabase/migrations/20260926182918_account_deletion_lifecycle.sql:126-140`), and deletes the auth user, which cascades to the profile, owned lists and their items, memberships, invites, feed entries, RSVPs, push devices and plan votes (`plan_votes.user_id`, cascade). Kept: a ledger row with no user id, only a hash of the request, so a lost reply can be retried safely; items the person added to others' lists (re-owned by the list's owner), and on them, as text, the name they were added or ticked by (`added_by`, `checked_by`) and the names in other members' feed entries about them (`target_name`). The privacy policy should say so (§7).

### 6.3 On the web (owner step)

Play wants a page, entered in the Data safety form, where someone can ask for their account and data to be deleted without the app. The website's `/support` and `/privacy` (`web/src/pages/Legal.tsx`) only tell iPhone users to use Settings → Delete account, and offer email for older email accounts. It needs a section (an anchor on `/support` or `/privacy` will do) that:
- names **ClearList** as listed on Google Play and the developer;
- says how to delete in the Android app (Settings ▸ Account ▸ Delete Account) and in the iPhone app;
- says how to ask without the app: email feedback@clearlist.app from the address linked to the account (Google or Apple; Apple's may be a relay), and how ownership is checked;
- says what is deleted and what is kept (§6.2), that personal lists also stay on the person's own phones, and how long it takes.

---

## 7. Where the privacy policy doesn't cover Android, or doesn't match the app (owner steps)

`web/src/pages/Legal.tsx` `PrivacyPage`, "Last updated 26 September 2026". Each is an edit to the website (not done here: `web/` belongs to the website's owner).

1. **It names only Apple platforms.** "Personal lists and app data may sync between your Apple devices through iCloud" and "In the iPhone app, use Settings → Delete account". Name ClearList for Android, and Android's deletion path (Settings ▸ Delete Account).
2. **Sign-in providers.** Say the account comes from Google (Android and iPhone) or Apple (iPhone only), and what each shares (name, email; Supabase keeps the provider's profile details, including Google's picture URL).
3. **The personal-list backup isn't mentioned.** Signed in, both apps upload personal lists and their items to our server (write-only, never restored; API_CONTRACT §8), and deleting a list in the app doesn't delete that copy; only account deletion does. The policy says only that shared lists are stored with Supabase.
4. **Receipt scanning.** It says "the image and recognised text are sent"; the apps send the image only. Add the own-key path (straight to Anthropic under the person's own Anthropic account, signed out too), the 4-a-month allowance and the usage record kept for it (`clearlist_api_usage`), and whether Anthropic keeps images.
5. **Open Food Facts isn't named.** Product names from receipts and scanned barcodes go to Open Food Facts for nutrition and product details (iOS too). It is a third party, not our processor.
6. **Push notifications.** Google's Firebase Cloud Messaging (Android) and Apple's push service (iOS): the device token stored with the account, notification preferences and per-list mutes, removed at sign-out.
7. **Location.** "Optional location features use device location" should say that on Android it includes location in the background for arrival alerts, that store locations stay on the phone (and in the person's Android backup), and that nothing about where the person is reaches us.
8. **Calendar, microphone, camera and photos** aren't mentioned: travel detection reads the calendar on the phone; the mic uses the phone's speech recogniser (which may be Google's online service, as Apple's is on iOS). (Android reads no photo library: Find Receipts in Photos is iPhone-only, §8.2.)
9. **Google's SDK diagnostics.** ML Kit sends Google device and performance information (§2.1 Diagnostics); Firebase makes an installation id.
10. **Android backup.** Lists, receipts and settings can be in the person's Google backup, as iOS's are in iCloud.
11. **Retention and deletion** need the detail Play's account-deletion policy asks for: what is deleted, what is kept after deletion (§6.2: the anonymous ledger row; items and names left in other people's lists), and how long deletion takes.
12. **Play's User Data policy** wants the developer named, a privacy contact, the kinds of parties data is shared with (§3), and how data is kept safe (HTTPS everywhere, row-level security, secrets sealed on the device). The page names none of these but the contact email.
13. **Terms.** Neither the website nor either app has terms of use; Play doesn't require them (owner decision whether to add a page and an About row on both apps).
14. **The page is a client-side route.** `/privacy` serves `index.html` and the text appears once JavaScript runs (`web/public/.htaccess`). Play's review loads it in a browser, so this works, but a static `privacy.html` (as `/join` and `/get` have) would also read without JavaScript.
15. **iOS's in-app privacy link: done (UI clean-up, pass 4).** App Review guideline 5.1.1(i) asks for one "within the app in an easily accessible manner"; iOS's About now has the same Privacy Policy row as Android's, before Credits (ViewsSettingsView.swift:963-967, `ShareLinks.privacy`).
16. **Day map, Optimise and leave reminders (M9a; DRAFT, not yet approved).** The wording drafted for `web/src/pages/Legal.tsx` (a JSX comment marks it there): on Android the day map loads its tiles from OpenFreeMap, which receives the device's IP address and the map area viewed, and Clearlist stores none of it. On iPhone, Optimise Day sends the coordinates of the day's places, and the departure time for drive and transit, to our server for travel times, as Android already does for travel between plans (`places` `eta`, API_CONTRACT §3.15). Leave reminders, the Now and next widget and the Live Activity or ongoing notification stay on the device. (to confirm: whether the policy should name the place-search and travel-time service, which the current page doesn't, or leave it under "server providers".)
17. **Booking import (M9b, DRAFT).** The policy should say that booking text, a photo or a PDF is sent through our server to Anthropic to read its dates, places and references and isn't stored; that a shared booking waits on the phone until it's added or discarded, and is removed after seven days at most; and that calendar files are made on the device and go only where the person shares them. The draft paragraph is in `web/src/pages/Legal.tsx`, marked as not yet approved.

---

## 8. Play declarations and policy risks (owner steps)

### 8.1 Background location (M12i), **high**
Play Console ▸ App content ▸ Sensitive app permissions ▸ Location permissions: declare `ACCESS_BACKGROUND_LOCATION` for **arrival alerts** ("When you arrive at a store you saved, ClearList reminds you of the list linked to it, even when the app is closed"), why background is needed (Android reports a geofence entry only to an app allowed location all the time), and a short video: turning arrival alerts on, the disclosure, "Allow all the time", and an alert arriving with the app closed. Play also wants a **prominent in-app disclosure** right before the background request (what is accessed, that it is used when the app is closed, for which feature), with an explicit yes; iOS shows none before its second prompt. **Built (2026-11-06, owner decision, STATUS M12i):** before every "Allow all the time" request, Store Locations shows "Location in the Background": "ClearList uses your location in the background, even when the app is closed, to notice when you arrive at a store you saved and remind you of its list." with Not Now and Continue; only Continue goes on to Android's request, and Not Now (or Back) asks nothing. The declaration and its video (showing this disclosure) remain owner steps.

### 8.2 Photos (`READ_MEDIA_IMAGES`), **resolved**
**Find Receipts in Photos is iPhone-only, by owner decision (2026-11-06).** Android has no such feature: the setting, Home's receipt-detected card, the photo-library scan (`MediaStoreReceiptPhotoLibrary`, `ReceiptPhotoDetection`) and `READ_MEDIA_IMAGES`, `READ_MEDIA_VISUAL_USER_SELECTED` and `READ_EXTERNAL_STORAGE` are gone (PLAN §6.3). Receipts are scanned with the camera, picked one at a time with the system photo picker, or opened from Files, none of which needs a permission, so there is no Photo and Video Permissions declaration to make. `PlayDataSafetyTest` fails if the merged manifest gains a photo permission again.

### 8.3 Exact alarms, **low**
`SCHEDULE_EXACT_ALARM` only, for reminders the person sets; the app copes when it is refused (an inexact window). M9a's leave reminders (on by default, `clearlist.trip.leaveReminders`) are set by the app from the person's timed plans and their travel time, and use the same permission (to confirm with the owner whether "reminders the user schedules" still answers the form, or needs other wording). No declaration expected; if Play Console's App content shows an exact-alarm question, answer "reminders the user schedules". Never add `USE_EXACT_ALARM`.

### 8.4 Microphone and calendar, **low**
`RECORD_AUDIO` and `READ_CALENDAR` aren't restricted permissions and need no form. Both are asked at the moment of use (the mic's first tap; Calendar Scanning's switch), which is Play's expectation. Neither's data leaves the phone through the app (§2.2), so the Data safety answers stay "not collected"; keep it that way or revisit §2.

### 8.5 Account deletion, **blocking**
In-app: every Android account, as Android signs in with Google only (§6.1). Web: the page in §6.3, entered as the Data safety form's delete-account URL.

### 8.6 Other App content items
- **Ads:** no ads.
- **Target audience:** not for children (owner to confirm the age groups).
- **Government apps, financial features, health:** none.
- **App Actions** (M13c): Google reviews `shortcuts.xml`'s custom intents in the Play Console.
- **Foreground service types:** none (§5).

---

## 9. Owner decisions and steps, in one list

- **D-a Privacy policy:** rewrite `/privacy` for Android and the gaps in §7, then update "Last updated".
- **D-b Web deletion page** (§6.3) and its URL in the form.
- **D-c Partial deletion question** (§1): "Yes, by email" if requests to feedback@clearlist.app will be honoured, else "No".
- **D-d Open Food Facts:** declared here as sharing Purchase history (conservative). The alternative reading (anonymous lookups, no account data) is the owner's to take; the privacy policy must name Open Food Facts either way.
- **D-e Receipt photos ephemeral:** "No" unless Anthropic zero data retention is confirmed for the server's key.
- **D-f Firebase at launch:** the installation id goes to Firebase for everyone in a build with `google-services.json`. Setting `firebase_messaging_auto_init_enabled` to false and starting FCM only at sign-in would make Device IDs optional; until then answer Required.
- **D-g Apple account deletion on Android** (STATUS M12e): **moot**. The owner decided on 2026-11-06 that Android has no Sign in with Apple, so no Android account is an Apple one and Delete Account always confirms with Google.
- **D-h Background-location disclosure** (STATUS M12i; §8.1): the disclosure is built (2026-11-06); the Play declaration with video remains.
- **D-i Find Receipts in Photos on Android** (§8.2): **decided** 2026-11-06, iPhone-only; removed from Android with its permissions.
- **D-j iOS:** **done** (UI clean-up, pass 4): an About ▸ Privacy Policy row like Android's (§7.15).
- **D-k Terms of use:** none on either platform (§7.13).
- **D-l M8 balances and payment links (DRAFT, for the owner; design `docs/plans/designs/M8-balances.md` §12.2):** the
  "Other financial info" row of §2.1 is a draft. Check: payment usernames and settlements count as shared only with the
  list's members (not third parties), so "Shared: No" holds (to confirm). The **App Store privacy label** draft is
  "Other Financial Info", linked to the user, for app functionality (`PrivacyInfo.xcprivacy`'s
  `NSPrivacyCollectedDataTypeOtherFinancialInfo`; an owner decision). The Play financial-features declaration should
  still say no: ClearList calculates and opens the payee's own link, and never moves money (plan §9). The bills of M7
  are not in §2.1 yet (to confirm: the owner's M7 answers, which the M7 design's draft paragraph lists).
- **Grocery splits (holiday M9.9), no new data type.** A split is a shared bill (the M7 question above). It also carries the scanning device's random receipt id (`bills.receipt_id`, a random UUID lowercase, with no receipt content and no link to the receipt, which stays on the phone) and it is sent only on that bill's insert. Receipt ids are random identifiers and go with the shared bill they sit on, under the same answer. "I didn't have any" (M9.10) adds a flag on a claim row (`had_none`), which carries no amount. No new permission and no new SDK.
- **D-m Booking text as "Emails"** (M9b, §2.1 and §2.2): declared as Messages ▸ Emails, collected and not shared, on the conservative reading that pasted or shared email text is an email. Decide whether it is; if not, remove the row and its §2.2 note.
- **D-n Booking inputs' retention** (M9b): the same question as receipt photos (D-e). Answer "No" for ephemeral unless Anthropic's zero retention is confirmed for the server's key, which covers booking text and PDFs too.
- **D-o Link price check (M9e, DRAFT for the owner; design `docs/plans/designs/M9e-link-price-check.md` §8 and §12): no new data type.** Check Price Now runs on a tap only. It sends the item's link to our `link-preview` function (a service provider, as for previews), which fetches the page once and returns its price. The price the page had when the link was added is stored on the item (`list_items.link_price_*`, four columns) and synced to the list's members like the item's own price, so it falls under §2.1's **Financial info ▸ Purchase history** row (shopping-list items with prices), shared: No, optional, app functionality. Nothing is sent to any other third party. The privacy policy gains one sentence (`web/src/pages/Legal.tsx`, commented out until the owner approves it). (To confirm: §3 has no row for the link-preview function's page fetch, and neither did M1's previews; if the owner wants it listed, it is a service-provider row like Supabase.)
