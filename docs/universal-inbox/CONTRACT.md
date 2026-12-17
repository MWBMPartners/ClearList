# Smart Inbox ingestion contract, v1

Status: written by S1-03. Code: `supabase/functions/_shared/inbox/contract.ts`. Shared vectors: `supabase/tests/inbox-contract-vectors.json` (an identical copy is `ios/ClearlistTests/InboxContractVectors.json`). Tests: `supabase/tests/inbox-contract.test.mjs`. The Android summary is in `android/docs/API_CONTRACT.md` ("Smart Inbox").

The contract is provider-neutral: it names no model and no channel-specific field. Every channel, now or later, produces the same envelope and reaches the same pipeline.

## 1. Version

- The envelope carries `"v": 1`, an integer. Any other integer gets `400 unsupported_version`. A missing or non-integer `v` gets `400 invalid_envelope`.
- v1 rejects unknown fields (`invalid_envelope`), so a client cannot smuggle data the server will ignore. A change that adds a field raises `v`.
- The same rule applies to Actions v1 payloads (section 8).

## 2. Transport

`POST /functions/v1/inbox-ingest`, `multipart/form-data`:

- one part `envelope`: JSON, at most 64 KiB;
- one part `file-<n>` per file item, matching the item's `part` (`file-0` to `file-99`, unique).

One request carries a whole capture, so a single background upload-from-file is enough.

```json
{"v":1,"capture_id":"uuid","channel":"ios_share","device_id":"uuid","captured_at":"2026-12-18T09:30:00Z",
 "time_zone":"Europe/London","locale":"en_GB","source":{"title":"...","url":"..."},
 "items":[{"item_id":"uuid","kind":"file","part":"file-0","name":"Booking.pdf","declared_mime":"application/pdf",
           "byte_size":182311,"sha256":"hex","pages":3,"text":"optional PDF text or OCR, 50k max"},
          {"item_id":"uuid","kind":"url","url":"https://...","title":"..."},
          {"item_id":"uuid","kind":"text","text":"..."}]}
```

| Field | Rule |
| --- | --- |
| `capture_id`, `device_id`, `item_id` | UUIDs. `item_id` is unique within the capture. |
| `channel` | A public channel (section 4). |
| `captured_at` | ISO 8601 with a zone (`Z` or `+hh:mm`), optional fractional seconds. |
| `time_zone` | An IANA zone the platform recognises, at most 64 characters. |
| `locale` | A language tag such as `en_GB` or `fr`, at most 35 characters. |
| `source` | Optional. `title` at most 500 characters, `url` http or https at most 2,048. The object is at most 4 KiB. |
| `items` | 1 to 10 items. |
| file item | `part`, `name` (1 to 255 characters), `declared_mime`, `byte_size` (1 to 10,000,000), `sha256` (64 lowercase hex characters, of the file bytes), optional `pages`, optional `text` (sidecar, at most 50,000 characters). |
| url item | `url` (http or https, at most 2,048 characters), optional `title` (at most 500). |
| text item | `text`, not blank, at most 100,000 characters (code points). |

Allowed `declared_mime` (parameters such as `; charset=utf-8` are ignored, case is ignored): `application/pdf`, `image/jpeg`, `image/png`, `image/heic`, `image/heif`, `text/plain`.

## 3. Auth boundary

- `Authorization: Bearer <Supabase JWT>` from inside the app, or `X-ClearList-Capture: <key_id>.<secret>` plus the public `apikey` header from the extension, shortcuts and background sends.
- The function runs with `verify_jwt=false` (as `delete-account` does) and checks both credentials itself.
- **The owner comes only from the credential.** An envelope, item, source or action payload that names an owner is refused with `400 invalid_envelope`. The check is recursive and ignores case, `_` and `-`: `owner`, `owner_id`, `ownerId`, `user_id`, `uid`, `account_id`, `created_by`, `sub`, `tenant_id` and similar.
- A client never chooses the owner, the lane, the domain, the policy or a status.

## 4. Channels

| Channel | Route | Notes |
| --- | --- | --- |
| `ios_share`, `ios_app`, `ios_shortcut`, `ios_safari`, `android_share`, `android_app` | Public | Accepted on `inbox-ingest`. |
| `test_synthetic` | Trusted only | Proves a second adapter reaches the same pipeline. |
| `email` | Trusted only | Reserved for Part 2. |

A trusted-only channel on the public route gets `403 channel_disabled`. An unknown channel gets `400 invalid_envelope`. The TypeScript validator takes a `route` argument: `"public"` for the HTTP function, `"trusted"` for server code. In Part 1 the database check constraint on `inbox_imports.channel` still rejects `email`, so the trusted path accepts the type but nothing can store it until Part 2 lifts the constraint.

## 5. Limits

| Limit | Value | Error |
| --- | --- | --- |
| Items per capture | 10 | 413 `too_large` |
| Envelope part | 64 KiB | 413 `too_large` |
| One file | 10,000,000 bytes | 413 `too_large` |
| One request (all files) | 30,000,000 bytes | 413 `too_large` |
| Text | 100,000 characters | 413 `too_large` |
| URL | 2,048 characters, http or https | 400 `invalid_envelope` |
| Sidecar text | 50,000 characters | 413 `too_large` |
| PDF pages processed | 10 (the rest are kept for review) | not an error |
| Per account | 60 items an hour, 300 a day, 20 failed AI tasks a day | 429 `rate_limited` with `Retry-After` |

The envelope is size-checked before it is parsed. A request is refused on `Content-Length` before its body is read, and the streamed total is checked again while reading.

## 6. File types

The server parses no untrusted format. It sniffs the first bytes and requires them to match the declared family:

| Bytes | Type |
| --- | --- |
| `%PDF-` | `application/pdf` |
| `FF D8 FF` | `image/jpeg` |
| `89 50 4E 47 0D 0A 1A 0A` | `image/png` |
| `ftyp` at offset 4 with brand `heic heix hevc hevx heim heis hevm hevs` | `image/heic` |
| `ftyp` at offset 4 with brand `mif1 msf1` | `image/heif` |
| valid UTF-8 in the first 8 KiB with no NUL or other control characters (tab, LF, CR and FF allowed) | `text/plain` |

HEIC and HEIF are one family. A mismatch, an unsupported declared type or unrecognised bytes gets `415 unsupported_type`. The declared type is never trusted. A short sample is never an error: it is unknown, or text.

## 7. Errors and idempotency

Every error body is `{"error": code, "message": "...", "retryable": bool}`. `message` is for logs, never for display, and never contains user content.

| Status | Code | Retryable | Client action |
| --- | --- | --- | --- |
| 202 / 200 | | | Mark Received (200 is a replay). |
| 400 | `invalid_envelope`, `unsupported_version` | no | Keep the item, show "Couldn't Send", log it as a bug. |
| 401 | `unauthenticated` | yes | Keep the item. Register a new key on next open, then retry. |
| 403 | `channel_disabled`, `not_enabled` | yes | Keep the item and retry when the flag or setting changes. |
| 409 | `idempotency_conflict` | no | Keep the item and report it. |
| 413 / 415 | `too_large`, `unsupported_type` | no | Show "Too Large" or "Can't Read This Type". Never retry. |
| 429 | `rate_limited` | yes | Retry after `Retry-After`. |
| 5xx / 503 | `unavailable` | yes | Back off. After 24 hours, ask the user. |

**Success body.** 202 (new) and 200 (replay) both return:

```json
{"v":1,"capture_id":"uuid","imports":[{"item_id":"uuid","import_id":"uuid","status":"received"}]}
```

- There is one entry per envelope item, in envelope order.
- `status` is the import's server status: `received`, `queued`, `processing`, `needs_review`, `filed`, `failed` or `quota_held`. A replay returns the current status.
- Clients key on `item_id`, store `import_id`, and treat any 2xx as Received even when the body can't be read. The iOS uploader (`ServicesInboxUploader.swift`) does this.
- Unknown fields are ignored, so later versions can add to the body.

**Idempotency.** The key is (owner, `capture_id`, `item_id`). A replay with the same content (same `sha256` or text or URL) gets 200 with the original import ids and statuses: no new rows, objects or charges. A replay with different content gets 409 `idempotency_conflict`. Clients reuse the same ids on every retry, including after a crash.

## 8. Actions v1

An action is a proposal the device applies once. Each payload carries `new_ids` for every record the device will create, allocated by the server, so two devices applying the same action create the same ids. Payloads reject unknown fields and owner fields.

| Kind | Payload |
| --- | --- |
| `trip.add_plans` | `new_ids {trip?, plans[]}`, optional `new_trip {title, destination?, start_date?, end_date?}`, `plans[1..20] {kind: flight\|hotel\|train\|event\|other, title, starts_at?, ends_at?, start_date?, end_date?, place?, reference?}`. A plan prints a time (`starts_at`, `ends_at`: a timestamp with offset) or only a day (`start_date`, `end_date`: YYYY-MM-DD), never both for the same end; a date-only plan is untimed, and no midnight is invented. `new_ids.plans` has one UUID per plan. `new_trip` and `new_ids.trip` appear together or not at all. |
| `receipt.create` | `new_ids {receipt, items[]}`, `merchant`, `purchased_on` (YYYY-MM-DD), `currency` (ISO 4217, upper case), `total_minor` (integer minor units), `items[0..200] {name, quantity?, total_minor}`. One UUID per line. |
| `recipe.create` | `new_ids {recipe}`, `title`, optional `source_url`, `servings`, `ingredients[]`, `steps[]`, `suggested_items[] {name, status: on_list\|not_on_list}`. There is no "in the pantry" status. |
| `list.add_link` | `new_ids {item}`, `url` (http or https), optional `title`, `list_hint`. |

Types are exported from `contract.ts`; `validateActionPayload(kind, payload)` is used by the server before storing an action and by the device before applying one.

## 9. Trusted-service entry (future channels, Part 2 email)

A channel that is not an app (email, a webhook, a scheduled import) does not call the HTTP route. A server-side adapter authenticates its own source, resolves the owner itself, builds the same envelope, and calls:

- **TypeScript:** `submitTrusted()` in `_shared/inbox/trusted.ts` (S1-07), after `validateEnvelope(envelope, "trusted")`.
- **SQL:** `inbox_submit_core(owner, channel, envelope, attachments)`, `SECURITY DEFINER`, executable only by `service_role` (S1-02). It answers section 7's body (`v`, `capture_id`, `imports`) plus `replay` (true: answer 200), `kick` (an import waits on the instant lane) and `uploads` (`{item_id, import_id, attachment_id, object_path}` for each original to store next), and refuses with the section 7 codes as `HINT`.

There is no HTTP route to either. The trusted route accepts `test_synthetic` and `email`; the database constraint keeps `email` out of Part 1. Everything else is unchanged for a new channel: the same limits, file sniffing, idempotency on (owner, `capture_id`, `item_id`), ledger and policy. A new channel needs no contract change, only a new value in `TRUSTED_ONLY_CHANNELS` and the constraint.

## 10. Exports of `contract.ts`

`INBOX_CONTRACT_VERSION`, `INBOX_LIMITS`, `INBOX_ERROR_CODES`, `INBOX_ERROR_STATUS`, `inboxFailure`, `PUBLIC_CHANNELS`, `TRUSTED_ONLY_CHANNELS`, `ALLOWED_MIMES`, `parseEnvelopeJson`, `checkRequestSize`, `validateEnvelope(raw, route)`, `sniffMime(head)`, `checkFileBytes(declaredMime, head)`, `normalizeMime`, `ACTION_KINDS`, `validateActionPayload(kind, payload)`, and the types `InboxEnvelope`, `InboxItem`, `InboxChannel`, `InboxRoute`, `InboxResult<T>`, `InboxErrorBody`, `InboxActionKind`, `InboxActionPayload` and the four payload types. Results are `{ok: true, value}` or `{ok: false, status, body}`, where `body` is the wire error body.
