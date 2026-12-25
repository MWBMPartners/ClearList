# Smart Inbox ingestion contract, v1

Status: written by S1-03; section 11 (the device RPCs) by S1-06; the reconciling kinds of section 8 and section 13 by S2-03; the remaining domains' kinds of section 8 and section 16 by S2-09. Code: `supabase/functions/_shared/inbox/contract.ts`. Shared vectors: `supabase/tests/inbox-contract-vectors.json` (an identical copy is `ios/ClearlistTests/InboxContractVectors.json`). Tests: `supabase/tests/inbox-contract.test.mjs`. The Android summary is in `android/docs/API_CONTRACT.md` ("Smart Inbox").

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
| any string | No U+0000 anywhere in the envelope, a key or a value (the server can't store it): `400 invalid_envelope`, not retryable (S1-15). Strip it before sending. |

V2 adds one optional key to the envelope, `origin` (where the capture was started), and two kinds of action, `item.save` and `item.set_details`. Neither reaches a released app: `android/docs/API_CONTRACT.md` §19.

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
- `status` is the import's server status: `received`, `queued`, `processing`, `needs_review`, `filed`, `failed` or `quota_held`. A new capture is `queued` (or `duplicate`): it is never `quota_held` at capture, because a task is reserved only once the worker finds the item needs the model (S1-15); a later poll shows the hold. A replay returns the current status.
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
| `trip.update_plans` | An amendment (S2-03). `new_ids {}` (nothing is created), `target {action}` (the `trip.add_plans` action whose apply made the plans), `plans[1..20] {id, changes[1..6] {field, from, to}}`. `id` is the plan's id: that action's `new_ids.plans[i]`. `field` is `title`, `starts_at`, `ends_at`, `start_date`, `end_date` or `place`; `from` is the value the device should still hold and `to` the new one, each null (unset) or what `trip.add_plans` takes for that field. A field changes once per plan, `from` and `to` differ, a title is never cleared, and no plan is set to a time and a date for the same end. |
| `trip.cancel_plans` | A cancellation (S2-03). `new_ids {}`, `target {action}`, `plans[1..20] {id, title?}` (the plans to mark cancelled; `title` only to show), optional `refund {amount_minor, currency}` (what the notice says was paid back, shown with it; `amount_minor` at least 1). Always reviewed. |
| `receipt.refund` | A refund (S2-03). `new_ids {line}` (the refund line the device adds to the receipt), `target {action, receipt}` (the `receipt.create` action and its `new_ids.receipt`), `currency`, `amount_minor` (at least 1), optional `refunded_on` (YYYY-MM-DD), optional `changes[0..1] {field: "total_minor", from, to}` (the receipt's total before and after). Always reviewed. |
| `expense.create` | A personal expense (S2-09), as the app's Add Expense saves one: a closed bill with one line and only "You". `new_ids {bill, line}` (two different UUIDs), `title` (1 to 200 characters: the restaurant or the supplier, as printed), `spent_on` (YYYY-MM-DD), `currency` (ISO 4217, upper case), `amount_minor` (1 to 1,000,000,000). From a restaurant receipt or a paid invoice. Always reviewed. |
| `bill.draft_split` | A draft split of a restaurant bill (S2-09), as Receipts ▸ Split a Bill makes one from a scan: an open personal bill. `new_ids {bill, lines[]}` (one UUID per line, none equal to `bill`), `merchant` (1 to 200), optional `billed_on` (YYYY-MM-DD), `currency`, `lines[1..200] {name (1 to 200), quantity? (a whole number, 1 to 999), total_minor (0 to 1,000,000,000)}`, optional `service_minor`, `tip_minor`, `tax_minor` (tax added on top; tax already inside the prices is not carried), `discount_minor` (on the whole bill) and `total_minor` (the printed total), each 0 to 1,000,000,000. Always reviewed. |
| `list.add_items` | Shopping-list items (S2-09) for a list the person picks. `new_ids {items[]}` (one UUID per item), `items[1..100] {name (1 to 200), quantity? (more than 0, at most 9999), unit? (1 to 20)}`, optional `list_hint` (1 to 200). The device skips an item already on the target list. Reviewed (the server can't see the lists). |

Types are exported from `contract.ts`; `validateActionPayload(kind, payload)` is used by the server before storing an action and by the device before applying one.

**The remaining domains' kinds** (`expense.create`, `bill.draft_split`, `list.add_items`; S2-11 applies them on iOS, A-05 on Android):

- **An expense and a split are alternatives.** A restaurant receipt proposes both, `expense.create` at ordinal 0 and `bill.draft_split` at ordinal 1, with the same `new_ids.bill`: they are two ways to record one payment, and only one may ever exist. The device shows them as one choice ("Just me" or "Split it"). It applies the one the person picks, then dismisses the other (`inbox_decide` `dismiss`). A device that finds a bill under `new_ids.bill` that this action's marker doesn't account for (the other alternative made it: an expense bill is closed with one line, a split is open) dismisses this action and never acknowledges it as applied.
- **In V2 the bill is a receipt too.** While the general reading is on, `receipt.create` follows at ordinal 2 with ids of its own, so saving it leaves the choice between the two open.
- **Records the payload doesn't list** (the "You" participant of a personal bill) are derived on the device from `new_ids.bill`, as Add Expense derives them, so two devices make the same records.
- **Shopping items** go to the list the person picks; `list_hint` only suggests one. An item whose name is already on that list (case and accents aside) is skipped, and `inbox_ack_applied` lists only the items inserted.
- **Never automatic:** a CHECK on `inbox_actions` refuses `policy: auto` for `expense.create` and `bill.draft_split`, as for a cancellation or a refund. `list.add_items` is reviewed by the policy (like `list.add_link`, it needs a list the server can't see).
- **Read, but nothing to propose (kept lines).** An import whose reading produced a draft its own adapter can't propose from (a link read from a picture has a title and no address; a receipt has a total and no shop; an invoice is due, not paid), or whose proposal fails the checks above, proposes `list.add_items` instead: one item naming what was read (the title, the shop or the supplier, with the total and its currency where they passed their checks; "Receipt, £23.40" when a receipt names no shop), or the names of the lines when only those were read (`_shared/inbox/adapters/kept-lines.ts`). There is no `list_hint`, it is always reviewed, and it never becomes the booking's or the receipt's record in section 15. So the person can put it on a list or dismiss it. With the general reading on (`universal`), what it recognised is proposed instead of a line (`item.save`, or `item.set_details` for a capture started from an item; `android/docs/API_CONTRACT.md` §19.5); the line is for when it recognised nothing, or there was none. Sensitive content, and an import nothing was read from, still propose nothing: the person dismisses the import itself (`inbox_dismiss_import`, section 11.8).
- **Not actions:** `place.save` and `reminder.suggest` are typed drafts (section 16.3). They are never written as actions, and the payload check refuses to approve an action of either kind.

**The reconciling kinds** (`trip.update_plans`, `trip.cancel_plans`, `receipt.refund`) change records an earlier action created. The device applies them under these rules (S2-04 on iOS, A-05 on Android); `applyGuarded` and `compensateGuarded` in `_shared/inbox/reconcile.ts` are the executable statement of the guard rule, and the tests in `supabase/tests/inbox-reconcile.test.mjs` pin it:

- **The target.** The records are the ones the target action's apply made, by the server ids: the plan ids are its `new_ids.plans`, the receipt is its `new_ids.receipt`. While the target action isn't applied on this device, leave the reconciling action unclaimed. A target record that no longer exists (undone, deleted) is skipped and reported; acknowledge with `{}`.
- **The guards.** Each change lands only where the record still holds `from`. Where it already holds `to`, it is done (a replay changes nothing). Anywhere else the person has edited it since: keep their value, never overwrite it, and say so ("You've changed this since; it was kept"). A plan's start (`starts_at`, `start_date`) and end (`ends_at`, `end_date`) each move together: both guards hold or neither field changes. A field the change set doesn't name is never touched.
- **A cancellation** marks each plan cancelled (crossed out). Nothing is deleted. A plan already cancelled is done.
- **A refund** inserts one line under `new_ids.line` (the refunded amount as a negative line) and applies `changes` under the guards. Acknowledge `{"<line id>": fingerprint}` as for any inserted record.
- **Undo** is `inbox_undo`, as for any action. The compensation puts each field (or start or end pair) back to `from` only while it still holds `to`, so a later edit is never clobbered. A cancelled plan is restored only while it is still cancelled. The refund line is removed only while its fingerprint matches.
- **Never automatic:** a `trip.cancel_plans` or `receipt.refund` is always `policy: review` (a CHECK on `inbox_actions` refuses `auto`), so only the person approves it. A `trip.update_plans` is auto only when it moves times or places within the same days, on a plan the device has applied, with every auto-filing gate open (PLAN §8).

## 9. Trusted-service entry (future channels, Part 2 email)

A channel that is not an app (email, a webhook, a scheduled import) does not call the HTTP route. A server-side adapter authenticates its own source, resolves the owner itself, builds the same envelope, and calls:

- **TypeScript:** `submitTrusted()` in `_shared/inbox/trusted.ts` (S1-07), after `validateEnvelope(envelope, "trusted")`.
- **SQL:** `inbox_submit_core(owner, channel, envelope, attachments)`, `SECURITY DEFINER`, executable only by `service_role` (S1-02). It answers section 7's body (`v`, `capture_id`, `imports`) plus `replay` (true: answer 200), `kick` (an import waits on the instant lane) and `uploads` (`{item_id, import_id, attachment_id, object_path}` for each original to store next), and refuses with the section 7 codes as `HINT`.

There is no HTTP route to either. The trusted route accepts `test_synthetic` and `email`; the database constraint keeps `email` out of Part 1. Everything else is unchanged for a new channel: the same limits, file sniffing, idempotency on (owner, `capture_id`, `item_id`), ledger and policy. A new channel needs no contract change, only a new value in `TRUSTED_ONLY_CHANNELS` and the constraint.

## 10. Exports of `contract.ts`

`INBOX_CONTRACT_VERSION`, `INBOX_LIMITS`, `INBOX_ERROR_CODES`, `INBOX_ERROR_STATUS`, `inboxFailure`, `PUBLIC_CHANNELS`, `TRUSTED_ONLY_CHANNELS`, `ALLOWED_MIMES`, `parseEnvelopeJson`, `checkRequestSize`, `validateEnvelope(raw, route)`, `sniffMime(head)`, `checkFileBytes(declaredMime, head)`, `normalizeMime`, `ACTION_KINDS`, `RECONCILE_ACTION_KINDS`, `REVIEW_ONLY_ACTION_KINDS`, `DOMAIN_ACTION_KINDS`, `MAX_BILL_MINOR`, `PLAN_FIELDS`, `validateActionPayload(kind, payload)`, `TYPED_DRAFT_KINDS`, `TYPED_DRAFT_FLAGS`, `TYPED_DRAFT_MODULES`, `PLACE_CATEGORIES`, `validateTypedDraft(kind, draft)`, and the types `InboxEnvelope`, `InboxItem`, `InboxChannel`, `InboxRoute`, `InboxResult<T>`, `InboxErrorBody`, `InboxActionKind`, `InboxActionPayload`, `FieldChange`, `PlanField`, the ten payload types, `TypedDraftKind`, `TypedDraft`, `PlaceCategory` and the three typed-draft types. Results are `{ok: true, value}` or `{ok: false, status, body}`, where `body` is the wire error body.

## 11. Device RPCs

Written by S1-06: `supabase/migrations/20261218100200_inbox_device_rpcs.sql`, tested by `supabase/tests/inbox-device-rpcs.test.mjs`. The apps read results and apply them through five RPCs, called as PostgREST calls any function: `POST /rest/v1/rpc/<name>` with the user's JWT and a JSON body of named arguments. Only `authenticated` may call them. The server never writes personal data (PLAN §0 decision 4). It keeps proposed actions; a device applies each one exactly once, under the ids in its payload's `new_ids`, and says so.

### 11.1 The state poll

`inbox_state(p_since text DEFAULT NULL, p_limit integer DEFAULT 100)` answers:

```json
{"cursor":"2026-12-18T09:28:00.123456Z|00000000-0000-0000-0000-000000000000","more":false,"unresolved":2,
 "counts":{"needs_review":2,"ready":1},"imports":[{"id":"uuid","status":"needs_review","...":"..."}],
 "actions":[{"id":"uuid","state":"proposed","version":1,"...":"..."}],"server_time":"2026-12-18T09:30:00.123456+00:00"}
```

- **Delta:** the caller's imports and actions changed after the cursor, oldest first, at most `p_limit` (1 to 200) of both together. Start with `p_since` null and keep the `cursor`. While `more` is true, call again straight away with it. The cursor is opaque.
- **Repeats:** once a call is caught up, the cursor steps back two minutes, so a row whose transaction committed late is not lost. Rows can therefore come more than once: upsert them by `id`.
- **`unresolved`** is the toolbar count: imports in `needs_review`, `failed`, `quota_held` or `consent_held`. It never counts `ready` (organised, waiting for a device to apply it), `filed`, the in-flight statuses (`received`, `queued`, `processing`), `duplicate`, `dismissed` or `undone`.
- **`counts`** is the number of the caller's imports in each status they have (a status with none is left out).
- **An import** is `{id, capture_id, item_id, channel, kind, status, lane, domain, duplicate_of, source, url, text_preview, device_id, captured_at, last_error, retain_until, resolved_at, created_at, updated_at, original}`. `text_preview` is the first 200 characters of a text import. `original` is `{attachment_id, mime, byte_size, page_count}` while the file is kept, else null. The text body, the content hash, the capture key and the owner are never sent.
- **An action** is `{id, import_id, extraction_version, ordinal, kind, payload, match, question, policy, state, version, claim_device, claim_until, applied_ids, undo_id, undone_at, created_at, updated_at}`.

### 11.2 Action states and versions

```
proposed --confirm or correct--> approved --claim--> applying --ack--> applied --undo--> undone
proposed or approved --dismiss--> dismissed        approved --needs_review--> proposed
```

- The worker writes `proposed` (review) or `approved` (the auto policy), and marks the actions a rerun replaces `superseded`. Nothing else moves a state.
- Every move adds 1 to `version`, except a device renewing its own lease.
- **The import's status follows its live (not superseded) actions:** any `proposed` makes it `needs_review`; otherwise any `approved` or `applying` makes it `ready`; otherwise any `applied` makes it `filed`; otherwise `undone`, otherwise `dismissed`. Reaching `filed`, `dismissed` or `undone` sets `resolved_at`. An import the worker hasn't finished (`received`, `queued`, `processing`) keeps its status.

### 11.3 Decisions

`inbox_decide(p_action uuid, p_decision text, p_payload jsonb DEFAULT NULL, p_version integer)`:

| `p_decision` | From | To | `p_payload` |
| --- | --- | --- | --- |
| `confirm` | `proposed` | `approved`, as proposed | none |
| `correct` | `proposed` or `approved` | `approved`, with the corrected payload | required: the whole payload |
| `dismiss` | `proposed` or `approved` | `dismissed` | none |
| `needs_review` | `approved` | `proposed` | none |

- **Optimistic version:** `p_version` is the version the user saw. Any other is `stale_version`, with DETAIL `{"version", "state"}` as they are now. A retry of a decision that already landed is answered that way too, so read DETAIL and refresh.
- **Corrections** must pass section 8 (`invalid_payload`, DETAIL the reason, worded as `validateActionPayload` words it). The ids stay the server's: an id in `new_ids` that the stored payload had under the same key is kept (any case, stored in lower case), and any other is replaced by a fresh one. Apply the payload in the answer, never the one sent.
- An action a device is applying (`applying`) is `claimed` until it is applied; undo it then. Any other state is `invalid_state`.

### 11.4 Applying exactly once

1. **Claim.** `inbox_claim_apply(p_action uuid, p_device uuid)`, where `p_device` is the app's device id (the envelope's `device_id`). It takes a 24-hour lease on an `approved` action for that device: `applying`, `claim_device`, `claim_until`. While the lease is live, any other device is refused (`claimed`, DETAIL `{"claim_device", "claim_until"}`). The holder claiming again renews it, with no new version. Once it has expired, any of the user's devices may claim it again, under a new version. An `applied` action is `already_applied`; any other state is `invalid_state`.
2. **Check.** Look for the `AppliedInboxOperation` marker (the action id) and for records with the payload's `new_ids`: a device whose lease ran out may have applied it without acknowledging. Apply the payload in the claim's answer.
3. **Apply and acknowledge.** Save the records and the marker in one save, then call `inbox_ack_applied(p_action uuid, p_device uuid, p_applied jsonb DEFAULT NULL)`. `p_applied` maps the id of each record inserted (one of `new_ids`) to its fingerprint at insert time: 1 to 128 characters of `[A-Za-z0-9+/=_.:-]`, or null. Send `{}` when the records were already there. The action becomes `applied`, the lease is cleared, and `p_applied` is kept as `applied_ids` for whichever device undoes it later.
4. **Who may acknowledge.** Only the lease holder, even after its lease ran out, unless another device has reclaimed it: then the late holder is `claimed` and must not apply again. A device that finds the marker without holding the lease claims the action (once it is free), then acknowledges with `{}`. Once an action is applied (or undone since), any acknowledgement, from any device and with any `p_applied`, changes nothing and answers with the action as it stands: a replay is harmless.

### 11.5 Undo

`inbox_undo(p_action uuid, p_version integer)`:

- An `applied` action read at `p_version` becomes `undone`, with a fresh `undo_id` (a UUID the server allocates) and `undone_at`. This records the compensating action. The server touches no record and keeps `payload` and `applied_ids`.
- **Each device then compensates:** it deletes each record in `applied_ids` whose fingerprint still matches, keeps any record that was edited since ("You've changed this since; it was kept"), and marks the compensation done under `undo_id` (its `AppliedInboxOperation` marker). The field-level check is the device's; the server records intent and version.
- **Retries:** repeating an undo that landed (the action is `undone` at `p_version + 1`) answers the same, with the same `undo_id`. Any other version is `stale_version`. An action that isn't `applied` is `invalid_state`: dismiss a proposal instead.

### 11.6 Answers and refusals

The four writers answer `{action, import, unresolved}`: the action and its import shaped as in `inbox_state`, and the caller's unresolved count. Refusals are PostgREST errors `{code, message, details, hint}`. Branch on `hint`; `details` carries JSON where noted.

| `hint` | SQLSTATE | HTTP | Meaning |
| --- | --- | --- | --- |
| `account_unavailable` | 42501 | 403 | No session, or the account's deletion has started. (Without a JWT the call is refused before it runs: 401 or 403, "permission denied".) |
| `invalid_request` | 22023 | 400 | A missing or malformed argument (a bad cursor, a limit outside 1 to 200, a payload with a decision other than `correct`, a bad `p_applied`). |
| `invalid_payload` | 22023 | 400 | The payload fails section 8; `details` is the reason. |
| `not_found` | P0002 | 404 | No such action of the caller's. Another account's action gets the same answer. |
| `stale_version` | P0001 | 400 | `details` `{"version", "state"}` as they are now. |
| `claimed` | P0001 | 400 | Another device holds the lease; `details` `{"claim_device", "claim_until"}`. |
| `already_applied` | P0001 | 400 | A claim of an applied action. |
| `invalid_state` | P0001 | 400 | The state doesn't allow it; `details` `{"state"}`. |
| `consent_required` | P0001 | 400 | `inbox_resume_consent_held` before the user has consented under the current policy (section 11.8). |

### 11.7 The payload check in SQL

`inbox_action_payload_error(kind, payload)` (service role only) is the SQL twin of `validateActionPayload`, with the same messages (S2-03's `20261218110100_inbox_reconcile` replaces it with the same body plus the three reconciling kinds, and S2-09's `20261218110300_inbox_domains` again with the three remaining domains' kinds). A trigger runs it whenever an action becomes `approved`, `applying` or `applied`, or its payload or kind changes after that. So neither an auto-approved insert nor a confirmation can approve a payload that fails, and the user corrects such a proposal instead. A kind outside Actions v1 (the typed-draft kinds `place.save` and `reminder.suggest`, which the core's kind CHECK still lists) can be proposed but never approved. The tests check that both give the same answer on every shared vector and on the edge cases, date-only plans included.

Where they differ, SQL is stricter, never looser, so a device never refuses a payload the server approved:

- **URLs:** SQL refuses userinfo, IPv6 literals, Unicode hosts (send punycode, as `new URL().href` writes it), a backslash or missing `//` after the scheme, unencoded spaces and tabs, a percent sign in the host, and a host that ends in a number but isn't a plain dotted quad.
- **Numbers:** SQL compares them exactly, so it refuses a value that `JSON.parse` would round into range (for example `1.0000000000000001` as `total_minor`).

### 11.8 Imports that end without an action (S1-15)

Every import has a way out: one with an open action is confirmed, dismissed or undone through it (`inbox_decide`, `inbox_undo`); one without is dismissed as an import. Two more RPCs, called like the others (`POST /rest/v1/rpc/<name>`, the user's JWT; only `authenticated`):

- **`inbox_dismiss_import(p_import uuid)`** answers `{import, unresolved}`. For one of the caller's imports in `needs_review` with nothing proposed, `consent_held`, `quota_held`, `failed` or `duplicate` (no action to dismiss): it becomes `dismissed` with `resolved_at`, so it leaves the badge and its retention counts from then. Dismissing it again answers the same. Another status, a job still running or a live action (`proposed`, `approved`, `applying`, `applied`: dismiss or undo the action instead) is `invalid_state` with `details` `{"state"}`; anyone else's import is `not_found`. `needs_review` is accepted from `20270102100000_inbox_dismiss_needs_review` on; a database without it answers `invalid_state`. From `20270103100000_inbox_dismiss_unseen` on (not applied), an import in `needs_review` whose only open actions are still-proposed `item.save` or `item.set_details` is dismissed too, and those proposals with it: `inbox_state` hides those kinds, so a released app shows such a capture with nothing to decide. An approved, applying or applied action, or a proposal of any other kind, is refused as before.
- **`inbox_resume_consent_held()`** answers `{resumed, unresolved}`. Once the user has consented, it sends every one of their `consent_held` imports back to the queue (`queued`, in the lane it was captured in). The app calls it only when the user chooses to organise the held items: consenting alone reads nothing shared before. Calling it again resumes nothing. Without consent it is `consent_required`. Each resumed item is processed like a new one: deterministic items still cost no task, and one past the month's tasks is held as `quota_held`.
- **Deadlines.** A held import (`quota_held`, `consent_held`) shows a `retain_until` (45 days, `quota_hold_days`); a `failed` or `duplicate` one shows when its retention ends (`retention_days` from then). Section 16.4's pass applies them.

## 12. The functions (S1-07)

`inbox-ingest` (`verify_jwt = false`; both credentials checked in code) and `inbox-api` (`verify_jwt = true`, plus `getUser`). Code: `supabase/functions/inbox-ingest/`, `supabase/functions/inbox-api/`, `supabase/functions/_shared/inbox/{submit,storage,trusted,kick}.ts`. Tests: `supabase/tests/inbox-ingest.test.mjs`, `supabase/tests/inbox-api.test.mjs`.

**inbox-ingest** answers sections 2 to 7 exactly, with these details:

- **Credential.** `X-ClearList-Capture` wins when present (the extension also sends the public `apikey` as a bearer token), else `Authorization: Bearer`. A capture key that is unknown, malformed, expired, revoked or for a deleting account, and a JWT Auth refuses, are all `401 unauthenticated`. A failed lookup is `503 unavailable`, never a false 401. Credentials are checked before any body byte is read.
- **Body.** The `envelope` part must come first; then each `file-<n>` part named by the envelope, once. A part over its item's declared `byte_size` is `413 too_large` the moment it passes it; the leading 8 KiB must match the declared type family (`415`) before the rest is read. The exact size and SHA-256 are checked at the end (`400 invalid_envelope` on a mismatch) and the server's own hash is what is stored. `Content-Length` is checked first against 30,000,000 plus 80 KiB of framing; the streamed total is checked against the same.
- **Storage.** Each original goes to `inbox-private` at the path `inbox_submit_core` returned, with its sniffed content type, after the call. A replay lists the object again, and only the ones not already stored are uploaded.
- **What a picture says beside the picture** (where it was taken, the device, captions, thumbnails, a clip after the end) is overwritten in place before it is stored, on every channel (`_shared/inbox/image-metadata.ts`). The picture's data, its size, colour profile and orientation stay. `sha256` is of the file as it was sent, so a replay still matches; it is not the hash of the stored object. A PDF is stored as it was sent, with whatever its own pictures hold.
- **Storage failure after the submit** answers `503 unavailable` with `Retry-After`. The imports, their reservations and their jobs already exist, so the client retries with the same ids: that is a replay (it uploads only what is missing, charges nothing, and answers 200). With no retry, the worker treats a missing object as "not ready" (defer), and the sweep releases the reservation, so nothing is charged. No kick is sent until every original is stored.
- **Logs** hold one line per request: status, code and counts. Never text, names, URLs, ids, headers or keys.

**inbox-api** takes a user JWT only (a capture key is `401`) and a JSON body of at most 1 KiB:

| Request | Answer |
| --- | --- |
| `{"op":"original","import_id":uuid}` | `200 {"v":1,"url","expires_in":60,"mime","byte_size"}`: a signed URL for the import's retained original. `404 not_found` for no original, a purged or deleted one, and any other account's import: the database answers only the caller's own (`inbox_import_original(p_owner, p_import)`, S1-15), so Storage is never asked for anyone else's. |
| `{"op":"kick"}` | `202 {"v":1,"kicked":true}`. Once every 10 seconds per user, whichever isolate answers (the database keeps the throttle, `inbox_kick_allowed`, S1-15), else `429 rate_limited` with `Retry-After`. |

Both use the section 7 error body (404 adds the code `not_found`). The signed URL is never logged and is not cached (`Cache-Control: no-store`).

**The trusted entry (section 9).** `submitTrusted(channel, owner, envelope, files, deps)` takes the files as `{ "file-0": Uint8Array }`, verifies each one's bytes the same way, and resolves to the success body with `status` (200 or 202) or the refusal with `status` and `body`. No function imports it.

**The kick hook S1-08 fills in:** `kickInstantWorker()` in `_shared/inbox/kick.ts` (no arguments, never throws). Ingest and `inbox-api` call it through `EdgeRuntime.waitUntil` when `inbox_submit_core` answers `kick: true` (a NEW import joined the instant lane; never for a replay, S1-15), when a replay stored an original an instant-lane import was waiting for (its `uploads` entry has `kick: true`), and on a manual kick.

**Originals** are stored with `Cache-Control: max-age=0` (storage-js `cacheControl: "0"`, S1-15), so the response to a signed URL isn't kept in an HTTP cache past the URL's minute.


## 13. The worker (S1-08)

`inbox-worker` (`verify_jwt = false`; a shared secret checked in code). Code: `supabase/functions/inbox-worker/{index,handler,pipeline,batch,store}.ts`, `supabase/functions/_shared/inbox/kick.ts`, `supabase/functions/_shared/inbox/lane.ts`, and the database calls in `supabase/migrations/20261218100300_inbox_worker.sql` (lanes by task: `20261221100000_inbox_smart_lanes.sql`). Tests: `supabase/tests/inbox-worker.test.mjs`, `inbox-pipeline.test.mjs`, `inbox-batch.test.mjs`, `inbox-smart-lanes.test.mjs`. No device or app calls it, so the wire contract above is unchanged.

**Entry.** `POST /functions/v1/inbox-worker` with `Authorization: Bearer <INBOX_WORKER_SECRET>` and `{"mode": "instant" | "batch-submit" | "batch-poll"}`. It answers `202 {"v":1,"started":true,"mode"}` at once and runs the pass in the background (a pass takes up to 150 s; pg_net waits 5). Errors: 405, 401 (wrong secret), 400 (bad body), 503 `unconfigured` (no secret set).

**Passes are bounded (S1-15)**, so even a leaked secret can't start unlimited passes. An isolate already running its share of a mode (2 instant, 1 batch-submit, 1 batch-poll), or past 60 accepted starts in a minute, answers `202 {"v":1,"started":false,"mode","reason":"busy"}` without touching the database. Otherwise the pass takes a lease (`inbox_worker_pass_begin`): at most 2 instant passes and 1 of each batch mode at once across every isolate, and a minimum gap between starts of a mode (1 s instant, 1 h batch-submit, 60 s batch-poll; `clearlist_inbox_guards`). A refused start answers `202` with `started: false` and `reason` `busy` or `rate`, and runs nothing. The lease ends with the pass (`inbox_worker_pass_end`) or after 170 s. The sweep is single-flight. Who starts it, and a lost start only delays work (the sweep and the next start run every job):

- pg_cron through pg_net, from `clearlist_inbox_schedule()` (S1-02): `instant` every minute, `batch-submit` at 01:00 UTC, `batch-poll` every 15 minutes. It does nothing until the owner enables pg_net and puts `inbox_worker_url` and `inbox_worker_secret` in Vault.
- `inbox-ingest` and `inbox-api`, through `kickInstantWorker()`: a POST of `{"mode":"instant"}` to `<SUPABASE_URL>/functions/v1/inbox-worker`, when an import joins the instant lane and on `{"op":"kick"}` (the app's foreground kick). It needs `SUPABASE_URL` and `INBOX_WORKER_SECRET` on the calling function; without them it does nothing. It names no owner and no import.

**An instant pass** runs `inbox_sweep()`, then claims 5 jobs at a time (`inbox_claim_jobs('instant', 5, 180)`) and runs them side by side until the lane is empty or 110 s have passed. No model call starts after 145 s. Then, within the window, it drains the retention purge queue (`drainStoragePurge`, section 16.4). A pass never throws: if the database can't be reached it ends and the jobs stay queued.

**Tasks are reserved lazily (S1-15).** A capture reserves nothing. The worker runs the deterministic route (and reconciliation before the paid step) first, and its Meter calls `inbox_reserve_for_job(job, token, prefer)` just before the first request to the model (a count or a call), under the lease and the per-user lock, with the same monthly tasks, money cap and lane fallback as before. A task reserved in the other lane (the lane the import prefers, below, or a full lane's fallback) moves the job there (`pending`, no attempt used, the task on it, `last_error` `lane_moved`); one moved to the overnight lane is claimed by that night's `batch-submit` like any other. A refusal ends the job with the import `quota_held` (`quota_exhausted` or `spend_cap`) in the lane it asked for, and the sweep resumes it when a task frees up. A capture key's imports start at most 20 tasks a UTC day; the rest wait for the next day. So a JSON-LD recipe, a plain link or a deterministic booking never uses a task, and `clearlist_ai_call_begin` still refuses any call without a reserved one.

**Lanes by task (SL-1, `20261221100000`).** A Pro month is 10 instant tasks (read within a minute or so, standard prices) and 30 overnight ones (the 01:00 UTC batch, half price); the worst-case CHECK on `clearlist_plan_tiers` keeps that split under the spend cap. Which lane an import's task uses depends on what it is, not on whether it came first that month. Every new import still starts on the instant lane (unless the person chose overnight), so the free deterministic route runs within a minute for everything. When a model request is due, the instant pass asks for the lane the import prefers (`lane.ts` `preferredLane`), from the free signals only, first rule that applies:

| The import | Prefers | Read by |
| --- | --- | --- |
| A cancellation or an amendment notice (cancelled, will not take place, amended, rescheduled, schedule change, new departure time, a booking or time changed) | instant | `changeCues` (`schemas.ts`), the cues reconciliation reads notices by |
| The rules guess a booking (flight, hotel, train, event words) | instant | `ruleGuess` (`classify.ts`) |
| The rules guess a receipt, a recipe or an invoice | overnight | `ruleGuess` |
| A text item with no guess (a quick note, a shopping list) | instant | the item's kind |
| Anything else with no guess: a link the model must read, a file or a scan | overnight | the item's kind |

A refund alone is no reason to hurry: it falls through to its guess. Lines that read as instructions to a model are ignored by both readers. The overnight pass asks for nothing (`p_prefer` omitted): a job already in tonight's run stays there. The database decides, in `inbox_reserve_for_job`:
- `p_prefer` is `instant`, `overnight` or null; anything else is `22023` `invalid_request`. Null (the two-argument call) means the job's lane.
- With the account's flag `lanes:task` on (section 16.1), the task is reserved preferring `overnight` whenever `inbox_settings.default_lane` is `overnight` (the person's own cost-saving choice, read at the moment of reservation), else `p_prefer`, else the job's lane. `clearlist_ai_reserve` then falls back to the other lane when that one is full, as before; overnight users fall back to instant once their 30 are used.
- With the flag off, the job's lane, exactly as before SL-1 (the worker's preference is checked and ignored).
- The `task.reserved` event carries `prefer` (the lane asked for) beside `lane` and `fallback` (now measured against `prefer`).
- A held import keeps the lane it asked for (`inbox_imports.lane`); with the flag on, `clearlist_inbox_resume_holds` reserves it in that lane (overnight first if the setting is overnight), so a month's reset doesn't hand the instant tasks to the oldest held receipts.

The apps' setting is unchanged on the wire: `default_lane` `instant` now means "by task" while the flag is on, and `overnight` still means overnight first.

**A job's stages**, each idempotent: `load`, `consent`, `object`, `route`, `validate`, `match`, `policy`, `write`, `audit`, `complete`.

| Stage | What it does |
| --- | --- |
| `load` | `inbox_worker_load`: the import, its attachment, consent, settings, flags, the ops row, the task's ledger state, an extraction this same job already wrote, the owner's earlier imports with their latest drafts, the shared trips the owner belongs to, and `known_names` (the owner's display name and e-mail and their co-members' display names, at most 20; 20261218160000), which only the placeholder detector reads (G-D1: never sent, logged or stored). The same content as an earlier live import is a `duplicate` here (no model, no charge). |
| `consent`, `object` | No consent means no model call (a deterministic parse still runs) and the import is `consent_held`. A file's bytes are fetched only when it has no sidecar text; a missing object is looked for again for up to 6 seconds while the import is under a minute old (intake stores the file just after it saves the import), then `inbox_defer_job` (no attempt used; 10 s in the first ten minutes, then 120 s), and after a day `upload_missing` (dead-lettered, released). A shared URL's page comes through the SSRF-safe fetcher, after `normalizeLink` (https on 443, no userinfo, no one-word or internal host; an http link is upgraded); a link it refuses is not fetched (S1-15). |
| `route` | Reconciliation before the paid step (section 15), then `routeImport` (instant) or `routeOvernight`. Every model call goes through the ledger: the task is reserved first (above), then `clearlist_ai_call_begin` (the database checks the ai flag, consent, the breaker, the task ceiling and the global caps), then `clearlist_ai_call_end`. A refusal defers the job (AI paused), holds it (no consent, no task left) or sends it to review with no charge (over the ceiling). A request to extract a domain the operator paused (`pause:<domain>`, section 16.1) is never sent: the import goes to review (`last_error` `domain_paused`), uncharged. A rerun reuses the extraction the job already stored, so it makes no second call. |
| `validate`, `match`, `policy` | The adapter proposes the action; reconciliation after the paid step (section 15) may replace it with an update, a cancellation or a refund of what the person already has, or find a repeat; `matchDraft` runs against the owner's earlier imports and shared trips; `decide` applies PLAN §8 (a paused domain is review, `domain_paused`). **When reconciliation can't answer or abstains, a booking whose reference matches an earlier import of the same user is `needs_review` with reason `possible_amendment`, never auto-filed (the S1-08 guard, kept as the fallback).** Auto-filing also needs the user's opt-in, the `auto_file` flag and the benchmark threshold (D6, off until S2-15 is approved). |
| `write` | `inbox_worker_write`, under the lease, in one transaction: the extraction (version 1; a rerun rewrites the same version), then the actions in their slots, with server-allocated ids a rerun keeps. An approval whose payload fails the SQL check is stored as a proposal. The reasons are kept in `inbox_actions.match` as codes. |
| `audit`, `complete` | One `worker.processed` event (ids, codes and counts, no content), then `inbox_complete_job`: the import's status (`needs_review`, `ready`, `duplicate`, `consent_held`), the task (if one was reserved) settled only when the route made a model extraction that produced a draft and a call was made, else released as `not_charged`, and the job done. An import with live actions then follows them (section 11.2's rule), so a device's decision made between the write and the completion is kept (S1-15). |

**Failures.** A model 429, 5xx or timeout uses an attempt (`inbox_fail_job`, backoff 60 s, 120 s, 240 s, 480 s, plus the provider's `Retry-After`) and dead-letters after 5, releasing the task; a 401 or 400 dead-letters at once. A timeout keeps its maximum held in the ledger (it may have billed), so a retry that no longer fits the ceiling goes to review, uncharged. A late worker holding a stale lease is refused and writes nothing. A write the database turns down as invalid or against a constraint (SQLSTATE class 22 or 23) is not tried again, because the same reading would be turned down again: the import goes to `needs_review` (`last_error` `write_refused`), uncharged, and each reader is paid once. A lost connection is still retried, up to the 5 attempts.

**The overnight lane.** `batch-submit` claims overnight jobs with a 26 h lease, runs each to its extraction call, begins a `batch` ledger call per job and sends one Message Batches request (`custom_id` = job id; no `fallbacks`). What a job needs meanwhile is kept in `inbox_jobs.carry`. `batch-poll` reads each ended batch and finishes every job from its result by `custom_id`, never by position, ending the ledger call with what the result used (half price). An errored or expired result is retried the next night, then the import goes to `needs_review` (`batch_failed`) with no charge. A batch the provider no longer knows, or a submit that died before the provider answered, requeues its jobs. With the simulated client (the default until budget B4) a batch lives only in the process, so `batch-submit` polls in the same pass.

**Personal values (decision G-D1, `docs/gdpr/PII_LAYER.md`).** Every request the router builds (classification, extraction, guided one-pass, change, the batch body and its `count_tokens`) carries the item's text with personal values as typed placeholders (`⟦NAME_1⟧`, `⟦REF_2⟧`), cards masked; the `Title:` and `Link:` lines too, a link keeping its scheme, host and path. The map lives in the invocation; `interpret`, `routeChange` and `resumeOvernight` restore the reply before validating it, so evidence is still checked against the original text. The overnight state (`carry.state`) holds no map, only `pii`, a digest of the placeholdered text: the resume rebuilds the map from the stored item and sends the import to review (`validation_failed`, uncharged) if the digest differs. The sensitive gate reads bank and health from the placeholdered text, identity and legal from the original (`classify.ts` `sensitiveGate`). `PROMPT_VERSION` is `inbox-prompts-v4`.

**Secrets.** `INBOX_WORKER_SECRET` (required). `INBOX_MODEL_MODE=live` plus `ANTHROPIC_API_KEY` switch on real model calls; without both, the client is simulated and answers every request with an empty reply, so every import goes to review and nothing is charged.

**Logs** hold one line per request and per pass (status, mode, counts) and one per job (lane, status, route reason). Never text, names, URLs, ids, headers or model replies.

## 14. Learned rules (S2-01)

Written by S2-01: `supabase/migrations/20261218110000_inbox_rules.sql` and its engine `supabase/functions/_shared/inbox/rules.ts`, tested by `supabase/tests/inbox-rules.test.mjs`. Called like the section 11 RPCs (`POST /rest/v1/rpc/<name>`, the user's JWT, named arguments); only `authenticated` may call them. S2-02 wires the rules into the policy step and builds the Learned Rules screen.

### 14.1 What the server learns from

- **Evidence is only the user's own decision.** `inbox_decide` (`confirm`, `correct`, `dismiss`) and `inbox_undo` record it, in the same transaction, when the action's owner makes them. Nothing the worker, the policy (an auto-filed action) or a device's claim and acknowledgement does is evidence. `needs_review` withdraws the action's evidence, and a later decision on the same action replaces it, so one decision counts once.
- **Scope.** A decision teaches about what can match it again. That is a receipt's merchant (`signal: "merchant"`, key: NFKC, lower case, letters and digits only). It is also the host of the item's URL (`signal: "host"`, key: the ASCII host in lower case, without `www.`). The URL is a link's `url`, a recipe's `source_url` (else the import's URL), or otherwise the import's own URL or the page it was shared from. An item with neither teaches nothing.
- **Target.** Confirming or correcting a proposal files it: `outcome: "file"`, with the learnable fields of the payload as approved. Only a link's `list_hint` is learnable. Dismissing it is `"dismiss"`. Undoing a filed one only ever counts against a rule.
- **Unconfirmed inferences are never preferences.** A confirmation or correction supports its target, because the user approved the values. A dismissal supports only when the item was read without a model. A dismissal of a model's reading, and every undo, only count against.
- **Window.** Evidence counts for 180 days; the daily sweep deletes it after that.

### 14.2 Rules and their states

One rule per scope. `origin` is `learned` (from evidence) or `explicit` (the user stated it with `inbox_rule_edit` or `inbox_rule_from_action`).

- **Learned rules.** A scope with no rule gets one once its latest 3 choices are consistent: they all support the same target. It is then `suggested`. It acts by itself (`active`) only with `min_evidence` supporting choices (5 by default) **and** automation on. Automation means the user's `auto_file` setting and the operator's `auto_file` flag are both on; without it, the rule stays `suggested`.
- **Conflict.** Any counted choice with another target pauses a rule (`conflict`). A learned rule re-learns from a new run of 3 consistent choices: that target, counted from the run. An explicit rule never changes by itself; the user edits or resets it.
- **Expiry.** A learned rule is `expired` once fewer than 3 supporting choices are left in the window, which is 180 days after its third most recent one. An explicit rule expires 180 days after it was stated or last chosen again.
- **States**, in order: `disabled` (turned off: not used, not suggested, and its scope isn't learned again while it is kept); `expired`; `conflict`; `active` (an explicit rule, or a learned one as above); `suggested`.
- **Precedence**, which the policy step applies (`decideRules` in `rules.ts`): an active explicit rule, then an active learned rule, then the policy's own inference. Within a level the more specific signal (`merchant`) wins. Rules at one level that disagree are not applied: the item goes to review. A rule that isn't active is shown as a suggestion only. Only a filing rule ever files without review, and only while automation is on. A dismissal is never done for the user.
- **Retention.** The sweep deletes learned rules nothing supports any more. It deletes rules turned off a year ago, and explicit rules a year after they expired. Rules and evidence go with the account.

### 14.3 The RPCs

| RPC | Answers |
| --- | --- |
| `inbox_rules()` | `{automation, thresholds: {suggest: 3, activate: 5, window_days: 180}, rules: [rule]}`, newest first |
| `inbox_rule_edit(p_rule uuid, p_version int, p_changes jsonb = {})` | `{rule}`. `p_changes` holds any of `outcome` (`"file"` or `"dismiss"`) and `fields` (`{"list_hint"}` for a link; `{}` clears; a dismissal has none). `{}` keeps the target: use it to accept a suggestion or confirm a paused or expired rule. The rule becomes `explicit`, counts from now (earlier choices against it no longer pause it) and expires 180 days on. A turned-off rule stays off. |
| `inbox_rule_disable(p_rule uuid, p_version int, p_disabled bool = true)` | `{rule}`. Off, or back on with `false`; asking for the state it is in changes nothing. |
| `inbox_rule_reset(p_rule uuid, p_version int)` | `{rule_id, evidence}`: the rule and all evidence in its scope are deleted, so learning there starts over. A repeat is `not_found`: treat it as done. |
| `inbox_rules_reset()` | `{rules, evidence}`: every rule and piece of evidence of the caller is deleted. |
| `inbox_rule_from_action(p_action uuid, p_outcome text, p_fields jsonb = {})` | `{rule}`: an explicit rule for the action's most specific scope ("always do this"), created, or replacing that scope's rule and turning it back on. The server derives the scope; `no_scope` when there is none. |

**A rule** is `{id, origin, domain, signal, value_key, label, outcome, fields, min_evidence, support, against, conflict_since, last_evidence_at, expires_at, disabled_at, last_used_at, created_at, updated_at, version, state, needed, explanation}`.

- `domain` is `booking`, `receipt`, `recipe` or `link`; `label` is how to name the scope ("Tesco", "youtube.com").
- `support` and `against` are the counted choices for and against it; `needed` is how many more supporting choices a learned rule needs before it may act.
- `explanation` is one or two sentences in the app's words, the same as `explainRule` in `rules.ts`, for example: "Learned from 3 matching choices for links from youtube.com: file them in “Watch later”. Only a suggestion until you make this choice twice more. It expires on 18 June 2027 unless you make this choice again."

**Refusals** follow section 11.6: `account_unavailable` (42501); `invalid_request` (22023: a malformed argument, or fields the rule's domain can't learn); `not_found` (P0002: no rule or action of the caller's; another account's gets the same); `stale_version` (P0001, `details` `{"version", "state"}`); `no_scope` (P0001).

**Service functions** (the worker, S2-02): `inbox_rules_for(p_owner)` answers `{automation, rules: [rule]}` for `decideRules`; `inbox_rule_used(p_owner, p_rule)` stamps `last_used_at`; `inbox_record_rule_evidence(p_action, p_kind)` is what the trigger calls; `inbox_rules_sweep()` is the daily retention.

### 14.4 Rules in the policy step (S2-02)

The worker reads the owner's rules (`inbox_rules_for`) and runs `decideRules` before the policy's own gates. A rule only sets fields, holds an item back or asks a question; it never lifts a hard gate (sensitive content, low evidence, conflicts, shared targets, payments, invoices, splits, links, external actions, possible amendments, the opt-in, the operator flag and the domain threshold). Precedence: an active explicit rule, then an active learned rule, then the policy's own inference.

- **`match.rule`** on an action (`inbox_state` returns `match` untouched): `{source: "explicit"|"learned"|"inference", rule_id, origin, label, applied, automated, explanation}`. It is present only when a rule decided, is only suggested, or conflicts. `applied` is true when the rule's target decided the item (its fields are in the payload); `automated` is true when the rule let the item be filed without review. The device shows "Filed by your rule: " and the explanation for an automated, non-proposed action, and the explanation alone otherwise.
- **`match.policy_reasons`** gains `rule_dismiss` (a rule says to dismiss: nothing is dismissed for the user, the item waits), `rule_conflict` and `rule_not_automated`.
- **A conflict is one question:** `question` is `{kind: "which_rule", prompt, options: [{id, label, origin}], allow_new: false}`, and the action stays in review. A client that doesn't know the kind shows the action as a plain proposal.
- **`inbox_rule_used`** is called once per automated filing by a rule, after the approved action is stored.

## 15. Reconciliation (S2-03)

Code: `supabase/functions/_shared/inbox/reconcile.ts` (`reconcile`, `recordFor`, `applyGuarded`, `compensateGuarded`), `routeChange` in `router.ts`, the change schema in `schemas.ts` and `prompts.ts`. SQL: `supabase/migrations/20261218110100_inbox_reconcile.sql`. Tests: `supabase/tests/inbox-reconcile.test.mjs`, on the journeys in `supabase/bench/fixtures/reconcile.json`.

`reconcile(input, deps)` decides whether an import is **new**, a **duplicate** of something the person already has, an **update** of it, a **cancellation**, a **refund**, or **uncertain**. The key is an exact printed reference (a booking reference or an order number). The provider, a flight or train number, the place and the day corroborate it. The model's own confidence never enters. A conflict (another kind of booking under the same reference, another provider, a flight number that is none of the booking's legs) abstains: the item goes to review with nothing changed. Doubt (a reference read from an image, nothing corroborating, a day that is none of the booking's) still proposes the change, flagged `uncertain`, for review only, and does not move the entity's version.

**What ties a notice to its booking (ClearList V2, `bookingsOf` in `reconcile.ts`; `codes.ts`, `names.ts`).** From the strongest key to the weakest:

- **A reference.** One the page labels as such, or the one the general reading says the booking goes by (`change.reference`, checked against the page, with the words copied along with it left out). It needs five characters and a digit.
- **A number the reading wrote down** under any other label. It counts when something was changed or cancelled, or when the page prints the booking's whole name or place.
- **A run both pages print.** Any distinctive run on the notice's page (five characters or more with a digit, in any case, put together across a hyphen, a space or the end of a line; `tokensOf`) that the booking's first page printed too. Nothing decides from one page whether it is a code. It counts only for a notice whose reading says something was changed or cancelled, and only with one thing more in common: the booking's name, its start, its old day, or its kind. A short code (3 or 4 characters) or one of only letters counts the same way, when either page calls it the reference.
- **No code in common.** The name and the day the booking had, for the same sort of notice, when no other booking has both and the name says more than what kind of thing it is.

Before two codes are compared, capitals and marks are dropped and the letters a camera takes for digits are read as those digits (O and Q as 0, I and L as 1, S as 5). Half a code that a reading wrote down is taken as the longer run on its own page that it begins or ends. When the reading leaves out the day the booking had, the page is searched for that day. A name counts when the booking's first page gave it as more than its kind, whatever the notice's reading calls it.

**A tie that was found stays.** Another kind of thing in the second reading (a stay, then an event), an empty booking draft, or a new day whose role the reading couldn't tell (`unknown`, `delivery`) doesn't undo it: the new start is suggested. An end that would come before the new start gets the one the notice prints, and is taken off when it prints none. With no new day to be told, the notice is kept for review with the booking it is about.

**General items** (`same.ts`): the same rules over the details an item keeps. An item keeps only what its reading wrote down, not the runs its page printed, so a code nobody wrote down can't be matched. A detail of two words or more that both have counts beside a code in common, but not who it is from. The same kind of thing at the same minute with such a detail in common is the same page once more. A name alone joins nothing when the page goes by a code the item doesn't hold (nobody can tell whose it is), when the name is the sender's, or when something was changed or cancelled and the day it had is another or isn't said. Nor when both have a code among their details and not the same one. Of several items that print one code, the one whose day the notice gives.

What parts them: the notice names another thing and gives another old day, whatever code the two print (a sender's name in common joins nothing then); it goes by **another code** (one it calls its reference, that the booking's page didn't print; without a code in common, any unexplained run or word like a code on its page is enough); or it prints an old day and the booking had **another day**, unless the code in common is what the notice itself goes by. A strong reference is refused too when neither name, start nor day agrees and the notice prints an old day that isn't the booking's. Never compared, on either page: a card, an IBAN, an e-mail address, a date of birth, a secret, a phone number written as one or labelled as one, a price, a date or a unit, a number the page calls the person's own or the firm's, and a voucher. So a voucher is not "another code" either.

A code that several bookings print (a venue's) ties a notice only to the one whose name, day or start it prints too. When a notice of a change prints a reference in use and none of them can be told, it is `several_entities`, for review: tied to none, and not kept as a new booking. A tie by anything weaker than a reference or a written number is always for review; a cancellation always is. The same page once more is a `duplicate` by a code only with the same name (or kind) and the same start to the minute.

**What a new booking keeps for this**, as keyed hashes per owner (`ref`, over a prefix that sets each sort apart from references), 40 at most: up to 12 for its text, references and written numbers; up to 14 distinctive runs its page prints (`shape:`), whatever they are, but for those never compared (above); up to 2 details that are one word in capitals (`detail:`); up to 10 names its first page gave it (`name:`, or `kind:` for one that only says what kind of thing it is: the readings' titles and kind, short details, short lines with no number); its day (`day:MM-DD`) and its start (`start:MM-DDTHH:MM`). The database gives a key to one entity only, so one that is taken is kept under its second or third key (`#2:`, `#3:`), and not at all after that. When another capture took one while this one was read, the worker chooses again before it records (`ReconcileDecision.keep`). A detail that is one word in capitals is kept apart (`detail:`), for a notice that calls it the reference. Bookings saved before this have none of these keys. A day with no time in the 31 days before the capture is the day the message was sent, not a new start, when the page names the booking.

**In plain words, for the owner.**

- *What is kept.* With each booking a capture first shows: scrambled fingerprints (keyed hashes, one way, different for every person) of its reference numbers, of up to 14 other distinctive numbers or codes on its page (anything of five characters or more with a digit in it, even when the page doesn't say what it is), of up to 10 names its page gave it (its title, what kind of thing it is, short lines), and of its day and start time. Left out: card and bank account numbers, e-mail addresses, dates of birth, phone numbers that are written or labelled as such, numbers the page calls the person's own (customer, member, policy) and vouchers. A phone number or a personal number that nothing on the page marks as one can be among them. At most 40 for one capture. A notice about it that is tied to it adds the fingerprints of its own text and codes, never of its names. The words themselves are not kept here. A short line can be a person's name or a place, so a fingerprint can be of one. New in V2: the fingerprints of names, days, starts and of numbers nobody explains; before it there were only those of references and of the text as a whole. (The booking's own title, place and times are kept readable in its history, `inbox_entity_versions.snapshot`, as they already were.)
- *What for.* Only to see that a later capture of the same person's is about the same booking. They are never shown, sent to a client or compared between people.
- *How long.* As long as the booking's record in the inbox (`inbox_entities`), which has no end date of its own. The person's retention setting (`retention_days`) removes the pictures and the text, not these. Dismissing or undoing a suggestion doesn't remove them either.
- *What removes them.* "Delete my data" for the inbox, and deleting the account: both delete the captures, and the fingerprints go with the capture that brought them. The export lists that they exist (sort, capture, date) and leaves out the fingerprints.

**Where the worker calls it** (S1-15 wired it into `inbox-worker/pipeline.ts`; with no consent nothing is reconciled, and the import is `consent_held` as any other). `deps` is `{lookup: refs => rpc("inbox_reconcile_lookup", {p_owner, p_import, p_refs: refs}), newUuid}`; a refund line's id a rerun already allocated is kept. When the lookup fails, the worker goes on without reconciliation and the S1-08 amendment guard holds a booking that shares an earlier import's reference for review.

1. **Before the paid step**, after claiming the job and loading the item, before `routeImport` or `routeOvernight`: `pre = await reconcile({owner, importId, input, gates}, deps)`. `pre.next` says what to do next:
   - `settle`: no model call. A repeat delivery (the same text again) is caught here, and so is a cancellation or a refund of something known that the rules can read. Store `pre.action`, if any, as `proposed`. Call `inbox_reconcile_record(p_owner, p_import, recordFor(pre, {action}))` when `pre.record` is set. Then `inbox_complete_job` with `pre.status` and `charge: false`.
   - `read_change`: a notice of something known that the rules couldn't read. `change = await routeChange(input, routerDeps, lane)` (one small call with the typed change schema), then `post = await reconcile({..., extractionVersion, change: change.change}, deps)`.
   - `extract`: run the router as now, then `post = await reconcile({..., extractionVersion, route, proposed}, deps)`, where `proposed` is `proposeFor(route.domain, draft, input)`.
2. **After the paid step**, by `post.outcome`:
   - `new`: the normal policy (`decide`) and `allocateIds`. Store the action, then record with `recordFor(post, {action: id, payload})`, so the entity learns the server ids the device will use.
   - `duplicate`: store no action. Record, then complete as `duplicate` with `charge: false`.
   - `update`, `cancellation`, `refund`: store `post.action` under `post.policy` (`auto` → `approved`, else `proposed`), record, and complete with `post.status`. Charge as the router or `routeChange` says.
   - `uncertain`: store `post.action`, or the adapter's proposal when `post.keepProposed`, always as `proposed`. Record when `post.record` is set, and complete as `needs_review`.
   - Put `{outcome, entity, reasons, changed}` in the action's `match`, so the review sheet can say why.
   - `inbox_reconcile_record` answers `stale_entity` when another import moved the entity first. Fail the attempt as retryable: the rerun reconciles again from the new version. The worker records a version move (`amends`, `cancels`, `refunds`) before it writes the action, with no action id, and again after it to fill the id in, so a stale entity leaves nothing written; an `origin` is recorded after its action (it needs the payload's ids).
   - `match.reconcile` is `{outcome, entity, reasons, changed}`. An update (or an uncertain link to an entity) also sets `possible_amendment` and `show_both`, and `policy_reasons` holds `possible_amendment` and the normal policy's reasons. An update is `auto` only when reconciliation says it is safe **and** the normal policy would file the item by itself. A repeat keeps no extraction, so it is never a candidate a later import is matched against.

**ICS cancellations (S2-20).** A calendar that only cancels (`METHOD:CANCEL`, or every event `STATUS:CANCELLED`; `ics.ts` `readIcs` answers `kind: "notice"` with `uids`) is read by the preflight with no model: its UIDs, beside any printed reference, are the keys. A calendar that files plans records its events' UIDs as verified references of the entity (hashed like any reference), so the notice finds it. A known booking becomes a `trip.cancel_plans` proposal under the same rules as any cancellation (always review, never auto, `review_only`; a doubt only links). A booking of several events needs a person to say which (`which_legs`: no action), because an entity does not record which UID made which plan. A UID nothing knows is `cancellation_unlinked` with `no_entity`: `needs_review`, no action, no charge. A repeat is a `duplicate`, and a booking already cancelled is `already_cancelled`.

**Charging.** A repeat of the same text is settled before any paid call. A repeat found after the extraction completes as `duplicate`, so its task is released (its calls' cost still counts against the month's money). A rerun of the same import gets its first decision back (`existing: true`), and the ledger's unit is the import. So the same successful processing is never charged twice. A rule-read cancellation or refund costs nothing. One exception to "a repeat is dropped": when the person dismissed (or undid) what the text first proposed, sharing it again shows the proposal again, flagged `origin_dismissed`, still with `charge: false`.

**What the server keeps** (service role only; RLS on with the restrictive active-account policy; no client grant):

| Table | Holds |
| --- | --- |
| `inbox_entities` | One booking or receipt: `kind`, `state` (`active`, `cancelled`, `refunded`), `version`, `origin_import`, `origin_action` (the action whose apply made the records). |
| `inbox_entity_versions` | The history and the links. One row per reconciled import: `origin` (version 1), `amends`, `cancels`, `refunds` (the next version, with the entity's facts as of then in `snapshot`, and `changed`), or `duplicates` and `uncertain` (a link with no version). |
| `inbox_entity_refs` | Keyed hashes only: HMAC-SHA256, under the worker's secret `INBOX_REF_KEY`, of a label, the owner, the kind and the normalised value. `ref` is a reference (or a weak code or a name of a booking, under a prefix of its own), `content` the normalised text of a delivery, and `receipt` a receipt's merchant, day, currency and total (corroboration only). No raw reference is stored, and the same reference of two accounts hashes apart. |

Every row belongs to an import of the same owner, so account deletion removes them by cascade.

**SQL** (refusals raise with `HINT` the code: `invalid_request` 22023, `account_unavailable` 42501, `not_found` P0002, `stale_entity` P0001):

- `inbox_reconcile_lookup(p_owner uuid, p_import uuid, p_refs jsonb)`, service role. It takes `[{kind, hash}]` (at most 50) and answers the owner's matching entities, newest first, at most 20: `{id, kind, state, version, latest_version, origin_import, origin_action, origin_state, matches [{kind, hash, import}], snapshot, linked}`. References `p_import` recorded never match. An entity it already moved is answered as it stood before (so a rerun decides the same).
- `inbox_reconcile_record(p_owner uuid, p_import uuid, p_record jsonb)`, service role. `p_record` is `recordFor`'s `{relation, entity, entity_kind, base_version, state, extraction_version, action, duplicate_of, refs, snapshot, changed, reasons}`. It answers `{entity, version, relation, existing}`. It makes or versions the entity, adds the references, sets the import's `duplicate_of` for a repeat, and writes the event `reconcile.<relation>`. A numbered relation must name the version it was decided from (`base_version`), else `stale_entity` with DETAIL `{"version"}`. An `origin` whose reference another import already holds is also `stale_entity`. One link per import: a repeat changes nothing (except filling in an action id left empty).
- `inbox_entity_history(p_import uuid)`, authenticated, the caller's own only. It answers `{entity {id, kind, state, version, origin_import, origin_action, created_at, updated_at}, versions [{import_id, relation, version, action_id, changed, reasons, created_at}]}`, oldest first, and never a reference, hash or snapshot. An import with no link, and anyone else's, is `not_found`.


## 16. Operations, retention, export and notifications (S2-12)

SQL: `supabase/migrations/20261218110200_inbox_ops.sql`. Code: the `export` operation of `inbox-api` and `supabase/functions/_shared/inbox/purge.ts`. Tests: `supabase/tests/inbox-ops.test.mjs` and `inbox-retention.test.mjs`. Refusals follow section 11.6: `account_unavailable` (42501), `invalid_request` (22023), `not_found` (P0002).

### 16.1 Kill switches

| Switch | Off (or on, for pauses) means | Enforced in SQL by | The worker reads it at |
| --- | --- | --- | --- |
| `clearlist_inbox_ops.breaker_open` (`inbox_set_breaker`) | No model call starts; deterministic work goes on | `clearlist_ai_call_begin` (`breaker_open`) | `inbox_worker_load` → `ops.breaker_open`; `pipeline.ts` defers the job (no attempt used) |
| Flag `ai` | The same, per account (`off`, `beta`, `on`) | `clearlist_ai_call_begin` (`ai_disabled`) | `inbox_worker_load` → `flags.ai`; `pipeline.ts` defers |
| Flag `auto_file` | Nothing is filed without a person | The trigger `inbox_actions_auto_file_gate` | `flags.auto_file` → `policy.ts` `decide` (`auto_file_off`) |
| Flag `channel:<channel>` | New items of that channel are refused (403 `channel_disabled`) | `inbox_submit_core` | (ingest only) |
| Flag `pause:<domain>` (new) | Imports of that domain are review-only | The trigger (`domain_paused`) | `flags["pause:<domain>"]` is in `inbox_worker_load`; `decide` sends the domain to review (reason `domain_paused`), and the worker sends no request to extract it (a domain the rules classify, or a guided one-pass read; an unguided read of a file can't know its domain first), so such an import goes to review with no proposal and no charge (S1-15) |
| Flags `notify:digest`, `notify:urgent` (new) | No notification candidates | `inbox_notify_candidates` | (S2-13's sender) |
| Flag `lanes:task` (SL-1, `20261221100000`; seeded `off`) | Off: every task is reserved in its job's lane, as before. On: in the lane its import prefers (section 13, "Lanes by task") | `inbox_reserve_for_job`, `clearlist_inbox_resume_holds` | (not read: the worker always says what it prefers, and the database decides) |

- **The backstop.** `inbox_actions_auto_file_gate` (BEFORE INSERT or UPDATE of `state`, `policy` on `inbox_actions`) catches an automatic approval (`state approved`, `policy auto`) written while a worker holds a lease on the import. When the owner's `auto_file` flag is off, the owner hasn't opted in (`smart_filing` and `auto_file`), or the import's domain is paused, it stores the action as `proposed` and `review`, and adds the code (`auto_file_off`, `not_opted_in`, `domain_paused`) to `match.policy_reasons`. `inbox_worker_write` returns the stored states, and the worker sets the import's status from them, so the status follows. The owner's own decisions and writes outside a lease are never touched.
- **Operator calls** (service role, logged in `clearlist_inbox_ops_log` with the actor, a reason code and counts, never content):
  - `inbox_set_flag(p_key, p_state, p_actor, p_reason)` answers `{key, from, to, changed}`;
  - `inbox_set_breaker(p_open, p_actor, p_reason)` answers `{open, reason, changed_at, changed}`;
  - `inbox_recall_auto_approved(p_actor, p_reason, p_domain = null)` answers `{recalled, more}`. It returns automatic approvals no device has claimed to review, adding `recalled` to `match.policy_reasons` and an `operator` event `action.recalled`. A claimed action (`applying`) is left alone; the person can undo it once applied.

### 16.2 Dead letters

`inbox_requeue_dead(p_jobs uuid[], p_actor, p_reason)` (service role, 1 to 500 jobs) answers `{requeued: [{job_id, import_id, lane}], skipped: [{job_id, reason}]}`. A requeued job is `pending` at once with its attempts reset. The import's task is reserved again (the released row, in place). The import goes back to `queued`, and an `operator` event `job.requeued` `{job_id, attempts, error, lane}` is written. The skip reasons are `not_found`, `not_dead`, `import_not_failed`, `account_unavailable`, `original_purged` (a file whose original is past retention), `already_queued`, `quota_exhausted` and `spend_cap`.

### 16.3 The internal dashboard (service role only; no client can call any of it)

- `inbox_queue_health()`: rows `{lane, state, jobs, ready, retrying, lease_expired, oldest_at, oldest_age_s}`. `oldest` is since queueing for `pending` and `leased`, and since ending for `done` and `dead`.
- `inbox_cost_daily(p_days = 30)` (1 to 400 UTC days): rows `{day, model, lane, mode, calls, pending, tokens_in, tokens_out, cache_read_tokens, cache_write_tokens, cost_micro_usd, cost_pence}`. A running call counts at its maximum. Pence use the ops row's `usd_per_gbp`.
- `inbox_cost_summary(p_days = 30)`: one row a day, `{day, tasks, settled, released, open, instant_settled, overnight_settled, cost_micro_usd, cost_per_success_micro_usd, cost_pence, held_quota, held_spend_cap, held_consent}`. Cost is every call of the day's tasks, failed ones included, so `cost_per_success_micro_usd` is the effective cost per successful import.
- `inbox_ops_alerts()`: `{at, ok, alerts: [{code, severity, value, threshold}], summary}`. The codes:
  - `dead_letter`: jobs dead in the last 24 h. Warning from 1, critical from 10.
  - `queue_stale`: the oldest ready instant job has waited over 10 minutes. Critical over an hour.
  - `overnight_stale`: an overnight job has been ready for over 26 hours.
  - `lease_expired`: a lease is more than 5 minutes past its end, so the sweep isn't running.
  - `batch_stale`: a submitted batch is older than 26 hours.
  - `breaker_open`.
  - `spend_daily` and `spend_monthly`: 80% of the global cap is spent. Critical at 100%.
  - `spend_cap_holds`: imports held because their owner's money ran out.
  - `purge_backlog`: a storage purge has waited over an hour. Critical over a day.

### 16.4 Retention

`inbox_retention_purge()` (service role; pg_cron `clearlist-inbox-retention` at 23 minutes past every hour) answers `{holds_expired, originals, orphans, events, notifications, jobs, batches, ops_log}`. Every step is idempotent.

1. **Holds end.** A `quota_held` import past `retain_until`, and a `consent_held` one untouched for `quota_hold_days` (45), become `failed` with `last_error` `hold_expired`. An event `import.hold_expired` `{hold: "quota"|"consent"}` is written.
2. **Originals.** An import that has ended keeps its stored originals for its owner's `retention_days`: 0, 30 or 90, and 30 without a settings row (D7). Ended means `filed`, `dismissed` or `undone` (counted from `resolved_at`), or `duplicate` or `failed` (counted from the last change). Then the attachment is marked deleted. From that point `inbox_state` shows no original, `inbox-api` signs none, a replayed capture uploads none, and `inbox_requeue_dead` refuses the import. Its sidecar text is dropped, its object queued in `inbox_storage_purge`, and an event `original.deleted` `{attachment_id, retention_days}` written. Imports in flight, in review, `ready` or held keep their originals. A text or URL import has no stored original: its body is the import itself.
3. **Orphans.** An `inbox-private` object that no live attachment names, under an existing account's prefix, is queued.
4. **Prunes.** Events go after 365 days, notification records after 90, finished jobs and batches after 30, dead jobs after 90, and the operator's log after 400.

**Bodies (S1-15, a step after the originals).** An ended import past its owner's `retention_days` (the same clock as its originals) loses its body too: `text_body`, `url`, and the file name, title and links in `source` (`time_zone` and `locale` stay). The row stays, minimal, with its status, hash, ledger and history; `body_purged_at` is set and an event `body.deleted` `{retention_days}` written. The pass answers one more key, `bodies`. From then on `inbox_state` shows the import with `url` and `text_preview` null, and the worker refuses to read it again (`body_purged`), even after `inbox_requeue_dead`. Before S1-15, a text or URL import's body stayed until the account was deleted.

**Derived data at the body purge (GDPR S-01, `20261218150100_gdpr_inbox_minimise`; P1-M3).** In the same transaction as the body (a trigger on `body_purged_at` runs `clearlist_inbox_minimise`), the import's derived rows keep only what a feature still reads once it has ended:

| Row | Kept | Reader |
| --- | --- | --- |
| `inbox_extractions.draft` (latest version) | a booking's `bookings[].kind, title, reference, number, start.{date, place}, end.{date, place}`; a receipt's `merchant, purchased_on, currency, total_minor`; `{}` for any other domain and any older version | matching a later import (`inbox_worker_load` related, `match.ts` `factsOf`) |
| `inbox_extractions.evidence` | each `bookings[i].reference`'s `verified` flag, no quote | `factsOf` (reference verified or not) |
| `inbox_extractions.validation` | `{}` | none after the job |
| `inbox_actions.payload` | whole for `applied` and `undone` (undo parses it, with no time limit) and for a `dismissed` action on a filed or failed import (its card still shows); `{new_ids}` for a `superseded` action and a `dismissed` one on a dismissed, undone or duplicate import | undo and compensation on the devices; the apps' cards |
| `inbox_actions.match` | ids, codes, numbers and flags, and the `rule` note whole | "Filed by your rule", "Always Do This" |
| `inbox_actions.question` | `null` unless `proposed` | the apps, only while proposed |
| `inbox_actions.applied_ids` | ids and fingerprints only | compensation |
| `inbox_entity_versions.snapshot` | the keys of `BookingSnapshot` and `ReceiptSnapshot` | reconciliation (`reconcile.ts`) |
| `inbox_typed_drafts` | deleted | none (never applied) |
| `inbox_jobs.carry` | `null` | none after the job |

**Events carry no content (S-01).** A trigger on `inbox_events` keeps, on every insert and update, only the keys the writers use (`action_id`, `version`, `job_id`, `error`, `lane`, `reasons`, …) with ids, lower-case codes, numbers, booleans or arrays of them; anything else is dropped. A detail that is not an object of at most 4 KiB is left for the table's CHECK to refuse, as before.

**Storage objects are queued for the worker, not deleted from SQL.** The database can't remove an object's bytes. The worker drains the queue through the Storage API with `drainStoragePurge` (`_shared/inbox/purge.ts`):

1. `inbox_purge_claim(p_limit = 100)` (1 to 1,000) answers `[{object_path, reason, attempts}]`. A claim older than 10 minutes is taken again.
2. `storage.from("inbox-private").remove(paths)`.
3. `inbox_purge_done(p_paths text[])` answers the rows deleted.

A failure at any step only delays a removal. Each instant pass of `inbox-worker` drains the queue after its jobs (S1-15), and `clearlist_inbox_kick('instant')` asks for a pass when the queue has an object to remove, even with no job waiting. Account deletion removes the account's whole prefix anyway (`clearlist_deletion_storage`), and the queue rows cascade.

### 16.5 Export (UK GDPR access)

- **`inbox_export(p_cursor text = null, p_limit int = 25)`** (authenticated) answers one page of the caller's own inbox data. Imports come in `(created_at, id)` order, 1 to 100 a page. Pass `cursor` back while `more` is true. The page is `{v: 1, generated_at, owner_id, cursor, more, account, imports, originals}`:
  - `account` (first page only, else null) is `{settings, settings_effective, notify_prefs, notifications, capture_keys, plan_grants, rules, rule_evidence, entities: [{entity, versions, refs: [{ref_kind, import_id, created_at}]}], events (account-level), counts: {imports, originals}}`.
  - `imports` is `[{import, attachments, extractions, actions, events, task, calls, entity_link}]`: every row as stored, text bodies, sidecar text, drafts and version snapshots included.
  - `originals` is `[{import_id, attachment_id, mime, byte_size, page_count}]`: the page's originals not past retention.
- **Left out:** secrets (a capture key's hash) and the keyed hashes of references, which are derived from data the export already holds.
- **Events:** the first page records an event `export.requested`.
- **Refusals:** `account_unavailable` without a session or once the account's deletion has started; `invalid_request` for a bad cursor or limit.
- **`inbox-api` `{"op":"export","cursor"?,"limit"?}`** (the JWT) answers the same page through the service twin `inbox_export_for(p_owner, p_cursor, p_limit)`. Each entry of `originals` gains `url` and `expires_in`. The URL is signed for 600 seconds, under the caller's own prefix, and never logged. A bad cursor or limit is 400 `invalid_envelope`, and a Storage outage is 503 `unavailable`. Download each original right away into the export file.

### 16.6 Notification preferences and candidates

- **`inbox_get_notify_prefs()`** (authenticated) answers `{digest, digest_time "HH:MM", time_zone, time_zone_source, urgent_alerts, next_digest_at}`. `time_zone_source` is `set`, `device` (the zone of the latest capture) or `default` (`Europe/London`). `next_digest_at` is null while the digest is off.
- **`inbox_set_notify_prefs(p_prefs jsonb)`** takes any of `digest` and `urgent_alerts` (booleans), `digest_time` (`"HH:MM"`, 00:00 to 23:59) and `time_zone` (an IANA name the server knows, or null to follow the device). A key left out keeps its value. Anything else refuses the whole call (`invalid_request`). It answers as the getter and records an event `notify_prefs.updated`.
- **Where they are stored.** `digest` and `urgent_alerts` stay in `inbox_settings`, so `inbox_set_settings` keeps working. The time and zone go in `inbox_notify_prefs`.
- **`inbox_notify_candidates(p_limit = 200)`** (service role, S2-13) answers `{at, digest: [...], urgent: [...]}`. Only accounts that are active and have the kind on are included, and the operator's flag must admit them.
  - **`digest`** is `{owner_id, local_day, time_zone, unresolved, total, new, groups: [{group, count, new, low_value, import_ids}]}`. It comes once the account's local time reaches `digest_time`, with no digest recorded for its local day. The groups are `questions`, `review`, `couldnt_read`, `needs_consent`, and the low-value `links`, `on_hold` and `expired`.
  - **What a digest leaves out.** Routine successes, work in flight and duplicates are never listed. An item an urgent alert already covered, unchanged since, is left out. A digest goes out only when an item that isn't low-value is new since the account's last digest.
  - **`urgent`** is `{owner_id, import_id, action_id, kind, reason, version, updated_at}`. It covers a booking proposal changed in the last 48 hours. The reasons are `cancellation` (`trip.cancel_plans`), `schedule_change` (a `trip.update_plans` that moves a time or date) and `time_conflict` (`match.conflicts` holds `date_mismatch`, or `match.policy_reasons` holds `time_conflict`, which S2-05's overlap check should set).
  - **What an alert leaves out.** A reason already recorded for the action is left out. So is a proposal whose known days are all over a day past or over 30 days ahead, and an account's sixth alert in 24 hours.
- **`inbox_notify_record(p_owner, p_kind, p_ref)`** (service role) is the claim to call before sending. `p_ref` is `{local_day, items?}` for a digest, or `{action_id, reason}` for an alert. It answers `{recorded: true, id}` the first time and `{recorded: false, id: null}` after that (don't send). Delivery is at most once: a send that fails is not retried, because the item stays in the app and goes in the next digest.

- **The notifier (S2-13).** Code: `supabase/functions/inbox-worker/notify.ts`, sending through `_shared/push.ts`; SQL: `20261218120100_inbox_notify.sql` (`inbox_notify_context(p_owner)` and `inbox_notify_owners(p_limit)`, service role). An instant worker pass runs it at most once in five minutes per isolate. It gathers the candidates and, for each account, the checks' urgent and digest findings (section 18) over its own import actions and shared trips. An overlap finding is claimed as the urgent reason `time_conflict` against the action that planned it (it does not set `match.policy_reasons`). Urgent alerts wait in quiet hours (22:00 to 07:00 local) and a digest isn't sent from 22:00; both are held without being recorded. It sends ONE push per account per pass, grouping alerts and the digest, and claims each with `inbox_notify_record` first.
- **The push payload (iOS, APNs).** `{"aps": {"alert": {"title": "Smart Inbox", "body": "3 items need a look"}, "sound": "default", "thread-id": "inbox", "category": "inbox"}, "inbox": "digest" | "urgent", "importID"?: "<uuid>"}`. The body is only a count ("1 item needs a look", "N items need a look"). `importID` is present only for one urgent alert and is the import to open; otherwise the tap opens the inbox. Never text, a merchant, a place or an amount.
- **The push payload (Android, FCM; S2-21).** The same plan as an FCM data message on the channel `smart_inbox`: `notification` `{title: "Smart Inbox", body: <the same count text>}` and `data` `{inbox: "digest" | "urgent", importID?: "<uuid>"}`. It uses the same claims, quiet hours and one-push-per-account rule as APNs. An Android device is skipped, and nothing is claimed for it, when `FCM_PROJECT_ID`, `FCM_CLIENT_EMAIL` and `FCM_PRIVATE_KEY` aren't set on `inbox-worker`. The FCM sender lives in `_shared/fcm.ts` (`list-notify/fcm.ts` re-exports it), and `inbox_notify_context` returns both platforms' devices.

## 17. The remaining domains (S2-09)

Code: the schemas and validators in `supabase/functions/_shared/inbox/schemas.ts`, the prompts in `prompts.ts`, the rules' guess in `classify.ts`, the routing in `router.ts`, the kinds and typed drafts in `contract.ts`. SQL: `supabase/migrations/20261218110300_inbox_domains.sql`. Tests: `supabase/tests/inbox-extract-more.test.mjs`. The deterministic parsers (ICS and schema.org JSON-LD) are specified in `docs/universal-inbox/PARSERS.md`. S2-10 writes the adapters and wires them into the worker; S2-11 (iOS) and A-05 (Android) apply the new kinds. Schemas and prompts are version 3 (`inbox-schemas-v3`, `inbox-prompts-v3`).

### 17.1 What each domain makes

| What was shared | Domain, as read | Deterministic first | Action the device applies | Typed draft (held, never applied) | Policy |
| --- | --- | --- | --- | --- | --- |
| Flight, hotel, train, event booking | `booking` (unchanged) | JSON-LD reservations; ICS (PARSERS §1); a schema.org Event page (PARSERS §2.3) | `trip.add_plans` | | Section 8. An Event page that isn't a reservation never auto-files (S2-10 adds the review reason `not_booked`). |

**Adapter flags as review reasons (S2-20).** The flags a deterministic parser sets, `zone_assumed`, `recurrence_ignored`, `truncated` and `not_booked`, are copied by `policy.ts` into `match.policy_reasons` beside `low_evidence` (there is no separate `match.flags`), so the device can say why an item waits. Each keeps the item in review: none is ever auto-filed.
| Grocery or shop receipt | `receipt`, `kind: "shop"` | JSON-LD Order (PARSERS §2.5) | `receipt.create` | `budget.expense` (`domain:budget`) | Section 8: auto only when the totals check is `ok`. |
| Restaurant, café, bar, pub or takeaway bill | `receipt`, `kind: "restaurant"` | | `expense.create` (ordinal 0) and `bill.draft_split` (ordinal 1), alternatives with one `new_ids.bill` | | Always review: the policy's domain is `restaurant_split` (`policyDomainOf` in `adapter.ts`), reason `split`. |
| Shopping list | `shopping_list` | a text split into lines (S2-10) | `list.add_items` | | Review: the server can't see the lists. |
| Restaurant or attraction | `link`, `kind: "place"`, with a `category` | JSON-LD FoodEstablishment, LocalBusiness, TouristAttraction and kin (PARSERS §2.2) | `list.add_link` (review asks which list) | `place.save` (`domain:places`) | Review. |
| Invoice | `invoice` | JSON-LD Invoice (PARSERS §2.4) | paid: `expense.create`; otherwise a kept line (`list.add_items`, section 8) | due or unknown: `reminder.suggest` (`domain:invoices`) | Always review (section 8: invoices). |
| Anything else | `unknown` | | | | Review. |

- **Why an invoice maps this way.** The bills module fits a paid invoice: it is a private expense (`expense.create`, with `spent_on` the printed issue date; with no issue date, there is no expense and the supplier and amount are kept as a line, section 8). Recurring bills (`bill_recurrences`) belong to shared lists only, so an invoice is never mapped to one: that would be a shared target and a collaborative change. No module holds a bill to pay or its due date (a list's reminders are local notifications with no amount or payee, AUDIT §3), so a due invoice, or one whose status isn't printed, is the typed draft `reminder.suggest {supplier, reference?, issued_on?, due_on?, currency?, amount_minor?}`, with the amount still due, else the total.
- **Events and trains** were already bookings (`BOOKING_KINDS`). ICS import adds them from calendar files.
- **A domain with no adapter yet** is not read: when the rules or the classifier name it, the import goes to review as `no_extractor`, with no extraction call and no charge. When a one-pass read already produced its draft, the draft is kept on the extraction for the record, still uncharged. S2-10 registers the `shopping_list` and `invoice` adapters (`AdapterRegistry` takes them), and from then on they are read.

### 17.2 Reading rules (schemas.ts)

- **Receipt adjustments.** A receipt reply now carries `kind` (`shop` or `restaurant`) and `adjustments[] {kind, amount, quote}`, where `kind` is `service`, `tip`, `tax_added`, `tax_included`, `fee`, `discount` or `rounding`. Each is kept only on an exact quote that names its kind (`ADJUSTMENT_CUES`: a service line says "service", a tip "tip" or "gratuity", and so on, so the total line can't pass as a service charge) and prints its amount. Amounts are positive, except a rounding: it is negative exactly when its line prints a minus, and under one major unit. At most 10.
- **The totals rule.** The items, less the savings, plus a service charge, a tip, tax added on top and any fee, less a discount on the whole bill, plus the rounding, must equal the printed total. Tax already inside the prices (`tax_included`) changes nothing. A discount given both as savings and as a discount line counts once. A line without evidence is dropped, not counted. `totalsAddUp` is the rule. This is the benchmark's finding 2: a correct restaurant bill is no longer sent to review for summing wrong.
- **A restaurant bill** is a receipt whose `kind` is `restaurant`: the model's reading, made so whatever the model said by an evidenced service charge or tip. `kind` and `adjustments` are left out of a draft that has none, so a slice-era draft is unchanged.
- **A shopping list** keeps each item's name as printed, once (case and accents aside); a quantity or a unit only when the item's own printed line (its quote, which must hold the name) prints it. At most 100 items.
- **An invoice** keeps its supplier, number, issue and due dates, currency, total and amount due, each on evidence. `status` is `paid` only on a printed line that says so ("paid in full", "payment received", "paid on …", and not "unpaid", "to be paid", "please pay", "overdue" or "outstanding") with nothing left to pay; `due` when an amount to pay or a due date is printed; otherwise `unknown`. An invoice that prints a sort code or an IBAN (or "account number" next to another bank word) is read by the sensitive scan as `bank`, so it goes to review with no model call (section 8); that is deliberate and left to the owner.
- **A place** keeps a `category` (`PLACE_CATEGORIES`) only with the place: a label, not a printed value.
- **Earlier replies.** Every key is `required` in what the model is asked for. A reply recorded against the version 2 schemas (without `kind`, `adjustments` or `category`) still conforms; the validators read a missing key as "none read".

### 17.3 Typed drafts: where they are stored

Until S2-09 the worker computed `budget.expense` and `place.save` and dropped them (S1-08's gap). They are now stored in **`inbox_typed_drafts`**, which `20261218110300_inbox_domains` creates:

| Column | Holds |
| --- | --- |
| `import_id`, `owner_id`, `extraction_version` | The extraction it came from (same-owner foreign keys to `inbox_imports` and `inbox_extractions`, on delete cascade). |
| `ordinal` | 0 to 4: the slot within that extraction, so a rerun rewrites the same slots. |
| `kind`, `flag` | `budget.expense` with `domain:budget`, `place.save` with `domain:places`, `reminder.suggest` with `domain:invoices` (a CHECK keeps them together). |
| `draft` | The typed draft, at most 16 KiB, passing `inbox_typed_draft_error` (a CHECK): the SQL twin of `validateTypedDraft`, the same messages. |
| `state` | `held` (live) or `superseded` (a rerun or a later version replaced it). Nothing ever moves a draft to "applied". |

- **Shapes** (`contract.ts`): `budget.expense {merchant, purchased_on, currency, total_minor}`; `place.save {name, url?, address?, city?, country?, category?}`; `reminder.suggest {supplier, reference?, issued_on?, due_on?, currency?, amount_minor?}` (currency and amount together; a due date or an amount at least). Closed objects, no owner field, absent rather than null.
- **Never applied.** A typed draft is not an action: no device claims one, `inbox_state` doesn't list it, and the payload check refuses to approve an action of these kinds. It is stored whatever its flag says; the flag (and `decide`'s `typedDrafts[].enabled`) only reports whether the module's rollout has started. When a module ships, a later batch turns held drafts into actions of a new kind.
- **Access.** Service role only, like the reconciliation tables: RLS on, the restrictive active-account policy, no client privilege. The owner gets them through the export: S2-12's export RPC must include `inbox_typed_drafts`. Account deletion and an import's deletion remove them by cascade.
- **The writer.** `inbox_worker_write_drafts(p_job uuid, p_token uuid, p_drafts jsonb)`, service role, under the job's lease (`stale_lease` otherwise). Call it after `inbox_worker_write`: it writes to the extraction this job wrote. `p_drafts` is `[{ordinal, kind, draft}]`, at most 5; the flag follows from the kind. Slots are upserted; the import's other held drafts (an earlier version, or a slot this call leaves out) become `superseded`, and `[]` supersedes them all. It answers `{version, drafts: [{ordinal, id, kind}]}`. Refusals: `invalid_request` (22023: a malformed list, a repeated or out-of-range ordinal, or no extraction by this job) and `invalid_payload` (22023, DETAIL the reason).
- **What S2-10 wires.** For each import with a draft: the typed drafts its decision lists (`budgetDraft` for a shop receipt, `placeDraft` for a place, the reminder for a due or unknown invoice), each checked with `validateTypedDraft` (nulls left out), written with `inbox_worker_write_drafts` after `inbox_worker_write`, in the same order as `decide`'s `typedDrafts`. A held or consent-held import writes none.

### 17.4 One-pass classification

The benchmark's finding 3: an import the rules couldn't classify cost two calls, a classification of a minimal excerpt and then the extraction. Now:

- **When the rules can't settle a text's domain but guess one** (`ruleGuess`: one domain has more of its words than any other, and at least one) and its adapter is registered, one call, `combined_<domain>`, classifies the text and, when it is that domain, extracts it with only that domain's fields (`SCHEMAS[combined_<domain>]` is the classification plus that domain's object or null; the output budget is the domain's).
- **The model's answer decides.** The guessed domain: its draft is validated as any extraction. Another known domain: a second call reads it with that domain's own prompt (if its adapter is registered, else `no_extractor`). Unknown or sensitive: review, nothing kept, nothing charged.
- **Under the ceiling, or not at all.** A one-pass read is never cut: if the whole text doesn't fit the task ceiling (2.5p instant, 1.25p overnight at batch prices) the router falls back to the excerpt classifier and the domain's own prompt, which trims to fit, as before. No guess (no domain word, or a tie) also keeps the excerpt classifier, so a note or a list sends only a minimal excerpt first.
- **Overnight**, the one-pass read is the batch request itself, so no standard-price classification is made before it.
- **A file with no text** keeps its `combined` one pass over the four slice domains. When it names a shopping list or an invoice, a second call would read the file again; for an image that can't fit the ceiling after the first call, so the import goes to review uncharged. The device's OCR sidecar (S2-07) is the cheap path: it makes the file a text.
- **`onePass: false`** in `RouterDeps` turns it off (the benchmark uses it to compare).
- **The effect** (`BENCHMARK.md`, recorded, simulated): on the three fixtures it applies to, one call instead of two, 19% less on the instant lane and 41% less overnight; the mean simulated cost per charged task falls from 0.376p to 0.358p instant and from 0.214p to 0.188p overnight. Every call stays within its ceiling.
- **Model sets.** With Haiku first (the alternative in D5), the one-pass read is the `extract` model's, so Haiku also classifies those items.

## 18. Proactive checks (S2-05)

Pure, deterministic checks that turn what a person already has into a few plain "Heads Up" suggestions. Code: `supabase/functions/_shared/inbox/checks.ts` (TypeScript) and `ios/Clearlist/UtilitiesInboxChecks.swift` (Swift). Shared vectors: `supabase/tests/proactive-check-vectors.json`, identical copy `ios/ClearlistTests/ProactiveCheckVectors.json`. Tests: `supabase/tests/inbox-checks.test.mjs`, `ios/ClearlistTests/InboxChecksTests.swift`. No wire change: nothing here is sent to or from the device.

- **Input.** `{today, trips[{id, title, start_date?, end_date?, plans[{id, kind?, title, starts_at?, ends_at?, start_date?, end_date?, place?}]}], receipts[...], recipes[...], list_items[...]}`. Times are timestamps with an offset; the wall clock printed in the string is the local time, and no time-zone database is used. A device plan has no kind, so it is read from its title (`planKind`).
- **Output.** A list of findings `{id, check, severity, message, link {kind: trip|receipt|recipe, id}, refs[]}`, urgent first, then by check, then by id. The id is stable, so a dismissal holds. A finding is a suggestion only: nothing here books, pays, messages or invites.
- **Checks and thresholds** (`CHECK_LIMITS`):

| Check | Fires when | Urgent when |
| --- | --- | --- |
| `overlap` | two timed plans (a stay never counts) overlap by 15 minutes or more; one finding per trip | the earliest clash is today, tomorrow or the day after |
| `arrival_gap` | a flight or train lands at 22:00 or later on the day a stay begins; or a night of the trip has no stay, when the trip has stays and every stay has an end day (an overnight journey covers its night) | as above |
| `missing_segment` | the last flight or train is 2 or more days before the trip ends (and the trip starts within 120 days), or a stay's city (the last comma part of its place) has no flight or train to it, when every journey names a place | the journey or stay is in the next 3 days |
| `duplicate_receipt` | same shop (letters and digits), day, currency and a total of 3.00 or more, within the last 45 days | never |
| `receipt_total` | items, subtotal, tax and total disagree by more than the larger of 0.50 and 2% of the total, or the items exceed the total, or fall under two thirds of it | never |
| `recipe_suggestion` | a recipe saved in the last 7 days with 3 or more ingredients, not all on a list | never |

- **Suppressed.** A trip whose last day is before today; a receipt older than 45 days or in the future; an amount under 3.00 for duplicates; a stay with no end day for the nights check; a trip with no stays for the nights check; a trip spanning more than 366 days for the nights check (`nightsSpanDays`, S2-18: a plan dated 9999 made the walk take minutes); a recipe with every ingredient already on a list.
- **Recipes.** An ingredient counts as "on a shopping list" when its food words (no numbers, units or filler) match an item that is not yet collected. A collected item proves nothing. The message always says that ClearList doesn't know what's in your cupboard; there is no pantry stock anywhere in the product.
- **Server.** Only over the owner's own import actions and the shared trips they can open: `proactiveForOwner({owner_id, today, actions, shared_trips?})` answers `{owner_id, urgent[], digest[]}`. S2-13 calls it per owner with `today` in the owner's local day, sends nothing from it, and claims each send with `inbox_notify_record` (section 16.6; `ref` is `{action_id, reason}` for an alert, or the digest's `{local_day}`). `inputFromActions` reads live actions (`proposed`, `approved`, `applying`, `applied`) and joins imports to one trip by `match.reuse_trip_id`, else `new_ids.trip`. Personal trips, receipts and recipes that never reached the server are checked on the device only.
- **Device.** The inbox sheet shows the findings as "Heads Up", recomputed when the sheet opens, after an apply changes the rows, and when the app comes to the foreground. They don't count toward the toolbar badge. A person can dismiss one; the dismissal is kept on the device by finding id.

### An import that waits because AI is stopped (20270105100000)

- A `queued` import whose `last_error` is `ai_paused` waits because reading is stopped for everyone (the breaker, the provider's account, the `ai` flag or a product-wide cap). It is kept and read when reading starts again; the person has nothing to do. Both phones show "Waiting: Reading Is Paused" for it (OWNER REVIEW) and "Queued" otherwise.
- The code means nothing on any other status, and a client that doesn't know it shows "Queued" as before.
- After the provider turned the account away, one capture every 20 minutes is let through as a probe; its answer starts reading again with no step by anyone (20270104100000). No client sees or sends anything for it.
