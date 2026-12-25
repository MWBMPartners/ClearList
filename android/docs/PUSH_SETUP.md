# Shared-list alerts on Android: owner setup (D3)

The Android app gets shared-list alerts ("Jo gave you Milk", "Jo collected 3 items", "Jo is at the shop…") through
Firebase Cloud Messaging (FCM), as the iPhone app gets them through APNs. The app's side is built (STATUS.md M9g):
it registers this device's FCM token for the signed-in account, unregisters it on Sign Out, shows alerts on the
`shared_lists` notification channel, opens the list an alert is about, and has Settings ▸ Shared List Alerts. What
it needs from you is a Firebase project, its `google-services.json`, and the FCM secrets on Supabase.

Until then the app builds and runs with push off: without a `google-services.json` the Google services plugin isn't
applied, Firebase never starts (`BuildConfig.PUSH_CONFIGURED` is false), no token is registered, and everything else
works as before.

## 0. The backend has to know FCM first

The server half of Android push is in **ClearList PR #3** (branch `claude/trusting-carson-0rj9kp`), not yet on
`main` (checked 2026-10-29: `git merge-base --is-ancestor 6391c18 origin/main` fails):

- migration `20261027120000_android_push_devices`: `clearlist_push_devices.platform` (`apns` | `fcm`) and the
  three-argument `clearlist_register_push_device(p_token, p_environment, p_platform)` the app calls;
- `supabase/functions/list-notify/fcm.ts`: the FCM HTTP v1 sender `list-notify` uses for `fcm` devices.

Merge PR #3 (or its backend part) and roll it out as that branch's `supabase/ROLLOUT.md` says (step A, then
"Android (`android/`)" step 1). Until the migration is applied the app's registration call fails quietly (the
two-argument function on `main` has no `p_platform`), so no Android device is ever sent anything.

## 1. Create the Firebase project and download `google-services.json`

1. [Firebase console](https://console.firebase.google.com) → **Add project** (or open the project you use for
   ClearList). Google Analytics isn't needed.
2. **Project settings → General → Your apps → Add app → Android**. Package name **`ltd.mwbmpartners.clearlist`** (exactly;
   debug and release builds share it). The SHA-1 is not needed for FCM. Register the app.
3. **Download `google-services.json`** and put it at **`android/app/google-services.json`**.
   - It is git-ignored (`android/.gitignore`): never commit it. Keep a copy with the project's other secrets; a CI
     job writes it from a secret before building.
   - It names the Firebase project and the app; it is not a server secret, but it is per environment, so it stays
     out of the repository like the other per-environment files.
4. Build: `cd android && ./gradlew :app:assembleDebug`. With the file there, the build runs
   `:app:processDebugGoogleServices` and `BuildConfig.PUSH_CONFIGURED` is true. (Checked on 2026-10-29 with a
   placeholder file: the plugin, 4.5.0, works with AGP 9.4.1, and the app starts Firebase without crashing.)

## 2. Give Supabase the FCM service account

`list-notify` signs its FCM requests with a service account of the same Firebase project.

1. Firebase console → **Project settings → Service accounts → Generate new private key**. A JSON key downloads:
   keep it outside the checkout, readable only by you.
2. From it, write a protected env file outside the checkout (as for APNs in `supabase/ROLLOUT.md`), with
   `private_key` kept whole (line breaks kept, or written `\n`):

   ```sh
   # CLEARLIST_FCM_ENV_FILE holds FCM_PROJECT_ID (project_id), FCM_CLIENT_EMAIL (client_email)
   # and FCM_PRIVATE_KEY (private_key) from the service account's JSON key.
   supabase secrets set --project-ref awflqeelefizohkgcopn --env-file "$CLEARLIST_FCM_ENV_FILE"
   supabase functions deploy list-notify --project-ref awflqeelefizohkgcopn
   ```

   Don't print or paste the key anywhere else. Without these three secrets Android devices are skipped and iPhones
   still get their alerts.

## 3. Check it on two phones

With D4 in place too (sign-in, `docs/CROSS_PLATFORM_CHECKLIST.md` "Before you start"), run
`docs/CROSS_PLATFORM_CHECKLIST.md` §14 (PLAN §8.3 items 11, 12 and 14): an item given to the Android account alerts
the Android phone, the Android account's ticks alert the iPhone, a muted list alerts nobody, and a tap opens the
list. Supabase's Edge Function logs show each send; `clearlist_push_devices` gets a row with `platform` `fcm` and the
token as issued (FCM tokens are case-sensitive) when the Android phone signs in with notifications allowed, and loses
it on Sign Out.

## What the app does (for reference)

- **Registering:** at each launch, and as soon as notifications are allowed (the first shared list's prompt, or
  Settings ▸ Shared List Alerts ▸ Turn On Notifications), the app asks FCM for its token and calls
  `clearlist_register_push_device(p_token, 'production', 'fcm')` for the signed-in account (API_CONTRACT §3.4). As on
  iOS, nothing is registered while the app may not post notifications. A new token (FCM's `onNewToken`) replaces it.
- **Sign Out:** waiting reports go out, then `clearlist_unregister_push_device(p_token)` (`ListAlerts.forgetDevice`).
- **Showing alerts:** in the background FCM shows them itself on the channel the server names (`shared_lists`,
  "Shared lists", high importance); while the app is open the app posts them the same way (iOS shows them while open
  too). A tap opens the list in `data.listID`.
- **Choices:** Settings ▸ Shared List Alerts reads and saves "Items Given to Me" and "Items Others Collect" on the
  server (`clearlist_notification_prefs`, `clearlist_set_notification_prefs`), for every device of the account.
- **Muted lists:** More ▸ Mute Alerts sets the member's `alerts_muted`; the server leaves muted members out of every
  send, so a muted list sends this account nothing on any device.
