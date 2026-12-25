# G-03 baseline: logs and third parties (not the AI provider)

Tests: `supabase/tests/gdpr-logs.test.mjs`, `supabase/tests/gdpr-third-party.test.mjs` (helpers in `supabase/tests/gdpr/capture.mjs`). Both pass; `KNOWN_LEAKS` in the log test is empty, the third-party test lists the accepted-for-now entries below.

## 1. Console inventory (65 calls, pinned by the log test)

Every message is a fixed string or carries only a code, a status, a class name or a count. The test drives each function on its happy and failing paths with canary-laden input (provider 4xx/5xx echoing the canaries, thrown exceptions, timeouts, database errors) and scans the output for personas, JWTs, bearer headers, keys and 64-hex tokens. At baseline two paths printed free text (LOG-01, LOG-02; fixed). `join`, `parse-natural-language` and `collab-notify` (retired) make no console call.

| File | n | Can print |
| --- | --- | --- |
| `_shared/ai/account.ts` | 2 | fixed text: "The provider's account stop was not recorded" (22 Dec 2026) |
| `_shared/apple.ts` | 4 | fixed text: cache read/write failed, reservation failed, `abandon`'s constant log |
| `_shared/http.ts` | 1 | "Unhandled error:" and the error's class name |
| `_shared/inbox/kick.ts` | 1 | `{fn, outcome}`: sent, unconfigured, failed:status |
| `_shared/inbox/submit.ts` | 3 | SQLSTATE through `logCode`; error class name; "kick failed" |
| `assistant/handler.ts` | 3 | `{fn, event, purpose, policy, outcome, calls, ms}`: our own codes, a count and a time; never the question, a record or the answer. The third is the same line for reading what lists are for (`lists.about`), with how many lists: never a list's name, its items or the words that came back |
| `delete-account/handler.ts` | 1 | fixed text (no provider body, nonce or token) |
| `fx/frankfurter.ts`, `fx/handler.ts` | 5, 1 | "FX upstream failed: timeout/network/http N/invalid"; "FX reservation failed" |
| `inbox-api/handler.ts` | 3 | `{fn, status, code}` (our own error code); error class name; "kick failed" |
| `inbox-ingest/handler.ts` | 2 | `{fn, status, code}` or counts `{imports, files, stored, kicked}`; error class name |
| `inbox-worker/handler.ts`, `index.ts` | 4, 3 | `{fn, status, mode}`; secrets-equal warning (fixed text); `INBOX_REF_KEY` missing warning (fixed text, P1-L14, 20 Dec 2026); pass summaries (counts, `logCode` of a store error); error class names |
| `link-preview/handler.ts` | 2 | "reservation failed"; "failed: <FetchError code>" (an enum, never the URL) |
| `list-notify/handler.ts` | 11 | fixed text (including "Push keys lookup failed", P-01, and kind `progress`'s "Live update failed" and "Could not forget live activities"); `APNs/FCM <status> <logCode(reason)>`. Kind `progress` (docs/widgets/DESIGN.md §7.2) adds 6 calls, the same texts on its own path: never a device or activity token, a count or a list id |
| `parse-receipt/handler.ts`, `mode-scan.ts` | 1, 5 | fixed text; "Anthropic API error <status>" |
| `places/handler.ts`, `maps.ts` | 2, 2 | "Places upstream failed"; "Apple Maps refused the key" |
| `trip-ai/*` | 6 | fixed text; error class name; "model call failed: HTTP <status>"; stage code |
| `weather/handler.ts`, `weatherkit.ts` | 2, 1 | fixed text |

Not logged anywhere: push tokens, end-to-end push keys, JWTs, API or capture keys, request or provider bodies, URLs, user content. The log test's driver "push (end-to-end keys)" runs both notifiers with keyed devices, failing providers and a key lookup that throws with the keys in its message; `KNOWN_SECRETS` holds the test keys. The driver "list-notify (progress)" does the same for Live Activity updates, with the forgets throwing the activity and device tokens in their messages (a 64-hex token printed would fail the secret-shape scan).

## 2. Third-party requests

| Third party | Sent | Verdict |
| --- | --- | --- |
| Apple Maps autocomplete | `q` as typed, `lang`, `resultTypeFilter`, `searchLocation` at 1 decimal (about 11 km), `Authorization` only | minimal |
| Apple Maps geocode | `q` or an Apple completion path, `lang` | minimal |
| Apple Maps ETA (`places`) | origin and destinations at 6 decimals (about 0.1 m), mode, optional departure | 3P-03 |
| Apple Maps (`trip-ai`) | search bias at 2 decimals, ETA at 4 | minimal |
| WeatherKit | lat/lng at 2 decimals (about 1 km), `dataSets`, `timezone`, date window, `Authorization` only | minimal; no identifier, extra request fields are dropped |
| Link fetches (`link-preview`, `_shared/safe-fetch`) | `GET <path+query>` and `Host`, `User-Agent: Mozilla/5.0 (compatible; ClearListLinkPreview/1.0)`, `Accept`, `Accept-Language` (the person's language), `Accept-Encoding`, `Connection`. No Cookie, Authorization, Referer or user id. | URL is sent whole: 3P-01 |
| APNs | device token in the URL; JSON payload below; `apns-topic` is the bundle id | see table |
| FCM | OAuth token request (service-account JWT); message with device token, notification, `data` ids, channel | see table |

No user id, device id, e-mail or JWT of the person goes to Apple Maps, WeatherKit, APNs payloads or FCM payloads. The tests plant them in the request and find none outgoing.

## 3. Push payloads

All alerts carry `listID` (and `billID` or `settlementID`): opaque UUIDs the app routes on. Wording is shared by APNs and FCM.

| Notifier | Alert text | Personal data | Verdict |
| --- | --- | --- | --- |
| collected | title `<emoji> <list name>`; body `<actor> ticked off <items>` | actor's full display name, list name, up to 3 item names | 3P-04, 3P-05, 3P-06 |
| given | `<actor> gave you <items>` | same | same |
| shopping | `<actor> is at the shop. Add anything you need now.` | actor full name, list name | 3P-04, 3P-05 |
| noted | `<actor> on <item>: "<note>"` or `<actor> left notes on <items>` | actor, list name, item name, the note's text | 3P-06 (note text) |
| bill | `<actor> scanned a receipt at <merchant> - pick what you had` | actor, list name, merchant (cut to 40) | 3P-07 |
| settlement | `<actor> says <payer> paid you <amount>` etc. | actor, payer's name, amount, list name | 3P-07 |
| inbox digest | title `Smart Inbox`; `N items need a look`; `inbox: digest` | none (a count) | clean |
| inbox urgent | same text; `inbox: urgent`, `importID` for one alert | an opaque import id | clean |

The device token and user id are never in a body (APNs: token only in the URL; FCM: token only as `message.token`).

**After P-01 (`PUSH_E2E.md`).** The table above now describes only devices that registered no key (older apps), while `PUSH_LEGACY_PLAINTEXT` is not `off`. A device with a key gets "ClearList" / "New activity", the category (`list` or `inbox`) and an AES-256-GCM envelope. Every text and routing id is inside the envelope. The third-party test scans these with the base64 fields decoded and finds no canary.

## 4. Fixed

- `14bd5ad6`, `dd2adb22`: the two tests.
- `7040f27c` fix(supabase): `_shared/log.ts` `logCode()` keeps only short codes. Applied to the APNs/FCM `reason` in `list-notify` (LOG-01), the store `hint`/`code` in `inbox-worker` pipeline and batch logs (LOG-02), and the SQLSTATE in `_shared/inbox/submit.ts`.
- Coordinates: nothing to change. Weather and autocomplete were already rounded (2 and 1 decimals); `places` ETA is pinned to 6 decimals by `places-handler.test.mjs` and a route needs precision, so it is a finding.

## 5. Findings

| ID | Sev | Finding | Evidence |
| --- | --- | --- | --- |
| LOG-01 | low (fixed) | `list-notify` printed the provider's `reason` string verbatim: `APNs 400 <reason>`. A provider echoing request text would reach the logs. | log test driver "list-notify", baseline entry `ava/*`; `7040f27c` |
| LOG-02 | low (fixed) | The worker printed a database error's `hint` (else `code`) as the log's `code`, unchecked; a Postgres hint can quote identifiers. | driver "inbox-worker (handler)": 429-character line with the canaries; `7040f27c` |
| 3P-01 | medium | Link fetch requests the exact URL shared, so `email=`, `mc_eid=`, `utm_*` and tokens in it reach that site (the person already sent them there by following it, but ClearList fetches again server-side and from its own address). Owner decision: stripping can break a fetch. | `gdpr-third-party` link test: all four forwarded |
| 3P-02 | low | `Accept-Language` carries the person's language; the user agent names ClearList. Harmless, noted. | same test |
| 3P-03 | low | `places` ETA sends the person's origin at about 0.1 m; `trip-ai` ETA rounds to 4 decimals (about 11 m). Rounding to 4 would need `places-handler.test.mjs` (pins `51.519413,-0.126957`) to change. | maps test, `maps: eta coordinates finer than 4 places` |
| 3P-04 | medium | Every list alert shows the actor's full display name on the lock screen and to Apple/Google; a first name would do. Text change: finding only. | `collected..settlement: ava/name` |
| 3P-05 | low | The list's name is the alert title; people name lists after people and places. | `jose/name` entries |
| 3P-06 | medium | Item names and, for `noted`, the note's text go in the alert. A note can hold an Article 9 detail and shows on a locked phone. Content-free alerts (as the inbox uses) would remove it; changes what the person sees. | `siobhan/phone`, `minh/email` entries |
| 3P-07 | low | The bill's merchant, the payer's name and the amount are in the alert. | `hamish/name`, `kai/name` entries |

Fixed by U-01: 3P-01 (`_shared/safe-fetch` now strips the fragment and tracking/token parameters from the first request of every server link fetch, `link-preview` and the Smart Inbox page fetch; vectors in `supabase/tests/url-sanitize-vectors.json`) and 3P-03 (`places` ETA origin and destinations rounded to 4 decimals).
