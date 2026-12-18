# GDPR sweep: client audit (G-01)

Scope: iOS (app, Share, Safari, Widget, Watch), Android, `web/`, and the public privacy claims. Read-only on code; no builds. Backend AI requests, server logs, server-side third-party calls and the database belong to other agents. Not legal advice. Established already in `docs/universal-inbox/PRIVACY_REVIEW.md` (cited as PR §n): consent gate, what the server sends to Anthropic, retention table, capture-key and Keychain protection, "no analytics or crash SDK" (PR §6). Not repeated here.

Paths are relative to the repo root; `ios/Clearlist/` is shortened to `iC/`.

## 1. What leaves the device before any server code runs

### 1.1 parse-receipt (receipt, bill, booking)

| Fact | Evidence |
| --- | --- |
| iOS sends the **photo only**, not OCR text. Body is `{imageBase64, mimeType}`. | `iC/ServicesSupabaseManager.swift:1079-1081` |
| Bill: `{mode, imageBase64, currencyHint}`. Booking: `{mode, today, text or imageBase64 or pdfBase64, locale, tripStart/tripEnd}`. The file's own comment says no `ocrText` is sent. | `ServicesSupabaseManager.swift:1112-1116, 1147-1165` |
| Android sends the same: image only. | `android/core/network/.../SupabaseRpc.kt:184-196, 210, 220`; `.../SupabaseRpc.kt:387` comment |
| **No region is redacted.** The whole frame goes, so any name, card digits, loyalty number or address on the paper goes too. | `iC/ServicesClaudeReceiptService.swift:88-100` (`receiptUploadJPEG`), `iC/UtilitiesExtensions.swift:188-205` |
| Re-encode: iOS resizes to 2000 px and re-encodes via `jpegData`; Android decodes to a `Bitmap` and `compress(JPEG)`. Both drop EXIF/GPS. Good. | `UtilitiesExtensions.swift:117-126, 203`; `android/feature/receipts/.../ReceiptImages.kt:186` |
| **Second path, direct to Anthropic** with the person's own key (`api.anthropic.com`), from both apps. Used when the person has a key and the account is signed out, or the Edge function is 402/429/5xx. The image goes to Anthropic with no server in between. | `iC/ServicesClaudeReceiptService.swift:65, 80-94, 118-140`; `android/core/network/.../AnthropicReceipts.kt:69` |
| On-device OCR exists and is used only as the fallback: iOS Vision `VNRecognizeTextRequest`, Android ML Kit Text Recognition v2 bundled Latin model (`com.google.mlkit:text-recognition:16.0.1`). Neither sends text to our server. | `iC/ServicesReceiptScannerService.swift:55`; `android/feature/receipts/.../ReceiptTextRecognizer.kt:33`; `android/gradle/libs.versions.toml:172` |

On-device redaction: **feasible on iOS, partial on Android, and only worth doing for the model-bound copy.**
- iOS: Vision already gives line boxes; matching lines (e-mail, phone via `NSDataDetector`, 13-19 digit runs, IBAN) could be blacked out before `receiptUploadJPEG`. `NLTagger .nameType` is poor on receipts ("Joe's Cafe" is a merchant, not a person) and the merchant must survive. A card PAN or loyalty number is the realistic target.
- Android: ML Kit text recognition boxes are available (`line.boundingBox`, `cornerPoints`, `ReceiptTextRecognizer.kt:46-60`); **no entity extraction in the dependencies**, so regex only. No new SDK proposed.
- Cost: a second OCR pass per scan and a risk of blacking out a needed line. Priority is below the notice (DEV-01).

### 1.2 Smart Inbox capture (iOS; Android share target)

| Channel | What leaves the device | Evidence |
| --- | --- | --- |
| In-app capture (files, photos, scan) | Original file bytes (PDF, JPEG, PNG, HEIC, HEIF), plus a **sidecar text** from PDFKit text layer or Vision OCR of the image (up to 40 KB encoded; 50,000 chars at the source), 20 s timeout. | `iC/ServicesInboxOCR.swift:1-60`; `iC/ServicesInboxAppCapture.swift:50, 71-75`; `iC/ServicesInboxOutbox.swift:124-172` |
| Photo picker / share extension / App Intent files | Original file as is, streamed. No re-encode, so **EXIF (GPS, device, timestamp) goes with it**. The in-app document scan is re-encoded (`jpegData`), which drops EXIF. No `CGImageDestination`/metadata strip anywhere for inbox files. | `iC/ServicesInboxShareCapture.swift:55-60`; `iC/ViewsInboxCapture.swift:199, 226-228`; `iC/AppIntentsSaveToClearListIntent.swift:29, 72`; grep: no `kCGImageProperty*` use |
| Share extension | No sidecar: images from the extension go without OCR text, so the server takes the image path (bytes to the model, PR §3). Text and URL items up to 100,000 chars. | `iC/ServicesInboxShareCapture.swift:36-37`; `ClearlistShare/ShareViewController.swift` (no OCR call) |
| Safari extension | Reads **URL, title, selection** after a tap (`activeTab`); no DOM, no inputs, no cookies. URL is sent in full with query string and fragment (max 2048). Title max 300, selection max 20,000 chars. | `ios/ClearlistSafari/popup.js:1-15`; `ios/ClearlistSafari/manifest.json:6`; `iC/ServicesInboxSafariCapture.swift:21-31` |
| App Intents / Shortcuts | Text, link, file the person hands over; channel `ios_shortcut`. Smart filing must be on. | `iC/ServicesInboxIntentCapture.swift:15-20, 78-90` |
| Clipboard / pasteboard | **No reads** on either platform. iOS only writes (`UIPasteboard.general.string =`, share-out). Android has no `ClipboardManager` use. | `iC/UtilitiesOutgoingShare.swift:86`; grep over `android/` |
| Envelope metadata | `device_id` (random UUID kept in the App Group), `captured_at`, `time_zone`, `locale`, file name (`name`), declared MIME, size, SHA-256. Not coordinates. | `iC/UtilitiesInboxMultipart.swift:30-60, 355-362`; `iC/ServicesInboxUploader.swift:62-64` |
| Android | Share target (`ACTION_SEND`, `SEND_MULTIPLE`; text, links, images, PDFs; channel `android_share`) saves raw bytes to the outbox in `noBackupFilesDir`. **No sidecar and no ML Kit step** for inbox files, so every image is sent as is, with EXIF. | `android/feature/share/src/main/AndroidManifest.xml:19,33`; `android/docs/API_CONTRACT.md:2585`; `android/app/.../di/InboxModule.kt:72` |

On-device redaction of the sidecar: **feasible on iOS** (the text is already in memory: `NSDataDetector` for phone, address, link; `NLTagger .nameType` for personal names; regex for e-mail, IBAN, PAN), and the server's typed-placeholder plan (G-D1) is the better home for it because the model's reply needs the value back and the server holds the map. A client-side blank would lose booking contacts and payee details. **Not feasible on Android** beyond regex (no entity extraction, no sidecar at all). Recommendation: keep redaction server-side, and do on the device only the two things the server cannot: strip image metadata (DEV-03) and trim URLs (DEV-07).

### 1.3 Everything else the apps send

| Destination | Data | iOS | Android | Evidence |
| --- | --- | --- | --- | --- |
| Open Food Facts (`world.` / `uk.openfoodfacts.org`) | Scanned barcode; **item/product names** from saved receipts and Analytics, plus the device IP. Not our processor. | yes | yes | `iC/ServicesBarcodeScannerService.swift:28, 40-52`; `iC/ServicesNutritionService.swift:127, 148, 217`; `android/core/network/.../OpenFoodFacts.kt:46`, `BarcodeLookup.kt:29` |
| Apple MapKit | Place-search text as typed, with a region biased to a plan's place (`MKLocalSearchCompleter`, `MKLocalSearch`), and `MKDirections` ETA between places. Goes to Apple, not our server. | yes | n/a (server proxy on Android) | `iC/ServicesPlaceSearch.swift:47-75`; `iC/ServicesPlanPlaceResolver.swift:38-62`; `iC/ServicesTravelETA.swift:44-57` |
| OpenFreeMap (`tiles.openfreemap.org`) | IP and map area viewed, while the Day map is open | no | yes | `android/core/features-logic/.../DayMap.kt:162` |
| Recipe pages and preview images | The device fetches the site the person entered, and preview images from arbitrary hosts (IP to that site). Ephemeral session, no cookies. | yes | yes | `iC/ServicesLinkPreviewService.swift:600-640`; `iC/ServicesRecipeImportService.swift:121` |
| Firebase Cloud Messaging | Installation ID sent to Google at app start, signed in or not; FCM token to our server | n/a | yes | `android/app/build.gradle.kts:294-295`; `FirebasePushMessaging.kt`; Legal.tsx text |
| ML Kit | Google collects device/app info and performance figures for diagnostics when a scanner runs (Google's SDK terms) | n/a | yes | `android/feature/receipts/build.gradle.kts:26`; `libs.versions.toml:59-60` |
| Apple Maps/WeatherKit via our server | Out of scope (server agents) | | | |
| Crash/analytics SDKs | **None** on either platform; the `analytics` feature module is the in-app spending charts. Confirmed again: no Firebase Analytics/Crashlytics, no MetricKit. | | | `android/feature/analytics/`; `android/app/build.gradle.kts:294-295` (FCM only) |

## 2. Device logs

| Platform | Result | Evidence |
| --- | --- | --- |
| iOS | No `print`/`Logger` interpolates item text, names, e-mails or tokens. All `print` are `#if DEBUG` or log only a table name or error text. `ErrorText.message` logs `String(describing: error)` at `.error` with **default (private) privacy**, so it is redacted in release logs; only the constant `fallback` is `.public`. Low risk: an `apiError(body:)` description could carry a server body, but it is private. | `iC/UtilitiesErrorText.swift:20-27`; `iC/ServicesSupabaseManager.swift:1943` (DEBUG only); `iC/ServicesWatchConnectivityService.swift:101-111` (counts only); inbox code states "Nothing is logged" (`ServicesInboxOCR.swift:16`, `ServicesInboxSafariCapture.swift:9`, `ServicesInboxShareCapture.swift:12`) |
| Android | Two `Log.w` calls, **not stripped in release** (no `assumenosideeffects` in `proguard-rules.pro`). `ErrorText.log` writes `Shown as "<fallback>": <error.toString()>`, which for an HTTP or decode failure may include a server message or URL. Start-up logs a throwable. No `println`, `Log.d/i/v`, or token logging found. | `android/app/.../ClearlistApp.kt:78`; `android/core/network/.../ErrorText.kt:36`; `android/app/.../di/StartupModule.kt:64` |

## 3. On-device exposure (minor)

- **Widgets / Lock Screen (iOS).** `ClearlistWidget` supports small, medium and large home widgets; Now/Next adds `accessoryRectangular` (Lock Screen). Widgets render full list and item names from an App Group snapshot with no `privacySensitive()` or redaction when the device is locked. `iC/UtilitiesAppGroup.swift:472, 980-984, 1238`; `ios/ClearlistWidget/ClearlistWidget.swift:69`, `TripNowNextWidget.swift:61`. Low.
- **Snapshot in `UserDefaults(suiteName:)`** holds list, item, price and member data. Plist default class is `completeUntilFirstUserAuthentication`. Low. Outbox, sidecar, inbox cache and exports use `completeUntilFirstUserAuthentication` or `complete`, and the outbox is `0600`: `iC/ServicesInboxOutbox.swift:284-300`, `iC/ServicesInboxOriginal.swift:85-89`, `iC/ServicesInboxExport.swift:251-252`. Sound.
- **Android notifications.** Shopping Live Update and the Now/Next ongoing notification are `VISIBILITY_PUBLIC`, so list and trip text show on the lock screen. `android/core/platform/.../AndroidShoppingNotices.kt:85`, `AndroidNowNext.kt:142`. Low.
- **iOS local notifications** quote item and list names by design (`iC/ServicesNotificationService.swift:73-176`). Low.
- **Android backup.** `allowBackup="true"` with `data_extraction_rules.xml` (API 31+) and `backup_rules.xml` (API 26-30) include only `clearlist.db` and the settings datastore; secrets, sync state, push token, `noBackupFilesDir` (inbox outbox, capture key) are excluded. The database holds lists, receipts, loyalty cards, saved stores and shared-list member names, so it does leave the phone to the person's Google account (end-to-end encrypted with the screen lock where set). Disclosed in a **draft-only** policy paragraph (`web/src/pages/Legal.tsx`, "Your device's own backups"). `android/app/src/main/AndroidManifest.xml:24`; `android/app/src/main/res/xml/data_extraction_rules.xml`. Low-medium.
- **Inbox viewer cache.** Android keeps downloaded originals and export files in `cacheDir` (`inbox-original`, `inbox-export-download`, `InboxModule.kt:192, 238, 259`). Cleanup not verified. Low.
- **App switcher.** No iOS snapshot masking on scene change and no `FLAG_SECURE`/recents-hiding on Android, for receipts, bills, inbox or settle-up screens. Low.

## 4. Website (`web/`)

| Question | Result | Evidence |
| --- | --- | --- |
| Google Fonts or any font CDN | **None.** System font stacks only. No `@font-face`, no `fonts.googleapis`/`gstatic`. | `web/src/styles.css:14`; `web/public/public-site.css:1`; grep clean |
| Analytics, tag managers, embeds, iframes | **None.** Only a same-origin module script and `/release-config.js`. | `web/index.html:25`; `web/public/invite.html:1` |
| Requests on load | None to Supabase: `supabase-js` loads on the "Sign out of browser" click only. | `web/README.md:11-17`; `web/src/auth.tsx:1-24` |
| Cookies / storage | No cookies. `localStorage` read for a legacy Supabase session key; cleared names `clearlist.displayName`, `sessionStorage clearlist.pendingInvite`. Nothing writes them any more. | `web/src/auth.tsx:8-20` |
| Invite tokens in URLs | `/join?token=...`; the page builds `clearlist://joinList?token=` and never redeems or stores it. Referrer policy is `no-referrer` by `<meta>` on every page and by header in both `_headers` and `.htaccess`. The token still lands in the **web server's access log** (Apache query string) at DreamHost. | `web/public/site.mjs:5-13`; `web/index.html:5`; `web/public/invite.html:1`; `web/public/.htaccess:46-49`; `web/public/_headers:9-12` |
| CSP | **None** in `.htaccess` or `_headers`. `X-Frame-Options: DENY`, `nosniff`, `no-referrer` only. Deploy is SFTP to Apache, so `.htaccess` is the live file; `_headers` is not honoured by Apache. | `web/public/.htaccess:46-50`; `web/README.md` (Deployment) |
| Policy page as published | Drafts are hidden unless `VITE_SHOW_DRAFT_POLICY=true`. **The default build omits** Article 6 bases, who receives data (processors), international transfers, retention, rights, children, website storage, Android backup, OpenFreeMap, the controller's address and "last updated". It contains no mention of the Smart Inbox, and the AI-reading and booking paragraphs are drafts too. | `web/src/pages/Legal.tsx:6-8` and every `showDraftPolicy` block; `web/src/components/DraftPolicy.tsx:3-5`; `web/scripts/check-no-drafts.mjs` |
| Contact for rights | `feedback@clearlist.app` (`web/src/lib/config.ts`). The rights list that tells the person they can ask for access, restriction, portability and objection is a **draft block**, so the published page does not state those rights. Delete page is published (account, email, in-app route; 30 days by email). | `Legal.tsx` ("Your rights", "Without the app") |

## 5. Public claims against the code

| # | Claim (where) | Reality | Verdict |
| --- | --- | --- | --- |
| C1 | "The receipt image **and the recognised text from on-device OCR** are sent ... to Anthropic" (Legal.tsx, AI reading, Who receives, International transfers; Play notes say "image only") | Neither app sends OCR text for receipts, bills or bookings (`ServicesSupabaseManager.swift:1147`, `SupabaseRpc.kt:387`). Inbox sidecar text is sent but is a different feature. | Policy overstates; fix wording, or confirm intent |
| C2 | "Receipt and bill scans do not yet show that notice" (Legal.tsx, Article 6) | True: no first-use notice or consent in the scan flow; Settings footer names Anthropic only for the personal key (`ViewsSettingsView.swift:732`). Booking import has a footer (`ViewsBookingImportView.swift:195`). | Matches, but is a gap (DEV-01) |
| C3 | "What you share is sent to Anthropic ... and isn't kept" (`ViewsBookingImportView.swift:195`; policy "doesn't keep") | Client cannot show it; Anthropic retains inputs for a limited period under its terms (policy itself says so; Play D-e). "isn't kept" is true of ClearList's server only. Server proof belongs to the backend agents. | Unqualified; reword "we don't keep it" |
| C4 | Manifest: "Place search stays in MapKit on the device" (`iC/PrivacyInfo.xcprivacy` coarse-location comment); policy: "On iPhone, place search stays on the device" | `MKLocalSearch`/Completer send the typed text and region to **Apple**. The trip-AI consent text does say "place searches to Apple Maps" (`UtilitiesTripAIText.swift:65`). | Wording inaccurate ("on the device" vs "to Apple, not to us") |
| C5 | "Your personal lists, receipts, and history belong to this device and iCloud" (`ViewsSettingsView.swift:209`); "Saved receipts stay on your device" (policy) | Signed in, personal lists and items are also backed up to our server; deleting one in the app does not delete the backup copy until the account is deleted (policy "Cloud backup"; `android/docs/PLAY_DATA_SAFETY.md` §6 row 130). Receipt lines are in `clearlist.db` and the Android Google backup. | Partly; erasure gap (DEV-05) |
| C6 | "We don't use ... tracking tools in the apps" / `NSPrivacyTracking` false, no tracking domains | Holds. FCM installation ID and ML Kit diagnostics go to Google on Android, disclosed only in draft text. | OK, with disclosure gap (WEB-02) |
| C7 | `PrivacyInfo.xcprivacy` (app) | Declares UserID, OtherUserContent, Email, Name, PurchaseHistory, DeviceID, OtherFinancialInfo, Precise and Coarse location, ProductInteraction, Photos. No `FileTimestamp`/`DiskSpace` entry (inbox reads only `fileSizeKey`, PR §6). **Does not list Open Food Facts** (third party gets item names) or Anthropic; manifests are not required to name recipients, but the App Store label must. Share and Safari manifests: `CollectedDataTypes` empty, though they enqueue user content in the App Group and (Safari) page URL/selection. | Mostly sound; labels need a check (DEV-06) |
| C8 | Play data safety (`android/docs/PLAY_DATA_SAFETY.md`) | Photos/Emails/ML Kit diagnostics/backup/OpenFreeMap rows present. **No row for Smart Inbox** (files, shared text, links, sidecar, `device_id`), only one stray "inbox" mention; Photos "shared: No" depends on Anthropic zero-retention (own D-e). Receipt "image only" is accurate. | Inbox missing (DEV-06) |
| C9 | Inbox consent sheet "keeps the original for 30 days" (`ViewsInboxSettingsSection.swift:28`) | Retention is 0/30/90; fields after the body purge are kept (PR §2, Q8, Q10). Cite PR. | See PR; not repeated |
| C10 | Policy: invitation page "never show a list's contents"; "no cookies" | True (`site.mjs`, `auth.tsx`). | OK |
| C11 | Policy: "Without a sign-in or your own key, ... on-device recognition and nothing is uploaded" | True: `ClaudeReceiptService.parse` throws `noAPIKey` first (`ServicesClaudeReceiptService.swift:78-79`). | OK |

## 6. Data map (client view)

| Data category | Collected where | Sent where | Stored where | Retention | Deletion route |
| --- | --- | --- | --- | --- | --- |
| Receipt photo | Receipt scan, bill scan, Photos suggestion (iOS) | Our `parse-receipt` then Anthropic; or direct to Anthropic with own key. Whole frame, no redaction, no EXIF. | Not stored by the app (Android never stores a photo); server says not stored (backend agents) | Anthropic: its own terms | n/a on device; Anthropic: none offered |
| Receipt lines, items, prices, store | Parsed receipt, saved list or receipt | Name strings to Open Food Facts for nutrition; backed-up list to Supabase when signed in | SwiftData + iCloud (iOS); Room `clearlist.db` + Google backup (Android); Supabase backup copy | Device: until deleted; backup copy until account deletion | Delete in app (device only); account deletion for the server copy; **no per-item erasure of the backup copy** |
| Booking text, photo, PDF | Booking import | Our function then Anthropic | Not kept by app; shared bookings wait on the phone, 7 days max | 7 days (device) | Discard in app |
| Smart Inbox files, text, links | Share ext., Safari ext., Shortcuts, in-app capture, Android share | `inbox-ingest` (files raw with EXIF, sidecar text, URL, title, selection, file name, `device_id`, time zone, locale) | App Group outbox (iOS, `0600`, `completeUntilFirstUserAuthentication`); `noBackupFilesDir` (Android); server per PR §2 | Outbox until 2xx; Android gives up at 24 h; server per PR §2 | "Delete Smart Inbox Data", account deletion (PR §4) |
| Typed search, barcodes, product names | Place search, barcode scan, nutrition | Apple (iOS place search, directions); Open Food Facts; OpenFreeMap tiles (Android) | Not stored by us | Third party's | None (third party) |
| Place coordinates | Event/trip places, saved stores | Weather, travel, search via our server (out of scope); MapKit to Apple (iOS) | Synced with the list; saved stores device-only | Until deleted | List deletion; account deletion |
| Account identity (Apple/Google id, e-mail, name), push token, FCM installation ID | Sign-in, notifications | Supabase; FCM token to our server; Installation ID to Google (Android) | Supabase; Keychain / Keystore for session and own Anthropic key | While account exists | In-app Delete Account (Apple/Google re-auth); e-mail request, 30 days |
| Shared-list content | Shared lists | Supabase; other members' devices | Supabase; member devices | While list exists; tombstones kept | Leave/stop sharing; account deletion hands items to owner |
| Own Anthropic API key | Settings, Receipt AI | Anthropic (direct) | Keychain / Android Keystore store | Until removed | Clear the field; sign out |
| Widget / Watch / notification content | App Group snapshot, Wear data layer, local notifications | Device only | App Group `UserDefaults` snapshot | Until next write / sign-out | Sign out clears (not re-verified) |

## 7. Candidate findings

Severity: high = personal data to a third party or off the device with no need; medium; low. Effort: S, M, L.

### DEV (apps)

**DEV-01 (high): no notice or consent before a receipt or bill photo goes to Anthropic.**
Evidence: `web/src/pages/Legal.tsx` (Article 6 block: "Receipt and bill scans do not yet show that notice"); `ios/Clearlist/ViewsSettingsView.swift:730-732`; no notice in `ViewsReceiptScannerView.swift:363` flow or the Android receipts feature (only `ReceiptAiSection.kt` for the key). Booking import has one (`ViewsBookingImportView.swift:195`). The whole photo goes, and a receipt can show a name, last four digits, a loyalty number or an address.
Fix: first-use sheet on the AI path ("sent through our server to Anthropic; not kept by us; choose On-device instead"), remembered per account, with the on-device OCR as the existing refuse path (it already exists). Mirror on Android. Backend and web text change with it.
Effort: M.

**DEV-02 (medium): policy text says OCR text is sent; code sends the image only.** See C1. Align `Legal.tsx` (three places), `PLAY_DATA_SAFETY.md` and the transfers paragraph with the code, or, if text is wanted, send it deliberately. No code change needed for the true state.
Effort: S.

**DEV-03 (medium): inbox images keep EXIF and GPS.** The share extension, photo picker, App Intent files (iOS) and the Android share target stream originals unchanged (`ServicesInboxShareCapture.swift`, `ViewsInboxCapture.swift:199`, `AppIntentsSaveToClearListIntent.swift:72`, Android outbox). Location, device model and time then sit in the private bucket and, on the image path, go to the model. Not needed by any feature (dates come from the content).
Fix: on enqueue, rewrite JPEG/HEIC/PNG through ImageIO (`CGImageDestination` with `kCGImageDestinationMetadata` omitted, orientation baked in) on iOS and `ExifInterface`/`Bitmap.compress` on Android, keeping the file within the 10 MB cap and recomputing the SHA-256. Keep PDFs as is.
Effort: M.

**DEV-04 (medium): the device sends a second copy of a receipt photo to Anthropic whenever the Edge function fails.** `shouldRetryWithPersonalKey` re-sends the same upload on 429/5xx/402 when a personal key exists (`ServicesClaudeReceiptService.swift:96-109`; Android equivalent). Disclosed (Legal "Your own Anthropic key") but the key-holder may not expect a fallback to a different processor relationship (their own account) without being told per scan. Fix: show one line when the personal key is used; keep the behaviour.
Effort: S.

**DEV-05 (medium): deleting a personal list or item in the app leaves the server backup copy.** Policy "Cloud backup" and `android/docs/PLAY_DATA_SAFETY.md` §6 (row 130) say so; iOS behaves the same. Item names, notes and prices remain until account deletion. Erasure and storage-limitation gap that the person cannot fix in the app. Fix: delete or tombstone the backup row on list/item delete (needs a backend change and an `API_CONTRACT.md` update), or add an in-app "Delete cloud backup" action. Only the first fully closes it.
Effort: M (client + backend).

**DEV-06 (medium): store labels do not cover the Smart Inbox.** `android/docs/PLAY_DATA_SAFETY.md` has no inbox row; the main `PrivacyInfo.xcprivacy` is correct in categories (PR §6) but its place-search comment is wrong (C4), it does not record Open Food Facts as a recipient, and the Share and Safari manifests declare no collected data though they queue user content. Fix: add the Play rows (Files and docs, Messages/emails, Web history for Safari-captured URLs, Device ID) and correct the manifest comment; review the extension manifests against Apple's guidance.
Effort: S.

**DEV-07 (low-medium): Safari and share URLs are sent with their full query and fragment.** Page URLs can carry session or reset tokens, e-mail addresses or tracking IDs. `ServicesInboxSafariCapture.swift:21-31` clips length only; the share path is the same. Fix: strip the fragment, and drop known token-bearing parameters (`token`, `access_token`, `key`, `code`, `session`, `utm_*`, `fbclid`, `gclid`) before enqueue, on both platforms; keep the path and any parameter listed in an allow list used for product pages. Server fetches the URL, so over-stripping can break a link: test on retailer URLs.
Effort: S.

**DEV-08 (low-medium): item names go to Open Food Facts from both apps, with the device IP, by default.** `ServicesNutritionService.swift:127, 217`; Android `OpenFoodFacts.kt:46`. Names are shopping items and can imply health (insulin, gluten-free, baby formula), which is Art. 9-adjacent. Disclosed in the policy (published section "Product and nutrition information"), not in the App Store label, and there is no switch. Fix: add a Settings switch for nutrition lookups (default off or on-demand when the person opens Nutrition); keep barcode lookups (no personal data). Send only the generic `normalizedName` (already computed: `ProductName.canonical`) rather than the printed line name.
Effort: S.

**DEV-09 (low): Android logs error text in release builds.** `ClearlistApp.kt:78`, `ErrorText.kt:36`. Fix: log the exception class only, or strip `Log.w` via R8 in release.
Effort: S.

**DEV-10 (low): lock-screen exposure.** iOS widgets and Lock Screen accessory show list and item text with no locked-device redaction (`ClearlistWidget.swift:69`, `TripNowNextWidget.swift:61`); Android notifications are `VISIBILITY_PUBLIC` (`AndroidShoppingNotices.kt:85`, `AndroidNowNext.kt:142`). Fix: `.privacySensitive()` on item text and `VISIBILITY_PRIVATE` with a `setPublicVersion` generic text. Note a trade-off: the feature is partly the glanceable list.
Effort: S.

**DEV-11 (low): no app-switcher masking and Android `allowBackup` includes receipts and loyalty cards.** Optional: blur on `scenePhase == .inactive` for receipt, bill, inbox and settle-up screens; consider `FLAG_SECURE` only on the inbox original viewer. Backup scope is deliberate (restores the lists) and disclosed in draft text; publish it (WEB-02) rather than change it.
Effort: S.

**DEV-12 (low, parity): Android inbox files get no on-device OCR.** iOS sends sidecar text so the server skips the image path; Android always sends the image (`InboxEnvelope` has no sidecar). The model sees a full image with its EXIF and every printed identifier; the iOS share extension has the same gap. ML Kit text recognition is already a dependency. Not a leak by itself; it widens what a model call sees, and it blocks any later client-side blanking on Android.
Effort: M.

**DEV-13 (low, note): MapKit and `MKDirections` send typed place text and routing endpoints to Apple.** Inherent to the feature, disclosed for trip-AI (`UtilitiesTripAIText.swift:65`), not for plain place search (C4). Fix: wording only.
Effort: S.

### WEB (website and public claims)

**WEB-01 (high, owner-visible): the published privacy policy omits the sections that GDPR Articles 13-14 require.** Because every `showDraftPolicy` block is excluded by default, the live `/privacy` has no controller postal address, lawful bases, recipients and processors (Supabase, Anthropic, Apple, Google, Open Food Facts), international transfers, retention periods, data-subject rights list, children, website storage, Android backup, OpenFreeMap, AI receipt reading or booking import, and says nothing about the Smart Inbox. The delete-account page is published and sound. Contact for requests exists (`feedback@clearlist.app`), but the rights it supports are not listed. `web/src/pages/Legal.tsx:6-8`, draft blocks throughout; `web/scripts/check-no-drafts.mjs`.
Fix: owner approves the drafts; fill the placeholders (postal address, company number, deletion-receipt period, Supabase PITR window); add a Smart Inbox section from PR §2-4; correct C1, C3; drop draft flag for the build. This is mostly owner and legal work.
Effort: M (text) plus owner decisions.

**WEB-02 (medium): the draft text discloses things the app does that the public page does not.** FCM installation ID and ML Kit diagnostics to Google on Android, OpenFreeMap IP exposure, Android Auto Backup, usage records (90 days), Anthropic US retention. `Legal.tsx` "Google services on Android" is published, but "Who receives information", "International transfers" and the backup paragraph are drafts. Same fix as WEB-01.
Effort: S once WEB-01 is approved.

**WEB-03 (low): no Content-Security-Policy.** Static site, no third-party origins, so a strict CSP is easy: `default-src 'self'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src 'self' data:; connect-src 'self' https://*.supabase.co; base-uri 'none'; frame-ancestors 'none'; form-action 'self'`. `public/.htaccess:46-50`; `public/_headers`. Note `_headers` is for Netlify-style hosts only; Apache reads `.htaccess`. Check the Vite build for inline style and the module script before enforcing; ship as Report-Only first.
Effort: S.

**WEB-04 (low): invite token reaches the host's access log.** `/join?token=...` is a query string, logged by Apache at DreamHost with the visitor IP, for as long as the host keeps logs. The token is a bearer credential valid seven days (policy). Referrer leakage is closed (`no-referrer` in meta and header). Fix: ask the host for the log retention; move the token to the fragment (`/join#token=...`), which is never sent to the server and which `site.mjs` can read from `location.hash`; update the iOS, Android and server link builders and the AASA/App Links paths together. Only do this if the owner wants it: it changes the invitation format for both apps.
Effort: M (cross-platform).

**WEB-05 (low): visitor IP is processed by the host and the Supabase project.** No cookies or analytics. The page makes no Supabase request unless the legacy "Sign out" button is used. Confirm host log retention and mention hosting in the policy "This website" section (draft).
Effort: S.

**WEB-06 (info, clean):** no Google Fonts or other font CDN, no analytics, no embeds, no cookies, referrer policy `no-referrer`, `X-Frame-Options: DENY`. The 2022 Munich Google Fonts ruling does not apply to this site.

## 8. Priorities for the planner

1. DEV-01 + WEB-01 + DEV-02 + WEB-02 together: one consent and transparency change (new first-use sheet, corrected and published policy text).
2. DEV-03 and DEV-07: small, local, keep every feature, remove personal data nobody needs.
3. DEV-05: needs a backend decision (the other agents' S-DB covers the server side of the same row).
4. DEV-08, DEV-09, DEV-10, DEV-11, WEB-03: low-risk hardening.
5. Redaction of image or sidecar content on the device stays optional; the server's typed placeholders (G-D1) cover it without losing booking, payee or merchant fields.

Not verified here (needs the owner or other agents): Anthropic retention terms; DreamHost log retention; whether the live site is built with `VITE_SHOW_DRAFT_POLICY` unset; Android inbox cache cleanup; Watch app contents beyond its privacy manifest (`ClearlistWatch Watch App/PrivacyInfo.xcprivacy`, `ClearlistWidget/PrivacyInfo.xcprivacy` were not re-read).

## 9. Fixed by G-05

Branch `local/gdpr-client`. Every fix keeps the feature; only the data that crosses the boundary changes. Commits are short hashes in that branch.

| Finding | Fix | Commits | Evidence |
| --- | --- | --- | --- |
| DEV-03 images keep EXIF and GPS | `InboxOutbox.enqueueFile` strips an image before it is hashed. iOS: `InboxImageMetadata` copies a JPEG losslessly with `CGImageDestinationCopyImageSource` (GPS, EXIF, XMP, IPTC and maker notes out; orientation flag back on the clean copy), and redraws HEIC and PNG upright because ImageIO copies those with their metadata; every result is read back and checked. Android: `InboxImageMetadata` works on the file's segments, so no re-encode and no Android class (JVM-testable): JPEG keeps frame, tables, JFIF and ICC and a 36-byte orientation-only EXIF block; PNG keeps image chunks; HEIC has its Exif and XMP items blanked in place. PDFs and text are untouched. SHA-256 and size are those of the stored file. Bytes that are not the image they claim (no parse) come back unchanged. | `d917964a`, `bd88fd8d` (Android); `7c880a0d` (iOS) | Android `InboxImageMetadataTest` (JPEG with GPS, make, XMP, IPTC, comment and trailer: all gone, same pixel size and pixels; rotated JPEG keeps orientation only; PNG; HEIC; PDF and text untouched; outbox hash and size) runs and passes (`:core:data:check` and `:core:network:check`, ktlint included, pass). iOS: a native `swiftc` run of the same code and of `InboxOutbox.enqueueFile` on JPEG (orientation 1 and 6), PNG and HEIC with GPS, make, lens, time and caption: all gone, size and hash match the stored bytes, JPEG and PNG pixel size unchanged (HEIC with orientation 6 is redrawn upright, 40x60). `InboxImageMetadataTests` compiles in build-for-testing. |
| DEV-07 full URLs | `InboxURLSanitizer.clean` (iOS) and `InboxUrlSanitizer.clean` (Android), called in `enqueueURL` and `enqueueUrl`, so the share sheet, Safari, App Intents and the in-app capture are all covered. Drops the fragment, `utm_*`, `fbclid`, `gclid`, `dclid`, `msclkid`, `mc_eid`, `mc_cid`, `_hsenc`, `_hsmi`, `igshid`, `yclid`, `ref_src`, and parameters named exactly `email`, `e`, `token`, `access_token`, `auth`, `session`, `sid`, `key`, `code`, `password`, `reset` (case-insensitive, `%XX` of ASCII decoded); everything else is kept byte for byte in order. | `b0d6a977` (Android); `edf54d1b` (iOS) | `supabase/tests/url-sanitize-vectors.json`, 22 vectors (retailer, hotel and airline links, encoding, case, bare `?`), read by both platforms' tests. Android test passes; iOS code passes all 22 in a native run; the iOS test compiles. |
| DEV-08 item names to Open Food Facts | The search term is `ProductName.canonical(item)`, falling back to the name when it is empty; the cache stays keyed by the item name; barcode lookups unchanged. | `7d8abf88` (Android); `1fb2df25` (iOS) | New Android test: "TESCO FINEST Semi Skimmed Milk 2L" sends the canonical name and is cached under the item name. Existing nutrition tests pass unchanged. The Settings switch the finding also suggests is **not** done (a behaviour change; owner decision). |
| DEV-09 Android release logs | `ErrorText` passes only the exception class to its log, so `ClearlistApp.kt:78` can never write error text, in any build. `ErrorTextTest` was changed to the new contract (it asserted the raw text was logged). | `75f4d922` | `:core:network:test` passes. iOS `UtilitiesErrorText.swift:26` logs `String(describing: error)` without `.public`, so the unified log redacts it; left alone. |
| DEV-02 OCR text claim | `Legal.tsx`: AI reading, Who receives, International transfers and the Camera paragraph now say the image only is sent, and that text read on the device is not. Changed sentences carry `OWNER REVIEW` comments. | `cebdc23b` | `npm test` and `npm run build` pass (the draft check still fails a draft build). |
| DEV-06 / DEV-13 labels | `PLAY_DATA_SAFETY.md`: Smart Inbox rows (Files and docs, Messages, Web browsing history, Device IDs, recipients) marked DRAFT for the owner; Open Food Facts row now says the generic name. `PrivacyInfo.xcprivacy`: place-search comment corrected (MapKit sends it to Apple), Open Food Facts recorded in the header. Share manifest now declares `OtherUserContent` and `PhotosorVideos`, Safari `OtherUserContent`, all linked, app functionality, using only keys already in the app manifest. | `c51af9c5`, `92d561a5` | `plutil -lint` OK on all three manifests. No Apple key was invented. The App Store label itself is an owner step. |
| WEB-03 CSP | `default-src 'self'; script-src 'self'; style-src 'self'; img-src 'self' data:; font-src 'self'; connect-src 'self'; object-src 'none'; base-uri 'none'; frame-ancestors 'none'; form-action 'self'` in `public/.htaccess` and `public/_headers`, enforced. The built site has no inline script or style element and no third-party origin, and the web code makes no network call (its only Supabase use is a local sign-out, which sends nothing), so `https://*.supabase.co` and `unsafe-inline` are not allowed. | `580c5a7b` | Every route (`/`, `/privacy`, `/support`, `/delete-account`, `/join`, a 404) loaded in headless Chrome under the header with no violation; the same harness reports a violation when `style-src 'none'` is set. `src/lib/csp.test.ts` keeps the two files identical and checks every source and built page. |

Not done, on purpose: DEV-01, DEV-04, DEV-05, DEV-10, DEV-11, WEB-01, WEB-02, WEB-04 (other waves or owner decisions). DEV-12 is untouched.

**Verification status (G-05).** Web: `npm test` (62 tests) and `npm run build` pass. Android: `:core:data:check` and `:core:network:check` (ktlint, lint, unit tests, the renamed image tests) pass, and `tools/test_port_map.py --check` passes (gaps unchanged at 43). iOS: the Release build succeeded ("BUILD SUCCEEDED", covering the app and the Share and Safari extensions) and `build-for-testing` compiled every target, tests included, and finished with "TEST BUILD SUCCEEDED" (arm64 and x86_64). The full `./gradlew check` was started three times and killed or cut short by that load, so the lead ran it afterwards on `local/gdpr-client`: `./gradlew check` BUILD SUCCESSFUL (10 min 29 s, exit 0). The simulator is blocked (B1), so no iOS test was run; the new iOS code was run natively with `swiftc` instead (link vectors: 22 of 22; image strip and outbox path on JPEG, PNG and HEIC).

## 10. Fixed by D-01

Branch `local/gdpr-device-notice`. DEV-01, DEV-04 and DEV-12, on iOS (the reference) and Android. No `supabase/` change, so the wire contract is as before.

| Finding | Fix | Evidence |
| --- | --- | --- |
| DEV-01 notice before the first AI scan | `AIScanNotice` (iOS `ServicesAIScanNotice.swift`) and `AiScanNotice` with `SharedPrefsAiScanNoticeStore` (Android). The first time a signed-in account picks the AI path for a receipt or a bill, the photo waits and a dialog asks: **Continue** (remembered per account, so it asks once) or **Use On-Device** (the existing on-device OCR; nothing is remembered, so it asks again next time). Dismissing it drops the photo. A signed-out scan with the person's own key goes straight to Anthropic under their own account and shows no notice. The scanner UI is otherwise unchanged. Claims checked against the code: `parse-receipt` does not store the image (no storage call; it only forwards it to Anthropic); `clearlist_finish_receipt_scan` records time, endpoint, model, token counts and success in `clearlist_api_usage`, which `20261128180000_clearlist_api_usage_retention.sql` purges after 90 days. `Legal.tsx` Article 6 text now describes the notice instead of saying scans do not show one. Strings and the Legal sentences carry `OWNER REVIEW`. | iOS `AIScanNoticeTests`; Android `AiScanNoticeTest`, five `ReceiptScannerViewModelTest` cases (waits and sends nothing, Continue reads with AI and remembers, Use On-Device sends nothing and asks again, dismiss drops the photo, bills too), `AiScanNoticeSourcesTest` (strings equal iOS's). |
| DEV-04 personal key | `ClaudeReceiptService.parseReporting` (iOS) and `parseReporting` (Android) say whether the personal key read the receipt (direct route or fallback from the Edge function); routing unchanged. The review shows one line, "Read with your own Anthropic key." (identifier `receipt-personal-key-note`). Bills never use the personal key (decision D12). | Android view-model tests: key fallback sets the flag, server read does not. |
| DEV-12 Android OCR sidecar | `InboxShareCapture` reads each PDF or image after `InboxOutbox.enqueueFile` has stripped its metadata (DEV-03) and before it is hashed and committed, with ML Kit (`MlKitInboxSidecarReader`, no new SDK). Images are decoded no larger than about 3,000 px and rotated by the kept orientation flag; a PDF has no cheap text layer on Android, so its first 5 pages are rendered with `PdfRenderer` (2,000 px, on white) and read, as iOS reads a scan. Text goes through `InboxTextSidecar.bounded` (a port of iOS: tidy, 50,000 characters, 40,000 JSON-encoded bytes counted as `JSONEncoder` writes them, 8 useful characters minimum), is stored beside the file (`<id>.text`, removed with it) and `pages` is stored on the item. The envelope carries `text` when it fits and `pages` for PDFs and images. The read has the file's own time budget (20 s at most, less what is left of the provider window) so it can never time the file out; any failure sends the file without a sidecar. Channel: Android has one capture path (`android_share`, in-process); the item keeps its channel, and the server accepts a sidecar on any public channel. iOS only reads text on `ios_app` because its share extension has no room for it. | `InboxSidecarTest` (ports of iOS `InboxOCRTests` sidecar cases, size limit, envelope stays within the 56 KiB budget, OCR sees the stripped bytes, budget). The shared vectors in `supabase/tests/inbox-contract-vectors.json` (which carry `text` and `pages`) still round-trip in `InboxContractVectorTest`. |

