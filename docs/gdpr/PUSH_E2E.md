# End-to-end encrypted push alerts

GDPR sweep P-01, 18 December 2026. Closes findings 3P-04 to 3P-07 (`BASELINE_3P_LOGS.md` section 3) for every device that runs an app built to this spec.

**Status.** The backend is built and tested: migration `20261218140000_push_e2e_keys` (not applied to any database), `supabase/functions/_shared/push-e2e.ts`, `list-notify` and the Smart Inbox notifier (`inbox-worker/notify.ts`). The iOS and Android halves are written to sections 4 to 6 (branch `local/gdpr-push-clients`): the iPhone's `ClearlistNotificationService` extension and `PushKeyRing`, and Android's `ClearlistMessagingService`, `PushKeyRing` and `KeystorePushKeyVault`. Neither has run on a device yet; section 10 lists what the owner must do first.

## 1. What changes, in one paragraph

Today Apple (APNs) and Google (FCM) carry every alert's text: the actor's full name, the list's name, item names, a note's text, a merchant, an amount, a payer's name. After this change, each device registers a random 256-bit key with its push token. For a device with a key, the server seals what the person sees (title, body, thread and the routing ids) with AES-256-GCM. Apple and Google then see only:
- the generic alert "ClearList" / "New activity";
- a category, `list` or `inbox`;
- a random message id, a key id and the ciphertext.

The iPhone's Notification Service Extension and the Android app's FirebaseMessagingService open the envelope and show exactly today's alert. A device with no key gets today's plaintext alert while the transition lasts (section 8).

What it does not hide from Apple and Google: that a push was sent, when, to which device token, its size to within 256 bytes, and its category. The server still composes the text: this keeps the push services out, not ClearList. What shows on the lock screen is unchanged; that is DEV-10.

## 2. Decisions

| # | Decision | Why |
| --- | --- | --- |
| E-1 | Extend `clearlist_register_push_device` with `p_key text DEFAULT NULL`; no sibling RPC | The token and its key arrive together, in one authenticated call. The iPhone's 2-argument and Android's 3-argument calls resolve to the same function unchanged, as `20261027120000` did for `p_platform`. |
| E-2 | Keys live in their own table, `clearlist_push_device_keys`, which no role but its owner can touch | A column on `clearlist_push_devices` would be read by every function that selects a device row. The separate table is named by exactly two functions, and a test pins that. |
| E-3 | The routing ids (`listID`, `billID`, `settlementID`, `inbox`, `importID`) go inside the ciphertext | Minimisation: Apple and Google don't need them. They also link devices that share a list. |
| E-4 | APNs `thread-id` in clear is the category (`list` or `inbox`); the extension sets the real thread | Grouping still works on the device. In clear, Apple only learns "a list alert". |
| E-5 | FCM messages for a keyed device are data-only (no `notification` block) | Android shows a notification block itself, without app code, so its text would be in clear. A data message always reaches `onMessageReceived`. |
| E-6 | Key id `kid` = first 4 bytes of SHA-256(key), in hex | The device keeps recent keys after a rotation; the kid picks the right one without trial decryption. It reveals nothing Apple doesn't already know: the token identifies the device anyway. |
| E-7 | The AAD binds version, category and message id | A ciphertext can't be moved into an alert with another category or id. |
| E-8 | The plaintext is padded with spaces to a multiple of 256 bytes | Lengths of names and notes don't show; almost every alert is exactly 256 bytes. |
| E-9 | A failed key lookup, or a stored key that won't decode, gives the generic text, never plaintext | A device that asked for sealed alerts must never get plaintext because of a server fault. |
| E-10 | The owner's switch is the Edge secret `PUSH_LEGACY_PLAINTEXT` (`off` ends plaintext); unset means on | Changing a secret needs no migration or deploy. The transition starts open, so old apps keep working. |

## 3. Wire format (version 1)

### 3.1 The plaintext

UTF-8 JSON, serialised in this order (only the server's tests depend on the order):

```json
{"title":"🍽️ Dinner","body":"Sam scanned a receipt at Dishoom — pick what you had","thread":"3f0c9a1e-5b2d-4e7f-9a81-6c4d2e1f0b37","data":{"listID":"3f0c9a1e-5b2d-4e7f-9a81-6c4d2e1f0b37","billID":"9c8b7a6d-5e4f-4321-8fed-cba987654321"}}
```

- `title`, `body` (strings, required): exactly today's alert text. List alerts: `"<emoji> <list name>"` and the kind's sentence. Inbox: `"Smart Inbox"` and `"N items need a look"`.
- `thread` (string): today's APNs thread-id, which is the list's id or `"inbox"`.
- `data` (object of strings): today's routing keys, exactly as a plaintext alert carries them at the top level (APNs) or in `data` (FCM). They are:
  - `listID`, plus `billID` or `settlementID` for list alerts;
  - `inbox` (`digest` or `urgent`), plus `importID` for one urgent alert.

  Pass it to today's routers unchanged.
- Devices must ignore keys they don't know (forward compatibility).
- Padding: spaces (0x20) follow the JSON, up to the next multiple of 256 bytes (at least 256). The JSON always ends in `}`, so dropping trailing spaces is unambiguous.

### 3.2 The cipher

- **Algorithm.** AES-256-GCM with a 96-bit nonce and a 128-bit tag. The nonce is random per message, from WebCrypto's `getRandomValues`.
- **Key.** The device's 32 random bytes.
- **AAD.** The UTF-8 bytes of `clearlist-push:<v>:<cat>:<id>`, for example `clearlist-push:1:list:0e7d4c1b-2a3f-4b5c-8d6e-7f8091a2b3c4`.
- **kid.** The lowercase hex of the first 4 bytes of SHA-256(key), for example `630dcd29`.
- **Encoding.** Every binary field is standard base64 (RFC 4648 section 4), with padding.

### 3.3 The envelope

| Field | Value |
| --- | --- |
| `v` | `1` (a number on APNs, the string `"1"` on FCM) |
| `kid` | the key id (8 hex digits) |
| `cat` | `list` (shared-list, bill and settlement alerts), `inbox` (Smart Inbox digest and urgent alerts) or `live` (a shopping Live Activity's counts, Android only; §3.9) |
| `id` | a fresh random UUID per message per device |
| `n` | the nonce, base64 (16 characters) |
| `c` | ciphertext followed by the tag, base64 |

### 3.4 APNs (iPhone)

Headers are unchanged: `apns-push-type: alert`, `apns-priority: 10`, `apns-expiration` = now + 24 h, `apns-topic` = the bundle id, and the token in the URL path. The body:

```json
{"aps":{"alert":{"title":"ClearList","body":"New activity"},"sound":"default","mutable-content":1,"thread-id":"list"},
 "e2e":{"v":1,"kid":"630dcd29","cat":"list","id":"0e7d4c1b-2a3f-4b5c-8d6e-7f8091a2b3c4","n":"oaKjpKWmp6ipqqus",
        "c":"Xc3zBoA5W020XELv2X8jy+23bkYZKzH1wLMVMgt8HvQppvWajlE7jLMdmZK7RzXR…"}}
```

An inbox alert also carries `"category":"inbox"` in `aps`, as today. The body has no other key: no `listID`, no `billID`.

### 3.5 FCM (Android)

```json
{"message":{"token":"<FCM registration token>",
  "data":{"v":"1","kid":"630dcd29","cat":"list","id":"0e7d4c1b-2a3f-4b5c-8d6e-7f8091a2b3c4","n":"oaKjpKWmp6ipqqus","c":"Xc3zBoA5W020XELv…"},
  "android":{"priority":"HIGH","ttl":"86400s"}}}
```

It has no `notification` block and no `android.notification`: the app picks the channel from `cat` (`inbox` uses `smart_inbox`, `list` uses `shared_lists`).

### 3.6 What stays in clear, and why

| Clear field | Why it's there | What it tells Apple or Google |
| --- | --- | --- |
| `aps.alert` "ClearList" / "New activity" | The text shown if the extension can't run, and what iOS requires for an alert push | nothing |
| `aps.mutable-content: 1` | starts the extension | nothing |
| `aps.sound` | today's sound | nothing |
| `aps.thread-id` = `cat` | grouping if the extension fails | list or inbox |
| `aps.category` (`inbox` only) | today's category | inbox (already in `cat`) |
| `v`, `kid`, `cat`, `id`, `n` | needed to open the envelope | a key's fingerprint (per device, like the token); list or inbox |
| `c` | the ciphertext | its length, rounded up to 256 bytes |

No badge is sent, today or now.

### 3.7 Devices without a key, and the generic fallback

- **No key, `PUSH_LEGACY_PLAINTEXT` not `off`** (the transition): today's payloads, byte for byte. APNs is `{"aps":{"alert":{title,body},"sound":"default","thread-id":"<listID>"},"listID":…}`; FCM is a notification message on the `shared_lists` or `smart_inbox` channel with today's `data`.
- **No key, `PUSH_LEGACY_PLAINTEXT=off`:** the same payloads, with the alert text replaced by "ClearList" / "New activity". The routing ids stay, so an old app still opens the right list when tapped.
- **A key, but the lookup failed or the stored key won't decode:** today's payload shape with the generic text and the routing ids, never plaintext.

### 3.8 Sizes

The padded plaintext is at most 2048 bytes (`MAX_PLAINTEXT_BYTES`). The largest sealed APNs body is then about 3 KB, and the largest FCM `data` about 2.9 KB, inside both services' 4096-byte limits. The test `sizes:` checks this with a 1000-character list name and three 1000-character items, built from multi-byte emoji.

Today only some fields are cut: the actor to 60 characters, a note to 120, a merchant to 40 graphemes. An alert with very long list or item names can exceed 4 KB, and APNs refuses it (`PayloadTooLarge`). A device without a key keeps that behaviour unchanged.

For a sealed alert, `fitAlert` cuts before sealing:
1. If the plaintext would pass 2048 bytes, the title is cut to 200 graphemes and 512 bytes.
2. Then the body is cut to fit.
3. Then, if still needed, the title again.

Each cut is by graphemes, never inside one, ending with `…`. The routing ids are never cut. Lone UTF-16 surrogates become U+FFFD, so every JSON parser accepts the plaintext.

### 3.9 Category `live` (Live Activity counts; docs/widgets/DESIGN.md §7.3, not deployed yet)

list-notify's kind `progress` (API_CONTRACT §3.12) tells another member's ongoing shopping notice on Android how far the
list has got. It goes as a sealed FCM data message, with `cat` `live`, exactly as §3.5 shows. The plaintext is:

```json
{"title":"","body":"","thread":"live","data":{"live":"shopping","listIDs":"<id>,<id>","checked":"7","total":"12"}}
```

- Every `data` value is a string. `listIDs` are the lists of the device's registration that the person still reaches,
  sorted and comma-separated, for the app to pull. Padding and size are §3.1 and §3.8's (an empty title is left alone).
- **The client never shows a notification for it.** It updates its ongoing shopping notice, if one is showing, and
  pulls those lists.
- **A device without a key gets nothing:** no plaintext and no generic alert, whatever `PUSH_LEGACY_PLAINTEXT` says.
  So does every device after a failed key lookup, or with a stored key that won't decode.
- **The AAD binds `live`**: a `live` envelope relabelled as `list` (or the reverse) fails its tag.
- It is never sent through APNs: an iPhone gets §3.10's update instead.

### 3.10 APNs Live Activity updates can't be sealed (W27)

An iPhone's shopping Live Activity is updated by an APNs push of type `liveactivity`, sent to the activity's own push
token with topic `<bundle id>.push-type.liveactivity`. The system decodes that push itself and hands its
`content-state` to the activity; no Notification Service Extension runs, so nothing can open an envelope. It therefore
carries counts and nothing else:

```json
{"aps":{"timestamp":1766102400,"event":"update","content-state":{"checkedCount":7,"totalItems":12},"stale-date":1766116800}}
```

No alert, no sound, no name, no list id and no person: Apple learns that some activity on this device moved to 7 of 12.
The activity draws names from its own local snapshot. Priority is 10 when every item is ticked (the update that finishes
the list), else 5; `apns-expiration` is now + 15 minutes.

## 4. Key lifecycle

### 4.1 On the device

1. **Making a key.** 32 bytes from the platform's CSPRNG: `SecRandomCopyBytes` or CryptoKit's `SymmetricKey(size: .bits256)` on iOS, `SecureRandom` on Android. Compute its kid.
2. **When to make a new one.** When there is no current key, when the push token is new or changed, when an account signs in (including a different account on the same phone), and when the current key is 30 days old. Otherwise, re-registration sends the current key again: iOS re-registers on every launch, and a resend changes nothing on the server.
3. **Store before sending.** Save the new key as current before the registration call, so an alert sealed the moment the server has it can be opened. If the call fails, keep it as current and send it on the next registration.
4. **Every registration carries `p_key`.** This includes the forced sign-out re-key path on iOS (`ListAlerts`) and Android's `tokenChanged`. A call without `p_key` deletes the server's copy, so that device would get plaintext.
5. **Keep superseded keys for 7 days**, then delete them. APNs and FCM hold an alert for at most 24 hours. 7 days covers a phone that was off.
6. **Sign-out and account deletion.** Unregister as today (`clearlist_unregister_push_device`), then delete every push key on the device.
7. **Never back up or sync a key.** iOS: `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, not synchronizable. Android: keep keys out of Auto Backup and device transfer. A restored phone gets a new token, so it makes a new key anyway.

### 4.2 On the server

| Event | Effect on the key |
| --- | --- |
| `clearlist_register_push_device(…, p_key)` with a valid key | stored for that token, replacing the previous one (`created_at` changes only when the key does) |
| The same call with no `p_key` (an older app) | deleted |
| The same call with a malformed key | the whole call refused: `22023 Invalid push key`, the key never echoed, nothing written |
| `clearlist_unregister_push_device` (sign-out) | deleted (cascade from the device row) |
| A dead token forgotten (`clearlist_forget_push_devices`, APNs 410 or `BadDeviceToken`, FCM 404 or `UNREGISTERED`) | deleted (cascade) |
| The 20-device cap drops a device | deleted (cascade) |
| Account deletion (`auth.users` row deleted by `delete-account`) | deleted (cascade: user → device → key) |
| A send | read by `clearlist_push_keys_for` (service role), held in memory for that request, never logged |

A valid key is canonical standard base64 of 32 bytes: 44 characters, the 43rd from `AEIMQUYcgkosw048`, then one `=`. A key of all zero bytes is refused.

The table has RLS on, no policy, and no privilege for `anon`, `authenticated` or `service_role`. Only two SECURITY DEFINER functions name it:
- the register call, which writes it and returns nothing;
- `clearlist_push_keys_for(text[])`, which only the service role may run.

No view, trigger, realtime publication or export reads it. `push-e2e-sql.test.mjs` pins all of this. Backups of the database contain the keys, as they contain everything else. A key opens only that one device's alerts, so ClearList could already show it the text.

## 5. Opening an alert on the device (normative)

Input: the APNs `e2e` object or the FCM `data` map, and the device's keys (current and up to 7 days of superseded ones).

1. Read `v`. On APNs it is a number; on FCM it is a string, so parse it. If it isn't `1`, stop and show the generic alert.
2. Check `cat` is `list`, `inbox` or `live`, and that `kid`, `id`, `n` and `c` are strings. If not, stop: generic alert. (A `live` envelope that fails any later step is dropped silently: never a generic alert, §3.9.)
3. Base64-decode `n` (it must be 12 bytes) and `c` (at least 16 bytes). If either fails, stop: generic alert.
4. Find the key whose kid equals `kid`. If there is none, stop: generic alert.
5. Decrypt `c` with AES-256-GCM: the key, nonce `n`, a 128-bit tag (the last 16 bytes of `c`), and AAD = the UTF-8 of `clearlist-push:1:<cat>:<id>`. If the tag fails, stop: generic alert.
6. Drop trailing 0x20 bytes, decode as UTF-8 (strict) and parse the JSON. If it doesn't parse, or `title` or `body` is missing or not a string, stop: generic alert.
7. Show `title` and `body`, group by `thread`, and route a tap with `data`, exactly as today's plaintext alert.

`openAlert` in `supabase/functions/_shared/push-e2e.ts` is the reference implementation of these steps, and the test vectors exercise every branch.

### 5.1 iOS

**The new target.** A Notification Service Extension named `ClearlistNotificationService`, with bundle id `com.mwbm.Clearlist.NotificationService`. It is embedded in the Clearlist app, uses team `Y5XK559SV9` and the same deployment target as the app (26.2).

**Keychain.** Add a keychain access group, `$(AppIdentifierPrefix)com.mwbm.Clearlist.push` (that is, `Y5XK559SV9.com.mwbm.Clearlist.push`), to the `keychain-access-groups` entitlement of both the app and the extension, and to no other target. Don't use the app group: the widget, share and Safari extensions are in it and need no key. Store each key as its own item:
- `kSecClassGenericPassword`;
- `kSecAttrService` = `com.mwbm.Clearlist.push-e2e`;
- `kSecAttrAccount` = its kid;
- `kSecValueData` = the 32 raw bytes;
- `kSecAttrAccessGroup` = the group above;
- `kSecAttrAccessible` = `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`, so the extension can read it while the phone is locked after its first unlock;
- `kSecAttrSynchronizable` = false.

The app keeps the bookkeeping (which kid is current, when each was superseded), for example in `kSecAttrGeneric`. The extension only reads by kid.

**`didReceive(_:withContentHandler:)`.**
- Take `request.content.mutableCopy()` as the best attempt. If `userInfo["e2e"]` is missing, deliver it unchanged: it is a plaintext alert from an older server.
- Otherwise, run section 5 using the code below.
- On success:
  - set `title`, `body` and `threadIdentifier = thread`;
  - merge `data` into `userInfo` and remove `e2e`, so `AlertRoute(userInfo:)` and `InboxNotifyRoute(userInfo:)` work unchanged;
  - keep `categoryIdentifier` as it came.
- On any failure, deliver the best attempt unchanged (the generic text).
- `serviceExtensionTimeWillExpire` delivers the best attempt.

```swift
let kid = SHA256.hash(data: key).prefix(4).map { String(format: "%02x", $0) }.joined()
let sealed = Data(base64Encoded: c)!            // ciphertext + 16-byte tag
let box = try AES.GCM.SealedBox(nonce: AES.GCM.Nonce(data: Data(base64Encoded: n)!),
                                ciphertext: sealed.dropLast(16), tag: sealed.suffix(16))
let plain = try AES.GCM.open(box, using: SymmetricKey(data: key),
                             authenticating: Data("clearlist-push:1:\(cat):\(id)".utf8))
```

**Tap fallback.** If the extension didn't run (iOS can skip it), the tapped notification still holds `e2e`. Before routing, `userNotificationCenter(_:didReceive:)` must apply the same opener; share one Swift file between the two targets. If it still fails:
- an `inbox` alert opens the inbox sheet;
- a `list` alert opens the app.

**Registration.**
- `SupabaseManager.registerPushDevice` adds `"p_key": <base64 key>` to `{p_token, p_environment}`. `p_platform` can stay out, as today.
- If the answer is HTTP 404 with code `PGRST202` (a server before this migration), repeat the call once without `p_key`.

**Sign-out** (`ListAlerts`, after the unregister): delete every item of the service.

**Tests.**
- Add `supabase/tests/push-e2e-vectors.json` to the test bundle (copy it in a build phase, so there is one source).
- Each `vectors[]` opens to its `alert`.
- Each `failures[]` gives nil.
- `rotation` opens with the older key.
- The extension's content builder sets the title, body, thread and `userInfo` from `vectors[1]` (a bill: `billID` lands in `userInfo`).

### 5.2 Android

**`ClearlistMessagingService.onMessageReceived`.** If `message.data["v"]` is present, it is a sealed alert. Open it with section 5:
- `cat == "inbox"`: build `InboxNotifyRoute.of(opened.data)` and post with `ClearlistNotifications.postSmartInbox`, with the count from `opened.body`.
- `cat == "list"`: build `SharedListPush.of(opened.data, opened.title, opened.body)` and post with `ClearlistNotifications.postSharedList`.
- `cat == "live"` (§3.9): update the ongoing shopping notice from `opened.data` (`checked`, `total`) if one is showing, then pull the lists in `listIDs`. Never post a notification.
- On failure, post "ClearList" / "New activity" on the category's channel (`smart_inbox` or `shared_lists`). A tap opens the inbox for `inbox`, or the app for `list`. A `live` message that fails to open is dropped silently.

Without `v`, keep today's path: older servers, and devices without a key. Data messages reach `onMessageReceived` in the background too, so there is nothing for FCM to show on its own.

```kotlin
val cipher = Cipher.getInstance("AES/GCM/NoPadding")
cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(128, Base64.getDecoder().decode(n)))
cipher.updateAAD("clearlist-push:1:$cat:$id".toByteArray(Charsets.UTF_8))
val plain = cipher.doFinal(Base64.getDecoder().decode(c))   // AEADBadTagException: generic alert
val kid = MessageDigest.getInstance("SHA-256").digest(key).take(4).joinToString("") { "%02x".format(it) }
```

`java.util.Base64` is fine at minSdk 26.

**Keys.**
- Generate with `SecureRandom`.
- Wrap each key with AES-GCM under an AndroidKeyStore key (alias `clearlist_push_e2e_wrap`, no user-authentication requirement, so it works while the phone is locked after its first unlock).
- Store the wrapped blobs, indexed by kid, in a file under `Context.noBackupFilesDir`. Or, if they go in preferences, exclude that file in `@xml/data_extraction_rules` (cloud backup and device transfer) and `@xml/backup_rules`.
- Keep superseded keys for 7 days.

**Registration.**
- `SupabaseRpc.registerPushDevice(token, environment, platform, key)` adds `put("p_key", key)`.
- `ListAlerts` and `PushRegistration` make, keep and send keys as in section 4.1.
- Use the same `PGRST202` fallback as iOS.

**Sign-out** (`ListAlerts.forgetDevice`): after the unregister, delete every key.

**Tests.** A JVM test reads `../supabase/tests/push-e2e-vectors.json` (relative to the Gradle root `android/`) and checks the same cases as iOS with `javax.crypto`. `PushFlowTest` gains a sealed message whose tap opens the list, and a broken one that posts the generic text.

## 6. Failure behaviour (summary)

| Situation | Apple or Google sees | The person sees |
| --- | --- | --- |
| Keyed device, normal | generic text, envelope | today's alert |
| Keyed device, the extension doesn't run (iOS) | same | "ClearList" / "New activity"; the tap still routes (the app opens the envelope) |
| No key with that kid (for example a key deleted early) | same | the generic alert; the tap opens the app (or the inbox) |
| Tag fails, unknown `v` or `cat`, bad JSON | same | the generic alert |
| The server's key lookup failed | generic text, today's routing ids, no envelope | the generic alert; the tap routes |
| No key (older app), transition | today's plaintext | today's alert |
| No key, `PUSH_LEGACY_PLAINTEXT=off` | generic text, today's routing ids | the generic alert; the tap routes |
| Category `live` (§3.9): no key, a failed lookup, or an envelope that fails to open | nothing is sent, or the message is dropped | nothing; the ongoing notice keeps its last counts |

The server logs one fixed line, `Push keys lookup failed` (list-notify), or the event `notify_keys_failed` (inbox-worker). Neither ever carries a key, a token or any text.

## 7. Test vectors

The file is `supabase/tests/push-e2e-vectors.json`. `supabase/tests/push-e2e.test.mjs` reads it, and the iOS and Android tests read the same file.

- **`vectors[]`.** Five alerts: a list alert, a bill, a settlement, an inbox urgent alert, and a note that pads to 512 bytes. Each has:
  - `key`, `kid`, `category`, `id`, `nonce` and `aad`;
  - `plaintext` (the exact JSON) and `padded_length`;
  - `ciphertext`, `envelope` and the expected `alert`;
  - the full `apns` payload and the FCM `fcm_data` map.
- **`rotation`.** The device holds two keys, and the envelope's kid picks the older one.
- **`failures[]`.** Envelopes a device must answer with the generic text:
  - the category or id swapped (AAD);
  - a ciphertext, tag or nonce bit flipped;
  - an unknown kid, or the right kid with the wrong key;
  - version 2, or an unknown category;
  - a 16-byte nonce;
  - a plaintext that is not JSON, or one without a body.

The server test re-derives every ciphertext with `node:crypto`, independently, and with `sealAlert` from the vector's id and nonce, so the file and the server can't drift apart.

## 8. Migration, rollout and the transition

1. **Database.** Apply `20261218140000_push_e2e_keys` (`supabase/ROLLOUT.md`, "End-to-end push alerts"). It only adds. Today's 2- and 3-argument register calls resolve to the new function with `p_key` null.
2. **Functions.** Deploy `list-notify` and `inbox-worker` from the same commit. Until then the deployed versions keep sending plaintext to everyone, which is safe.
3. **Apps.** Ship iOS and Android builds that send keys. A build that meets a server without the migration gets `PGRST202`, retries without the key, and works as today.
4. **The transition.** Devices without a key keep plaintext. `supabase/tests/gdpr-third-party.test.mjs` keeps today's leak list as an explicit TRANSITION entry for them, and checks that keyed devices, and every device once plaintext is off, carry none of it.
5. **Ending it.** When the owner judges that enough phones run keyed builds, set `PUSH_LEGACY_PLAINTEXT=off` on both functions with `supabase secrets set`. Older apps then show "ClearList" / "New activity" and still open the right list. Later, remove the legacy branch and the TRANSITION list together.

Rollback: section "End-to-end push alerts" in `ROLLOUT.md`.

## 9. Where it lives

- **Server.**
  - `supabase/functions/_shared/push-e2e.ts`: the cipher, `fitAlert`, the payload builders, `deliveryFor`, `lookupKeys`, `openAlert`.
  - `_shared/fcm.ts`: `sendFcmMessage`.
  - `list-notify/handler.ts`: the store's `keys`, and sealing per device.
  - `inbox-worker/notify.ts`: `alertContent`, the store's `keys`, and sealing per device.
  - `list-notify/index.ts` and `inbox-worker/index.ts` read `PUSH_LEGACY_PLAINTEXT`.
- **Database.** `supabase/migrations/20261218140000_push_e2e_keys.sql`.
- **Tests.**
  - `push-e2e.test.mjs`: vectors, keys, policy, sizes, padding, both notifiers.
  - `push-e2e-sql.test.mjs`: grants and RLS, rotation, refusals, deletion, isolation, the real stores.
  - `gdpr-third-party.test.mjs`: canary scans of what APNs and FCM receive.
  - `gdpr-logs.test.mjs`: a keyed driver; the test keys are `KNOWN_SECRETS`.
  - `list-notify.test.mjs` and `edge-secrets.test.mjs`: the new signature and secret.
- **Contract.** `android/docs/API_CONTRACT.md` sections 2.9, 3.4, 3.12, 3.13 and the Smart Inbox push paragraph.

## 10. Owner checklist

- [ ] **Apple Developer portal, before an iOS build can be signed with the new target.**
  - Register the App ID `com.mwbm.Clearlist.NotificationService` (the Notification Service Extension, `ClearlistNotificationService`). It needs no capability beyond the keychain access group below.
  - Give the app (`com.mwbm.Clearlist`) and the extension the keychain access group `Y5XK559SV9.com.mwbm.Clearlist.push` (Keychain Sharing; the entitlement is `$(AppIdentifierPrefix)com.mwbm.Clearlist.push`, and the app also lists its own `$(AppIdentifierPrefix)com.mwbm.Clearlist` first so its existing Keychain items stay where they are). No other target gets it.
  - With automatic signing, Xcode registers both on the first signed build; with manual profiles, regenerate the app's and the extension's profiles.
- [ ] Build and run the new targets on a device (the simulator was not available): send a sealed alert, check the lock screen shows today's text, a tap routes, and with the extension disabled the generic text still routes.
- [ ] Apply the migration and deploy the two functions (section 8) before shipping builds that send keys; until then a build retries without the key on `PGRST202` and works as today.

