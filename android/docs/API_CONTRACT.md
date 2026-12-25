# ClearList API contract (iOS ⇄ Supabase), reference for the Android client

> Source of truth: the iOS app in `ios/Clearlist/*.swift`, the live schema snapshot `supabase/bootstrap/public-schema.sql` (exported 2026-09-26; see `supabase/bootstrap/provenance.json`), plus every later file in `supabase/migrations/`, where the latest definition wins. Edge functions are in `supabase/functions/*`.
> Citations look like `File.swift:line`. All Swift files are in `ios/Clearlist/`.
> **Deployment status** (`supabase/ROLLOUT.md`, its opening note and "Review and apply the migration plan"; ROLLOUT is the authority): every migration up to `20261128180000` is live (checked on 16 December 2026). Two files are pending: `20260927200000_drop_unused_legacy_schema` (step B, which drops the legacy tables and waits for their export; nothing in this contract uses them) and `20261216150000_trip_ai` (AI trip itineraries, §2.14–§2.16, §3.22–§3.28, §3.30), which waits for the owner's beta. Several Edge functions are behind the schema: `link-preview`, `fx`, `places`, `weather` and `trip-ai` aren't deployed, and the live `parse-receipt`, `list-notify` and `delete-account` predate bills (ROLLOUT).

---

## 0. Project constants and transport

| Item | Value | Source |
|---|---|---|
| Project URL | `https://awflqeelefizohkgcopn.supabase.co` | `ServicesSupabaseManager.swift:41` |
| Anon (publishable) key | `eyJhbGciOiJIUzI1NiIsInR5cCI6IkpXVCJ9.eyJpc3MiOiJzdXBhYmFzZSIsInJlZiI6ImF3ZmxxZWVsZWZpem9oa2djb3BuIiwicm9sZSI6ImFub24iLCJpYXQiOjE3NzQ1NTYxMTAsImV4cCI6MjA5MDEzMjExMH0.HcuCph7ASp6ct330gjTTiL5qgTDcHUNJLToOzJfJQ5M` (public; access is enforced by RLS) | `ServicesSupabaseManager.swift:42`, `web/src/lib/config.ts` |
| Edge functions base | `{URL}/functions/v1` | `ServicesSupabaseManager.swift:43` |
| REST base | `{URL}/rest/v1` | `ServicesSupabaseManager.swift:1297` |
| Auth base | `{URL}/auth/v1` | `ServicesSupabaseManager.swift:618,676` |
| Realtime | `wss://awflqeelefizohkgcopn.supabase.co/realtime/v1/websocket?apikey=<anon>&vsn=1.0.0` | `ServicesRealtimeClient.swift:123-133` |
| JWT lifetime | 3600 s (local config) | `supabase/config.toml` `[auth] jwt_expiry` |
| Share/join web origin | `https://clearl1st.mwbm.io` (note the digit **1** in `clearl1st`) | `ServicesSupabaseManager.swift:249` |
| iOS bundle ID / APNs topic | `com.mwbm.Clearlist` | `supabase/functions/list-notify/index.ts` header |

### 0.1 Standard REST headers (`sharingRequest`, `ServicesSupabaseManager.swift:1289-1319`)

Every authenticated PostgREST/RPC call sends:

```
apikey: <anon key>
Content-Type: application/json          (sent even on GET/DELETE)
Authorization: Bearer <access_token>    (refreshed first if it expires within 60 s)
Prefer: <value>                         (only where noted per call)
```

- No `Accept` header is set, so PostgREST returns JSON arrays for table reads.
- Any non-2xx response is an error. The message is taken from the response body's `message` ?? `error` ?? `msg` (`ServicesSupabaseManager.swift:79-87,1313-1317`).
- Request timeout: 30 s (`:1299`).
- Request bodies are JSON. NaN and Infinity are refused before sending (`:1280-1286`).

### 0.2 Edge function headers (`edgeFunction`, `ServicesSupabaseManager.swift:812-826`)

```
POST {URL}/functions/v1/<name>
Authorization: Bearer <access_token>
Content-Type: application/json
```

No `apikey` here. The exception is `delete-account`, which also sends `apikey` (`ServicesAccountLifecycle.swift:161-172`). The raw `(status, body)` is returned to the caller, which interprets it.

### 0.3 Identifier and timestamp encoding

- **UUIDs.** iOS often sends `UUID.uuidString`, which is **UPPERCASE** (for example `SupabaseRows.list` `"id": list.id.uuidString`, `ServicesSupabaseManager.swift:393`, plus most `eq.` filters). Postgres `uuid` columns accept either case and always return **lowercase**. The realtime topic and filters, RSVP calls, list-notify bodies and assignee IDs use lowercase (`ServicesSharedListSyncEngine.swift:309`, `ServicesSupabaseManager.swift:787,795,801,806-807`; `ServicesSharedListItemMerge.swift:132`).
  **Android: send lowercase and compare case-insensitively.**
- **Timestamps the client sends** are produced by `SupabaseTimestamp.string(from:)`: ISO-8601 UTC in whole seconds with a `Z` suffix, e.g. `2026-10-27T12:34:56Z`. The fraction is dropped deliberately so the value is safe in a query string with no `+` (`ServicesSupabaseManager.swift:455-458`).
- **Timestamps the client receives** look like `2026-10-27T12:34:56.123456+00:00`. iOS parses fractional or plain ISO-8601, microseconds, and `xxxxx` offsets (`:427-453`).
- Synced item and list instants (`checked_at`, `due_at`, `crossed_out_at`, `event_at`) are compared locally in **whole epoch seconds**, clamped to `[0, 253402300799]` (`ServicesSharedListItemMerge.swift:33-53,110-117`; `crossed_out_at`: `:168`, `:192`, `:324-328`; Android `SyncedItemFields.crossedOutAt`, `core/sync/…/SyncedItemFields.kt:49`, `:191-196`, `:221`, `:253`).

---

## 1. Authentication

### 1.1 Sign in with Apple (OIDC id_token + nonce)

Client-side preparation (`ViewsAuthView.swift:40-54,130-133`):
1. `rawNonce` = 32 bytes from `SecRandomCopyBytes`, as 64 lowercase hex characters.
2. Apple request: `requestedScopes = [.fullName, .email]`, `nonce = sha256(rawNonce)` as lowercase hex.
3. Apple returns an `identityToken` (JWT), plus `fullName` on the first authorisation only.

Token exchange (`ServicesSupabaseManager.swift:669-693`, `authRequest` `:1417-1447`):

```
POST {URL}/auth/v1/token?grant_type=id_token
apikey: <anon>
Content-Type: application/json

{"provider":"apple","id_token":"<Apple identity JWT>","nonce":"<rawNonce (unhashed)>"}
```

The response must be **200**. Decoded fields:
```json
{"access_token":"…","refresh_token":"…","expires_in":3600,"user":{"id":"<uuid>","email":"…|null"}}
```
iOS stores `{accessToken, refreshToken, expiresAt = now + expires_in, userId}` (`:49-56,1437-1442`) in the Keychain inside a versioned envelope `PersistedAuthState{version:2, session, deletionAttempt}` (`ServicesAccountLifecycle.swift:175-184`). It then upserts the profile (§1.3).

> **Android note (not iOS behaviour; deployment facts from function code).** The same endpoint accepts `{"provider":"google","id_token":…,"nonce":…}` if the Google provider is enabled. Android signs in with Google only (owner decision 2026-11-06, §1.7): it never sends Apple's body, and needs no Apple Services ID.

### 1.2 Session refresh

```
POST {URL}/auth/v1/token?grant_type=refresh_token
apikey: <anon>
Content-Type: application/json

{"refresh_token":"<current refresh_token>"}
```
The response shape matches §1.1 (`ServicesSupabaseManager.swift:604-636`).

Rules iOS follows:
- **One refresh at a time.** Concurrent callers share a single refresh, because Supabase rotates refresh tokens (`:601-602,608-612`).
- **Refresh on demand** when `expiresAt < now + 60 s` (`:1409`).
- **Proactive refresh** at `expiresAt − 120 s`, clamped to between 30 s and 86400 s. This keeps realtime sockets authorised (`:1466-1477`).
- **Retry once immediately** on a transport-level failure (lost response), to stay within the server's refresh-token reuse window (`:638-650`).
- **HTTP 400 or 401** on refresh means the token was revoked or already rotated: sign out locally (`:631-635`).
- After each refresh a notification fires and realtime pushes the new JWT to every joined channel (§4.4) (`ServicesSharedListSyncEngine.swift:249-253`).

### 1.3 Profile upsert (`clearlist_profiles`)

Runs right after sign-in. Failures are ignored (`ServicesSupabaseManager.swift:700-710`).

```
POST /rest/v1/clearlist_profiles
Prefer: resolution=merge-duplicates,return=minimal

{"id":"<user uuid>", "display_name":"<Apple given + family, trimmed>"?, "email":"<email>"?}
```
- `display_name` is sent only when Apple supplied a non-empty name. It is truncated to **200 Unicode scalars** (`ServerBounds.displayNameLength`). `email` is sent only when non-empty.
- The row already exists: the `handle_new_user` trigger on `auth.users` inserts `(id, email)` (`public-schema.sql:239-250`; `platform-bindings.json` `trg_auth_users_new_profile`).
- This path does **not** go through `set_display_name`, so it neither enforces the 60-character limit nor updates `list_shares`.

### 1.4 Display name

**Read** (`ServicesSupabaseManager.swift:1264-1276`):
```
GET /rest/v1/clearlist_profiles?id=eq.<uid>&select=display_name
→ [{"display_name":"Sam"|null}]
```
An empty or whitespace name counts as "no name". The value is cached and used for presence, activity, and `checked_by`.

**Write**, via RPC `set_display_name` (`ServicesSupabaseManager.swift:1228-1254`):
```
POST /rest/v1/rpc/set_display_name
{"p_name":"<trimmed name>"}
```
- Client pre-validation: trim whitespace and newlines; require 1–**60** Unicode scalars (`:1244-1254`).
- Server (latest: `20260926190855_guard_deleting_account_rpc_access.sql:190-210`): `RETURNS void`, SECURITY DEFINER.
  - Raises `Account unavailable` (ERRCODE 42501, which PostgREST returns as 403) if the account is being deleted.
  - Raises `NOT_AUTHENTICATED` if there is no user.
  - Raises `INVALID_NAME` if the trimmed name is empty or `length > 60`.
  - Otherwise sets `clearlist_profiles.display_name` **and** `list_shares.display_name` on every membership row of the caller.
- iOS maps an error message containing `INVALID_NAME` to "Your name must be 1 to 60 characters long." (`:1236-1238`).

### 1.5 Sign out

There is **no** server call to `/auth/v1/logout` (`ServicesSupabaseManager.swift:591-596`). Before clearing the session, Settings runs `ListAlerts.forgetDevice()` with a 5-second cap (`ServicesListAlerts.swift:160-173`, `ViewsSettingsView.swift:181-182`):
1. Flush any pending alert reports (§3.12).
2. `POST /rest/v1/rpc/clearlist_unregister_push_device {"p_token":"<token>"}`.

The local session, sync queues and caches are then reset. Queues are scoped per account: UserDefaults keys `clearlist.coopQueue.<scope>.*`, `clearlist.sharedSync.<scope>.*`, `clearlist.backup.<scope>.*`, where scope is the lowercase user id or `"guest"` (`ServicesSharedListSyncEngine.swift:157-162,215-218`).

### 1.6 Account deletion

See Edge function `delete-account` in §3.11. It also uses a nonce, generated as in §1.1 with `requestedScopes = []` (`ViewsDeleteAccountView.swift:47-49`).

Plan votes (§2.13) need no step of their own: their `user_id` foreign key `CASCADE`s at the Auth delete, the existing last step, so the person's votes go with the account (no anonymised remainder: nobody else's data depends on a vote). A pending account can't vote.

### 1.7 Android sign-in: Google ID token only (not iOS behaviour)

Android signs in with **Google** (Credential Manager) only: there is no Sign in with Apple on Android (owner decision 2026-11-06). An account that signs in only with Apple (made on an iPhone) can't sign in on Android; lists it shares still reach Android members through the usual sharing (§5). It ends in the same session reply as §1.1. Sources: Supabase Auth (GoTrue) `POST /token` and the Android code (`AuthClient`, `SignInFlow`).

**Google.** Credential Manager's "Sign in with Google" option asks Google for an ID token for the project's Google *web* OAuth client ID (owner decision D4), with `nonce = sha256(rawNonce)` as lowercase hex. The token goes to §1.1's endpoint as `{"provider":"google","id_token":"<Google JWT>","nonce":"<rawNonce>"}`. The Supabase Google provider must list that client ID.

**Profile.** After sign-in the profile upsert of §1.3 is sent without `display_name`. Google shares the person's name at every sign-in (and Supabase keeps it in `user.user_metadata.full_name`, used when Google's credential carries none), so the name only fills a profile without one, and never replaces one chosen since (iOS saves Apple's name only at the first authorisation, the only time Apple shares it):
```
PATCH /rest/v1/clearlist_profiles?id=eq.<user uuid, lowercase>&display_name=is.null
Prefer: return=minimal

{"display_name":"<given + family, trimmed, ≤ 200 scalars>"}
```
Failures are ignored, as for §1.3.

### 1.8 Payment handles (M8)

`20261107170000_balances.sql`; design `docs/plans/designs/M8-balances.md` §5.1-§5.2. A user's own Monzo, PayPal and Revolut usernames, so the people they share a list with can open their payment page. ClearList never sees or moves money.

**Read your own** (when Settings ▸ Payments appears):
```
GET /rest/v1/clearlist_profiles?id=eq.<uid>&select=pay_monzo,pay_paypal,pay_revolut
→ [{"pay_monzo":"sam-smith"|null,"pay_paypal":null,"pay_revolut":"sam123"}]
```
`400` with `code` `42703` (or `PGRST204`) means the server has no M8 migration: the section says "Payment links aren't available yet." and its fields are disabled.

**Write your own**, one provider per request, after the app's `PaymentLinks.normalise` (design §2.11):
```
PATCH /rest/v1/clearlist_profiles?id=eq.<uid>
Prefer: return=representation

{"pay_monzo":"sam-smith"}        or        {"pay_monzo":null}
→ [{…the row…}]
```
- The handle is lowercase ASCII in the provider's format, enforced by CHECKs whoever writes (§2.7): Monzo `^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$`, PayPal `^[a-z0-9]{1,20}$`, Revolut `^[a-z0-9]{3,32}$`. Anything else is `400` `23514` (`clearlist_profiles_pay_<provider>_format`).
- The own-row UPDATE policy (`public-schema.sql:1828`) and the restrictive active-account policy are the only write paths: a PATCH naming another user's id changes nothing and answers `[]`, as does any PATCH from an account being deleted. An empty array or a `23514` → "Couldn't save your payment link. Try again."

**Read co-members'** only through the RPC (profiles stay owner-only for SELECT):
```
POST /rest/v1/rpc/clearlist_payment_links
{"p_list":"<the scope's list id, a stop's or the root's>"}
→ [{"user_id":"<uuid>","monzo":"sam-smith"|null,"paypal":null,"revolut":"sam123"|null}, …]
```
- The answer is the members of the list's **tree** (its root's owner and every `list_shares` row on the root, any role), **the caller included**, who have set at least one handle and whose accounts are active (no pending deletion), ordered by `user_id`. A stop or sub-stop answers for its trip.
- A caller who isn't on the list (a stranger, someone who left, a deleted list or a list id that doesn't exist, a null id) and an account being deleted all get **`403` `42501` "Not a member of this list"**; anon has no EXECUTE (`403`, "permission denied for function").
- Cache the answer **in memory only**, per root list, for 10 minutes; forget it on sign-out, account switch and `forget(listIDs:)`. `404 PGRST202` means no RPC (an M7 server): no pay buttons for the session.

Account deletion clears the handles (`clearlist_release_bills`, §2.9), and the profile row goes with the Auth delete (`ON DELETE CASCADE`).

---

## 2. Tables

Legend: **W** = the iOS client writes it, **R** = the iOS client reads it, **S** = set by the server (default, trigger, or RPC), — = never touched by iOS.

All `public` tables carry a **RESTRICTIVE** policy `"clearlist: active account"` for role `authenticated`: `USING/WITH CHECK clearlist_account_active()` (`20260926182918_account_deletion_lifecycle.sql:28-47`). Once an account has a pending or completed deletion, its JWT can read and write nothing.

### 2.1 `grocery_lists`

Base definition `public-schema.sql:643-664`, plus `20260927100200` (name bound), `20261019120000` (event columns), `20261107140000` (event end and place) and `20261107150000` (trips: the four tree columns).

| Column | Type | Null / default / constraint | iOS |
|---|---|---|---|
| `id` | uuid PK | default `gen_random_uuid()` (iOS always supplies its own) | W/R |
| `user_id` | uuid | NOT NULL, FK `auth.users` ON DELETE CASCADE; owner | W (insert) / R |
| `name` | text | NOT NULL; CHECK `char_length(name) <= 1000` (NOT VALID) | W/R |
| `emoji` | text | NOT NULL default `'📝'` | W/R |
| `list_type` | text | NOT NULL default `'general'` (no CHECK; see §7.1) | W/R |
| `accent_color_hex` | text | NOT NULL default `'#007AFF'` | W/R |
| `is_pinned` | bool | NOT NULL default false; **owner-only** (guard trigger) | W (owner/personal only) |
| `is_archived` | bool | NOT NULL default false; **owner-only** | W (owner/personal only) |
| `is_permanent` | bool | NOT NULL default false | W |
| `archive_reason` | text | null | — |
| `completed_at` | timestamptz | null | — |
| `budget` | numeric(10,2) | null | W/R (explicit `null` when unset) |
| `budget_carryover` | numeric(10,2) | null | — |
| `weekly_budget_reset_date` | date | null | — |
| `cloudkit_record_id` | text | UNIQUE, null | — |
| `store_name` | text | null | — |
| `deleted_at` | timestamptz | null = live; **owner-only** | W (soft delete) / R |
| `created_at` | timestamptz | NOT NULL default now() | — |
| `updated_at` | timestamptz | NOT NULL default now(); trigger `set_updated_at` on UPDATE | S/R |
| `last_modified_by` | uuid | trigger sets it to `auth.uid()` | S/R (echo suppression) |
| `event_at` | timestamptz | null (`20261019120000:12`); CHECK `isfinite(event_at)` (`grocery_lists_event_at_finite`, `NOT VALID`, `20261107140100_apple_call_budget.sql:217`): `infinity` / `-infinity` are refused | W/R |
| `event_place` | text | CHECK `char_length <= 200` (`20261019120000:13`); the place's display text when a place is set | W/R |
| `event_end_at` | timestamptz | null (`20261107140000_list_places_and_weather.sql:24`); **dropped** by `grocery_lists_event_consistency` when `event_at` is null or later, or more than 366 days earlier; CHECK `isfinite(event_end_at)` (`grocery_lists_event_end_at_finite`, `20261107140100:216`) | W/R (whole seconds) |
| `place_name` | text | null; CHECK `char_length BETWEEN 1 AND 200` (`grocery_lists_place_name_length`); dropped with the rest of the place when it isn't `event_place` | W/R |
| `place_address` | text | null; CHECK `char_length BETWEEN 1 AND 500` (`grocery_lists_place_address_length`) | W/R |
| `place_lat` | double precision | null; CHECK `BETWEEN -90 AND 90` (`grocery_lists_place_lat_range`; NaN and ±Infinity fail it) | W/R (6 decimals) |
| `place_lng` | double precision | null; CHECK `BETWEEN -180 AND 180` (`grocery_lists_place_lng_range`) | W/R (6 decimals) |
| `place_maps_id` | text | null; CHECK `~ '^[!-~]{1,200}$'` (printable ASCII, `grocery_lists_place_maps_id_format`) | W/R |
| `place_tz` | text | null; CHECK `char_length <= 64 AND ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'` (`grocery_lists_place_tz_format`) | W/R |
| `layout` | text | null; CHECK `~ '^[a-z]{1,32}$'` (`grocery_lists_layout_format`, `20261107150000_trips.sql:25`). `'itinerary'` = a trip or a stop; any other value reads as a plain list. Forced to `'itinerary'` on every child, and kept `'itinerary'` on a root with live children (guard) | W/R (owner only) |
| `parent_list_id` | uuid | null = top level; FK `grocery_lists(id)` ON DELETE CASCADE (`grocery_lists_parent_fk`, `:26-27`) | W/R (owner only) |
| `root_list_id` | uuid | null exactly when `parent_list_id` is null; FK `grocery_lists(id)` ON DELETE CASCADE (`grocery_lists_root_fk`, `:28-29`). **Set by the server** from the parent (the parent's root, or the parent when it is a root), whatever is sent | W (sent with the group, ignored) / R |
| `sort_order_in_parent` | integer | null (reads as 0); CHECK `BETWEEN -1000000 AND 1000000` (`:30-31`); NULL on a top-level list (guard) | W/R (owner only) |
| `project_type` | text | null; CHECK in `general`, `trip`, `dinner_party`, `meal_plan` (projects, `20261223100000`, applied 25 December 2026; §14) | — |
| `project_budget_minor`, `project_budget_currency` | bigint, text | both null or both set (CHECK `grocery_lists_project_budget_pair`); 1 to 1,000,000,000 minor units and `^[A-Z]{3}$` (projects, `20261223100000`, applied 25 December 2026; §14) | — |

Table CHECK `grocery_lists_tree_shape` (`20261107150000:33-37`): `parent_list_id` and `root_list_id` are both null or both set, a top-level list has no `sort_order_in_parent`, and neither id is the row's own. Indexes `idx_grocery_lists_root` and `idx_grocery_lists_parent` (partial, non-null only; `:40-41`).

**Trees (trips).** A trip is a list with `layout = 'itinerary'`; its stops have `parent_list_id` = the trip, and sub-stops have a stop as parent. The server enforces (guard trigger below): (1) a child's parent is a trip node (`layout = 'itinerary'`) **of the same owner** (the row's stored `user_id`, not a `user_id` sent with the write); (2) at most 3 levels (root, stop, sub-stop); (3) `root_list_id` is the parent's root; (4) only a list **without children** (live or deleted) changes parent, so there are no cycles and no subtree rewrites; (5) a list with `list_shares` rows can't move into a tree, and a stop can never have `list_shares` or `share_invites` rows (§2.3, §2.4); (6) at most 50 live lists per tree (the root and 49); (6a) a list that any `bills` or `bill_settlements` row names, live or soft-deleted, never changes tree: an owner's UPDATE that would give it another root (out to the top level, under another trip or a stop of one, or a top-level list into a trip) is refused, while a move within its tree is allowed (`20261107160100_trip_bill_seams.sql`; a bill's access is read from its list's current root, so its people, claims and settlements would otherwise go with it). Apps keep (7) children stored filed (`is_archived = true`, `archive_reason = 'In a trip'`) and never read a child's archive flags, and (8) send the four columns as one group, owner only. Only the owner shapes a tree: a non-owner's write of the four columns keeps the old values. **Parents first:** the guard reads a child's parent as the earlier rows of the same statement left it, so a child that comes before its parent in one bulk body is refused (`parent_missing`); send parents before children, in separate POSTs or in order within one (`trips-structure.test.mjs` "rows go parents first").

**Refusals** raise SQLSTATE `23514` with a message starting `clearlist_tree: ` and one of these `hint`s (PostgREST: HTTP 400 `{"code":"23514","message":"clearlist_tree: …","hint":"…"}`):

| `hint` | When |
|---|---|
| `has_children` | an UPDATE that changes `parent_list_id` (in, out or across) of a list that has children |
| `parent_missing` | the parent doesn't exist (or isn't yet written in this statement), or is soft-deleted and the list is moving under it |
| `other_owner` | the parent's owner isn't the list's owner |
| `not_a_trip` | the parent's `layout` isn't `'itinerary'` |
| `too_deep` | the parent is a sub-stop (a 4th level) |
| `shared` | the list has `list_shares` rows and is moving into a tree |
| `has_bills` | an owner's UPDATE (a PATCH or a merge-duplicates upsert) of `parent_list_id` (with or without the rest of the structure group) that would give the list another root, while any `bills` or `bill_settlements` row names it, live or soft-deleted. The message is `clearlist_tree: a list with bills can't change trips`. It's checked after `has_children` and `shared` and before `too_many`, and only on an UPDATE: an upsert that keeps the list where it is, and a new row, are never refused (`20261107160100`). Builds from before it treat it as any tree refusal (§5.4, §5.19; `supabase/ROLLOUT.md`) |
| `too_many` | the tree already holds 50 live lists |

A plain CHECK violation (also 23514, `constraint` named, no `clearlist_tree:` message) means a malformed value: `layout` not 1-32 lowercase letters, an order out of range, or `parent_list_id = id`.

Table CHECK `grocery_lists_place_complete` (`20261107140000:39-42`): `place_name`, `place_lat` and `place_lng` are all set or all null, and `place_address`, `place_maps_id` and `place_tz` need them. A **place** is the six `place_*` columns; it counts only while `event_place` equals `place_name` (iOS `ClearList.effectivePlace`). The apps send the dates group (`event_at`, `event_end_at`) and the place group (`event_place` and all six `place_*`, with explicit nulls for the missing optionals) each whole, and only once a list has ever had an end or a place. The owner's own rows, the first share's and the personal backup's, are the exception: they send all nine, `null` when unset (sole-writer rows, §5.2). RLS, grants and the realtime publication are unchanged: owners and editors write the columns, viewers read them. A server without the columns answers `PGRST204` to a body that carries them, and every iOS personal backup and first share from this release carries them, so the migration must be live before any build of this release ships, TestFlight included (`supabase/ROLLOUT.md`). No server function copies list columns: join and invite replies carry no event (§3.1), and the first pull brings it.

Triggers:
- `trg_grocery_lists_stamp` (BEFORE INSERT/UPDATE): `clearlist_stamp_modified`. On UPDATE by an end user it pins `user_id` to the old value, and it sets `last_modified_by = auth.uid()` (latest: `20260926182918:102-124`; `20261217120000`). The one exception is the server's ownership handover (§2.3 "Ownership"), which writes the new owner on every list of the tree; no client write can change `user_id`.
- `trg_grocery_lists_updated_at` (BEFORE UPDATE): sets `updated_at = now()`.
- `grocery_lists_guard_owner_columns` (BEFORE UPDATE): when the caller is not the owner, `is_archived`, `is_pinned` and `deleted_at` are silently reset to their old values (`public-schema.sql:218-233`).
- `grocery_lists_event_consistency` (BEFORE INSERT/UPDATE OF `event_at`, `event_end_at`, `event_place`, `place_*`; trigger `20261107140000:74-77`, function body as replaced by `20261107140100:225-238`; it fires first, in name order). Values are **dropped**, not refused, so a stale write from any app version never fails on retry. The write still bumps `updated_at`, so the sender's next pull brings the normalised row.
  - If `event_end_at` is set and `event_at` is null or later than it, or `event_end_at` is more than 366 days after `event_at` (`event_at + interval '366 days'`, so an infinite end is dropped too), `event_end_at` becomes NULL. An end equal to the start, or exactly 366 days after it, is kept. An older app that moves `event_at` past the end, or back more than 366 days before it (it sends `event_at` alone), drops the end. The apps apply the same rule: iOS `ServerBounds.eventEnd`/`eventEndSeconds` (`ServicesSharedListItemMerge.swift:161-174`) and Android's (`core/common/…/ServerBounds.kt:161-176`, `MAX_EVENT_SPAN_SECONDS` `:91`) drop an end more than 366 days (31 622 400 whole seconds) after the start, so it's never sent (SYNC_SPEC §7.2). The event sheets should still cap the end picker at start + 366 days. A timestamp of `infinity` or `-infinity` (older rows, other writers), in any case and with an optional sign, reads as absent on both: iOS `SupabaseTimestamp.parse`, Android `core/common/…/SupabaseTimestamp.kt:20-23`, `:40-44`.
  - An infinite `event_at` is refused by its CHECK (no app sends one; both apps' timestamp parsers read `infinity`, which PostgREST would return as the JSON string `"infinity"`, as absent).
  - If `place_name` is set and `event_place` is not exactly equal to it (no trimming or case folding), all six `place_*` become NULL. An older app that edits or clears `event_place`, or removes the event, therefore drops the place.
  - A write that names none of the nine columns (for example a PATCH of `name`, or a merge-duplicates upsert without them) leaves them as they were.
- `grocery_lists_tree_guard` (BEFORE INSERT/UPDATE OF `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`; SECURITY DEFINER; `20261107150000:190-255`). It sorts after `grocery_lists_guard_owner_columns` and before `trg_grocery_lists_stamp`. For a non-owner's UPDATE it restores all four old values (the rest of the write goes through), so an editor's or an older app's stale row never reshapes a tree. For the owner (or the service role) it enforces the tree rules above, sets `root_list_id` from the parent, forces `layout = 'itinerary'` on a child, clears `root_list_id`/`sort_order_in_parent` on a top-level list, keeps `'itinerary'` on a root with live children, and gives a child inserted under a deleted parent that parent's `deleted_at`. The parent row is locked `FOR SHARE`, so a concurrent move of the parent waits. A merge-duplicates upsert without the four keys fires it only for the proposed row (which it treats as top level, harmlessly) and never for the update, so an older app's full row keeps the shape.
- `grocery_lists_tree_delete` (AFTER UPDATE OF `deleted_at`, when it goes from null to set; invoker rights; `:262-276`): soft-deletes the list's live children with the same `deleted_at` (recursively, at most 3 levels), and when the list is a stop also tombstones its live items (`deleted_at` set, `updated_at` bumped, `last_modified_by` the owner) so every member's delta pull and realtime see them. A top-level list's own items are left to the client, as before (§5.10). A hard delete cascades through both tree FKs.
- `grocery_lists_release_trip_admins` (AFTER UPDATE OF `parent_list_id`, `user_id`, `layout`; SECURITY DEFINER; `20261216150000`, body `20261217120000`): when a trip root stops being one (moved under a trip, or its stored layout is no longer `itinerary`) or its owner changes outside a handover (the service role's SQL), deletes its delegated admin grants (§2.14). A handover (§2.3) keeps the other admins and every "Always allow" and sorts the two owners' grants itself. `WHEN` compares the stored rows, so a non-owner's shape write (which the guard above keeps), a re-sent unchanged row and every other list's write run nothing. A soft delete keeps the grants.

RLS (`public-schema.sql:1689-1701`; SELECT and UPDATE rewritten by `20261107150000:146-153`). Membership is read on the list's **root** (`COALESCE(root_list_id, id)`), so a member of a trip reaches every stop with their role on the trip; for a list outside a tree this is the list itself, and the answers are exactly the old ones (`trips-rls.test.mjs` "existing lists").

| Operation | Allowed when |
|---|---|
| SELECT | owner, or the caller has a `list_shares` row for the list's root |
| INSERT | `user_id = auth.uid()` (only the owner creates lists, stops included: the guard requires the parent's owner) |
| UPDATE | owner, or `list_shares` role in (`owner`, `editor`) on the list's root (the tree columns stay the owner's, guard above) |
| DELETE | owner (iOS never hard-deletes) |

Soft delete: the owner PATCHes `deleted_at` (§5.10). A non-owner member that receives a list with `deleted_at` set treats it as revocation (`ServicesSharedListSyncEngine.swift:1019-1023`).

#### 2.1a Groups and List Rules on `grocery_lists` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

| Column | Type | Null / default / constraint | Apps |
|---|---|---|---|
| `group_id` | uuid | null = not in a group; FK `grocery_lists(id)` ON DELETE SET NULL; CHECK `grocery_lists_group_shape` | W (owner only, structure group) / R |
| `rule_members_add`, `rule_members_tick`, `rule_members_clear`, `rule_members_delete_own` | bool | NOT NULL default true; **pinned for clients** | R |
| `rule_tick_approval` | bool | NOT NULL default false; pinned | R |
| `rules_follow_group` | bool | NOT NULL default true; meaningful on a grouped list; pinned | R |
| `rules_rev` | int | NOT NULL default 0; +1 per change; pinned | R |

**Groups.**
- A group is a top-level row with `layout = 'group'`. Its lists have `group_id` set to it.
- A grouped list is top level and is never `'itinerary'` or `'group'`. It has no children, and the same owner as its group. A group holds at most 50 live lists.
- The **structure group** is now five columns: `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent` and `group_id`. All five go once any is set; sole-writer rows always send all five; only the owner sends them.
- A group admin who isn't the owner can't create a list straight into the group (`other_owner`): they create their own list and call §3.36, which hands it to the group's owner.
- A list's **effective rules** are its root's columns (a stop's: its trip's). A grouped list's own columns hold its group's while `rules_follow_group`; clients read them from the row and write them only through §3.38.
- Refusals use the same shape as the trip ones (23514 with `clearlist_tree: …`). New hints:

| `hint` | When |
|---|---|
| `group_top_level` | a `'group'` row with a parent or a group |
| `in_group` | a grouped list would become a trip or a stop |
| `not_a_group` | `group_id` names a row that isn't a live top-level group |
| `in_other_group` | moving from one group straight to another |
| `group_missing` | moving a list into a soft-deleted group (an INSERT naming one is stored outside the group instead, GB-01) |
| `deleted` | `clearlist_group_add_list` on a deleted list |

Existing hints reused: `other_owner`, `has_children` (also: a list with stops can't become a group), `has_bills` (also: an owner's direct write moving a list out of its group) and `too_many`.

**Triggers.** `grocery_lists_group_guard` (and `…_server`), `grocery_lists_group_delete` (soft-deleting a group detaches its live lists), `grocery_lists_group_release` (a list leaving a group releases assignments and RSVPs of people with no role left), `grocery_lists_group_touch` (and `…_insert`, `…_delete`; GB-02: a list joining or leaving a live group touches the group's row in the same transaction, §5.23), `grocery_lists_rules_pin` and `grocery_lists_rules_sync`.

**RLS.** SELECT and UPDATE also accept a membership on `group_id`. A person's role on a list is the higher of their role on its root and on its group.

### 2.2 `list_items`

Base `public-schema.sql:801-827`, plus `20260927100200`, `20261014120000`, `20261017120000`, `20261019120000`, `20261107120000`, `20261107130000`, `20261107150000` (plan fields), `20261107200100` (link price).

| Column | Type | Null / default / constraint | iOS |
|---|---|---|---|
| `id` | uuid PK | iOS supplies it | W/R |
| `list_id` | uuid | NOT NULL FK `grocery_lists` ON DELETE CASCADE | W/R |
| `user_id` | uuid | NOT NULL FK `auth.users` ON DELETE CASCADE; inserter (RLS requires `= auth.uid()` on insert; pinned on update) | W (always own uid) |
| `name` | text | NOT NULL; CHECK `char_length <= 1000` | W/R |
| `emoji` | text | **nullable**; iOS sends `""` for "no emoji" | W/R |
| `quantity` | numeric(8,2) | NOT NULL default 1 | W/R (client clamps to 0…100000; non-finite becomes 1) |
| `unit` | text | NOT NULL default `'each'` (free text; §7.3) | W/R |
| `category` | text | NOT NULL default `'other'` (§7.2) | W/R |
| `sort_order` | int | NOT NULL default 0 | W/R |
| `is_checked` | bool | NOT NULL default false | W/R |
| `checked_at` | timestamptz | null | W/R (whole seconds) |
| `checked_by` | text | null; a **display name**, not a uuid | W/R |
| `source` | text | NOT NULL default `'manual'` | W (always `"manual"`) |
| `recipe_source` | text | null (recipe title) | W/R |
| `added_by` | text | null; **server-controlled** (see triggers) | W (insert only) / R |
| `estimated_price` | numeric(10,2) | null | — (iOS's price goes in `price`) |
| `notes` | text | CHECK `char_length <= 10000` | W/R |
| `price` | numeric(10,2) | null | W/R (client clamps to 0…99,999,999.99) |
| `cloudkit_record_id` | text | null | — |
| `deleted_at` | timestamptz | null = live; tombstone when set | W (PATCH only) / R |
| `created_at` | timestamptz | NOT NULL default now() | R (attribution time) |
| `updated_at` | timestamptz | NOT NULL default now(); `set_updated_at` on UPDATE | S/R (**pull cursor**) |
| `version` | int | NOT NULL default 1; +1 per UPDATE | S |
| `last_modified_by` | uuid | `auth.uid()` (trigger) | S/R (echo suppression) |
| `last_modified_at` | timestamptz | `now()` (trigger) | S |
| `assignee_id` | uuid | null (`20261017120000:12`) | W/R |
| `assignee_name` | text | CHECK `char_length <= 200` | W/R |
| `due_at` | timestamptz | null (`20261019120000:10`) | W/R |
| `link` | text | null; CHECK (`20261107120000_item_links.sql:21-26`): at most 2048 characters, starts with `https://`, no character of the link set S (Unicode White_Space, C0 and C1 controls, U+200B–U+200D, U+2060, U+FEFF) and no backslash. The CHECK tests S by code point, not with a POSIX class. | W/R |
| `crossed_out_at` | timestamptz | null (`20261107130000_list_item_cross_out.sql:16-21`); cleared by the `list_items_cross_out` trigger whenever the row is checked | W/R (whole seconds) |
| `crossed_out_by` | text | null; CHECK `char_length <= 200` (`list_items_crossed_out_by_length`) and CHECK `crossed_out_by IS NULL OR crossed_out_at IS NOT NULL` (`list_items_crossed_out_by_needs_time`); a **display name**, like `checked_by`, not stamped by the server | W/R |
| `start_at` | timestamptz | null (`20261107150000_trips.sql:48-50`); CHECK `isfinite(start_at)` (`list_items_start_at_finite`) | W/R (whole seconds) |
| `end_at` | timestamptz | null; CHECK `isfinite(end_at)` (`list_items_end_at_finite`); **dropped** by `list_items_plan_times` without a start, before it, or more than 7 days after it | W/R (whole seconds) |
| `duration_minutes` | integer | null; CHECK `BETWEEN 1 AND 10080` (`list_items_duration_range`); **dropped** when `end_at` is set | W/R |
| `day_date` | date | null = Ideas; CHECK `BETWEEN '1970-01-01' AND '9999-12-31'` (`list_items_day_date_range`; `infinity` fails it); sent and returned as `"yyyy-MM-dd"`, an impossible date is a 400 (22008) | W/R |
| `place_name`, `place_address`, `place_lat`, `place_lng`, `place_maps_id`, `place_tz` | as `grocery_lists` (§2.1) | null; the same CHECKs under `list_items_` names (`:57-69`), and `list_items_place_complete` (`:80-83`): a name and both coordinates, or nothing. No `event_place` rule: items have no legacy text | W/R |
| `booking_ref` | text | null; CHECK `char_length BETWEEN 1 AND 200` and no C0/C1 control (U+0001-U+001F, U+007F-U+009F; `list_items_booking_ref_format`, `:70-72`) | W/R |
| `cost_minor` | bigint | null; CHECK `BETWEEN 0 AND 1000000000` (`list_items_cost_range`); integer minor units, returned as a JSON number | W/R |
| `currency` | text | null; CHECK `~ '^[A-Z]{3}$'` (`list_items_currency_format`); CHECK `(cost_minor IS NULL) = (currency IS NULL)` (`list_items_cost_pair`, `:84`) | W/R |
| `travel_mode_to_next` | text | null; CHECK `~ '^[a-z]{1,16}$'` (`list_items_travel_mode_format`); `walk`, `drive`, `transit` known (M6); `none` (M9b) known too: the departure of a transport leg whose arrival is the next plan, so no gap row and no ETA request for it (`ServerBounds.travelMode` lets it through, `TravelGaps.pairs` skips it; §7.7); others read as the trip's default | W/R |
| `link_price_minor` | bigint | null; CHECK `BETWEEN 1 AND 9999999999` (`list_items_link_price_range`; the preview's bound, `LinkPreview.maxAmountMinor` = `ServerBounds.maxAmount` in minor units); integer minor units, returned as a JSON number. Client: iOS `ModelsListItem.swift:53`, `ServicesSupabaseManager.swift:476`; Android `ListEntities.kt:164`, `RemoteListItem.kt:58` | W/R |
| `link_price_currency` | text | null; CHECK `~ '^[A-Z]{3}$'` (`list_items_link_price_currency_format`). Client: iOS `ModelsListItem.swift:55`, `ServicesSupabaseManager.swift:477`; Android `ListEntities.kt:165`, `RemoteListItem.kt:59` | W/R |
| `link_price_at` | timestamptz | null; CHECK `isfinite(link_price_at)` (`list_items_link_price_at_finite`); when the price was read. Client: iOS `ModelsListItem.swift:57`, `ServicesSupabaseManager.swift:478` (a string, `SupabaseTimestamp.parse`); Android `ListEntities.kt:166` (an `Instant`), `RemoteListItem.kt:60` | W/R (whole seconds) |
| `link_price_key` | text | null; CHECK `~ '^[0-9a-f]{16}$'` (`list_items_link_price_key_format`): the first 16 lowercase hex digits of SHA-256 of the link's UTF-8 (`LinkPriceBaseline.key`; `ServerBounds.linkPriceKeyLength = 16`). The four are all set or all null (`list_items_link_price_whole`). Client: iOS `ModelsListItem.swift:59`, `ServicesSupabaseManager.swift:479`, bounds `ServicesSharedListItemMerge.swift:41-56`; Android `ListEntities.kt:167`, `RemoteListItem.kt:61`, bounds `ServerBounds.kt:314-330` and `LinkPriceBaseline.bounded` (`LinkPriceBaseline.kt:65-77`) | W/R |
| `meal` | text | null; CHECK 1–1,000 characters (`list_items_meal_size`). A planned meal, as JSON text (§16.1; `20261226100000`, applied 25 December 2026). Client: iOS `ListItem.mealJSON`, Android `ListItem.mealJson` | W/R |
| `meal_shopping` | text | null; CHECK 1–10,000 characters (`list_items_meal_shopping_size`). What a week's plan added to this shopping item, as JSON text (§16.1; `20261226100000`, applied 25 December 2026). Client: iOS `ListItem.mealShoppingJSON`, Android `ListItem.mealShoppingJson` | W/R |

`link` has no trigger, and no function lists `list_items` columns, so the migration needs no other change (`20261107120000_item_links.sql:8-9`). Realtime sends whole rows, so the column arrives with no publication change. A server without the column answers `PGRST204` to a body that carries it, and every personal backup and first share from this release carries it (`null` when unset, §5.2), so the migration must be live before any build of this release ships, TestFlight included (`supabase/ROLLOUT.md`).

An item is crossed out when `crossed_out_at` is set and `is_checked` is false. The pair is sent together, with explicit nulls to restore; a shared list's full rows carry it only once set, the owner's own rows (first share, personal backup) always (§5.2). The server never holds a row that is both checked and crossed out (`list_items_cross_out`, below), whichever app version wrote it. RLS, grants and the realtime publication are unchanged: owners and editors write the pair, viewers read it. A server without the columns answers `PGRST204` to a body that carries them, and every personal backup and first share from this release carries them, so the migration must be live before any build of this release ships (`supabase/ROLLOUT.md`). Android: `ListItem.isCrossedOut`/`isOpen` (`core/model/…/ListItem.kt:56`, `:62`), stored in Room from version 3 (`ClearlistMigrations.MIGRATION_2_3`).

Triggers:
- `trg_list_items_stamp` (BEFORE INSERT/UPDATE): `clearlist_stamp_modified`. Pins `user_id` on end-user UPDATE, increments `version`, sets `last_modified_by = auth.uid()` and `last_modified_at = now()`.
- `trg_list_items_updated_at` (BEFORE UPDATE): sets `updated_at = now()`.
- `list_items_added_by` (BEFORE INSERT/UPDATE, `20261014120000:8-26`):
  - For end users on INSERT: `added_by = left(COALESCE(caller's profile display_name, trimmed sent value), 200)`.
  - On UPDATE: `added_by` is frozen.
  - The client value only matters when the profile has no name.
- `list_items_assignee` (BEFORE INSERT/UPDATE OF `assignee_id`, `assignee_name`; `20261017120000:20-45`):
  - Trims `assignee_name` to 200 characters, and an empty value becomes NULL.
  - If `assignee_id` is a member or the owner (of the list's tree, through its root: `clearlist_list_role`, body `20261107150000:306-327`), `assignee_name` is **replaced** by that user's profile name. Fallback order: profile name, then the sent name, then `'Member'`.
  - A non-member `assignee_id` is **set to NULL** (the name is kept).
- `list_items_cross_out` (BEFORE INSERT/UPDATE OF `is_checked`, `crossed_out_at`, `crossed_out_by`; `20261107130000:23-48`):
  - If the row is checked, `crossed_out_at` becomes NULL. A tick from any app version (even one that sends `is_checked` alone) clears a cross-out, and a cross-out sent for a checked item is **dropped**, not refused. The write still bumps `updated_at`, so the sender's next pull brings the normalised row.
  - If `crossed_out_at` is NULL, `crossed_out_by` becomes NULL. A name sent without a time is dropped.
  - Unchecking restores nothing. A write that names none of the three columns (for example a PATCH of `name`, or a merge-duplicates upsert without the keys) leaves the pair as it was.
- `list_shares_release_assignments` (AFTER DELETE on `list_shares`; body `20261107150000:331-341`): clears `assignee_id` and `assignee_name` on that user's items in the list and, for a trip's root, in every list of its tree. This bumps `updated_at`, so the change appears in pulls and realtime.
- `list_items_plan_times` (BEFORE INSERT/UPDATE OF `start_at`, `end_at`, `duration_minutes`; `20261107150000:94-109`; it fires after `list_items_cross_out`, in name order). Values are **dropped**, not refused: `end_at` becomes NULL without a `start_at`, before it, or more than 7 days (`interval '7 days'`) after it (an end equal to the start, or exactly a week later, is kept; an infinite end is dropped too); then `duration_minutes` becomes NULL when `end_at` is set. Each of the three columns alone fires it (a duration sent beside a stored end is dropped; an older app can't send them). A write that names none of them leaves them, and `day_date` is independent of the times. The apps apply the same rule first (`ServerBounds.planTimes`, §2.10).

The plan fields (`start_at` … `travel_mode_to_next`) are sent only once an item uses them, in groups (times: `start_at`, `end_at`, `duration_minutes`, `day_date`; place: the six `place_*`; cost: `cost_minor`, `currency`; `booking_ref`; `travel_mode_to_next`), with explicit nulls to clear; older apps never send them, and their full rows and PATCHes leave them as stored. A server without the columns answers `PGRST204` to a body that carries one, so the migration must be live before an app that plans ships (`supabase/ROLLOUT.md`).

The **link price** (`20261107200100_item_link_price.sql`; design `docs/plans/designs/M9e-link-price-check.md` §2-§3) is the price the item's page had when its link was added or first checked: the four `link_price_*` columns, **one group**, always sent together (a three-way merge takes the local group whole), with four explicit nulls to clear. A shared list's full rows carry the group only once set; the owner's sole-writer rows (first share, personal backup) always, `null` when unset (§5.2). No trigger and no CHECK ties it to `link`: a baseline whose `link_price_key` isn't `key(link)` is **stale** (an older app changed or cleared the link) and is ignored everywhere until the next write replaces it. It's written only when an editable item's link is added (add bar, Link section commit) or on Check Price Now with no applicable baseline, never on a passive view and never by a viewer (RLS refuses viewers like any column: a PATCH matches no row, an insert is `42501`); a new link from this release clears it in the same PATCH as `link`. A row that breaks a bound or sends part of the group is `23514` (HTTP 400) naming the constraint. Older apps never send the columns; their full rows and PATCHes leave the group as stored. A server without the columns answers `PGRST204` to a body that carries them, and every personal backup and first share from this release carries them, so the migration must be live before any build of this release ships, TestFlight included (`supabase/ROLLOUT.md`). Realtime sends whole rows: nothing to bind. Check Price Now is one ordinary `link-preview` request (§3.14, unchanged), inside its 60 an hour and 300 a day per account.

**Client code for the group (M9e; line numbers as of `local/m9e`, to re-find by symbol if they move).** iOS: the four fields `ServicesSharedListItemMerge.swift:465-470` (`SyncedItemFields`), `linkPriceColumns` (`:640-644`), `merging` keeps the local group whole (`:619-622`, `hasLinkPriceEdit` `:633-635`), the full row once set (`:712-713`), the PATCH (`:782`), the sole-writer list (`optionalColumns`, `:679`, `:688`), remote rows (`:558-559`) and `apply` (`:829-835`). Android: `SyncedItemFields.kt` fields (`:51-54`), `merging` (`:86`, group `:149-152`), `hasLinkPriceEdit` (`:168`), `linkPriceColumns` (`:175-180`), the full row (`:244-245`), the PATCH (`:292`), `applyTo` (`:310-337`), `OPTIONAL_COLUMNS` (`:392-395`) and the remote mapping (`:478-482`). The local write rules are `LinkPriceRules` (iOS `UtilitiesLinkPrice.swift:56-98`; Android `core/features-logic/…/LinkPriceCheck.kt`, `LinkPriceRules`), called from `ViewsItemLinkSection.swift:130-136, :217`, `ViewsListDetailView.swift:1766` and `ItemDetailViewModel.kt:620-640`, `ListDetailViewModel.kt:1270`. The iOS engine's echo hash includes the baseline (`ServicesSharedListSyncEngine.swift:2603`, a deviation: design §3.1 did not list it).

RLS (`public-schema.sql:1765-1777`; rewritten by `20261107150000:156-164`). Every policy asks `clearlist_tree_role(list_id)` (§2.9): `'owner'` for the list's owner (a whole tree has one), else the caller's `list_shares` role on the list's **root**, else NULL. For a list outside a tree that is exactly the old answer (`trips-rls.test.mjs` "existing lists").

| Operation | Allowed when |
|---|---|
| SELECT | the caller has any role on the list's tree (owner or member, viewers included) |
| INSERT | `user_id = auth.uid()` AND role `owner`/`editor` on the list's tree |
| UPDATE | role `owner`/`editor` on the list's tree |
| DELETE | role `owner`/`editor` on the list's tree (iOS never hard-deletes) |

Soft delete: PATCH `deleted_at`. Pulls include tombstones (§5.6). Upserts deliberately **omit** `deleted_at`, so a stale upsert cannot revive an item a collaborator deleted (`ServicesSupabaseManager.swift:411-415`).

#### 2.2a Item rules, the history and pending ticks on `list_items` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `checked_by_id` | uuid | server-stamped on tick, NULL on untick | R |
| `tick_pending_by`, `tick_pending_at`, `tick_pending_name` | uuid, timestamptz, text ≤ 200 | all set or all null; never with `is_checked` | R |
| `removed_at`, `removed_by` | timestamptz, uuid | server-stamped when `deleted_at` is first set | R |
| `removed_kind` | text | `removed`, `cleared` or `not_added` | R |
| `purged_at` | timestamptz | set by the 30-day scrub | R |

**Rules on items.** Triggers `list_items_rules_insert`, `list_items_rules_tick`, `list_items_rules_remove` and `list_items_purged_frozen` (client writes only). A refused or pending write is **never an error**:

| What the client sends | What the server stores |
|---|---|
| An add (members-add off) | A `not_added` tombstone |
| A tick (approval on) | Pending: `is_checked` stays false |
| A refused tick, untick or cross-out | The old values are kept |
| A refused removal | `deleted_at` stays NULL; the row is returned |
| `deleted_at` NULL on a tombstone | Ignored |
| Any write to a purged row | Skipped |

Every accepted-but-changed write bumps `updated_at`, so the sender's next pull brings the stored state. The removal rule: an admin (the owner, or a delegated admin of the root or of the group) removes anything; a non-admin editor removes a ticked item when "members can clear" is on, and an unticked one only if they added it (`user_id`) and "members can delete their own" is on. The toggle table is DESIGN D32. Re-sending a tick or cross-out only renames `checked_by` / `crossed_out_by`, and only for someone who may tick the item.

**History.** Tombstones removed in the last 30 days and not scrubbed are the "Done and removed" history (§3.40). After 30 days (`removed_at`, else `deleted_at`) the hourly purge scrubs the row: it keeps `id`, `list_id`, `deleted_at`, `created_at`, `removed_at`, `removed_kind`, `sort_order`; `user_id` becomes the list's owner, `name` `''`, everything else NULL or its default, and `purged_at` is set. The tombstone stays.

**RLS.** DELETE becomes owner-only on a personal list (no membership on its root or its group). No app hard-deletes items.

### 2.3 `list_shares` (membership)

`public-schema.sql:833-843`; `20260927100200:14`; `20261018120000:52`.

| Column | Type | Constraint | iOS |
|---|---|---|---|
| `id` | uuid PK | default gen | R |
| `list_id` | uuid | NOT NULL FK `grocery_lists` CASCADE; UNIQUE(`list_id`, `user_id`) | W/R |
| `user_id` | uuid | NOT NULL FK `auth.users` CASCADE | W/R |
| `role` | text | NOT NULL default `'editor'`; CHECK in (`owner`, `editor`, `viewer`) | W/R |
| `display_name` | text | CHECK `char_length <= 200` | W/R |
| `joined_at` | timestamptz | NOT NULL default now() | R (ordering) |
| `alerts_muted` | bool | NOT NULL default false (writable only via RPC §3.7) | R |

- `REPLICA IDENTITY FULL` is set, but realtime DELETE events under RLS carry only the PK (`ServicesSharedListSyncEngine.swift:919-925`).
- The **owner also has a row**, with `role = 'owner'`. It is created by the client's owner bootstrap (§5.11) or by `accept_invite`. From `20261217120000` only the server's handover makes or unmakes an owner row (below).
- **Rows exist only on roots** (M5): a trip's memberships are on the trip, and give the same role on every stop and sub-stop (§2.1, §2.2). Trigger `list_shares_tree_root` (BEFORE INSERT/UPDATE OF `list_id`; SECURITY DEFINER; `20261107150000:284-299`) refuses a row for a stop, from anyone including the service role, with SQLSTATE `42501`, message **"Share the whole trip instead."** and `hint` `share_root` (PostgREST: 403 for a signed-in caller). It locks the list row `FOR SHARE`, so a concurrent move of that list into a tree is refused one way or the other (`shared`, §2.1). Unsharing the trip (one `DELETE list_shares?list_id=eq.<root>`) therefore cuts the whole tree. An older app lists its shared lists through `list_shares?user_id=eq.me`, so it sees a trip, never its stops.

RLS (`public-schema.sql:1784-1796`):

| Operation | Allowed when |
|---|---|
| SELECT | the caller is a member of the list (owner via their own owner row) |
| INSERT ("owner bootstrap") | `user_id = auth.uid()` AND `role = 'owner'` AND the caller owns the `grocery_lists` row |
| UPDATE | the caller holds the `owner` role |
| DELETE | the row is the caller's own (leave), or the caller is owner (remove) |

RLS is unchanged by `20261217120000`, so older owner apps keep their direct PATCH and DELETE (§5.12). Two guards on a **client's own** writes (current role `anon` or `authenticated`; the service role, definer RPCs and the cascades of a deletion are not checked), for what no app sends:
- `list_shares_write_guard` (BEFORE UPDATE OF `role`, `list_id`, `user_id`; invoker): a PATCH that makes or unmakes an `owner` row is refused with **`42501` "Only a transfer changes the owner"**, hint `owner_role`; one that moves a membership to another person or list with **`42501` "A membership can't move"**, hint `membership_fixed` (a stop's membership still gets `share_root` first). Role changes between `editor` and `viewer`, and `display_name`, are unchanged.
- `list_shares_keep_owner` (constraint trigger, AFTER DELETE, `DEFERRABLE INITIALLY DEFERRED`, queued only when a client deletes an `owner` row): at commit, a list that still has memberships but none for its owner (`grocery_lists.user_id`) is refused with **`42501` "The owner can't leave this way"**, hint `owner_leave` (PostgREST: 403). Stop Sharing (one DELETE of every row) passes. The owner leaves through §3.34.

**Membership authority** (`20261217120000`, the owner's rules of 17 December 2026). The list's **owner** (`grocery_lists.user_id` of the root; the "senior admin", usually its creator) and, on a trip, its **delegated admins** (§2.14) are its admins. A plain list has no delegated admins.

| Action | Owner | Delegated admin | Editor / viewer |
|---|---|---|---|
| Change a non-admin member's role (editor ↔ viewer) | Yes | Yes | No |
| Remove a non-admin member | Yes | Yes | No |
| Change an admin's role, remove an admin | Yes | No | No |
| Appoint or remove a delegated admin (§3.28) | Yes | Only step down | No |
| Transfer ownership (§3.35) | Yes | No | No |
| Leave (§3.34) | Yes, while someone else can take over | Yes | Yes |
| Invite, Stop Sharing, delete, shape the tree, pin/archive | Yes | No | No |

Promoting a viewer to admin makes them an editor for good: removing admin later leaves an editor. Delegated admins keep the AI planning powers (§2.14).

**Ownership** moves only through the server's handover: an explicit transfer (§3.35), the owner leaving (§3.34) or the owner's account being deleted (§3.11). In one transaction, under the list's lock:
- `grocery_lists.user_id` of the root and every stop and sub-stop (deleted ones too) becomes the new owner's, and `updated_at` moves on every one of them, so delta pulls and realtime bring the new owner;
- the new owner's membership becomes `owner`; the previous owner's becomes `editor` (a transfer) or goes (a leave or deletion), and any other `owner` row becomes `editor`;
- the new owner's delegated grant goes (the owner needs none; their "Always allow" stays); after a transfer of a trip the previous owner becomes a delegated admin from now (`granted_by` the new owner);
- every invite still usable is revoked (`revoked_at`): links named the previous owner, who no longer decides who joins; `accept_invite` answers "This invite has been revoked";
- one feed row: `owner_changed` (transfer) or `became_owner` (succession), §2.5;
- bills, settlements, recurring bills, tree shaping, RSVPs, mutes, push audiences and the AI trip state need no change: they read the stored owner or the membership role. Items keep their author (`list_items.user_id`, `added_by`); nothing else is rewritten. (An account's deletion then also clears its name and id from what the others keep, §3.11; a transfer or a leave doesn't.) The leaver's consent, votes, assignments and RSVP go as any leaver's (the AFTER DELETE triggers below).

**Succession** (the owner leaves or their account is deleted without a transfer): the delegated admin with the earliest grant (`trip_admins.granted_at`), else the member who joined first (`list_shares.joined_at`), among other members with active accounts; ties go to the lower user id. A viewer who takes over becomes the owner. With nobody to take over the owner can't leave (§3.34), and an account deletion takes the list with it as before.

AFTER DELETE triggers: `list_shares_release_assignments` (for a trip, in every list of the tree) and `list_shares_release_extras` (deletes the leaver's `list_rsvps`), and on a trip `list_shares_release_votes` (§2.13), `list_shares_release_trip_admin` (the leaver's delegated admin grant, §2.14) and `list_shares_release_trip_ai` (their AI draft votes and "Always allow" for the trip, §2.15). AFTER UPDATE trigger `list_shares_demote_trip_admin` (OF `role`, `user_id`, `list_id`, when the new role isn't `editor` or the row moved): an owner's downgrade to viewer takes the member's admin grant, and making them an editor again doesn't bring it back; a member made the owner by a handover loses the grant but keeps their "Always allow" (`20261217120000`).

### 2.4 `share_invites`

`public-schema.sql:947-964`; `20260926090100`; `20260927100400`; `20261011120000`.

| Column | Type | Constraint / default | iOS |
|---|---|---|---|
| `id` | uuid PK | | R |
| `list_id` | uuid | NOT NULL FK `grocery_lists` CASCADE | W/R |
| `invited_by` | uuid | NOT NULL FK `auth.users` (ON DELETE CASCADE since `20260926182918`) | W |
| `token` | text | UNIQUE; default `encode(gen_random_bytes(16),'hex')`; **always nulled by trigger** | W (raw token) |
| `token_hash` | text | NOT NULL, UNIQUE index; `sha256(trim(token))` hex | S |
| `role` | text | NOT NULL default `'editor'`; CHECK in (`editor`, `viewer`) | W/R |
| `expires_at` | timestamptz | NOT NULL; default `now() + 7 days`; **overridden** on client insert | W (ignored) / R |
| `used_by` | uuid | FK `auth.users` ON DELETE SET NULL | R (filter) |
| `used_at` | timestamptz | | — |
| `created_at` | timestamptz | default now() | R (order) |
| `revoked_at` | timestamptz | | W/R |
| `use_count` | int | NOT NULL default 0; CHECK `>= 0` | S |
| `max_uses` | int | NOT NULL default 1; CHECK `>= 1` | S |

Triggers:
- `share_invites_before_write` (BEFORE INSERT/UPDATE OF `token`, `max_uses`, `use_count`): clamps `max_uses`/`use_count`, computes `token_hash`, then **sets `token := NULL`**. Raises `Invite token is required` if an INSERT has no token (`public-schema.sql:468-489`).
- `share_invites_server_expiry` (BEFORE INSERT): for roles `anon`/`authenticated`, `expires_at := now() + 7 days` (`20260927100400:14-33`).
- `share_invites_tree_root` (BEFORE INSERT/UPDATE OF `list_id`; `20261107150000:300-301`): the same function as `list_shares_tree_root` (§2.3). An invite for a stop is refused with `42501` "Share the whole trip instead."; invites, like memberships, exist only on roots, so `accept_invite` and `preview_invite` need no change (an invite left on a list that later moved into a tree can't be used: both need the inviter's owner row on that list, which a stop can't have).

RLS (`public-schema.sql:1936-1948`): INSERT requires `invited_by = auth.uid()` and the caller to hold `list_shares` role `owner`. SELECT, UPDATE and DELETE require role `owner`.

An ownership handover (§2.3) revokes every invite still usable (`revoked_at` set; used, expired and already revoked ones are left as they are). The new owner creates new links; after a transfer the previous owner, an admin now, can't (RLS above).

#### 2.3a and 2.4a Memberships and invites in groups (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

- Rows may be on a group root or on a grouped list: on the group they cover every list in it, present and future; on a grouped list, that list only.
- The **membership authority** table gains a "Group admin" column, the same as "Delegated admin". Delegated admins exist on every top-level root that isn't in a group: trips, groups and plain shared lists (§3.28).
- A grouped list's admins are its group's.
- An owner can't leave or transfer one grouped list (23514 `in_group`).
- The handover moves the whole group: the group root, every grouped list (deleted ones too), the owner rows on lists with their own memberships, and the revocation of every usable invite on any of them.
- A root holds at most 50 memberships for new joins (§3.1).

### 2.5 `list_activity` (feed)

`public-schema.sql:785-795`; `20260927100200`; `20261017120000:66-70`.

| Column | Type | Constraint | iOS |
|---|---|---|---|
| `id` | uuid PK | | R |
| `list_id` | uuid | NOT NULL FK CASCADE | W/R |
| `user_id` | uuid | NOT NULL FK `auth.users` (CASCADE) | W/R |
| `user_name` | text | NOT NULL; CHECK `<= 200`; **overwritten by trigger** | W (ignored) / R |
| `action` | text | NOT NULL; CHECK in §7.6 | W/R |
| `item_name` | text | CHECK `<= 1000` | W/R |
| `item_emoji` | text | | W/R |
| `created_at` | timestamptz | default now() | R |
| `target_name` | text | CHECK `<= 200` | W/R |

- Trigger `list_activity_author_name` (BEFORE INSERT) replaces `user_name` for end users with `left(trim(profile.display_name), 60)`, or `'Someone'` (`20260927100200:24-38`).
- RLS: INSERT requires `user_id = auth.uid()` and the caller to be owner or member (viewers included). SELECT requires owner or member (`public-schema.sql:1754-1758`). Both ask `clearlist_tree_role(list_id) IS NOT NULL` since `20261107150000:165-168`, so a trip's members read and post the feed of every stop with their role on the trip (the same answers as before for lists outside a tree).
- Ownership actions (`20261217120000`), on the root, written only by the handover (§2.3): `owner_changed` (a transfer; `user_id` is the previous owner, `target_name` the new owner: "Olive made Ada the owner") and `became_owner` (a succession after the owner left or their account was deleted; `user_id` and `target_name` are the new owner: "Ada is now the owner"). When the owner leaves, their `left` row comes first, 1 ms earlier. `target_name` is the membership's `display_name`, else the profile's, else `Someone`. The trigger below refuses both from client roles with the same message. Older apps drop them.
- Trip admin actions (AI trips, `20261216150000`): `admin_added` and `admin_removed` on a trip's root, written only by `clearlist_set_trip_admin` (§3.28): `user_id` is who made the change (named from their profile), `target_name` the member (their membership's `display_name`, else their profile's, else `Someone`), `item_name` null. Trigger `list_activity_admin_actions` (BEFORE INSERT, only when the action is one of the two) refuses an insert of either by a client role with `42501` "Only the server records admin changes", so no member can post a fake one. Older apps drop actions they don't know (iOS `ServicesSharedListSyncEngine.swift:2171`, Android `Collaboration.kt:93`).

#### 2.5a New feed actions (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

- New column `item_count` (int, 1–100000).
- New actions: `cleared` (client-posted, one per bulk clear, with `item_count`), `restored`, `rules_changed` (`item_name` = the preset key: `everyday`, `chores`, `custom`, or `group` for a reset), `tick_confirmed`, `tick_rejected` and `history_emptied`. The last five are server-only; a client insert gets 42501.
- Trigger `list_activity_rules_gate` skips a non-admin's client rows for refused or pending actions (`added` with adding off; `checked` with approval on, or with ticking off unless the poster added a live item of that name; `unchecked` likewise; `cleared` with clearing off). The INSERT answers 2xx and stores nothing.
- A refused removal retracts the newest matching `deleted` row the client posted in the last 10 minutes.

### 2.6 `list_rsvps`

`20261019120000_collaboration_extras.sql:17-60`.

| Column | Type | Constraint |
|---|---|---|
| `list_id` | uuid | FK `grocery_lists` CASCADE; PK part |
| `user_id` | uuid | FK `auth.users` CASCADE; PK part |
| `status` | text | NOT NULL CHECK in (`going`, `maybe`, `not_going`) |
| `updated_at` | timestamptz | NOT NULL default now() |

`authenticated` has **SELECT only**, and only for the list's owner and members. Writes go only through `clearlist_set_rsvp` (§3.8). The table is **not** in the realtime publication. Its policy and RPC check membership on the list itself (unchanged by M5): RSVPs are the trip's, so members reply on the root; on a stop only its owner could, and only the owner reads it.

### 2.7 `clearlist_profiles`

`public-schema.sql:600-621`; `20260927100200:17-18`.

Columns:
- `id` uuid PK (FK `auth.users` CASCADE)
- `display_name` text (CHECK `<= 200`)
- `avatar_url`
- `default_list_type` (default `'grocery'`)
- `currency` (default `'GBP'`)
- `locale` (default `'en_GB'`)
- `has_completed_onboarding`, `receipt_ai_enabled`
- `tier` (default `'free'`), `tier_expires_at`
- `created_at`, `updated_at` (set by trigger)
- `notify_*` flags, `budget_alert_threshold`
- `email`
- `pay_monzo`, `pay_paypal`, `pay_revolut` (M8, `20261107170000`): text, nullable, lowercase payment handles with CHECKs `clearlist_profiles_pay_monzo_format` (`^[a-z0-9][a-z0-9-]{0,38}[a-z0-9]$`), `_pay_paypal_format` (`^[a-z0-9]{1,20}$`), `_pay_revolut_format` (`^[a-z0-9]{3,32}$`); §1.8

iOS reads and writes only `id`, `display_name` and `email` (§1.3, §1.4), and from M8 its own `pay_*` (§1.8).

RLS: SELECT is now **owner-only** (`20260926182918:51-54`); INSERT, UPDATE and DELETE are own-row only. **Other members' names must come from `list_shares.display_name`.**

### 2.8 Recipes (read-only for iOS, except imports)

**`recipes`** (`public-schema.sql:919-941`). iOS decodes `id`, `title`, `description`, `emoji`, `cuisine`, `servings`, `share_code`, `author_id`, `save_count`, `import_count` (`ServicesSupabaseManager.swift:91-110`). Other columns:
- `meal_type`, `prep_time_minutes`, `cook_time_minutes`
- `difficulty` (default `'medium'`)
- `is_public`, `source_url`, `estimated_calories`, `tags` text[]
- `deleted_at`, `created_at`, `updated_at`

`share_code` defaults to `upper(substring(gen_random_uuid()::text,1,8))` and is UNIQUE. RLS read: the author, or `is_public AND deleted_at IS NULL`.

**`recipe_ingredients`** (`:889-902`). iOS decodes `id`, `name`, `normalized_name`, `emoji`, `quantity` numeric(8,2), `unit`, `grocery_category` (default `'other'`), `is_optional`, `sort_order` (`ServicesSupabaseManager.swift:112-130`). `substitution_note` is not decoded. Read RLS follows the parent recipe.

**`recipe_imports`** (`:877-883`): `id`, `recipe_id` (FK CASCADE), `user_id` NOT NULL, `list_id` (FK SET NULL), `imported_at`. RLS is own rows. Trigger `trg_recipe_imports_increment` bumps `recipes.import_count`; it is invoker-rights, so it is a silent no-op for non-authors under RLS.

### 2.9 Server-only tables (no client access)

| Table | Purpose | Source |
|---|---|---|
| `clearlist_push_devices(token PK, user_id, environment, platform, updated_at)` | push targets; `platform` in (`apns`, `fcm`); APNs tokens match `^[0-9a-f]{64,200}$`; FCM tokens match `^[A-Za-z0-9_:-]{32,}$` with length ≤1024 | `20261018120000:16-22`, `20261027120000:12-17` |
| `clearlist_push_device_keys(token PK → clearlist_push_devices ON DELETE CASCADE, key bytea (32 bytes), created_at)` | each device's end-to-end push key (`docs/gdpr/PUSH_E2E.md`). RLS on, no policy, and no privilege even for the service role; written only by `clearlist_register_push_device`, read only by `clearlist_push_keys_for` (service role). Goes with its device: sign-out, a dead token, the 20-device cap, account deletion. | `20261218140000_push_e2e_keys` (applied 18 Dec 2026) |
| `clearlist_live_activities(id PK, user_id → auth.users ON DELETE CASCADE, device_token → clearlist_push_devices ON DELETE CASCADE ON UPDATE CASCADE, activity_token UNIQUE, kind, list_ids uuid[], created_at, expires_at; UNIQUE (device_token, kind))` (Live Activities, `20261220100000`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.1) | one row per device and kind (`shopping`): the lists its shopping Live Activity (iPhone) or ongoing shopping notice (Android) shows (1–20), the activity's APNs push token (iPhone, lowercase hex `^[0-9a-f]{64,200}$`) or NULL (Android), and an expiry at most 12 hours after `created_at` (CHECK). It goes with its device row (sign-out, a dead token, the 20-device cap), with the account (through `user_id` and the device), when the activity ends (§3.4a), when APNs calls its token dead, and lazily once expired. RLS on, only the restrictive active-account policy, no anon or authenticated privilege, in no realtime publication. Clients reach it only through §3.4a; the tokens are never returned, exported or logged. | `20261220100000_live_activities` (applied 20 Dec 2026) |
| `clearlist_join_codes(code_hash bytea PK, invite_id → share_invites ON DELETE CASCADE, created_by → auth.users ON DELETE CASCADE, created_at, expires_at)` and `clearlist_join_code_attempts(id PK, user_id → auth.users ON DELETE CASCADE, at)` (join codes, `20261220100100`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.6) | a join code's SHA-256 (never the code), at most 15 minutes (CHECK) and never past its invite's expiry, deleted when redeemed; and one row per redemption attempt, kept an hour (the rate limit). They go with the invite and the account, and expired rows are swept by every create and redeem. RLS on, only the restrictive active-account policy, no anon or authenticated privilege. Clients reach them only through §3.43–§3.44. | `20261220100100_join_codes` (applied 20 Dec 2026) |
| `clearlist_watch_settings(id PK = true, standalone bool DEFAULT false, updated_at)` (join codes, `20261220100100`, applied 20 Dec 2026) | one row: the server's switch for standalone watches. **Off** until the owner decides on child accounts (DESIGN §13 question 1); while off, §3.43–§3.44 refuse with `0A000 join_codes_off`. Set by the owner with SQL, never by an app. | `20261220100100_join_codes` (applied 20 Dec 2026) |
| `project_links(id PK, project_id → grocery_lists ON DELETE CASCADE, role, target_list_id → grocery_lists ON DELETE CASCADE, target_recipe_id → recipes ON DELETE CASCADE, created_by → auth.users ON DELETE SET NULL, created_at)` (projects, `20261223100000`, applied 25 December 2026) | what a project points to; exactly one target, one row per project, target and role. Read and written only through §14's RPCs, because a row carries a target's id | §14 |
| `project_links.recipe_share` (recipes and meals, `20261226100000`, applied 25 December 2026) | what the recipe's author lets the project's members read: null, `recipe` or `with_dietary` | §16.5 |
| `recipe_documents(recipe_id PK → recipes ON DELETE CASCADE, document text, revision, updated_at)` (`20261226100000`, applied 25 December 2026) | a recipe's structured document, exactly as its author's app wrote it (at most 1,000,000 bytes). Closed because it can hold dietary notes and `recipes` can be public | §16.3–§16.4 |
| `cooking_sessions(id PK, project_id → grocery_lists ON DELETE CASCADE, started_by → auth.users ON DELETE CASCADE, plan text, created_at, expires_at, ended_at)`, `cooking_cooks(session_id, position, user_id → auth.users ON DELETE SET NULL)`, `cooking_events(session_id, seq, id, kind, step, at, by_user → auth.users ON DELETE SET NULL, created_at)` (`20261226110000`, applied 25 December 2026) | cooking together: the plan, who cooks, and the taps. At most one live session a project; deleted a day after it ends | §16.6 |
| `clearlist_notification_prefs(user_id PK, items_given, items_collected, updated_at)` | a missing row means both on | `20261018120000:25-30` |
| `clearlist_list_notifications(list_id, actor_id, kind, sent_at)` | rate limit and cursor; `kind` in `collected`, `given`, `shopping`, `noted`, `bill` (and `pending`, `reviewed` since `20261219100100`, `progress` since `20261220100000`; applied 19 and 20 Dec 2026) | `20261018120000:34-40`, `20261107160000` (`bill`) |
| `clearlist_api_usage` | scan reservations, and the rate-limit rows of `link-preview`, the Apple services and `fx` (endpoint `link-preview`, `places`, `eta`, `weather`, `weather-history`, `fx`, and the AI trip planner's `trip-ai` (its Apple calls) and `trip-ai-generation` (one per generation attempt, §2.16); one row per Apple call, or one for a cache hit; one per `fx` request; no URL, query, position or trip content). No CHECK on `endpoint`. | `public-schema.sql:583-594`, `20261107170000` (`fx`) |
| `clearlist_apple_cache(key PK, value jsonb, expires_at)` | Apple's answers for the `places` and `weather` functions, shared by every account: no user id. Data keys are `places:v1:<ac\|geo>:`, `weather:v1:forecast:` or `weather:v1:day:` plus a 64-hex HMAC-SHA-256 of the request's parts (no query, coordinate or zone in the clear); eta answers are never stored here; `weather:v1:attribution:<lang>` is plain. `places:v1:quota` / `weather:v1:quota` are the breakers and `places:v1:refused` / `weather:v1:refused` the refused-key entries, each `{"until": epochMs}`. The `fx` function (§3.17) keeps two user-free keys: `fx:v1:latest` (`{date, rates, fetchedAt: epochMs}`, TTL 30 days, the put's maximum) and `fx:v1:pause` (its breaker, `{"until": epochMs}`). Key CHECK `^[a-z]+:v[0-9]+:[!-~]{1,180}$`, value at most 262144 bytes as text, NULL value = negative entry. Expiries are rounded up to the next 10 minutes. RLS on, only the restrictive active-account policy, no anon or authenticated privilege. | `20261107140000:140-150`, `20261107140100:179-205` |
| `clearlist_apple_budget(product, day, calls)` | Apple calls per UTC day by every account together, for the global budget: `product` is `maps` (places, eta) or `weatherkit` (weather, weather-history). No user. Rows older than 60 days are pruned. RLS on, only the restrictive active-account policy, no privilege for anon, authenticated or service_role (only the reservation writes it). | `20261107140100:31-41` |
| `clearlist_account_deletions` | deletion ledger | `20260926182918:3-14` |

Tree helpers (`20261107150000_trips.sql:111-142`), both SECURITY DEFINER with `search_path = ''`:
- **`clearlist_tree_role(p_list uuid) → text`**: the caller's role on the tree `p_list` belongs to: `'owner'` when the caller owns the list (a whole tree has one owner), else their `list_shares.role` on `COALESCE(root_list_id, id)`, else NULL (also for a list that doesn't exist, and for no caller). The `list_items` and `list_activity` policies call it per row. `EXECUTE` for `authenticated` and `service_role` (policies run as the caller); it answers only for `auth.uid()`, so it reveals nothing about anyone else. Apps don't need to call it.
- **`clearlist_list_role(p_list uuid, p_user uuid) → text`**: the same for any user; it doesn't look at `deleted_at`. **Service only** (`EXECUTE` for `service_role`; definer code runs it as the owner): the assignee and release triggers, `clearlist_prepare_list_notification` and M7's `clearlist_bill_list_role` call it, and clients can't probe others' memberships.

Service-only RPC: **`clearlist_reserve_link_preview(p_user uuid) → json`** (`20261107120000_item_links.sql:37-74`). `EXECUTE` is granted to `service_role` only, and `p_user` comes from the `link-preview` function's server-side user check (§3.14). It counts `clearlist_api_usage` rows with `endpoint = 'link-preview'` (no URL is stored) and allows at most 60 per rolling hour and 300 per rolling 24 hours per account. Each allowed call inserts one row. The scan allowance (§3.9) counts only `parse-receipt`, so these rows don't touch it. It returns:
```json
{"allowed":true,"reason":null,"retry_after":null}
{"allowed":false,"reason":"rate_limited","retry_after":1800}
{"allowed":false,"reason":"account_unavailable","retry_after":null}
```
`retry_after` is in seconds. A null `p_user` raises `Invalid link preview reservation` (ERRCODE 22023).

Service-only RPCs of the `places` and `weather` functions (§3.15, §3.16; `20261107140000_list_places_and_weather.sql`, replaced by `20261107140100_apple_call_budget.sql`). Each is SECURITY DEFINER with `search_path = ''`, and `EXECUTE` is granted to `service_role` only.
- **`clearlist_reserve_apple_call(p_user uuid, p_service text, p_cost integer DEFAULT 1) → json`** (`20261107140100:46-149`; it replaces the two-argument function, so a two-argument call means cost 1). `p_service` is `places`, `eta`, `weather`, `weather-history` or (since `20261216150000`, the AI trip planner's place searches and route matrices, counted apart from the account's own `places` and `eta` limits) `trip-ai`, and `p_cost` (the Apple calls the request will make, 0 for a cache hit) is 0-12; anything else, or a null `p_user`, raises `Invalid Apple service reservation` (22023). A request counts `max(p_cost, 1)` `clearlist_api_usage` rows with `endpoint = p_service`. Per account and service, rolling, in those rows:

  | service | a minute | an hour | a day |
  |---|---|---|---|
  | `places` | 30 | 240 | 1000 |
  | `eta` | 20 | 120 | 600 |
  | `weather` | 20 | 120 | 600 |
  | `weather-history` | 12 | 36 | 60 |
  | `trip-ai` (AI trips, `20261216150000`) | 60 | 120 | 240 |

  Over one: `rate_limited`, with `retry_after` when enough of the latest-freeing full window has aged out for this cost. Then, for `p_cost > 0` only, the product's global budget for the UTC day (`clearlist_apple_budget`, constants at the top of the function): `maps` (`places`, `eta`, `trip-ai`) 20,000 (80% of the Maps Server API's 25,000 a day) and `weatherkit` 12,900 (80% of WeatherKit's 500,000 a month over 31 days). Past it: `{"allowed":false,"reason":"budget_exhausted","retry_after":<seconds to the next UTC midnight>}`, for every account; a cache hit (cost 0) is never refused by it. A refusal records nothing. Replies are otherwise the three shapes of `clearlist_reserve_link_preview`.
- **`clearlist_apple_cache_get(p_keys text[]) → jsonb`** (`20261107140100:156-170`): at most 200 keys, else `Invalid cache keys` (22023). Returns `{"<key>": {"value": <value>, "ttl": <seconds left, at least 1>}, …}` for the unexpired keys only: a negative entry's value is `null`, and a miss is absent. The functions keep a hit in memory for at most its `ttl` and never more than 10 minutes.
- **`clearlist_apple_cache_put(p_entries jsonb) → void`** (`20261107140100:179-205`): `p_entries` is an array of at most 200 objects `{"key": text, "value": json | null, "ttl": seconds}`, else `Invalid cache entries` (22023). The TTL is clamped to 60 s…30 days (a missing one is 60 s), and the expiry, `now() +` that TTL, is rounded up to the next whole 10 minutes of the UTC epoch; a repeated key keeps its first entry; an existing key is replaced. A key that fails the CHECK fails the whole put. Each put deletes up to 200 expired rows.

Bill functions (`20261107160000_bills.sql`; §2.11), each SECURITY DEFINER with `search_path = ''`:
- **Caller-only helpers** (`EXECUTE` for `authenticated` and `service_role`; the bill policies call them per row, and each answers only for `auth.uid()`, false or NULL for ids that don't exist): `clearlist_bill_role(p_list) → text` (the caller's role on the list, through the trip's root; NULL when the list, its parent stop or its trip is deleted), `clearlist_manages_bill(p_bill) → bool`, `clearlist_edits_bill(p_bill) → bool` (an open bill the caller manages), `clearlist_can_join_bill(p_bill) → bool` (an open, live bill on a list the caller is on), `clearlist_can_claim(p_participant) → bool` (their own live place, or any on a bill they manage; open and live). Apps don't need to call them.
- **Internal** (`service_role` only, so nobody can probe another person's membership): `clearlist_bill_list_role(p_list, p_user) → text`, the one place a list maps to a role: M5's `clearlist_list_role` (§2.9 above), NULL when the list, its parent stop or its trip's root is deleted (the parent since `20261107160100`: a sub-stop restored under a stop that is still deleted shows no bills); `clearlist_bill_manager(p_bill, p_user) → bool`.
- **`clearlist_prepare_bill_notification(p_list uuid, p_bill uuid, p_actor uuid) → json`** (service only; list-notify's kind `bill`, §3.12). `{"status":"forbidden"}` unless the bill is live and on `p_list`, `p_actor` created it, is active and is still on the list; `{"status":"nothing"}` (nothing recorded) when it was already announced, is closed, has no live line, or no other member has a live place on it; `{"status":"wait","retry_after":s}` within 60 s of the actor's last bill announcement on that list (`clearlist_list_notifications` kind `bill`); otherwise it sets `bills.notified_at` (under the bill's row lock, so once per bill) and returns `{"status":"send","actor":"<display name or Someone>","list":{"name","emoji","type"},"bill":{"id":"<p_bill>","merchant":<text|null>,"source":"scan"|"manual"},"batches":[{"count":1,"names":[],"all_done":false,"note":null,"devices":[{"token","environment","platform"}…]}]}`. The devices are those of the bill's other live member places whose accounts are active, still on the list and haven't muted it (`list_shares.alerts_muted`, read on the trip's root for a stop); guests and former members have none. Null arguments raise `Invalid bill notification` (22023).
- **`clearlist_release_bills(p_user uuid) → integer`** (service only; delete-account, §3.11): needs a pending deletion (`clearlist_account_deletions.phase = 'apple_revoked'`), else `No authorized pending deletion` (42501). Returns the number of places released; a retry returns 0. Replaced by `20261107170000` (same signature and grants): it also tombstones the live **pending** settlements that name the person (payer, recipient or recorder; not declined), clears `bill_settlements.confirmed_by` naming them, clears the person's `pay_*` handles, takes them out of every `bill_recurrences` row as payer (the template pauses), removes their share from every template's `shares` (the template pauses: its parts no longer add up), and clears `created_by` / `last_modified_by` on templates.

Balances functions (`20261107170000_balances.sql`; §2.11, §2.12), SECURITY DEFINER with `search_path = ''` unless said:
- **`clearlist_reserve_fx_call(p_user uuid) → json`** (service only; the `fx` function, §3.17). Per account, rolling, in `clearlist_api_usage` rows with `endpoint = 'fx'`: **10 a minute, 60 an hour, 300 a day**; every validated request counts once, cache hits included. Replies are the three shapes of `clearlist_reserve_link_preview`: `{"allowed":true,"reason":null,"retry_after":null}`, `{"allowed":false,"reason":"rate_limited","retry_after":<seconds ≥ 1, when the latest-freeing full window's oldest needed row ages out>}`, `{"allowed":false,"reason":"account_unavailable","retry_after":null}` (pending deletion or no such user). A refusal records nothing; an allowed call inserts one row (`success` true). Concurrent requests of one account queue on an advisory lock. A null `p_user` raises `Invalid fx reservation` (22023). The scan allowance (§3.9) counts only `parse-receipt`.
- **Internal** (`service_role` only): `clearlist_recurrence_date(p_anchor date, p_repeats text, p_index integer) → date` (IMMUTABLE, not SECURITY DEFINER: `weekly` +7·index days, `biweekly` +14·index, else monthly `anchor + index months`, clamped to the month's end and always counted from the anchor); `clearlist_settlement_lists(p_root) → setof uuid` (the tree's **live** lists: each with its parent and root live, as `clearlist_bill_list_role` reads liveness); `clearlist_settlement_member(p_root, p_list, p_user) → bool` (on the list now, or, for a live list, holding a live member place on a live bill of the tree's live lists); `clearlist_settlement_guest(p_root, p_name) → bool` (a live guest place of that name, after NFC and lowercasing, on a live bill of the tree's live lists); and, plain IMMUTABLE SQL, `clearlist_settlement_party(p_user, p_guest) → text` (the party key: the id, or `g:` + the NFC-lowercased guest name), `clearlist_settlement_authority(p_paid, p_from, p_to, p_by) → uuid` (who confirms a settlement, §2.11) and `clearlist_settlement_counterpart(…) → uuid` (who hears its answer: the payer; a converted settle-up's recorder); `clearlist_answer_settlement(p_settlement uuid, p_confirm boolean) → json` (behind §3.20's two RPCs).
- **`clearlist_prepare_settlement_notification(p_list uuid, p_settlement uuid, p_actor uuid) → json`** (service only; list-notify's kind `settlement`, §3.12). `{"status":"forbidden"}` unless `p_settlement` is on `p_list` and `p_actor` is active, on the list, and its recorder or the one who confirms it (checked before the payment's rows are locked); `{"status":"nothing"}` when the actor has no step to announce now (pending: they recorded it and it's still live and pending; confirmed: they confirmed it through §3.20; declined: they declined it), it was announced already, or whoever would hear it isn't on the list or isn't active (nothing recorded); `{"status":"wait","retry_after":s}` within 60 s of the actor's last alert of that kind (pending, or answers) to the same person in the tree (read from the rows' marks, not `clearlist_list_notifications`); otherwise it sets `notified_at` (pending) or `answer_notified_at` (answers) on every row of the payment and returns `{"status":"send","actor":"<display name or Someone>","list":{"name","emoji","type"},"settlement":{"id":"<p_settlement>","event":"pending"|"confirmed"|"declined","amount_minor":<the group's: a converted one's paid_minor, else the rows' sum>,"currency":"<its currency>","converted":<bool>,"payer":<the payer's name when someone else recorded a pending one, else null>},"batches":[{"count":1,"names":[],"all_done":false,"note":null,"devices":[…]}]}`. The devices are the hearer's (pending: the one who confirms it; answers: the payer, or a converted settle-up's recorder), unless they muted the list (read on the trip's root). Null arguments raise `Invalid settlement notification` (22023).
- **Caller-only** (`EXECUTE` for `authenticated` and `service_role`): `clearlist_manages_recurrence(p_recurrence uuid) → bool` (the caller is the template's creator, its paying member or the list's owner, while on the list; false for ids that don't exist or deleted templates). The `bill_recurrences` UPDATE policy calls it; apps don't need to.
- **Client RPCs:** `clearlist_add_recurring_bill` (§3.18) and `clearlist_payment_links` (§1.8, §3.19).

Legacy tables still exist in production until Step B but are unused: `shared_lists`, `shared_list_*`, `shared_item_comments`, `household_members`, `purchase_*`, `budget_history`, `frequently_bought_together`, `item_variants`, `receipt_scan_log`, `recipe_saves`, and 5 views. **Do not use them.**

### 2.10 Client-side text and number bounds (`ServerBounds`, `ServicesSharedListItemMerge.swift:16-68`)

| Bound | Value | Applied to |
|---|---|---|
| `nameLength` | 1000 | `grocery_lists.name`, `list_items.name`, `list_activity.item_name` |
| `notesLength` | 10000 | `list_items.notes` |
| `displayNameLength` | 200 | `list_shares.display_name`, `list_activity.user_name`/`target_name`, `list_items.added_by`/`assignee_name`/`crossed_out_by`, `grocery_lists.event_place`, profile `display_name` upsert |
| `maxAmount` | 99,999,999.99 | `price`, `budget` (values below 0 clamp to 0; non-finite becomes null) |
| quantity | 0…100,000 | non-finite becomes 1 |
| instants | whole seconds, 1970…9999-12-31T23:59:59Z | `checked_at`, `due_at`, `crossed_out_at`, `event_at`, `event_end_at` |
| `linkLength` | 2048 | `list_items.link` (§2.2). A link that fails the link rules, or is longer, is dropped, never cut. The rules are in `docs/plans/designs/M1-links.md` §2. Android: `ServerBounds.link` (`core/common/…/ServerBounds.kt:31-48`, code point by code point, no regex), applied in `fitServerBounds` (`core/sync/…/ServerBoundsFitting.kt:15-16`) and both `SyncedItemFields.from` (`SyncedItemFields.kt:187, 216`); the link rules are `LinkUrl` (`core/common/…/LinkUrl.kt:12-212`). |
| `place` (M4) | field by field | `grocery_lists.place_*` (§2.1): the name trimmed, cut to 200 and trimmed again (empty → no place); the address on one line (lines split at `\n`/`\r`, trimmed, empty ones dropped, joined with ", "), cut to 500; latitude and longitude finite and in range (else no place), rounded to 6 decimals half away from zero, −0 → 0; the Maps ID (1–200 printable ASCII) and the zone (≤ 64, the `place_tz` pattern, checked by character) **dropped** when invalid, never cut. Idempotent. iOS `ServicesSharedListItemMerge.swift:86-159`; Android `ServerBounds.place`/`coordinate`/`address`/`mapsId`/`timeZoneId`, `core/common/…/ServerBounds.kt:97-158` |
| `eventEnd` (M4) | whole seconds | `event_end_at`: null without a start, before it, or more than 366 days after it (`MAX_EVENT_SPAN_SECONDS`); a kept end is unchanged. iOS `:161-174`; Android `ServerBounds.kt:161-176` |
| `bookingRefLength` (M5) | 200 | `list_items.booking_ref`: trimmed, runs of whitespace and line breaks become one space, C0/C1 controls removed, cut to 200 scalars at a grapheme, empty → nil (server CHECK `list_items_booking_ref_format`, §2.2) |
| `cost` / `maxMinor` (M5) | 0…1,000,000,000 + 3 ASCII letters | `cost_minor` + `currency`: nil unless both are set, the amount is in range and the code is 3 letters (uppercased); never cut (CHECKs `list_items_cost_range`, `_currency_format`, `_cost_pair`) |
| `duration` / `maxDurationMinutes` (M5) | 1…10,080 | `duration_minutes`, else nil (`list_items_duration_range`) |
| `dayDate` (M5) | `yyyy-MM-dd`, 1970…9999 | `day_date`: ASCII digits, a real Gregorian date, else nil (Ideas) (`list_items_day_date_range`) |
| `planTimes` (M5) | whole seconds | `start_at`, `end_at`, `duration_minutes`: end nil unless the start is set and `start ≤ end ≤ start + 604800`; duration nil when the end is set (the server's `list_items_plan_times`, §2.2) |
| `layout` (M5) | 1…32 ASCII lowercase letters | `grocery_lists.layout`, else nil (`grocery_lists_layout_format`) |
| `travelMode` (M5) | 1…16 ASCII lowercase letters | `list_items.travel_mode_to_next`, else nil (`list_items_travel_mode_format`) |
| `place` on items (M5) | as lists' (M4) | `list_items.place_*`, with the same rules as the list place above |
| `set_display_name` | 1–60 after trim | server and client |

Lengths are counted in **Unicode scalars**, matching Postgres `char_length`. Truncation happens at a grapheme (Character) boundary (`:55-67`). Bounds are applied before every push (`fitServerBounds`, `:72-96`; `crossedOutBy` is cut to 200 at `:102-103`, and `SyncedItemFields` cuts it again at `:169`; Android `core/sync/…/ServerBoundsFitting.kt:18` and `SyncedItemFields.kt:222`), so local data equals server data and the server never refuses a push.

**Bills (M7, design `docs/plans/designs/M7-bills.md` §1.7).** The same bounds apply to personal bills, so a bill behaves the same wherever it lives. Text is **cut** (`ServerBounds.text(_:limit:)`; an empty result is dropped); amounts and quantities are **clamped** in the editor, and the user sees the clamped value. Server CHECKs and guards in §2.11.

| Bound | Value | Applied to | Server |
|---|---|---|---|
| `billMerchantLength` | 200 | `bills.merchant` | `bills_merchant_length` (1–200) |
| `billLineNameLength` | 200 | `bill_lines.name` | `bill_lines_name_length` (1–200) |
| `billGuestNameLength` | 60 | `bill_participants.name` (guests), `bill_settlements.from_guest`/`to_guest` | `bill_participants_name_length`, `bill_settlements_*_guest_length` (1–60) |
| `billMaxMinor` | 1,000,000,000 | every amount (`*_minor`), the sum of a bill's live lines, and (M8) a bill's **gross total**: live lines + `service_minor` + `tip_minor` + `tax_minor` (not the discount or the printed total) | column CHECKs (0–10⁹; a settlement 1–10⁹); the sum: `bill_lines_guard`; the gross total: `bills_limits` and `bill_lines_limits` (`20261107170000`). All "The bill is too large to split" (`23514`) |
| `billMaxQuantity` | 999 | `bill_lines.quantity` (1–999) | column CHECK |
| `billMaxLines` / `billMaxPeople` | 300 / 50 | live lines / live participants per bill | `bill_lines_guard` / `bill_participants_guard` ("The bill has too many lines" / "…people") |

**Balances (M8, `20261107170000`).** Server bounds the apps check before sending (design §2.9, §5, §7):

| Field | Bound | Server |
|---|---|---|
| `bill_recurrences.name` | 1–200 after trim | `bill_recurrences_name_length` (the guard trims) |
| `bill_recurrences.amount_minor` | 1…10⁹ | `bill_recurrences_amount_range` |
| `bill_recurrences.payer_guest`, a share's `name` | 1–60 after trim | `bill_recurrences_payer_guest_length`; the guard ("Each guest needs a different name") |
| `bill_recurrences.shares` | 1–50 entries; weights 1–1000 (the editor offers 1–99); parts 0–720,720 adding up to 720,720; with a payer outside them at most 50 people; ≤ 16 KiB as text | the guard; `bill_recurrences_shares_size` |
| `bill_recurrences.anchor_date` | today (UTC) −62 … +366 days when set or changed; 2000-01-01…2999-12-31 always | the guard ("Choose a first date within a year"); `bill_recurrences_anchor_range` |
| `bill_settlements.paid_minor` / `paid_currency` / `fx_date` | 0…10⁹ / 3 letters A–Z / 1999-01-04…9999-12-31; all three or none, and only with `group_id` | `bill_settlements_paid_range`, `_paid_currency_format`, `_fx_date_range`, `_paid_shape` |
| `bill_settlements.amount_minor` | 1…10⁹ per row (unchanged); a bigger payment is chunked into rows of one `group_id` (at most 20) | column CHECK |
| `clearlist_profiles.pay_*` | the provider formats of §1.8 | `clearlist_profiles_pay_*_format` |

iOS: the constants and `ServerBounds.billText(_:limit:)` (trimmed, cut to the limit in scalars at a Character, trimmed again; empty → nil), `billAmount` (clamped to 0…10⁹) and `billQuantity` (clamped to 1…999) are `ServicesSharedListItemMerge.swift:86-114`. `BillDraft.bounded()` (`UtilitiesBillMath.swift`) applies them to a scanned or typed draft (also: a currency of 3 letters A-Z else GBP, a real `yyyy-MM-dd` date in 1970…9999 else none, at most 300 lines, a line without a name dropped); `BillRules` (`ServicesBillStore.swift`) applies them before every change on both stores, and refuses a sum of lines past 10⁹ (`tooLarge`) and more than 300 lines or 50 people.

### 2.11 Bills (M7, M9.9, M9.10)

`20261107160000_bills.sql`; `20261107200000_bill_extras.sql` (grocery splits, "I didn't have any"). Shared-list bills only: personal bills never reach the server (design §1.2). Money is **integer minor units** of the bill's ISO 4217 `currency`; a claim is integer **parts**, where one unit of a line is **720,720** parts (`lcm(1…16)`). Every row carries `list_id`, so the list's realtime channel filters on it (§4.2). Clients have `SELECT`, `INSERT` and `UPDATE` on the five tables (no `DELETE`: rows are soft-deleted with `deleted_at`, and a claim is withdrawn as `parts = 0`); anon has nothing. Each table has the restrictive active-account policy and one `BEFORE INSERT OR UPDATE` trigger, `<table>_guard` (SECURITY DEFINER, `search_path = ''`), which stamps the server-owned columns: **never send `created_by`, `created_at`, `updated_at`, `last_modified_by`, `closed_at`, `closed_by`, `notified_at`, `kind`, the children's `list_id`, or `bill_id` on claims** — whatever is sent is replaced. Refusals are SQLSTATE `23514` (HTTP 400) with the messages below, or `42501` (HTTP 403): RLS; "Not a member of this list" from a guard before any check that reads the bill, so refusals never reveal a bill's contents to someone off the list; then, still before any row lock, "Only the bill's managers change its lines" (a line insert) or "Only the bill's managers claim for someone else" (a claim insert for another place), where RLS would refuse the same write after the guard; and **"Reopen the bill to change it"** or **"The bill was deleted"** when a line, claim or place write finds the bill closed or deleted after waiting for its lock (a manager's close or delete committed while it waited; RLS had judged the bill open on the statement's snapshot). The apps treat every one of these as "drop, pull, explain" (§5.20): a closed-bill refusal is `42501`, never `23514`, so a claim refused this way never reads as "Someone already claimed the rest".

**Who may do what** (every policy asks one function, `clearlist_bill_list_role`, which reads M5's `clearlist_list_role`: a stop answers with the caller's role on its trip's root, and a deleted list, a stop of a deleted trip, or a sub-stop of a deleted stop answers NULL for everyone, its owner included):

| Actor | Read | Create a bill | Edit the bill, lines, people | Own claim | Others' claims | Join | Close, reopen, delete |
|---|---|---|---|---|---|---|---|
| list owner | ✓ | ✓ | ✓ (manager) | ✓ | ✓ | ✓ | ✓ |
| the bill's creator, or the member whose place pays it, **in any role (a viewer included)** | ✓ | owner or editor | ✓ (manager) | ✓ | ✓ | ✓ | ✓ |
| other editor | ✓ | ✓ | ✗ | ✓ | ✗ | ✓ | ✗ |
| other viewer | ✓ | ✗ | ✗ | ✓ | ✗ | ✓ | ✗ |
| not a member, list deleted, account being deleted, anon | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ | ✗ |
| anyone, on a closed bill | ✓ | – | only reopen or delete | ✗ | ✗ | ✗ | managers |

"I didn't have any" (M9.10): every actor who may claim for themselves may mark and unmark their own place; managers also mark and unmark guests' and former members' places, and unmark (never mark) another member's; on a closed bill nobody.

A bill's **managers** are its creator, the member whose place is the payer, and the list's owner (`list_shares.role = 'owner'` included), each only while still on the list. The list role doesn't matter for the creator or the payer: **a viewer whose place a manager makes the payer manages the bill** (edits it and its lines and people, claims for guests and others, closes, reopens and deletes it) until the payer changes, as does a creator later made a viewer (design §1.1, §1.4; `clearlist_bill_manager`). Guests have no account: only managers write their claims. A deleted bill has no managers, so it can't be undeleted or changed.

**`bills`**

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | app-supplied | W/R |
| `list_id` | uuid | NOT NULL FK `grocery_lists` CASCADE; fixed after insert | W (insert) / R |
| `created_by` | uuid | FK `auth.users` SET NULL; **the caller**, stamped | S/R |
| `source` | text | `scan` / `manual` / `expense` / `recurring` (default `manual`; M8 widened `bills_source_check`). A client can't write `recurring`: on insert it's stored as `manual`, and on update a bill's `recurring`-ness never changes (`bills_limits`) | W/R (never `recurring`) |
| `mode` | text | `one_paid` / `pay_at_table` (default `one_paid`) | W/R |
| `payer_participant_id` | uuid | no FK; NULL at insert whatever is sent; then a live participant **of this bill** ("The payer must be on the bill") | W (PATCH after the participants) / R |
| `currency` | text | NOT NULL `^[A-Z]{3}$` | W/R |
| `merchant` | text | 1–200 | W/R (only when set) |
| `bill_date` | date | 1970-01-01…9999-12-31 (`bills_bill_date_range`); `"yyyy-MM-dd"` | W/R (only when set) |
| `service_minor`, `tip_minor`, `tax_minor`, `discount_minor` | bigint | NOT NULL default 0; 0–10⁹. `tax_minor` is tax added on top; included VAT is not an extra | W/R |
| `service_split`, `tip_split`, `tax_split`, `discount_split` | text | `pro_rata` / `equal` (default `pro_rata`) | W/R |
| `receipt_total_minor` | bigint | 0–10⁹, null | W/R (only when set) |
| `receipt_id` | uuid | null; no FK (receipts stay on the devices: it's the scanner's receipt record id, lowercase). Partial UNIQUE (`list_id`, `receipt_id`) over live bills (`bills_one_per_receipt`, `WHERE receipt_id IS NOT NULL AND deleted_at IS NULL`); **fixed after insert** for every writer (`bills_receipt_fixed`) | W (a grocery split's insert only, design M9d §1.5) / R |
| `status` | text | `open` / `closed` (default `open`) | W/R |
| `closed_at`, `closed_by` | timestamptz, uuid | stamped when `status` changes (set on close, cleared on reopen); `closed_by` FK SET NULL | S/R |
| `notified_at` | timestamptz | set by `clearlist_prepare_bill_notification` only; the apps read it to decide whether to announce (§3.12) | S/R |
| `created_at`, `updated_at`, `last_modified_by` | | stamped (`last_modified_by` = the caller: echo suppression) | S/R |
| `deleted_at` | timestamptz | tombstone | W (soft delete) / R |
| `recurrence_id`, `recurrence_index` | uuid (FK `bill_recurrences` SET NULL), integer 0–100000 | M8. The template and occurrence a `recurring` bill was made for; UNIQUE (`recurrence_id`, `recurrence_index`) where set (`bills_recurrence_occurrence`). **Server-owned**: only `clearlist_add_recurring_bill` sets them (a client's are dropped on insert and kept on update) | S/R |

`bills_limits` (M8; fires after `bills_guard`, trigger names sort `bills_guard` < `bills_limits`) refuses a live bill whose live lines plus `service_minor`, `tip_minor` and `tax_minor` pass 10⁹ ("The bill is too large to split", `23514`), checked on insert, when an extra changes and when a deleted bill is restored; `bill_lines_limits` (after `bill_lines_guard`) refuses a live line that would take it past. Both run for the service role too. A stranger still gets `42501` "Not a member of this list" first, and a closed bill "Reopen the bill to change it".

`bills_guard`: on a **closed** bill an end user's write that changes any of `source`, `mode`, `payer_participant_id`, `currency`, `merchant`, `bill_date`, the four amounts and splits, or `receipt_total_minor` (without changing `status`) raises **"Reopen the bill to change it"** — the PATCH that soft-deletes a closed bill included: it may change only `deleted_at` (and the server-stamped columns), so a closed bill stays as it was closed, deleted or not. Reopening and editing in one PATCH is allowed (a reopen, then an edit). The payer row is locked `FOR SHARE` while it's checked. RLS: SELECT any member; INSERT owners and editors (`created_by` is checked after the stamp, so an omitted one passes); UPDATE managers.

**Grocery splits** (`20261107200000`, design M9d §1.6): a grocery split is an ordinary bill (`one_paid`, `source` `scan`, the scanner pays) whose insert carries `receipt_id`; no other bill sends it, and no PATCH or full row ever does. One live bill per receipt per list: a second insert with **another id** for the same (`list_id`, `receipt_id`) is `23505` (HTTP 409, `message` `duplicate key value violates unique constraint "bills_one_per_receipt"`), also under `resolution=ignore-duplicates`, whose conflict target is `id`; a retried insert of the **same id** is ignored as for any bill (`201 []`). A closed split still counts; a deleted one frees the receipt; another list (another stop of a trip included) may split the same receipt. `bills_receipt_fixed` (BEFORE UPDATE OF `receipt_id`) keeps the inserted value, so a PATCH or merge upsert that names `receipt_id` changes nothing (and on a closed bill isn't an edit), and a bill inserted without one never gains one. Someone who can't create bills on the list (a viewer, a stranger, an account being deleted) is refused by RLS (`42501`, HTTP 403) before the index is checked, so the refusal says nothing about which receipts were split.

**`bill_lines`**

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | | W/R |
| `bill_id` | uuid | NOT NULL FK `bills` CASCADE; fixed after insert | W (insert) / R |
| `list_id` | uuid | stamped from the bill | S/R |
| `name` | text | NOT NULL 1–200 | W/R |
| `quantity` | integer | 1–999, default 1 | W/R |
| `unit_price_minor` | bigint | 0–10⁹, null; display only | W/R (only when set) |
| `total_minor` | bigint | NOT NULL 0–10⁹; what the maths uses | W/R |
| `position` | integer | 0–10000, default 0 | W/R |
| `created_at`, `updated_at`, `last_modified_by`, `deleted_at` | | as `bills` | S/R, W (tombstone) |

`bill_lines_guard` refuses an insert by a member who doesn't manage the bill before any lock (`42501` "Only the bill's managers change its lines"), then locks the bill row (`FOR NO KEY UPDATE`: line edits and a close of one bill queue, while the foreign-key checks of new places, claims and settlements don't wait) and re-reads it: for an end user a bill closed or deleted meanwhile is `42501` "Reopen the bill to change it" / "The bill was deleted". For a live line it then refuses: the live lines adding up to more than 10⁹ ("The bill is too large to split"), a 301st live line ("The bill has too many lines"), and a `quantity` below what live participants have claimed ("More of this line is claimed than its quantity"; the editor says "Unclaim first"). RLS: SELECT any member; INSERT and UPDATE managers of an **open** bill.

**`bill_participants`**

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | | W/R |
| `bill_id` | uuid | NOT NULL FK CASCADE; fixed | W (insert) / R |
| `list_id` | uuid | stamped from the bill | S/R |
| `user_id` | uuid | FK `auth.users` SET NULL; a member's account, fixed after insert; UNIQUE (`bill_id`, `user_id`) (`bill_participants_one_per_member`: a second place for one member is `23505`, HTTP 409) | W (members) / R |
| `kind` | text | **stamped**: `member` (with `user_id`), `guest` (a name, no account), `former` (an account that was deleted: no `user_id`, no name). CHECK `bill_participants_kind_shape` | S/R |
| `name` | text | 1–60. A member's is **their profile display name** (trimmed, cut to 60; null without one) whatever is sent, and never changes; a guest's is the sent name, trimmed ("A guest needs a name"); a former member has none | W (guests) / R |
| `position` | integer | 0–10000 | W/R |
| `created_at`, `updated_at`, `last_modified_by`, `deleted_at` | | as `bills` | S/R, W (tombstone) |

`bill_participants_guard` refuses a member who isn't on the list ("Only members of the list can be on its bills"), a 51st live place ("The bill has too many people") and removing the payer's place ("Choose another payer first"). A place that comes back (`deleted_at` back to null: a member re-joining, a manager undoing a removal) passes the same checks as joining, and its claims on **every line, removed ones included**, are **cut to what nobody else claimed meanwhile** (removed places' claims don't count, so others may have taken those units; a removed line's other claims can't grow, so it can always be restored); the cut claims arrive as `bill_claims` UPDATEs. For an end user the guard re-reads the bill (without a lock): closed or deleted since the statement began is `42501` "Reopen the bill to change it" / "The bill was deleted". RLS: SELECT any member; INSERT a manager of an open bill (anyone on the list, or a guest), or a member adding **themselves** (`user_id = auth.uid()`) to an open bill; UPDATE the same (a member may update, leave or re-join only their own place).

**`bill_claims`**

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `line_id`, `participant_id` | uuid | PK (`line_id`, `participant_id`); FKs CASCADE; **fixed** (an UPDATE can't move a claim) | W/R |
| `bill_id`, `list_id` | uuid | stamped from the line | S/R |
| `parts` | integer | NOT NULL 0–719,999,280 (999 × 720720); 0 = no claim | W/R |
| `had_none` | boolean | NOT NULL default `false`; CHECK `NOT had_none OR parts = 0` (`bill_claims_had_none_no_parts`). `true` with `parts = 0` is a **mark** ("I didn't have any"); never send `null` (`23502`) | W (the mark op only) / R |
| `created_at`, `updated_at`, `last_modified_by` | | stamped | S/R |

`bill_claims_guard` refuses a line and place of different bills ("The claim is for another bill"), and an insert for someone else's place by a member who doesn't manage the bill (`42501` "Only the bill's managers claim for someone else"), before any lock. It then locks the **line** row `FOR UPDATE` and, for an end user, the bill `FOR SHARE`, which needs it open and live (`42501` "Reopen the bill to change it" / "The bill was deleted"): a claim and a close of its bill queue, so a claim queued behind a close is refused, and a close queued behind a claim waits for it. The lock order is line, then bill, as for a line edit. When the claim grows it refuses a removed line ("The line was removed") and live claims adding up past `quantity × 720720` (**"Someone already claimed the rest of this line"**). Two people taking the last unit at once queue on the line lock and the second is refused. Withdrawing or lowering a claim on an open bill always passes (the service role's writes, such as account deletion's, are never refused by these checks). RLS: SELECT any member; INSERT and UPDATE for **the place's own member** or a **manager**, on a live place of an open, live bill.

**Marks** (`20261107200000`, design M9d §2.2): a mark is the pair's claim row with `parts = 0, had_none = true`, written with the same upsert as a claim. `bill_claims_had_none` (BEFORE INSERT OR UPDATE, SECURITY DEFINER) fires **after** `bill_claims_guard` (name order), so every guard refusal above (not a member, a closed or deleted bill, someone else's place for a non-manager) comes first. It then: (1) **a claim wins**: any `parts > 0` sets `had_none` to false, whatever was sent, so a claim over a mark (from any app version) clears it, and a body with both is stored as a claim; (2) refuses an end user **setting** a mark (`had_none` true, on insert or where the stored row wasn't marked) on a place whose `user_id` is another account: `42501` (HTTP 403) **"Only they can say they had none"**, no hint. Who may mark: a person their own place; a bill's managers a **guest's** or a **former member's** place; nobody another member's, managers included. Unmarking (`had_none` false) is whoever may claim for the place (self or manager). Because only a mark being set is judged, a write that leaves `had_none` out keeps it: an older manager app's unclaim (`{parts: 0}`) of a member's marked row keeps the mark. A closed or deleted bill takes no marks and no unmarks (the guard's `42501` "Reopen the bill to change it" / "The bill was deleted"). Marks have no parts, so they never count in a line's capacity, the quantity check or a returning place's cut, and have no money effect on the server.

**`bill_settlements`** (M8 adds the UI, ten columns, a new guard body, a new UPDATE policy and two RPCs: `20261107170000`)

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | | W/R |
| `list_id` | uuid | NOT NULL FK CASCADE; the bill's list, or the trip's root for a trip-level settlement (M8) | W/R |
| `bill_id` | uuid | FK `bills` SET NULL; a bill on the same `list_id` | W/R |
| `from_user_id` / `from_guest`, `to_user_id` / `to_guest` | uuid / text | at most one of each pair (`bill_settlements_from_one`, `_to_one`); guest names 1–60, trimmed; neither = a former member (only after an account deletion) | W/R |
| `amount_minor` | bigint | 1–10⁹ | W/R |
| `currency` | text | `^[A-Z]{3}$` | W/R |
| `settled_at` | timestamptz | null; finite (`bill_settlements_settled_at_finite`) | W/R |
| `created_by` | uuid | the caller, stamped; FK SET NULL | S/R |
| `created_at`, `updated_at`, `last_modified_by`, `deleted_at` | | as `bills` | S/R, W (tombstone) |
| `group_id` | uuid, null | M8. The rows of one converted settle-up, or of one payment past 10⁹ in chunks (index `bill_settlements_group`) | W (insert) / R |
| `paid_minor`, `paid_currency`, `fx_date` | bigint 0–10⁹, `^[A-Z]{3}$`, date 1999-01-04…9999-12-31 | M8. A converted settle-up: what was paid, in which currency, at which day's ECB rates; **all three or none, and only with `group_id`** (`bill_settlements_paid_shape`) | W (insert, together) / R |
| `status` | text NOT NULL, default `confirmed` | M8, both sides agree (design §3.5, 13 November): `pending` (waits for the one who confirms it; **counts for nothing**) or `confirmed` (counts) (`bill_settlements_status_values`). Set by the guard at insert, changed only by §3.20's RPCs. A row from before the file reads `confirmed`. **Apps:** missing (an M7 server) → confirmed; any value they don't know → pending | S/R |
| `confirmed_at`, `confirmed_by` | timestamptz, uuid (FK `auth.users` SET NULL, index `bill_settlements_confirmed_by`) | when and by whom: the RPC's caller, or the recorder when it counted at once (null for rows from before the file); both null while pending (`bill_settlements_status_shape`) | S/R |
| `declined_at` | timestamptz | set with `deleted_at` (the same instant) when the one who confirms it declines it ("I haven't received it"); only on a pending, tombstoned row (`bill_settlements_status_shape`); final | S/R |
| `notified_at`, `answer_notified_at` | timestamptz | set by `clearlist_prepare_settlement_notification` (§3.12 kind `settlement`) on every row of the payment: its pending alert, its answer's alert | S/R |

**Who confirms a settlement** (`clearlist_settlement_authority`): its recipient (`to_user_id`); for a **converted settle-up** (paid fields set) the person who **didn't record it**, whichever way its rows go (the server can't check the rates and stores no direction). It is **confirmed at once** (`confirmed_by` = the recorder) when the recorder is that person, or that person can't confirm: a guest, a former member (a deleted account), an account being deleted. Otherwise **pending**: a payer's record of a payment to a member, an owner's or bill manager's record between members (or of a guest paying a member), every converted settle-up with another member, and (since the M8 review, 13 November, the conductor's decision) **a payment to someone who has left the list but still holds a place on one of its bills**, whoever records it: that place is what lets them be paid, so it lets them confirm it (§3.20). Apps: their optimistic `pending` for any member party other than the recorder now matches the server for such a person too.

`bill_settlements_guard` (replaced by `20261107170000`), at insert:
1. For an end user, before anything is read: an account being deleted or someone not on the list (a list or trip that doesn't exist or is deleted included) → **`42501` "Not a member of this list"**.
2. `created_by` = the caller, `created_at` = now; **`settled_at` = now when missing or more than a day ahead** (so `infinity` too), else kept; guest names trimmed.
3. **`23514` "A settlement is between two people on the list"** unless both sides name a party and they differ (the same account, or guest names equal after NFC and lowercasing, is one party), and each party is: a member **on the list now**, or a member who left but **holds a live place on a live bill of the list's tree** (the trip's root and every stop), or a **guest who holds a live place on a live bill of the tree** (NFC, any case). Only the tree's **live** lists count: a bill on a deleted stop (or on a stop or sub-stop under a deleted one, even brought back alone) makes no one a party. Former members (neither column set) can't be named. Applies to the service role too. **Guest names:** send them as typed; the server matches them after Unicode NFC and PostgreSQL's `lower()` (the hosted database's `C.UTF-8` collation). That differs from Swift's `lowercased()` and Kotlin's `lowercase(Locale.ROOT)` for a few letters, dotted capital `İ` (`lower('İPEK')` = `ipek`; the apps give `i̇pek`) and final sigma (`lower('ΟΔΟΣ')` = `οδοσ`; the apps give `οδος`), so two such spellings can be one guest on the server and two on a phone, or the reverse (BACKEND_REVIEW residual risk, 13 November).
4. With `bill_id`: the bill must exist on the same `list_id` ("A settlement is between two people on the list"), and **the settlement must be in the bill's currency (`23514` "A bill is settled in its own currency")**. A settlement for one bill sits on that bill's own list (a stop's for a stop's bill); a trip-level settlement names no bill and sits on the root. Trip balances count both.
5. A retried insert of an **id that's already there** (a lost reply) skips rules 6 and 8 and is ignored (`Prefer: resolution=ignore-duplicates`). Its status columns are stamped (rule 7) **before** that shortcut, so a retry that races another commit removing the old row is stored as the server decided, never with the values sent.
6. **A group is one payment**: every row of a `group_id` is written **in one request** (one POST, one transaction), by one recorder, in one tree, between the same two people, with the same paid fields; chunks (no paid fields) also in one direction and currency; a converted group is recorded by one of its two people; **at most 20 rows**. Otherwise **`23514` "A group is one payment between two people, recorded at once"** (a row joining a group an earlier request wrote, and a 21st row, included).
7. The status, as above. Whatever is sent for `status`, `confirmed_*`, `declined_at`, `notified_at`, `answer_notified_at` is replaced (the service role's `status` is kept).
8. **The same payment twice** (same payer and recipient — accounts, or guest names after NFC and lowercasing — currency and amount, anywhere on the tree's **live** lists: a row on a deleted stop, which nobody can answer or cancel, blocks nothing; rows of one group don't count against each other), under an advisory lock per (tree, **pair of people**, either direction), so two phones queue and the second sees the first:
   - a **live pending** one exists, whatever its age → **`23505` "This payment is waiting for you to confirm it"**, `hint` = that row's id, when the caller is the one who confirms it (don't add a record: confirm that one, §3.20); else **`23505` "This payment is waiting to be confirmed"**;
   - a **live confirmed** one was recorded or confirmed less than **5 minutes** ago (`COALESCE(confirmed_at, created_at)`) → **`23505` "This payment was already recorded"** (a backstop).

   These checks run before RLS, so a member who may not record a payment between others can get `23505` instead of `42501` for one that's already there. All `23505`s are HTTP 409.

After insert an end user's UPDATE changes **only `deleted_at`** (the rest, `settled_at`, the group fields and the status columns included, is kept); the status columns change only inside §3.20's RPCs (a transaction-local marker naming the payment). A row brought back (`deleted_at` → null) is checked as a new record: **both its people must still be parties** (rule 3: not a former member, not someone who left with no place left, not a guest whose place went; else `23514` "A settlement is between two people on the list"), **no row of its group may be declined** (else `23514` "A group is one payment between two people, recorded at once"), and a pending one against doubles (rule 8). A referential action is let through: when a bill is hard-deleted its settlements keep their amounts with `bill_id` null, and an account's Auth delete nulls its party columns. RLS: SELECT any member; INSERT a member who is a party, or the list's owner, or a manager of `bill_id` (M7's policy, unchanged); **UPDATE (policy "bill_settlements: cancel, undo or restore"), while on the list: a pending one only its recorder (`created_by`: cancel, and its undo); a confirmed one its recipient (`to_user_id`) or its confirmer (`confirmed_by`) (undo, restore), and the list's owner may undo a live one but never restore one (since the M8 review, the conductor's decision of 13 November: an owner who owes money could otherwise put back a payment its recipient took back), unless they're its recipient or confirmer; a declined one nobody.** The payer named by someone else's record can't erase it; the recipient declines a pending one through §3.20, never by PATCH. A refused PATCH matches nothing (`[]`).

**A group is taken back whole** (since the M8 review, 13 November; the deferred constraint trigger `bill_settlements_group_whole`): at the end of the transaction the rows of every group a write touched must be all deleted or all live, whoever wrote them. **Cancel, undo and restore a group with one `PATCH ?group_id=eq.<G>`** (or its rows one by one inside one transaction, which PostgREST can't send). A PATCH of **one row of a group** (`?id=eq.<row>`), a group PATCH that the policy lets the caller apply to only some rows (the recorder of a converted settle-up the other person confirmed: she received one of its rows, so the policy matches that row alone), and a group POSTed with a row already deleted are refused **at commit**: HTTP 400, `23514` "A group is one payment between two people, recorded at once", and nothing of the request is kept (the `return=representation` rows are never sent). Apps offer Undo/Restore of a group only to someone allowed on every row: its confirmer, the list's owner (undo of a live one), or, for chunks, their recipient.

**Account deletion** (§1.6, §3.11): `delete-account` calls `clearlist_release_bills` before the Auth delete. The person's places on other people's bills become `former` (no account, no name) with their claims, so everyone else's amounts don't change; their settlements keep the amount without naming them; every `created_by`, `closed_by` and `last_modified_by` naming them is cleared. Bills on lists they own go with those lists (`list_id` cascades). The foreign keys (`SET NULL`) and `bill_participants_guard` give the same result at the Auth delete without the RPC, except the bare `last_modified_by` ids. Since M8 the release also withdraws (tombstones, not declines) the **pending** settlements that name them as payer, recipient or recorder, clears `confirmed_by`, clears their payment handles and releases them from recurring templates (§2.9, §2.12); without it, the Auth delete still nulls a template's payer (which pauses it) and creator, but their id stays in a template's `shares` JSON (no foreign key; new bills skip it).

### 2.12 Recurring bill templates (`bill_recurrences`, M8)

`20261107170000_balances.sql`; design §7. A template makes a shared bill each week, fortnight or month: **the server makes each bill**, once, inside `clearlist_add_recurring_bill` (§3.18) when an owner's or editor's app asks. Shared lists only (the apps offer it on lists outside trips; the server doesn't refuse a stop). Clients have `SELECT`, `INSERT`, `UPDATE` (no `DELETE`: tombstone with `deleted_at`); anon nothing; the restrictive active-account policy; realtime (§4.7).

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | app-supplied | W/R |
| `list_id` | uuid | NOT NULL FK `grocery_lists` CASCADE; fixed | W (insert) / R |
| `created_by` | uuid | FK `auth.users` SET NULL; **the caller**, stamped; fixed | S/R |
| `name` | text | NOT NULL 1–200, trimmed by the guard; becomes each bill's `merchant` and line name | W/R |
| `currency` | text | `^[A-Z]{3}$` | W/R |
| `amount_minor` | bigint | 1–10⁹ | W/R |
| `repeats` | text | `weekly` / `biweekly` / `monthly` (`RecurringInterval`'s raw values) | W/R |
| `anchor_date` | date | the first bill's date; 2000-01-01…2999-12-31, and within today (UTC) −62…+366 days when set or changed ("Choose a first date within a year"); `"yyyy-MM-dd"` | W/R |
| `payer_user_id` / `payer_guest` | uuid (FK SET NULL) / text 1–60 | at most one (`bill_recurrences_payer_one`); one of them required while not paused ("Choose who pays it"); a member payer must be on the list ("The payer must be on the list"). Send both together, the other as `null` | W/R |
| `shares` | jsonb | an array of 1–50 `{"user_id":"<uuid>","weight":w,"parts":p}` or `{"name":"<guest>","weight":w,"parts":p}`; weights 1–1000, parts 0–720,720 (`QuickSplit.parts`), **adding up to exactly 720,720**; members on the list, each once; guest names 1–60 after trim, each once (NFC, any case); with a payer outside the shares at most 50 people. **Normalised by the guard**: ids lowercased, names trimmed, numbers as numbers, every other key dropped. Checked only when it changes | W/R |
| `paused` | boolean | default false | W/R |
| `next_index` | integer | 0–100000; **server-owned**: how many bills it has made; resuming moves it past the dates that passed while paused, and a list's return from the bin past all but the latest four due (§3.18) | S/R |
| `next_due` | date | **server-owned**: `clearlist_recurrence_date(anchor_date, repeats, next_index)`, recomputed on every write | S/R |
| `last_bill_id` | uuid | **server-owned**: the latest bill it made (no FK) | S/R |
| `created_at`, `updated_at`, `last_modified_by`, `deleted_at` | | as `bills` (`updated_at` by `clock_timestamp()`) | S/R, W (tombstone) |

`bill_recurrences_guard` (for end users; the service role and referential actions skip the checks): an insert by someone off the list or an account being deleted → `42501` "Not a member of this list" before anything is read; the 21st live template of a list's **tree** (a trip's root and its stops share 20; counted under a per-tree advisory lock, so two at once can't make 21; a retried id isn't counted against itself) → `23514` "A list can have at most 20 recurring bills"; then the checks above, each `23514`: "Choose a first date within a year", "Choose who shares it" (not an array, empty, more than 50), "The shares aren't valid" (an entry that isn't an object, a missing or non-integer `weight` or `parts`, a weight outside 1–1000, parts above 720,720, both or neither of `user_id` and `name`, a `user_id` that isn't a UUID), "Only members of the list can share it" (or the same member twice), "Each guest needs a different name" (empty, longer than 60, or repeated), "The shares must add up to the whole bill" (also on resuming a template whose parts no longer add up, after an account deletion took a share out), "Choose who pays it", "The payer must be on the list", "The bill has too many people" (shares plus a payer outside them past 50). A payer cleared by the service role or the Auth delete pauses the template. **Never sent** (the guard keeps or replaces them): `created_by`, `next_index`, `next_due`, `last_bill_id`, the timestamps, `last_modified_by`.

RLS: SELECT any member of the list; INSERT owners and editors (`created_by` checked after the stamp); UPDATE (edit, pause, resume, delete) the template's **managers**: its creator, its paying member (`payer_user_id`; a viewer included) and the list's owner, while on the list (`clearlist_manages_recurrence`). A deleted template has no managers.

### 2.13 `plan_votes` (M9.4, Ideas board voting)

`20261107190000_plan_votes.sql`. One row per (plan, member) on a **shared trip**: a member's 👍 on a plan in a stop's Ideas. Every member of the trip's root votes and reads, **viewers included**. Clients **read only** (`SELECT` for `authenticated`; no INSERT, UPDATE or DELETE; anon nothing) and write only through `clearlist_set_plan_vote` (§3.21). RLS: the restrictive active-account policy and `plan_votes: member read` = `clearlist_bill_role(list_id) IS NOT NULL` (the caller's role through the trip's root; NULL for a deleted list or trip, so their votes go dark for everyone, the owner included).

| Column | Type | Constraint | Apps |
|---|---|---|---|
| `id` | uuid PK | `gen_random_uuid()`, made by the server: a random key that names neither the plan nor the person | S/R |
| `item_id` | uuid | NOT NULL FK `list_items` CASCADE | S/R (sent as `p_item`) |
| `list_id` | uuid | NOT NULL FK `grocery_lists` CASCADE; the plan's list (the binding filters on it) | S/R (sent as `p_list`) |
| `user_id` | uuid | NOT NULL FK `auth.users` CASCADE; the voter, always the caller | S/R |
| `voted` | boolean | NOT NULL; `false` = vote taken back (an UPDATE, never a DELETE) | S/R (sent as `p_voted`) |
| `updated_at` | timestamptz | `clock_timestamp()` under the row lock: one row's stamps follow commit order; order rows by it | S/R |

`UNIQUE (item_id, user_id)` (`plan_votes_one_per_member`); indexes on `list_id` and `user_id`. **Clients never delete a vote.** The server deletes them only in its clean-ups: a member leaving or removed (`list_shares_release_votes`: their votes in every list of the tree; Stop Sharing deletes every membership, so every vote); a list leaving its trip (`grocery_lists_release_votes`: moved to the top level or into another trip; a move within the trip keeps them); a plan or list deleted for good, and an account deletion (cascades). A tombstoned plan, a plan moved to another stop (a copy plus a delete, §10 invariant 21) and a scheduled plan keep their votes, hidden; only Idea cards show them. Published for realtime with every column (§4.7).

### 2.14 Trip admins and the AI planning switch (server only; AI trips)

`20261216150000_trip_ai.sql` (part 1, AI trips plan batch B1a). Apps can't read or write these tables: RLS is on with only the restrictive active-account policy, and anon and authenticated hold no privilege (the service role has SELECT, INSERT, UPDATE, DELETE). Apps learn admin rights from §3.28's reply and from the trip AI state (§3.22: `adminIds`, `canManage`).

**Who is a trip admin.** The trip's owner (`grocery_lists.user_id` of the root) always, with no row; and every member holding a `trip_admins` row on the root while their `list_shares.role` there is `editor`. In both cases the account must be active (not being deleted) and the trip a live trip root (`layout = 'itinerary'`, no parent, not deleted). Admins get the AI planning powers (design §2): generate, decide on drafts, open and close polls. Since `20261217120000` they also change non-admin members' roles and remove non-admin members, through §3.32 and §3.33 only, and only the owner appoints or removes admins (an admin may step down, §3.28) or touches an admin (§2.3 "Membership authority"). Every policy on lists, plans, memberships and invites still reads owner / editor / viewer, so an admin edits plans as an editor and can't shape the tree, share, invite or delete the trip. Older apps see an admin as an editor.

`trip_admins` (one row per delegated admin of a trip root):

| Column | Type | Constraint |
|---|---|---|
| `trip_id` | uuid | NOT NULL FK `grocery_lists` CASCADE; the trip's root |
| `user_id` | uuid | NOT NULL FK `auth.users` CASCADE |
| `granted_by` | uuid | FK `auth.users` SET NULL: who appointed them |
| `granted_at` | timestamptz | NOT NULL default now() |

Primary key (`trip_id`, `user_id`); indexes on `user_id` and on `granted_by` (where set). Written only by §3.28. **No stale authority:** the grant is deleted when its holder leaves or is removed, on Stop Sharing (`list_shares_release_trip_admin`, §2.3), when the owner downgrades them to viewer (`list_shares_demote_trip_admin`, §2.3), when their account is deleted (cascade), and when the root stops being a trip root or changes owner outside a handover (`grocery_lists_release_trip_admins`, §2.1). A handover (§2.3) keeps the other grants, drops the new owner's, and after a transfer gives the previous owner one. Rejoining through an invite or being made an editor again never restores it. Deleting an account that appointed admins sets their grants' `granted_by` to null; the grants stay. A soft-deleted trip keeps its grants with its memberships; they count for nothing until it is restored.

`clearlist_trip_ai_settings` (the server's switch for AI generation; one row, which the operator changes with SQL, `supabase/ROLLOUT.md`):

| Column | Type | Constraint |
|---|---|---|
| `id` | boolean PK | default true; CHECK `id` (one row) |
| `generation` | text | NOT NULL default `'off'`; `off`, `beta` (only the accounts in `clearlist_trip_ai_beta_users`) or `on` |
| `policy_version` | integer | NOT NULL default 1; ≥ 1: the data-policy version consent is recorded under |
| `updated_at` | timestamptz | NOT NULL default now() |

`clearlist_trip_ai_beta_users(user_id uuid PK FK auth.users CASCADE, added_at timestamptz)`: who may generate while the switch is `beta`. The switch gates new generations only; reading drafts, voting and decisions keep working while it is `off`.

Internal helpers (SECURITY DEFINER, `search_path = ''`, `EXECUTE` for `service_role` only; apps never call them):
- `clearlist_trip_ai_generation_allowed(p_user uuid) → bool`: `generation = 'on'`, or `'beta'` and `p_user` is listed; false for a null user or a missing row.
- `clearlist_trip_ai_manager(p_trip uuid, p_user uuid) → bool`: the admin rule above.

### 2.15 AI trip drafts, polls, consents and runs (server only; AI trips)

`20261216150000_trip_ai.sql` (part 2, AI trips plan batch B1b). Four tables, none readable or writable by apps (RLS on with only the restrictive active-account policy, no anon or authenticated privilege; the service role has SELECT, INSERT, UPDATE, DELETE; nothing is published for realtime). Apps read them only through `clearlist_trip_ai_state` (§3.22) and change them through §3.23–§3.27 and the `trip-ai` Edge function. **Drafts never live in `list_items`**: an older app sees only plans an admin accepted, and no draft reaches a widget, the Watch, a reminder or a calendar export.

**Shared and local trips.** A trip is **shared** when its id is a live trip root (`layout = 'itinerary'`, no parent, not deleted) with at least one `list_shares` row; its drafts belong to the trip and every member reads them. It is **local** when its id is a live trip root with no memberships, or not a list on the server at all (a trip kept on the device, or one the server only has as a personal backup); its drafts belong to the account that asked for them, keyed by (account, trip id), so two accounts can use the same id without seeing each other's. Any other list (a stop, a sub-stop, a list that isn't a trip, a deleted list) is invalid for AI planning, for those on it. **An id the caller isn't on** (owner or member of its live tree: another account's trip, shared or not, its stop, a list, a deleted list, or nothing at all) is the caller's own local trip of that id: every answer is exactly the one for an id that doesn't exist, so ids can't be probed, and everything done under it (sessions, consent, drafts) is keyed by the caller and never reaches the trip that has that id, even if they later join it (F1 review L1).

- `trip_ai_suggestions` (one draft): `id`, `trip_id` (no FK: local trips aren't on the server), `run_id` (FK `trip_ai_runs` SET NULL), `mode` (`shared` | `local`), `owner_user_id` (local drafts only; FK `auth.users` CASCADE), `list_id` (the stop), `name` (1–200 code points), `reason` (≤ 500), both with no C0/C1 control character and no bidi or invisible format character (U+061C, U+200B, U+200E, U+200F, U+202A–U+202E, U+2060–U+2064, U+2066–U+206F, U+FEFF; the zero-width joiners emoji need are allowed), `category` (`food`, `culture`, `history`, `nature`, `shopping`, `nightlife`, `relaxation`), `day_date`, `start_at`, `end_at` (both or neither; `end_at` after `start_at` and at most 8 hours later; a timed draft has a `day_date`), `zone` (the stop's IANA zone, the `place_tz` format), the place columns of `list_items` with their CHECKs and completeness rule (`place_name`, `place_address`, `place_lat`, `place_lng`, `place_maps_id`, `place_tz`), `travel_minutes` (0–600), `travel_mode` (`walk`, `drive`, `transit`), `transport` (`walk`, `car`, `taxi`, `transit`: car and taxi both route as `drive`), `route_source` (`apple`), `route_checked_at`, `validation` (`current`, `needs_checking`, `stale`), `revision` (1–1000), `status` (`suggested`, `accepted`, `discarded`, `superseded`), `poll_open` (only on a suggested shared draft), `poll_revised_at`, `accepted_item_id` (set exactly when accepted), `decided_by` (FK SET NULL), `decided_at`, `created_at`, `updated_at`.
- `trip_ai_votes` (one opinion): primary key (`suggestion_id` FK CASCADE, `user_id` FK CASCADE), `revision` (the revision it was cast on: a vote on an older revision counts as none), `value` (`yes` | `no`), `updated_at` (`clock_timestamp()`).
- `trip_ai_consents` ("Always allow for this trip"): primary key (`trip_id`, `user_id` FK CASCADE, `mode` `shared` | `local`), `policy_version`, `granted_at`, `revoked_at`. Counts only unrevoked, given (or given again) in the last 12 months, under the current `policy_version` (§2.14) and for the trip's mode now: an account's local trip of an id and the shared trip of that id never share a consent, so a trip that becomes shared, or that the account joins, asks again (F1 review L1). "Allow once" lives on the run.
- `trip_ai_runs` (one planning session): `id`, `trip_id`, `user_id` (FK CASCADE), `mode`, `consent` (`once` | `always`), `policy_version`, `consent_expires_at`, `status` (`questions`, `generating`, `ready`, `failed`, `cancelled`, `expired`), `stage` (`model`, `places`, `schedule`, `publish`), `scope` and `preferences` (JSON objects; the preferences are the requester's own and appear in no reply), `replace_ids` (≤ 50), `snapshot_hash` (64 hex), `attempts` (0–2), `error_code`, `usage_id`, `model`, `input_tokens`, `output_tokens`, `apple_calls`, `created_at`, `updated_at` (the generation's heartbeat), `finished_at`. At most one `generating` run per shared trip (`trip_ai_runs_one_live_shared`) and per account on a local trip (`trip_ai_runs_one_live_local`).

Clean-ups: `list_shares_release_trip_ai` (AFTER DELETE ON `list_shares`, §2.3): leaving, removal and Stop Sharing take the member's votes on the trip's shared drafts and their consent row for the trip. Account deletion cascades through every `user_id` FK (votes, consents, runs, local drafts) and clears `decided_by`.

Internal functions (SECURITY DEFINER unless said, `search_path = ''`, `EXECUTE` for `service_role` only): `clearlist_trip_ai_mode(p_trip) → text` (`shared`, `local` or `invalid`, as above), `clearlist_trip_ai_access(p_user, p_trip, p_manage) → text` (the refusals of §3.22–§3.27 for any user; `shared` or `local`), `clearlist_trip_ai_state_for(p_user, p_trip) → json` (the state object of §3.22 for any user; the Edge function's replies), `clearlist_trip_ai_draft_access`, `clearlist_trip_ai_members`, `clearlist_trip_ai_suggestion_json`, `clearlist_trip_ai_run_json`, and `clearlist_utc_z(timestamptz) → text` (invoker, immutable: whole-second UTC `Z`).

### 2.16 AI trip planning: snapshots, sessions, quotas and runs (server only; AI trips)

`20261216150000_trip_ai.sql` (parts 3 and 4, AI trips plan batches B2a and B2b). The SQL the `trip-ai` Edge function (§3.30) calls; **not client contract**, documented here because the apps build the same snapshot for a local trip. Every function is SECURITY DEFINER (except where said), `search_path = ''`, `EXECUTE` for `service_role` only; `p_actor` is the account the Edge function authenticated, and each function checks that account's rights again itself. Refusals raise with `hint` = the Edge error code (`account_unavailable`, `forbidden`, `invalid_request`, `snapshot_required`, `snapshot_not_allowed`, `run_not_found`, `consent_required`, `scope_invalid`, `trip_incomplete`, `run_active`, `rate_limited`, `generation_unavailable`, `invalid_rows`, `too_many`, `conflict`, `trip_changed`) and, where the code has extras, `details` = a JSON object (`{"reason": …}`, `{"listIds": […]}`, `{"retryAfter": seconds}`, `{"conflicts": [{"suggestionId", "reason"}]}`).

**The snapshot** (`clearlist_trip_ai_snapshot(p_trip) → jsonb`, and the rules for the apps' `localSnapshot`). Canonical vectors: `ios/ClearlistTests/TripAISnapshotVectors.json` (the apps' tests read the same vectors; `trip-ai-runs.test.mjs` runs them against the SQL).
```json
{"nodes":[{"id":"<uuid>","parentId":null,"name":"Rome","zone":"Europe/Rome","startDate":"2027-03-01","endDate":"2027-03-04",
           "place":{"name":"Rome","address":null,"lat":41.9028,"lng":12.4964,"tz":"Europe/Rome"}}],
 "plans":[{"id":"<uuid>","listId":"<uuid>","name":"Colosseum","dayDate":"2027-03-02","startAt":"2027-03-02T09:00:00Z",
           "endAt":"2027-03-02T11:00:00Z","durationMinutes":null,"place":null,"travelMode":"walk","booked":false}]}
```
- `nodes`: the live root, its live stops and their live sub-stops (a node whose parent is deleted is left out), ordered by lowercase id. `name`: the first **200 Unicode scalars** (code points, not grapheme clusters: Swift `unicodeScalars.prefix(200)`, Kotlin by code point). `zone`: the node's own place zone, else its parent's, else the root's, else `null`; a zone counts only when the place is complete and the platform knows the name as a time zone (never the device's zone). `startDate` / `endDate`: the local dates (`YYYY-MM-DD`) of `event_at` and of `event_end_at` (else `event_at`) in that zone; `null` without a zone or `event_at`. `place`: `null`, or `name`, `address`, `lat`, `lng` and `tz` (the validated zone, else `null`); never `maps_id`.
- `plans`: the live plans of those lists, not crossed out unless ticked, ordered by lowercase id: `name` (≤ 1000), `dayDate`, `startAt` / `endAt` (whole-second UTC `Z`, rounded down; `endAt` only as stored, never computed from the duration), `durationMinutes`, `place` (as above), `travelMode` (`walk`, `drive` or `transit`, else `null`), `booked` (whether a booking reference exists, never its text).
- Nothing else: no notes, costs, links, assignees, attribution, members, other lists or other trips.
- `clearlist_trip_ai_hash(jsonb) → text` (invoker, immutable): SHA-256 of the snapshot's canonical `jsonb` text, lowercase hex. Notes, costs, links and assignees don't change it; any plan time, place, mode, booking flag, crossing out, deletion, or node name, place or date does.

**Functions** (the Edge op that calls each in brackets):
- `clearlist_trip_ai_prepare(p_actor, p_trip, p_local jsonb) → jsonb` [questions, generate, accept, edit]: an owner or admin (a local trip's own account); `{"mode","snapshot","hash","incomplete":[node ids without days, sorted],"consent":bool}`. `consent` (`clearlist_trip_ai_consent_live`): whether the actor's consent holds now, an unrevoked current-policy "Always allow" for the trip in its mode or an "Allow once" session of theirs on it that hasn't ended; a decision asks Apple only then (F1 review L2). A shared trip's snapshot is the server's (`p_local` refused: `snapshot_not_allowed`); a local trip's is `p_local`, the Edge function's validated upload (required: `snapshot_required`).
- `clearlist_trip_ai_open_run(p_actor, p_trip, p_consent 'once'|'always') → json` [consent]: needs generation allowed for the account (`generation_unavailable`) and no live generation on the trip (`run_active`); starts a session (a run in `questions`, consent for 30 minutes; the account's earlier questionnaires on the trip expire); `always` also stores "Always allow" (§2.15) under the current policy version. 20 sessions per account an hour (`rate_limited`). Returns the state (§3.22) with the new run.
- `clearlist_trip_ai_set_scope(p_actor, p_trip, p_run, p_scope jsonb, p_local jsonb) → json` [questions]: the caller's questionnaire (`run_not_found` for an unknown run or another trip's, `consent_required` for someone else's or an expired one, `run_active` while it generates); `p_scope` exactly `{"listIds": 1–10 distinct lowercase ids, "days": 1–7 distinct real YYYY-MM-DD}` (`scope_invalid`, reason `shape`); every stop in the snapshot (`unknown_stop`) with days (`trip_incomplete`, `listIds`), every day within the chosen stops' days (`day_outside`). Stored sorted. Returns the state.
- `clearlist_trip_ai_begin(p_actor, p_trip, p_run, p_preferences jsonb, p_replace uuid[] ≤ 50, p_snapshot_hash) → jsonb` [generate]: `{"allowed","reason","retry_after","run"}`. `allowed: true`: charged, `generating`, `attempts + 1` (a once session is extended to cover the run). Otherwise `reason`: `running` (already generating, no new charge), `ready`, `run_active`, `consent_required` (session over, or both attempts used), `generation_unavailable`, `rate_limited` / `budget_exhausted` with `retry_after` seconds. Generations whose heartbeat stopped are freed first.
- `clearlist_trip_ai_checkpoint(p_run, p_stage) → jsonb` [before each stage: `model`, `places`, `schedule`, `publish`]: `{"ok": true}` and the heartbeat written, or the run is ended here (refunded) and `{"ok": false, "code": cancelled | consent_revoked | forbidden | interrupted | run_not_found}`: the requester's account, their admin rights on a still-shared trip, the consent and a live heartbeat are all checked.
- `clearlist_trip_ai_publish(p_run, p_snapshot_hash, p_rows jsonb, p_usage jsonb) → jsonb` [after scheduling]: the publish checkpoint; on a shared trip a changed snapshot answers `{"ok": false, "code": "trip_changed"}` and changes nothing (the run stays generating for one reschedule); 0–16 rows, each with exactly `listId`, `name`, `category`, `zone`, `reason`, `travelMode`, `transport`, `validation` and the optional `dayDate`, `startAt`, `endAt`, `place` `{name, address, lat, lng, tz, mapsId}`, `travelMinutes`, `routeSource`, `routeCheckedAt`, on a stop and day of the scope (a shared trip's stop with its zone, the day one of that stop's own days; F1 review I3), a timed row starting on its day in its zone, every §2.15 CHECK holding (`invalid_rows`), at most 120 suggested drafts on the trip afterwards (`too_many`): all or nothing. Then the run's `replace_ids` that are still suggested drafts of the trip become `superseded`, the run is `ready`, and its usage is kept. `{"ok": true, "suggestionIds": […]}`.
- `clearlist_trip_ai_fail(p_run, p_code, p_usage) → boolean` [any failure]: `p_code` one of the run error codes (§3.22's `run.error`): `provider_unavailable`, `provider_timeout`, `provider_refused`, `provider_truncated`, `invalid_provider_response`, `no_candidates`, `trip_changed`, `cancelled`, `consent_revoked`, `forbidden`, `interrupted`, `deadline`, `too_many` (B3: publish found the trip full). Ends a generating run (`cancelled` for that code, else `failed`) and refunds it; true when this call ended it.
- `clearlist_trip_ai_cancel(p_actor, p_trip, p_run) → json` [cancel]: any owner or admin of the trip (a local trip's own account) ends a questionnaire or generation, another admin's included (refunded); an ended run is left as it is; `run_not_found` for another trip's run. Returns the state.
- `p_usage` (publish, fail): `null` or an object with only `model` (lowercase id), `inputTokens`, `outputTokens`, `latencyMs`, `appleCalls`; anything else is `invalid_request`. Nothing from the trip, the model's reply or Apple is ever stored with it.
- `clearlist_trip_ai_accept(p_actor, p_trip, p_items jsonb, p_snapshot_hash, p_local jsonb) → jsonb` [accept, B2b]: the owner or an admin (a local trip's own account) accepts `p_items`, 1–24 `{"suggestionId", "revision"}` (exactly those keys, lowercase ids, no repeat; else `invalid_request`), **all or nothing**. `p_snapshot_hash` (required) is the hash of the snapshot the Edge function validated against (`prepare`); `p_local` as for `prepare` (`snapshot_required` / `snapshot_not_allowed`). Under the trip lock (below), taken after the caller's membership and admin grant are locked `FOR SHARE` (so a downgrade, removal, leave or loss of admin waits for the accept or has committed before it), and with the caller's rights read again under both (a demotion that committed meanwhile is `42501`; F1 review L6), in this order: every draft must be the caller's to decide on this trip (a draft of this trip and mode; on a local trip their own), else `42501` `forbidden` "Not a member of this trip" for the whole call (an unknown id, another trip's draft, someone else's local draft); the drafts are locked `FOR UPDATE` in id order; each draft in the request's order is checked: another revision → `revision_changed`; already `accepted` at that revision → kept (its item id is answered again, nothing written); `discarded` or `superseded` → `not_suggested`; then the hard rules → `stop_gone`, `outside_stop`, `overlap` (with a plan, or with an earlier draft of the batch that passed). Any of these: `conflict` with `details` `{"conflicts": [{"suggestionId", "reason"}]}` in the request's order, and nothing changes. When every draft was already accepted, the answer writes nothing and skips the hash (a retried accept, or a second admin accepting the same drafts). Otherwise a hash that isn't the snapshot's now (a local trip: its upload's) is `trip_changed`, and nothing changes. Then, on a shared trip, **one new ordinary plan per draft** in the draft's stop: a new random id, `user_id` and `last_modified_by` the caller, `added_by` their profile name (so "Added by" names who accepted it), the draft's name, `day_date`, `start_at`, `end_at`, place columns and `travel_mode` as `travel_mode_to_next`, `quantity` 1, `unit` `each`, `category` `other`, `source` `manual`, `sort_order` after the stop's other live plans of that day; no other plan is touched (no reflow). On a local trip no plan is written: a fresh item id per draft, for the app to insert once. Each draft becomes `accepted` with that id, `decidedBy`, `decidedAt`, its poll closed and its votes kept. Returns `{"state": the state (§3.22), "acceptedItemIds": {"<suggestionId>": "<itemId>"}}` (every draft of the request).
- `clearlist_trip_ai_edit(p_actor, p_trip, p_suggestion, p_revision, p_changes jsonb, p_checks jsonb, p_snapshot_hash, p_local jsonb) → json` [edit, B2b]: the owner or an admin (local: its own account) changes a suggested draft seen at `p_revision`. `p_changes`: a non-empty object of only `name` (1–200 characters, no control, bidi or invisible format characters), `listId` (a stop of the trip), `travelMode` (`walk`, `drive`, `transit`) and the time group `dayDate`, `startAt`, `endAt`, sent **together or not at all** (`YYYY-MM-DD` and whole-second UTC `Z`, or `null`: all three null make an Idea, a day alone a day's Idea; times both or neither, end after start, at most 8 hours, a timed draft has a day); anything else `invalid_request`. `p_checks`: the Edge function's check of the new placement, `null` or exactly `{"validation": "current"|"needs_checking", "travelMinutes": 0–600|null, "routeSource": "apple"|null, "routeCheckedAt": Z|null}`. A **material** change (stop, day, times or mode actually different) is checked like an accepted draft under the trip lock (another revision or a decided draft: `conflict` with `revision_changed` / `not_suggested`; the hard rules: `conflict` with `stop_gone` / `outside_stop` / `overlap`; then the hash: `trip_changed`) and starts a new revision: votes on the old one stop counting, the poll closes, `pollRevisedAt` is set to now if it was open, the zone becomes the stop's, the transport follows the mode (`walk`, `transit`; `drive` keeps `car` or `taxi`, else `car`), and `validation` and the route come from `p_checks` (without them: `needs_checking`, no route). A **name-only** change keeps the revision, the poll and the votes, and takes no trip lock and no hash. Locks, as accept's: the caller's membership and grant (a shared trip), the trip lock when `p_changes` names the stop, day, times or mode, then the draft `FOR UPDATE`; the caller's rights are read again under them, and the new draft is built from the locked row, so a material edit never writes back a name another admin changed meanwhile (F1 review L6, L7). Returns the state. A retried material edit answers `revision_changed` (the apps refresh).
- `clearlist_trip_ai_drafts(p_actor, p_trip, p_ids uuid[]) → json` [accept, edit, B5b]: the drafts the Edge function checks before it commits a decision. `p_actor` must manage the trip (as `prepare`); `p_ids` 1–24 distinct ids (else `invalid_request`), every one the caller's to decide on this trip (else `42501` `forbidden` for the whole call, as accept). A JSON array in `p_ids`' order of `{"id", "revision", "status", "listId", "dayDate", "startAt", "endAt", "place": {"name", "address", "lat", "lng", "tz", "mapsId"} | null, "travelMode", "transport"}`; a draft whose stop is gone is included (it is `stop_gone`).
- **The hard rules** (`clearlist_trip_ai_conflict`, invoker; the Edge function's own checks must agree with them, and a test compares them on generated trips): `stop_gone`: the draft's stop is no node of the snapshot (deleted, or moved out of the trip). `outside_stop`: the draft has a day, but its stop has no zone the server knows or no days, or the day isn't one of them; or it is timed and doesn't start and end inside that local day in the stop's zone (ending exactly at local midnight is inside). `overlap`: it is timed and overlaps (half-open intervals: touching is fine) a plan of the trip on **any** stop, or an earlier draft of the batch. A plan's busy time runs from `startAt` to `endAt`, else `startAt + durationMinutes`, else `startAt` + 1 hour; a plan of 12 hours or more is a stay (a hotel, the day's base) and blocks nothing; a plan without `startAt` blocks nothing; plans crossed out and not ticked aren't in the snapshot. Travel between plans is the Edge function's check (`travel`, `checks_required`), not SQL's.
- **The trip lock** (`clearlist_trip_ai_lock_trip(p_trip) → jsonb`, internal): the trip's lists (root, stops, sub-stops, deleted ones too) `FOR UPDATE` in id order, then its plans (deleted ones too) `FOR UPDATE` in id order, then the snapshot read after the locks. Held to the end of the transaction, it makes every update of those plans wait, restoring a deleted plan included (F1 review L6), and every plan insert into the trip's lists and every stop added under them too (their foreign keys take `KEY SHARE` on the locked rows). Before it, accept and edit lock the caller's membership and grant `FOR SHARE` (`clearlist_trip_ai_lock_actor`), and after it read the caller's rights again (`clearlist_trip_ai_recheck`). Only accept and a material edit take it; no ordinary write does. PGlite tests prove the order and atomicity on one connection; concurrency needs a staging check before the beta (`supabase/ROLLOUT.md`, AI trip planning).
- Internal: `clearlist_trip_ai_consent_ok`, `clearlist_trip_ai_always`, `clearlist_trip_ai_consent_live`, `clearlist_trip_ai_end_run`, `clearlist_trip_ai_free_stale`, `clearlist_trip_ai_own_run`, `clearlist_trip_ai_lock_trip`, `clearlist_trip_ai_lock_actor`, `clearlist_trip_ai_recheck`, `clearlist_trip_ai_decision_snapshot`, `clearlist_trip_ai_own_drafts`, and the invokers `clearlist_trip_ai_count`, `clearlist_trip_ai_is_day`, `clearlist_trip_ai_conflict`.

**Quotas** (constants flagged for the owner), in `clearlist_api_usage` rows of endpoint `trip-ai-generation` (one per attempt: `PENDING` while it runs, kept when it publishes, refunded, i.e. `success = false` with the code, when it fails; a `PENDING` row older than 15 minutes is dead): per account 5 generations in a rolling 24 hours and 20 in the UTC calendar month (kept or running: a refunded or dead attempt gives the allowance back), 10 failed attempts in a rolling 24 hours (refunded or dead); per trip 8 in a rolling 24 hours (kept or running; anyone's; a local trip: the account's); everyone together **200 attempts per UTC day, whatever became of them** (`budget_exhausted` until midnight UTC). The daily cap bounds paid model calls: an attempt cancelled, revoked or failed after its model call was still paid for, so a refund gives the requester's allowance back but never the day's cap (F1 review M1). At most 2 attempts per session. The receipt allowance, the link-preview limit and the Apple services count only their own endpoints. The Edge function's model is `claude-haiku-5-5` (decided 22 December 2026; flagged for the owner).

**Retention** (constants flagged for the owner): `clearlist_trip_ai_cleanup() → jsonb`, scheduled daily at 03:45 UTC as `cleanup-trip-ai`: questionnaires past their consent expire; generations whose heartbeat stopped fail as `interrupted` (refunded); runs go 30 days after they end; discarded and superseded drafts 30 days after; local drafts 30 days after they were made; accepted drafts 90 days after the decision; a shared trip's drafts and runs once the trip no longer exists; a shared trip's drafts 30 days after their last change once the trip isn't shared any more (Stop Sharing, deleted, no longer a trip root: nobody can see them); revoked consents after 30 days; any "Always allow" 12 months after it was given, unless given again (it stops counting at 12 months, before the clean-up runs). Votes go with their drafts. Outside the job, an admin's "Always allow" for a trip goes when they stop managing it: downgraded from editor, their membership row moved, their admin rights removed (§3.28), or the trip's owner or shape changing (F1 review L5).

---

## 3. RPCs and Edge functions

All RPCs are called as `POST /rest/v1/rpc/<name>` with the standard headers (§0.1). Zero-argument RPCs are sent the body `{}`.

PostgREST error mapping:
- `RAISE EXCEPTION` with no ERRCODE: 400, message is the exception text.
- ERRCODE `42501`: 403 for an authenticated caller.
- ERRCODE `22023`: 400.
- ERRCODE `23514` (check violation): 400 with `code`, `message` and `hint`. A tree refusal has a message starting `clearlist_tree: ` and one of the hints in §2.1; an AI trip refusal starts `clearlist_trip_ai: ` and carries one of the hints listed before §3.22; any other 23514 is a CHECK naming its constraint.

iOS recognises the account-deletion state by HTTP 403 with message `"Account unavailable"` (`ServicesSupabaseManager.swift:477-478,485`).

### 3.1 `accept_invite(p_token text) → json`

Latest definition: `20260927100300_accept_invite_requires_sharing_owner.sql:17-146`. Granted to `authenticated` and `service_role` only.

Request: `{"p_token":"<raw token>"}` (`ServicesSupabaseManager.swift:991-998`).

Server steps, in order:
1. If the account is being deleted, return `{"error":"Account unavailable"}`.
2. If there is no user, return `{"error":"Sign in to join a shared list"}`.
3. If the token is null or blank, return `{"error":"This invite link is not valid"}`.
4. Look up `token_hash = sha256(trim(p_token))` with `FOR UPDATE`. Not found: `"This invite link is not valid"`.
5. If `expires_at <= now()`: `"This invite has expired"`.
6. If `revoked_at` is set: `"This invite has been revoked"`.
7. If `use_count >= max_uses`: `"This invite has already been used"`.
8. If the list is missing or `deleted_at` is set: `"This list no longer exists"`.
9. If `list.user_id <> invited_by`, or the inviter's `list_shares` owner row is missing: `"This list is no longer shared"`.
10. If the caller is the owner or already a member, return success with `"already_member": true` and their existing role. Nothing is consumed.
11. Otherwise:
    - insert the owner row (no-op if it exists);
    - insert the caller's row with `role = invite.role` and `display_name = COALESCE(profile name, 'Collaborator')`;
    - consume the invite atomically, rolling back the membership with `"already been used"` if that fails;
    - insert `list_activity(action='joined', user_name=COALESCE(name,'Someone'))`.

Success shape (HTTP 200):
```json
{"success":true,"already_member":false,"role":"editor|viewer|owner",
 "list_id":"<uuid>","list_name":"…","list_emoji":"…","list_type":"…",
 "accent_color_hex":"#…","budget":12.5|null,"owner_id":"<uuid>"}
```
Errors also return HTTP 200 with `{"error":"<one of the strings above>"}`. iOS decodes all fields as optional (`ServicesSupabaseManager.swift:263-284`) and treats anything other than `success == true` with a valid `list_id` as a failure (`ServicesSharedListSyncEngine.swift:466-473`). The response has no `event_at`/`event_place`; those arrive with the first pull.

### 3.2 `preview_invite(p_token text) → json`

Not called by iOS. It is anon-callable (`20260925210552`), and the latest definition is in `20260927100300:148-200`. It runs the same validation chain as `accept_invite` steps 3–9 (without the account check) and returns:
```json
{"list_name":"…","list_emoji":"…","role":"editor|viewer","inviter_name":"<name>|A ClearList user","item_count":<live items>}
```
or `{"error":"…"}`. It works with only the anon key (`Authorization: Bearer <anon>`).

**Join codes (`20261220100100`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.6).** The body moves into `clearlist_accept_invite_row(p_invite uuid, p_user uuid)`, which no role may call; `accept_invite` keeps its signature, security, grants and every reply (steps 1–3 and the token lookup stay in it). A redeemed join code (§3.44) runs the same steps 4–11 for its invite.

**Groups and the member cap (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).** Both `accept_invite` success replies (new member and `already_member`) gain `"layout"` (the root's: `null`, `"itinerary"` or `"group"`). A new join is refused once the root holds 50 memberships, the owner's row included (nobody already on it is affected): `{"error":"This list already has 50 members"}` or, for a group, `{"error":"This group already has 50 members"}`. The `preview_invite` reply gains `"layout"` and `"list_count"`: a group's live lists, `null` for anything else.

### 3.3 `set_display_name(p_name text) → void`

See §1.4.

### 3.4 Push device registration

> The three-argument function (`20261027120000_android_push_devices`) and `list-notify`'s FCM sender (`fcm.ts`) are in
> ClearList PR #3 (branch `claude/trusting-carson-0rj9kp`), not on `main` as of 2026-10-29; `docs/PUSH_SETUP.md` §0.

- **`clearlist_register_push_device(p_token text, p_environment text, p_platform text DEFAULT 'apns', p_key text DEFAULT NULL) → void`** (`20261218140000_push_e2e_keys`, replacing the three-argument one of `20261027120000:22-50`; the iOS 2-argument and Android 3-argument calls resolve to it unchanged).
  - **`p_key` (end-to-end push, `docs/gdpr/PUSH_E2E.md` §4):** the device's push key, standard base64 (RFC 4648 §4, with padding) of 32 random bytes: 44 characters, the 43rd one of `AEIMQUYcgkosw048`, then `=`. Not all zero. The server seals this device's alerts with it from then on.
    - **Every registration must send it.** A call without `p_key` deletes the stored key, and the device then gets plaintext (or, once `PUSH_LEGACY_PLAINTEXT=off`, the generic text).
    - Sending the same key again changes nothing; sending a new one replaces it (rotation).
    - A malformed key refuses the whole call with `Invalid push key` (22023); the key is never echoed and nothing is written.
    - The call returns nothing: no client can read a key back.
    - **Fallback:** on HTTP 404 `PGRST202` (a server before `20261218140000`), call once more without `p_key`.
    - iOS sends `{"p_token","p_environment","p_key"}`; Android sends `{"p_token","p_environment":"production","p_platform":"fcm","p_key"}`.
  - iOS sends `{"p_token":"<64+ lowercase hex>","p_environment":"sandbox"|"production"}` (`ServicesSupabaseManager.swift:761-764`). `sandbox` is used for DEBUG builds, `production` otherwise (`ServicesListAlerts.swift:145-151`). The hex is computed by `ServicesListAlerts.swift:140-142`.
  - **Android must send** `{"p_token":"<FCM registration token, unchanged>","p_environment":"production","p_platform":"fcm"}`. `p_environment` is required and must be `production` or `sandbox` even for FCM.
  - Validation failure raises `Invalid push device` (22023). The token row moves to the latest registering account. At most 20 devices are kept per account; the least recently seen are removed.
  - iOS re-sends the token on every launch, whenever iOS hands over a token (`ServicesListAlerts.swift:135-138,153-156`, `ContentView.swift:112`).
- **`clearlist_unregister_push_device(p_token text) → void`** (`20261027120000:52-58`): `{"p_token":"…"}`. FCM tokens match exactly; APNs tokens match case-insensitively. It only deletes the caller's own rows.

### 3.4a Live Activity registration (Live Activities, `20261220100000`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.1, §10.2)

Both functions are SECURITY DEFINER with `search_path = ''`, `EXECUTE` for `authenticated` only. They store what list-notify's kind `progress` (§3.12) needs to update a shopping Live Activity (iPhone) or ongoing shopping notice (Android) with counts from other members' ticks. The table is `clearlist_live_activities` (§2.9).

- **`clearlist_register_live_activity(p_device_token text, p_kind text, p_lists uuid[], p_activity_token text DEFAULT NULL) → void`.**
  - **iOS** sends `{"p_device_token":"<the APNs device token, lowercase hex, as §3.4>","p_kind":"shopping","p_lists":["<uuid>",…],"p_activity_token":"<lowercase hex of Activity.pushToken>"}` on every token update of a shopping Live Activity whose lists include a shared one. `p_lists` holds the shared lists only, 1–20 of them.
  - **Android** sends the FCM token as `p_device_token` and leaves out `p_activity_token`, when its ongoing shopping notice starts on a shared list.
  - The device must be one the caller registered (§3.4); an APNs device token matches in any case, an FCM token exactly. Duplicate list ids are folded. One row per device and kind: each call replaces it and restarts its **12 hours**. An activity token held by another row moves to this one. The caller's expired rows go, and beyond **5 rows** per account the oldest go.
  - **Errors:**
    - 42501 `NOT_AUTHENTICATED` (no session, or an account being deleted);
    - 22023 `Invalid live activity` (the kind isn't `shopping`; the lists are null, empty, more than 20 or hold a null; an iPhone device without a well-formed activity token; an Android device with one);
    - 22023 `Unknown push device` (register the device first, §3.4);
    - 42501 `forbidden` (no role on a list, or a list that is deleted or doesn't exist).
  - **Clients** ignore every failure: the activity still runs, without remote updates. A server without the migration answers 404 `PGRST202`; ignore it too.
- **`clearlist_end_live_activity(p_device_token text, p_kind text) → void`.** `{"p_device_token":"…","p_kind":"shopping"}`.
  - Called when the activity or notice ends, and before sign-out (`clearlist_unregister_push_device` also removes the device's rows).
  - It is idempotent and only deletes the caller's own row.

### 3.5 `clearlist_notification_prefs() → json`

Request body `{}`. Returns `{"itemsGiven":bool,"itemsCollected":bool}`, both defaulting to true (`20261018120000:88-101`; `ServicesSupabaseManager.swift:771-775`; model `ServicesListAlerts.swift:21-26`).

### 3.6 `clearlist_set_notification_prefs(p_items_given bool, p_items_collected bool) → json`

Request `{"p_items_given":true,"p_items_collected":false}`. Returns the same object as §3.5 (`20261018120000:103-122`; `ServicesSupabaseManager.swift:777-781`). Settings UI labels: "Items Given to Me" (`itemsGiven`) and "Items Others Collect" (`itemsCollected`) (`ViewsComponentsListAlertsSection.swift:38-39`).

### 3.7 `clearlist_set_list_muted(p_list uuid, p_muted bool) → boolean`

Request `{"p_list":"<lowercase uuid>","p_muted":true}`. Sets `list_shares.alerts_muted` on the caller's own row and returns whether a row matched (`20261018120000:124-140`; `ServicesSupabaseManager.swift:799-802`). **Trips:** memberships exist only on the root, and list-notify reads mutes on the root for every stop (§3.12). Since `20261107160100`, `p_list` may be any list of the tree: the server resolves it to `COALESCE(root_list_id, id)` and sets the caller's row on the trip's root, so muting from a stop or sub-stop mutes the whole trip, and the state is read from the root's member rows. A list outside a tree is its own root, so every other call answers as before. Whoever isn't on the trip (by a stop's id or the root's), and an id that isn't a list, still gets `false`, and no row changes. Errors are unchanged: 42501 `NOT_AUTHENTICATED` or `Account unavailable`; 22023 `Invalid mute` for a null argument. Before that file, a stop's id matched no row and returned `false`, so a build that targets older servers sends the root's id (`channelRoot`). iOS then refreshes members to read `alerts_muted` (`ViewsListDetailView.swift:1420-1432`).

**Groups (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).** To mute a group, pass the group's id. For a grouped list, a person counts as muted if their row on the list or on its group is muted.

### 3.8 `clearlist_set_rsvp(p_list uuid, p_status text|null) → void`

Request `{"p_list":"<lowercase uuid>","p_status":"going"|"maybe"|"not_going"|null}`. `null` deletes the caller's reply (`20261019120000:39-62`; `ServicesSupabaseManager.swift:793-796`).

Errors:
- `Invalid reply` (22023)
- `Not a member of this list` (42501). It checks the list itself, so a trip's members reply on the trip; on a stop they get this error.

Reading replies: see §5.14.

### 3.9 `clearlist_scan_balance() → json`

Request `{}`. Returns:
```json
{"freeScansRemaining":3,"freeScansPerMonth":4,"resetsAt":"2026-11-01T00:00:00Z"}
```
(`20261016120000:109-128`; `ServicesSupabaseManager.swift:752-756`; decoder `ServicesScanAllowance.swift:16-52`, which accepts either an object or a one-element array.)

The allowance is **4 successful AI scans per calendar month (UTC)**. `resetsAt` is the first instant of the next UTC month. A reservation still PENDING after 15 minutes stops counting. Raises `NOT_AUTHENTICATED` or `Account unavailable` (both 42501).

### 3.10 Edge function `parse-receipt`

`supabase/functions/parse-receipt/*`; `verify_jwt = true`.

Request (`ServicesSupabaseManager.swift:730-734`; timeout **90 s**):
```
POST {URL}/functions/v1/parse-receipt
Authorization: Bearer <access_token>
Content-Type: application/json

{"imageBase64":"<standard base64 JPEG>","mimeType":"image/jpeg"}
```
- `mimeType` is ignored by the server.
- Server validation (`validation.ts:29-67`):
  - `imageBase64` must start with `/9j/` (i.e. be a JPEG), have a length that is a multiple of 4, match `[A-Za-z0-9+/]+={0,2}`, and be ≤ 6,900,000 characters.
  - `ocrText` (≤ 20,000 characters) is an alternative input.
  - The total body must be ≤ ~7 MB.
- iOS encodes the longest side at ≤ 2000 px and the JPEG at ≤ 4 MiB, starting from quality 0.85 (`UtilitiesExtensions.swift:141-158`).

Success (200, `mode-scan.ts:104-110`, with grocery's two older-build counters from `handler.ts:89`):
```json
{"receipt":{"storeName":"…","date":"YYYY-MM-DD"|null,"paymentMethod":"…"|null,
            "subtotal":n|null,"tax":n|null,"total":n,
            "items":[{"name":"…","normalizedName":"lowercase","quantity":int>=1,"unitPrice":n,"totalPrice":n,"confidence":0..1}]},
 "scansUsedToday":<used this month>,"scansRemaining":<n>,
 "freeScansRemaining":<n>,"freeScansPerMonth":4,"resetsAt":"…Z"}
```
Server-side limits:
- items: 1–300
- item and normalized names: ≤ 500 characters
- `storeName`: ≤ 200 characters (default `"Unknown Store"`)
- `paymentMethod`: ≤ 100 characters
- money: |x| ≤ 9,999,999
- quantity: an integer 1–10,000 (`validation.ts:79-112`)

Errors and how iOS handles them (`ServicesSupabaseManager.swift:736-749`, `ServicesScanAllowance.swift:70-88`, `handler.ts:101-113`):

| Status | Body | iOS handling |
|---|---|---|
| 401 | `{"error":"Missing or malformed Authorization header"\|"Invalid or expired JWT"}` | error |
| 402 | `{"error":"You've used your 4 free AI scans this month.","code":"scan_limit","freeScansRemaining":0,"freeScansPerMonth":4,"resetsAt":"…"}` | `ScanLimitError`; balance recorded |
| 403 | `{"error":"Account unavailable"}` | error |
| 400/405/413/422 | `{"error":"…"}` | validation error; 422 `"Couldn't read this receipt."` is a model refusal (refunded) |
| 429 | `{"error":"Receipt scan attempt limit reached…"}` (20 failed or in-flight attempts per rolling 24 h) | `rateLimited` |
| 500/502/504 | `{"error":"…"}` (502/504 are refunded) | error |

On 402, 429 or 5xx, iOS falls back to the user's own Anthropic key if one is set, otherwise to on-device OCR (`ServicesClaudeReceiptService.swift:110-119`).

The personal-key read goes from the device straight to Anthropic, not through Supabase (`ServicesClaudeReceiptService.swift:121-146`, :220-297; timeout 90 s). It sends the same JPEG (signed out with a key, it's the only AI path):
```
POST https://api.anthropic.com/v1/messages
x-api-key: <the user's key>
anthropic-version: 2023-06-01
content-type: application/json

{"model":"claude-haiku-5-5","max_tokens":8000,"output_config":{"effort":"low"},
 "messages":[{"role":"user","content":[{"type":"image","source":{"type":"base64","media_type":"image/jpeg","data":"…"}},
                                       {"type":"text","text":"<the receipt prompt>"}]}]}
```
Only a 200 with `stop_reason` `end_turn` is read, by its first `text` block (with adaptive thinking the first block can be thinking): the JSON the prompt asks for, possibly in a Markdown fence. 401 reads "Invalid API key (401). Check Settings → Receipt AI.", 429 "Rate limited (429). Please wait a moment and try again.", any other status "API error N. Check your key and connection." Android: `AnthropicReceiptClient` (`:core:network`), whose prompt `IosReceiptSourcesTest` checks against the Swift word for word.

**Bill mode (M7): the iOS client** (design §3.1, §3.4, §5.3).
- **Request** (`SupabaseManager.parseBill(imageBase64:currencyHint:)`, `billScanBody`, `ServicesSupabaseManager.swift:994-1006`): `POST /functions/v1/parse-receipt`, 90 s, `{"mode":"bill","imageBase64":"<JPEG base64>","currencyHint":"GBP"}`. No `mimeType`. `currencyHint` is the device's `CurrencyFormat.currencyCode`, sent only when it's exactly 3 letters A-Z (the server would drop anything else). The JPEG is `receiptUploadJPEG()`, as for a receipt.
- **Reply** (`SupabaseBillResponse` / `SupabaseBill`, `:154-209`; `billResponse(status:data:)`, `:1009-1027`): the same mapping as `receiptResponse` — 402 `scan_limit` → `ScanLimitError` (its balance recorded by `ScanAllowance`), 429 → `rateLimited`, any other non-200 → `httpError(status, error text)`. A 200 whose `bill` is missing (an older server's grocery `receipt`) is `BillScanError.unavailable`, "Bill reading isn't available yet.". A line that doesn't decode is skipped, not fatal. The allowance fields are read exactly as a receipt's (`balance`).
- **Draft** (`BillScanService.draft(from:hint:)`, `ServicesBillScanService.swift:34-50`): the device re-bounds what it's given (`BillDraft.bounded()`, §2.10): the printed currency when it's valid, else the hint, else GBP (`currencyFromReceipt` false); quantities clamped to 1…999 (missing → 1); a negative unit price dropped; the discount taken as its absolute value; `taxIncludedMinor` kept for information only; `totalMinor` becomes `receiptTotalMinor` (the editor's mismatch warning).
- **Fallback** (`BillScanService.outcome`, `:65-73`; `scan(image:)`, `:93-117`): signed in, the AI path first; any failure (`ScanLimitError`, `SupabaseError`, `BillScanError`, an encoding failure) becomes `aiFallbackMessage` (its `errorDescription`, except that an HTTP refusal whose message isn't blank and isn't `Account unavailable` reads as that message, which the bill reader already writes for people: "This bill is too large to split.", not "Supabase error 422: …"; `fallbackMessage(for:)`, `:53-65`; Android `BillScanner.fallbackMessage`) and on-device OCR reads the bill (`ReceiptScannerService.recogniseText` + `parse`; `draft(fromOCR:currency:)`, `:122-140`: each item a line with its total rounded half up at the ISO exponent (`ocrMinor`, `NSDecimalNumber` `.plain`), a negative item added to the discount, `"Unknown Store"` → no merchant, the device's currency, `currencyFromReceipt` false). Signed out: OCR only, no message. **Never the personal Anthropic key** (design D12).
- **Android** (the same rules): `SupabaseRpc.parseBill(imageBase64, currencyHint)`, `billScanBody` and `billResponse` (`core/network` `SupabaseRpc.kt`; `BillResponse`, `SupabaseBill`, `BillScanError` in `ScanAllowance.kt`, read as leniently as iOS's decoders); `BillScanner.draft`, `outcome`, `ocrMinor` (BigDecimal half up on the double's shortest text) and `draft(receipt, currency)` port `BillScanService` (`core/data` `BillScanner.kt`), with the device's text through `ReceiptParser`.

**Bill mode (M7): the server** (`parse-receipt/validation.ts`, `bill.ts`, `bill-scan.ts`, `bill-validation.ts`; `_shared/money.ts`, `_shared/notice-text.ts`; design §3).
- **Request:** `{"mode":"bill","imageBase64":"…"}` or `{"mode":"bill","ocrText":"…"}` (or both), plus an optional `"currencyHint":"<ISO code>"`.
  - The image and OCR rules and the body cap are those of a grocery scan.
  - Without `mode` the request is a grocery scan, byte for byte as before (`receipt-snapshots.mjs`), and `currencyHint` is ignored.
  - Any other value of `mode`, including `null`, `"Bill"` and `"grocery"`, is **422 `{"error":"Unsupported mode"}`**. This is checked right after the object check, before any other validation and before any reservation.
  - `currencyHint` is kept only when it matches `^[A-Z]{3}$`; otherwise it's dropped silently.
- **Order:** 401 (JWT) → 400/413/422 (body) → 500 `ANTHROPIC_API_KEY is not configured on the server` → reservation (500 `Could not check rate limit` on failure) → 402/403/429 denials, exactly as for grocery → one Anthropic call. The call uses the grocery request's model, max_tokens, headers, fallback and effort, with the bill prompt and `BILL_SCHEMA`.
- **Allowance:** the same `clearlist_reserve_receipt_scan` with endpoint `'parse-receipt'`. Bill and grocery scans share the 4 free scans a month and the 20 failed or in-flight attempts per rolling 24 h.
- **Success (200):**
```json
{"bill":{"merchant":"…"|null,"date":"YYYY-MM-DD"|null,"currency":"GBP","currencyFromReceipt":true|false,
         "lines":[{"name":"…","quantity":1..999,"unitPriceMinor":n|null,"totalMinor":n}],
         "subtotalMinor":n|null,"serviceMinor":n|null,"tipMinor":n|null,"taxMinor":n|null,"taxIncludedMinor":n|null,
         "discountMinor":n|null,"totalMinor":n|null},
 "freeScansRemaining":<n>,"freeScansPerMonth":4,"resetsAt":"…Z"}
```
  There's no `scansUsedToday` or `scansRemaining`. Every amount is an integer of minor units, 0…1,000,000,000.
- **What the server guarantees** (`parseBillJson`). Every value fits the bill tables as it is (§2.11: text in 200 code points, dates from 1970, amounts up to 10⁹, at most 300 lines); the apps still re-bound it.
  - **Exponent:** ISO 4217 (`_shared/money.ts`, the same table as iOS `MinorUnits`):
    - 0 for BIF, CLP, DJF, GNF, ISK, JPY, KMF, KRW, PYG, RWF, UGX, UYI, VND, VUV, XAF, XOF, XPF;
    - 3 for BHD, IQD, JOD, KWD, LYD, OMR, TND;
    - 4 for CLF, UYW;
    - otherwise 2.

    The printed decimal is converted exactly and rounded half up beyond the exponent: `12.3456` KWD → `12346`, `16.5` GBP → `1650`, `1500` JPY → `1500`.
  - **`currency`:** the printed code, trimmed and uppercased, when it is 3 letters, known to the runtime (`Intl.supportedValuesOf("currency")`) and not one of XAG, XAU, XBA, XBB, XBC, XBD, XDR, XPD, XPT, XSU, XTS, XUA, XXX; `currencyFromReceipt` is then `true`. Otherwise the hint (by the same test), else `"GBP"`, with `currencyFromReceipt` `false`.
  - **Text** (`cleanText`, `_shared/notice-text.ts`; names and the merchant): line breaks become spaces, then these are removed: unpaired UTF-16 surrogates (Swift's `JSONDecoder` refuses them); C0 and C1 controls; the bidi marks U+061C, U+200E, U+200F, U+202A–202E and U+2066–2069; U+200B, the word joiner and invisible operators U+2060–2064, the deprecated format controls U+206A–206F and U+FEFF; the soft hyphen U+00AD, U+180E, the interlinear annotation characters U+FFF9–FFFB and the Hangul fillers U+115F, U+1160, U+3164, U+FFA0; the tag characters U+E0000–E007F, except in an emoji tag sequence (U+1F3F4, tag letters or digits, U+E007F: the flags of England, Scotland and Wales); and ZWNJ U+200C and ZWJ U+200D at either end, beside a space or beside another joiner (between two characters they stay: emoji sequences, Persian and Indic spelling). Whitespace is then collapsed and the text trimmed.
  - **`lines`** (in printed order):
    - **name:** cleaned, cut to **200 code points** at a grapheme boundary, trimmed again. A line whose name ends up empty is dropped.
    - **quantity:** an integer from 1 to 999 is kept; one above 999 becomes 999; anything else becomes 1.
    - A **negative** `totalPrice` drops the line and adds its absolute value to the discount.
    - **unitPriceMinor** (display only, never checked against the total): the printed unit price when 0…10⁹; otherwise, when the total divides evenly by the quantity, total ÷ quantity; else `null`. A printed unit price over 10⁹ never fails the scan.
    - More than **300 lines left** once promotions and nameless lines are dropped (`bill_lines_guard`'s cap) is **422 `TOO_LARGE`**.
  - **Extras:**
    - `serviceMinor` and `tipMinor`: the amount when ≥ 0, else `null`.
    - Tax: with `taxIncluded`, it goes to **`taxIncludedMinor`** (information only, already inside the line prices; `null` when negative or over 10⁹) and `taxMinor` is `null`. Otherwise it goes to **`taxMinor`** (added on top) and `taxIncludedMinor` is `null`. Never both.
    - `discountMinor`: the absolute value of the printed discount plus the negative lines, clamped to the sum of the line totals; `null` when 0.
  - **`subtotalMinor` and `totalMinor`** (display only): the printed value when 0…10⁹, else `null`; over 10⁹ never fails the scan. They're passed through, never corrected: the editor's mismatch warning compares `totalMinor` (stored as `receipt_total_minor`).
  - **`merchant`:** cleaned as names are, cut to **200 code points** at a grapheme boundary (`bills_merchant_length`), trimmed. Empty → `null`.
  - **`date`:** a real calendar date `YYYY-MM-DD` from **1970-01-01** on (`bills_bill_date_range`), else `null`.
- **Errors.** After the reservation, every failure gives the scan back exactly once, recorded under the reservation with its `errorCode`:

| Status | `error` | `errorCode` (recorded) |
|---|---|---|
| 422 | `Unsupported mode` | — (no reservation) |
| 504 | `Receipt parsing timed out. Please try again.` | `NETWORK` |
| 502 | `Receipt parsing temporarily unavailable` | `HTTP_<status>` |
| 502 | `Receipt parsing returned an unexpected format. Please try a clearer photo.` | `JSON_PARSE_ERROR` (bad envelope, bad JSON, no text, more than 100,000 characters, `lines` not an array, a line that isn't an object or whose `totalPrice` isn't a number) or `UNEXPECTED_STOP` |
| 422 | `Couldn't read this bill.` | `REFUSAL` |
| 502 | `This bill is too long to read in one scan.` | `MAX_TOKENS` |
| 422 | `Couldn't find any items on this bill.` | `NO_LINES` (no line left after cleaning) |
| 422 | `This bill is too large to split.` | `TOO_LARGE`: a line, the service charge, the tip, tax added on top or the discount above 1,000,000,000 minor units; the line totals + service + tip + tax added on top above 1,000,000,000 (included VAT doesn't count: it's inside the lines); or more than 300 lines left after cleaning |
| 500 | `Internal server error` | `INTERNAL` (refunded by the `finally`) |

- **An older server** (before `e4c18791`) ignores `mode` and answers a grocery `receipt`; when that grocery read succeeds it **uses up one of the month's scans**. A 200 without `bill` therefore means "Bill reading isn't available yet." (the clients fall back to on-device OCR). ROLLOUT deploys `parse-receipt` before the apps ship.

**Booking mode (M9): the clients** (design `docs/plans/designs/M9b-bookings-ics-offline.md` §1.2–§1.8, §1.11). Android: `SupabaseRpc.parseBooking`, `bookingScanBody` and `bookingResponse` (`core/network`; `BookingResponse`, `BookingImportError`, `BookingScanSource` in `ScanAllowance.kt`); `BookingImporter`, `BookingSanitizer` and `BookingTripContext` (`core/data`). iOS: `ServicesSupabaseManager` `parseBooking`, `bookingScanBody` and `bookingResponse`; `ServicesBookingImportService`.
- **Request:** `POST /functions/v1/parse-receipt`, 90 s (as grocery and bill), body `{"mode":"booking", …}` with exactly one of `"text"`, `"imageBase64"` (a JPEG) or `"pdfBase64"`, plus `"today":"YYYY-MM-DD"` (the device's local date in the device zone), and optionally `"locale"` and `"tripStart"`/`"tripEnd"`.
  - **Absent, never null.** An absent source or optional key is left out of the JSON. A `null` is refused (`"imageBase64": null` gives 422 `imageBase64 must be a string`). On Android the encoder must drop absent fields (kotlinx `explicitNulls` is the trap).
  - **`locale`** is language-REGION in today's ISO 639 codes, for example `he-IL`, `id-ID`, `yi-…`, never the older `iw`, `in` or `ji`. It comes from the date-format locale (iOS `language.languageCode` + `region.identifier`; Android `Locale.getDefault(Locale.Category.FORMAT)`, with `bookingLocale` giving today's codes, pinned by `BookingScanTest`). It is **absent** when either part is missing, and never sent as a bare language or as null.
  - **`tripStart`/`tripEnd`:** the first and last of the trip's days, **both or neither** (not sent for a new trip or a trip with no days).
  - Nothing else is sent: no `ocrText`, `currencyHint` or `mimeType`. (A redacted photo adds `ocrText` and `redaction`: "Redacted photos" below.)
- **Text handling on the device.** `BookingText.prepare` (iOS `BookingInbox.prepare`): CRLF and CR become LF; these are removed: C0 controls except TAB and LF, U+007F, C1, U+00AD, U+200B, U+200E, U+200F, U+202A–202E, U+2060–2064, U+2066–206F, U+FEFF and the tag characters U+E0000–E007F (ZWJ and ZWNJ stay); TAB becomes a space; runs of spaces, and runs of empty lines, collapse; the text is trimmed; then it's cut to **20,000 UTF-16 units** at a grapheme boundary. Android trims only U+0020 and LF (NBSP and U+3000 are kept, and a test pins it). Read is enabled at **20 units or more** after that.
- **Reply handling (untrusted text).** Booking strings are shown as **plain text only**: iOS `Text(verbatim:)` and Android `BasicText(String)`. Nothing is linkified, parsed as Markdown or made an `AnnotatedString`. Android's `BookingSourcesTest` bans `AnnotatedString`, `LinkAnnotation`, `ClickableText`, `Linkify` and `fromHtml` in the booking screens; iOS pins the same with a source test and a rendering test. `BookingSanitizer` runs on each reply entry before bounding, on both platforms. It removes the prepare set above plus **U+034F, U+17B4–17B5, U+180B–180D, U+180F, U+FE00–FE0E, U+1BCA0–1BCA3, U+1D173–1D17A and U+E0100–E01EF** (VS16, U+FE0F, stays for emoji); it turns line breaks into spaces in one-line fields; and it **nulls a field** that holds a link or a `+` international phone number, the title then falling back as the server's does.
- **Errors and the one retry.** The client's reading of the server's answers (the server table is below):
  - 422 `Unsupported mode` (a server before M9b): "Booking import isn't available yet.", and no scan is used.
  - **413 `PDF_TOO_LONG`** ("This PDF is too long to read in one scan."): retried **once**, and only for a PDF sent whole, with page 1 rendered to a JPEG (`imageBase64`). (To confirm: the review doesn't yet say that only page 1 was read, and the retry matches the server's exact text rather than the code. Both are open items: `android/STATUS.md` M9b and `docs/IOS_RECOMMENDED_CHANGES.md`.)
  - 413, 422, 502 and 504 are shown as refunded. A 200 with no entry the client can use shows "Couldn't find a booking in this." and the scan is kept (`refunded` false).
  - Android: a transport failure (`IOException`) shows "Couldn't reach ClearList…" and is not marked refunded, because the client can't tell what the server did.
  - A 200 with no `booking` key is the "unavailable" outcome (the shape an older server answers in). (To confirm: the exact message on each platform.)
- **Double tap and "Add to" (both apps).** Add sets a synchronous guard before its write (iOS `adding`, Android the plain field `addStarted`), so a second tap in the same frame imports nothing. The guard clears only when the write fails. Add is also disabled while places are being found, and waits while another trip's choice is being prepared. A choice whose rebuild has been overtaken never applies (iOS `choose`; Android `BookingImportViewModel`).
- **Places.** Android geocodes each booking place with `places` `geocode {q}` (§3.15): at most 8 queries per import, first result only, no autocomplete. iOS resolves with MapKit and sends no `places` call.
- **Shared input (not on the wire).** Android's share target takes a PDF only from another app's content provider. The authority is read after any `userId@` prefix, so `content://0@<own package>/…` is refused. Size is capped at 10,000,000 bytes, both declared and while read. The manifest takes `text/plain`, `text/uri-list` and `application/pdf`, not images. iOS's share extension activates by the rule in `ios/ClearlistShare/Info.plist` (a PDF, plain text or a web link, but not a photo or a file URL). **Owner device check** (design §8): ClearList appears from Notes text, a Safari page and a PDF in Files, and not from a photo.
- **An older server.** Before M9b's server, booking mode is 422 `Unsupported mode`, with no reservation. Deploy `parse-receipt` first (`supabase/ROLLOUT.md`).

**Booking mode (M9): the server** (`parse-receipt/booking-validation.ts`, `booking.ts`, `booking-scan.ts`, `mode-scan.ts`; design §1.4–§1.7). Grocery and bill are unchanged (`receipt-snapshots.mjs`).
- **Validation, before any reservation** (`validateBookingBody`): `mode` is exactly `"booking"`; `text`, `imageBase64` and `pdfBase64`, when present, are strings; exactly one is non-empty after trim; `text` is ≤ 20,000 UTF-16 units before trim and ≥ 20 after the hidden characters below are removed; `imageBase64` is a JPEG (`/9j/`, base64, ≤ 6,900,000 characters); `pdfBase64` starts `JVBERi0`, is base64 and ≤ 6,000,000 characters; `today` is a real date with year 2000–2100; `locale` is kept only when it matches `^[a-z]{2,3}(-[A-Z]{2})?$`; the trip dates are kept only as a pair, both real dates with years 2000–2100, start ≤ end and at most 400 days apart. Other keys are ignored, except a redacted photo's `ocrText` and `redaction` ("Redacted photos" below).
  - **Hidden characters on the server too.** The device's removal set and the sanitizer set above are applied to `text` before the length check, so text padded with invisible characters can't pass the minimum. Photos and PDFs are sent as given.
- **PDF preflight (S3, BACKEND_REVIEW).** After the reservation and before the real call, `POST /v1/messages/count_tokens` (the same `model`, `system` and `messages`, 5 s timeout) counts the request. Over **100,000 input tokens** gives **413 `PDF_TOO_LONG`** and a refund, with no real call. Any failure of the count (a non-2xx, a timeout, an unreadable reply) carries on to the real call. (To confirm: the owner smoke check that `count_tokens` accepts the PDF `document` block with `title` and `context`, and whether the count is billed.)
- **Request to the model.** The `text` (or the PDF, or the photo) goes in one `document` block (`title` "Shared booking", a `context` that says it's untrusted, no `citations`), or in an `image` block. Instructions are in `system` and in the trailing text, and only the validated `today`, `locale` and trip dates are interpolated. The request has no `tools`, `tool_choice`, `thinking` or `temperature`, and the schema is closed. The prompt and schema are in design §1.5 and `booking.ts`. The shipped text form is the plain text `document` block. **It isn't yet checked against the live API** (owner smoke check in ROLLOUT; the fallback is `bookingContent()`).
- **Reply cleaning** (`parseBookingJson`; design §1.6, with the review fixes of `1080062b`):
  - **Text fields** (`clean`): `cleanText`, the hidden set, a cut at a grapheme boundary, then trim. A value that matches a scrub is `null`. The scrub runs on the cut plus 64 more code points, so a card or an email that straddles the cap is still caught.
  - **Scrubs:** an email; a **link** (a scheme such as `https://`, a `www.` host, a host with a path, or a `javascript:`, `vbscript:`, `data:`, `tel:`, `sms:` or `mailto:` scheme); an **international phone** (`+` then digits, with spaces, `(`, `)`, `.` or `-`); a **card** (13–19 digits, digit groups joined by a space, `.`, `-` or U+2010–2015, Luhn valid; fullwidth digits and `＠` are folded by NFKC first). Flight numbers, PNRs and references survive. A local number with no `+` is **not** caught (accepted).
  - **Caps (code points):** `title` 200, `number` 20, `reference` 200, `details` 300, place `name` 200, `address` 500, `city` 100, `country` 100; place `code` is uppercased, `^[A-Z0-9]{2,5}$`, else null.
  - **`timeZone`** is the **canonical Intl id** (`europe/london` becomes `Europe/London`), and an id that doesn't resolve is `null`. iOS's and Java's zone parsers refuse other spellings, so this keeps the clients and the server in step.
  - **Title fallback:** `title`, then `number`, then the start place's name, then the end place's. If none is left the entry is dropped. A place with neither a name nor a city is `null`.
  - **Kind:** lowercased and in `BOOKING_KINDS` (`flight`, `train`, `bus`, `ferry`, `hotel`, `car`, `event`, `restaurant`, `other`), else `other`. The server imports the constant, so the two can't drift.
  - **Dates** are real `YYYY-MM-DD` values from today − 400 days to today + 1,100 days; **times** are `HH:MM`, and only with a date.
  - **Price:** kept when the currency is valid and the amount is finite, ≥ 0, with no exponent and ≤ 1,000,000,000 minor units. Otherwise both are `null`. The price is never fatal.
  - At most **20** entries are kept (`truncated` says if there were more); none left gives `NO_BOOKINGS`.
- **Reply 200** (`Cache-Control: no-store`):
```json
{"booking":{"entries":[{"kind":"flight","title":"British Airways","number":"BA117","reference":"XKCD42",
   "start":{"date":"2026-06-03","time":"10:30","place":{"name":"London Heathrow Terminal 5","address":null,"city":"London",
            "country":"United Kingdom","code":"LHR","timeZone":"Europe/London"}},
   "end":{"date":"2026-06-03","time":"13:05","place":{…}},
   "costMinor":45200,"currency":"GBP","details":"Seat 32A"}],"truncated":false},
 "freeScansRemaining":2,"freeScansPerMonth":4,"resetsAt":"…Z"}
```
  `start`, `end`, `place` and every optional string may be `null`, and an endpoint is `null` when all three of its parts are. `costMinor` is an integer.
- **Errors.** Before the reservation: 401, 402 `scan_limit`, 403, 429 and the 500s, as for grocery. A `mode` key whose value is neither `booking` nor `bill` (`"Booking"`, `null`) is 422 `Unsupported mode`. After the reservation, every path gives the scan back exactly once (the `finally`, and the `finish` RPC settles only `PENDING` rows):

| Status | `error` | `errorCode` (recorded) |
|---|---|---|
| 422 | `Unsupported mode` | none (no reservation) |
| 422 | `Send one of text, imageBase64 or pdfBase64.` | none |
| 422 | `<key> must be a string` | none |
| 422 | `Booking text is too short.` | none |
| 413 | `Booking text is too long.` | none |
| 413 | `Booking photo is too large.` | none |
| 422 | `Booking photo must be a base64-encoded JPEG.` | none |
| 413 | `Booking PDF is too large.` | none |
| 422 | `Booking file must be a base64-encoded PDF.` | none |
| 422 | `today must be a date (YYYY-MM-DD).` | none |
| 504 | `Reading the booking timed out. Please try again.` | `NETWORK` (also when reading the reply body times out, N5) |
| 502 | `Booking reading is temporarily unavailable.` | `HTTP_<status>` |
| 502 | `Couldn't read the booking's details. Please try again.` | `JSON_PARSE_ERROR` or `UNEXPECTED_STOP` |
| 422 | `Couldn't read this booking.` | `REFUSAL` |
| 502 | `This booking is too long to read in one scan.` | `MAX_TOKENS` |
| 413 | `This PDF is too long to read in one scan.` | `PDF_TOO_LONG` (the count_tokens preflight) |
| 422 | `Couldn't find a booking in this.` | `NO_BOOKINGS` |
| 500 | `Internal server error` | `INTERNAL` |

- **Retention.** The request's text, photo, PDF and token are never logged or stored. The only record is the usage row (user, endpoint, outcome, error code, model, token counts, latency), as for grocery. No table is added (D1: no migration).

**Redacted photos (GDPR DEV-01, AI-10; `docs/gdpr/IMAGE_REDACTION.md`; for the apps to add).** Status: the server side is written and tested (`parse-receipt/redact-plan.ts`; `supabase/tests/gdpr-redact-plan.test.mjs`, `gdpr-ai-egress.test.mjs`) and not deployed. Neither app calls it yet. Without `redaction` every request behaves exactly as above.
- **Plan:** `POST /functions/v1/parse-receipt`, the scan's headers, 15 s, `{"mode":"redact-plan","version":1,"lines":["<OCR line>",…]}`. There are 1–1,000 lines with no CR or LF, at least one not blank, and at most 20,000 UTF-16 units joined with `"\n"`. Reply 200: `{"version":1,"spans":[{"line":n,"start":n,"end":n,"kind":"ref","label":"⟦REF_1⟧","draw":"label"|"fill"}],"digest":"<32 hex>"}`.
  - `start` and `end` are UTF-16 units of `lines[line]`, end exclusive, never empty or edged with white space.
  - `label` is the placeholder (a card's is its mask, `•••• 1111`).
  - `kind` is a string, one of the detector's kinds (`docs/gdpr/IMAGE_REDACTION.md`); round R-03 added `secret` (a password, PIN or entry code, labelled `⟦SECRET_n⟧` and never restored). Read it as a string: an unknown kind paints like any other.
  - `draw` is `"label"` on a value's first run and `"fill"` on the rest of a value broken across lines.
  - The reply holds no value.
- **No scan, no model, no log.** A plan uses none of the 4 scans and none of the 20 attempts. It calls no model and logs nothing. The limit is 30 per account per minute per isolate: then `429 {"error":"Too many redaction requests. Please try again shortly.","code":"rate_limited","retryAfter":n}` with `Retry-After`.
- **Plan errors:**
  - 422 `Unsupported redaction version`;
  - 422 `lines must be a non-empty array of strings`;
  - 422 `A line can't hold a line break.`;
  - 413 `Too many lines.`;
  - 413 `Receipt text is too long.`;
  - from an older server, 422 `Unsupported mode`.
- **Scan:** the photo the device painted (`docs/gdpr/IMAGE_REDACTION.md` §3) as `imageBase64`, with `"ocrText"` (the planned lines joined with `"\n"`, exactly) and `"redaction":{"version":1,"digest":"<the plan's>"}`. This works for grocery, `bill` and `booking`. In booking mode `ocrText` is read only with `imageBase64` and `redaction`.
  - Before any reservation, a digest that doesn't match the server's placeholders for `ocrText` is **409 `{"error":"The photo's redaction is out of date. Please try again.","code":"REDACTION_STALE"}`**. Plan again once, repaint the unpainted bitmap and resend. A second 409 means no AI scan.
  - Malformed requests are 422: `Invalid redaction`, `Unsupported redaction version`, `A redaction needs imageBase64 and ocrText.`, booking `ocrText must be a string`; and 413 `Booking text is too long.`
  - The reply is the mode's usual 200. A placeholder the model copies off the photo or out of the text comes back restored, such as the booking `reference`.
- **Fail closed (the apps).** The device sends no unpainted photo to `parse-receipt` when OCR finds no text, when the plan fails for any reason, or when a run's box can't be found at word level or finer. It takes the on-device route instead. Deploy `parse-receipt` before an app that redacts ships.

**Photo redaction (GDPR sweep DV-02; the whole protocol is `docs/gdpr/IMAGE_REDACTION.md`).** The client calls `parse-receipt` first with `{"mode":"redact-plan","version":1,"lines":[…OCR lines…]}` (15 s; a plan call neither uses a scan nor calls a model) and gets `{"version":1,"spans":[{line,start,end,kind,label,draw}],"digest":"<32 hex>"}`. The scan then adds `"ocrText":"<the same lines joined with \n>"` and `"redaction":{"version":1,"digest":"…"}` to an image scan (receipt, `mode: "bill"`, and a `mode: "booking"` photo, never a PDF or text). A 409 `{"code":"REDACTION_STALE"}` means plan again once. Android: `SupabaseRpc.redactPlan`, `PhotoRedactionWire`, `RedactionAttachment` and `RedactionStaleError` (`:core:network`); `PhotoRedaction` (`:core:features-logic`); the painting in `:feature:receipts`. A plan call that fails, or any step that can't be done, means the photo is not sent.

### 3.11 Edge function `delete-account`

`verify_jwt = false`; the function validates internally.

Request (`ServicesAccountLifecycle.swift:154-173`; timeout 60 s):
```
POST {URL}/functions/v1/delete-account
Authorization: Bearer <access_token at time of first attempt>
apikey: <anon>
Content-Type: application/json

{"authorizationCode":"<fresh Apple code>","identityToken":"<fresh Apple JWT>","nonce":"<raw nonce>"}   (keys sorted)
```
Android, whose accounts sign in with Google only, sends instead (never Apple's body):
```json
{"provider":"google","identityToken":"<fresh Google ID token>","nonce":"<raw nonce>"}
```
The Google token must be requested with nonce = sha256(raw) and an audience listed in `GOOGLE_CLIENT_IDS` (`delete-account/handler.ts:23-55`, `README.md`). The nonce length must be 16–256; each field ≤ 16384 characters; the body ≤ 32 KB.

> **Android (M12e).** The Google body is accepted only by ClearList PR #3's `delete-account` (with `GOOGLE_CLIENT_IDS` set); the function on `main` reads every body as Apple's and answers a Google one `409 {"error":"Authorize with Apple again to delete your account.","retryWithFreshAppleAuthorization":true}`, which discards the proof. Android always sends Google's body: its accounts sign in with Google only (owner decision 2026-11-06, §1.7), so it has no Apple path. The Credential Manager request is Google's "Sign in with Google" option for the web client ID with the hashed nonce, as at sign-in. `retryWithFreshAppleAuthorization` is the server's name for a refused proof whatever the provider; Android discards its Google proof on it as iOS does Apple's.

Responses:
- `200 {"deleted":true}` on success.
- Errors return `{"error":"…","retryWithFreshAppleAuthorization":bool}` with status 401 (identity invalid or expired; also a missing bearer), 409 (wrong Apple/Google account or malformed body), 502 (provider or storage, retryable), or 500.

Retry protocol (`ServicesSupabaseManager.swift:1327-1378`):
- Persist the exact `{bearer, code, token, nonce}` before the first send.
- On failure, resend the **identical** request: same bearer, no refresh.
- Discard the stored proof only when `retryWithFreshAppleAuthorization == true`.
- Clear local account data only after `deleted == true`.
- While a deletion is pending, every other request is blocked locally.

Server sequence: verify the proof (and revoke the Apple grant), record it in the ledger, revoke sessions, remove storage (every object the user owns or that sits under `<user id>/` in any bucket, since `20261218150000`), hand shared items over to their list owners (`clearlist_handover_shared_items`; since `20261218150000` it first clears the user's name and id from what the others keep: `added_by` on the items they added, `checked_by`, `crossed_out_by` and `list_activity.target_name` where they hold one of the user's names on lists the user was on, and `last_modified_by` wherever it holds the user's id, each to `null`, which both apps already render: no "by …", "someone" in the feed), leave the user's places on other people's shared bills as unnamed former members and unname their settlements (`clearlist_release_bills`, §2.11), delete the auth user (FKs cascade), mark the ledger complete.

**Owners' shared lists (`20261217120000`).** The SQL step `clearlist_handover_shared_items`, called before the Auth delete, first hands every live shared list or trip the account owns to its successor (§2.3 "Succession"; a `became_owner` feed row, no `left` row), then hands the account's items to the lists' owners as before. Only a list with nobody else active on it goes with the account. The function's reply is unchanged (the number of items handed over); an error stops the deletion before the Auth delete, to be retried. The deployed function needs no change. The apps' deletion warning says shared lists pass to the next member instead of being deleted for everyone.

### 3.12 Edge function `list-notify`

`verify_jwt = true`; `supabase/functions/list-notify/*`.

Request (`ServicesSupabaseManager.swift:805-809`; timeout 20 s):
```
POST {URL}/functions/v1/list-notify
Authorization: Bearer <jwt>
Content-Type: application/json

{"listId":"<lowercase uuid>","kind":"collected"|"shopping"}
{"listId":"<lowercase uuid>","kind":"given"|"noted","itemIds":["<lowercase uuid>",…]}   (1–500 ids, required for given/noted)
```
`itemIds` is omitted when empty.

Responses (`handler.ts:150-201`):

| Status | Body | Meaning |
|---|---|---|
| 200 | `{"sent":N}` | N may be 0 |
| 400 | — | bad body |
| 401 | — | JWT |
| 403 | `{"error":"Not a member who can edit this list"}` (kind `bill`: `{"error":"Not allowed to announce this bill"}`) | not owner/editor; for `bill`, not the bill's creator, or the bill isn't live on `listId` |
| 429 | `{"error":"Too soon","retryAfter":<s>}` | rate limited |
| 503 | `{"error":"Push notifications aren't set up yet","code":"push_unconfigured"}` | no push secrets |
| 500 | — | server error |

The server (`clearlist_prepare_list_notification`, latest body `20261107150000_trips.sql:349-440`) decides recipients and counts from the database itself. For a stop or sub-stop, the actor's role, the audience and the mutes are read on the trip's **root** (its owner and `list_shares`), while the items, the rate limit and the batch record stay the stop's own; `listId` is the stop's id and the alert's title is the stop's name.
- **collected**: items with `is_checked = true` AND `last_modified_by = actor` AND `updated_at` after the last batch (or the last 12 h). Sent to every other member and the owner, minus muted members and anyone with `items_collected = false`. `all_done` is true when no live item is unchecked and not crossed out (`20261107130000`): crossed-out items are ignored, so a list whose only unchecked items are crossed out is done. Crossing out is not a tick, so it never starts a batch.
- **shopping**: same audience as collected, with no item list.
- **given / noted**: for the listed items that are unchecked, live, `assignee_id` set and ≠ actor, `last_modified_by = actor` (noted additionally needs non-empty notes). Sent per assignee, if they have `items_given` on and are not muted.
- Minimum gap per (list, actor, kind): collected 60 s, shopping 10 min, given/noted 30 s.

**Client batching rules (iOS, `ServicesListAlerts.swift:33-41,86-96,177-284`; triggers `ServicesSharedListSyncEngine.swift:709-722`):**
- `collected`: queued when an item flips unchecked→checked locally on a shared list where the user is not a viewer. Sent after **90 s** of quiet, or **5 s** if every item is now checked.
- `given`: queued when `assignee_id` changes to someone other than me. Sent after **20 s**.
- `noted`: queued when notes change (non-empty) on an item assigned to someone else. Sent after **20 s**.
- `shopping`: sent immediately on "Tell everyone you're shopping" (`ViewsShoppingModeView.swift:128-147`).
- If the list still has unsent item edits, the send waits another **10 s**.
- Pending reports are also flushed when the app is backgrounded or launched, and before sign-out.
- Reply mapping:

| Reply | Action |
|---|---|
| 2xx | done |
| 429 | retry after `min(max(retryAfter,1),600) + 1` s (default 60) |
| 400, 401, 403, 404, 503 | drop |
| other or network | keep for later |

Notifications delivered:
- **Title**: `"<list emoji> <list name>"`, trimmed. For every kind the emoji, the list's name and the actor's display name go through `cleanText` first (§3.10's text rules: no controls, bidi or invisible marks, line breaks as spaces, whitespace collapsed), and an actor with nothing left is "Someone" (`message`, `list-notify/handler.ts`). Item names and notes are sent as stored.
- **Bodies** (`handler.ts:114-130`):
  - `"<Actor> gave you <items>"`
  - `"<Actor> collected|ticked off <items>[. Everything's done 🎉]"` ("ticked off" when `list_type == 'todo'`)
  - `"<Actor> is at the shop. Add anything you need now."`
  - `"<Actor> on <item>: “<note>”"` or `"<Actor> left notes on <items>"`
- **FCM message** (`fcm.ts:63-77`):
```json
{"message":{"token":"…","notification":{"title":"…","body":"…"},"data":{"listID":"<lowercase list uuid>"},
 "android":{"priority":"HIGH","ttl":"86400s","notification":{"channel_id":"shared_lists","sound":"default"}}}}
```
  **Android must create the notification channel `shared_lists`** and open the list from `data.listID` when tapped. iOS does the same with `userInfo.listID` (`ClearlistApp.swift:41-45`). APNs payload: `{"aps":{"alert":{title,body},"sound":"default","thread-id":"<listID>"},"listID":"<listID>"}`.
- Dead tokens (FCM 404 or `UNREGISTERED`; APNs 410 or `BadDeviceToken`) are deleted server-side.
- **End-to-end alerts (`docs/gdpr/PUSH_E2E.md`; every kind, bill and settlement included).** The payloads above go only to a device that registered **no** key (an older app), and only while `PUSH_LEGACY_PLAINTEXT` isn't `off`.
  - **The key lookup.** `list-notify` reads every device's key in one call, `clearlist_push_keys_for(p_tokens)` (service role).
  - **A device with a key gets a sealed alert:**
    - APNs: `{"aps":{"alert":{"title":"ClearList","body":"New activity"},"sound":"default","mutable-content":1,"thread-id":"list"},"e2e":{"v":1,"kid","cat":"list","id","n","c"}}`.
    - FCM: a data-only message, `{"message":{"token","data":{"v":"1","kid","cat":"list","id","n","c"},"android":{"priority":"HIGH","ttl":"86400s"}}}`, with no `notification` block.
  - **Opening it.** `c` is AES-256-GCM over `{"title","body","thread","data"}`, where `data` is exactly the routing map above (`listID`, plus `billID` or `settlementID`). The app opens it (PUSH_E2E §5), shows `title` and `body` on `shared_lists`, and routes `data` as today.
  - **A failure** shows "ClearList" / "New activity".
  - **The server's own failures.** If the key lookup fails, or a stored key is unusable, the server sends today's shape with the generic text and the routing ids, never plaintext.
  - **`PUSH_LEGACY_PLAINTEXT=off`** gives devices without a key the generic text, with the routing ids kept.

**Kind `bill`: the server** (`list-notify/handler.ts`; `clearlist_prepare_bill_notification` in `20261107160000_bills.sql`, service role only).
- **Request:** `{"listId":"<uuid>","kind":"bill","billId":"<uuid>"}`.
  - `billId` is required and must be a UUID.
  - `itemIds` must be absent, `null` or `[]`.
  - Anything else is 400 `Invalid notification request`.
  - Both ids are lowercased.
  - 503 `push_unconfigured` is answered before the body is read, as for the other kinds.
- **403 `{"error":"Not allowed to announce this bill"}`** when any of these holds:
  - the caller isn't the bill's `created_by`;
  - the bill is deleted, unknown or on another list than `listId` (a stop's bill is announced with the stop's id);
  - the caller's account isn't active;
  - the caller is no longer on the list (on a stop, the trip's root). Any role passes: a creator later made a viewer may still announce.

  The caller is checked before the bill row is locked (and again under the lock), so nobody but the creator can make the call lock a bill.
- **`{"sent":0}` with nothing recorded** (a later call can still announce) when the bill is closed, has no live line, or has no live member place other than the creator's. Guest and former-member places don't count.
- **`{"sent":0}`** once the bill has been announced.
- **Once per bill:** the first send sets `bills.notified_at`, under the bill's row lock, so a concurrent second call answers `{"sent":0}`. It's set even when no device is reached.
- **Throttle:** one bill announcement per (list, creator) per **60 s**, kept in `clearlist_list_notifications` under kind `bill`, separately from the other kinds' gaps. Otherwise **429** `{"error":"Too soon","retryAfter":<s>}`.
- **Audience:** every registered device of each live **member** place on the bill except the creator, when that member is:
  - still on the list (a stop's members are its trip's);
  - on an active account;
  - not muting the list (`list_shares.alerts_muted`, read on the trip's root for a stop).

  No notification preference applies (`items_given` and `items_collected` don't). Guests and former members never receive it.
- **Title:** `"<list emoji> <list name>"`, cleaned and trimmed as for every kind (above); the stop's own name for a stop.
- **Body:** `"<Actor> scanned a receipt at <Merchant> — pick what you had"` when `source` is `scan`, `"<Actor> added a bill at <Merchant> — pick what you had"` when it's `manual`. Without a merchant, ` at <Merchant>` is left out. The dash is U+2014 with spaces.
  - **Actor:** the profile display name, trimmed and cut to 60 by the RPC, then cleaned as for every kind; "Someone" without one or with nothing left.
  - **Merchant** (`noticeMerchant`): `cleanText` (§3.10's text rules), whitespace collapsed, trimmed. Empty means no merchant. More than **40 graphemes** becomes the first 39, trimmed, + `…`.
- **APNs payload:** `{"aps":{"alert":{"title","body"},"sound":"default","thread-id":"<listID>"},"listID":"<listID>","billID":"<billID>"}`.
- **FCM:** `data: {"listID":"<listID>","billID":"<billID>"}`; the other kinds keep `{"listID"}` only, byte for byte. Dead tokens are forgotten as for the other kinds.

**Kind `bill`: when iOS calls it** (design §4.3; `SharedBills`, `ServicesSharedBills.swift`).
- Request (`SupabaseManager.notifyBill(listID:billID:)`, `ServicesSupabaseManager.swift:1089-1092`): `{"listId":"<lowercase>","kind":"bill","billId":"<lowercase>"}`, 20 s, no `itemIds`.
- Trigger (`SharedBills.needsAnnouncement`, `:723-729`; `announceIfNeeded`, `:731-739`): after creating a shared bill, adding a person or adding a line, when **this account created the bill**, it's open, the row's `notified_at` is null, it has at least one line and **at least one other member participant** (guests and former members never count). The outbox queues a `notify` op **after** the bill's inserts, once per bill per session (a pending `notify` in the persisted outbox counts), so it's sent only once the rows have reached the server, and survives a restart. Personal bills never call it.
- Replies (`sendNotify`, `:952-965`): 2xx done; **429** waits `retryAfter` clamped to 1…120 s (60 when missing) **once** — the op stays queued with `notBefore` (persisted as epoch seconds) and later ops are sent meanwhile — and a second 429 drops it; 403, 503 `push_unconfigured` and every other status drop it **silently** (no error shown, no refresh). A network error keeps it queued, like any op.
- Opening from the alert (`ClearlistApp.swift:41-52`): `userInfo["billID"]` is stored, lowercase, under `clearlist.openBillID` before `clearlist.openListID`; the list's screen opens the bill once its bills are loaded (M7 §5.2).
- **Android** (the same rules): `SupabaseRpc.notifyBill(listId, billId)` sends the same body in 20 s; the outbox's `notify` op is `SharedBills.sendNotify` (`core/data` `SharedBills.kt`). FCM's `data` `{listID, billID}` is read by `SharedListPush.of` (`billId`); a tap opens `clearlist://list?id=<LIST>&bill=<bill lowercase>` (`SharedListPush.link`/`openLink`, also the foreground notice's intent), and `AppLinkRouter` stores `AppSetting.OPEN_BILL_ID` (`clearlist.openBillID`) before `OPEN_LIST_ID`.

**Kind `settlement`: the server** (M8, both sides agree; `list-notify/handler.ts`; `clearlist_prepare_settlement_notification` in `20261107170000_balances.sql`, §2.9; design §3.5.6–§3.5.7).
- **Request:** `{"listId":"<the settlement's list_id>","kind":"settlement","settlementId":"<any row of the payment>"}`. `settlementId` is required and must be a UUID; `itemIds` absent, `null` or `[]`; a stray `billId` is ignored; anything else is 400 `Invalid notification request`. Both ids are lowercased.
- **403 `{"error":"Not allowed to announce this payment"}`**: the caller isn't the payment's recorder or the one who confirms it, isn't active, isn't on the list (the one who confirms it may instead hold a live place on a live bill of the tree, as §3.20 lets them answer; a recorder must be on the list), or the row isn't on `listId` (or doesn't exist).
- **`{"sent":0}`** with nothing recorded when the caller has no step to announce (it counted at once; it was cancelled; the answer isn't theirs) or whoever would hear it has left or isn't active; **`{"sent":0}`** once that step was announced.
- **Steps, once each** (marked on every row of the payment, under their row locks): **pending** — by its recorder, to the one who confirms it; **confirmed** (through §3.20) and **declined** — by whoever answered, to the payer (a converted settle-up's recorder). A record that counted at once is never announced.
- **Throttle:** one alert of each kind (pending, or answers) per (actor, hearer) in the tree per **60 s**, else **429** `{"error":"Too soon","retryAfter":<s>}`. Settling with three people in a row reaches all three.
- **Audience:** the hearer's registered devices, unless they mute the list (`list_shares.alerts_muted`, read on the trip's root). No notification preference applies.
- **Title:** as every kind (the stop's own name for a stop). **Body** (the actor and a named payer cleaned as every kind's names; `"Someone"` when nothing is left):
  - pending: `"<Actor> says they paid you <amount>"`; someone else recorded it: `"<Actor> says <Payer> paid you <amount>"`; converted: `"<Actor> says you're settled up: <amount> in total"`;
  - confirmed: `"<Actor> confirmed your <amount>"`; converted: `"<Actor> confirmed your settle-up of <amount>"`;
  - declined: `"<Actor> hasn't received your <amount> yet"`; converted: `"<Actor> hasn't agreed to your settle-up of <amount> yet"`.
  - **Amount** (`moneyText`, `_shared/money.ts`): ISO 4217's exponent, `Intl.NumberFormat("en-GB", currency)`: `£23.40`, `€10.00`, `US$5.00`, `JP¥4,953`, `KWD 1.234` (a no-break space after a code); a code whose sign is Intl's generic `¤` (`XXX`) is written as the code, `XXX 0.01`. A group's total (chunks added up; a converted one's `paid_minor` in `paid_currency`).
- **APNs payload:** `{"aps":{…},"listID":"<listID>","settlementID":"<settlementId>"}`. **FCM:** `data: {"listID","settlementID"}`.

**Kind `settlement`: when the apps call it** (design §8.4, §9.10): after a settlement insert whose stored row came back `pending` with `notified_at` null (a group: once, with any row's id), and after `clearlist_confirm_settlement` answers `confirmed` or `clearlist_decline_settlement` answers `declined` — a `notify` op queued after the write, as kind `bill`'s, with the same reply handling (429 waits `retryAfter` once; everything else is dropped silently). A tap stores `settlementID` lowercase under `clearlist.openSettlementID` (Android `AppSetting.OPEN_SETTLEMENT_ID`; link `clearlist://list?id=<LIST>&settlement=<id>`) before `clearlist.openListID`; the list opens its Balances screen and, for the one who confirms it, the prompt.

**New kinds and audiences (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).**
- New kind `pending` (`{"listId","kind":"pending"}`): the caller's pending ticks since their last such batch, to the list's admins (owner and delegated admins of the root and the group), at most once a minute. "Sam ticked Bins. Tap to approve." (OWNER REVIEW)
- `collected` from a non-admin on a list whose rules ask for approval is treated as `pending`. The prepared batch carries `"kind"`, and the alert is worded by it.
- New kind `reviewed` (`{"listId","kind":"reviewed"}`), sent by an admin's app after §3.39 confirms or rejects: one alert per person whose ticks the caller reviewed since their last such batch, "Olive approved Bins" or "Olive didn't approve Bins" (OWNER REVIEW). A ticker's own withdraw sends nothing.
- Audiences include the members of the list's group; mutes on the root or the group count.
- `collected` leaves out items whose server-recorded ticker (`checked_by_id`) is someone else.

**Kind `progress`: Live Activity counts (Live Activities, `20261220100000` and list-notify, applied 20 Dec 2026, `list-notify` v14; docs/widgets/DESIGN.md §7.2, §7.3, §10.3).**
- **Request:** `{"listId":"<uuid>","kind":"progress"}`. `itemIds` must be absent, `null` or `[]`; anything else is 400 `Invalid notification request`. `listId` is lowercased. 503 `push_unconfigured` is answered before the body is read, as for every kind.
- **Replies:** as the other kinds: 200 `{"sent":N}` (N may be 0), 400, 401, 403 `{"error":"Not a member who can edit this list"}` (not an owner or editor of the live list, or an account being deleted), 429 `{"error":"Too soon","retryAfter":<s>}`, 500, 503.
- **The gap:** one preparation per (list, actor) every **5 s** (`clearlist_list_notifications` kind `progress`, recorded whether or not anyone hears it).
- **When clients call it:** 3 s after the last local tick, untick, add, remove or cross-out on a shared list where they aren't a viewer.
  - It isn't persisted.
  - A 429 retries once after `min(retryAfter, 10)` s.
  - Everything else is dropped silently (an older function answers 400, an older database 500: both are dropped).
- **What the server sends** (`clearlist_prepare_live_update`, service role) to every other member who has a live activity on that list (§3.4a), while they still have a role on it and an active account, on a device still registered to them:
  - **APNs:** to `https://<host>/3/device/<activity token>` with `apns-push-type: liveactivity`, `apns-topic: <bundle>.push-type.liveactivity`, `apns-expiration` now + 900 and the body `{"aps":{"timestamp":<s>,"event":"update","content-state":{"checkedCount":<n>,"totalItems":<n>},"stale-date":<timestamp + 14400>}}`.
    - `apns-priority` is 10 when every item is ticked (`checkedCount == totalItems`), else 5.
    - There is no alert and no other key.
  - **FCM:** a sealed data message, category `live` (§3.12's end-to-end rules, PUSH_E2E §3.9), only to devices with a push key. Its plaintext `data` is `{"live":"shopping","listIDs":"<id>,<id>","checked":"<n>","total":"<n>"}`. A device without a key, or every device after a failed key lookup, gets nothing.
- **The counts:** live items that aren't crossed out, across the activity's lists that are live and that its holder still reaches, and those of them ticked. A pending tick (List Rules approval) isn't ticked.
- **Never in a payload:** names or ids in clear.
- **Dead tokens:** an APNs 410, or 400 `BadDeviceToken` / `ExpiredToken`, deletes that activity's row (`clearlist_forget_live_activities`); a dead FCM token deletes the device as for every kind (and its activities with it).
- **What the client does:**
  - **iOS:** the Live Activity redraws counts from the push, and names from its local snapshot.
  - **Android:** it updates its ongoing notice, and then pulls those lists. It never shows a notification for `live`.

### 3.13 Retired or legacy functions

| Function | Behaviour |
|---|---|
| `join` (GET, `verify_jwt=false`) | `302` to `https://clearl1st.mwbm.io/join?token=<t>` when `t` matches `^[A-Za-z0-9_-]{1,200}$` (`functions/join/index.ts`). Old links only. |
| `parse-natural-language`, `collab-notify` | always `410` (`functions/_shared/http.ts:22-25`) |
| RPCs `share_list`, `check_scan_rate_limit`, `reserve_receipt_scan`, `has_shared_write`, `is_shared_collaborator` | dropped; do not call |
| `reserve_receipt_scan_attempt`, `clearlist_reserve_receipt_scan`, `clearlist_finish_receipt_scan`, `clearlist_prepare_list_notification`, `clearlist_forget_push_devices`, `clearlist_push_keys_for` (`20261218140000`), `clearlist_handover_shared_items`, `clearlist_reserve_link_preview`, `clearlist_reserve_apple_call`, `clearlist_apple_cache_get`, `clearlist_apple_cache_put`, etc. | service_role only |

### 3.14 Edge function `link-preview`

`verify_jwt = true` (`supabase/config.toml`, `[functions.link-preview]`). Source: `supabase/functions/link-preview/*`. `index.ts:31` registers the handler, which is `handler.ts:66-129`. The network code is in `fetch.ts` and `address.ts`. It fetches the page for an item's link and returns its title, picture, price and favicon. It stores and logs no URL.

Request (`POST {URL}/functions/v1/link-preview`, with `Authorization: Bearer <access_token>` and `Content-Type: application/json`):
```json
{"url":"https://www.example.com/p/123","language":"en-GB"}
```
- The body is at most 4096 bytes (`handler.ts:72`).
- `url` must pass the link rules (`docs/plans/designs/M1-links.md` §2) with no scheme added (`handler.ts:76`). A link that fails gets 422 before any reservation or network call.
- `language` is optional. It must match `^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$` (`_shared/http.ts:91-95`), or `en-GB` is used. It is sent to the page as `Accept-Language: <language>,en;q=0.5` (`fetch.ts:270`).

Success (200, `handler.ts:114-118`):
```json
{"title":"Le Creuset Signature Cast Iron Casserole, 24cm",
 "imageURL":"https://media.example/p/123.jpg",
 "price":{"amountMinor":23900,"currency":"GBP"},
 "icon":{"mimeType":"image/png","base64":"iVBORw0…"}}
```
- `title` is always a non-empty string. When the page has none, the host of the final URL is used (`handler.ts:96`).
- `imageURL`, `price` and `icon` are left out when absent. The price rules are in the design, §3.4.
- `icon` is the favicon, at most 32 KiB decoded (`handler.ts:28`). Its MIME type comes from its first bytes: `image/png`, `image/x-icon`, `image/gif`, `image/jpeg` or `image/webp` (`handler.ts:42-50`). SVG and anything else is skipped. An icon whose header (PNG IHDR, GIF logical screen, JPEG start-of-frame, WebP VP8/VP8L/VP8X, the largest ICO entry) is unreadable or declares more than 256 px on a side is dropped (`link-preview/icon.ts`), so a small file can't decode to tens of megabytes; clients decode it at the size they draw it.

Errors are `{"error":<message>,"code":<code>}`. 401 has `{"error"}` only. The shared `postHandler` answers OPTIONS with 204, other methods with 405, and a crash with 500 (`_shared/http.ts:28-39`).

| Status | code | When |
|---|---|---|
| 400 | `invalid_body` | not JSON, not an object, or `url` missing or not a string (`handler.ts:72,74`) |
| 413 | `body_too_large` | body over 4096 bytes (`handler.ts:72`) |
| 401 | — | missing or invalid JWT (`_shared/auth.ts:21-22`) |
| 422 | `invalid_url` | `url` fails the link rules. No reservation is taken (`handler.ts:77`). |
| 403 | `account_unavailable` | the reservation says the account is unavailable (`_shared/http.ts:119`) |
| 429 | `rate_limited` | over the limit. Body has `retryAfter` (seconds), and the response has a `Retry-After` header (`_shared/http.ts:120-122`) |
| 500 | — | the reservation RPC failed: `{"error":"Could not check rate limit"}` (`handler.ts:83-85`) |
| 502 | `fetch_failed` | no DNS answer, any address not public, refused redirect, more than 5 redirects, connect or TLS failure, status other than 200, malformed HTTP, unsupported encoding |
| 504 | `timeout` | the 8 s deadline (`handler.ts:28,125`) |
| 422 | `not_html` | the page isn't HTML (`handler.ts:34-38`) |
| 422 | `too_large` | the page is over 5 MiB after decompression (`handler.ts:38`) |
| 422 | `no_preview` | no title, image or price on the page (`handler.ts:128`) |

**Rate limit.** Every request that passes validation counts, before any DNS lookup, so every request that can touch the network is counted. The limit is 60 per rolling hour and 300 per rolling 24 hours per account (`20261107120000_item_links.sql:37-74`, §2.9).

**Fetch guard** (`fetch.ts:226-249`, `address.ts:142`):
- Each hop's URL must pass the link rules again. Redirects (301, 302, 303, 307, 308) are followed up to 5 times, and each target is checked the same way (`fetch.ts:236`).
- The name is resolved first. If any address is not public, the answer is `fetch_failed` before any connection (`fetch.ts:249`). The ranges are the same as Android's `PublicAddress`, listed in the design §3.3.
- The connection goes to the vetted address, with TLS checked against the hostname. DNS can't change the address between the check and the connection.
- A blocked address and an unresolvable name give the same `fetch_failed`, so the function can't be used to probe internal names. Only error codes are logged.
- The request sends no cookies or credentials. The deadline is 8 s (`handler.ts:28`). The page is capped at 5 MiB, and the favicon is fetched only when at least 1.5 s of the deadline remain: the first icon candidate, then `/favicon.ico`, at most 2 fetches (`handler.ts:98-112`).

**Clients.** iOS calls it with a 12 s timeout and `Locale.current.identifier(.bcp47)` (`ServicesSupabaseManager.swift:813-818`, `ServicesLinkPreviewService.swift:201-212`). Android: `SupabaseRpc.linkPreview(url, language)` (`core/network/…/SupabaseRpc.kt:136-154`, `LINK_PREVIEW_TIMEOUT` 12 s) with `Locale.getDefault().toLanguageTag()` (`app/…/di/LinkPreviewModule.kt`). Both read the reply the same way (iOS `LinkPreviews.outcome`; Android `LinkPreviewReply.outcome`, `core/network/…/LinkPreviewReply.kt:94-156`): a 200 is validated field by field (title non-empty after trimming the link set S, `imageURL` through the link rules, the price 1…9 999 999 999 with `^[A-Z]{3}$`, the icon one of the five types and at most 32 KiB of padded base64), a bad field is dropped and a reply with no title is unavailable; a 429 with a numeric `retryAfter` asks to wait; anything else, or a thrown call, is unavailable or offline. Backoffs (iOS `LinkPreviews.resolve`, `ServicesLinkPreviewService.swift:321-340`; Android `LinkPreviews.resolve`, `core/data/…/LinkPreviews.kt:112-143`): `rate_limited` holds **every** link for max(`retryAfter`, 60 s), as the limit is per account; unavailable holds that link for 1 hour and offline for 5 minutes. Signed out, nothing is asked. Previews are cached on the device only, one JSON file per link named by the link's SHA-256 (`{"v":1,"link","fetchedAt","preview"}`, at most 300, fresh for 7 days; iOS `Library/Caches/link-previews`, Android `cacheDir/link-previews`, `core/data/…/LinkPreviewCache.kt`). The preview's picture is loaded on the device from `imageURL`, https and public addresses only, every redirect re-checked, at most 2 MiB, never SVG (iOS `LinkImageLoader`; Android `LinkImageFetcher`, `core/network/…/LinkImageFetcher.kt`).

### 3.15 Edge function `places`

`verify_jwt = true` (`supabase/config.toml`, `[functions.places]`). Source: `supabase/functions/places/*` (`handler.ts`, `maps.ts`), with `_shared/apple.ts` and `_shared/timezone.ts`. Design: `docs/plans/designs/M4-places-weather.md` §2. It searches Apple Maps (the Maps Server API) for Android's place picker; the iPhone uses MapKit on the device. It stores no query and logs codes only.

Request: `POST {URL}/functions/v1/places`, with `Authorization: Bearer <access_token>` and `Content-Type: application/json`. The body is at most 4096 bytes. On every op:
- `lang` is optional and must match `^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$`, else `en-GB` is used.
- Coordinates are JSON numbers, finite and in range.
- `q` is trimmed, its whitespace runs are collapsed to one space, and it must then be 2–100 scalars long.

| op | Request | Reply 200 |
|---|---|---|
| `autocomplete` | `{"op":"autocomplete","q":"sagrada fam","near":{"lat":41.4,"lng":2.17},"lang":"en-GB"}`. `near` is optional, a hint sent to Apple rounded to 1 decimal. | `{"results":[{"title":"Sagrada Família","subtitle":"Carrer de Mallorca, 401, Barcelona, Spain","completion":"/v1/search?q=…","place":{"name":"Sagrada Família","address":"…","lat":41.403629,"lng":2.174356,"tz":"Europe/Madrid"}}]}`, at most 8. `subtitle` is omitted when empty. `place` is present only when Apple gives a location: 6-decimal coordinates, no maps ID. Results without a `/v1/search` completion are dropped. |
| `geocode` | `{"op":"geocode","q":"BCN Airport, Terminal 1"}` or `{"op":"geocode","completion":"/v1/search?…"}`, exactly one of the two | `{"results":[{"name","address"?,"lat","lng","mapsID"?,"tz"}]}`, at most 5. `address` leaves out a first line equal to the name. `mapsID` is present only when it passes the `place_maps_id` rule (§2.1). |
| `eta` (for M6) | `{"op":"eta","from":{"lat":51.519413,"lng":-0.126957},"to":[{"lat":…,"lng":…}],"mode":"walk","departAt":"2026-11-21T09:30:00Z"}`. `to` has 1–10 entries; `mode` is `walk`, `drive` or `transit`; `departAt` is optional, whole-second UTC `Z`, between now − 1 day and now + 366 days. | `{"etas":[{"seconds":840,"meters":1100},null]}`, in `to`'s order, `null` where Apple gives no route |

- **Completion allow-list.** `completion` must parse as `new URL(completion, "https://maps-api.apple.com")` with that origin, a pathname of exactly `/v1/search`, at most 2000 characters and no `#`. The server replaces its `lang` and removes `enablePagination` and `pageToken`, so the server's token can't reach any other Apple endpoint.
- **Places.** Every place field returned passes the §2.1 checks, so a client can store it as given (after its own `ServerBounds.place`). Apple's Place has no time zone, so `tz` always comes from the server's coordinate lookup (a vendored `@photostructure/tz-lookup` 11.8.0, falling back to `Etc/GMT±n`).
- **Order** (`supabase/functions/places/handler.ts:161-221`). `postHandler` (OPTIONS 204, other methods 405, a crash 500), then the JWT, then the unconfigured check, then the body and validation, then the cache (`:176-187`: the isolate's memory, then one table read with the pause entries), then, for a miss, the pauses (`:189-192`), then the reservation (`:194`, §2.9: service `eta` for `eta`, `places` for the others), then Apple.
- **Cost.** A cache hit reserves cost 0 (`:183-186`): it counts once against the account's limits and spends nothing of Apple's budget. A miss reserves cost 1, the one Apple call it makes. So the per-account limits (§2.9) count requests and Apple calls alike: places 30 a minute, 240 an hour and 1000 a day; eta 20, 120 and 600.
- **Caching.** Autocomplete and geocode answers are cached on the server for 24 h and shared by every account (`:219`); eta answers stay in the isolate's memory only, for at most 10 minutes, and never reach the shared table (`:143`, `:219`). The key is an HMAC-SHA-256 of the request's parts (`:176`; `_shared/apple.ts:188-194`), keyed with the deployment's `CACHE_KEY_SECRET` or a key derived from its service-role key, so the table holds no query or coordinate and a guess can't be checked against it; geocode by text and by completion have separate keys (`:106`, `:111`). The isolate's memory keeps a table hit for at most its row's remaining life and 10 minutes (`_shared/apple.ts:145`). Replies are `Cache-Control: no-store`.
- **When Apple is paused** (an Apple 429, a refused key, or the global budget): cached answers are still served, at cost 0 (`:183-186`). A miss answers 503 at once, without reserving or calling Apple (`:189-192`), so nobody is charged for it.

**Android client** (iOS has no `places` call: iPhone searches with MapKit). `SupabaseRpc.places(body)` (`core/network/…/SupabaseRpc.kt:163`, timeout `PLACES_TIMEOUT` 12 s, `:258`) sends what `PlacesReply.autocompleteBody`/`geocodeBody` build (`PlacesReply.kt:95-128`: `op`, `q` or `completion`, `lang`, and `near` `{lat, lng}` as JSON numbers, the place's own coordinates, when a search is centred on one). `PlacesReply.suggestions`/`places` (`:85-127`) read the reply leniently, row by row: a suggestion needs a `title` and a `completion` (at most 8 are kept), its `place` and every geocoded place pass `ServerBounds.place`, and `mapsID` is read from geocode only. A 503 (any code) is `Unavailable(retryAfter)` within 60 s…6 h, 6 h when missing; a 429 is `RetryAfter` within 60 s…24 h, a minute when missing; anything else fails. `core/data/…/PlaceSearch.kt` debounces typing (`DEBOUNCE` 350 ms, `:80`; `debounce` → `mapLatest`, `:126-131`, so a newer pause cancels the request in flight), sends only queries of 2 characters to 100 scalars once trimmed and folded as the server does (`normalized`, `:88-104`), keeps the last 50 answers for 10 minutes, and resolves a suggestion with its own `place`, else `geocode {completion}`'s first result (`resolve`, `:158-167`). Find a Place sends `near` only when opened from Add Stay: the point of the leg shown (its place's, else its parent's; F7 §3, `docs/plans/designs/F7-suggest-dont-decide.md`), as `setQuery(text, near)`; its answers are remembered per query and tenth of a degree, the server's rounding. A 503 closes its device-only gate `clearlist.places.unavailableUntil` (`ServiceGate`, sync-state preferences, never backed up) for the clamped `retryAfter`; while it's closed, or signed out, `isAvailable` (`:134`) is false and "Find on Map" hides. **The trip add bar's `@ place`** (M5 design §6; iOS `PlanPlaceResolver.resolve(query, near:)`, which searches MapKit 50 km around the stop's place and gives up after 5 s) is `PlaceSearch.lookup(q, near)` (`:256-278`): one `autocomplete {q, near}` centred on the stop's place (`EventPlace.effective`; no `near` when the stop has none), then the first suggestion's `place`, else `geocode {completion}`; it leaves Find a Place's own search alone and asks behind the same gate and limits. `TripViewModel.findPlace` gives up after `LOOKUP_SECONDS` = 5 s (an answer after that isn't used; the plan keeps `📍 <query>` in its notes).

**Android client, `eta` (holiday plan M6; iOS uses MKDirections and has no such call).** `core/data/…/TravelEtaStore.kt` sends `PlacesReply.etaBody(from, to[≤10], mode, departAt?)` through `SupabaseRpc.places` and reads `PlacesReply.etas` (one entry per destination, `null` = no route; a reply of the wrong length fails). It is asked only by a gap row on screen: 1 s dwell per gap, requests grouped by (mode, origin at 4 dp, departure hour) into one call of at most 10 destinations, and a row that leaves takes its request back. Client limits, counted when sent: 15 a minute, 100 an hour, 500 a day (the hour and day counts are kept in `cacheDir/travel/travel-eta-quota-v1.json`; the server's are 20/120/600). `departAt` is the first request's departure as whole-second UTC `Z`, only for drive and transit (a walk takes as long at any hour: no `departAt`, cache key `…|hx`) and only when now < departAt <= now + 365 days. Replies: 429 pauses every eta call for `retryAfter` (60 s…24 h) and the last values show greyed, no key is marked failed; 503 `maps_unavailable` pauses for `retryAfter`, and `maps_unconfigured` also hides the times for it, both closing the places gate; 422 means that key isn't asked again this session; anything else is a failure and the key isn't retried for 60 s. Answers are cached on disk (`cacheDir/travel/travel-eta-v1.json`, key `v1|<mode>|<lat4>,<lng4>|<lat4>,<lng4>|h<hour of week in the stop's zone>`): 24 h fresh, "no route" 1 h, kept 7 days, at most 500. The cache and counts are deleted when the account is deleted and are never backed up (cacheDir).

**Optimise Day (holiday plan M9a; both clients, no wire change).** The Day screen's Optimise sheet asks `eta` for the pairs of plans it may reorder, with the same body as above. iOS sends it through `SupabaseManager.places` (`ServicesDayOptimise.swift`: `PlacesMatrixProvider`, `DayOptimiseRunner.run`; `PlacesETAReply.parse`); Android through `TravelEtaStore.fetchMatrix` (`core/data/…/TravelMatrix.kt`, `TravelMatrix.run`). Each call goes from one plan to at most 10 others (`MatrixPlan.maxDestinations`, `TravelBatcher.MAX_DESTINATIONS`), with the origin's mode and its end as `departAt` under the rule above. A run sends at most 12 calls (`MatrixPlan.maxCalls`, `DayOptimise.MAX_CALLS`): 120 pairs at most. It stops 15 s after the sheet opens (`DayOptimiseRunner.deadlineMs`, `TravelMatrix.DEADLINE_MS`). Before each call, in this order: signed in; the gate (a 429 or 503 pause still running stops the run); time left; the client quota; the per-minute budget of 15. A quota or budget wait that fits the time left is waited for, and one that doesn't stops the run. Each call is counted when sent. Answers already cached are used first, and every answer, `null` included, is cached as the gap rows' answers are. Pairs still without an answer are estimated (straight-line, design §4.3) and the sheet says so. A 422 skips that chunk; any other failure, offline, or a reply of the wrong length stops the run.
- **Budgets.** iOS's gap rows use MapKit on the device, so its `eta` budget (15 a minute, `EtaCallControls`) is Optimise's alone. Android's gap rows and Optimise share one budget of 15 a minute, because they share one upstream service. Both stay under the server's 20 a minute. The quota files are `Caches/travel-eta-quota-v1.json` on iOS and `cacheDir/travel/travel-eta-quota-v1.json` on Android.
- **Unusable entries.** An `etas` entry that is neither `null` nor a usable object (`seconds` a number, not a boolean, from 0 up to but not including 1e9) fails the whole reply on both clients. Neither caches a "no route" from it.

Errors are `{"error":<message>,"code":<code>}`; 401 has `{"error"}` only.

| Status | code | When |
|---|---|---|
| 401 | — | missing or invalid JWT |
| 503 | `maps_unconfigured` | the Maps secrets aren't set: `retryAfter` 21600, plus a `Retry-After` header. The body isn't read, and nothing is reserved or fetched. Also when Apple refuses the key (a 401/403 on the token exchange, or a 401 after the one retry, or a 403): the shared `places:v1:refused` entry then pauses every account's Maps calls for 600 s (`:203-206`), and misses answer this with the seconds left. |
| 400 | `invalid_body` | not JSON, or not an object |
| 413 | `body_too_large` | body over 4096 bytes |
| 422 | `invalid_request` | any rule above. No reservation is taken. |
| 403 | `account_unavailable` | the account is being deleted, or is gone |
| 429 | `rate_limited` | over the account's limit: places 30 a minute, 240 an hour and 1000 a day; eta 20, 120 and 600. Body has `retryAfter` (seconds), with a `Retry-After` header. |
| 500 | — | the reservation failed: `{"error":"Could not check rate limit"}` |
| 503 | `maps_unavailable` | Apple answered 429, on a call or on the token exchange (the breaker `places:v1:quota`, shared by every account, `:207-210`): `retryAfter` is Apple's `Retry-After` clamped to 60-900, else 120 (`_shared/apple.ts:206-209`), and misses answer this with the seconds left. Also when the global Maps budget for the UTC day is spent (§2.9): `retryAfter` until UTC midnight. Cache hits are still served in both cases. |
| 502 | `upstream_failed` | any other Apple failure or a malformed reply |
| 504 | `timeout` | the 8 s deadline |

**Android client, booking import (M9b, design §1.8).** `PlaceSearch.geocodeQuery(q)` (`core/data`) sends `geocode {q}` (`PlacesReply.geocodeQueryBody`, the query normalised as autocomplete's is, and skipped when `isAvailable` is false or the rate limit is open). It's called once per booking place query, at most **8** per import, in entry order, then trip dates and new stops; each answer is the first geocode result, through `ServerBounds.place`. It takes no `near` and no completion, doesn't use the debounce, and its answers are cached by the server like any geocode (§3.15 Caching, 24 h). Each call counts against the account's places limits above (30 a minute, 240 an hour, 1000 a day), and a cache hit costs nothing. A 503 closes the places gate and a 429 sets the rate-limit window, so later queries are skipped. A place that doesn't resolve keeps its stop's zone, marked as a guess, and its query goes in the plan's notes as `📍 <query>`.

### 3.16 Edge function `weather`

`verify_jwt = true` (`supabase/config.toml`, `[functions.weather]`). Source: `supabase/functions/weather/*` (`handler.ts`, `weatherkit.ts`, `typical.ts`), with `_shared/apple.ts` and `_shared/timezone.ts`. Design: `docs/plans/designs/M4-places-weather.md` §3. Both apps call it for the list header's weather strip and the day sheet. It reaches WeatherKit's REST API and stores no user data.

Request: `POST {URL}/functions/v1/weather` with the same headers as §3.15. The body is at most 2048 bytes. The server rounds `lat` and `lng` to 2 decimals (about 1.1 km) before anything else, so the Apple request, the cache keys and the reply all use the rounded values. The apps round too.

**days** (`op` may be omitted):
```json
{"op":"days","lat":41.39,"lng":2.17,"from":"2026-11-20","to":"2026-11-23","tz":"Europe/Madrid","lang":"en-GB"}
```
- `from` and `to` are real `yyyy-MM-dd` dates with `from ≤ to ≤ from + 30` (31 days).
- `tz` is optional. When it's missing or not a valid zone, the server looks it up from the coordinates.
- `lang` is used only for the attribution.
- Today is the date in `tz`. Earlier days are dropped, so `to` before today gives `{"days":[]}`. `from` after today + 400 gives 422 `out_of_range`.

Reply 200:
```json
{"tz":"Europe/Madrid",
 "days":[{"date":"2026-11-20","kind":"forecast","condition":"PartlyCloudy","highC":18.4,"lowC":11.0,"precipChance":20,"hours":true},
         {"date":"2026-12-02","kind":"typical","condition":"MostlyClear","highC":15.9,"lowC":8.1,"precipChance":33,"samples":3}],
 "attribution":{"serviceName":"Apple Weather","logoLight":"https://weatherkit.apple.com/assets/branding/…png","logoDark":"https://weatherkit.apple.com/assets/branding/…png","legalURL":"https://weatherkit.apple.com/legal-attribution.html"},
 "expiresIn":10800}
```
- Days are in date order. A requested date with no data is absent.
- `kind` is `forecast` (WeatherKit's next 10 days) or `typical`. A typical day is the average of the same date in up to the 3 most recent years, with at least 2 samples. Its `precipChance` is the share of those days with at least 1 mm of rain (0, 33, 67 or 100 with 3 samples), and `samples` is the count. `samples` appears on typical days only.
- `condition` is WeatherKit's `conditionCode` when it matches `^[A-Za-z]{1,40}$`, else `"Unknown"`. The clients map it with the design's §3.7 table.
- `highC`, `lowC` (and `tempC`) are °C at 1 decimal. `precipChance` is an integer 0–100.
- `hours` is true when the cached forecast has at least one hour on that local date.
- `attribution` is always present: the logos are absolute URLs on Apple's branding path, and `legalURL` is fixed.
- `expiresIn` is `max(60, 10800 − the forecast's age)` seconds, or 10800 when no forecast was needed.

**hours:** `{"op":"hours","lat":…,"lng":…,"date":"2026-11-20","tz"?,"lang"?}` gives `{"tz","date","hours":[{"time":"2026-11-20T08:00:00Z","condition":"Rain","tempC":12.3,"precipChance":60,"night":false}],"attribution":{…}}`. The hours are those whose local date in `tz` is `date`, or `[]`. They come from the same cached forecast as `days`, so the day sheet costs no extra Apple call.

**Typical days** need WeatherKit REST to return history for past `dailyStart`/`dailyEnd` windows (at most 10 days each, at most 3 calls at a time, 6 s each). That is ROLLOUT smoke check 3, and `WEATHERKIT_TYPICAL=off` turns them off with a secret change. A request fetches at most 12 windows (a 31-day range in 3 years; more, which only a patchy cache can cause, are left out) (`supabase/functions/weather/handler.ts:226`). A failed window just leaves its days out. A window that answers without a sample date caches that date as a negative entry for 30 days. An Apple 429 or a refused key on any window stops the rest: calls in flight are aborted and the breaker or refused entry is stored (`:241-269`).

**Cost** (`:138-153`, `:224-236`, `:289-292`). The handler reads the cache first, then reserves what the request will cost: service `weather` with cost 1 when it must fetch the forecast (`:152`), else cost 0 (a cache hit, counted once against the account); then, when sample days are missing, service `weather-history` with a cost of the windows it will fetch (`:234`). Per account (§2.9): weather 20 a minute, 120 an hour and 600 a day; weather-history 12, 36 and 60. Both spend WeatherKit's global budget, except at cost 0. When the history reservation is refused (the account's history limit or the budget), typical days that aren't cached are left out and `expiresIn` is shortened to its `retryAfter` (at least 60); with nothing else to show, the reply is that 429 or 503 (`:285-288`, `:299`).

**Caching** (`clearlist_apple_cache`, §2.9, shared by every account): the forecast is one entry per place and zone for 3 h (an older row is a miss, whatever its expiry: `:40-45`), history samples 30 days, attribution 7 days. Forecast and history keys are HMAC-SHA-256 of the rounded coordinates, the zone and the date, as in §3.15. A request writes at most one put of at most 100 rows (`_shared/apple.ts:112`, `:155-161`).

**When Apple is paused** (`weather:v1:quota` after a 429, `weather:v1:refused` for 600 s after a refused key, or the global budget): a cached forecast is still served for `days` and `hours`, and typical days from cached samples, at cost 0; missing history is skipped and `expiresIn` ends with the pause; Apple's attribution isn't fetched (the built-in marks are used). A request that needs the forecast or history and has nothing cached answers the pause's 503 without reserving or calling Apple (`:151`, `:227-228`, `:285-288`).

Errors are as in §3.15, with these differences:
- the unconfigured reply is `503 {"error":"Weather isn't available yet.","code":"weather_unconfigured","retryAfter":21600}`. It is also given, with `retryAfter` 600 (then the seconds left), when WeatherKit refuses the re-signed token, on the forecast or a history window (`:74-85`).
- the rate limit is 20 a minute, 120 an hour and 600 a day (service `weather`), plus the history limit above.
- the breaker is `503 weather_unavailable`, with Apple's `Retry-After` clamped to 60-900, else 120; also the global WeatherKit budget (`retryAfter` until UTC midnight).
- the deadline is 10 s (`504 timeout`).
- 422 `out_of_range` is added for `from` past today + 400. Every other invalid field is 422 `invalid_request`.

**Clients.** iOS `SupabaseManager.weather` (`ServicesSupabaseManager.swift:857-862`, timeout 15 s) and `WeatherReplies` (`ServicesWeatherService.swift:160-278`); Android `SupabaseRpc.weather(body)` (`core/network/…/SupabaseRpc.kt:170`, `WEATHER_TIMEOUT` 15 s, `:261`) and `WeatherReply` (`WeatherReply.kt`), which read the reply the same way:
- **200** is validated field by field (`days`/`hours`/`forecast`, `:76-119`; `validated`, `:121-161`): a day needs a real `yyyy-MM-dd` date, `kind` `forecast` or `typical`, finite temperatures in −90…70 °C (JSON numbers, not strings or booleans) and a `precipChance` in 0…100, else it's dropped; repeated dates keep the first; an odd `condition` reads as `Unknown`; `hours` only on forecast days and `samples` (1…10) only on typical ones; `expiresIn` is kept within 60…10 800, 10 800 when missing. `tz` must pass `ServerBounds.timeZoneId`, and every attribution URL must start with `https://weatherkit.apple.com/` and be printable ASCII (`isAppleUrl`, `:165-166`), or the whole reply fails: no attribution, no weather.
- **503** (any code) closes the device's gate for `retryAfter` as sent, within 60 s…6 h, 6 h when missing (`gate`, `:215-222`; design Addendum 3). **429** holds every request of the account for `retryAfter` within 60 s…24 h, a minute when missing. Anything else, and no answer at all, backs off that request alone for 5 minutes.
- The stores (iOS `WeatherStore`, `ServicesWeatherService.swift:473-726`; Android `core/data/…/WeatherStore.kt`) ask only while signed in, keep a forecast fresh for its `expiresIn` and show it for 48 h (`forecast`, `:107-113`), share one call per request (`load`, `:130-135`) and keep a day's hours 3 h (`hours`, `:138-148`). The gate is device state under `clearlist.weather.unavailableUntil` (iOS UserDefaults; Android `ServiceGate` in the sync-state preferences, never backed up). Forecasts are cached as `cacheDir/weather/<sha256 of the request key>.json` (`WeatherCache.kt`, at most 100, the same `{"v":1,"key","fetchedAt","forecast"}` format as iOS's Caches files).
- **The mark** is fetched by the device from Apple, never through the function: only `https://weatherkit.apple.com/assets/branding/…png` with no query, fragment, escape or `..` (iOS `WeatherMarkLoader.allows`; Android `WeatherMarkFetcher.allows`, `core/network/…/WeatherMarkFetcher.kt:52-58`), no redirect followed, a 200 `image/png` of at most 256 KiB starting with the PNG signature, 15 s, no cookies or cache; cached as `mark-<sha256 of the URL>.png` and refreshed after 30 days.
- The request (iOS `WeatherRequest`, `ServicesWeatherService.swift:280-363`; Android `core/features-logic/…/Weather.kt:215-319`) rounds the place to 2 decimals on the device, sends the place's zone when it has a valid one, and covers its local days from today (in the place's zone) to the event's effective end, at most 31; none when the trip is over or starts more than 365 days ahead.

### 3.17 Edge function `fx` (M8)

`functions/fx/` (design §4); `config.toml` `[functions.fx] verify_jwt = true`. The European Central Bank's daily reference rates (through Frankfurter v1, `https://api.frankfurter.dev/v1/latest`), for converted figures and converted settle-ups. No secrets; the request carries nothing about the user or their bills.

```
POST /functions/v1/fx      Authorization: Bearer <supabase_jwt>      body: {}   (≤ 256 bytes; keys ignored)

200 {"source":"ECB","base":"EUR","date":"2026-11-12",
     "rates":{"AUD":"1.6246",…,"EUR":"1",…},"fetchedAt":"2026-11-12T16:03:00Z","stale":false,"expiresIn":86123}
```
- `rates`: decimal strings of at most 6 places and at most 9 whole digits (`^[0-9]{1,9}(\.[0-9]{1,6})?$`; a rate just under 10⁹ is written `999999999.999999`, never rounded up to `1000000000`), units per 1 EUR; `EUR` is always `"1"`. `date` is the ECB's publication date (the last working day on weekends and holidays). An upstream reply with **fewer than 10 valid rates** (after dropping malformed entries, `EUR` not counted) is a failure: the server keeps its last good rates and serves them `stale: true` (or 503 with none), as for an outage.
- `expiresIn`: fresh → seconds to the next refresh slot (16:00 UTC), clamped to 300–86,400; `stale: true` (upstream down, the cached rates at most 30 days old) → seconds until the server tries upstream again, 60–900. Keep showing "Rates from the European Central Bank, <date>".
- Errors `{error, code}` (401 is `{error}` only): 400 `invalid_body`, 413 `body_too_large`, 403 `account_unavailable`, 429 `rate_limited` (`retryAfter` in the body and a `Retry-After` header), 503 `fx_unavailable` (`retryAfter`; only with no cached rates and upstream down), 500 (`Could not check rate limit` when the reservation fails, e.g. before `20261107170000`), 405 for anything but POST. Every reply is `Cache-Control: no-store`.
- Limits: `clearlist_reserve_fx_call` (§2.9), 10 a minute / 60 an hour / 300 a day per account, cache hits included. The rates are cached user-free in `clearlist_apple_cache` (`fx:v1:latest` 30 days, `fx:v1:pause` the breaker).
- Apps cache the reply on disk until `expiresIn` and back off: 503 → its `retryAfter` (60 s–6 h), 429 → its `retryAfter` (60 s–1 day), anything else → 5 minutes.

### 3.18 `clearlist_add_recurring_bill(p_recurrence uuid, p_index integer) → json` (M8)

`20261107170000`; design §7. The server makes a template's `p_index`-th bill (§2.12) when it's due, once, under the template's row lock (`FOR UPDATE`, after the caller is authorised), so two phones asking at once make one bill.
```
POST /rest/v1/rpc/clearlist_add_recurring_bill
{"p_recurrence":"<template id>","p_index":<the template's next_index>}
```
| Reply | When | App |
|---|---|---|
| `{"status":"created","bill_id","next_index","next_due"}` | made: the caller is the bill's creator | pull the list's bills; ask again while the new `next_due` is due (at most 12 per template per pull, 24 per session) |
| `{"status":"exists","bill_id"\|null,"next_index","next_due"}` | `p_index` < `next_index` (already made; `bill_id` null if it was never made: skipped by a resume, or by a list's return from the bin, below) | pull |
| `{"status":"stale","next_index","next_due"}` | `p_index` > `next_index` (the device is behind) | pull |
| `{"status":"paused","next_index","next_due"}` / `{"status":"not_due","next_index","next_due"}` | paused; or `next_due` later than tomorrow in UTC (no zone is more than a day ahead) | skip |
| `{"status":"gone"}` | the template is deleted | skip |
| `{"status":"forbidden"}` | the caller isn't an owner or editor of the template's list (a viewer, a stranger, a deleted list), **or there is no such template** (the same answer) | skip |

`next_due` is `"yyyy-MM-dd"`. **A list back from the bin** (its `deleted_at` cleared, or its trip's, or the stop's above it; since the M8 review, 13 November, trigger `grocery_lists_restore_recurrences`): each of its live, unpaused templates keeps at most its latest due date (by tomorrow in UTC) and the **three** before it; the older dates that passed while it was deleted are skipped (their `next_index` moves on, as a resume's does), so the next asks make at most four bills. A template nobody asked for while its list was live still catches up in full (12 a pull). An account being deleted, or a null argument, raises `42501` "Not allowed" (HTTP 403); anon has no EXECUTE. `404 PGRST202` (no RPC): stop asking for the session; network errors and 5xx: stop, the next pull retries.

**The bill it makes** (one transaction; the M7 guards check each write as the caller's): `bills` `{source: "recurring", mode: "one_paid", currency, merchant: <name>, bill_date: <next_due>, recurrence_id, recurrence_index: <p_index>}`, **closed** (`closed_by` the caller, no `notified_at`: no alert); one line `{name: <name>, quantity: 1, total_minor: <amount_minor>, position: 0}`; a place for each share in order (members still on the list, named from their profiles; **members who left are skipped**, so their share stays unclaimed; guests by name), each with its `parts` as a claim when > 0; the payer's place as `payer_participant_id` (a payer outside the shares gets a place with no claims; a member payer who left means no payer). Then `next_index` + 1 and `last_bill_id`. Its rows reach the members by realtime and pulls like any bill's. Managers may reopen and edit it like any bill; edits never change the template, and its `source` and recurrence columns can't change. A second bill for one occurrence is impossible (`bills_recurrence_occurrence`; a service-role bill already there makes the call fail with `23505`).

### 3.19 `clearlist_payment_links(p_list uuid) → json` (M8)

The members' payment handles of a list's tree, for a caller on that list: §1.8.

### 3.20 `clearlist_confirm_settlement(p_settlement uuid)`, `clearlist_decline_settlement(p_settlement uuid) → json` (M8)

`20261107170000`; design §3.5.2. "Confirm" and "I haven't received it", by **the one who confirms the payment** (§2.11: its recipient; a converted settle-up's other person), on an active account, **on the list or, having left it, still holding a live place on a live bill of the tree** (the place that let them be paid; since the M8 review, 13 November). Either acts on **the whole payment**: every row of its `group_id` (any row's id will do), atomically, under the rows' locks (taken in id order after the caller is authorised; a missing id answers as someone else's), and **only while every row is live and pending**: a payment part cancelled, undone or declined is never half answered.
```
POST /rest/v1/rpc/clearlist_confirm_settlement   {"p_settlement":"<id>"}
POST /rest/v1/rpc/clearlist_decline_settlement   {"p_settlement":"<id>"}
```
| Reply | confirm | decline | App |
|---|---|---|---|
| `{"status":"confirmed","rows":[…]}` | all its rows were live and pending, and are confirmed now (`confirmed_at` now, `confirmed_by` the caller) | all of it was already confirmed; nothing changed | apply `rows` by the echo rule; after a confirm, queue the `settlement` notify (§3.12); after a decline, say "This payment was already confirmed." |
| `{"status":"declined","rows":[…]}` | – | all its rows were live and pending, and are tombstoned with `declined_at` = `deleted_at` = now (`status` stays `pending`; final) | apply `rows`; queue the notify |
| `{"status":"already","rows":[…]}` | all of it was confirmed already (a retry, the other phone) | all of it was declined already | apply `rows`; done |
| `{"status":"gone","rows":[…]}` | anything else: cancelled, declined or undone meanwhile, **even in part**; nothing changed | the same | apply `rows`; "This payment was cancelled." |
| `{"status":"forbidden"}` | not the one who confirms it, not on the list, or no such row | the same | "You can't change this payment."; pull |

`rows` are the payment's rows as stored (every column, `to_json` of the row: timestamps `2026-11-13T10:00:00.123456+00:00`), by id. An account being deleted, a null id or no user raises `42501` "Not allowed" (HTTP 403); anon has no EXECUTE; `404 PGRST202` means an older server (pull; treat as forbidden). The internal `clearlist_answer_settlement(uuid, boolean)` behind them is service-only.

### 3.21 `clearlist_set_plan_vote(p_list uuid, p_item uuid, p_voted bool) → json`

`20261107190000:70-106`. Request `{"p_list":"<list>","p_item":"<plan>","p_voted":true}` (lowercase UUIDs; no user id, no timestamps; `p_voted: false` takes the vote back). SECURITY DEFINER, `search_path = ''`; `EXECUTE` for `authenticated` only (not anon, not the service role). Absolute and idempotent: the caller's one row for the plan is inserted or updated to `p_voted`, so a retried or replayed call lands the same row. Returns the stored row:
```json
{"id":"<uuid>","item_id":"<p_item>","list_id":"<p_list>","user_id":"<caller>","voted":true,"updated_at":"2026-11-12T21:08:07.428123+00:00"}
```
Checks, in this order (PostgREST mapping as above):
1. No caller, an account being deleted, a null `p_list`, or a caller who isn't a member of `p_list` (any role, through the trip's root; NULL also for a deleted list or a deleted trip): **`42501` "Not a member of this list"** (HTTP 403), the same for a list or plan that doesn't exist. The plan isn't read before this.
2. A null `p_item` or `p_voted`: `22023` "Invalid vote" (400).
3. `p_item` isn't a plan of `p_list`: **`P0002` "No such plan on this list"** (HTTP 400, PostgREST's mapping of the `P0` class; read the body's `code`).
4. Only when `p_voted` is true: the list isn't a trip node (`layout` ≠ `itinerary`): **`23514` "Votes are for trips"**; the plan is tombstoned: **`23514` "The plan was deleted"** (400). Taking a vote back is never refused by these, so an offline un-vote of a plan deleted meanwhile still lands.

The apps drop a refused op and pull the list again, with no message (design §A4.5).

### AI trip RPCs (§3.22–§3.28): common rules

`20261216150000_trip_ai.sql`. Each is SECURITY DEFINER with `search_path = ''`, `EXECUTE` for `authenticated` only (not anon, not the service role), and takes no caller id (so none can be forged). Requests use lowercase UUIDs; replies carry lowercase UUIDs, whole-second UTC `Z` timestamps and `YYYY-MM-DD` days. Refusals (PostgREST: `42501` → 403, `22023`, `23514` → 400; the apps read `code` and `hint`):
- **`42501` "Not a member of this trip"**: no caller, an account being deleted (hint `account_unavailable`); for a suggestion id (§3.23–§3.26), someone not on its trip, an unknown id, someone else's local draft, or a draft whose trip is deleted or no longer shared; for §3.28, someone not on the trip (hint `forbidden`). One message for all, so ids can't be probed. A **trip** id the caller isn't on is never refused for that: §3.22 answers it as the caller's own local trip, exactly as an id that doesn't exist (§2.15, F1 review L1).
- **`42501` "Only trip admins can do this"** (hint `forbidden`): a member who is neither the owner nor an admin.
- **`22023` "Invalid trip AI request"** (hint `invalid_request`): malformed arguments, or, for a member, a stop, a sub-stop or a list that isn't a trip where a trip root is expected. Someone off the trip gets the 42501 above for those too.
- **`23514`**, message starting `clearlist_trip_ai: `, `hint` one of: `revision_changed` (the draft was edited since the app read it), `not_suggested` (already accepted, discarded or superseded), `poll_closed`, `local_draft` (a private draft has no poll), `not_restorable`, `owner`, `not_member`.

After a refusal the apps refresh the state (§3.22) instead of retrying.

Availability probe (once per signed-in session, as plan votes): `POST /rest/v1/rpc/clearlist_trip_ai_state` with `{"p_trip":"00000000-0000-0000-0000-000000000000"}`. `404 PGRST202` means the server lacks the feature: hide every AI control. 200 (an empty local state) means present.

### 3.22 `clearlist_trip_ai_state(p_trip uuid) → json` (AI trips)

Request `{"p_trip":"<trip root>"}`. Any member of a shared trip, viewers included; on a local trip (§2.15), anyone signed in, scoped to themselves. Anyone not on the trip (a removed member, a stranger, any id that isn't one of their trips, stops or lists) gets their own empty local state for that id, exactly what an id that doesn't exist answers (F1 review L1; it was `42501` before). Returns the **state object**, which every AI trip RPC that "returns the state" and every `trip-ai` Edge op answer with:
```json
{
  "tripId": "<root uuid>",
  "mode": "shared",
  "available": true,
  "policyVersion": 1,
  "isOwner": false, "canManage": true,
  "ownerId": "<uuid>", "adminIds": ["<uuid>"], "memberCount": 4,
  "consent": {"always": false, "grantedAt": null},
  "run": null,
  "suggestions": [],
  "serverTime": "2026-12-16T12:00:00Z"
}
```
- `mode`: `shared` | `local`. `available`: whether the server's switch lets this caller start a generation (`on`, or `beta` and listed; §2.14). `policyVersion`: the data-policy version consent is given under.
- `isOwner`, `canManage` (owner, or a delegated admin whose role is editor; local: always true), `ownerId`, `adminIds` (delegated admins, sorted; never the owner), `memberCount` (the owner and members with active accounts; the tallies count the same people). Local: `ownerId` is the caller, `adminIds` `[]`, `memberCount` 1.
- `consent`: the caller's own "Always allow" for the trip: `always` true only while unrevoked, given in the last 12 months, under the current `policyVersion` and for the trip's current mode (§2.15); `grantedAt` then. Giving "Always allow" again renews it.
- `run`: the trip's generating run whoever started it (on a local trip, the caller's), else the caller's latest run started in the last hour, else `null`:
  `{"id","status","stage","mine","requestedBy","scope","error","consentExpiresAt","createdAt","updatedAt"}`. `status`: `questions`, `generating`, `ready`, `failed`, `cancelled`, `expired`; a generating run whose heartbeat (`updatedAt`) is more than 240 seconds old reads as `failed` with `error` `interrupted` (and isn't the trip's live run any more), and a questionnaire past its consent as `expired`. `stage` (`model`, `places`, `schedule`, `publish`) only while generating. `scope`: `{"listIds": […], "days": […]}` or `null`. `error`: a run error code (listed under `clearlist_trip_ai_fail`, §2.16) or `null`. `consentExpiresAt` only when `mine`. A run never carries its preferences.
- `suggestions`: every `suggested` draft, `discarded` ones decided in the last 24 hours (for Undo), `accepted` ones decided in the last 90 days; never `superseded`. A shared trip shows its shared drafts whose stop is still a live list of the trip; a local trip only the caller's own. At most 200, ordered by `dayDate` (nulls last), `startAt` (nulls last), `createdAt`, `id`. Each **Suggestion**:
```json
{"id":"<uuid>","revision":1,"listId":"<stop uuid>","name":"Musée d'Orsay","category":"culture",
 "dayDate":"2027-03-01","startAt":"2027-03-01T09:00:00Z","endAt":"2027-03-01T11:00:00Z","zone":"Europe/Paris",
 "place":{"name":"Musée d'Orsay","address":"1 Rue de la Légion d'Honneur, Paris","lat":48.86,"lng":2.3266,"tz":"Europe/Paris","mapsId":"I1234"},
 "reason":"…","travelMinutes":12,"travelMode":"walk","transport":"walk","routeSource":"apple","routeCheckedAt":"2027-02-27T10:00:00Z",
 "validation":"current","status":"suggested","pollOpen":false,"pollRevisedAt":null,"interested":2,"notInterested":1,"myVote":"yes",
 "acceptedItemId":null,"decidedBy":null,"decidedAt":null,"createdAt":"2027-02-27T10:00:00Z"}
```
  `dayDate`, `startAt`, `endAt` are null for an Idea (`startAt`/`endAt` both or neither). `place` is null or the object shown (`address`, `tz`, `mapsId` may be null). `validation`: `current` (place and routes found; opening hours are never checked), `needs_checking` (a place or a route is missing), `stale` (restored, or a same-stop same-day neighbour was discarded). `interested` / `notInterested` count the current members' votes on the current revision; `myVote` is the caller's (`yes`, `no` or `null`); "haven't voted" is `memberCount − interested − notInterested`. Names and reasons are plain text: render them verbatim, never as Markdown or HTML. Apps ignore unknown keys and hide drafts whose `status` they don't know.

### 3.23 `clearlist_trip_ai_vote(p_suggestion uuid, p_revision integer, p_value text) → json` (AI trips)

Request `{"p_suggestion":"…","p_revision":2,"p_value":"yes"}`; `"yes"`, `"no"`, or `null` to take the vote back. Any member of the draft's shared trip, viewers included, while its poll is open, on the revision they saw. One vote per member and draft (changing it replaces it); a new revision starts with no votes. Returns the Suggestion. Refusals in order: the common ones, `22023` for another value, then `23514` `local_draft`, `not_suggested`, `revision_changed`, `poll_closed`. The draft is locked `FOR SHARE`, so a vote and a decision or an edit of the same draft wait for each other.

### 3.24 `clearlist_trip_ai_poll(p_suggestion uuid, p_revision integer, p_open boolean) → json` (AI trips)

Request `{"p_suggestion":"…","p_revision":2,"p_open":true}`. The owner or an admin opens ("Ask Group to Vote") or closes the poll of a suggested shared draft; repeating changes nothing; closing keeps the votes. Returns the Suggestion. Refusals: the common ones, then `23514` `local_draft`, `not_suggested`, `revision_changed`. Deciding (accept, discard) closes the poll.

### 3.25 `clearlist_trip_ai_discard(p_items jsonb) → json` (AI trips)

Request `{"p_items":[{"suggestionId":"…","revision":2}]}`: 1–50 objects with exactly those two keys (lowercase id, integer revision), no repeated id, all drafts of one trip (else `22023`). The owner or an admin (a local trip's own drafts: the caller). All or nothing: any draft at another revision is `23514` `revision_changed`, any accepted or superseded one `not_suggested`, and nothing changes. Idempotent: a draft already discarded at that revision is left as it was (a retried Discard Remaining succeeds). Each draft becomes `discarded` with `decidedBy`/`decidedAt`, its poll closed and its votes kept (for Undo). Suggested drafts on the same stop and day whose `validation` was `current` become `stale`. Locks the drafts `FOR UPDATE` in id order. Returns the state.

### 3.26 `clearlist_trip_ai_restore(p_suggestion uuid, p_revision integer) → json` (AI trips)

Request `{"p_suggestion":"…","p_revision":2}`. Undo Discard: the owner or an admin (local: the caller) restores a draft discarded in the last 24 hours, at the same revision, so its votes count again; it comes back `suggested`, `stale`, poll closed, `decidedBy`/`decidedAt` null. A draft already suggested at that revision is left as it is (a retried undo). Refusals: the common ones, then `23514` `revision_changed`, or `not_restorable` (discarded more than 24 hours ago, accepted, superseded). Returns the state.

### 3.27 `clearlist_trip_ai_revoke_consent(p_trip uuid) → json` (AI trips)

Request `{"p_trip":"<trip id>"}`. Any signed-in account, for itself, on any trip id (no membership needed: someone who left can still revoke): its "Always allow" for the trip is revoked, and every session of its own on the trip ends (consent expired; a questionnaire or a generation still running becomes `cancelled` with error `consent_revoked`, and a generation stops at its next stage). Other people's consent and runs are untouched. Returns `{"revoked":true}` when anything was still in force, else `{"revoked":false}`. Refusals: no caller or an account being deleted (`42501`), a null id (`22023`). Revoking can't recall data already sent to Anthropic or Apple; the apps say so.

### 3.28 `clearlist_set_trip_admin(p_trip uuid, p_member uuid, p_enabled bool) → json` (AI trips)

`20261216150000` (part 1). Request `{"p_trip":"<trip root>","p_member":"<member>","p_enabled":true}` (lowercase UUIDs; no caller id, so none can be forged). SECURITY DEFINER, `search_path = ''`; `EXECUTE` for `authenticated` only (not anon, not the service role). The owner of a shared trip makes a member a delegated trip admin (`true`) or removes them (`false`); an admin may remove themselves (step down), and "making" themselves an admin again changes nothing. Before `20261217120000` any admin appointed and removed others; now that is the owner's alone (check 8). Making a viewer an admin makes them an editor in the same transaction; removing admin keeps their role and deletes their "Always allow" for the trip (F1 review L5). Repeating a change succeeds and changes nothing. Returns:
```json
{"tripId":"<p_trip>","adminIds":["<uuid>"],"memberRole":"editor"}
```
`adminIds`: the trip's delegated admins after the call (a grant, role `editor`, an active account), sorted; never the owner. `memberRole`: `p_member`'s role after the call.

Checks, in this order (the common refusals above, in their places):
1. No caller, or an account being deleted: **`42501` "Not a member of this trip"**.
2. A null argument: **`22023` "Invalid trip AI request"**.
3. The caller isn't a member of `p_trip` (any role, through the trip's root; also a list that doesn't exist, or one that, or whose stop or trip, is deleted): **`42501` "Not a member of this trip"**.
4. `p_trip` isn't a live trip root (a stop, a sub-stop, or a list that isn't a trip): **`22023` "Invalid trip AI request"**. Someone off the trip got (3) instead, so ids can't be probed.
5. The caller is a member but neither the owner nor an admin: **`42501` "Only trip admins can do this"**. Nothing has been locked yet.
6. `p_member` is the owner: **`23514` "clearlist_trip_ai: the owner is always a trip admin"**, hint `owner`.
7. `p_member` isn't a current member of the trip, or their account is being deleted: **`23514` "clearlist_trip_ai: not a member of this trip"**, hint `not_member`.
8. The caller is a delegated admin and `p_member` isn't themselves: **`42501` "Only the owner can do this"**, hint `owner_only` (`20261217120000`). Nothing has been written. The owner is read again under the lock, so a transfer that committed meanwhile counts.

When the grant changed, and only then, one feed row (§2.5): `admin_added` or `admin_removed` on the trip's root, by the caller, naming the member. Calls for one trip queue on a lock, and the caller's rights are read again under it after the caller's and the member's memberships are locked, so a concurrent leave, removal or downgrade of either one waits for the call or has already won. After a refusal the apps refresh the members and the trip's AI state rather than retrying. (The `42501` refusals carry hint `forbidden`, or `account_unavailable` for an account being deleted, as above.)

**Groups and plain lists (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).** `clearlist_set_trip_admin` accepts any live top-level list that isn't in a group: a trip, a group, or a plain shared list. A stop or a grouped list gets 22023 `invalid_request`. The caller must manage the list's members (`clearlist_member_admin`; on a trip the same answer as before). The reply is unchanged. Trip AI powers stay with trips.

### 3.30 Edge function `trip-ai` (AI trips)

`supabase/functions/trip-ai` (AI trips plan batch B3: the frame; B4: the model stage; B5a: the scheduler; B5b: Apple's places and routes, and the checks of accept and edit). `POST /functions/v1/trip-ai`, `verify_jwt = true`, `Authorization: Bearer <jwt>`, a JSON object of at most 262 144 bytes, replies `Cache-Control: no-store`. Every body has `op` and `tripId` (the trip's root; lowercase UUIDs, whole-second UTC `Z` times and real `YYYY-MM-DD` days everywhere). **Unknown keys anywhere are refused** (`422 invalid_request`, or the field's own code below). The function never logs a request, a trip, a model reply or a place. Reads and the non-AI writes stay PostgREST RPCs (§3.22–§3.28): there is no `state` op; apps poll `clearlist_trip_ai_state`.

`localSnapshot` (below) is **required** on a local trip for `questions`, `generate`, `accept` and `edit` (`snapshot_required`), and **refused** on a shared trip (`snapshot_not_allowed`) and on `consent` and `cancel` for any trip, even as `null` (`snapshot_not_allowed`, before anything is read): no trip data leaves the device before consent. Apps send it exactly when `state.mode` is `local`.

| op | Extra request fields | Success | Notes |
|---|---|---|---|
| `consent` | `mode`: `"once"` \| `"always"` | 200 state, `run.status` `questions`, `run.mine` true | owner or admin (a local trip: its own account); the switch on for the caller; `always` also stores "Always allow". Another live run on the trip: `409 run_active` with the state. |
| `questions` | `runId`, `scope`: `{"listIds": [1–10 distinct ids], "days": [1–7 distinct days]}` | 200 `{...state, "questions": {"interests": [...], "avoid": [...]}}` | the caller's own questionnaire with consent in force; every stop a node of the trip with days (`trip_incomplete` + `listIds`), every day within the chosen stops' days (`scope_invalid` + `reason`: `shape`, `unknown_stop`, `day_outside`). Stored sorted. |
| `generate` | `runId`, `preferences`, `replaceIds?`: [≤ 50 distinct draft ids] | 202 state, `run.status` `generating` | charged and started in the background. Repeated while it runs: 202, the same run, no new charge. Once ready: 200. A failed run with an attempt left (2 per session) and consent in force runs again, charged again. |
| `cancel` | `runId` | 200 state | any owner or admin of the trip ends a questionnaire or a generation (refunded); an ended run is left as it is; another trip's or account's run: `run_not_found`. |
| `accept` | `items`: [1–24 `{"suggestionId", "revision"}`, no repeat], `acknowledgeChecks?`: boolean | 200 `{...state, "acceptedItemIds": {"<suggestionId>": "<itemId>"}}` | owner or admin (a local trip: its own account). One draft, a day's or any selection: **all or nothing**. Every draft is checked against the trip as it is now ("Decisions" below), then SQL commits it under the trip lock (§2.16 `clearlist_trip_ai_accept`): a shared trip gets one ordinary plan per draft, written by the caller, and no other plan moves; a local trip gets the item ids for the app to insert once. `acceptedItemIds` names every draft of the request. A retry (or a second admin accepting the same drafts) answers the same ids, writes nothing and checks nothing. |
| `edit` | `suggestionId`, `revision` (1–1000), `changes`, `acknowledgeChecks?`: boolean | 200 state | owner or admin. `changes`: a non-empty object of `name` (1–200 characters, no control characters, and plain text by the model's own rules: a link, a bare host on a common domain, an e-mail address, a phone or card number, an id or markup is `422 invalid_request`; bidi and zero-width characters are removed and spaces collapsed before it is stored, F1 review L8), `listId`, `travelMode` (`walk`, `drive`, `transit`) and the time group `dayDate`, `startAt`, `endAt`, all three or none (`null`s make an Idea; times both or neither, end after start, at most 8 hours, a timed draft has a day). A **material** change (stop, day, times or mode actually different) is checked as an accepted draft is ("Decisions" below) and starts a new revision (votes reset, poll closed, `pollRevisedAt` set if it was open) whose `validation`, `travelMinutes`, `routeSource` and `routeCheckedAt` are the Edge function's check of the new placement; a **name-only** change keeps the revision and is not checked. A retried material edit meets the new revision: `409 conflict` `revision_changed` (refresh). SQL: §2.16 `clearlist_trip_ai_edit`. |

The questionnaire's **questions** are server-ordered ids of the app-owned taxonomy (no model call; tailoring them later needs no app change): today every interest, `food`, `culture`, `history`, `nature`, `shopping`, `nightlife`, `relaxation`, and every avoid, `crowds`, `nightlife`, `strenuous`, `expensive`, `long_walks`. The apps hold every label and the fixed transport, pace, budget, hours, walking and needs controls.

**preferences** (every key required; anything else, or an unknown or repeated value: `422 invalid_preferences`): `{"interests": [1–7 of the interests], "transport": [1–4 of walk, car, taxi, transit], "pace": "relaxed"|"balanced"|"busy", "budget": "low"|"medium"|"high", "startHour": 6–20, "endHour": startHour + 2 … 23, "maxWalkMinutes": 0–240 in steps of 15, "avoid": [0–5 of the avoids], "needs": {"children": bool, "stepFree": bool, "meals": bool}}` (whole numbers). The server keeps the lists in taxonomy order; only the requester's own run holds them, and no state shows them.

**localSnapshot** (`422 invalid_snapshot` otherwise; never stored): `{"nodes": [...], "plans": [...]}` with exactly the keys of §2.16's snapshot, under the same rules: 1–50 nodes forming one tree whose only root is `tripId`, at most 3 deep (trip, stop, sub-stop), no cycle, no repeated id; `name` ≤ 200 scalars; `zone` a time zone name (never an offset) and equal to the node's own `place.tz`, else its parent's `zone`, else `null`; `startDate`/`endDate` both or neither, only with a zone, in order; `place` `null` or exactly `{name 1–200, address null|1–500, lat −90…90, lng −180…180, tz null|zone}`. 0–500 plans, each on a node of the upload, no repeated id: `name` ≤ 1000 scalars, `dayDate`, `startAt`/`endAt` (an end only after a start, at most 7 days later, and then `durationMinutes` null), `durationMinutes` null|1–10080, `place`, `travelMode` null|walk|drive|transit, `booked` boolean. The canonical vectors (`ios/ClearlistTests/TripAISnapshotVectors.json`) are all valid uploads. The server works on it in id order.

**Errors** `{"error": "<fixed text>", "code": "...", ...extra}`; 401 is `{"error"}` only; `retryAfter` (seconds) also comes as a `Retry-After` header. Apps read `code`, never `error`.

| HTTP | `code` | Extra | When |
|---|---|---|---|
| 400 / 413 | `invalid_body` / `body_too_large` | | unreadable or not an object; over 262 144 bytes |
| 403 | `account_unavailable` | | the account is being deleted |
| 403 | `forbidden` | | a member who isn't the owner or an admin of a shared trip; a draft id that isn't the caller's to decide (another trip's, another account's, unknown). Someone not on a trip isn't refused: they address their own local trip of that id (§2.15), which needs their `localSnapshot` (`snapshot_required`), has none of the trip's runs (`run_not_found`) or drafts (`forbidden`) and never reads the trip (F1 review L1) |
| 403 | `consent_required` | | the run isn't the caller's, its consent ran out or was revoked, or both attempts are used |
| 409 | `run_active` | `state` | another live generation on the trip: the state shows it (whose, which stage) |
| 409 | `conflict` | `conflicts`: `[{"suggestionId", "reason"}]` | accept/edit: one entry per draft that can't go as it is, in the request's order; `reason` ∈ `overlap`, `travel`, `outside_stop`, `stop_gone`, `revision_changed`, `not_suggested`; nothing changed |
| 409 | `trip_changed` | | accept/edit: the trip changed between the check and the commit twice in a row; nothing changed |
| 422 | `invalid_request`, `invalid_snapshot`, `snapshot_required`, `snapshot_not_allowed`, `invalid_preferences`, `run_not_found` | | as above |
| 422 | `scope_invalid` | `reason` | |
| 422 | `trip_incomplete` | `listIds` | stops in scope without dates or a zone |
| 422 | `checks_required` | `suggestionIds` | accept/edit: no conflict, but the travel around these timed drafts couldn't be verified ("Decisions" below) and `acknowledgeChecks` isn't true; nothing changed. Send the same request again with `acknowledgeChecks: true` once the admin agrees |
| 429 | `rate_limited` | `retryAfter` | the account's or trip's generations (§2.16 quotas), or 20 consent sessions an hour |
| 503 | `generation_unavailable` | `retryAfter` | the switch is off for the caller (3600), or the function lacks its secrets (21600; `consent`, `questions` and `generate` only, before anything is read) |
| 503 | `budget_exhausted` | `retryAfter` | the day's spend cap for everyone, until midnight UTC |
| 500 | (none) | | `{"error": "Internal server error"}` |

**A generation** runs after the 202 (`EdgeRuntime.waitUntil`): the stages `model` → `places` → `schedule` → `publish`, each behind a checkpoint that ends the run if the requester's account, admin rights or consent are gone or another admin cancelled it; one deadline of 140 seconds; a trip that changed meanwhile is rescheduled once, and a second change ends it. `run.stage` shows the stage. Any failure ends the run with `run.error` and refunds it; earlier drafts are never touched, and drafts it would replace stay until it publishes. **Run error codes**: `provider_unavailable`, `provider_timeout`, `provider_refused`, `provider_truncated`, `invalid_provider_response` (also: drafts the server refused), `no_candidates`, `trip_changed`, `cancelled`, `consent_revoked`, `forbidden`, `interrupted` (a stopped heartbeat, or an unexpected server error), `deadline`, `too_many` (the trip already holds 120 suggested drafts: discard some first). Apps show a generic message for a code they don't know.

**The model stage** (what leaves the server, for the consent screen's "View data being shared"): one Anthropic Messages call (`claude-haiku-5-5`, flagged for the owner) with fixed instructions and one JSON document: the trip's name; each scope stop that has one of the scope's days, as an index (never an id) with its name, its place's name and coordinates (4 decimals; never the address), its zone and those days; the plans on those stops on those days or undated, at most 60 (name, day, start and end as local `HH:MM`); the preferences as taxonomy ids; and how many activities to propose (at most 16). Names are cut (100 characters, plan names 80) and cleaned of control, bidi and zero-width characters, and e-mail addresses, links, phone and card numbers and ids in them are replaced by `…`. Nothing else goes: no ids, notes, booking references or the booked flag, costs, links, addresses, assignees, members, votes or other trips. The reply is schema-constrained and checked again: a stop is the request's index (the server picks the list), the category one of the taxonomy's, the duration 15–240 minutes; an activity whose name, map query or reason holds a link, an e-mail address, a phone or card number, an id or markup is dropped, and a field outside the schema fails the run (`invalid_provider_response`). The preferences' `needs` go to the model so it can choose, but it is told to write each `reason` about the place itself and never about the traveller, their needs or preferences, health, mobility, age, children or diet; a reason that still mentions accessibility, children or diet is stored as `""` (every member reads it; F1 review L3). An empty reason was already possible; apps show nothing for it (iOS `ViewsTripAIDraftCard.swift:218`). Draft `name` (≤ 100) and `reason` (≤ 300) are plain text: show them verbatim, never as Markdown, HTML or links.

**Places and routes** (a generation's `places` stage, `trip-ai/apple.ts` and `planner.ts`): each activity's map query is searched with Apple near its stop's place (else the nearest ancestor's), and it gets a place only when Apple finds one within 50 km whose name shares a distinctive word with the activity's name or query (not the town's own name, not a venue word such as "museum"), with no equally good result somewhere else (a chain or two namesakes: ambiguous). A generated name is a search term, not proof that a place exists: without such a place the activity is an Idea (`place` `null`, `validation` `needs_checking`). `place` is Apple's data, cleaned to plain text (no control, bidi or zero-width characters), `mapsId` only when Apple's id is plain ASCII, `tz` only when it is a real zone name; it is never sent to the model. Then the routes the scheduler may use are asked of Apple's ETA matrices (each activity with its stop's base, then with the 6 nearest places of its stop's timed plans on the scope's days, then with the other activities; at most 480 pairs; walking, transit and, for a car or a taxi, driving, as the chosen transport uses them; only the legs the run's remaining calls can carry are even considered, so the stage's work never grows with the trip's size) until the run's **48 Apple calls**, the account's `trip-ai` limit (60 a minute, 120 an hour, 240 a day; §2.9's `clearlist_reserve_apple_call`, never the account's own `places`/`eta` limits), the Maps breakers (Apple's 429 or a refused key, shared with `places`) or the stage's 30 seconds stop them. A route Apple didn't give falls back to a conservative estimate (walking, driving; transit can't be used without one) and its draft `needs_checking`, with `routeSource` and `routeCheckedAt` `null`; Apple's ETA is asked without a departure time and is labelled with `routeCheckedAt`. An Apple outage or a spent budget never fails a run. Searches are cached for a day in the shared Apple cache (a hit costs nothing and reserves nothing); routes only in the function's memory for ten minutes.

**Decisions** (`accept`, a material `edit`; `trip-ai/decide.ts`). Before SQL commits, every draft of the request is checked against the trip as it is now (the server's snapshot, or the posted `localSnapshot`), in the request's order, each one also against the drafts before it in the request that passed (as plans; a draft that fails blocks nothing after it):
- `revision_changed` (another revision than the one sent), then `not_suggested` (discarded, superseded; for an edit, accepted too). A draft already accepted at the revision sent is skipped: SQL answers its item id again.
- The hard rules, as SQL's (§2.16 "The hard rules"): `stop_gone`, `outside_stop`, `overlap`.
- `travel`, for a timed draft: from the plan or accepted draft just before it on its stop's local day, and to the one just after, at the draft's `travelMode` (plus 10 minutes' parking for a car, 10 minutes' pickup for a taxi), with the neighbour's buffer (15 minutes; 45 for a booked plan), the trip must fit in the gaps, and every earlier and later item keeps at least its buffer and 5 minutes. A gap too short even for a 5-minute leg is `travel` at once; otherwise Apple's route decides (at most **12 Apple calls** a request, from the same `trip-ai` limit). Existing plans never move: a draft that doesn't fit is a conflict. The day's base (a hotel, the stop's place) has no time, so it constrains nothing; an Idea has no legs.
- Unverified travel: a leg Apple couldn't give (no place at either end, no route, Apple down, the budget or a breaker, no Maps secrets), a neighbour whose end is a guess (no end and no duration), or a timed draft without a place. **Apple is asked only while the deciding admin's own consent holds** (an "Always allow" for the trip, or an "Allow once" session of theirs on it that hasn't ended): consent blocks every external planning call (design §4), so an admin who never consented, or who revoked it, decides with every leg unverified, and nothing of the trip (its plans' places) is sent to Apple (F1 review L2). The apps already handle that answer: `checks_required`, then the same request with `acknowledgeChecks`. When nothing conflicts, these drafts are `422 checks_required` (`suggestionIds`, the request's order) unless `acknowledgeChecks` is true; with it, only the 5-minute leg has to fit. Ideas never need it.
- Any conflict is `409 conflict` with every conflicting draft (and nothing changes), before `checks_required` is considered. If the trip changes between this check and SQL's commit, it is checked once more against the new trip; a second change is `409 trip_changed`. A draft decided or edited by another admin meanwhile is SQL's `conflict` (`not_suggested`, `revision_changed`).
- An edit's new placement is stored with `validation` `current` when nothing was unverified (else `needs_checking`) and the leg into it (from the item before it, else from the day's base) as `travelMinutes` (at most 600), `routeSource` `apple` and `routeCheckedAt` (now) when Apple gave it, else `null`s. A change into an Idea `needs_checking` with no route. Opening hours are never checked.

**Secrets**: `ANTHROPIC_API_KEY`, `APPLE_TEAM_ID`, `MAPS_KEY_ID`, `MAPS_PRIVATE_KEY` required (else `consent`, `questions` and `generate` answer `503 generation_unavailable` after authentication); `CACHE_KEY_SECRET` optional, else derived from `SUPABASE_SERVICE_ROLE_KEY` (as `places`). `accept` and `edit` work without them, with their travel unverified.

---

### Membership RPCs (§3.31–§3.35): common rules

`20261217120000_membership_succession`; the rules they apply are §2.3 "Membership authority", "Ownership" and "Succession". Each is SECURITY DEFINER with `search_path = ''`, `EXECUTE` for `authenticated` only (not anon, not the service role), and takes no caller id. `p_list` may be the id of any list of a tree: memberships are its root's, and the replies name the root. Requests use lowercase UUIDs; replies carry lowercase UUIDs and whole-second UTC `Z` times. Refusals (PostgREST: `42501` → 403, `22023` and `23514` → 400; the apps read `code` and `hint`):
- **`42501` "Not a member of this list"**: no caller or an account being deleted (hint `account_unavailable`); the caller isn't on the live list, the list or its trip is deleted, or the id doesn't exist (hint `forbidden`; one answer for all, so ids can't be probed).
- **`22023` "Invalid membership request"** (hint `invalid_request`): a null argument, or a role other than `editor` / `viewer`.
- **`42501` "Only admins can manage members"** (hint `not_admin`): an editor or viewer.
- **`42501` "Only the owner can do this"** (hint `owner_only`): a delegated admin acting on an admin, or anyone but the owner transferring.
- **`23514`**, message starting `clearlist_members: `, `hint` one of: `owner` (the owner's role or membership isn't changed this way), `not_member` (the member isn't on the list, or their account is being deleted), `self` (remove yourself: leave instead), `sole_member` (nobody else can take over), `deleted` (the list was deleted).

After a refusal the apps refresh the members (§3.31) instead of retrying. Availability probe (once per signed-in session): `POST /rest/v1/rpc/clearlist_list_members` with `{"p_list":"00000000-0000-0000-0000-000000000000"}`: `404 PGRST202` means the server lacks the feature (hide Leave for owners, Transfer Ownership and the delegated admins' member controls; keep the §5.12 paths); `403` (`forbidden`) means present.

**The members state** (every RPC below that "returns the members state"):
```json
{"listId":"<root>","ownerId":"<uuid>","isTrip":true,"myRole":"editor",
 "canManageMembers":true,"canManageAdmins":false,"canTransfer":false,"successorId":"<uuid>",
 "members":[{"userId":"<uuid>","role":"owner","displayName":"Olive","joinedAt":"2026-01-01T00:00:00Z","isAdmin":false}]}
```
- `myRole`: the caller's (`owner`, `editor`, `viewer`). `canManageMembers`: the caller is the owner or a delegated admin (active account, live list). `canManageAdmins`: the caller owns a trip. `canTransfer`: the caller is the owner.
- `successorId`: who would take over if the owner left now (§2.3 "Succession"), or `null` when nobody could (then the owner can't leave). Every member sees it; the owner's Leave confirmation names them.
- `members`: every membership of the root, in join order (`joined_at`, then user id): `role`, `displayName` (the membership's, as §5.12), `joinedAt`, and `isAdmin` (a delegated admin of a trip whose account is active; never the owner). A member whose account is being deleted is listed, never `isAdmin` and never the successor.

### 3.31 `clearlist_list_members(p_list uuid) → json`

Request `{"p_list":"<list>"}`. Any member, viewers included. Returns the members state. Refusals: the common ones.

### 3.32 `clearlist_set_member_role(p_list uuid, p_member uuid, p_role text) → json`

Request `{"p_list":"…","p_member":"…","p_role":"viewer"}`. An admin sets a member's role to `editor` or `viewer`. Checks, in order: no caller or a deleting account (`42501`), a null or bad argument (`22023`), the caller not on the live list (`42501 forbidden`), the caller not an admin (`42501 not_admin`); then, under the list's lock with both memberships locked in id order, the caller's rights again (`not_admin`), `p_member` the owner (`23514 owner`), `p_member` not a member or their account being deleted (`23514 not_member`), `p_member` a delegated admin while the caller isn't the owner (`42501 owner_only`; an admin can't change their own role either). The same role again changes nothing. A delegated admin made a viewer loses the grant (§2.3), and an editor again doesn't get it back. No feed row (as the §5.12 PATCH). Returns the members state.

### 3.33 `clearlist_remove_member(p_list uuid, p_member uuid) → json`

Request `{"p_list":"…","p_member":"…"}`. An admin removes a member, exactly as the owner's DELETE (§5.12): every AFTER DELETE trigger runs, no feed row. Checks as §3.32, with: `p_member` the caller (`23514 self`: leave instead, §3.34), `p_member` the owner (`23514 owner`), `p_member` a delegated admin while the caller isn't the owner (`42501 owner_only`). Someone not on the list changes nothing and the state is returned (a retried removal succeeds). A member whose account is being deleted can be removed. Returns the members state.

### 3.34 `clearlist_leave_list(p_list uuid) → json`

Request `{"p_list":"…"}`. The caller leaves. Returns `{"listId":"<root>","left":true,"newOwnerId":null|"<uuid>"}`.
- A member (editor, viewer, delegated admin): their `left` feed row, then their membership goes (assignments, RSVP, votes, admin grant, AI votes and "Always allow" with it, §2.3). A deleted list can be left too.
- The owner: while the list is live and someone else with an active account is on it, the successor takes over first (§2.3 "Ownership", "Succession"), then the owner's `left` row, their membership, and the successor's `became_owner` row; `newOwnerId` names them. Refused with **`23514` "clearlist_members: nobody else can take over"**, hint `sole_member` (delete the list or Stop Sharing instead), or **`23514` "clearlist_members: the list was deleted"**, hint `deleted`.
- Someone not on the list, any id, and a retried leave: `{"listId":"<p_list>","left":false,"newOwnerId":null}`, nothing written (the apps treat it as done).

The server writes the `left` row: apps that call this don't post one (§5.9). Refusals: no caller or a deleting account (`42501 account_unavailable`), a null id (`22023`).

### 3.35 `clearlist_transfer_ownership(p_list uuid, p_new_owner uuid) → json`

Request `{"p_list":"…","p_new_owner":"…"}`. The owner hands the list (a trip: the whole tree) to another member: an editor, a viewer or a delegated admin. They become the owner; the caller stays, as an editor and, on a trip, a delegated admin (they can step down or leave later). One `owner_changed` row (§2.5). Checks, in order: the common ones up to `forbidden`; then, under the list's lock, `p_new_owner` already the owner (nothing changes, the state is returned: a retried transfer succeeds, for any member); the caller not the owner (`42501 owner_only`); then, with every row of the handover locked, `p_new_owner` not a member or their account being deleted (`23514 not_member`). Returns the members state as the caller (now an editor) sees it.

### 3.31a Members replies in groups (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

New reply keys, on every §3.31–§3.35 reply: `isGroup`; `groupId` (the list's group, only when the caller has a role on the group, else `null`); `groupMembers` (for a grouped list, the group's memberships in the `members` shape, `isAdmin` included; `[]` otherwise). Changed keys: `isAdmin` is computed on every root; `canManageAdmins` and `canTransfer` are true for the owner of any root that isn't in a group, and false on a grouped list (manage its admins and owner on the group); `successorId` is `null` on a grouped list. Given a group's id, the RPCs act on the group's memberships; given a grouped list's id, on that list's own memberships, with the group's admins as its admins.
- `clearlist_leave_list` by the owner of a grouped list: 23514 `clearlist_members: leave the group instead`, hint `in_group`.
- `clearlist_transfer_ownership` on a grouped list: after the `owner_only` check, 23514 `clearlist_members: transfer the group instead`, hint `in_group`.

### 3.36 `clearlist_group_add_list(p_group uuid, p_list uuid) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

The caller owns `p_list` and is the group's owner or one of its admins. If the caller isn't the group's owner, the list is handed to the group's owner first: the caller's owner row on it (if it has memberships) becomes an editor's, the group owner gets the owner row, and its usable invites are revoked. The list keeps its own memberships, group members gain access, and it starts following the group's rules. Reply `{"groupId","listId","ownerId","moved"}` (`moved` false when it was already in the group). Refusals, in order: 22023 `invalid_request` (a null argument); 42501 `forbidden` (no role on the list); 42501 `owner_only`; 42501 `forbidden` (no role on the group); 23514 `not_a_group`, `group_missing`; 42501 `not_admin`; 23514 `deleted`; then the guard's `in_group`, `group_top_level`, `in_other_group`, `has_children`, `has_bills`, `too_many`.

### 3.37 `clearlist_group_remove_list(p_list uuid) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

The caller is the group's owner or one of its admins. The list stays the group owner's top-level list with its own memberships and its current rules; people who reached it only through the group lose it, with their assignments and RSVPs. Reply as §3.36; `groupId` is the group it left (`null` and `moved` false when it wasn't in one). Refusals: 22023 `invalid_request`; 42501 `forbidden`; 42501 `not_admin`; 23514 `has_bills`.

### 3.38 `clearlist_set_list_rules(p_list uuid, p_rules jsonb DEFAULT NULL, p_follow_group bool DEFAULT false) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

Only the owner of the root (a stop's: its trip) sets the rules. `p_rules` has exactly `membersAdd`, `membersTick`, `tickApproval`, `membersClear` and `membersDeleteOwn`, all booleans. On a grouped list this customises it (`followGroup` false); `{"p_list":"…","p_follow_group":true}` resets it to follow its group. On a group root, every list that follows the group gets the same values. Each changed row gets `rules_rev` + 1; an unchanged call writes nothing. Feed: one `rules_changed` row on the root and, for a group, one on each following list with memberships of its own.
```json
{"p_list":"…","p_rules":{"membersAdd":true,"membersTick":true,"tickApproval":true,"membersClear":false,"membersDeleteOwn":false}}
→ {"listId":"…","rules":{…},"followGroup":false,"inGroup":false,"groupId":null,"rev":3,"preset":"chores"}
```
`listId` is the root; `preset` describes the stored values (`everyday`, `chores` or `custom`); `followGroup` is true only for a grouped list that follows its group. Refusals: 42501 `account_unavailable`, `forbidden` (also a deleted root), `owner_only`; 22023 `invalid_request` (bad rules, a null `p_follow_group`, or a reset of a list outside a group).

### 3.39 `clearlist_review_ticks(p_list uuid, p_items uuid[], p_action text) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

`p_action` is `confirm`, `reject` or `withdraw`, with 1–500 ids. `confirm` and `reject` are an admin's (42501 `not_admin`); `withdraw` acts only on the caller's own pending ticks, and an admin's `withdraw` is a reject. Live pending items of `p_list` are acted on; others are `skipped`. A confirm ticks the item in the ticker's name (`checked_by` = `tick_pending_name`, `checked_by_id` = `tick_pending_by`) and time (`checked_at` = `tick_pending_at`). Feed: one `tick_confirmed` or `tick_rejected` row (none for a ticker's withdraw) with `item_count`, `item_name` for one item and `target_name` for one ticker. Reply `{"listId","confirmed":[],"rejected":[],"withdrawn":[],"skipped":[]}` (ids sorted). After a review, call list-notify `reviewed`.

### 3.40 `clearlist_item_history(p_list uuid, p_before text DEFAULT NULL, p_limit integer DEFAULT 100) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

Any role, viewers included. Tombstones of `p_list` removed in the last 30 days and not scrubbed: an admin gets every entry, anyone else only the items they added. Newest first (`removed_at DESC, id DESC`), `p_limit` 1–200. The cursor is `"<removed_at as YYYY-MM-DDTHH:MM:SS.ffffffZ>|<id>"`; pass it back verbatim as `p_before`. Each entry: `id`, `name`, `emoji`, `quantity`, `unit`, `notes`, `addedBy`, `addedById`, `addedAt`, `checkedBy`, `checkedById`, `checkedAt`, `crossedOutBy`, `crossedOutAt`, `kind` (`removed`, `cleared`, `not_added`), `removedById`, `removedAt`, `removedBy` (the membership name on the root or the group, else the profile name, else null) and `canRestore`. Times are whole-second `Z`. Reply `{"listId","entries":[…],"cursor":…|null,"canEmpty":<admin>}`.

### 3.41 `clearlist_restore_items(p_list uuid, p_items uuid[]) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

1–100 ids. A tombstone of the live list `p_list`, removed within 30 days and not scrubbed, is restored for an admin, or for its author while they are an owner or editor and "members can add" is on. Others are `skipped`. The item comes back as it was, except that one cleared while ticked comes back unticked; restoring a `not_added` entry approves the addition. Feed: one `restored` row (`item_count`, `item_name` for one). Reply `{"listId","restored":[],"skipped":[]}`. Older apps re-create a restored item at their next pull.

### 3.42 `clearlist_empty_item_history(p_list uuid) → json` (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

Admins only. Scrubs every unscrubbed tombstone of `p_list` now (as the purge does), writes one `history_emptied` row when anything was scrubbed, and replies `{"listId","purged":n}`.

### 3.43 `clearlist_create_join_code(p_invite uuid) → json` (join codes, `20261220100100`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.6, §10.4)

The phone's "Code for a Watch" in the share sheet: a short code a standalone watch types in to join through `p_invite`. `authenticated` only; SECURITY DEFINER, `search_path = ''`.
- **Request:** `{"p_invite":"<share_invites.id>"}`. The caller must be the invite's creator, or an admin of its list's root (the owner, or a delegated admin of the root or of its group, docs/groups/DESIGN.md D9).
- **Reply:** `{"code":"ABCDE-FGHJK","expiresAt":"<YYYY-MM-DDTHH:MM:SSZ>"}`. Ten symbols of Crockford's alphabet `0123456789ABCDEFGHJKMNPQRSTVWXYZ` (no I, L, O, U), shown as two groups of five. It lasts **15 minutes**, or until the invite expires if that is sooner. Show it once; never log or store it. Only its SHA-256 is kept.
- Each call replaces the caller's earlier code for that invite.
- **Errors:**
  - 42501 `NOT_AUTHENTICATED` (no session, or an account being deleted);
  - **0A000 `join_codes_off`** (hint `join_codes_off`; match on the error's `code`, not the HTTP status): the server's switch for standalone watches is off. **It is off by default and stays off until the owner decides** (DESIGN §13 question 1). Hide "Code for a Watch" while the app's own switch is off; if the server says this anyway, hide it and say nothing;
  - 42501 `forbidden` (not the invite's creator or an admin of its root, or no such invite);
  - 23514 `invite_unusable` (revoked, expired, used up, or its list deleted): make a fresh invite and try again.
- A server without the migration answers 404 `PGRST202`: treat it as `join_codes_off`.

### 3.44 `clearlist_redeem_join_code(p_code text) → json` (join codes, `20261220100100`, applied 20 Dec 2026; docs/widgets/DESIGN.md §7.6, §10.4)

The watch's "Join with a Code". `authenticated` only; SECURITY DEFINER, `search_path = ''`.
- **Request:** `{"p_code":"<as typed>"}`.
- **Normalisation** (the server's; the watch may do the same for display): upper-case; drop whitespace and dashes; `O` becomes `0`; `I` and `L` become `1`. Then exactly 10 symbols of the alphabet, or 22023 `invalid_code`.
- **Reply:** the reply of §3.1 `accept_invite` for the code's invite, exactly: the success shape (with `already_member` and `layout`), or one of its `{"error":"…"}` replies (HTTP 200), for example `{"error":"This invite has been revoked"}` or `{"error":"This list already has 50 members"}`. The code is spent either way.
- **An unknown, expired or already-used code** answers `{"error":"This code is not valid","code":"invalid_code"}` (HTTP 200), the same for each so nothing is learned. *This is a reply, not an exception (DESIGN §10.4 had 23514): an exception would roll back the attempt and the rate limit would never count a wrong guess.*
- **Errors (exceptions):**
  - 42501 `NOT_AUTHENTICATED`;
  - 0A000 `join_codes_off` (hint `join_codes_off`; match on the `code`): the switch is off (the default; §3.43);
  - 22023 `invalid_code` (hint `invalid_code`): malformed after normalisation (not counted as an attempt);
  - 42501 `rate_limited` (hint `rate_limited`): **10 well-formed tries an hour per account**, right or wrong; wait and try later.
- A server without the migration answers 404 `PGRST202`.

## 4. Realtime (Phoenix protocol v1, Supabase Realtime)

Implementation: `ServicesRealtimeClient.swift`. Usage: `ServicesSharedListSyncEngine.swift:296-352`.

### 4.1 Socket

`wss://awflqeelefizohkgcopn.supabase.co/realtime/v1/websocket?apikey=<anon>&vsn=1.0.0`. One socket is shared by all channels. Frames are JSON text: `{"topic","event","payload","ref","join_ref"?}`. `ref` is a string counter, incremented per frame.

### 4.2 One channel per open shared list

The topic is `realtime:coop:<list uuid lowercase>` (`ServicesSharedListSyncEngine.swift:310`). Channels are reference-counted by the screens currently presenting the list (list detail, shopping mode, share sheet), and opened only when the list is shared, the user is signed in, and the local role is not `revoked`.

Join frame (`ServicesRealtimeClient.swift:246-272`):
```json
{"topic":"realtime:coop:<id>","event":"phx_join","ref":"5","join_ref":"5",
 "payload":{
   "config":{
     "broadcast":{"self":false,"ack":false},
     "presence":{"key":"<my user id>"},
     "postgres_changes":[
       {"event":"*",      "schema":"public","table":"list_items",   "filter":"list_id=eq.<id>"},
       {"event":"*",      "schema":"public","table":"grocery_lists","filter":"id=eq.<id>"},
       {"event":"INSERT", "schema":"public","table":"list_activity","filter":"list_id=eq.<id>"},
       {"event":"*",      "schema":"public","table":"list_shares",  "filter":"list_id=eq.<id>"}]},
   "access_token":"<current user JWT>"}}
```
(bindings `ServicesSharedListSyncEngine.swift:327-337`). The join is accepted when a `phx_reply` with `payload.status == "ok"` and `ref == join_ref` arrives. Anything else, or `phx_error`/`phx_close`, triggers a rejoin with backoff (`ServicesRealtimeClient.swift:372-389,415-417`). Frames from a superseded join are dropped (`:427-433`).

After the join is acknowledged, presence is tracked immediately (§4.5). After any rejoin that followed a drop, `onReconnected` refreshes the token, runs a full reconcile of all shared lists, then flushes the offline queues (`ServicesSharedListSyncEngine.swift:241-248`).

Leaving: `{"topic":"…","event":"phx_leave","payload":{},"ref":"…"}`. The socket is closed when no channels remain (`ServicesRealtimeClient.swift:212-224`).

**Trips (M5): one channel per tree.** A stop's screen holds its trip's channel: presenters are counted by the root (`subscribe(to:)`, `channelRoot(of:)`, `ServicesSharedListSyncEngine.swift:303-327`), and the topic stays `realtime:coop:<root lowercase>`, so presence, members and the feed are the trip's. A plain list (not a trip, no synced stops) keeps the four bindings above, byte for byte. A tree, which includes **a trip without stops** (so its first stop's row arrives live), binds (`TripTreeSync.bindings(rootID:listIDs:isTree:)`, `ServicesTripTreeSync.swift`):

| event | table | filter |
|---|---|---|
| `*` | `list_items` | `list_id=in.(<every live list id of the tree, lowercase, sorted>)` |
| `*` | `grocery_lists` | `id=eq.<root>` |
| `*` | `grocery_lists` | `root_list_id=eq.<root>` |
| `INSERT` | `list_activity` | `list_id=in.(<same ids>)` |
| `*` | `list_shares` | `list_id=eq.<root>` |

**Bills (M7, design §7.1, §7.4).** Once per signed-in session the app probes `GET /rest/v1/bills?select=id&id=eq.00000000-0000-0000-0000-000000000000`, a primary-key lookup that matches nothing, so the server answers from the index whatever the caller can see (`select=id&limit=1` scanned every bill through the RLS helpers for someone who sees none; M7 backend review S2): 200 means the server has bills; `404 PGRST205` or `400 42P01` means it doesn't (no bindings, no "Scan Bill" on shared lists); any other error is retried at the next reconnect. Only when bills are available, the list's channel (a plain list's, or a tree's for each of its lists) also binds, with the list's own id lowercase:

| event | table | filter |
|---|---|---|
| `*` | `bills` | `list_id=eq.<id>` |
| `*` | `bill_lines` | `list_id=eq.<id>` |
| `*` | `bill_participants` | `list_id=eq.<id>` |
| `*` | `bill_claims` | `list_id=eq.<id>` |
| `*` | `bill_settlements` | `list_id=eq.<id>` |

**Balances (M8, design §8.1-§8.3).** A second probe, once per signed-in session after the bills probe: `GET /rest/v1/bill_recurrences?select=id&id=eq.00000000-0000-0000-0000-000000000000` (a primary-key miss, `balances-schema.test.mjs` checks the plan). 200 means the server has the whole of `20261107170000` (`balancesAvailable = true`); `404 PGRST205` or `400 42P01` means it doesn't: no `bill_recurrences` binding or pull, no recurring bills, converted or chunked settle-ups, payment links or quick expenses on shared lists (an `expense` source fails M7's CHECK), and (since 13 November) **no Mark as Paid on shared lists**: such a server has no `status`, so it would count a payer's word at once; its settlement rows read as confirmed. Balances still work. Only when it's true, each list's bill bindings also include:

| event | table | filter |
|---|---|---|
| `*` | `bill_recurrences` | `list_id=eq.<id>` (a trip's channel: `list_id=in.(…)`, as the other bill tables) |

Template rows apply by key `id` under the echo rule (the guard stamps `updated_at` with `clock_timestamp()`). A settlement from another phone arrives as an INSERT on `bill_settlements` (pending or confirmed); a confirmation as an UPDATE of `status` and `confirmed_*`; a decline as an UPDATE of `deleted_at` and `declined_at`; a cancel, undo or restore as an UPDATE of `deleted_at`; list-notify's marks (`notified_at`, `answer_notified_at`) as UPDATEs that change nothing shown. All carry the guard's `clock_timestamp()` `updated_at`.

Realtime authorises each row with the tables' SELECT policies as the subscriber (§2.11), so a viewer receives a list's bills and someone off the list nothing; a trip's members receive a stop's bills. Subscribing to an unpublished table can make Realtime refuse the whole join, hence the probe. A row with `deleted_at` (or a claim with `parts = 0` and `had_none` false or absent) hides the entity, a claim with `parts = 0` and `had_none` true is a mark (M9.10: shown as "Didn't have any", no money), and is held like any row so its stamp keeps ordering later ones. **Each row is applied by the echo rule** (SYNC_SPEC §12.6; M7 iOS client review S2): by the server's `updated_at`, whoever wrote it (`last_modified_by` isn't read), applied unless the row held from the server has a later stamp; the same stamp with other values, or a stamp missing on either side, is applied and the list pulled. The stamp is reliable per row because every bill guard sets it with `clock_timestamp()` under the row lock (`20261107160000_bills.sql:243-248`, :263, :336, :405, :502, :557): a later writer of a row waits for the earlier one's commit, so a row's stamps follow commit order (`now()`, the transaction's start, didn't).

iOS: the probe is `SharedBills.probeIfNeeded` (`ServicesSharedBills.swift:1316-1334`; the answer `BillWire.availability`, `:443-451`), run after the first reconcile of a session, again on reconnect while unknown, and when a bill screen opens. The five bindings (`BillWire.bindings(listIDs:)`, `:431-439`) are appended by the engine's `treeBindings` (`ServicesSharedListSyncEngine.swift:450-457`) only while `isAvailable == true`: a plain list binds `list_id=eq.<id>`; **a trip's one channel binds them once, with `list_id=in.(<root and every live stop, lowercase, sorted>)`**, so a stop's bills ride on its trip's channel like its plans. When the probe turns available, `billsBecameAvailable` (`:478-483`) joins every open channel again with the bill bindings (`rebindTreeChannelIfNeeded`) and pulls their bills. The channel's own catch-up pull is passed the pull mark taken just before its `phx_join` (`:423-434`), so it's skipped when the list's screen pulled the bills first (SYNC_SPEC §12.4). The engine hands every bill table's change to `SharedBills.apply` before any tree routing (`:1389-1390`); the row's own `list_id` says which list it belongs to (`apply`, `ServicesSharedBills.swift:1489-1516`). A DELETE (account deletion's cascade) carries only the key and is removed wherever it's held. Rows of a list that hasn't been pulled are left for its pull; rows arriving during a pull are replayed over it, by the echo rule.

When the bindings change (a stop created, adopted, uploaded or removed; a list turned into a trip or back) the channel is joined again with the new bindings (`rebindTreeChannelIfNeeded`); a repeated `phx_join` supersedes the old join (its frames are dropped as stale, §4.2), so iOS sends no `phx_leave` first and the socket stays up. A re-join isn't a drop, so `onReconnected` doesn't fire: instead, once the new join's `phx_reply` is `ok`, the engine runs that tree's pull (§5.17; `TreeCatchUps`, `RealtimeChannel.onJoined`), because events on any of the tree's lists during the switch, and a new stop's plans until it, reach the client only through a pull. A realtime row that creates a stop is followed at once by that stop's item pull (§5.6). A tree has at most 50 lists; hosted Realtime takes up to 100 `in` values (ROLLOUT smoke check).

**Plan votes (M9c, §2.13)** bind on a trip's channel only. The probe is `GET /rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000` (a primary-key miss), once per session and answered as the bills' probe is: 2xx available; 404 `PGRST205` or 400 `42P01` unavailable; anything else unknown, asked again on reconnect or when a stop opens. While it's available, a **trip's** channel binds the table once, after the bills, with one more binding: `{"event":"*","schema":"public","table":"plan_votes","filter":"list_id=in.(<root and every live stop, lowercase, sorted>)"}` (`list_id=eq.<id>` for one list). A trip's channel therefore carries 12 bindings (5 tree, 6 bills with M8's `bill_recurrences`, 1 votes; 11 on a server without M8, whose balances probe says no); a plain list's carries none. When the probe turns available, the channel joins again, as it does for the bills (iOS `treeBindings`, `votesBecameAvailable`; Android `SharedListSyncEngine`). Changes are applied by the echo rule (§5.22); a DELETE carries only `id` (§4.7).

### 4.3 Incoming `postgres_changes`

The client reads `payload.data.type` (`INSERT`, `UPDATE` or `DELETE`), `payload.data.table`, `payload.data.record` and `payload.data.old_record` (`ServicesRealtimeClient.swift:391-402`). Handling (`ServicesSharedListSyncEngine.swift:891-931`):

| Table | Handling |
|---|---|
| `list_items` | decode as a `RemoteListItem` (§5.6). **Ignore if `last_modified_by == my uid`** (echo). Otherwise apply: a tombstone deletes locally; anything else is merged (§5.8). Does **not** advance the pull cursor. |
| `grocery_lists` | ignore own echo. Non-null `deleted_at` on a non-owner copy means revocation. Otherwise three-way merge of name, emoji, accent, budget, `event_at`, `event_place`. `is_pinned` and `is_archived` are never applied (they are personal). |
| `list_activity` | prepend to the feed (max 50). |
| `list_shares` | for DELETE, only the PK is in `old_record`; react only if that `id` belongs to a known member of this list. Otherwise refetch members (§5.12), which can detect our own role change or removal. |

**Trips (M5): routing by row** (`handleRemoteChange`, `ServicesSharedListSyncEngine.swift:1194-1258`; `TripTreeSync.route`): a `list_items` row goes to its own `list_id` when that list is in this channel's tree (else it's dropped); a `grocery_lists` row whose `id` is the root takes the path above; one whose `root_list_id` is the root goes through the tree plan with that single row (create, update or remove a stop, §5.17) and a rebind; `list_activity` rows of any list go into the root's feed. **A row below the root with `last_modified_by` = my uid** is this device's echo or another of this account's devices' write, which iCloud doesn't carry when one of them is an Android phone: it isn't applied but starts that tree's pull (§5.17; `requestTreePull`, one at a time per tree plus one more for rows that arrive during it), which reads it against what the device knows since the request (an upload its echo races is newer than the reply). Item rows and the root's own row keep echo suppression (review 2, S4).

### 4.4 Token refresh on the socket

After every session refresh, each joined channel receives `{"topic":"…","event":"access_token","payload":{"access_token":"<new jwt>"},"ref":"…"}`. Channels that are not joined are re-joined with the new token (`ServicesRealtimeClient.swift:228-242`).

### 4.5 Presence

The presence key is my user id (as returned by auth, lowercase). Track frame (`ServicesRealtimeClient.swift:274-286`):
```json
{"topic":"realtime:coop:<id>","event":"presence","ref":"…",
 "payload":{"type":"presence","event":"track","payload":{"name":"<display name or Someone>","shopping":false,"user_id":"<my uid>"}}}
```
(`ServicesSharedListSyncEngine.swift:1232-1236`). When shopping mode is entered or left, the track is re-sent with `shopping` true or false (`:1224-1230`).

Incoming:
- `presence_state`: `{"<key>":{"metas":[{…}]}}` replaces the state.
- `presence_diff`: `{"joins":{…},"leaves":{…}}` patches it.

The first meta per key is used (`ServicesRealtimeClient.swift:404-413,436-444`). "Online" is the set of `user_id` values. "Shopping now" is the members (excluding me) with `shopping == true`, shown by `name` (`ServicesSharedListSyncEngine.swift:316-325`).

### 4.6 Heartbeat and reconnect

- Every **25 s** the client sends `{"topic":"phoenix","event":"heartbeat","payload":{},"ref":"<n>"}`. If the previous heartbeat's reply (topic `phoenix`, matching `ref`) has not arrived by the next tick, the socket is treated as dead and reconnected (`ServicesRealtimeClient.swift:311-333,364-367`).
- Reconnect and rejoin backoff: 1, 2, 4, 8, 16, then 30 s for every later attempt. It resets on the first acknowledged join (`:455-486`).

### 4.7 Publication

`supabase_realtime` includes `grocery_lists`, `list_items`, `list_shares` and `list_activity` (`20260611111837_cooperative_lists_hardening.sql:432-451`; `platform-bindings.json`). Delivery is filtered by RLS using the joined JWT. The tables are published without a column list, so later columns (the tree columns on `grocery_lists`, the plan columns on `list_items`) arrive with no publication change (`trips-rls.test.mjs` "realtime publishes the new columns"); since `20261107150000` the SELECT policies resolve a stop to its trip, so a trip's member receives its stops' rows and plans, and stops receiving them when removed. Filters on `root_list_id=eq.<root>` and `list_id=in.(…)` (up to 100 values on hosted Realtime; a tree has at most 50 lists) are a ROLLOUT.md smoke check. `grocery_lists` and `list_items` keep the default replica identity, so a hard DELETE's event carries only the key and doesn't match a `root_list_id`/`list_id` filter; stops are soft-deleted (`deleted_at`, an UPDATE), and a tree pull removes anything gone. `list_rsvps` is **not** published; refetch it instead (§5.14).

Since `20261107160000` the publication also has `bills`, `bill_lines`, `bill_participants`, `bill_claims` and `bill_settlements`, without a column list (the migration adds them only where `supabase_realtime` exists; `bills-schema.test.mjs`). Each has default replica identity. Clients never delete their rows directly (soft delete, `parts = 0`), so the changes they cause are INSERTs and UPDATEs carrying `list_id`. Two things do hard-delete them, through the foreign keys' cascades: an owner's `DELETE` of a list (its policy allows it) and an account deletion. Realtime can't filter or authorise a DELETE, so those arrive as **key-only DELETE events** (the primary key, no `list_id`) that can reach any subscriber of the table, from any list: only UUIDs leak. Clients remove a deleted key they hold and **ignore keys they don't hold** (iOS does, `SharedBills.apply`). A server without the migration has no bill tables: the probe (§4.2) keeps their bindings out of the join.

Since `20261107170000` the publication also has `bill_recurrences` (no column list, default replica identity; `balances-schema.test.mjs`), and the new columns of `bills` and `bill_settlements` (`recurrence_*`, `group_id`, `paid_*`, `fx_date`, `status`, `confirmed_*`, `declined_at`, the two notify marks) arrive with no publication change. A server without it has no such table: the second probe keeps its binding out.

Since `20261107190000` the publication also has `plan_votes` (§2.13), without a column list and with default replica identity. Clients never delete a vote (taking one back is an UPDATE to `voted = false`), so the changes they cause are INSERTs and UPDATEs carrying `list_id`, filtered through RLS per subscriber. The server's clean-ups (a member leaving or removed, Stop Sharing, a list leaving its trip, hard deletes, account deletion) arrive as **key-only DELETE events** carrying only the random `id`, which can reach subscribers of other trips: remove a held row with that `id` and ignore unknown ids.

---

## 5. REST query patterns (exact)

`{id}` means the UUID string as sent by iOS (often uppercase). Android should send lowercase.

### 5.1 Share list: upsert the list row (owner)

```
POST /rest/v1/grocery_lists
Prefer: resolution=merge-duplicates,return=minimal
[ <list row> ]
```
The row comes from `SupabaseRows.list(list, userID:, soleWriter: true)` (`ServicesSupabaseManager.swift:407-441`):
```json
{"id":"…","name":"…","emoji":"…","list_type":"grocery","accent_color_hex":"#34C759",
 "is_permanent":false,"budget":null|12.5,
 "is_pinned":false,"is_archived":false,          // only when personal or owner copy
 "event_at":"…Z"|null,"event_place":"…"|null,    // always here (a sole-writer row, §5.2)
 "event_end_at":"…Z"|null,"place_name":…|null, …  // both platforms: the end and all six place_*, null when unset
 "user_id":"<my uid>"}
```
- The first share and the personal backup send this **sole-writer** row: every event column, `null` when unset (`SyncedListMetadata.soleWriterEventFields`, `ServicesListMetadataJournal.swift:62-73`). An event, end or place removed after a backup is then removed on the server before anyone joins. Any other full list row (`SupabaseRows.list` without `soleWriter`) carries the event columns only once set. Android: `SupabaseRows.list(soleWriter = true)` (`core/sync/…/SupabaseRows.kt:31-53`); its `soleWriterEventFields` (`core/sync/…/SyncedListMetadata.kt:50-59`) sends `event_at`, `event_end_at`, `event_place` and the six `place_*` (`SyncedPlace.CLEARED_COLUMNS`) as nulls under whatever is set, as iOS's does (`SoleWriterRowsTest`: `an event cleared before sharing is cleared on the server`, `an end date cleared…`, `a place cleared…`).
- The body is always a JSON array (bulk).
- There is no explicit `on_conflict`, so PostgREST uses the primary key `id`.
- The batch is a single statement: one rejected row fails the whole batch (`:1200-1213`).

**Trips (M5).** An owner's or personal row also carries the **structure group** `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent` (`SyncedListMetadata.structureFields`, `ServicesListMetadataJournal.swift:107-128`; `SupabaseRows.list`, `ServicesSupabaseManager.swift:493-499`): all four (ids lowercase, `null` for a missing one) once any is set, none for a list that was never in a trip. The first share's and a tree upload's sole-writer rows always have all four, `null` when unset, so the shared row takes the local shape. **The personal backup's rows have them only once set** (`SupabaseRows.list(backup: true)`): a device that hasn't yet received a move of the list into a shared trip must not move it back out (the guard allows the owner). The exception is a list whose last backup from **this device** sent a shape (its ledger fingerprint starts `tree:`, §8): with no shape now it sends all four as `null` (`structureBackedUp: true`), so a list moved out of a personal trip and turned back into a plain list leaves the old root's tree, whose live rows count toward `too_many` (review 2, S3). A list moved out only keeps its `layout`, so its row carries all four anyway. An editor's or viewer's row never has them. `root_list_id` is sent with the group but the server sets it. A stop's full row (owner):
```json
{"id":"…","name":"Rome","emoji":"🧭","list_type":"general","accent_color_hex":"#2DD4BF","is_permanent":false,
 "budget":null,"is_pinned":false,"is_archived":true,
 "event_at":"2026-06-01T10:00:00Z","event_end_at":"2026-06-04T10:00:00Z","event_place":"Rome",
 "place_name":"Rome","place_lat":41.893,"place_lng":12.483,"place_address":"Lazio, Italy","place_maps_id":null,"place_tz":"Europe/Rome",
 "layout":"itinerary","parent_list_id":"<trip>","root_list_id":"<trip>","sort_order_in_parent":0,"user_id":"<me>"}
```
**Parents first.** `upsertListRows` sends `SupabaseManager.listBatches(rows)` (`ServicesSupabaseManager.swift:1386-1452`) instead of `columnGroups`: rows in layers by their parent within the batch (a row whose parent isn't in the batch is layer 0), each layer split by key set, one POST per element in order, so a parent is always written before a child (the guard reads a parent as the statement's earlier rows left it, `parent_missing`). Vector: `[C(parent B, +event_at), A(root), B(parent A), D(parent A, +event_at)]` → `[[A], [B], [D], [C]]`. Item rows keep `columnGroups`. Android: `SupabaseRows.listBatches` in `core/sync` (`SupabaseRows.kt`), used by `SupabaseRest.upsertListRows` and `upsertTreeListRows`; structure columns only in the owner/personal branch of `SupabaseRows.list` (`soleWriter` all four, `backup` only once set).

**Sharing a trip** (`shareTree`) sends every list of the tree as sole-writer rows in one `upsertListRows`, bootstraps the owner membership on the **root** only (a stop's is refused, §2.3), then reads the live rows under the root (§5.17 with no known ids) and, for each one not in the local tree (`TripTreeSync.shareCleanup`; the backup never deletes): a personal list on the device (moved out since its backup) → its sole-writer row with its own shape; a shared copy on the device in another of the owner's trips (moved there, upload pending) → its upload there (§5.19); a row no list on the device has (a stop deleted while the trip was personal) → tombstoned (§5.18). A list on the device is never tombstoned. Then it upserts every list's items (§5.2), and creates the invite on the root.

### 5.2 Upsert item rows (insert / full body)

```
POST /rest/v1/list_items
Prefer: resolution=merge-duplicates,return=minimal
[ <item row>, … ]
```
The item row comes from `SupabaseRows.item` + `SyncedItemFields.fullBodyFields` (`ServicesSupabaseManager.swift:443-457`; `ServicesSharedListItemMerge.swift:362-392`):
```json
{"id":"…","list_id":"…","user_id":"<my uid>","source":"manual","added_by":"<my display name>"|null,
 "name":"…","emoji":"🍎"|"","quantity":1,"unit":"each","category":"produce","is_checked":false,"sort_order":3,
 "notes":null,"price":null,"recipe_source":null,"checked_by":null,"checked_at":null,
 "assignee_id":"<uuid>"|null,"assignee_name":"…"|null,   // pair only when either is set (*)
 "due_at":"…Z",                                            // only when set (*)
 "link":"https://…",                                       // only when set (*)
 "crossed_out_at":"…Z"|null,"crossed_out_by":"…"|null}     // pair only when either is set (*)
```
(*) In a sole-writer row, always, `null` when unset (below). `deleted_at`, `updated_at`, `created_at`, `version` and `last_modified_*` are never sent.

Plan fields (M5, `20261107150000`) are optional columns in **groups**, each only once any of it is set (`SyncedItemFields.planBodyFields`, `ServicesSharedListItemMerge.swift:534-561`): **times** `start_at`, `end_at` (whole-second `Z`), `duration_minutes`, `day_date` (`"yyyy-MM-dd"`), all four with explicit nulls when any is set; **place** the six `place_*` (as lists'); **cost** `cost_minor` (a JSON integer, minor units) and `currency`; `booking_ref`; `travel_mode_to_next`. A list that never planned sends none of these keys.

The **link price** (M9e, `20261107200100`) is one more optional group: `link_price_minor` (a JSON integer, minor units), `link_price_currency`, `link_price_at` (whole-second `Z`) and `link_price_key`, all four only once set (§2.2). An item whose link never had a price sends none of these keys.

**Two shapes of full row.**
- **A shared list's full row** (the insert of an item the server hasn't seen, or the fallback when a PATCH matched no live row, §5.3) carries the optional columns `assignee_*`, `due_at`, `link`, `crossed_out_*`, the plan groups and the link price group only once set. Such a row can land on a row other members write, and a merge-duplicates upsert with `null` would erase what they set.
- **A sole-writer row** (`SupabaseRows.item(…, soleWriter: true)`, `ServicesSupabaseManager.swift:407-417, :443-457`; `SyncedItemFields.soleWriterBodyFields` and `optionalColumns`, `ServicesSharedListItemMerge.swift:348-360, :385-392`) carries every one of them, `null` when unset. Only the first share (`ItemAttribution.firstPushRow(…, soleWriter: true)`, §9) and the personal backup (§8) send it. Those are the owner's own rows: nobody else writes them yet, and they are the same ids (a shared list keeps its personal ids). Without the nulls, a value cleared after a backup (a restored cross-out, a removed link, due date or assignee) survives on the server, and the sharer's first pull, whose baseline is the local copy it sent, brings it back to every member (M2 review item 2; `SoleWriterRowsTests.aCrossOutRestoredBeforeSharingIsNotCrossedOutOnTheServer` and `aLinkDueDateOrAssigneeClearedBeforeSharingIsClearedOnTheServer`).
- Android: `SupabaseRows.item(soleWriter = true)` (`core/sync/…/SupabaseRows.kt:65-80`), `SyncedItemFields.soleWriterBodyFields` and `OPTIONAL_COLUMNS` (`core/sync/…/SyncedItemFields.kt:141-144`, `:227-235`), `ItemAttribution.firstPushRow(soleWriter = true)`; the first share (`SharedListSyncEngine.shareList`, `core/data/…/SharedListSyncEngine.kt:663-671`) and `PersonalBackup.Snapshot.of` (`core/data/…/PersonalBackup.kt:50-60`) pass it.

**Planned meals** (`20261226100000`): `meal` and `meal_shopping` are deliberately **not** in `optionalColumns` / `OPTIONAL_COLUMNS`. An item that never had one sends neither key in any body, so its rows are V1's exactly and work on a server without the columns. Once an item has had one, its sole-writer row always carries the key, `null` when it was taken away (§16.2).

**Why nulls, and the rollout order (the decision).** A body naming a column the server lacks is refused with `PGRST204`, and that fails the whole bulk upsert: with sole-writer rows, every first share and every backup on such a server, not only the rows that use the feature. So a column joins `optionalColumns` only once its migration is live in production or `supabase/ROLLOUT.md` requires it before the apps ship. Today `assignee_*` (20261017120000) and `due_at` (20261019120000) are live, and `link` (20261107120000) and `crossed_out_*` (20261107130000), like the list's end and place (20261107140000), must be pushed before any build of this release reaches anyone, TestFlight included. M5 adds the fourteen plan columns to `optionalColumns` (`ServicesSharedListItemMerge.swift:564-570`) and the four tree columns to every sole-writer list row, so `20261107150000` must be live before a build with trips ships (ROLLOUT). M9e adds the four `link_price_*` columns (`20261107200100`), so that migration must be live before any build of this release ships (ROLLOUT). The alternative, seeding the first share's baselines from the rows the server returns (`return=representation`) and PATCHing the differences, was rejected: it leaves the backup copy stale, costs a second request per stale item after every share (and shows the stale value to an early joiner until it lands), and adds a new step to the share path on both platforms, for a risk the rollout order already removes.

`crossed_out_by` is `null` on a personal list's backup, which never signs a cross-out.

A bulk body must have one key set for all its rows. A shared list's rows with optional keys are split into groups by key set, one POST per group (§10, invariant 15), and are never filled in with `null` (`bulkItemRowsWithCrossOutGoInTheirOwnColumnGroup`). A sole writer's rows all carry every key, so they form one group. The groups are iOS `SupabaseManager.columnGroups` and Android `SupabaseRows.columnGroups` (`core/sync/…/SupabaseRows.kt`), sent by `SupabaseRest.upsertListRows`/`upsertListItemRows` (`core/network/…/SupabaseRest.kt:87-101`).

When a list is first shared, `added_by` is attributed to the sharer's display name for items that have none (`ItemAttribution.firstPushRow`, `ServicesSharedListItemMerge.swift:477-487`). Personal backup sends items in chunks of 400 (§8).

### 5.3 Field-level item PATCH (edits after the server has seen the item)

```
PATCH /rest/v1/list_items?id=eq.{id}&deleted_at=is.null&select=id
Prefer: return=representation
{ <changed columns only> }
```
(`ServicesSupabaseManager.swift:1178-1187`). The patch is built by `SyncedItemFields.changes(since: baseline)` (`ServicesSharedListItemMerge.swift:212-239`):
- Possible columns: `name`, `emoji`, `quantity`, `unit`, `category`, `sort_order`, `notes`, `price`, `recipe_source`, `due_at`, `link`, `crossed_out_at`, `crossed_out_by`.
- **`is_checked`, `checked_by` and `checked_at` are always sent together** if any one of them changed.
- **`assignee_id` and `assignee_name` are always sent together.**
- **`crossed_out_at` and `crossed_out_by` are always sent together** if either changed (`ServicesSharedListItemMerge.swift:297-300`): a whole-second `Z` string and the display name, or both `null` to restore. Checking a crossed-out item sends the check group and both cross-out nulls in one PATCH, because a tick clears the cross-out locally first (`ModelsListItem.swift:138-139`). The server's trigger would clear it anyway (§2.2).
- **`link` is its own field.** It is sent as its string, or as an explicit `null` when cleared.
  - It's never tied to another column, but it rides in the same PATCH as any other fields that changed
    with it (iOS `ServicesSharedListItemMerge.swift:264`; Android `SyncedItemFields.changes`,
    `core/sync/…/SyncedItemFields.kt:133-134`).
  - On a server without `20261107120000`, `PGRST204` therefore holds back every pending edit of that
    item until the migration is deployed. ROLLOUT's "migration first" order prevents this, and there's no
    runtime fallback, as with `due_at`.
  - Known gap, shared with `due_at`, `assignee_*` and the cross-out pair: a shared list's full upsert
    used when there's no baseline (`ServicesSharedListSyncEngine.swift:1655-1665`) can't clear a link,
    so a link cleared then can come back on the next pull. It leaves unset columns out on purpose, since
    other members write that row (§5.2). The first share and the personal backup don't have the gap:
    they send sole-writer rows.
- **Plan groups** (M5, `changes(since:)`, `ServicesSharedListItemMerge.swift:649-656`): the times group (all four), the place (all six, nulls when cleared) and the cost pair go whole when any of their fields differs; `booking_ref` and `travel_mode_to_next` alone. A group that differs always has a value on one side, so an item that never planned never sends their keys. Example, a plan moved to 3 June keeping 10:30 Rome time: `{"start_at":"2026-06-03T08:30:00Z","end_at":null,"duration_minutes":90,"day_date":"2026-06-03"}`.
- Nulls are explicit.

Response handling:
- `[]` (no live row matched): fall back to the full-body upsert (§5.2). Because the upsert omits `deleted_at`, a remotely deleted item stays deleted (`ServicesSharedListSyncEngine.swift:1610-1628`).
- A non-empty array is an acknowledgement.

**Tick PATCH, new apps (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).**
- Request: `select=id,is_checked,tick_pending_by,crossed_out_at`.
- Pending: `tick_pending_by` = me and `is_checked` false.
- Refused: `is_checked` differs from what was sent and no pending is mine. Revert locally and show the refusal text.

### 5.4 List metadata PATCH (shared list, owner or editor)

```
PATCH /rest/v1/grocery_lists?id=eq.{id}&deleted_at=is.null&select=id
Prefer: return=representation
{ <changed of: name, emoji, accent_color_hex, budget, event_at, event_end_at, event_place, place_*> }
```
The event columns go in two **groups**, each PATCHed whole when any of it changed (M4 design §1.6): the dates (`event_at`, plus `event_end_at` once either side has an end) and the place (`event_place`, plus all six `place_*` once either side has a place, `null` for each missing optional and all six `null` when cleared). iOS `changes(since:)` (`ServicesListMetadataJournal.swift:93-119`); Android `SyncedListMetadata.changes` (`core/sync/…/SyncedListMetadata.kt:85-101`).
(`ServicesSupabaseManager.swift:1190-1198`; `ServicesListMetadataJournal.swift:58-72`). `user_id`, `is_pinned`, `is_archived` and `deleted_at` are never sent here. An empty array means "no longer editable", which iOS reports as 403.

**Structure (M5, owner only).** The owner's patch adds the structure group (all four) when it differs from the baseline (`changes(since:includeStructure:)`, `ServicesListMetadataJournal.swift:192-198`, with `includeStructure: shareRole == "owner"`, `ServicesSharedListSyncEngine.swift:1060`); no one else ever sends a structure column. A patch with structure columns uses `select=id,layout,parent_list_id,root_list_id,sort_order_in_parent` and returns the stored shape (`patchListMetadataRow`, `ServicesSupabaseManager.swift:1365-1381`, `RemoteListShape`). If it differs from what was sent (the server corrected the root, kept a trip's layout, or kept an editor's shape), the client applies it and acknowledges it as the baseline: **the server's shape snaps back** (`ListMetadataJournal.acknowledge(_:listID:storedShape:)`). A **refusal** (HTTP 400 `{"code":"23514","message":"clearlist_tree: …","hint":"…"}`, `SupabaseError.isTreeRefusal`, `ServicesSupabaseManager.swift:600-617`) drops only the structure part: the pending entry's shape goes back to its baseline's (`dropStructure`), the rest is sent again, the local list snaps back, and a tree pull is scheduled. A plain CHECK violation (also 23514, no `clearlist_tree:` message) is an ordinary error. Moving a leaf stop out of a shared trip is online only: `PATCH` `{"layout":…,"parent_list_id":null,"root_list_id":null,"sort_order_in_parent":null}`, then the local copy is detached (new ids) (`moveStopOutOfSharedTrip`, `:865-888`).

### 5.5 Fetch a list row

`GET /rest/v1/grocery_lists?id=eq.{id}&select=*`. An empty array means no access, i.e. revocation (`ServicesSupabaseManager.swift:1080-1086`; `ServicesSharedListSyncEngine.swift:1166-1175`).

### 5.6 Item pull: delta cursor and keyset pagination

`ServicesSupabaseManager.swift:1093-1150`.

First page:
```
GET /rest/v1/list_items?list_id=eq.{id}&select=*&order=updated_at.asc,id.asc&limit=500[&updated_at=gt.<since>]
```
Next pages add:
```
&or=<percent-encoded>(updated_at.gt."<last.updated_at>",and(updated_at.eq."<last.updated_at>",id.gt.<last.id lowercase>))
```
- `<since>` is the per-list cursor formatted as `yyyy-MM-ddTHH:mm:ssZ`, **with the fraction dropped**. This deliberately overlaps by under one second; re-applying a row is idempotent.
- The keyset timestamp is the server's own string **verbatim**, so microseconds are preserved. Double quotes and backslashes are stripped from it, and the id is reduced to hex digits and `-`.
- Percent-encoding: everything except the RFC 3986 unreserved set `A-Za-z0-9-._~` (`:881-885`).
- A page with fewer than 500 rows is the last page. The 500 limit stays below PostgREST's default `max_rows` of 1000. A page that does not advance the cursor is an error, and at most 2000 pages are fetched.
- **Tombstones are included.** All pages are collected before anything is applied.

Cursor rules (`ServicesSharedListSyncEngine.swift:1156-1215,1871-1913`):
- Stored per list as `clearlist.sharedSync.<scope>.<LIST-UUID>`.
- Advances only to the maximum `updated_at` actually received by a **completed** pull. Realtime events never advance it.
- No cursor means a full pull.
- After a full pull, local items missing from the server are pushed as inserts (unless the user is a viewer).
- Reset to a full pull: when joining or re-joining, on a role change, on viewer edits, when baselines are seeded, and during a 1-hour forced-full window after de-duplication.

The fetch row decodes into `RemoteListItem`: `id`, `list_id`, `name`, `emoji?`, `quantity`, `unit`, `category`, `sort_order`, `is_checked`, `checked_at?`, `checked_by?`, `notes?`, `price?`, `recipe_source?`, `deleted_at?`, `updated_at`, `last_modified_by?`, `added_by?`, `created_at?`, `assignee_id?`, `assignee_name?`, `due_at?`, `link?`, `crossed_out_at?`, `crossed_out_by?`, and (M5) `start_at?`, `end_at?`, `duration_minutes?`, `day_date?`, `place_name?`, `place_address?`, `place_lat?`, `place_lng?`, `place_maps_id?`, `place_tz?`, `booking_ref?`, `cost_minor?` (a JSON number), `currency?`, `travel_mode_to_next?` (`ServicesSupabaseManager.swift:310-391`). `RemoteList` adds `layout?`, `parent_list_id?`, `root_list_id?`, `sort_order_in_parent?`; servers before `20261107150000` send none of them. Servers before `20261107120000` send no `link` key, and servers before `20261107130000` send neither cross-out key (Android `RemoteListItem.link`, `crossedOutAt` and `crossedOutBy`, `core/sync/…/RemoteListItem.kt:35-39`, default to null).

### 5.7 Soft-delete an item

```
PATCH /rest/v1/list_items?id=eq.{id}&select=id
Prefer: return=representation
{"deleted_at":"<now Z>"}
```
- A non-empty array means done.
- `[]` leads to a check: `GET /rest/v1/list_items?id=eq.{id}&select=deleted_at`. No row, or `deleted_at` already set, counts as done. A live row we cannot change means we may have been demoted, so members are refetched and the tombstone stays queued (`ServicesSupabaseManager.swift:1156-1174`; `ServicesSharedListSyncEngine.swift:1319-1354`).
- The delete waits until any in-flight insert of that item finishes. Viewers never send deletes.
- An activity entry `"deleted"` is posted before the delete (`ServicesSharedListSyncEngine.swift:665-690`).

**Soft-delete, new apps (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).**
- Request: `PATCH list_items?id=eq.{id}&select=id,deleted_at` (`Prefer: return=representation`).
- A row with `deleted_at` null means **refused**. Restore the item locally, drop the tombstone, and show the refusal text.
- Older apps keep `select=id`: a refused removal is acknowledged and the item comes back at the next pull.

### 5.8 Merge semantics (Android must match)

- **Per-field three-way merge.** The baseline is the last server state seen. Remote values win for every field the user did not change locally since the baseline (`ServicesSharedListItemMerge.swift:160-187`).
  - `(is_checked, checked_by, checked_at)` merge as one unit.
  - `(assignee_id, assignee_name)` merge as one unit.
  - `(crossed_out_at, crossed_out_by)` merge as a third unit, **independent of the check group** (`ServicesSharedListItemMerge.swift:332-344`), with one exception: **when the remote tick wins** (the check group comes from the remote, which is checked, and the base wasn't), the remote pair is taken too. The server's trigger has already cleared it, so a local cross-out sent then would only be dropped, yet the write would restamp `last_modified_by` with this user, and `clearlist_prepare_list_notification`'s `ticked` CTE (which filters on `last_modified_by = p_actor`) would report the other person's tick in this user's next "collected" batch (M2 review item 4). So nothing is sent (`aRemoteTickTakesTheRemoteCrossOutSoNothingIsSent`). A local tick still sends the cross-out nulls with it. A cross-out already in flight when the tick lands is dropped by the trigger; until the next pull that copy holds both and shows the item as collected, because a tick wins (`isCrossedOut = crossedOutAt != nil && !isChecked`, `ModelsListItem.swift:108`; `aTickOnOneDeviceAndACrossOutOnAnotherShowAsCollected`). Android: `SyncedItemFields.merging` (`core/sync/…/SyncedItemFields.kt:79-96`).
- **`link`** is an ordinary field. It merges on its own, like `notes` (Android `SyncedItemFields.merging`, `core/sync/…/SyncedItemFields.kt:66-67`).
- **Lists:** the same rule over `{name, emoji, accent, budget}`, and two merge groups: the dates (`event_at`, `event_end_at`) and the place (`event_place` and the six `place_*`). A group with any local change keeps all its local fields, so a text edit and a place pick (or a start and an end) made on two devices never mix. With no baseline, the server copy wins (`ServicesListMetadataJournal.swift:67-91`; Android `SyncedListMetadata.merging`, `core/sync/…/SyncedListMetadata.kt:57-77`). Remote places are re-bounded on receive (`ServerBounds.place`, rounding is idempotent), so another writer's extra decimals are no local edit (`from(remote)`, `:152-165`).
- **Plan groups (M5)** merge each as a whole (`ServicesSharedListItemMerge.swift:509-523`): times (`start_at`, `end_at`, `duration_minutes`, `day_date`), place, cost (`cost_minor`, `currency`); `booking_ref` and `travel_mode_to_next` alone. Two members moving one plan to different days: the PATCH that lands last wins for the whole times group, never one member's day with the other's time. Remote plan values are re-bounded on receive (`setPlan`), so another writer's extra decimals or a lowercase currency are no local edit.
- **Structure group (M5)** merges as a whole for the owner; every other copy takes the server's shape before the merge, always (`applyRemoteList`, `ServicesSharedListSyncEngine.swift:1330-1352`). A list whose parent changed is filed (it joined a trip) or un-filed (it left one).
- **Unknown remote values:** an unknown `category` keeps the local category; an empty or null `emoji` keeps the local emoji (`ServicesSharedListItemMerge.swift:140-145`). Numbers are clamped.
- **Echo suppression:** ignore realtime rows where `last_modified_by == me`.
- **Outbound timing:** a 400 ms debounce after local saves (`ServicesSharedListSyncEngine.swift:864-872`). Hot paths (add, toggle, assign) push immediately and post activity (`:622-653`). One request is in flight per item at a time, and edits are journalled before I/O (`ServicesOfflineItemJournal.swift`).
- **Offline:** queued upserts, tombstones and metadata patches persist and replay on foreground, reconnect and launch. Order: metadata, then deletes, then upserts (`ServicesSharedListSyncEngine.swift:1362-1400`).

### 5.9 Activity feed

- **Write** (best effort; errors ignored; `ServicesSupabaseManager.swift:1055-1068`):
  ```
  POST /rest/v1/list_activity
  Prefer: return=minimal
  {"list_id":"…","user_id":"<me>","user_name":"<my name|Someone>","action":"added","item_name":"…"?,"item_emoji":"…"?,"target_name":"…"?}
  ```
  The server overwrites `user_name`.
  Actions posted by iOS:
  - `added`: new item
  - `checked` / `unchecked`: toggle
  - `deleted`
  - `claimed`: assigned to me
  - `assigned`: assigned to another; `target_name` = their name
  - `unassigned`
  - `left`: posted **before** leaving through the DELETE below; never when leaving through `clearlist_leave_list` (§3.34), which writes it
  - `joined`: posted by `accept_invite`
  - `owner_changed`, `became_owner`, `admin_added`, `admin_removed`: server only (§2.5)

  Bulk "share out" and "take turns" assignments post no feed entries (`ServicesSharedListSyncEngine.swift:642-660`).
- **Read:** `GET /rest/v1/list_activity?list_id=eq.{id}&order=created_at.desc&limit=50&select=*` (`ServicesSupabaseManager.swift:1070-1076`). Unknown actions are dropped (`ServicesSharedListSyncEngine.swift:1278-1299`).

### 5.10 Owner soft-delete of a whole list

Used after Stop Sharing, when the list is deleted (`ServicesSupabaseManager.swift:714-720`):
```
PATCH /rest/v1/grocery_lists?id=eq.{id}                        Prefer: return=minimal  {"deleted_at":"<now Z>"}
PATCH /rest/v1/list_items?list_id=eq.{id}&deleted_at=is.null   Prefer: return=minimal  {"deleted_at":"<now Z>"}
```

**Trips (M5).** Deleting a trip runs Stop Sharing on the root (one membership DELETE cuts the tree), then this soft delete of the old root id: the server's `grocery_lists_tree_delete` soft-deletes every stop and sub-stop and tombstones their plans; the local tree is deleted (`deleteList`, `ServicesSharedListSyncEngine.swift:627-669`). Deleting one stop is §5.18.

### 5.11 Owner membership bootstrap

`ServicesSupabaseManager.swift:910-932`:
```
POST /rest/v1/list_shares   Prefer: return=minimal
{"list_id":"…","user_id":"<me>","role":"owner","display_name":"<name ≤200>"?}
```
- **409 means the row already exists**, which is fine. A plain insert is used because any ON CONFLICT form fails RLS until the row exists.
- Then, if a name is known:
  ```
  PATCH /rest/v1/list_shares?list_id=eq.{id}&user_id=eq.{me}   Prefer: return=minimal   {"display_name":"…"}
  ```

### 5.12 Members

- `GET /rest/v1/list_shares?list_id=eq.{id}&order=joined_at.asc&select=*`. Decodes `id`, `list_id`, `user_id`, `role`, `display_name?`, `alerts_muted?` (`ServicesSupabaseManager.swift:190-206,1011-1017`).
- My memberships, used to import lists shared with me or created elsewhere: `GET /rest/v1/list_shares?user_id=eq.{me}&select=*` (`:1001-1008`; import logic `ServicesSharedListSyncEngine.swift:1082-1120`).
- Change role (owner only): `PATCH /rest/v1/list_shares?list_id=eq.{id}&user_id=eq.{uid}` with `{"role":"editor"|"viewer"}`. There is no Prefer header (`:1019-1025`).
- Remove a member (owner): `DELETE /rest/v1/list_shares?list_id=eq.{id}&user_id=eq.{uid}`.
- Leave (member): post activity `left`, then `DELETE /rest/v1/list_shares?list_id=eq.{id}&user_id=eq.{me}`. The local copy is deleted (`:1036-1043`; `ServicesSharedListSyncEngine.swift:504-518`).
- **From `20261217120000`** (once the §3.31 probe answers present), builds change roles, remove members and leave through the RPCs instead: §3.32, §3.33 and §3.34 (for everyone, the owner included; no `left` post of their own), transfer through §3.35 and read the People sheet's flags and the successor from §3.31. Older builds' three requests above keep working unchanged for the owner and for members leaving; the server refuses an owner PATCH that makes or unmakes an `owner` row and an owner DELETE of their own row alone (§2.3), which no build sends.
- **The owner can change.** Read the owner from the members (`role` `owner`, or §3.31's `ownerId`) and from `grocery_lists.user_id` on every pull; never cache "I own this" past a members refresh. An owner whose own membership row is gone, or whose list GET comes back empty, has left (on another device) or been succeeded: treat it as revocation, as a member does.
- Stop sharing (owner):
  1. `DELETE /rest/v1/share_invites?list_id=eq.{id}`. If this fails, abort without touching memberships.
  2. `DELETE /rest/v1/list_shares?list_id=eq.{id}`.

  Afterwards the local copy becomes personal and gets **new UUIDs** for the list and every item. The server row is left orphaned, or soft-deleted if the user was deleting the list (`ServicesSupabaseManager.swift:1049-1052`; `ServicesSharedListSyncEngine.swift:522-574`).
- Revocation is detected when the list GET is empty, a non-owner sees `deleted_at` set, or my own membership row disappears. The local list is then archived read-only, with local-only role `"revoked"` (`ServicesSharedListSyncEngine.swift:1033-1039,1251-1262`).
- **Trips (M5): tree-wide.** Members, roles, invites, leave and Stop Sharing are the root's (memberships exist only there). Leaving deletes every list of the tree locally (`leaveList`, `ServicesSharedListSyncEngine.swift:560-581`); Stop Sharing detaches every list with new ids, parents and roots rewritten (`stopSharing`, `:584-622`; `TripTreeEdits.reidentify`); revocation revokes every list, the root archived and stops still filed (`handleRevocation`, `:1360-1365`; `TripTreeSync.revoke`); a role change reaches every stop (`setTreeShareRole`, `:1503-1505`). Mute and RSVP on the root (§3.7, §3.8).

### 5.13 Invites

- Create: §6.
- List active invites (owner):
  ```
  GET /rest/v1/share_invites?list_id=eq.{id}&used_by=is.null&revoked_at=is.null&expires_at=gt.<now Z>&order=created_at.desc&select=*
  ```
  (`ServicesSupabaseManager.swift:970-977`)
- The Groups tab's Invitations (V2; `inviteLinks`, both phones), owner only, one read for all owned shared lists, used and revoked rows included, run out up to 7 days ago:
  `GET /rest/v1/share_invites?list_id=in.({id},…)&expires_at=gt.<now-7d Z>&select=id,list_id,created_at,expires_at,used_by,revoked_at,use_count,max_uses`
- Revoke: `PATCH /rest/v1/share_invites?id=eq.{inviteId}` with `Prefer: return=minimal` and `{"revoked_at":"<now Z>"}` (`:979-987`).

### 5.14 RSVPs

- Read: `GET /rest/v1/list_rsvps?list_id=eq.{lowercase id}&select=user_id,status` returns `[{user_id, status}]` (`ServicesSupabaseManager.swift:784-790`).
- Write: §3.8.
- Display labels: `going` → "Going", `maybe` → "Maybe", `not_going` → "Can't" (`ViewsListEventSheet.swift:12-30`).

### 5.15 Recipes (deep link `clearlist://recipe?code=XXXXXXXX`)

```
GET /rest/v1/recipes?share_code=eq.<code>&select=*
GET /rest/v1/recipe_ingredients?recipe_id=eq.<id>&order=sort_order.asc&select=*
```
- Headers: `apikey`, `Accept: application/json`, and `Authorization: Bearer <valid user JWT, or the anon key>` (`ServicesSupabaseManager.swift:832-877`).
- The code is percent-encoded to the unreserved set.
- After importing:
  ```
  POST /rest/v1/recipe_imports   Prefer: return=minimal
  {"recipe_id":"…","user_id":"<me>","list_id":"…"?}
  ```
  Errors are ignored (`:889-895`; `ContentView.swift:771-810`).
- Imported items are created with name, quantity (default 1), unit (default `"each"`), and `recipe_source` = the recipe title.

### 5.17 Tree pull (M5)

```
GET /rest/v1/grocery_lists?root_list_id=eq.<root lowercase>&or=(deleted_at.is.null,id.in.(<known ids>))&select=*&order=id.asc&limit=100
GET /rest/v1/grocery_lists?root_list_id=eq.<root lowercase>&deleted_at=is.null&select=*&order=id.asc&limit=100      (no known ids)
```
`fetchTree(rootID:knownIDs:)` (`TripTreeSync.treePath`): every **live** row below a trip's root (at most 50: the guard's `too_many` counts live rows), plus the tombstones of `<known ids>`, the tree's lists on this device (lowercase, sorted, unique, without the root). Deleted stops pile up without bound, so tombstones are never fetched wholesale. A reply of 100 rows is **incomplete** (`TripTreeSync.isCompletePull`): its creates and updates apply, but nothing is concluded from absence. `reconcileTree` first fetches the root (§5.5: revocation, metadata), then this, then turns it into a plan (`TripTreeSync.plan`, `ServicesTripTreeSync.swift`):

| Local | Remote | Outcome |
|---|---|---|
| — | live | create the stop (parents first): the server's metadata and shape, filed, the root's sharing; the server's copy is its baseline; a full item pull |
| live | live | merge metadata and structure (§5.8); with no baseline the server's copy wins |
| live | tombstoned | delete the stop locally, with its sub-stops (no request) |
| live, a server baseline | absent | member: delete locally; **owner: detach** it as a personal top-level list (another owner device moved it out; only a tombstone deletes on the owner's devices, whose deletes iCloud mirrors) |
| live, no server baseline | absent | owner: upload it (§5.19); **member: delete locally** (a member keeps only what the server has) |
| changed on this device since the fetch began | live or absent | nothing (the reply is older); a tombstone still deletes |
| — | tombstoned | nothing |
| live, its parent tombstoned | — | delete locally |
| live, its parent neither here nor in the reply | — | member: delete locally; **owner: nothing** (the parent hasn't reached this device yet) |
| member: a list not in `<known ids>` (it reached this device after the request: iCloud from the member's other iPhone) | absent | nothing (the reply may predate its row) |

A "server baseline" is a state the server was seen to hold (pulled, adopted or acknowledged), not a baseline seeded for a copy iCloud delivered (`ListMetadataJournal.hasServerBaseline`). Items are then pulled per list (§5.6), root first. On the owner's devices, personal lists under the shared root (stops iCloud brought after the share) are asked about in the same request and join the tree first; one whose row is tombstoned takes new ids derived from its old ones (SYNC_SPEC §11.7). Android: `SupabaseRest.fetchTree`/`treePath`/`isCompletePull` (`core/network/…/SupabaseRest.kt`, `TREE_PAGE_LIMIT` 100), `TripTreeSync.plan` (`core/data/…/TripTreeSync.kt`), applied by `SharedListSyncEngine.reconcileTree`/`applyTreePlan` (`core/data/…/SharedListSyncEngine.kt`); `ListMetadataJournal.hasServerBaseline` (`core/sync/…/ListMetadataJournal.kt`, `seededKeys`).

### 5.18 Stop delete (M5)

```
PATCH /rest/v1/grocery_lists?id=eq.<stop lowercase>   Prefer: return=minimal   {"deleted_at":"<queued instant Z>"}
```
`softDeleteListOnly` (`ServicesSupabaseManager.swift:857-861`), owner only. The server soft-deletes the stop's sub-stops with the same instant and tombstones the plans of each, so every member's pull and realtime remove them; the client sends no item tombstones. The delete is queued before the local subtree delete (`treeListsWillBeDeleted`, `ServicesSharedListSyncEngine.swift:842-862`; `QueuedListDelete` persisted at `clearlist.coopQueue.<scope>.listDeletes`, an absent key or a body without `listDeletes` decoding as empty), with the instant of the delete so a retry sends the same one. Any 2xx is done (a row already gone, or never uploaded, still answers 204); 401, 408, 409, 429, 5xx and offline keep it queued; any other 4xx drops it. `flushQueues` order: metadata, **list deletes**, item deletes, upserts. The tombstone is queued for every stop deleted on the owner's device, whether or not this device saw it acknowledged (another owner device may have uploaded it). Android: `SupabaseRest.softDeleteListOnly`, `SharedListSyncEngine.treeListsWillBeDeleted`/`deleteStop`/`sendQueuedListDelete`, `ListDeleteQueue`/`QueuedListDelete` and `TripTreeSync.listDeleteOutcome`/`stopDelete` (`core/data/…/TripTreeSync.kt`), persisted under the same key.

### 5.19 Tree uploads (M5)

```
GET  /rest/v1/grocery_lists?id=in.(<ids lowercase, sorted>)&select=*
POST /rest/v1/grocery_lists?select=*   Prefer: resolution=merge-duplicates,return=representation   [<sole-writer list rows>]
```
`fetchListRows` reads each list's row before it's uploaded (owner only; their rows are readable live or tombstoned, wherever they live), and `TripTreeSync.uploadChecks` decides, with whether this device put the list in the tree (an add, a move in, a re-adoption; persisted until it lands): no row → upload; tombstoned under this root → delete locally; tombstoned elsewhere → new ids (`readoptedID`), then upload, if this device put it here, else nothing; live under this root → upload if this device put it here, else take the server's row (another device uploaded it); live elsewhere → upload (it moves) if this device put it here, else nothing (a stop moved out online on another device, which iCloud will settle). A child waits, or is deleted, with its parent. Then `upsertTreeListRows`: the rows of §5.1 as **sole-writer** rows (every optional column, structure included, null when unset), batched parents first, returning the stored rows: a returned row with `deleted_at` set met a tombstone (merge-duplicates keeps it) and is deleted locally, not accepted. A bulk refused by the tree guard (`23514 clearlist_tree:`) is retried row by row; a refused row's list is detached as a personal top-level list, never retried. The accepted lists' items follow as sole-writer first-push rows (§5.2). Android: `SupabaseRest.fetchListRows`/`upsertTreeListRows` (`Prefer` `UPSERT_REPRESENTATION`), `TripTreeSync.uploadCheck`/`uploadChecks`/`uploadRows`/`readoptedId`, `SharedListSyncEngine.uploadTreeLists`; a refusal is `SupabaseError.TreeRefused(hint)` (`core/network/…/SupabaseError.kt`, `isTreeRefusal`, `treeRefusalHint`), decoded in `SupabaseError.http` for every REST reply.

### 5.20 Bills (M7)

Design §7.2 (the design calls this §5.17, which M5's tree pull took). Shared-list bills only; columns and rules in §2.11.

```
GET   /rest/v1/bills?list_id=eq.<L>&deleted_at=is.null&order=id.asc&limit=1000[&id=gt.<last>]
GET   /rest/v1/bill_lines?list_id=eq.<L>&deleted_at=is.null&order=id.asc&limit=1000[&id=gt.<last>]
GET   /rest/v1/bill_participants?list_id=eq.<L>&deleted_at=is.null&order=id.asc&limit=1000[&id=gt.<last>]
GET   /rest/v1/bill_claims?list_id=eq.<L>&order=line_id.asc,participant_id.asc&limit=1000[&or=(line_id.gt.<l>,and(line_id.eq.<l>,participant_id.gt.<p>))]
GET   /rest/v1/bill_settlements?list_id=eq.<L>&deleted_at=is.null&order=id.asc&limit=1000[&id=gt.<last>]
POST  /rest/v1/bills               Prefer: resolution=ignore-duplicates,return=representation   {id, list_id, source, mode, currency, service_minor, service_split, tip_minor, tip_split, tax_minor, tax_split, discount_minor, discount_split, status} + merchant, bill_date ("yyyy-MM-dd"), receipt_total_minor, receipt_id (a grocery split) only when set
POST  /rest/v1/bill_participants   Prefer: resolution=ignore-duplicates,return=representation   [{id, bill_id, user_id, position}] (members) / [{id, bill_id, name, position}] (guests), one POST per column group (§10.15)
POST  /rest/v1/bill_lines          Prefer: resolution=ignore-duplicates,return=representation   [{id, bill_id, name, quantity, total_minor, position} + unit_price_minor when set]
PATCH /rest/v1/bills?id=eq.<B>     Prefer: return=representation   {"payer_participant_id":"<P>"}   (after the participants)
PATCH /rest/v1/<table>?id=eq.<X>   Prefer: return=representation   {changed fields only; explicit null to clear; {"deleted_at":"<whole-second Z>"} to remove}
POST  /rest/v1/bill_claims?on_conflict=line_id,participant_id   Prefer: resolution=merge-duplicates,return=representation   {line_id, participant_id, parts}
POST  /rest/v1/bill_claims?on_conflict=line_id,participant_id   Prefer: resolution=merge-duplicates,return=representation   {line_id, participant_id, parts: 0, had_none: true|false}   (a mark / unmark, M9.10)
GET   /rest/v1/bills?select=receipt_id&id=eq.00000000-0000-0000-0000-000000000000   (the extras probe, M9.9/M9.10)
GET   /rest/v1/list_items?select=id,user_id&list_id=eq.<L>&id=in.(<at most 50 ids>)   (who added the matched items, M9.9 §1.6.4)
POST  /rest/v1/bill_settlements    Prefer: resolution=ignore-duplicates,return=representation   {id, list_id, amount_minor, currency, <one party column each side>} + bill_id, settled_at when set
PATCH /rest/v1/bills?id=eq.<B>     Prefer: return=representation   {"status":"closed"} / {"status":"open"}
```

- **Every write asks for its stored row back** (`return=representation`; M7 iOS client review S2, iOS 97e26e6e), so the device holds the server's `updated_at` of what it wrote and can order later rows against it (the echo rule, SYNC_SPEC §12.6). The member-read policy lets every writer read the row: each write needs a role on the list. The reply is a JSON array: an insert's rows that were stored (rows ignored as duplicates are **not** returned, so the client keeps them as it sent them), a claim's upserted row, a PATCH's updated row. A participants or lines insert of several column groups returns each group's rows in its own reply; the client collects them all (iOS `send(.insertMany)`, `ServicesSharedBills.swift:1077-1089`).
- **`updated_at` is the server's stamp, set by the table's guard with `clock_timestamp()` under the row lock** (`20261107160000_bills.sql:243-248`; since 7397ad08): a BEFORE ROW trigger fires with the row already locked, so a later writer of the same row stamps after the earlier one committed, and one row's stamps follow commit order. PostgREST returns it as `2026-11-12T10:00:01.000001+00:00` (microseconds); clients compare it to the microsecond.
- **Inserts are idempotent and never overwrite** (`ignore-duplicates`, PostgREST's conflict target is the primary key): a retried insert after a lost reply does nothing, and an id that belongs to someone else's row is left alone. A member already on the bill under another id is `23505` (HTTP 409, `bill_participants_one_per_member`): refetch the participants and remap the local id to the server's.
- **The payer is set after its participant** (the server stores NULL at insert, and refuses a payer that isn't a live place on the bill: 400 `23514`).
- **Claims are absolute upserts on (`line_id`, `participant_id`)**: last writer wins for that one row, and each claimer writes only their own row (a manager and the claimer are the only writers of a row). An unclaim is `parts: 0`.
- **The mark op** (M9.10) is a claim op on the pair with body `{line_id, participant_id, parts: 0, had_none: <bool>}`; plain claims and unclaims keep M7's body `{line_id, participant_id, parts}` and never carry `had_none` (the server clears a mark itself when parts > 0, and an unclaim must not touch a mark). The pair's last op replaces an earlier one as before; every body is a complete state.
- **The claims pull has no `parts` filter** (since M9.10): a pull replaces the held rows, so a filtered pull would drop marks; the unfiltered one works against servers with and without `20261107200000` (rows without `had_none` read false) and only adds the `parts = 0` rows unclaims leave. A row with `parts > 0` is a claim; `parts == 0 && had_none == true` a mark; anything else nothing.
- **The extras probe** (M9.9, M9.10): once per session, after the bills probe answers available: `200` → extras available; `400` with `code` `42703` (the server lacks `20261107200000`; PostgREST's message is `column bills.receipt_id does not exist`) → unavailable for the session; anything else → unknown, asked again at the next reconnect or bill screen. Forgotten with the bills probe on sign-out and account switch. Grocery splits and the mark UI show only while it's available; cached marks still show as captions. An answer that only brings the extras (bills and balances already known) rebinds nothing and pulls nothing (SYNC_SPEC §12.3).
- **Who added the matched items** (`itemAdders`, M9.9): `GET list_items?select=id,user_id&list_id=eq.<L>&id=in.(…)`, at most 50 ids a request, sequential, 10 s each; an id missing from the reply has no server row (an item still waiting to upload). Members already read these rows, so nothing new is exposed. Any failure: no adders for the whole split.
- **Field-level PATCHes** (only the changed fields): two managers editing different fields don't clobber each other. A PATCH that matches no row (`[]` with `return=representation`) means RLS refused it: handle it as a 403.
- **Never sent:** `created_by`, `created_at`, `updated_at`, `last_modified_by`, `closed_at`, `closed_by`, `notified_at`, `kind`, the children's `list_id`, `bill_id` on claims (§2.11: the server replaces them).
- **Refusals** (design §7.3): 400/403/404/409 (`23514`, `42501`, `23505`, or an empty PATCH) are not retried: drop the op, refresh the list's bills, and, unless the account changed meanwhile, explain it by PostgREST's `code` and the guard's `message` (iOS `refuse`, `ServicesSharedBills.swift:1219-1267`):

  | Refusal | Message shown |
  |---|---|
  | a claim's `23514` "The line was removed" (`:536`), or a claim whose line the pulled bill no longer has | `<line> was removed from the bill.` (`This line was removed from the bill.` when it can't be named) |
  | a claim's `23514` "Someone already claimed the rest of this line" (`:542`), or a `23514` without a message | `Someone already claimed the rest of <line>.` |
  | a line PATCH's `23514` "More of this line is claimed than its quantity" (`:370`) | `Unclaim some of <line> first.` |
  | a `bills` insert's `23505` whose body has `receipt_id` (`bills_one_per_receipt`; M9.9) | `This receipt is already split.` (`BillStoreError.alreadySplit`; the bill's other ops are dropped with it and the list pulled, so the existing split appears; after a save, the split sheet offers Open Split for it, SYNC_SPEC §12.10) |
  | a mark's `42501` "Only they can say they had none" (M9.10; the UI never offers it) | `You can't change this bill.` |
  | anything else, the pulled bill closed ("Reopen the bill to change it", or an empty PATCH on a closed one) | `This bill is closed.` |
  | anything else | `You can't change this bill.` |

  The line is named as the user last saw it, before the pull. Network errors, timeouts, 5xx and 429 back off and retry.
- **Pull** is five parallel GETs, paged by id; claims have no `id` column, so they page by their key (`line_id`, `participant_id`) with the `or=` keyset above (`<l>`, `<p>`: the last row's). It replaces the list's snapshot; pending outbox ops are re-applied on top.

**iOS client** (`SharedBills`, `ServicesSharedBills.swift`; `SupabaseManager.billRequest`, `ServicesSupabaseManager.swift:1702-1709`, answers with the status and body whatever the status, so the outbox can read PostgREST's `code` and `message`):
- **What's shown** is the server's rows (pull, realtime, accepted writes) with the outbox's unsent ops applied on top (`rebuild`, `:1303-1312`; `apply(_:to:me:now:)`, `:1271-1301`). This device's changes and a pull's show at once; realtime rows once their burst has passed, 50 ms after its first row (`rebuildAfterBurst`, ServicesSharedBills.swift:2122-2135), and every read catches up on them first (`catchUp`), so a read is never stale. Every row from the server goes in by the echo rule (`BillWire.order`, `:219-253`; `applyServerRow`, `:1518-1529`; SYNC_SPEC §12.6).
- **Pull** (`refresh(listIDs:unlessPulledAfter:)`, `:1368-1430`; `fetchAll`, `:1434-1464`): runs when the list's channel opens (after its reconcile), on reconnect, when a bill screen or a shared list's screen opens (`open(listID:)`, `:1338-1353`), after any dropped op, after an accepted re-join, and when the echo rule can't order a row (`requestPull`, `:1358-1366`). The channel's catch-up and the screen's open share a pull mark (`pullMark`, `:1355-1356`), so opening a list pulls its bills once. What reached the device during a pull (realtime rows, DELETEs, accepted writes' rows) is replayed over it. One pull covers a channel's lists: `list_id=eq.<L>` for one, `list_id=in.(…)` for a trip's root and stops, and each list's rows are replaced. **Pages are 500 rows** (`SupabaseManager.itemPageSize`, below PostgREST's `max_rows`, as the item pull), not the design's 1000: a page shorter than 500 is the last. A list already being pulled is pulled once more after.
- **Cache** (`writeCache` / `loadCache`, `:1466-1483`): `Library/Caches/bills/<list>.json`, `{"v":1,"scope":"<user id>","fetchedAt":<epoch s>,"rows":{"bills":[…],"bill_lines":[…],"bill_participants":[…],"bill_claims":[…],"bill_settlements":[…]}}`, the raw server rows (never the unsent ops), written after each pull and read when a bill screen opens with nothing in memory. Another account's cache is never read.
- **Outbox** (`persistOutbox` / `loadOutbox`, `:1531-1549`): `Application Support/bill-outbox.json`, `{"v":1,"scope":"<user id>","ops":[{"id","kind","table","rowID","listID","billID","body","attempts","notBefore"?}]}`, written atomically after each change; kinds `insert`, `insertMany`, `patch`, `claim`, `notify`; `rowID` is the lowercase id, `"<line>:<participant>"` for a claim, the bill's id for a notify; `attempts` counts sends; `notBefore` (epoch s) is a notify waiting out a 429. Another account's outbox is never loaded.
- **Coalescing** (`enqueue`, `:907-960`): a patch merges into the bill's **last** waiting op when that op writes the same row, has **never been sent** (`attempts == 0`: a sent insert may have landed, and ignore-duplicates would drop what was merged into it) and isn't in flight; later keys win; the payer never merges into an insert. A patch with a `status` or `deleted_at` key is a barrier (`isBarrier`, `:897-905`): it neither merges nor is merged into, so close, reopen, delete and restore each go alone, as `bills_guard` needs (SYNC_SPEC §12.5). A claim replaces a waiting claim for the same pair in that op's place, unless an op touching that line came after it — then the old one is removed and the new one appended — so a claim is never moved ahead of a change it depends on.
- **Sending** (`runFlush`, `:995-1025`; `send`, `:1067-1105`; `classify`, `:1058-1065`): FIFO, one at a time, while signed in, not pending deletion and bills are available. 2xx: the returned rows go in by the echo rule, and the op itself for what the reply didn't carry (an insert's ignored duplicates; nothing held is overwritten; `accept`, `:1194-1217`); a list forgotten meanwhile isn't put back. 401: the session is refreshed once and the request repeated, then as a network error. Network errors, timeouts, 408, 425, 429 and 5xx stop the queue and back off 1, 2, 4, 8, 16, 30 s, then 30 s (`OutboxRunner.backOff`, ServicesOutbox.swift:78-83); reconnect and foreground also flush. A reply that arrives under another account lease is neither applied nor retried. Anything else is a refusal (`refuse`, `:1224-1267`): the op is dropped (a refused bill insert drops every op of that bill), the list pulled again, and `lastError` (`BillSyncError`) set to the message of §5.20's refusals table, judged after the pull, unless the lease changed meanwhile (then the flush stops too).
- **Duplicate member** (`remapDuplicateMembers`, `:967-1012`): on a participants insert's `409 23505`, `GET bill_participants?bill_id=eq.<B>&select=id,user_id,deleted_at`; each row whose member already has a place is dropped from the insert, and its local id is replaced by the server's in every later op of the bill (claims, a payer PATCH, a participant PATCH). A server place that was removed comes back with `PATCH {"deleted_at": null}` in the insert's place. The rest of the insert is sent. The list is pulled once the restore is accepted (`bill_participants_guard` trims the returning place's claims in that statement, and those rows aren't returned), or at once when no place was restored (`remapDuplicateMembers`, `:1122-1163`).
- **Before a change** (`BillRules`, `ServicesBillStore.swift`; `SharedBills.canManage` / `canClaim` / `canCreate`, `:552-571`): owners and editors create; the bill's creator, its member payer and the list's owner manage it (the role is the local copy's `shareRole`, a stop's being its trip's); anyone on the list joins and claims for themselves; a closed bill refuses everything but reopen and delete (`BillStoreError.closed`); claims past a line's capacity (`claimed`), a quantity below its claims (`unclaimFirst`) and removing the payer (`choosePayerFirst`) are refused locally. Known bills may change offline before the session's probe answers; only a server known to lack bills refuses (`unavailable`).
- **Sign-out and account switch** (`resetForAccountTransition`, `:1561-1573`, called from `SharedListSyncEngine.resetForAccountTransition`) delete the cache directory and the outbox, and `SupabaseManager.forgetOpenRequests` forgets `clearlist.openListID` and `clearlist.openBillID` (`ServicesSupabaseManager.swift:750-755`); account deletion (`removeDeletedAccountData`, from the engine's) does the same for that account. A list the user is removed from or leaves drops its bills, cache file and outbox ops (`forget(listIDs:)`, `:1575-1591`, from the engine's revocation and leave). Personal bills are untouched (§1.8 of the design).

**Android client** (`core/data` `SharedBills.kt`, a port of `SharedBills` under the same names; SYNC_SPEC §12.8): the rows are `core/network` `BillRows.kt` (`@Serializable`, snake_case, encoded without nulls so optional columns stay out until set); the calls are `SupabaseRest.billRequest` (status and body whatever the status, a 401 refreshing the session once), `insertBillRow`, `insertBillRows` (one POST per `SupabaseRows.columnGroups` group, returning every group's reply so their rows are collected), `patchBillRow`, `upsertBillClaim`, `probeBills` (`BILLS_PROBE_PATH`), `fetchBillParticipants` and `fetchBillRows` (500-row keyset pages); a close, reopen or tombstone PATCH is never coalesced with another (it carries `status` or `deleted_at` alone, so a delete of a closed bill sends only `deleted_at`); the outbox is `filesDir/bill-outbox.json` (`BillOutbox`) and the cache `cacheDir/bills/<list>.json` (`BillCache`), neither in Android's backup rules. Personal bills are Room tables (`bills`, `bill_lines`, `bill_participants`, `bill_claims`, `bill_settlements`, Room version 7: M8 adds `groupId`, `paidAmountMinor`, `paidCurrency` and `fxDate` to the settlements, which are always confirmed) and never reach the server. **M8** (design `docs/plans/designs/M8-balances.md` §8; iOS `ServicesSharedBills.swift`): a second probe (`SupabaseRest.probeBalances`, `bill_recurrences`, same primary-key miss) sets `SharedBills.balancesAvailable`; while it isn't true there are no template bindings or pulls, groups, converted plans, payment links or quick expenses on shared lists, and once it's false no shared Mark as Paid. The outbox gains the op kind `answer` (`{settlementID, confirm}` → `rpc/clearlist_confirm_settlement` / `clearlist_decline_settlement` `{"p_settlement"}`, no `Prefer`, the reply's `{status, rows}` applied by the echo rule), the settlement `notify` (`{listId, kind: "settlement", settlementId}`), and `"byGroup": true` on a patch of every row of a payment (`PATCH ?group_id=eq.<G>`, a barrier). A payment's rows go in ONE POST (`insertBillRowsTogether`), each with all four party columns (`null` where unset) and the paid fields together; a client never sends `status`, `confirmed_*`, `declined_at` or a bill source of `recurring`. The settlements pull is `or=(deleted_at.is.null,declined_at.gte.<now − 30 days>)`; the dismissed ones are `filesDir/bill-dismissed.json` (`{"v":1,"scope","ids"}`, per account, deleted on sign-out) and the ECB's rates `cacheDir/fx-rates.json` (public, kept on sign-out).

### 5.21 Balances, settlements and recurring bills (M8)

Design §6, §8.4; columns and rules in §1.8, §2.11, §2.12. Balances are never on the server: each app derives them from the bills and settlements it already holds (§5.20's pull), so there's no balance request.

```
POST  /rest/v1/bill_settlements    Prefer: resolution=ignore-duplicates,return=representation
      {id, list_id, amount_minor, currency, from_user_id | from_guest, to_user_id | to_guest, settled_at}                       Mark as Paid / Mark as Sent, one row
      [{…, group_id, from_user_id, from_guest, to_user_id, to_guest}, …]                                                     a payment past 10^9: ALL its rows in ONE POST (rows of 10^9 and the rest, ≤ 20)
      [{…, group_id, paid_minor, paid_currency, fx_date, from_user_id, from_guest, to_user_id, to_guest}, …]                  a converted settle-up: ALL its rows (one per currency) in ONE POST, the same four on each
POST  /rest/v1/rpc/clearlist_confirm_settlement   {"p_settlement":"<S>"}                                                      Confirm (§3.20)
POST  /rest/v1/rpc/clearlist_decline_settlement   {"p_settlement":"<S>"}                                                      I haven't received it (§3.20)
PATCH /rest/v1/bill_settlements?id=eq.<S>         Prefer: return=representation   {"deleted_at":"<whole-second Z>"} / {"deleted_at":null}   cancel (pending) or undo (confirmed) / restore
PATCH /rest/v1/bill_settlements?group_id=eq.<G>   Prefer: return=representation   the same, for every row of a group in one request
GET   /rest/v1/bill_settlements?list_id=eq.<L>&or=(deleted_at.is.null,declined_at.gte.<now − 30 days, whole-second Z>)&order=id.asc&limit=500[&id=gt.<last>]   the settlement pull when balancesAvailable (declined rows for 30 days; an M7 server: §5.20's)
GET   /rest/v1/bill_recurrences?list_id=eq.<L>&deleted_at=is.null&order=id.asc&limit=500[&id=gt.<last>]                     the sixth paged pull, only when balancesAvailable
POST  /rest/v1/bill_recurrences    Prefer: resolution=ignore-duplicates,return=representation
      {id, list_id, name, currency, amount_minor, repeats, anchor_date ("yyyy-MM-dd"), shares, paused: false} + payer_user_id or payer_guest
PATCH /rest/v1/bill_recurrences?id=eq.<R>   Prefer: return=representation   {changed fields only; payer_user_id and payer_guest together, the other null; {"deleted_at":…} to delete}
POST  /rest/v1/rpc/clearlist_add_recurring_bill   {"p_recurrence":"<R>","p_index":<next_index>}                                 §3.18
POST  /rest/v1/rpc/clearlist_payment_links        {"p_list":"<L>"}                                                              §1.8
```
- A **trip** settlement goes on the root's `list_id` with no `bill_id`; a settlement for one bill on that bill's list, in its currency. M8's screens never set `bill_id`.
- **Both sides agree** (design §3.5): the server sets `status`; read it from the stored row (`return=representation`), which replaces the app's optimistic guess (design §2.6). **Balances count `confirmed` rows only**; `pending` ones are listed as waiting; a row without `status` (an M7 server) is confirmed; an unknown `status` is pending. A **group's rows go in one POST** (one request; the server refuses a row joining a group an earlier request wrote), so every row has the same keys: send all four party columns, `null` where unset (§10.15). After a pending insert (or group), queue the `settlement` notify (§3.12); after a confirm or decline that changed something, the same. Cancel, undo and restore a group with one PATCH filtered `group_id=eq.<G>`, never row by row: a PATCH leaving part of a group deleted is refused at commit (§2.11, "A group is taken back whole"). Restore (Undo of a removal) a confirmed payment only as its recipient or confirmer: the owner's restore matches nothing (`[]`). Shared Mark as Paid is withheld once the probe says `false` (an M7 server would count it at once); while the probe is unknown it's queued as usual.
- A **quick expense** is an ordinary bill (§5.20) with `source: "expense"`, `mode: "one_paid"`, one line (`quantity` 1, `total_minor` the amount), a place per person and for the payer, one absolute claim per person with parts > 0, the payer PATCH, then `{"status":"closed"}` (a barrier). No `notify` op. On a shared list only when `balancesAvailable` (an M7 server's CHECK refuses `expense`).
- **Never sent:** `created_by`, `created_at`, `updated_at`, `last_modified_by`, `next_index`, `next_due`, `last_bill_id`, `recurrence_id`, `recurrence_index`, a bill `source` of `recurring`, and a settlement's `status`, `confirmed_at`, `confirmed_by`, `declined_at`, `notified_at`, `answer_notified_at`.
- **Refusals** (dropped, pulled and explained as §5.20):

  | Refusal | Code | Message shown |
  |---|---|---|
  | `bill_settlements` insert "This payment was already recorded" | `23505` (409) | `Someone already recorded this payment.` |
  | `bill_settlements` insert "This payment is waiting to be confirmed" | `23505` (409) | `This payment is already waiting to be confirmed.` |
  | `bill_settlements` insert "This payment is waiting for you to confirm it" (`hint` = the pending row's id) | `23505` (409) | none: open the recipient's prompt for the `hint` row (design §9.10) |
  | `bill_settlements` insert "A group is one payment between two people, recorded at once" | `23514` (400) | `This payment couldn't be recorded.` |
  | `bill_settlements` PATCH (cancel, undo, restore) "A group is one payment between two people, recorded at once" (part of a group, at commit; or a restore of a group with a declined row) | `23514` (400) | `You can't change this payment.` |
  | `bill_settlements` PATCH (restore) "A settlement is between two people on the list" (one of its people is no longer a party) | `23514` (400) | `You can't change this payment.` |
  | `bill_settlements`, RLS or "Not a member of this list", or an empty PATCH | `42501` (403) / `[]` | `You can't change this payment.` |
  | `bill_settlements` "A settlement is between two people on the list", "A bill is settled in its own currency", a CHECK | `23514` (400) | `This payment couldn't be recorded.` |
  | `bill_recurrences` "A list can have at most 20 recurring bills" | `23514` | `A list can have at most 20 recurring bills.` |
  | `bill_recurrences`, anything else (the guard's other `23514`s, `42501`, an empty PATCH) | | `You can't change this recurring bill.` |
  | a bill or line write "The bill is too large to split" | `23514` | `This bill is too large to split.` |

  The participants' `23505` remap (§5.20) stays only for `bill_participants`.

### 5.22 Plan votes (M9c)

Design `docs/plans/designs/M9c-votes-web-trip.md` §A4. The columns and the server's rules are §2.13 and §3.21; the device's rules are SYNC_SPEC §13. Calls go through the standard REST path (`billRequest` on both apps), with no Prefer header.

```
GET  /rest/v1/plan_votes?select=id&id=eq.00000000-0000-0000-0000-000000000000          probe (§4.2)
GET  /rest/v1/plan_votes?list_id=eq.<L>&select=id,item_id,list_id,user_id,voted,updated_at&order=id.asc&limit=500[&id=gt.<last>]
GET  /rest/v1/plan_votes?list_id=in.(<ids, lowercase, sorted, once each>)&select=<same>&order=id.asc&limit=500[&id=gt.<last>]
POST /rest/v1/rpc/clearlist_set_plan_vote    {"p_list":"<L>","p_item":"<plan>","p_voted":true|false}
```

- **Pull:** pages of 500 in `id` order; the next page is `&id=gt.<last id>` until a short page. A page that brings no new id ends the pull. Rows with `voted = false` are held as well, so a late, older vote is ignored by the echo rule instead of coming back.
- **Write:** the body is exactly those three keys, lowercase, with no user id and no timestamp; the server stamps the voter and `updated_at`. A 200 returns the stored row (`id`, `item_id`, `list_id`, `user_id`, `voted`, `updated_at`), applied by the echo rule (SYNC_SPEC §13). A refusal (§3.21: `42501`, `22023`, `P0002`, and `23514` twice) drops the op and pulls its list, with no message. Network errors, 408, 425, 429 and 5xx back off 1, 2, 4, 8, 16, 30 s, then 30 s, and retry. A 401 refreshes the session once on the write, on both apps. On Android the probe and the pulls refresh too; on iOS they don't yet (a 401 pull waits for the next trigger; M9c review F6, to confirm whether it is fixed).
- **Retries are safe:** the call is absolute and idempotent (§3.21).
- **Realtime** (§4.2, §4.7): INSERT and UPDATE events carry the full row; a DELETE carries only `id`.

### 5.23 Group pull (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4)

- Request: `GET grocery_lists?group_id=eq.<G>&or=(deleted_at.is.null,id.in.(<known ids>))&select=*&order=id.asc&limit=100`. These are the rules of §5.17, with `group_id` for `root_list_id`.
- Realtime group channel `realtime:coop:<G>`, with bindings:
  - `grocery_lists` filtered by `id=eq.G`;
  - `grocery_lists` filtered by `group_id=eq.G`;
  - `list_shares` filtered by `list_id=eq.G`;
  - `list_activity` filtered by `list_id=eq.G`.
- **A list joining or leaving G sends an UPDATE of G's own row** (GB-02, trigger `grocery_lists_group_touch`), in the same transaction, on every path. The paths are §3.36, §3.37, the owner's direct write of `group_id`, a list created in G, a hard delete, and a server handover that takes a list out. Only `updated_at` and `last_modified_by` change. `last_modified_by` is the mover, or `null` when the server moved it (account deletion). A soft delete or archive of a grouped list sends no touch: its own row still has `group_id = G`.
  - **Run the group pull on any event for G's own row**, your own echo included (another of your devices moved a list). For a member who had the list only through G, this is the only event when a list leaves. Its new row has `group_id` null and they can't read it, so it isn't sent to them.
  - `grocery_lists` keeps the default replica identity: an UPDATE's `old_record` carries only `id`, never `group_id`.
  - To an older app the group is a plain list saved with nothing visible changed.
- Moves in and out of a shared group are online only, through §3.36 and §3.37, then a group pull.

### 5.16 Summary of Prefer headers

| Call | Prefer |
|---|---|
| Upserts (lists, items, profile) | `resolution=merge-duplicates,return=minimal` |
| Bill, participant, line and settlement inserts (§5.20), template inserts (§5.21) | `resolution=ignore-duplicates,return=representation` (the stored rows, with `updated_at`; none for ignored duplicates) |
| Bill claims (§5.20) | `resolution=merge-duplicates,return=representation` with `?on_conflict=line_id,participant_id` |
| Bill edits, payer, close/reopen, soft deletes (§5.20); settlement undo/restore, template edits, own payment handle (§5.21, §1.8) | `return=representation` (an empty array is a refusal) |
| PATCH where the caller needs to know a row matched | `return=representation` with `&select=id` |
| Inserts (activity, membership, recipe_imports), owner list soft-delete, stop delete (§5.18), invite revoke | `return=minimal` |
| Tree uploads (§5.19) | `resolution=merge-duplicates,return=representation` with `?select=*` |
| List metadata PATCH with structure columns (§5.4) | `return=representation` with `&select=id,layout,parent_list_id,root_list_id,sort_order_in_parent` |
| Invite insert | `return=representation` |
| Role PATCH, DELETEs, RPCs (including `clearlist_set_plan_vote`, §5.22) | none |

---

## 6. Invite flow

1. **Token generation** (`ServicesSupabaseManager.swift:934-939`): 16 bytes from the CSPRNG, as **32 lowercase hex characters** (128 bits). The server fallback default is also 16 random bytes in hex (`20261011120000`).
2. **Create** (`:942-967`):
   ```
   POST /rest/v1/share_invites
   Prefer: return=representation
   {"list_id":"…","invited_by":"<me>","role":"editor"|"viewer","token":"<32 hex>","expires_at":"<now+7d Z>"}
   ```
   - The server stores only `token_hash = sha256(trim(token))` hex and nulls `token`.
   - The server sets `expires_at = now() + 7 days`, so the client value is ignored.
   - The response is an array with one row; iOS decodes `id`, `list_id`, `role`, `expires_at`.
   - Preconditions: the list row must exist and the owner's `list_shares` row must exist (§5.1, §5.11).
3. **Raw token storage:** in the creator device's Keychain only, under account `inviteToken.<invite id lowercase>` (`:230-244`). An invite created on another device cannot be re-shared; the UI suggests revoking it and making a new one (`ViewsShareListSheet.swift:297-299`).
4. **Link format:** `https://clearl1st.mwbm.io/join?token=<token>`, and for a group `…&layout=group&lists=N` (N a whole number clamped to 0–50, `ShareLinks.listInvite(token, groupLists)`; the page reads them and makes no request; iOS `ShareLinks.listInvite(token:groupLists:)`), built with URLComponents (`ServicesSupabaseManager.swift:254-259`). Share text: `"Tap to join <list name> on ClearList:\n<link>"` (`ViewsShareListSheet.swift:319-322`; `UtilitiesOutgoingShare.swift:37-48`). App-share link: `https://clearl1st.mwbm.io/get`.
5. **Accepted inbound forms** (`ClearlistApp.swift:159-175`):
   - `clearlist://joinList?token=…` (host compared case-insensitively)
   - `http(s)://clearl1st.mwbm.io/join?token=…` and `/join/…?token=…`
   - legacy `{URL}/functions/v1/join?token=…`, which redirects to the website
   iOS declares `applinks:clearl1st.mwbm.io` (`Clearlist.entitlements:15`). **Android needs a matching App Links intent filter for `https://clearl1st.mwbm.io/join`** (plus `assetlinks.json` on the site) and the `clearlist://joinList` scheme.
6. **Preview** (optional, anonymous): `rpc/preview_invite` (§3.2).
7. **Accept** (signed-in only; iOS first prompts for a display name): `rpc/accept_invite` (§3.1). On success the client:
   - creates or reuses the local list (`list_id`, name, emoji, type default `general`, accent default `#007AFF`);
   - adopts the server metadata as the baseline;
   - sets the role (default `editor`);
   - opens the channel, which runs a full pull (`ServicesSharedListSyncEngine.swift:457-500`).
   If a token arrives while signed out, it is stored and redeemed after sign-in (`ContentView.swift:683-724`).
8. **Rules:**
   - single use (`max_uses = 1`)
   - expires after 7 days
   - revocable
   - invalid after Stop Sharing
   - roles: `editor` or `viewer` only

---

## 7. Enumerations stored as raw strings

### 7.1 `grocery_lists.list_type` (`ModelsEnums.swift:14-42`)

The server has no CHECK; iOS maps unknown values to `general`.

| raw | display | default emoji | default accent (`ListKind.standard(for:)`'s colour, `ViewsNewListSheet.swift:47`) |
|---|---|---|---|
| `grocery` | Grocery / Shopping | 🛒 | `#34C759` |
| `todo` | To-Do | ✅ | `#007AFF` |
| `packing` | Packing | 🧳 | `#5856D6` |
| `gift` | Gift Ideas | 🎁 | `#FF2D55` |
| `general` | General | 📝 | `#636366` |

The model default emoji is `📝` and the default accent is `#007AFF` (`ModelsList.swift:15-17,141-160`).

### 7.2 `list_items.category` / `recipe_ingredients.grocery_category`

AisleCategory, **camelCase** values (`ModelsEnums.swift:46-116`):

| raw | display | emoji | colour |
|---|---|---|---|
| `produce` | Produce | 🥬 | #34C759 |
| `meatSeafood` | Meat & Seafood | 🍗 | #FF3B30 |
| `dairy` | Dairy & Eggs | 🥛 | #007AFF |
| `bakery` | Bakery | 🍞 | #FF9500 |
| `cannedPantry` | Canned & Pantry | 🥫 | #A2845E |
| `frozen` | Frozen | 🧊 | #32ADE6 |
| `beverages` | Beverages | 🥤 | #AF52DE |
| `snacks` | Snacks | 🍿 | #FFCC00 |
| `spicesCondiments` | Spices & Condiments | 🧂 | #FF2D55 |
| `household` | Household | 🏠 | #8E8E93 |
| `cleaning` | Cleaning | 🧹 | #00C7BE |
| `healthPharmacy` | Health & Pharmacy | 💊 | #30B0C7 |
| `other` | Other | 📦 | #8E8E93 (server default) |

Default aisle order: produce, bakery, meatSeafood, dairy, frozen, cannedPantry, spicesCondiments, snacks, beverages, household, cleaning, healthPharmacy, other (`ModelsCategory.swift:35-51`).

### 7.3 `list_items.unit` (`ModelsEnums.swift:205-233`)

Free text. Known values (case-sensitive): `each` (default), `kg`, `lb`, `g`, `oz`, `L` (capital L), `ml`, `pack`, `bunch`, `dozen`. Other strings, including `""`, can arrive from the web or receipts and must be preserved (`ViewsItemDetailSheet.swift:626-635`).

### 7.4 Roles

- `list_shares.role`: `owner`, `editor`, `viewer`.
- `share_invites.role`: `editor`, `viewer`.
- `"revoked"` is a **local-only** pseudo-role and is never sent (`ModelsList.swift:318-320`).
- The viewer UI blocks every write; RLS enforces it independently.

### 7.5 `list_items.source`

iOS always sends `manual`.

### 7.6 `list_activity.action`

CHECK constraint values (`20261017120000:68-70`; `20261216150000` adds `admin_added`, `admin_removed`; `20261217120000` adds `owner_changed`, `became_owner`): `added`, `checked`, `unchecked`, `deleted`, `joined`, `left`, `claimed`, `assigned`, `unassigned`, `admin_added`, `admin_removed`, `owner_changed`, `became_owner` (the last four written only by the server, §2.5).

**New actions (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4):** `cleared` (client), `restored`, `rules_changed`, `tick_confirmed`, `tick_rejected`, `history_emptied` (server only). See §2.5a.

### 7.7 Other server enumerations

| Field | Values |
|---|---|
| `list_rsvps.status` | `going`, `maybe`, `not_going` |
| list-notify `kind` | `collected`, `given`, `noted`, `shopping`, `bill` (M7: `clearlist_list_notifications_kind_check` since `20261107160000`), `settlement` (M8; a request kind only: its throttle is kept on the settlement rows, so the CHECK is unchanged) |
| `bill_settlements.status` (M8) | `pending`, `confirmed` (`bill_settlements_status_values`); apps read a missing value as `confirmed` and an unknown one as `pending` |
| `clearlist_confirm_settlement` / `clearlist_decline_settlement` `status` (M8) | `confirmed`, `declined`, `already`, `gone`, `forbidden` (§3.20) |
| `clearlist_prepare_settlement_notification` `settlement.event` (M8) | `pending`, `confirmed`, `declined` |
| push `environment` | `production`, `sandbox` |
| push `platform` | `apns`, `fcm` |
| scan refusal `reason` | `scan_limit`, `attempts`, `account_unavailable` (internal); 402 body `code: "scan_limit"` |
| `list_items.travel_mode_to_next` (M6, M9b) | `walk`, `drive`, `transit`, `none` (M9b: no gap after a transport departure). Any other 1–16 lowercase letters are kept and read as the trip's default |
| parse-receipt booking `kind` (M9b) | `flight`, `train`, `bus`, `ferry`, `hotel`, `car`, `event`, `restaurant`, `other`. Matched case-insensitively; anything else is read as `other` (§3.10) |
| parse-receipt booking `errorCode` (M9b) | `NETWORK`, `HTTP_<status>`, `JSON_PARSE_ERROR`, `UNEXPECTED_STOP`, `REFUSAL`, `MAX_TOKENS`, `PDF_TOO_LONG`, `NO_BOOKINGS`, `INTERNAL` (§3.10) |

### 7.11 Bills (M7)

Server CHECKs in `20261107160000_bills.sql` (§2.11). A value outside a set is refused with `23514`.

| Field | Values | Unknown value read by an app (design §1.5) |
|---|---|---|
| `bills.source` | `scan`, `manual`; M8 (`20261107170000`): `expense` (a quick expense), `recurring` (made by `clearlist_add_recurring_bill` only) | `manual` |
| `bills.mode` | `one_paid`, `pay_at_table` | `one_paid` |
| `bills.service_split`, `tip_split`, `tax_split`, `discount_split` | `pro_rata`, `equal` | `pro_rata` |
| `bills.status` | `open`, `closed` | `closed` (read-only, so an older build never edits a future status) |
| `bill_participants.kind` (server-stamped) | `member`, `guest`, `former` | — (apps never send it; the device-only `me` is never on the server) |
| `bill_claims.parts` | integer parts, 720,720 per unit (`lcm(1…16)`) | — |
| `bill_recurrences.repeats` (M8) | `weekly`, `biweekly`, `monthly` (`RecurringInterval`'s raw values; no case added) | — |
| `clearlist_add_recurring_bill` `status` (M8) | `created`, `exists`, `stale`, `paused`, `not_due`, `gone`, `forbidden` | skip |

### 7.8 Accent presets

Accent presets (`UtilitiesTheme.swift:47-58`): `#2DD4BF` Teal, `#FF6B6B` Coral, `#34C759` Emerald, `#007AFF` Blue, `#5856D6` Indigo, `#FFCC00` Amber, `#FF2D55` Rose, `#AF52DE` Violet, `#FF9500` Orange, `#636366` Slate. Any `#RRGGBB` string is valid on the server.

### 7.9 Avatar colours (deterministic, local only)

- Palette `["#2DD4BF","#007AFF","#5856D6","#AF52DE","#FF6B6B","#34C759","#FF9500"]`, indexed by 64-bit FNV-1a of the user id: `|hash| mod 7` (`ServicesCollaborationService.swift:23-43`).
- Assignee colours: member colours (`ModelsHouseholdMember.swift:67-76`), indexed by `hash = fold(h*31 + scalar) & 0x7FFFFFFF` of `"u:<uid>"` or `"n:<lowercased name>"` (`ServicesListAssignments.swift:33-43`).

### 7.10 Local-only values (never synced)

`archive_reason` presets (`Completed`, `Seasonal`, `On Hold`, `Replaced`), `TripType`, `RecurringInterval`, `NutriScore`, `NOVAGroup`. M5: a stop is stored filed under its trip, `isArchived = true` with `archiveReason = "In a trip"` (`TripLayout.filedReason`, `ModelsTrip.swift`), which older iPhones print in their Archive; its row's `is_archived` is `true` (owner rows send it), and new builds never read a stop's archive flags.

---

## 8. Personal list backup (`ServicesSupabaseService.swift`)

- **When:** on every activation and foreground, and when adopting lists in Settings (`ContentView.swift:105-106,143-146`; `ViewsSettingsView.swift:194`). Only when signed in.
- **Which lists:** local lists where `isArchived == false && isTemplate == false && !isSharedRemotely && backupAccountScope == <current uid>` (`ServicesSupabaseService.swift:64-70`; `ModelsList.swift:83-85`). A list made while signed in gets that account's scope; one made signed out is `"unassigned"` and is backed up only once Settings adopts it (`ServicesAccountLifecycle.swift:69-72`, `:104-111`; `ViewsSettingsView.swift:193`).
- **Accounts:** a run works for one account, the enclosing `AccountOperation`'s or else the current one. It does nothing when that account is no longer current, and keeps no ledger when the account changes before it ends (`ServicesSupabaseService.swift:58-79`); its requests are refused once the account changes (`AccountRequestGate`). The ledger is per account. A confirmed account deletion removes that account's `clearlist.backup.<scope>.` keys (`ServicesSharedListSyncEngine.swift:160`); its personal lists stay on the device, still bound to it, so no other account backs them up. While a deletion is pending, `validToken` refuses, so nothing is sent.
- **Format:** the same sole-writer rows as the first share (§5.1, §5.2), since only the owner writes them:
  - `SupabaseRows.list(list, userID, soleWriter: true)`, which **includes** `is_pinned` and `is_archived` because `shareRole` is nil, and every event column (`event_at`, `event_end_at`, `event_place`, the six `place_*`), `null` when unset, on both platforms (Android: `PersonalBackup.Snapshot.of` → `SyncedListMetadata.soleWriterEventFields`, `core/sync/…/SyncedListMetadata.kt:50-59`).
  - `SupabaseRows.item(item, listID, userID, soleWriter: true)` for each item, sorted by id. These include `added_by` from local state, `source: "manual"` and every optional item column, `null` when unset.
  - Everything is bounded by `ServerBounds` first (`:30-46`).
  - Android: `PersonalBackup.Snapshot.of` (`core/data/…/PersonalBackup.kt:50-60`).
- **Trips (M5)** (`SupabaseSyncService.backedUp`, `ServicesSupabaseService.swift:79-93`): the eligible lists above are the **roots** (also `parentListID == nil`); each is followed by its eligible live stops by depth, whatever their (filed) archive flag. A stop of an ineligible trip, or an orphan, is never backed up. A row names the four tree columns once any is set, or as four `null`s when this device's last backup of the list sent a shape (§5.1), and `upsertListRows` sends them parents first (§5.1); a stop whose parent row failed is retried alone, as any list.
- **Change detection:** a SHA-256 of the canonical (sorted-keys) JSON of `[listRow, itemRows]`, base64-encoded, stored per list in UserDefaults `clearlist.backup.<scope>.fingerprints`, prefixed `tree:` when the row carried a shape (`Snapshot.structureMark`; base64 has no `:`, and an older fingerprint reads as shapeless). The hash is of the row without the four `null`s, so once they've landed the next backup is unchanged. Only changed lists are uploaded (`:71-76,86-108`). Android: `PersonalBackup.Snapshot.of(…, previous)`, `STRUCTURE_MARK`, ledger `clearlist.backup.<scope>.fingerprints`.
- **Upload:**
  1. `POST /rest/v1/grocery_lists` with all changed list rows (merge-duplicates).
  2. `POST /rest/v1/list_items` in chunks of **400** rows (merge-duplicates).
  3. On a 4xx response other than 401, retry list by list. On network or 5xx errors, stop until the next foreground (`:110-123`).
- **Cleared values:** sent, as `null`. Before the sole-writer rows, a cleared `due_at`, assignee, `link`, cross-out or event stayed on the server, and came back to every member once the list was shared (§5.2). The first backup after updating uploads every list once, because every row gains keys (so every fingerprint changes).
- **Not done yet:** no deletes are sent. A list or item deleted locally stays on the server until the account is deleted, and so do archived lists (GDPR finding DEV-05). The server side of the fix exists: §8.1. Archived lists stay, by design.
- **Not restored:** iOS never downloads personal backups. CloudKit is iOS's device sync; Supabase holds a write-only copy.

- **After leaving a list you owned** (`20261217120000`): the local copy is deleted as any leaver's (§5.12), so no backup names it again. Should an older device still send its rows, the server refuses them (`42501`, RLS: the list is the new owner's) or keeps the new owner's columns; a backup can never claim or bring back a list someone else now owns.

**Groups (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).**
- `group_id` travels in the structure group.
- `listBatches` puts a row whose `group_id` is in the batch after that group.
- A group root is sent whenever any of its lists is.
- **Prune:** a list is personal only if neither its root nor its group has a membership. Forgetting a group root detaches its lists (the foreign key's `ON DELETE SET NULL`).

### 8.1 Personal backup prune (`clearlist_backup_prune`, migration `20261218150300`; for the apps to add)

**Also before a share.** Before a private list the server holds becomes readable by anybody else (share, move into a shared group, trip or project), the shared-list engine calls it once per list that has a live row of this account's own for an item the phone no longer shows. `item_ids` is every other row of the list (others' rows and tombstones included). A non-2xx answer stops the share.

Status: the RPC is written and tested (`supabase/tests/gdpr-backup-prune.test.mjs`) and not yet applied to any database. Both apps now call it after each backup run (E-01: iOS `SupabaseSyncService.prune`, Android `PersonalBackup.prune`). Beyond §8.1's rules, a list whose prune failed stays in a per-account set `clearlist.backup.<scope>.prune` and is pruned to its current snapshot on the next run, as long as the ledger holds its fingerprint; a list over 10,000 items is not pruned.

`POST /rest/v1/rpc/clearlist_backup_prune` with the JWT, `authenticated` only:

```json
{"p_lists": [{"list_id": "<uuid>", "item_ids": ["<uuid>", "…"]}], "p_forget": ["<uuid>"]}
```

- **`p_lists`** (0 to 200 entries, each exactly these two keys): for each list this run has just backed up, the **full set** of item ids in the snapshot it sent (`Snapshot.items`, ids lowercase, 0 to 10,000). The server deletes every other `list_items` row of that list, live or tombstoned.
- **`p_forget`** (0 to 500 ids, no nulls): lists this device backed up before and that **no longer exist on the device** (deleted, or never coming back). The server deletes each with its items; a trip or stop takes its stops and their items by the existing cascades.
- **Only personal lists are touched.** A list is acted on only when the caller owns it and its tree's root has **no `list_shares` row at all** (so never a shared list, a list being shared, a stop of a shared trip, or another account's list). Any other id is skipped, never an error.
- **Answer:** `200 {"items_deleted": int, "lists_deleted": int, "skipped": ["<uuid>", …]}`. Ignore `skipped`.
- **Refusals:** `42501` `account_unavailable` (no session, or a deletion in progress); `22023` `invalid_request` (a bad shape, a bad uuid, a size over the limits: the whole call is refused and nothing is deleted). A server without the migration answers `404 PGRST202`.

What the apps must do, in the backup run (iOS `SupabaseSyncService.upload`, `ServicesSupabaseService.swift`; Android `PersonalBackup.kt`):
1. **Prune after each successful upload.** For every list whose rows landed in this run (the list upsert and all its item chunks answered 2xx), add `{list_id, item_ids}` from the snapshot that was sent. Never for a list whose upload failed or was skipped, so the server never loses an item it hasn't been sent. Send one call per run after the uploads, in chunks of 200 lists.
2. **Forget deleted lists.** Where the run now drops a list id from the fingerprint ledger because the list no longer exists on the device ("Lists that no longer exist are dropped from `uploaded`"), add it to `p_forget`. Only a list that is gone from the local store (SwiftData `ClearList` / Room row absent or deleted): **not** one that is archived, a template, shared remotely, or moved to another account scope, which still exist. Keep pending ids in a per-account set (`clearlist.backup.<scope>.forget`) until a call carrying them answers 200, so a failure retries next run.
3. **On `404 PGRST202`**, keep the pending forget set and send nothing more this run (an older server). On `42501` or a network or 5xx error, stop until the next foreground, as the upload does. A `22023` is a client bug: log the code only and drop the call.
4. **Account boundaries** as §8: the call runs under the run's `AccountOperation` lease and is refused once the account changes; a confirmed deletion removes the `forget` key with the others.
5. **Eventual consistency.** A second device that has not yet received a CloudKit change may upload its older snapshot of a list and prune to it, or re-upload a list another device forgot; its next run after the change arrives corrects the server. The backup stays an eventually consistent copy; CloudKit (iOS) and the device (Android) remain authoritative.

Tests to add: a run whose list lost an item sends that list's remaining ids; a deleted list is sent once in `p_forget` and dropped from the pending set after 200, kept after a failure; an archived, template, shared or re-scoped list is never forgotten; a failed upload is never pruned; `PGRST202` keeps the pending set.

> **Android implication:** a personal list exists on the server under `user_id = me` with no `list_shares` rows. An Android client that wants to "restore" personal lists would read `grocery_lists?user_id=eq.<me>&deleted_at=is.null` itself. iOS defines no such contract, and iOS will overwrite those rows whenever its local copy changes.

---

## 9. End-to-end sequences

**Share (owner)** (`ServicesSharedListSyncEngine.swift:370-438`):
1. Load the display name. If none is set, prompt via `set_display_name`.
2. Bound the list and its items.
3. Upsert the list row (§5.1), a sole-writer row.
4. Bootstrap the owner `list_shares` row (§5.11).
5. Upsert all items as inserts (§5.2), sole-writer rows (`ItemAttribution.firstPushRow(…, soleWriter: true)`).
6. Mark the list shared locally (role `owner`, `shareOwnerId = me`) and open the channel (§4.2).
7. Create an invite (§6).

**Share a trip (M5):** the same on the whole tree: every list's sole-writer row parents first, the owner membership on the root only, stale rows under the root tombstoned, every list's items, the invite on the root (§5.1).

**Join:** `accept_invite`, then create the local list, then open the channel, which runs a full pull and fetches members and activity (`:339-344`). For a trip the invite is always the root's; the first pull reads its layout, then the tree pull (§5.17) creates the stops.

**Leave / Stop sharing / Delete:** see §5.12. Deleting an owned shared list runs Stop Sharing, then the soft-delete in §5.10. A member deleting a list is the same as leaving. A revoked copy is deleted locally only (`:556-574`).

**Launch, foreground and reconnect:**
1. Refresh the token if needed.
2. Push the new token to realtime.
3. Import memberships (`list_shares?user_id=eq.me`), then for each one missing locally, `grocery_lists?id=eq.…` and create it.
4. Reconcile every shared list (list GET plus delta item pull); a trip once, through its root (§5.17), with one item pull per live list.
5. Flush the queues (`:231-276,1045-1059`).

---

## 10. Interop invariants and gotchas (checklist for Android)

1. Upserts are always JSON **arrays** with `Prefer: resolution=merge-duplicates`. Never include `deleted_at`, `updated_at`, `created_at`, `version` or `last_modified_*` in an upsert.
2. Edits to existing items are **field-level PATCHes** filtered by `deleted_at=is.null`. Send `is_checked`/`checked_by`/`checked_at` together, `assignee_id`/`assignee_name` together and `crossed_out_at`/`crossed_out_by` together.
3. `checked_by` is the checker's **display name** (or `"Someone"`), not a uuid. Clear `checked_by` and `checked_at` when unchecking (`ModelsListItem.swift:95-104`).
4. `emoji` is `""` when there is none. Treat a remote `null` or `""` as "none" or "keep local".
5. `price` is the item price column; `estimated_price` is unused.
6. Use `last_modified_by` for echo suppression and `updated_at` as the pull cursor, with `(updated_at, id)` keyset paging of 500.
7. Bound text in Unicode scalars (1000 / 10000 / 200 / 60) and numbers (quantity 0–100000; money 0–99,999,999.99) before sending.
8. Member names come from `list_shares.display_name` (profiles are private). The server overrides `added_by`, `assignee_name` and `list_activity.user_name` from profiles.
9. `grocery_lists.is_pinned`, `is_archived` and `deleted_at` are owner-only. Non-owner writes are silently discarded, so do not apply them from remote.
10. On joining or rejoining, take the server metadata as the baseline; never PATCH local metadata over the owner's list without a baseline.
11. On a viewer demotion, drop unsent edits and do a full pull.
12. Register FCM with `p_platform: "fcm"`, create the `shared_lists` notification channel, and open the list from `data.listID`.
13. Treat HTTP 403 `"Account unavailable"` as account deletion in progress and stop all sync.
14. Invite tokens are 32 lowercase hex characters. Keep raw tokens on the device only, and use `https://clearl1st.mwbm.io/join?token=…` as the link.
15. **Bulk writes have uniform keys.** PostgREST refuses a JSON array whose objects have different keys, with `400 PGRST102 "All object keys must match"`. Group the rows by their exact key set, keeping the groups in order of first appearance, and send one POST per group with the same `Prefer`. In a shared list's full rows, optional keys (`assignee_*`, `due_at`, `event_*`, `place_*`, `link`, `crossed_out_*`, the plan groups and the list structure group) are left out until set, so one list can have rows with different keys; they are never filled in with `null`, which would erase what another member set. The first share's and the personal backup's rows are the owner's alone (sole-writer rows, §5.2): they carry every optional key, `null` when unset, so a value cleared after a backup can't survive on the server, and they form one group. A column joins those rows only once its migration is live or ROLLOUT requires it before the apps ship, because a server without it refuses the whole body (`PGRST204`). Upserts are idempotent, so a partly failed group is retried as before. Applies to §5.1, §5.2 and §8. iOS: `SupabaseManager.columnGroups` (`ServicesSupabaseManager.swift:1209-1257`). Android: `SupabaseRows.columnGroups` (`core/sync/…/SupabaseRows.kt:72-83`) in `SupabaseRest.upsertListRows`/`upsertListItemRows` (`core/network/…/SupabaseRest.kt:87-101`), which the first share (`SharedListSyncEngine`) and the personal backup (`PersonalBackup`) both call.
16. **A place counts only while `event_place` names it; send the place group and the dates group whole.** The structured place (`place_*`) is read only while `event_place` equals its name, UTF-16/scalar for scalar with no normalising (iOS `effectivePlace`, `ModelsPlace.swift:86-100`; Android `EventPlace.effective`, `core/features-logic/…/EventDetails.kt:88`), so an older app's text edit drops it, as the server's trigger does. Write the text and the place together, fit them as a pair (`fitServerBounds`, Android `core/sync/…/ServerBoundsFitting.kt:27-41`), and PATCH `event_place` with all six `place_*`, and `event_at` with `event_end_at`, whenever either side of a group has ever been set (§5.4). An end before the start or more than 366 days after it is dropped, never sent; `infinity` timestamps read as absent.
17. **Memberships and invites only on roots; stops follow the root's role.** Share, invite, leave, mute, RSVP and Stop Sharing act on the trip's root; a stop's channel, members, presence and feed are the root's (§4.2, §5.12).
18. **Only the owner writes `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent`; send them as one group.** Members always take the server's shape; a corrected shape snaps back and a refused one (`23514 clearlist_tree:`) is dropped, never retried (§5.4).
19. **Stops are stored filed** (`is_archived` true, `archive_reason` `In a trip`); never read a stop's archive flags (§7.10).
20. **List rows go parents first across POSTs** (`listBatches`, §5.1).
21. **`list_id` of an item never changes; moving a plan is an insert plus a delete** (`TripTreeEdits.movePlan`, `ModelsTrip.swift`).
22. **Bill claims are absolute upserts on (`line_id`, `participant_id`)** (`?on_conflict=line_id,participant_id`, merge-duplicates), never increments; `parts: 0` withdraws one. A claim's key can't change (§2.11, §5.20).
23. **A bill's payer is set after its participant**, with a PATCH; at insert the server stores no payer (§5.20).
24. **The bill outbox drops refused ops** (400/403/404/409, an empty PATCH) and refreshes the list's bills; it never retries them (§5.20).
25. **Bill bindings join only after the availability probe** says the server has bills (§4.2), so a server without the migration can't break the list's channel.
26. **Never send a bill's server-owned columns** (`created_by`, `closed_*`, `notified_at`, `kind`, children's `list_id`, claims' `bill_id`, the timestamps, `last_modified_by`); the guards replace them (§2.11).
27. **The bill outbox never merges into an op it has already sent** (an ignore-duplicates insert that may have landed would drop the merged change), and never moves a claim ahead of a change to its line (§5.20 iOS client).
28. **Bill rows are keyed by their own `list_id`**, not the channel's: a trip's root channel carries its stops' bills (`list_id=in.(…)`), and a pull of a channel's lists replaces each list's rows separately (§4.2).
29. **Balances are derived, never stored**: from the synced bills and settlements of the scope's lists; there is no server balance and no balance request (§5.21).
30. **Settlements are insert-and-tombstone only**, and **both sides agree**: after insert an end user changes only `deleted_at` — a pending one only its recorder (cancel), a confirmed one its recipient or its confirmer (undo, restore) or the list's owner (undo only), a declined one nobody (§2.11). Confirm and decline go through §3.20's RPCs, never a PATCH. **Balances count confirmed rows only.** Another record of a pending payment is `23505` (confirm that one instead when you're its recipient: the `hint`); a confirmed one again within five minutes is `23505`: drop, pull, explain.
31. **Recurring bills come only from `clearlist_add_recurring_bill`**: a client never writes `source: "recurring"` or the recurrence columns, and asks with `p_index = next_index`, one call at a time per template (§3.18).
32. **Other people's payment handles never go to disk**: memory only, per root list, ≤ 10 minutes (§1.8).
33. **M8's server features wait for the second probe** (`bill_recurrences`, §4.2): no template binding or pull, no recurring bills, converted or chunked settle-ups, payment links or shared quick expenses until it answers 200; and no shared Mark as Paid once it answers 404 (a server without `status`).
34. **A settlement group is one request**: all its rows in one POST (uniform keys, the four party columns `null` where unset, at most 20), its cancel, undo or restore one PATCH by `group_id` (a PATCH leaving part of it deleted is refused at commit); one answer covers all of it, and only while all of it waits (§2.11, §3.20).
35. **Never send a settlement's status columns** (`status`, `confirmed_*`, `declined_at`, `notified_at`, `answer_notified_at`); read them from the stored row. A missing `status` is confirmed, an unknown one pending.
36. **A claim always wins over a mark.** Any `parts > 0` clears `had_none` on the server and in every snapshot; a mark is `parts = 0, had_none = true` (§2.11).
37. **A mark op carries `had_none`; a claim or unclaim op doesn't** (`{line_id, participant_id, parts}` as in M7), and the claims pull has no `parts` filter (§5.20).
38. **`receipt_id` only on a grocery split's insert**, never in a PATCH or a full row; a second split of one receipt on a list is `409 23505` → "This receipt is already split." (§2.11, §5.20).
39. **The link price group travels whole and is ignored unless its key matches `link`**: the four `link_price_*` columns together, explicit nulls to clear, in shared full rows only once set and in sole-writer rows always; `link_price_key` = first 16 lowercase hex digits of SHA-256(link). A link changed or removed by this release clears the group in the same write (§2.2, §5.2). (Dropped on 13 November and reinstated by the owner on 14 November, at the same number.)
40. **Votes are absolute per (plan, me) and never deleted by clients**: `clearlist_set_plan_vote` with `p_voted` true or false; taking a vote back is `false` (§3.21). Only the server deletes vote rows (§2.13).
41. **A vote waits for its plan.** An op for a plan that isn't on the server yet is held and sent once the plan is uploaded (SYNC_SPEC §13). If the plan never reaches the server, its op stays until its list is forgotten or the account changes; the plan is gone, so nothing shows it.
42. **The vote binding is for trips only, and only after the probe says available** (§4.2). A plain list binds no votes table.
43. **The owner is whoever the server says, every time** (§2.3, §5.12): `grocery_lists.user_id` and the `owner` membership can change under a running app (a transfer, the owner leaving, an account deletion). Never treat a cached owner role as final; an owner whose membership is gone has left.
44. **Membership changes go through §3.31–§3.35 once the probe says present**; never PATCH a role to or from `owner` and never DELETE your own owner row (refused, §2.3). Leaving through §3.34 writes the feed row for you.
45. **A transfer or succession revokes every usable invite** (§2.4): drop cached links of that list after a members refresh shows a new owner.

## 11. Smart Inbox ingestion (contract v1)

The full contract is `docs/universal-inbox/CONTRACT.md`; the server types and validator are `supabase/functions/_shared/inbox/contract.ts`; the shared vectors are `supabase/tests/inbox-contract-vectors.json` (Android consumes the same file: `InboxContractVectorTest` reads it from the repository). Android sends it from `core/data/.../inbox/` and `core/network/.../inbox/` (A-01): the outbox keeps each capture on the device until a 2xx, the `X-ClearList-Capture` key is sealed in the Keystore per account, and a WorkManager job retries from 30 s (doubling to an hour, or the server's `Retry-After`) and gives up after 24 hours. The share target (A-02) saves what a share carries to that outbox with smart filing on: `ACTION_SEND` and `ACTION_SEND_MULTIPLE` of text, links, images and PDFs, one capture of up to 10 items, channel `android_share`, streamed (never whole in memory), then the upload job is queued. With smart filing off the old share flows are unchanged and an image only gets a "Smart Filing Is Off" notice. The device RPCs of §11.1 are called by `InboxApi` (`core/network/.../inbox/InboxApi.kt`, A-02) as the signed-in session (`POST /rest/v1/rpc/<name>`): `inbox_state`, `inbox_decide`, `inbox_claim_apply`, `inbox_ack_applied` and `inbox_undo`, with a refusal read from its `hint` (`InboxApiError.Refused`) and `details` kept as the server's JSON. `inbox_register_capture_key(p_platform: "android", p_device_id, p_label)` runs at sign-in and whenever the uploader's 401 flag is set (save the key, clear the flag, then drain), and `inbox_revoke_capture_key(p_key)` runs on Sign Out while the session is valid (`InboxCaptureKeyManager`, `InboxAccountLifecycle`). The review sheet comes later (A-03).

- **Endpoint:** `POST /functions/v1/inbox-ingest`, `multipart/form-data`: a part `envelope` (JSON, at most 64 KiB) and one part `file-<n>` per file item.
- **Success:** 202 (new) or 200 (replay) with `{"v":1,"capture_id","imports":[{"item_id","import_id","status"}]}`, one entry per item in envelope order (`CONTRACT.md` §7). Any 2xx counts as Received.
- **Auth:** `Authorization: Bearer <JWT>` in the app, or `X-ClearList-Capture: <key_id>.<secret>` plus the `apikey` header for the share target and background sends. Never send an owner, user or account id anywhere in the body: it is refused with 400 `invalid_envelope`.
- **Envelope:** `{v: 1, capture_id, channel, device_id, captured_at, time_zone, locale, source?, items[1..10]}`. Android channels are `android_share` and `android_app`. Items are `file` (`item_id, part, name, declared_mime, byte_size, sha256, pages?, text?`), `url` (`item_id, url, title?`) or `text` (`item_id, text`). Unknown fields are refused.
- **Limits:** 10 items; 10,000,000 bytes a file; 30,000,000 a request; text 100,000 characters; URL 2,048; sidecar text 50,000. Types: PDF, JPEG, PNG, HEIC, HEIF, plain text; the server checks the bytes against the declared type.
- **Idempotency:** (`capture_id`, `item_id`) per account. Reuse the same ids on every retry. Same content replays as 200; different content is 409 `idempotency_conflict`.
- **Errors:** `{error, message, retryable}`: 400 `invalid_envelope` / `unsupported_version`, 401 `unauthenticated`, 403 `channel_disabled` / `not_enabled`, 409 `idempotency_conflict`, 413 `too_large`, 415 `unsupported_type`, 429 `rate_limited` (`Retry-After`), 503 `unavailable`. Retry only the retryable ones; keep the item on any error. A string holding U+0000 anywhere in the envelope is 400 `invalid_envelope` (S1-15): strip it before sending.
- **Capture keys** (S1-15): a key unused for 90 days stops working (401; register a new one on the next open, as after any 401), and one key's captures start at most 20 AI tasks a UTC day (the rest wait for the next day; nothing to do on the device).
- **Actions v1** (what the app later applies once, under server-allocated `new_ids`): `trip.add_plans`, `receipt.create`, `recipe.create`, `list.add_link`, the reconciling kinds `trip.update_plans`, `trip.cancel_plans` and `receipt.refund` (§11.3), and the remaining domains' kinds `expense.create`, `bill.draft_split` and `list.add_items` (§11.4). Payload shapes are in CONTRACT.md section 8. A `trip.add_plans` plan carries `starts_at`/`ends_at` (timestamp with offset) or, for a printed day with no time, `start_date`/`end_date` (YYYY-MM-DD), never both for the same end; apply a date-only plan as an untimed plan.
- **Meters** (`20261218100100`, applied 18 Dec 2026): `POST /rest/v1/rpc/clearlist_ai_balance` with `{}`, signed in, answers `{"inbox": {"tier", "tasksPerMonth", "tasksUsed", "tasksRemaining", "instant": {"limit", "used", "remaining"}, "overnight": {"limit", "used", "remaining"}, "held", "spendCapReached", "resetsAt"}, "receiptScans": <exactly §3.9's object>, "tripAi": {"generationsPerMonth", "generationsUsed", "generationsPerDay", "generationsToday", "resetsAt"}}` (`resetsAt`: the next UTC month, `YYYY-MM-DDTHH:MM:SSZ`). Read only: it changes no meter. `42501` with hint `account_unavailable` without a session or once the account's deletion has started. Free is 4 tasks a month; Pro (a grant only) is 40, 10 instant and 30 overnight. A task is used only by an item that needs the model (S1-15): a capture is never `quota_held` at capture, and a deterministic item (a JSON-LD recipe or booking, a plain link) never uses one. An item that needs the model past them shows as `quota_held` in a later `inbox_state`. Nothing on Android calls it yet.

- **`inbox-api` (S1-07):** `POST /functions/v1/inbox-api` with the JWT (a capture key is refused) and JSON `{"op":"original","import_id"}` answers `200 {"v":1,"url","expires_in":60,"mime","byte_size"}`, a signed URL for the import's retained original (open it at once; never store or log it), or `404 not_found` (no original, or not yours). `{"op":"kick"}` asks the server to run its instant worker (`202`, once every 10 s per user). A storage failure after a capture is `503 unavailable` with `Retry-After`: retry with the same ids, and the server stores only what is missing. Nothing on Android calls it yet.

### 11.1 Device RPCs (S1-06)

How results reach the app (`docs/universal-inbox/CONTRACT.md` §11 has the full rules; `20261218100200_inbox_device_rpcs.sql`; tests `supabase/tests/inbox-device-rpcs.test.mjs`). The server never writes personal data. It keeps proposed actions, and the app applies each one exactly once, under the payload's server-allocated `new_ids`. Nothing on Android calls these yet (A-03). All five are `POST /rest/v1/rpc/<name>` with the JWT and named arguments, and only `authenticated` may call them.

- **`inbox_state(p_since text = null, p_limit int = 100)`** answers `{cursor, more, unresolved, counts, imports[], actions[], server_time}`. It is a delta of your imports and actions, oldest first, at most `p_limit` (1 to 200) of both together. Keep `cursor` and pass it back. While `more` is true, call again straight away. Once caught up, the cursor steps back two minutes, so rows repeat: upsert by `id`. Poll on foreground and every 30 s while the inbox sheet is open.
  - `unresolved` is the toolbar badge: imports in `needs_review`, `failed`, `quota_held` or `consent_held`. It never counts `ready`, `filed`, in-flight, `duplicate`, `dismissed` or `undone`.
  - **What the inbox lists (both apps, 25 December 2026):** an import with everything decided leaves the inbox 24 hours after `resolved_at` (without one, after its newest applied action's `updated_at`), and its Undo with it. What it saved stays where it was saved. What was filed without asking stays the 7 days it is listed under Filed by Itself This Week. A dismissed one goes at once, as before. The server keeps its rows as it did: only the list changes.
  - An import is `{id, capture_id, item_id, channel, kind, status, lane, domain, duplicate_of, source, url, text_preview, device_id, captured_at, last_error, retain_until, resolved_at, created_at, updated_at, original: {attachment_id, mime, byte_size, page_count} | null}`.
  - An action is `{id, import_id, extraction_version, ordinal, kind, payload, match, question, policy, state, version, claim_device, claim_until, applied_ids, undo_id, undone_at, created_at, updated_at}`.
- **Action states:** `proposed` → (`confirm` or `correct`) → `approved` → (claim) → `applying` → (ack) → `applied` → (undo) → `undone`. `proposed` or `approved` can be dismissed, and `approved` → `needs_review` → `proposed`. `superseded` is the worker's. Every move adds 1 to `version`, except a lease renewal. The import's status follows its live actions: `needs_review`, then `ready`, then `filed`, then `undone` or `dismissed`.
- **`inbox_decide(p_action uuid, p_decision text, p_payload jsonb = null, p_version int)`**, where `p_decision` is `confirm`, `correct` (with the whole corrected payload), `dismiss` or `needs_review`.
  - `p_version` must be the version shown, else `stale_version` with `details` `{"version","state"}`; a retry of a decision that landed gets this too.
  - A correction must pass Actions v1 (`invalid_payload`, `details` the reason). Ids the server allocated are kept and any other id is replaced, so apply the payload in the answer.
  - An `applying` action is `claimed`.
- **Applying (exactly once):**
  1. `inbox_claim_apply(p_action uuid, p_device uuid)` takes a 24-hour lease for this device (`p_device` is the app's device id). Another device's live lease is `claimed` (`details` `{"claim_device","claim_until"}`). Claiming again renews it (no new version). After it expires, any of your devices may claim (new version). An `applied` action is `already_applied`.
  2. Check the `AppliedInboxOperationEntity` marker and whether the `new_ids` exist, because an earlier holder may have applied it without acknowledging.
  3. Insert the records and the marker in one transaction.
  4. `inbox_ack_applied(p_action uuid, p_device uuid, p_applied jsonb = null)`, where `p_applied` is `{"<new id>": "<fingerprint>" | null}` for each record inserted (keys from `new_ids` only; fingerprint 1 to 128 of `[A-Za-z0-9+/=_.:-]`), or `{}` when the records were already there.
  - Only the lease holder may acknowledge, even after its lease ran out, unless another device reclaimed it (then `claimed`: don't apply again).
  - Once applied (or undone since), any acknowledgement from any device changes nothing and answers the action as it stands, so a replay is harmless.
- **`inbox_undo(p_action uuid, p_version int)`:** an `applied` action at `p_version` becomes `undone`, with a fresh `undo_id` and `undone_at`. The server touches no record.
  - Each device deletes the `applied_ids` records whose fingerprint is unchanged, keeps edited ones ("You've changed this since; it was kept"), and marks the compensation done under `undo_id`.
  - A retry answers the same. Another version is `stale_version`; anything not applied is `invalid_state`.
- **Answers and errors:**
  - The four writers answer `{action, import, unresolved}`.
  - Branch on `hint`. `account_unavailable` (42501, 403); `invalid_request` and `invalid_payload` (22023, 400); `not_found` (P0002, 404: no action of yours, which is also what another account's action gets); `stale_version`, `claimed`, `already_applied` and `invalid_state` (P0001, 400); `consent_required` (P0001, 400: below).
- **Imports that end without an action** (S1-15; `CONTRACT.md` §11.8):
  - `inbox_dismiss_import(p_import uuid)` answers `{import, unresolved}`: an import in `consent_held`, `quota_held`, `failed`, `duplicate` or (from `20270102100000_inbox_dismiss_needs_review` on) `needs_review` with nothing proposed becomes `dismissed` (it leaves the badge). Again answers the same. Another status, a running job or a live action is `invalid_state` (dismiss or undo the action instead); someone else's import is `not_found`. From `20270103100000_inbox_dismiss_unseen` on (not applied), an import in `needs_review` whose only open actions are still-proposed `item.save` or `item.set_details` is dismissed too, and those proposals with it: `inbox_state` hides those kinds, so a released app shows such a capture with nothing to decide. An approved, applying or applied action, or a proposal of any other kind, is refused as before.
  - `inbox_resume_consent_held()` answers `{resumed, unresolved}`: after consent, it sends the user's `consent_held` imports back to the queue. Call it only when the user chooses to organise the held items (consenting alone reads nothing shared before); without consent it is `consent_required`. Calling it again resumes nothing.
  - A held import shows `retain_until` (45 days); a `failed` or `duplicate` one shows when its retention ends.
- **Payload check:** the server checks every approved payload against Actions v1 with the same messages as `contract.ts`. Its URL and number rules are strict subsets, so an approved payload always passes the app's own check: it refuses userinfo, IPv6 and non-punycode hosts, unencoded spaces and tabs, and numbers that only round into range.

### 11.2 Learned rules (S2-01)

The full rules are `docs/universal-inbox/CONTRACT.md` §14 (`20261218110000_inbox_rules.sql`, engine `supabase/functions/_shared/inbox/rules.ts`, tests `supabase/tests/inbox-rules.test.mjs`). Nothing on Android calls these yet (A-04, the Learned Rules settings). All are `POST /rest/v1/rpc/<name>` with the JWT, `authenticated` only.

- **The app does nothing to teach.** The server records evidence itself when the user calls `inbox_decide` or `inbox_undo`. Never send scope keys or evidence.
- **States:** `active`, `suggested`, `conflict`, `expired`, `disabled`.
  - A learned rule is suggested after 3 consistent choices.
  - It acts by itself only after `min_evidence` (5) choices, and only while the user's `auto_file` setting and the operator's flag are both on.
  - Any choice against a rule pauses it (`conflict`).
  - A rule expires 180 days after the choices that support it.
  - Show `explanation` as the row's description; `needed` is how many more choices a learned rule needs.
- **`inbox_rules()`** answers `{automation, thresholds: {suggest, activate, window_days}, rules: [rule]}`, newest first. A rule is `{id, origin, domain, signal, value_key, label, outcome, fields, min_evidence, support, against, conflict_since, last_evidence_at, expires_at, disabled_at, last_used_at, created_at, updated_at, version, state, needed, explanation}`.
- **`inbox_rule_edit(p_rule uuid, p_version int, p_changes jsonb = {})`** answers `{rule}`.
  - `p_changes`: `outcome` (`file` or `dismiss`) and/or `fields` (`{"list_hint"}`, links only; a dismissal has none).
  - `{}` accepts a suggestion or confirms a paused or expired rule.
  - The rule becomes `explicit` and counts from now.
- **`inbox_rule_disable(p_rule uuid, p_version int, p_disabled bool = true)`** answers `{rule}`; pass `false` to turn it back on.
- **`inbox_rule_reset(p_rule uuid, p_version int)`** answers `{rule_id, evidence}` and forgets the rule and its evidence. A repeat is `not_found`: treat it as done.
- **`inbox_rules_reset()`** answers `{rules, evidence}` and forgets everything.
- **`inbox_rule_from_action(p_action uuid, p_outcome text, p_fields jsonb = {})`** answers `{rule}`: "always do this" for an action. The server picks the scope; `no_scope` (P0001) when the item has nothing to match.

S2-02: an action's `match.rule` is `{source, rule_id, origin, label, applied, automated, explanation}` when a rule decided it, is only suggested, or conflicts (show "Filed by your rule: …" when `automated` and the action isn't `proposed`). `match.policy_reasons` gains `rule_dismiss`, `rule_conflict` and `rule_not_automated`. Rules that disagree give `question` `{kind: "which_rule", prompt, options: [{id, label, origin}], allow_new: false}`; a client that doesn't know the kind treats the action as a plain proposal. Full text: `docs/universal-inbox/CONTRACT.md` §14.4.
- **Errors:** branch on `hint`: `account_unavailable` (42501), `invalid_request` (22023), `not_found` (P0002, also for another account's rule), `stale_version` (P0001, `details` `{"version","state"}`), `no_scope` (P0001).

### 11.3 Reconciliation: amendments, cancellations and refunds (S2-03)

The server matches an amended booking, a cancellation or a refund to what the person already has, by an exact printed reference plus corroborating evidence, and proposes a change to the records an earlier action created (`docs/universal-inbox/CONTRACT.md` §8 and §13; `20261218110100_inbox_reconcile.sql`; tests `supabase/tests/inbox-reconcile.test.mjs`). Nothing on Android applies these yet (A-05 ports iOS's S2-04).

- **`trip.update_plans`:** `{new_ids: {}, target: {action}, plans: [{id, changes: [{field, from, to}]}]}`. `target.action` is the `trip.add_plans` action whose apply made the plans; each `id` is one of its `new_ids.plans`. `field` is `title`, `starts_at`, `ends_at`, `start_date`, `end_date` or `place`; `from`/`to` are null (unset) or that field's `trip.add_plans` value.
- **`trip.cancel_plans`:** `{new_ids: {}, target: {action}, plans: [{id, title?}], refund?: {amount_minor, currency}}`. Mark each plan cancelled (crossed out); never delete it. `refund` is only shown.
- **`receipt.refund`:** `{new_ids: {line}, target: {action, receipt}, currency, amount_minor, refunded_on?, changes?: [{field: "total_minor", from, to}]}`. Insert one refund line (id `new_ids.line`, the amount as a negative line) under the receipt `target.receipt`, then apply `changes`; acknowledge `{"<line id>": fingerprint}`.
- **Guards** (the same rule as iOS, and as `applyGuarded` in `_shared/inbox/reconcile.ts`): a change lands only where the record still holds `from`; where it holds `to` it is already done; otherwise the person edited it, so keep their value and say so. A plan's start pair (`starts_at`, `start_date`) and end pair (`ends_at`, `end_date`) each change together or not at all. Leave the action unclaimed while its `target.action` isn't applied on this device. Skip a target record that no longer exists, and acknowledge with `{}`.
- **Undo** (`inbox_undo`, as for any action): a field or pair goes back to `from` only while it still holds `to`; a cancelled plan is restored only while still cancelled; the refund line is removed only while its fingerprint matches (`compensateGuarded`).
- **Review:** `trip.cancel_plans` and `receipt.refund` are always `policy: "review"`: the server can't write them `auto`. Show the action's `match` reasons, for example that a cancellation prints a day that is none of the booking's.
- **`match.reconcile`** (S1-15, the worker now reconciles every import): `{outcome, entity, reasons, changed}` on a reconciled action, `outcome` one of `new`, `update`, `cancellation`, `refund`, `uncertain`. An update (or a doubtful link to something known) also has `possible_amendment: true` and `show_both: true`. A repeat of something already filed is `duplicate` with no action.
- **`inbox_entity_history(p_import uuid)`** (authenticated): `{entity: {id, kind, state, version, origin_import, origin_action, created_at, updated_at}, versions: [{import_id, relation, version, action_id, changed, reasons, created_at}]}` for one of your imports, oldest first. `relation` is `origin`, `amends`, `cancels`, `refunds`, `duplicates` or `uncertain`. It returns `not_found` (P0002) when the import has no link or isn't yours, and `account_unavailable` as above. No reference, hash or snapshot is ever returned.

### 11.4 Export, notification preferences and retention (S2-12)

The full rules are `docs/universal-inbox/CONTRACT.md` §16 (`20261218110200_inbox_ops.sql`; tests `supabase/tests/inbox-ops.test.mjs` and `inbox-retention.test.mjs`). Nothing on Android calls these yet (A-04, the Smart Inbox settings). The RPCs are `POST /rest/v1/rpc/<name>` with the JWT, `authenticated` only. They return `account_unavailable` (42501) without a session or once the account's deletion has started, and `invalid_request` (22023) for a bad argument.

- **`inbox_get_notify_prefs()`** answers `{digest, digest_time "HH:MM", time_zone, time_zone_source ("set" | "device" | "default"), urgent_alerts, next_digest_at}`. `next_digest_at` is `YYYY-MM-DDTHH:MM:SSZ`, or null while the digest is off.
- **`inbox_set_notify_prefs(p_prefs jsonb)`** takes any of `digest`, `urgent_alerts` (booleans), `digest_time` (`"HH:MM"`) and `time_zone` (an IANA name, or `null` to follow the zone the device sends with its captures). It answers as the getter. Anything unknown refuses the whole call. `digest` and `urgent_alerts` are the same values `inbox_get_settings` shows.
- **The digest and urgent push (S2-13).** The server (`inbox-worker`, `docs/universal-inbox/CONTRACT.md` §16.6) sends APNs to iPhones and, from S2-21, an FCM data message to Android devices: `{"inbox": "digest"|"urgent", "importID"?}` on notification channel `smart_inbox`, with the same at-most-once claim and quiet hours. Nothing goes to Android without the FCM secrets. The payload is `{"aps": {"alert": {"title": "Smart Inbox", "body": "3 items need a look"}, ...}, "inbox": "digest" | "urgent", "importID"?: "<uuid>"}`: a count only, never content. A device that registered a push key (§3.4) gets it sealed instead, as §3.12 describes: `cat` `"inbox"`, APNs `aps.category` `"inbox"` and `thread-id` `"inbox"`, FCM data-only; the opened `data` is `{"inbox", "importID"?}` and goes on `smart_inbox` (`docs/gdpr/PUSH_E2E.md`). `importID` (one urgent alert) opens that import; otherwise open the inbox. A device may also pull `inbox_state` on a background schedule.
- **Export (a UK GDPR access request): `POST /functions/v1/inbox-api` `{"op":"export","cursor":null,"limit":25}`.** It answers one page `{v, generated_at, owner_id, cursor, more, account (first page only), imports, originals}`. Each of `originals` is `{import_id, attachment_id, mime, byte_size, page_count, url, expires_in: 600}`. Download each URL into the export file straight away, and never log or store the URL. Pass `cursor` back while `more` is true. A bad cursor or limit is 400 `invalid_envelope`, and a Storage outage is 503 `unavailable`, which you can retry. `inbox_export(p_cursor, p_limit)` returns the same page without the URLs.
- **Delete Smart Inbox Data: `POST /rest/v1/rpc/inbox_delete_my_data` `{}`** (S2-14, migration `20261218120300`). It answers `{imports, events, rules, entities, notifications, objects_queued}`. It removes the caller's imports (with attachments, extractions, actions, drafts and jobs), account-level events, learned rules, entity records and notification records, and queues their stored originals for the worker's purge. It keeps what was already filed into lists and trips, settings, notification preferences and capture keys. A second call answers zeros. Refused `account_unavailable` (42501) without an active session. Clear the device's own inbox data afterwards. Retention is `retention_days` (0, 30 or 90) in `inbox_set_settings`.
- **Minimisation at the body purge (GDPR S-01, `20261218150100`).** When the body goes, the import's derived rows keep only what a later reader needs: an applied or undone action keeps its whole `payload` (undo parses it), but `question` becomes `null`, `match` keeps ids, codes, numbers and flags (and its `rule` note whole), and `applied_ids` keeps only ids and fingerprints. A superseded action, or a dismissed one on a dismissed, undone or duplicate import, keeps only `{"new_ids": …}`. The apps already tolerate each of these: `question` is read only while `proposed`, a superseded action is never shown and a hidden import's dismissed action is never parsed. Don't treat these changes as edits to apply. Event details (`inbox_events.detail`) hold ids, codes, counts and flags only.
- **Retention:** `inbox_settings.retention_days` (0, 30 or 90) is how long an original is kept after its import is filed, dismissed, undone or failed. After that the import's `original` is null in `inbox_state`, and `{"op":"original"}` answers 404. The server deletes them within the hour. Since S1-15 the import's own body goes on the same clock: its `url` and `text_preview` become null and its `source` keeps only `time_zone` and `locale`. Keep what the device already applied; never treat the nulls as a change to apply.

### 11.5 The remaining domains: expenses, draft splits and shopping items (S2-09)

Restaurant bills, invoices and shopping lists now produce three more Actions v1 kinds (`docs/universal-inbox/CONTRACT.md` §8 and §16; `20261218110300_inbox_domains.sql`; tests `supabase/tests/inbox-extract-more.test.mjs`; the shared vectors cover all three). Nothing on Android applies these yet (A-05 ports iOS's S2-11).

- **`expense.create`:** `{new_ids: {bill, line}, title, spent_on, currency, amount_minor}`. A personal expense as Add Expense saves one: a closed bill, one line (`new_ids.line`) for `amount_minor` (1 to 1,000,000,000), only "You" in it, on the day `spent_on` (YYYY-MM-DD). `title` is the restaurant or supplier (1 to 200 characters).
- **`bill.draft_split`:** `{new_ids: {bill, lines[]}, merchant, billed_on?, currency, lines: [{name, quantity?, total_minor}], service_minor?, tip_minor?, tax_minor?, discount_minor?, total_minor?}`. An open personal bill the person shares out, as Split a Bill makes one from a scan: one line per `new_ids.lines[i]` (1 to 200; `quantity` a whole number 1 to 999), the printed extras (`tax_minor` is tax added on top only) and the printed total, each 0 to 1,000,000,000.
- **They are alternatives.** A restaurant receipt proposes both (ordinal 0 and 1) with the same `new_ids.bill`: show them as one choice, apply the one picked, and dismiss the other with `inbox_decide`. If a bill already exists under `new_ids.bill` that this action's marker doesn't explain, the other alternative made it: dismiss this one, never acknowledge it. Derive the "You" participant's id from `new_ids.bill` as Add Expense does, so devices agree.
- **A restaurant's bill is a receipt too (V2; not in production yet).** While the general reading is on (§19.4), a third action follows those two: `receipt.create`, `policy: "review"`, with ids of its own, when the bill prints a merchant, a date, a currency and a total. It isn't one of the alternatives: V2 apps save it to Receipts by themselves (§19.9), and the choice between the other two stays open.
- **`list.add_items`:** `{new_ids: {items[]}, items: [{name, quantity?, unit?}], list_hint?}`. Up to 100 items for the list the person picks (`list_hint` only suggests one; `quantity` more than 0 and at most 9999, `unit` up to 20 characters, kept as free text like `list_items.unit`). Skip an item already on that list (name compared without case or accents), and acknowledge only the ids inserted.
- **Review:** `expense.create` and `bill.draft_split` are always `policy: "review"` (the server can't write them `auto`); `list.add_items` is reviewed too.
- **Not for the app:** typed drafts (`budget.expense`, `place.save`, `reminder.suggest`) are kept on the server behind the flags `domain:budget`, `domain:places` and `domain:invoices` and are never delivered or applied. `inbox_state` never lists them, and an action of those kinds can't be approved.

## 12. Account export (GDPR access and portability; migration `20261218150200`; for the apps to add)

Status: the RPC is written and tested (`supabase/tests/gdpr-account-export.test.mjs`, and `gdpr-erasure.test.mjs` for completeness) and not yet applied to any database. Both apps call it (E-01): Settings ▸ Smart Inbox ▸ "Download My Data" pages it (500 rows a page) into `clearlist-account-export.json` (`{v, generated_at, user_id, account, sections}`, each section's rows joined across pages, unknown sections kept), adds the inbox export's files when the account has the Smart Inbox (`account.betas.smart_inbox` set, or `account.inbox.imports` above 0), and a README, all in one zip. On `404 PGRST202` the download is the inbox-only zip and its README says the account data isn't there yet. It complements the inbox export (§11.4).

`POST /rest/v1/rpc/clearlist_account_export` with the JWT, `authenticated` only: `{"p_cursor": null, "p_limit": 500}` (`p_limit` 1 to 1,000 rows a page). It answers one page:

```json
{"v": 1, "generated_at": "…", "user_id": "<uuid>", "cursor": "<opaque>|null", "more": true|false,
 "account": {…} | null, "sections": {"<name>": [{row}, …], …}}
```

- **Paging.** Pass `cursor` back as `p_cursor` while `more` is true; stop when it is false. The cursor is opaque (at most 300 characters). A page holds at most `p_limit` section rows and may be empty. `account` comes on the first page only (`null` after).
- **`account`:** `profile` (the `clearlist_profiles` row), `auth` (`id`, `email`, and where present `phone`, `created_at`, `last_sign_in_at`, `email_confirmed_at`, `providers`), `notification_prefs`, `push_devices` (each row without its token; the sealed-push key is never exported), `live_activities` (Live Activities, `20261220100000`, applied 20 Dec 2026: an array of `{id, user_id, kind, list_ids, created_at, expires_at}`, oldest first, never a token; absent from a server without the migration), `plan_grants`, `betas` (`{smart_inbox, trip_ai}`, each the membership row or `null`), `storage_objects` (`{id, bucket_id, name, created_at?, size?, mimetype?}` for objects under the user's id outside `inbox-private`; no bytes), and `inbox` (`{rpc: "inbox_export", api: {function: "inbox-api", op: "export"}, imports: <count>}`: fetch the Smart Inbox part from §11.4).
- **`sections`**, in this order, each in key order, rows as stored (snake_case columns) minus the columns noted:
  - `lists` (lists the user owns, trips and stops included; no `last_modified_by`), `memberships` (the user's `list_shares` rows plus `list_name`), `items` (items the user added or was handed, and items on lists the user is still on that they last changed or are assigned; no `last_modified_by`), `activity` (feed rows the user wrote, and those on lists the user is still on that name them), `plan_votes`, `rsvps`, `trip_admins` (grants the user holds or made), `invites` (invites the user made or used; never `token` or `token_hash`; `used_by` only when it is the user);
  - `bills` (created by the user), `bill_lines` and `bill_participants` (of those bills, and the user's own participant rows elsewhere), `bill_claims` (of either), `settlements` (paid, received, recorded or confirmed by the user), `recurring_bills` (created by, paid by or shared with the user); none with `last_modified_by`;
  - `recipes` (authored), `recipe_ingredients` (of those), `recipe_imports` (the user's);
  - `trip_ai_runs` (no `snapshot_hash`), `trip_ai_suggestions` (of the user's runs, the user's private ones, those the user decided), `trip_ai_votes`, `trip_ai_consents`;
  - `api_usage`, `ai_tasks`, `ai_spend`, `ai_consents` (the usage, AI ledger and AI consent rows about the user), `list_notifications` (the user's own send times).
  - A section with no rows on a page is absent from that page. An unknown section name must be kept, not dropped: later servers may add sections.
- **Never in it:** tokens, token hashes, keyed hashes, capture-key hashes, push keys, and other people's rows. Other people's names and ids appear only where the user already sees them on their own rows (who ticked their item, the other side of a settlement).
- **Refusals:** `42501` `account_unavailable` (no session, or a deletion in progress); `22023` `invalid_request` (a bad cursor or limit). A server without the migration answers `404 PGRST202`: say the export isn't available yet.
- **What the apps should do:** Settings → Privacy → "Download My Data": fetch every page of this export and every page of the inbox export (with its originals, §11.4), write them into one archive (for example `account.json`, `inbox.json` and `originals/`), and offer it through the share sheet. Never log a page or a URL. Keep the files only until the share sheet closes.


## 13. List groups, item rules and List Rules (migrations `20261219100000` and `20261219100100`, unapplied until the owner says so)

The server contract is `docs/groups/DESIGN.md` §3 and §4; this section is what the Android client reads and sends. Where the two differ, the design and the migrations win.

### 13.1 Columns

- **`grocery_lists`, read:** `group_id`, `rule_members_add`, `rule_members_tick`, `rule_tick_approval`, `rule_members_clear`, `rule_members_delete_own`, `rules_follow_group`, `rules_rev`. The rules are written only through `clearlist_set_list_rules` and are pinned for clients. A missing column reads as its default (no group, the Everyday rules). `RemoteList`, `ServerRules.rules`.
- **`grocery_lists`, written (owner only, one structure group):** `layout`, `parent_list_id`, `root_list_id`, `sort_order_in_parent` and **`group_id`**. All five go once any is set; the sole-writer rows (first share, backup) always send all five. `SyncedListMetadata.STRUCTURE_COLUMN_NAMES`, `SupabaseRows.list`. A group root has `layout = 'group'`, a top-level row with no items in new apps.
- **`SupabaseRows.listBatches`** puts a group before the lists whose `group_id` names it (as a stop waits for its parent). The personal backup sends a group root whenever one of its lists goes, even an archived one (`PersonalBackup.backedUp`).
- **`list_items`, read:** `user_id` (the author), `checked_by_id`, `tick_pending_by`, `tick_pending_at`, `tick_pending_name`, `removed_at`, `removed_by`, `removed_kind` (`removed`, `cleared`, `not_added`), `purged_at`. Never written by the app. `RemoteListItem`, `ServerRules.apply`.
- **`list_activity`:** new `item_count`; new actions `cleared` (client-posted, one per bulk clear), `restored`, `rules_changed` (`item_name` is the preset), `tick_confirmed`, `tick_rejected`, `history_emptied` (server-only). `ActivityAction`, `ActivityEntry`.

### 13.2 Replies that are not errors

- **A removal** is `PATCH list_items?id=eq.{id}&select=id,deleted_at`. A row back with `deleted_at` null means the server accepted the request and did not apply it: the app drops the tombstone, pulls the list again so the item is back, and says so once. No row means nothing matched (the old handling). `SupabaseRest.removeListItem`, `ItemRemoval`.
- **A tick** is asked back with `select=id,is_checked,tick_pending_by,crossed_out_at`. Pending is `tick_pending_by` = me with `is_checked` false; refused is `is_checked` differing from what was sent with no pending of mine. Both are followed by a full pull of the list (the stored state wins). `SupabaseRest.patchListItemRowStored`, `ItemRules.tickReply`.
- **A pulled `not_added` tombstone** whose author is me and whose `removed_at` is recent says "Not added: only admins add items to this list." once.
- Older servers answer neither differently from today; the default backend methods fall back to the old calls.

### 13.3 RPCs (`GroupsWire`, `GroupsClient`; refusals are `GroupError`)

`clearlist_group_add_list(p_group, p_list)`, `clearlist_group_remove_list(p_list)`, `clearlist_set_list_rules(p_list, p_rules, p_follow_group)`, `clearlist_review_ticks(p_list, p_items, p_action)` with `confirm`, `reject` or `withdraw`, `clearlist_item_history(p_list, p_before, p_limit)`, `clearlist_restore_items(p_list, p_items)` and `clearlist_empty_item_history(p_list)`. Replies and the refusal hints (`group_top_level`, `in_group`, `not_a_group`, `in_other_group`, `group_missing`, `other_owner`, `has_children`, `has_bills`, `too_many`; `not_admin`, `owner_only`, `forbidden`, `invalid_request`, `account_unavailable`, `PGRST202`) are as in DESIGN.md §3.1 13, §3.2 10 and §4. The members reply gains `isGroup`, `groupId` and `groupMembers` (`MembersState`).

### 13.4 Sync

- **Group pull:** `GET grocery_lists?group_id=eq.<G>&or=(deleted_at.is.null,id.in.(<known ids>))&select=*&order=id.asc&limit=100` (`SupabaseRest.groupPath`). `reconcileAllShared` imports each live list of a joined group as a shared copy with the higher of the group role and any list-level role, revokes a list that left the group unless it has its own membership, and revokes every list held only through a group whose own copy was revoked. A list-level share whose group can't be read is a normal list. The realtime group channel (`realtime:coop:<G>`, DESIGN.md §4 §5.23) is **not** joined yet: group changes arrive at the next foreground, reconnect or open.
- **Sharing a group:** `shareGroup` uploads the root and its lists as sole-writer rows (group first), bootstraps the owner row on the root, upserts the items and creates the invite on the root. Sharing one list stays `shareList`.
- **Moves:** shared groups are online only (`moveListIntoGroup`, `moveListOutOfGroup`, then a pull); personal groups are a local change that goes in the next backup.
- **list-notify:** `collected` from a non-admin on an approval list is turned into `pending` by the server; Android adds no new kind. The "reviewed" alert to the ticker (lead decision P6) is a server kind the Android push path has not been given yet.

**Groups, rules and history (list groups and List Rules, `20261219100000` / `20261219100100`, applied 19 Dec 2026; docs/groups/DESIGN.md §4).** The `items` section also covers rows the person removed, ticked or has pending, on lists they are still on. Lists include the rule columns and `group_id`. A new last section `tick_reviews` holds the reviews of their pending ticks and those they made (server-only table `clearlist_tick_reviews`, kept a day for the `reviewed` alert). Sections keep their order, so a cursor stays valid.

## 14. Projects (ClearList V2; migration `20261223100000`, applied 25 December 2026)

Design: `docs/clearlist-v2/ARCHITECTURE.md` A5. Tests: `supabase/tests/projects-links.test.mjs`, `projects-lifecycle.test.mjs`. No released app calls or sends any of this.

A project is a `grocery_lists` row with `layout = 'project'`; its items are its tasks. Every list rule in this document applies to it unchanged: sharing, groups (`group_id`), the item writes, List Rules, history, bills, ownership, deletion. `parent_list_id` stays null.

### 14.1 Columns

- **`layout = 'project'`** goes in the owner-only structure group (§5.4, §13.1). A list keeps its members and its admins when it becomes a project, or stops being one. A change to or from `itinerary` still removes delegated admins.
- **`project_type`**: null reads as `general`; so does a value the app doesn't know, which it keeps. Always send it when making a project: a row with a `project_type` and another layout is a project that an older app turned into something else, and the app may suggest turning it back.
- **`project_budget_minor` and `project_budget_currency`**: one group, sent whole, `null` for both when cleared. Minor units of the currency (ISO 4217 exponent, as for bills). Don't read or write the list's `budget` for a project: it has no currency.
- **The date** is `event_at` / `event_end_at`, and the place `event_place` / `place_*`, as on any list.
- **Who writes them:** the owner and editors, with the metadata PATCH (§5.4). On a server without the migration that PATCH answers `PGRST204`, so apply the migration first.
- Refused values answer `23514` (`grocery_lists_project_type_check`, `_project_budget_range`, `_project_budget_currency_format`, `_project_budget_pair`).

### 14.2 `clearlist_project_links(p_project uuid) → json`

Anyone on the project. Links in the order they were made:

```json
{"projectId": "<uuid>", "canEdit": true, "links": [
  {"id": "<uuid>", "role": "shopping", "state": "open", "kind": "list", "targetId": "<uuid>", "name": "Groceries", "emoji": "🛒", "archived": false},
  {"id": "<uuid>", "role": "menu", "state": "private", "kind": null, "targetId": null, "name": null, "emoji": null, "archived": null}]}
```

| `state` | Meaning | Set |
|---|---|---|
| `open` | the caller can open the target | everything; `kind` is `list`, `trip` (a trip or one of its stops) or `recipe` |
| `gone` | the caller could open it, and it was deleted | `kind`, `targetId` |
| `private` | anything else: not the caller's to open, whether it exists or was deleted | only `id`, `role`, `state` |

- The answer is per reader and current: a rename, an unshare or a move into the group shows at the next read. Don't store names or ids from it where another account could read them.
- `role` is one of `menu`, `shopping`, `preparation`, `responsibilities`, `expenses`, `itinerary`, `other`; read an unknown one as `other`. Read an unknown `state` as `private`.
- A target deleted for good takes its links with it.

### 14.3 `clearlist_project_add_link(p_project uuid, p_role text, p_list uuid DEFAULT NULL, p_recipe uuid DEFAULT NULL) → json`

The owner and editors of the project, for a target they can open (viewing it is enough). Exactly one of `p_list` (a list, a trip or a stop) and `p_recipe`. Replies `{"projectId", "linkId", "added"}`; `added` is `false` when that target already had that role, so a retry is safe. The same target may be linked in several roles.

### 14.4 `clearlist_project_remove_link(p_project uuid, p_link uuid) → json`

The owner and editors, for any link of the project, a private one included. Replies `{"projectId", "linkId", "removed"}`; `removed` is `false` when it was already gone. The target is untouched. It still works after the project stopped being one.

To change a role, add the new link, then remove the old one.

### 14.5 Refusals

| Code | `hint` | When |
|---|---|---|
| `42501` | `account_unavailable` | no session, or an account being deleted |
| `42501` | `forbidden` | not on the project, or it is deleted or doesn't exist (one answer) |
| `42501` | `read_only` | a viewer adds or removes |
| `42501` | `target_unavailable` | the target is deleted, not the caller's to open, or doesn't exist (one answer) |
| `22023` | `invalid_request` | a missing id, an unknown role, no target or two |
| `23514` | `not_a_project` | adding to a list whose layout isn't `project` (message prefix `clearlist_project: `) |
| `23514` | `not_linkable` | the target is a group or a project |
| `23514` | `too_many` | the project has 50 links |

Anon answers `42501` without a hint. A server without the migration answers `404 PGRST202`: hide links.

### 14.6 Sync

- **Realtime:** `project_links` isn't published. A link made or removed updates the project's `grocery_lists` row (`updated_at`, `last_modified_by`) in the same transaction, which arrives on the list's channel and on its group's (§4.7). On an UPDATE of a project's row, fetch its links again, **your own echo included** (the echo filter of §4.3 is for the row's columns).
- **A target's own changes** (renamed, unshared, deleted) don't touch the project. Fetch links again when the project opens and at foreground.
- **Online only.** Don't queue adds or removals; the server checks both sides at the moment of the write.
- **Personal lists.** The server needs a row for both sides. A personal project keeps its links on the device; when it is shared, upload it, then add each link. Upload a personal target first as a sole-writer row, as before moving one into a shared group.

### 14.7 Export and deletion

The account export (§12) gains a last section, `project_links`: links the user made, whole; links others made on projects the user owns, with only `id`, `project_id`, `role` and `created_at`. Account deletion hands a shared project over with its links, removes links to anything that goes with the account, and clears `created_by`.

### 14.8 The project summary (computed on the device)

Next step, progress, who has what, and the budget are pure functions of what the device already holds: `ios/Clearlist/UtilitiesProjectSummary.swift`, checked by `ios/ClearlistTests/ProjectVectors.json`. Android ports the code and runs the same file. The rules are in the Swift file's header.

---

## 15. Smart Inbox: choosing a destination (ClearList V2; migrations `20261225100000` and `20261231100000`, applied 25 December 2026)

For apps that let the person choose where a captured item is saved. Released apps keep the contract in
`docs/universal-inbox/CONTRACT.md`: `inbox_state` and the four writers answer what they always did, byte for byte
(`supabase/tests/inbox-v1-wire.json`), whether the flag is on or off and whatever a newer app does beside them. Everything
here waits for the server flag `destinations`, except §15.7 and §15.8. All calls are `POST /rest/v1/rpc/<name>` as the
signed-in person.

`quotes`, `reviewed`, §15.7 and §15.8 came with the second migration. A server without it leaves the two fields out and answers
the calls `404 PGRST202`: do what the app did before, and show no error.

**The rule for the app:** use §15.1 instead of `inbox_state`, and §15.2 instead of `inbox_decide('confirm'|'correct')` +
`inbox_claim_apply`, for actions that take a destination. `dismiss`, `needs_review`, `inbox_undo`, and every call for
`trip.update_plans`, `trip.cancel_plans`, `receipt.refund` and `bill.draft_split` stay as they are, with one exception: a
message whose booking changes the person went through one by one is closed with §15.7, not `dismiss`. Undo is always `inbox_undo`.

### 15.1 `inbox_state_v2(p_since text = null, p_limit int = 100, p_contract int = 2) → json`

Send the highest contract the app reads. The answer is `inbox_state`'s, with `v: 2` (never above what was asked),
`destinations` (whether choosing is available to this person now) and these additions. If `destinations` is false, use the
older flow. A server without the migration answers `404 PGRST202`: use `inbox_state`.

On each **import**:

```json
{"details": {"type": "event", "subtype": "concert", "provider": "ticketmaster", "provider_claimed": false, "cancels": false,
   "cancel_by": "2027-03-01 18:00 Europe/London", "cancel_by_zone_assumed": true, "sent_at": "2026-12-01T10:15:00+00:00",
   "shape": {"input": {}, "result": {}}, "facts": [{}],
   "quotes": [{"action": "<uuid>", "field": "date", "text": "Fri 5 March 2027, doors 18:30"}]},
 "booking": {"entity": "<uuid>", "import_id": "<uuid>", "action_id": "<uuid>", "origin_action": "<uuid>", "sent_at": null,
   "captured_at": "…", "plans": [{"plan": "<uuid>", "cancelled": false, "said": {}}]}}
```

| Field | Meaning |
|---|---|
| `details` | null for an item read before the flag was on: treat it as `notSure` |
| `type` | `travel`, `event`, `appointment`, `shopping`, `receipt`, `recipe`, `link`, `document`, `notSure` (the apps' `DestinationItemType`) |
| `subtype` | null, or `flight`, `train`, `coach`, `ferry`, `hotel`, `carHire`, `concert`, `theatre`, `sport`, `cinema`, `restaurant`, `appointment`, `delivery`, `other`, `invoice`, `place`. Read an unknown one as none |
| `provider`, `provider_claimed` | a code from the server's table. `claimed`: only a "From:" line says so, which anyone can write. Say "says it is from", never "from" |
| `cancel_by`, `sent_at` | only when the source states it. `cancel_by_zone_assumed`: no zone was printed, so say the time is taken as local |
| `shape.input` | `BookingShape`'s input without `trips`. **Run the app's own engine on it with all the person's trips**: the server sees shared ones only |
| `shape.result` | the server's answer with those shared trips. Use it only if the app can't run its own |
| `facts` | one `BookingFacts` per booking read, with `plan`, the id it would be filed under |
| `quotes` | the words, as printed, that a waiting action's values were read from: at most three for each action, most useful first, 80 characters each (`…` marks a cut). `field`: `date`, `place`, `title`, `reference`, `merchant`, `total`, `statement`; ignore an unknown one. Show `text` as a quotation, as plain text, only beside that action. Empty for a photo, for a decided action, and where the words could hold a card or account number. Keep it no longer than the rest of `details`, and never log it |
| `booking` | what the last confirmation **the person filed** for this booking said; null if none. `said` has `BookingFacts`' names, without zones (`BookingChange` accepts a missing zone). When `sent_at` is null use `captured_at` |

After an item's text is deleted (retention), `shape` is null and `facts` and `quotes` are empty; the rest stays.

On each **action**:

| Field | Meaning |
|---|---|
| `apply` | `{kind, payload}`: **what to file.** `kind` is the action's own, or `event.create`, whose payload is `{new_ids: {events: [uuid]}, events: [plan]}`, one id per event, each event shaped as a plan. The action's own `kind` stays `trip.add_plans` |
| `destination` | null until chosen; then `{calendar, kind, id, shared, checked, calendar_outcome, calendar_at}`. `checked: false`: the server doesn't know this id, so the app checks it |
| `asked_again` | null, or the choice that was handed back: `{calendar, kind, id, reason, at}`, `reason` one of `gone`, `archived`, `view_only`, `wrong_kind`, `cancelled`, `failed`. Say why and ask |
| `undo` | null until filed; then `{records, calendar_stays}`. `calendar_stays`: say that an entry may still be in the phone's calendar and that ClearList can't remove it |
| `reviewed` | true: closed with §15.7. `state` is then `dismissed`: say "Reviewed", not "Dismissed" |

An action that is `applying` or `applied` with a `destination` must never go down the older filing path.

### 15.2 `inbox_choose(p_action uuid, p_version int, p_device uuid, p_destination json, p_payload json = null) → json`

The person's choice. In one step it checks the target, stores the choice, confirms the action (or corrects it with
`p_payload`, in the shape of `apply.payload`) and claims it for this device for 24 hours.

`p_destination` is `{"calendar": bool, "kind": "list"|"group"|"project"|"trip"|"newTrip"|null, "id": uuid|null}`: the calendar,
one place in ClearList, or both. `id` goes with every kind but `newTrip`. Any other key is refused; never send a name.
`calendar` and `newTrip` are for `trip.add_plans` actions only.

- Answers `{action, import, unresolved}`, shaped as in 15.1. File `action.apply` at `action.destination`, under the ids given,
  then call 15.4.
- **A new trip is made only for `newTrip`.** Preselecting it is a suggestion; the tap is the person's.
- The same call again from the same device is safe and answers the action as it is now.
- **Online only.** Don't queue a choice; queue the acknowledgement.

### 15.3 `inbox_resume(p_action, p_device)` and `inbox_release(p_action, p_device, p_reason)`

- **`inbox_resume`**: call it before filing a choice left over from an earlier launch, on this device or (after the 24 hours)
  another. The target is checked again. If it can't be saved to, the answer is the action back in `proposed` with
  `asked_again` set, not an error. Before adding anything, look for the records by id: another device may have added them.
- **`inbox_release`**: this device can't file it (`reason` as in `asked_again`). The item goes back to be asked.

### 15.4 `inbox_ack_choice(p_action uuid, p_device uuid, p_applied json = null, p_calendar text = null) → json`

`p_applied` is `{id: fingerprint}`, as for `inbox_ack_applied`; for `event.create` the ids are the events'. A trip id is refused
unless `newTrip` was chosen. `p_calendar`, only when the calendar was chosen:

| Value | Send it when |
|---|---|
| `saved`, `cancelled` | iOS: what `EKEventEditViewController` reported |
| `opened` | Android: the calendar was opened. That is all it knows |

- The calendar alone needs `p_calendar`. `cancelled` then files nothing and asks again. With a list too, the list is filed.
- The outcome may come in a second call, after the records. It only becomes surer: `cancelled`, `opened`, `saved`.
- Queue it when offline and send it whenever the app is back; a repeat is safe. `invalid_state` means the item was decided
  again meanwhile: drop the call and leave the records alone.

### 15.5 `inbox_autonomy() → json` and `inbox_set_autonomy(p_type text, p_level text) → json`

Both answer `[{type, level, can_file}]` for all nine types. `level` is null (not set: today's behaviour), `ask` (always ask, with
nothing preselected), `suggest` (one tap accepts) or `auto`. `auto` only where `can_file` is true: `travel`, `receipt`,
`recipe`. **`auto` turns nothing on**: `inbox_settings.auto_file` and every other gate still decide, so say so beside it.
`ask` and `suggest` hold back an item that would have filed by itself; the app does the rest. Null resets.

### 15.6 Refusals

Those of the older device RPCs (`docs/universal-inbox/CONTRACT.md`), and:

| Code | `hint` | When |
|---|---|---|
| `P0001` | `unavailable` | choosing is off for this person. A choice already being filed can still finish |
| `P0001` | `destination_unavailable` | the target can't be saved to now; `details` is `{"reason": "gone"\|"archived"\|"view_only"\|"wrong_kind"}`. Nothing changed: ask again. `gone` covers deleted and no longer shared, on purpose |
| `P0001` | `not_chosen` | the action has no choice being filed; `details.state` says where it is |
| `P0001` | `claimed` | also an older call on a chosen action, from another device |

### 15.7 `inbox_mark_reviewed(p_action uuid, p_version int) → json`

Closes a message about a booking already on a trip once the person has accepted at least one of its changes and the device has
made them: a `trip.update_plans`, `trip.cancel_plans` or `trip.add_plans` action (a confirmation read as new, where only the
device knows the trip), still `proposed`. **Which fields were accepted is not sent.** If they accept none, use `dismiss`.

- Answers `{action, import, unresolved}`, shaped as in 15.1. The same call again with the same version is safe and answers the same.
- The action's state is `dismissed` and the import's follows from it, because released apps know that state: they show the
  item as closed, with nothing to file and no Undo. `applied` would tell them the server's whole change was filed. Only
  `reviewed` in 15.1 tells the two apart.
- It isn't counted as a rejection or a correction, and rules learn nothing from it. `booking` (15.1) still says what the last
  *filed* confirmation said.
- It doesn't need `destinations` on. On `404 PGRST202`, use `inbox_decide('dismiss')`.
- Refusals: `stale_version` (`details`: `{version, state}`; read again), `invalid_state` (already decided), `invalid_request`
  (another kind of action), `not_found`. None of them is a reason to dismiss instead.

### 15.8 `inbox_learned_filing() → json` and `inbox_set_learned_filing(p_on bool) → json`

Both answer `{"learned_filing": bool}`: whether an item may file by itself when **a learned rule** decided it. True until the
person turns it off. It only matters while `inbox_settings.auto_file` is on, and never turns anything on.

- Off: such an item waits in review, with `match.rule.source` = `learned`, `match.rule.automated` = false and
  `rule_not_automated` among `match.policy_reasons`. Items filed by a rule the person stated, or from their own reading, go on as
  before, and so does learning. `inbox_rules()` then shows a ready learned rule as `suggested`: load it again after a change.
- An item already approved isn't called back, as with `auto_file`.
- On `404 PGRST202`, the only switch is `auto_file`, which stops all filing by itself: keep that switch and its words.

---

## 16. Recipes, planned meals and cooking together (ClearList V2; migrations `20261226100000` and `20261226110000`, applied 25 December 2026)

Design: `docs/clearlist-v2/ARCHITECTURE.md` A6. Tests: `supabase/tests/recipes-meals.test.mjs`, `cooking.test.mjs`. Release order: `supabase/ROLLOUT.md`. No released app calls or sends any of this. Both apps store and sync §16.1 and call §16.3-§16.5; neither calls the cooking functions (§16.6) from Android yet.

A week's plan is a project (§14) with `project_type = 'meal_plan'`. Its planned meals are its items; its shopping list is a linked list (role `shopping`); its recipes are linked recipes (role `menu`).

### 16.1 Two values on an item

Both are JSON **text**, written with sorted keys and no spaces, so the two apps produce the same bytes. Each is one value: it merges whole. Codecs: iOS `PlannedMeal` and `MealShoppingRecord` (`UtilitiesPlannedMeal.swift`), Android the same names (`core/features-logic` `PlannedMeal.kt`); shared cases: `MealShoppingVectors.json`, sections `planned` and `records`.

**`meal`**, on an item of the plan. The item's name is the meal's name, its tick means eaten or done, its assignee is who cooks.

```json
{"date":"2026-12-26","link":"<project link id>","servings":4,"slot":"dinner"}
```

| Key | Value |
|---|---|
| `date` | required; the plan's local day, `yyyy-MM-dd`. No time zone is applied |
| `slot` | required; `breakfast`, `lunch`, `dinner`, `snack`, `other`. Read an unknown one as `other` and write it back as it was |
| `servings` | optional; a whole number. Absent: as the recipe is written |
| `link` | optional; the id of one of **this project's links** (§14.2), lowercase. **Never put a recipe's id here**: everyone on the project reads the item, and a recipe's id is the author's to give |

**`meal_shopping`**, on an item of the shopping list:

```json
{"amount":"400","key":"<MealShopping entry key>","link":"<project link id>","name":"Spaghetti","unit":"g"}
```

`key`, `name`, `amount`, `unit` and `pack` (`{"amount","unit"}`) are what the plan gave the item; pass them to `MealShopping.propose` as `Added`. `link` is the plan's link to this shopping list: only offer to change items whose `link` is one of the plan's own.

- Keep unknown keys. A value the app can't read stays as stored: show the item by its name, and treat its shopping as the person's own.
- A `link` that `clearlist_linked_recipes` (§16.5) doesn't return is private or gone. Show the item's name; don't say which.
- A personal project uses its device-side link ids. When it is shared, `clearlist_project_add_link` gives new ids: rewrite each meal's `link`, and each shopping item's, in the same step.
- **Don't put dietary or allergen notes in either value, nor in an item's name or note, without asking**: everyone on the list reads them.

### 16.2 Syncing them

- **Full rows of a shared list** carry a key only when the value is set. **PATCHes** carry it only when it changed, `null` to clear. The merge is the usual three-way one, on the text.
- **On the device** null means "never had one" and `""` means "taken away", so that a sole-writer row (first share, backup) can send the `null`. `""` is never sent, and reads as no value.
- A text over the column's limit isn't sent and isn't cut.
- **A released app never erases them.** Its full rows are upserts without these keys, and its PATCHes hold only what it changed (`recipes-meals.test.mjs`).
- **A server without the migration** answers `PGRST204` only to a row that has a meal. An item that never had one makes the same request as in V1 (`PlannedMealSyncTests.swift`, `PlannedMealSyncTest.kt`).

### 16.3 `clearlist_save_recipe(p_recipe uuid, p_document text, p_revision integer DEFAULT 0) → json`

Stores the caller's own recipe. Send it when its author first puts it on a shared project, and after each edit from then on; a recipe that was never shared stays on the device and in its owner's iCloud. `p_document` is `RecipeDocument`'s encoded JSON, version 1. `p_revision` is the last revision this device saw, `Recipe.sharedRevision` (none: 0).

`{"recipeId", "status", "revision"}`:

| `status` | Meaning | Do |
|---|---|---|
| `saved` | stored, or already stored as these exact bytes | keep `revision` in `sharedRevision` |
| `conflict` | another device saved since, or the recipe was deleted (`revision` 0). Nothing stored | read it (§16.4), let the person choose, save with the new revision |

- It writes the `recipes` row too: `title` from the document, never public.
- A document holding `\u0000` is refused.
- An id that belongs to another account answers `target_unavailable`: after an account switch, save under a new id.
- Limits: 120 changes an hour (`rate_limited`); 500 recipes and 20 MB an account (`too_many`).
- **Deleting:** `DELETE /rest/v1/recipes?id=eq.<id>`, the author's own, as today. The document and every link go with it.

### 16.4 `clearlist_read_recipe(p_recipe uuid) → json`

`{"recipeId", "revision", "mine", "document", "dietaryWithheld"}`. The author; anyone it is shared with (§16.5); anyone, if public. `document` is null and `revision` 0 for a recipe with no structured document.

**Dietary notes.** `document.dietary` holds notes with `from` `source` (what the recipe states) or `person` (what its author wrote). A member gets the `source` ones. The `person` ones come only with `with_dietary`; otherwise they are left out and `dietaryWithheld` is `true`. Then say that its author has notes they haven't shared. **Never show a recipe as free of an allergen because no note is there.**

Don't write a recipe that isn't `mine` into the library: hold it only while the plan is open or as a cache cleared with the project.

### 16.5 Sharing with a project

**`clearlist_share_recipe(p_project uuid, p_link uuid, p_share text) → json`**: the recipe's author only. `p_share` is `none`, `recipe` or `with_dietary`; it holds for every link of that recipe on that project. Replies `{"projectId", "linkId", "share"}`. Linking (§14.3) shares nothing by itself, so ask at that moment, and ask about dietary notes separately. It lasts while the link stands and both people are on the project. The author can take it back after leaving.

**`clearlist_linked_recipes(p_project uuid) → json`**: anyone on the project.

```json
{"projectId": "<uuid>", "recipes": [
  {"linkId": "<uuid>", "recipeId": "<uuid>", "name": "Carbonara", "revision": 3, "mine": true, "share": "recipe"}]}
```

Only what the caller can open. `share` is set on their own, null on others'. Read a recipe again when its `revision` is higher than the one held. `clearlist_project_links` answers `open` for the same recipes.

A share given or taken back touches the project's row (§14.6). An edit of a recipe doesn't: fetch when the plan opens and at foreground. All five calls are online only; queue nothing.

### 16.6 Cooking together

A session is a log of taps. The server stores no step state and no timer: each phone runs `CookPlan` over the same plan, cooks and events, and gets the same answer. A **personal** project cooks on the device with the same code and calls nothing.

**`clearlist_cook_start(p_project uuid, p_plan text, p_cooks uuid[]) → json`**: owners and editors. Starts, or joins the live session (`"started": false`; the plan sent isn't used). `p_cooks`: 1 to 20 people who can edit the project, in order.

`p_plan`, with **no other key anywhere** (another one is refused, so a recipe's dietary notes can't travel in it):

```json
{"version": 1, "serveAt": 1798300800, "equipment": {"oven": 1},
 "dishes": [{"key": "a", "title": "Lasagne", "servings": 4, "ingredients": ["500 g mince"]}],
 "steps": [{"id": "a:1", "dish": "a", "text": "Brown the mince", "minutes": 10, "handsOn": true, "after": [], "equipment": ["hob"]}]}
```

At most 300,000 bytes, 20 dishes and 200 steps; `minutes` 1 to 10,080; `serveAt` from a day ago to a week ahead. **Everyone on the project reads the titles, ingredients and step texts**, so say so before cooking from a recipe that isn't shared there.

**`clearlist_cook_sync(p_project uuid, p_session uuid DEFAULT NULL, p_after integer DEFAULT 0, p_events jsonb DEFAULT '[]') → json`**: anyone on the project reads; owners and editors send. Null `p_session`: the live one. `p_after` is the last `seq` held. `p_events`, in the order tapped, at most 100:

| Key | Value |
|---|---|
| `id` | a uuid made at the tap. A retry with it is stored once |
| `kind` | `started`, `paused`, `resumed`, `finished`, `reopened` |
| `step` | the step's `id` |
| `ago` | whole seconds between the tap and this call, from a **monotonic** clock, never the phone's time |
| `seen` | the last `seq` held at the tap (absent: `p_after`) |

Both reply:

```json
{"sessionId": "<uuid>|null", "projectId": "<uuid>", "now": 1798290000, "startedAt": 1798289000, "expiresAt": 1798344000, "endedAt": null,
 "plan": "<text, only when p_after is 0>", "cooks": [{"id": "<uuid>|null", "onProject": true}],
 "events": [{"seq": 1, "id": "<uuid>", "kind": "started", "step": "a:1", "at": 1798289100, "by": "<uuid>|null"}]}
```

`sessionId` null: there is none (then only `projectId` and `now` come with it).

**`clearlist_cook_end(p_project uuid, p_session uuid) → json`**: any owner or editor, for everyone. `{"sessionId", "ended"}`. Otherwise it ends 12 hours after the serving time.

What a client does:

- **Feed `CookPlan`:** steps, equipment and `serveAt` from `plan`; `notBefore` = `startedAt`; `cooks` in order, with a distinct placeholder for each null id; events as they are. Keep a cook with `onProject` false in the input, so nobody's steps move, and show that they left.
- **Clock:** keep `now` minus the phone's monotonic clock from each reply, and give `CookPlan.live` that time. A phone with the wrong time then shows the right timer.
- **Offline:** show a tap at once and queue it. Keep the last reply and the queue on disk; the timers follow from them, so they survive the app being closed. Schedule a local notification at a step's end, naming neither the recipe nor its notes on the Lock Screen by default.
- **Restart:** a monotonic clock starts again with the phone. For a tap queued before a restart, use the difference in the phone's own time; the server keeps it within the session.
- **When to sync:** on opening, at foreground, after a tap, when the project's row changes in realtime (your own echo included), and about every 30 seconds while the cooking screen is visible.
- **Stop:** drop the queue when `endedAt` is set or `sessionId` is null. On `read_only` drop the queue and go on watching. On `forbidden` drop the queue and delete the local copy.

| Case | Result |
|---|---|
| Two people finish one step | both taps are stored; the first finishes it, the second changes nothing |
| A tap sent twice, or out of order | stored once by `id`; order is `at`, then the kind, then the person |
| A wrong clock | not used: the server works out `at`, `ago` before the call and never before the session, then moved to at least a second after what the sender had seen of that step |
| Someone removed | their next call is refused, with whatever they had queued; earlier taps stay |
| An account deleted | its name leaves the taps and the cooks; the session goes only if that person started it |

### 16.7 Refusals

| Code | `hint` | When |
|---|---|---|
| `42501` | `account_unavailable` | no session, or an account being deleted |
| `42501` | `forbidden` | not on the project, or it is deleted or doesn't exist (one answer); sharing a recipe that isn't the caller's |
| `42501` | `read_only` | a viewer starts, taps or ends |
| `42501` | `target_unavailable` | the recipe is deleted, not the caller's to open, or doesn't exist (one answer) |
| `42501` | `rate_limited` | 120 recipe saves an hour; 200 taps a minute |
| `22023` | `invalid_request` | a missing id, a value out of bounds, a document or a plan of the wrong shape |
| `23514` | `not_a_project` | cooking on a list whose layout isn't `project` |
| `23514` | `not_a_cook` | someone in `p_cooks` can't edit the project |
| `23514` | `too_many` | 500 recipes or 20 MB; 20 sessions a day; 2,000 taps a session |

No message holds any of the content. Anon answers `42501` without a hint. A server without the migrations answers `404 PGRST202`: hide sharing a recipe and cooking together; the plan and cooking on the device still work.

### 16.8 Realtime, export and deletion

- None of the new tables is published. `meal` and `meal_shopping` arrive with the item's row, as any column.
- The account export (§12) gains, after `project_links`, the sections `recipe_documents` (the caller's own, whole), `cooking_sessions` (those they started, with the plan), `cooking_cooks` and `cooking_events` (their own rows). `meal` and `meal_shopping` come with `items`. Someone else's `recipe_share` isn't included.
- Account deletion takes the person's recipes, their links and the sessions they started. A plan handed to a new owner keeps its meals; those of a deleted recipe show their names.
- The 30-day scrub of deleted items empties both values.

---

## 17. Ask ClearList (ClearList V2; Edge function `assistant`, migration `20261227100000`; NOT deployed, applied 25 December 2026)

`POST /functions/v1/assistant`, `Authorization: Bearer <session>`, one JSON object of at most 262,144 bytes. Unknown keys are refused at every level. Source: `supabase/functions/assistant/`, `supabase/functions/_shared/ai/`. Only a question that `NativeCommand` didn't understand comes here.

### 17.1 Ops

| `op` | Other keys | Answer (200, all with `v: 1`) |
|---|---|---|
| `status` | none | `available`, `consent`, `consent_version` |
| `consent` | `version`: the wording's version, or `null` to withdraw | as `status` |
| `ask` | `request`, `picked` | the result (§17.3), with `approvals` |
| `revise` | `requestId`, `index`, `proposal`, `timeZone` | `proposal`, `approval` |
| `approve` | `requestId`, `index`, `proposal`, `token`, `timeZone` | `state`, `undo`, `key` |
| `undo` | `undo` | `state`, `kept` |

- **`status`.** Show Ask only while `available` is true. It gives no reason, limit or use. A 404, any error or no network: hide Ask.
- **`consent`.** Show the wording for `consent_version` and send that number. An older or newer number is `invalid_request`. When `consent` is false, ask again: the version may have moved. Withdrawing works while Ask is off, and takes effect at the next call, including one already being prepared.

### 17.2 `ask`

`request`:

```json
{ "schemaVersion": 1, "requestId": "<uuid>", "commandId": "<uuid>", "purpose": "assistant.command",
  "command": "What is left to buy?",
  "context": [{ "ref": "L1", "type": "list", "id": "<id>", "revision": "<text>", "shared": true, "title": "Groceries", "lines": ["Milk", "Eggs [done]"] }],
  "evidence": [{ "ref": "E1", "text": "..." }],
  "day": "2026-12-22", "timeZone": "Europe/London", "locale": "en-GB" }
```

- `picked`: the ids of the shared lists, groups, projects and trips the person chose for this question (at most 30). A stop counts when its trip is picked. A shared record outside them is `422 list_not_picked`.
- UUIDs are lower case. `commandId` is the question: it is answered, and counted, at most once. Keep it for a retry: a question that failed can be asked again with the same id. The answer isn't stored, so if only the reply was lost the repeat says `already_answered`, and asking again takes a new id and counts again. `requestId` is this attempt.
- Limits: command 2,000 characters; 30 records of 100 lines, 300 characters a line, title 200; 4 documents of 30,000; and in total 24,000 characters of records and 40,000 of documents, counted again after placeholders. `AskContext` keeps well inside them.
- `type`: `list`, `item`, `project`, `group`, `trip`, `recipe`, `person`, `capture`. `ref`: a capital letter except E, then 1 to 99.

**A shared record's words come from the database, not from the request.** The server reads each one again as the caller. It uses the title, and for each line only the item the line names and only the kinds of detail the line has. An item that has gone or was renamed is left out. A record sent as private that the server finds is shared is treated as shared, so it needs picking too.

**A record that lives only on the device** is taken as sent and stays marked private. Its proposals never touch the server's rows.

**A line** is `Milk`, or `Milk [done; due 2026-06-01; for Sam; day 2026-06-02; time 19:00; ref AB12; price 3.50 GBP; at 1 High St; note oat]` with any of those details in that order. A line of only brackets is the record's own: `[starts 2026-06-01; ends 2026-06-08; place Rome]`. In an item's name `[` and `]` are written `(` and `)`.

### 17.3 The result

`schemaVersion`, `requestId`, `kind` (`answer`, `draft`, `clarification`, `action_proposals`, `abstain`: "not enough to go on"; an app reads an unknown kind as `abstain`), `text`, `fields` (`name`, `value`, `source`, `quote`), `proposals`, `missing`, `contradictions`, `sources`, and `approvals`: one entry for each proposal, a token or `null` for one that only reads.

A proposal: `{ action, target, params, risk, needsApproval, sources }`. `target` and any reference in `params` are `{ type, id, revision, shared }`. `risk` is `read`, `private` or `shared`, set by the server. The actions are in `proposals.ts` `KINDS`. None deletes, shares, invites, pays or sends a message.

**`dinner.propose`** (no target, risk `private`, always `device` when approved). `params`: `title`; `day` and `time` or `null`; `guests` and `budget`, the person's own digits as text or `null`; `menu` (1 to 12 dishes), `shopping` (up to 50, the amount first) and `preparation` (up to 30, each optionally starting `HH:MM `). The app opens Review Project with it and saves nothing until the person taps Save there. An app that doesn't know it shows it as an action to update for. `recipe.propose` and `meal_plan.propose` likewise open the recipe editor and a meal to check, and are saved only there; the app records `key` when the person saves.

A follow-up is an ordinary `ask` with a new `commandId`: its `command` holds the question before it and the new one, both shown before sending. No answer is sent back.

### 17.4 Approve

Show the proposal; send it back unchanged with its token, its `requestId` and its `index` (its place in `proposals`). A token lasts 10 minutes and covers that person, request, place, target, revision and every field. After an edit, call `revise` first and show what it returns: it carries the target's revision as it is now.

| `state` | Meaning |
|---|---|
| `done` | the server carried it out, now or at an earlier try of this approval |
| `device` | it still stands, and **the app must do it** (see below) |
| `pending` | a tick that waits for an admin |
| `already` | it was so already |
| `changed` | the target, or a record it names, has changed since it was shown. Show it again |
| `not_found` | not there for the caller, or the assignee isn't on the list |
| `read_only` | the caller may only view it |
| `refused` | the list's rules don't allow it |
| `dates` | the trip would end before it starts, or last over a year |
| `needs_app` | the trip has stops, or plans on a day being dropped: open Trip Details |

**The server carries out**, on a shared list, trip, group or project: `item.add`, `item.mark`, `assignment.propose`, and `trip.change` of `title`, `start_day` and `end_day`. It writes as the caller, so RLS and the List Rules apply. The rows arrive over Realtime like any other write, **but §4.3 drops them on the caller's own devices as their own echo**, and this device never wrote them. So fetch the list again after `done` or `pending`, and after an undo.

**The app does everything else** (`device`): anything new, reminders, recipes, meal plans, filing, a trip's destination or note, and anything private. For these the server guarantees only that the token is genuine, unexpired and for exactly this proposal, person and place, and that each shared record it names is still there for them at the revision shown. It does not know whether a private record still matches, whether the app applied the change, or whether it did so once. So the app must:

1. compare a private target's revision with what it holds, and show the proposal again if it differs;
2. record `key` (64 hex characters, the same for every repeat of one approval) with the change, and do nothing if it is already there;
3. use its ordinary commands, with their own permission checks;
4. provide its own undo.

**Double tap or lost reply:** send the same call again. It is carried out once.

### 17.5 Undo

`undo` in the answer is a token to keep on the device; it lasts 24 hours and works for that person only. It works while Ask is off and after consent is withdrawn. Nothing newer is ever overwritten.

| Action | Puts back | Limits |
|---|---|---|
| `item.add` | removes the items it added | Items changed since, or that the rules keep, stay: `partly`, or `changed` when all of them do |
| `item.mark` | the tick as it was | Only if nobody has changed the item since. A `pending` tick has no undo here: withdraw it as usual |
| `assignment.propose` | who had it before | Only if the item is unchanged since. Someone who has left isn't put back. Notifications already sent stay sent. No undo after a repeat |
| `trip.change` | the title or dates before | Only if the trip is unchanged since. No undo after a repeat |

`state`: `undone`, `partly`, `changed`, `refused`, `not_found`. `kept` is the number of added items that stay; 0 for every other action.

### 17.6 Refusals

`{ error, code }`. `error` is not for display.

| Status | `code` | What the app does |
|---|---|---|
| 401 | (none) | the usual session refresh |
| 400 | `invalid_body` | a bug |
| 403 | `ask_unavailable` | hide Ask |
| 403 | `consent_required`, with `consent_version` | show the wording |
| 403 | `account_unavailable` | the account is being deleted |
| 404 | `not_found` | a record isn't theirs, was taken away, was deleted or never existed: one answer |
| 409 | `approval_expired`, `approval_invalid` | show the proposal again (`revise`) |
| 409 | `undo_expired`, `undo_invalid` | say it can't be undone here |
| 409 | `in_progress`, `already_answered` | wait; or ask again with a new `commandId` |
| 413 | `body_too_large`, `too_large` | send less |
| 422 | `invalid_request` | a bug, or an unknown time zone |
| 422 | `list_not_picked` | ask whether that shared list may be used |
| 422 | `cannot_send` | the text holds something that may not be sent, such as a card number |
| 422, 502 | `no_answer` | say there is no answer |
| 429 | `limit_reached` | the person's own month is used up |
| 429 | `rate_limited`, with `retryAfter` and `Retry-After` | wait |
| 503 | `paused` | resting for everyone; try later |
| 503, 504 | `try_again` | try again with the same `commandId` |
| 500 | (none) | try again |

A refusal before the question is counted costs nothing.

### 17.7 `AskContext` (on the device)

`ios/Clearlist/UtilitiesAskContext.swift` and `AskContext.kt` in `:core:features-logic` choose what goes with a question. Both run `ios/ClearlistTests/AskContextVectors.json`. Pure; English only.

- **`send`**: `records` (the request's `context`), `picked`, `shows` and `leftOut`. **Show `shows`, with the records' titles and lines, and send only after the person says so.**
- **`which`**: ask which is meant: `same` (several of that name), `unsure` (only something like it), `shared` (the shared list on screen: may it be sent?) or `none`. Run it again with the answer in `pickedIDs`.
- **`no`**: `empty` or `tooLong`.

Only what is named, picked or on screen goes. Notes, booking references, prices, addresses and who has what go only when the question is about them. Attachments and links never go. **The wording must not promise that names or other details are removed: say that they may be shared with Anthropic.**

### 17.8 RPCs behind it

`clearlist_assistant_look_up`, `clearlist_assistant_apply` and `clearlist_assistant_undo` run as the caller and are the function's; apps don't call them. `clearlist_ai_feature_status` and `clearlist_assistant_names` are the service role's. No table, column or export section is added: questions, answers and approvals aren't stored. The use record and the consent are in §12's export (`ai_consents`, `ai_spend`).

### 17.9 What each list is for (optional; migration `20270107100000_list_about`; NOT deployed, applied 25 December 2026)

The V2 setting "Learn what my lists are for": off until the person turns it on. It has its own switch (`purpose:lists`), limits, consent and use record (feature `lists`), apart from Ask's. V1 never calls these ops.

**An iPhone with Apple's on-device model doesn't call them either.** It reads the lists itself, and nothing of a list or of the answer is sent (ARCHITECTURE A12). These ops are for the other phones. An iPhone that had agreed and becomes able withdraws the consent (`lists_consent`, `version: null`) and stops asking.

| `op` | Other keys | Answer (200, all with `v: 1`) |
|---|---|---|
| `lists_status` | none | `available`, `consent`, `consent_version`, as `status` |
| `lists_consent` | `version`: the notice's version, or `null` to withdraw | as `lists_status` |
| `lists` | `unit`, `locale`, `lists` | `lists`: one entry for each list asked about, in order |

```json
{ "op": "lists", "unit": "<uuid>", "locale": "en-GB",
  "lists": [{ "id": "<uuid>", "own": { "name": "Loft", "kind": "general", "items": ["Lagging", "Boards"] } }, { "id": "<uuid>", "own": null }] }
```

- At most 10 lists, each once. `own` holds a list only the person can reach: the name and up to 12 item names (the newest), each at most 120 UTF-16 units, and `kind` (`grocery`, `todo`, `packing`, `gift`, `general`). `own: null` is a shared list: **the server reads it itself, as the caller**, and takes its name and only the newest 12 items this person added.
- `unit` is this request. It is answered, and counted, at most once. The answer isn't stored: if only the reply was lost, ask again with a new one.
- An entry is `{ id, words }`, up to 6 general words of at most 40 characters in the person's language (none when the model couldn't tell), or `{ id, skipped }`:

| `skipped` | Meaning | The app |
|---|---|---|
| `not_found` | not theirs, deleted, archived, never backed up to the server, or shared when it was sent as private (or the other way round) | may ask another time, at most 3 times in all |
| `unknown` | a shared list whose items' authors can't be told | leaves it |
| `empty` | the name says nothing | leaves it |
| `sensitive` | it has a health, identity, bank or legal matter; it was not sent | leaves it |

- Refusals are §17.6's: `ask_unavailable`, `consent_required`, `limit_reached`, `rate_limited`, `paused`, `cannot_send`, `no_answer`, `try_again`, `already_answered`, `in_progress`, `invalid_request`, `too_large`. The server makes one call and never repeats it. **The app stops at the first refusal**, and tries again another day or when the person taps. No connection isn't a refusal: the app tries again when it is next opened. A batch refused for its own reasons (`no_answer`, `try_again`, `too_large`, `cannot_send`, `invalid_request`) counts as one of its lists' 3 readings.
- **On the device:** the words are kept with what filing has learned, never on the server. A list is read once, and once more if it is renamed (at most 3 readings of one list). Never sent: a list kept on this device, "Kept for later", archived lists, templates, groups, and a trip's stops. Turning the setting off, signing out, deleting the account and "Delete Smart Inbox Data" remove the words; turning it off also withdraws the consent. An app whose `lists` is answered `consent_required` turns its own setting off. A withdrawal the server couldn't be told is sent again when the app is next opened. Words the person removes stay removed, and that list isn't read again. The words are in Download My Data: `list_readings` in `clearlist-device-export.json`, `[{list_id, list, read_as, words}]`, with a `line` where the phone's own model wrote one.
- `clearlist_lists_to_read(p_lists uuid[])` (authenticated, SECURITY INVOKER, at most 20 ids) is the function's; apps don't call it. The use record and the consent are in §12's export (`ai_tasks`, `ai_spend`, `ai_consents`, `feature: "lists"`) and go with the account.

## 18. The trip hub (ClearList V2; migration `20261228100000`, applied 25 December 2026)

Design: `docs/clearlist-v2/ARCHITECTURE.md` A11. Tests: `supabase/tests/trip-hub.test.mjs`. Release order: `supabase/ROLLOUT.md`. No RPC, table or function is added: these are ordinary fields of lists and items, so the List Rules, the export, deletion and realtime cover them. **The migration must be live before a build that offers V2's trips.**

### 18.1 Columns

| Column | Value | Bounds |
|---|---|---|
| `list_items.cancel_by` | a booked plan's last moment to cancel: `yyyy-MM-dd[ HH:mm] <zone>[ assumed]`. ` assumed`: the message printed no zone, so one was taken for it; say so | the CHECK's pattern |
| `grocery_lists.travellers` | how many people go. Not the members | 1 to 99 |
| `grocery_lists.stay_draft` | the choice of where to stay while it is worked out: JSON text (§18.3) | 1 to 16,000 characters |
| `grocery_lists.project_budget_minor`, `project_budget_currency` | the trip's budget: §14.1's columns, on the trip's own row | as §14.1; the apps store more than 0 |

The three on `grocery_lists` are read and sent only for a list with `layout = 'itinerary'`, and mean something only on the trip itself (its top list).

**A packing list has no column.** It is a list of type `packing` inside a trip whose own type isn't `packing`. Crossed-out items don't count. A private list outside the trip isn't counted.

### 18.2 Syncing them

As §16.2, with two additions:

- **Full rows of a shared list** carry a key only when it is set; **PATCHes** only when it changed, `null` to clear. `travellers`, `stay_draft` and the budget pair each merge whole.
- **On the device** null means "never had one"; `""` and, for the numbers, `0` mean "taken away", so that a sole-writer row (first share, backup) can send the `null`. Neither mark is ever sent.
- **A column that isn't in a row means "keep"**, not "cleared". Realtime leaves a long `stay_draft` out of a row whose other columns changed, and a server without the migration sends none. (iOS `ColumnPresence`, Android `RemoteList.NO_DRAFT`.)
- A value outside the bounds isn't sent and isn't cut. A `cancel_by` in a zone the phone doesn't know is kept and shown as none.
- **A released app never erases them.** A server without the migration answers `PGRST204` only to a row that has one.

### 18.3 `stay_draft`, version 1

Sorted keys, no spaces, empty lists left out. Codec: iOS and Android `StayDraft`; shared cases: `StayDraftVectors.json`.

```json
{"activities":[{"day":"2027-05-02","item":"<item id>","minutes":120,"priority":3}],
 "bases":[{"address":"…","currency":"EUR","id":"b1","lat6":41900000,"lng6":12500000,"name":"Hotel Roma","price":9000,"zone":"Europe/Rome"}],
 "dayMinutes":480,"id":"<uuid>","legs":[{"from":"<id>","minutes":25,"to":"<id>"}],"stays":[{"base":"b1","from":"2027-05-01","nights":3}],"v":1}
```

Added before any release, so still version 1; all optional, keys in the same sorted order:

- on an activity: `opens`, `closes` ("HH:MM", the same every day);
- on a base: `checkIn`, `checkOut` ("HH:MM"), `minNights` (1 to 30);
- on the draft: `mode` (`walk`, `drive` or `transit`), `longest` (1 to 1440 minutes, the longest comfortable walk or journey).

A typed leg holds both ways unless the other way was typed too. Anything not typed is reported as not checked, never assumed.

- `lat6` and `lng6` are millionths of a degree. `price` is what the person typed for a night, in minor units. `legs` are travel times the person typed: **never store an estimate, and show a missing one as unknown.**
- A higher `v`: show nothing of it and don't write. Anything else that can't be read may be replaced.
- Everyone on a shared trip can read it. The last editor's wins whole.

### 18.4 What the last confirmation said

`BookingChange` compares three things: the new message, the plan, and what the last message said. The last is **not** in the columns above.

| The booking was | Read it from | On accept |
|---|---|---|
| filed from the inbox | the item's `booking` and `sent_at` (§15.1); only the person who filed it has them | `remembers: false` |
| added another way | `bookingSaidJSON` / `bookingSaidJson`, on this device (iOS: and the person's iCloud). **Never sent to the server** | `remembers: true` |

When the inbox files a plan it also writes the booking's `cancelByText` (§15.1 `cancel_by`, first plan only) and, on that device, `bookingSaidJSON` (the plan's facts and `sent_at`), so a later message has something to compare with without the server: `InboxBooking.stamp`, `InboxBookingVectors.json`. A proposed confirmation about a plan already on a trip offers the Booking Changes sheet (`InboxBooking`, `bookingRequest`); the device keeps the newer of the server's `said` and its own.

With neither, a difference may be the person's own edit: the comparison says so, and the app asks.

### 18.5 What the screens call

Only V2 screens, and nothing else writes these fields. Each write is one save, or nothing.

| For | iOS (`ServicesTripHub.swift`) | Android (`TripHubRepository`, `TripHubFacts`, `TripBookings`) |
|---|---|---|
| The hub | `TripHub.make(TripHubFacts.input(root, in:, bills:, now:))` | `TripHub.make(facts(rootId).input(now, bills))` |
| Travellers, budget | `root.tripTravellers`, `root.tripBudget` | `tripTravellers`, `tripBudget`; `setTravellers`, `setBudget` |
| Packing | `TripHubFacts.packingLists`, `packing`; `TripPacking.addList` | `facts.packingLists`, `packing`; `addPackingList` |
| A new message | `TripBookingEdits.checkIn(for:)`, `input`, then `BookingPlan.compare`; `accept` or `cancel` | `TripBookings.checkIn`, `input`, then `BookingPlan.compare`; `acceptBooking` or `cancelBooking` |
| Copying a trip | `TripCopyWriter.preview`, `write` | `copyPreview`, `copy` |
| Where to stay | `StayDrafts.read`, `trip`, `save`, `accept`; `StayDraft.setup`, `choosing` with `StayPlanner` | `StayDraft.read`, `facts.stayTrip()`, `saveStayDraft`, `acceptStay`; the same rules |

- **A changed booking:** show each change with its old and new value and let the person accept them one by one. Then show `applied`, `kept` (edited since, so left alone) and `cleared`. `unplacedNumber` is a new number with nowhere to go: say it.
- **A new place** should be looked up and passed as `place`. Without it, iOS keeps only the name, on that device; Android can't hold a place without its position, so it returns `place` in `kept`.
- **A stay** is two plans, `Check in: …` and `Check out: …`: its end is the check-out plan. A cancellation crosses out both.
- **A copy:** make one token when the preview opens and keep it while it is open. Show `leftOut`, and point out `namesWithReferences` before Copy is tapped. Photos, costs, people, references, cancel-by dates, travellers and the stay draft stay behind. The copy is always personal.
- **Accepting where to stay** adds a check-in and a check-out plan per stay, without a price or a reference. Say that nothing has been booked. `leftAlone` are activities that already have a day.

### 18.6 CloudKit

Deploy to Production before a build with V2 on, or iCloud drops them:

| Record type | Fields |
|---|---|
| `CD_ListItem` | `CD_cancelByText`, `CD_bookingSaidJSON` (String) |
| `CD_ClearList` | `CD_stayDraftJSON`, `CD_projectBudgetCurrency` (String); `CD_travellers`, `CD_projectBudgetMinor` (Int64) |

CloudKit also makes a `CD_…_ckAsset` field for a long String when the development schema is initialised; deploy those with them.

## 19. Item details of any kind (V2, off)

The design is `docs/clearlist-v2/ARCHITECTURE.md` A12. The server and both apps read and write this one value. Shared cases: `ios/ClearlistTests/ItemFactsVectors.json` for the value, and `supabase/tests/inbox-item-action-vectors.json` for the two kinds of proposal (19.5, 19.6), which each app's payload check should answer as the server does.

### 19.1 `facts`, version 1

A JSON object of at most 16,384 bytes, counted as `octet_length(facts::text)`: Postgres writes a space after each comma and colon, and the apps count them too. Every text is one line with no control or direction-override characters, and a character is a code point. Every key but `v` is optional; an empty one is left out. A reader ignores a key it doesn't know and keeps it when it writes. A value with another `v` is shown as "Details from a newer version" and never written over. A row that can't be read is ignored and kept in the same way.

```json
{
  "v": 1,
  "type": "ceramic tile sample",
  "look": "product",
  "concepts": ["tile", "bathroom", "flooring"],
  "summary": "Matt sage tile, 20 × 20 cm",
  "fields": [
    {"id": "f1", "label": "Size", "kind": "text", "text": "20 × 20 cm", "basis": "printed", "said": "200x200mm"},
    {"id": "f2", "label": "Price", "kind": "money", "minor": 2450, "currency": "GBP", "per": "m²", "basis": "printed", "said": "£24.50/m2"}
  ],
  "dates": [
    {"id": "d1", "role": "ends", "start": "2026-12-20", "exact": "day", "basis": "printed", "said": "17–20 December"}
  ],
  "places": [
    {"id": "p1", "role": "event", "name": "Arts Theatre", "address": "6 St Edward's Passage, Cambridge", "basis": "printed"}
  ],
  "links": [{"id": "l1", "url": "https://example.org/show", "from": "code"}],
  "status": {"value": "saved", "basis": "you"},
  "source": {"import": "uuid", "subject": 0, "captured": "2026-12-22T11:04:00Z"}
}
```

| Part | Rules |
| --- | --- |
| `type`, `summary` | One line of plain text, at most 60 and 280 characters |
| `look` | `place`, `event`, `product`, `document`, `plant`, `vehicle`, `home`, `food`, `media`, `note` or `other`. An unknown word is read as `other`. It chooses an icon and nothing else |
| `concepts` | At most 12, 40 characters each, compared without case or accents |
| `fields` | At most 24. `label` at most 40 characters. `kind` is `text` (`text`, 500), `number` (`number` as a decimal string of at most 15 digits and 9 decimals, `unit`, 40), `money` (`minor` as an integer, `currency` as three capitals, `per`, 40), `flag` (`flag`), `date` (as in `dates`, without a role), `link` (`url`), `place` (`text`) or `choice` (`text`). An unknown kind is shown by its `said` and can't be edited. A `text` field with `amount` (a decimal string) is a price whose currency nothing settles ("$12.50"): show the text as it is, and offer to choose the currency, which makes it `money` |
| `dates` | At most 8. `role`: `starts`, `ends`, `bookBy`, `cancelBy`, `expires`, `delivery`, `renews`, `serviceDue`, `issued`, `made`, `past`, `unknown`. `start` and `end` are `YYYY`, `YYYY-MM`, `YYYY-MM-DD` or `YYYY-MM-DDTHH:MM`; `exact` is `year`, `month`, `day` or `minute` and matches; both ends are equally exact, and the end isn't before the start. `zone` is an IANA name, or absent when unknown. A date with no printed year has `start` as `--MM-DD` and `exact` `dayNoYear`, unless the weekday printed with it settles the year ("Sat 17 April"): then it is dated in full; a time printed with it is in `time` (`HH:MM`), and one at the end of it in `endTime`, which needs `time`. Neither goes with a dated `start`, which holds its own time. `or` is `{"start", "end"}`: what the same words can also mean ("03/04/2027"), only while `basis` is `guessed`; offer the two as a choice, and drop it once the person has chosen. A date that is `guessed` with no `or` has a weekday that isn't that day's: ask the person to look. `ask` is `true` on every date of a subject the reader marked `ask` without `remind` (not clear enough to act on: a day that holds only if something else happens); additive since 22 December 2026, absent otherwise, and an app that doesn't know it ignores it. `repeats` is `{"every": 1, "unit": "day|week|month|year"}` with `every` from 1 to 999, only when printed or set by the person |
| `places` | At most 4. `role`: `taken` (where the camera was), `shows`, `event`. At least one of `name` (200), `address` (300), `lat` with `lon`, and `maps` (the provider's id, 200). Optional `accuracy` (metres), `at` |
| `links` | At most 5, `http` or `https`, at most 2,000 characters, with no spaces, quotes, `<`, `>`, `\` or a name before an `@`. `from`: `printed`, `code`, `shared`, `you` |
| `status` | `saved`, `todo`, `confirmed`, `done`, `cancelled`. Passed and expired are worked out, never sent |
| `basis` | `printed`, `seen`, `checked`, `guessed`, `you`. Nothing may replace a `you` value but the person |
| `said` | The source's own words, at most 200 characters |
| `id` | At most 24 ASCII letters, digits, `-` or `_`, unique within its part, kept through edits |

### 19.2 What a shared list never gets

`places` with role `taken`, `source`, and any part the person left out of the preview are removed before a row goes to a shared list. The server refuses a shared row that has the first two. The apps also remove what a preview doesn't show: every `said`, a place's `accuracy` and `at` (they describe the camera), and keys they don't know. `ItemFactsWire.forList` does this to every row of a shared list, whatever route it takes, and to what arrives from one; the device keeps its own quotes and unsent keys beside a row the list left as it was. The personal backup, which only its owner reads, keeps them. A value with a newer `v` can't be told apart and travels as it is. For a list the server already holds (the backup's rows), these cut rows are sent before the list row moves or anyone can join, and nothing moves until they land. Both phones run `ios/ClearlistTests/ItemFactsWireVectors.json`.

### 19.3 The two columns (migration `20270101100000_universal_items`, applied 25 December 2026)

| Column | Holds | Refused by the server (`23514`) |
| --- | --- | --- |
| `list_items.facts` | `facts` (19.1), or null | not an object, `v` missing or not a whole number from 1 to 999, over 16,384 bytes, values nested over 16 deep, a number of over 40 digits written out in full, a `source`, or a place with role `taken` |
| `grocery_lists.purpose` | what the list is for, if the person wrote it, or null | empty, or over 280 characters |

- Remove `source` and `taken` places from **every** row sent to the server, a backup included. They stay on the phone.
- The server counts the bytes with a space after each `:` and `,`. Keep the value the app writes under 14,000 bytes and it always fits.
- Don't send either column until the migration is live (`PGRST204`). Everyone who can read the list can read both.
- Released apps don't know the columns, never send them, and so keep them when they save a row.
- The server never looks inside `facts` beyond these checks and 19.6's. A reader keeps the keys it doesn't know.
- On a shared list anybody who can edit it can write any `facts` that pass these checks. An entry that doesn't follow 19.1 must be skipped, never fail the item or the list.

### 19.4 `inbox_state_v2`: what is new

At the top: **`universal`**, true when this person's captures get the general reading. False, or absent on an older server: send no `origin`, and expect no `understanding`, `item.save` or `item.set_details`.

While it is true, a photo's sidecar text is written in blocks: lines that stand together on the page follow each other, a table's rows stay on one line, and a blank line parts two blocks (iOS `TextBlocks`, Android `TextBlocks.kt`; both run `TextBlocksVectors.json`). The general reading sees the blank lines; every other reading gets the text without them, as before. False: the text is V1's, every line by its height. The phone keeps the last answer (`clearlist.inbox.universal`), off until it is heard and when the account leaves.

On each **import**:

| Field | Meaning |
| --- | --- |
| `origin` | null, or `{kind, id}` (19.8): the list or item the capture was started from, exactly as the device said it. **It is not checked.** Use it to put that list first, after checking on the phone that the person can still add to it. It never gives access |
| `understanding` | null when the item wasn't read this way (its own markup or plain rules settled it, it is sensitive, the reading is off) or its text has been deleted. Since 23 December 2026 a capture that plain rules sent straight to a reader has one beside the reader's proposal too, on the instant lane, when it could be made. A shared **link** has one as well from migration `20270112100000_inbox_link_described` (not in production yet), overnight too: its page's title, site, description, brand, category and price are read, never its address's query. A link never waits for it, so be ready for a link without one. The title of a `list.add_link` falls back to the title the phone shared with it when the page can't be read |

```json
{"helper": null,
 "subjects": [{"title": "Winter lights at the harbour", "facts": {"v": 1, "type": "outdoor light trail", "look": "event"},
   "missing": ["End time", "Parking"], "contradictions": ["Two different closing dates are printed"], "actions": ["save", "remind"],
   "belongs": ["days out", "winter", "family"]}]}
```

| Key | Rules |
| --- | --- |
| `helper` | null, or `booking`, `receipt`, `recipe`, `shopping_list`, `invoice`, `link`: which specialist reader fits. Read an unknown one as null. Still null when the server ran the booking reader because the capture prints the reference of a booking the person saved from an earlier capture: that is then a `trip.update_plans`, `trip.cancel_plans` or `trip.add_plans` like any other |
| `subjects` | At most 5. Empty means nothing was recognised: say "Not sure what this is" |
| `more` | Absent, or `true`: the page was too long to read in one go, and `subjects` holds the ones read whole. Say that there may be more on it. An app that doesn't know the key shows what was read, as before |
| `title` | null or at most 200 characters |
| `facts` | 19.1 without `source`, `status` or a `taken` place. `basis` is only `printed`, `seen` or `guessed` here |
| `missing` | At most 6 short labels (40 characters) of details that are plainly not there. Labels only, for Add Detail to offer |
| `contradictions` | At most 4 lines of 160 characters: where the content disagrees with itself |
| `belongs` | Absent, or 1 to 6 short names (40 characters), the likeliest first, of what a person would keep this under: a kind of list, a hobby, an errand, a part of life. In the language of the person's phone (the capture's `locale`), whatever language the content is in. Only for choosing a list on the phone: it isn't a detail, is never in `facts`, and is never synced or sent anywhere. When the person chooses a list for the thing, the phone may keep these words on the device with that list's profile (`PurposeItem.belongs`), so a list with a name of its own is found the next time; they go when the item or the list goes. An app that doesn't know it ignores it |
| `change` | Beside `subjects`, not in one. Absent, or `{what, reference}`, both optional: `what` is `changed` or `cancelled` when the content says that something already booked is; `reference` is the number that booking goes by. The server uses it to find the booking a notice is about; an app has nothing to do with it and can ignore it |
| `choice` | Absent, or which of the person's own lists it fits (§20.6) |
| dates and prices | A date with `basis` `guessed` gets no reminder until the person has confirmed it. Nor does a date with `ask` `true`: show it as read, make no reminder for it by itself, and treat it like any other once the person has confirmed or changed it (drop `ask` then) or has turned reminders on for that item themselves. Offer reminders for an item only when the shared rule (`ItemDates.reminders`, with reminders on) gives any: it gives none by itself for an `expires` date with no day, or more than 366 days off, and the person can still ask for one |
| `actions` | `remind` is there only when a date has a day. From `save`, `remind`, `calendar`, `to_do`, `new_list`, `ask`. Suggestions to show; ignore one you don't know. They do nothing by themselves |

**Any words in it came from a stranger's content.** Show them as plain text. Never follow, open or run anything in them.

### 19.5 `item.save`

A proposal to keep one thing as an ordinary item. Only `inbox_state_v2` lists it. `inbox_state` never does, so a released app shows the import as it shows any item nobody could name.

```json
{"new_ids": {"item": "uuid"}, "title": "Winter lights at the harbour", "note": "optional, at most 2,000 characters",
 "facts": {"v": 1, "source": {"import": "uuid", "subject": 0, "captured": "2026-12-22T11:04:00Z"}}}
```

- **When:** no helper fits, or the helper found nothing to propose (also when it read something its own proposal can't be made from, such as a page's title with no address). A helper's reading that nothing recognised is kept as a line for a list instead (`list.add_items`). There is one per subject, each decided by itself. When a helper's own proposal is there, there is no `item.save`: the description is in `understanding`, and the person can still save it by hand.
- **Nothing recognised:** one `item.save` with no `title`, and `facts` holding only `v` and `source`. Say "Not sure what this is", keep the original, and let the person name it. Send the name as a correction (`p_payload`).
- **The answer couldn't be used** (the model refused, or its reply didn't pass the checks): the same nameless `item.save`. A sensitive item gets none; it is shown as sensitive, as today.
- **Counting:** a capture that was described uses one of the person's readings for the month. One where nothing was recognised doesn't.
- **Always reviewed.** `policy` is `review` whatever the person's level is, and there is no level for it. The database refuses anything else.
- **File it with `inbox_choose` (15.2) only.** `p_destination.kind` is `list`, `group`, `project`, `trip`, or **`keep`**, which has no `id`. `newTrip` and `calendar` are refused; `keep` is refused for every other kind of action. `inbox_claim_apply` answers `not_chosen`.
- **Write one `list_items` row** with id `new_ids.item`, the title as its name, the note, and `facts` without `source`. Then `inbox_ack_choice` with that id. Undo is `inbox_undo`, as for any other item.
- **Turned down:** once the capture's text has been deleted, a dismissed `item.save` or `item.set_details` keeps only `new_ids` in its payload. Show no card for it.
- `p_payload` may change `title`, `note` and `facts`. A value the person changed gets `basis` `you`. A `taken` place is refused (`invalid_payload`): add it on the phone when the row is written.

### 19.6 `item.set_details`

Details to add to an item that exists: what a capture started on that item found (`origin.kind` is `item`). Only `inbox_state_v2` lists it. Always reviewed, like `item.save`. Nothing on the item changes until the person accepts, and then only the parts they accepted.

```json
{"new_ids": {}, "target": {"item": "uuid", "checked": true},
 "parts": [
   {"part": "fields", "new": {"id": "0f3a91c2-0f1", "label": "Size", "kind": "text", "text": "20 × 20 cm", "basis": "printed", "said": "20 × 20 cm"}, "old": null},
   {"part": "fields", "new": {"id": "f2", "label": "Price", "kind": "money", "minor": 2650, "currency": "GBP", "basis": "printed", "said": "£26.50"},
    "old": {"id": "f2", "label": "Price", "kind": "money", "minor": 2450, "currency": "GBP", "basis": "you"}},
   {"part": "summary", "new": "Matt sage tile", "old": null}]}
```

| Key | Rules |
| --- | --- |
| `target.item` | The item. Never another one: a correction can't change it |
| `target.checked` | true: the server saw the item, the person can change it, and `old` is what it held when this was made. **false: the device checks it.** The server doesn't have it, or it is on the person's own list, shared with nobody: the server's row is then only a backup the phone may be ahead of. `old` is absent and the device works it out |
| `parts` | At most 45, each accepted or left by itself. `part` is `fields`, `dates`, `places`, `links` (one entry each, with its `id`), or `type`, `look`, `summary`, `concepts` (the whole value) |
| `parts[].old` | What it would replace, or null for nothing. An entry that replaces another keeps its `id` |
| `parts` empty | Nothing new was found, or nothing was recognised. Say so. The person can dismiss it, or add details by hand and send those as the parts |

**About something saved before** (migration `20270106100000_inbox_worker_saved`, applied 25 December 2026; no change to the shape). A capture that was not started from an item can carry `item.set_details` rows too, after its `item.save` rows: one for each earlier capture of the same person that it seems to be about (the same printed reference; or the same name with a kind, place, detail or day in common, never one at another place), at most three for a subject. `target.item` is the `new_ids.item` of that earlier capture's `item.save`, `target.checked` is false, no part has `old`, and `match.possible_amendment` is true. The person chooses: save it as its own item, add the details to the earlier one (which shows the old value beside the new, as below), or both; two such rows are the question "which one". A capture whose proposal is `trip.add_plans` can carry such rows after it as well, only for an earlier capture with the same printed reference: that booking's first message was saved as an item. **The earlier capture may still be waiting in the inbox**: its item then isn't on the device yet, and the row can only be accepted once it is. Nothing is ever changed, cancelled or dismissed by the server for this.

**What the device does.** Match each new entry with the item's own: a field by its label (without case or accents) and kind, a date or place by its role, a link by its address. Leave out what is already there with the same value. Offer `type`, `look`, `summary` and `concepts` only when the item has none. **A value that is there already shows both, and one with `basis` `you` stays unless the person picks the new one.** For `checked: true` the server has done the matching; do it again if the item has changed since.

**Accepting.** `inbox_choose` with `p_destination` `{"calendar": false, "kind": "item", "id": <target.item>}` and, **always, `p_payload`**: the same shape with only the accepted parts, every one with `old` (null for nothing).

| Refusal | When |
| --- | --- |
| `invalid_payload` | no `p_payload`, no parts, a part with no `old`, another item, a `taken` place |
| `destination_unavailable` | the item is gone, no longer shared, or view only (`reason` as in 15.6) |
| `stale_details` (`P0001`) | the item now holds something other than `old`; `details` is `{"parts": [index]}`. Nothing changed: read the item, show both values again, and send the new `old`. Checked for items on a shared list; for the others (`checked: false`) the device checks. Also when the item's `facts` have a newer `v` |

Then write the accepted parts into the item's `facts`, all in one save, and call `inbox_ack_choice` with no ids. **Look at the item again just before writing, above all after `inbox_resume`**, which can come days later on another device and checks access, not values: a part whose place now holds neither its `old` nor its `new` was changed by somebody meanwhile. Don't write that part, and show both values.

**Undo** (`inbox_undo`) works from `apply.payload.parts`, on any device. For each part whose `new` is still what the item holds, put `old` back, or take the entry out when `old` is null. Leave a part that was changed since. If that leaves the item with no details, set `facts` to null. `undo.records` is true.

### 19.7 "Kept for later" (`keep`)

One private list for each person, made by the device the first time it is needed. The server never makes it and has no special rule for it.

- Its id is worked out, so two devices make the same one: `NamedID.uuid("clearlist:keep:v1:" + <user id in lower case>)` (`UtilitiesNamedID.swift`, `NamedId.kt`). Example: user `00000000-0000-4000-8000-000000000001` gives `2f29eaaf-c9d1-5e6b-9429-ee0ea91b9e3d`.
- It is an ordinary list with no layout. It is never offered for sharing. If the person renames it, keep the name. If they delete it, the next `keep` makes it again.
- The answer's `destination` is `{"calendar": false, "kind": "keep", "id": null, "shared": false, "checked": false, …}`.

### 19.8 Where a capture was started (`origin`)

The ingest envelope takes one more optional key, `origin`: `{"kind": "list"|"group"|"project"|"trip"|"item", "id": uuid}`. Any other key in it is refused (`invalid_envelope`).

- `item` is for "Add from Photo or File" on an item, and asks for details for that item (19.6). If the person can't change that item, or it is gone, the capture is proposed as an `item.save` instead.
- Something the general reading isn't needed for (a booking page with its own markup, a bare link) is still proposed as it is today, from an item too.
- Send it only while `universal` is true. A server without the migration refuses the whole envelope.
- Never send a name, a role or a location. The envelope has no field for a location, and refuses one.
- It isn't part of what makes two captures the same: the same photo sent again from another list or item is a duplicate, and keeps the first `origin`.
- It is never sent to the AI service, and neither is anything the item already holds.

### An import that waits because AI is stopped (20270105100000)

- A `queued` import whose `last_error` is `ai_paused` waits because reading is stopped for everyone (the breaker, the provider's account, the `ai` flag or a product-wide cap). It is kept and read when reading starts again; the person has nothing to do. Both phones show "Waiting: Reading Is Paused" for it (OWNER REVIEW) and "Queued" otherwise.
- The code means nothing on any other status, and a client that doesn't know it shows "Queued" as before.
- After the provider turned the account away, one capture every 20 minutes is let through as a probe; its answer starts reading again with no step by anyone (20270104100000). No client sees or sends anything for it.

### 19.9 What V2 apps save without asking

Decided on the phone; nothing on the wire says it. `receipt.create` and `recipe.create` are applied as soon as the app sees them, and
`item.save`, `list.add_link`, `list.add_items` and `trip.add_plans` when the person said yes to filing things like them. Both only while
nothing holds the action back: its state is `proposed`, `question` is null, `field_flags` is empty, `possible_amendment` and
`suggestion_only` aren't true, `policy_reasons` has none of `possible_duplicate`, `possible_amendment`, `validation_failed`, `conflict`,
`user_edited`, `rule_conflict`, `rule_dismiss`, `sensitive`, `external_action`, `shared_target` and `domain_paused`, and its type isn't set
to `ask` or `suggest`. iOS `UtilitiesInboxSelfFiling.swift`, Android `InboxSelfFiling.kt`. What is learned from the person's own filing is
kept on the phone; both apps run `supabase/tests/filing-pattern-vectors.json`.

## 20. Lists the AI may see (V2, off)

The design is `docs/clearlist-v2/AI_LISTS.md` (A13). Edge function `assistant`, migration `20270108100000_ai_lists`; NOT deployed, applied 25 December 2026. One switch and a lock on each list. It adds to §17.9 (the ops `lists_status`, `lists_consent`, `lists`) and to §19.4 (a subject's `choice`). Every answer has `v: 1`; every refusal is `{ error, code }` as in §17.6, and `error` is not for display. Unknown keys in a request are refused. Ids are UUIDs, answered in lower case.

### 20.1 Ops

| `op` | Other keys | Answer (200) |
|---|---|---|
| `lists_status` | none | `available`, `consent`, `consent_version`, and new: `agreed`, `menu`, `private` |
| `lists_consent` | `version`: `2`, or `null` to withdraw | as `lists_status` |
| `lists_private` | `set`: 0 to 200 of `{ id, state }`, each id once | `private`: the whole set after the change |
| `lists_menu` | `lists`: 0 to 60 of `{ id, name, kind, words, shared }`, each id once | `kept`, `left_out` |
| `lists` | as §17.9 | as §17.9, with one more `skipped`: `private` |

### 20.2 `lists_status` and `lists_consent`

```json
{ "v": 1, "available": true, "consent": true, "consent_version": 2, "agreed": 2, "menu": true,
  "private": [{ "id": "<uuid>", "state": "private" }, { "id": "<uuid>", "state": "open" }] }
```

| Key | Meaning |
|---|---|
| `available` | the server offers the switch. False, a 404, an error or no network: hide the switch and the locks |
| `consent_version` | the version of the notice to show and to agree to. `2` is the one for this section. Anything else: hide the switch |
| `consent` | an agreement is live, of any version that still counts |
| `agreed` | the version of that agreement, or null. **The new switch is on only when `agreed` is 2 or more.** `1` is somebody who turned on the older setting: `lists` works for them as in §17.9, no menu is kept or sent, and the new switch shows as off until they turn it on and see the notice |
| `menu` | the server reads captures with the menu for this person when they have agreed. False: don't call `lists_menu`; everything else here works |
| `private` | every list whose lock the person has set, on any device, in no order. A list that isn't in it is `auto` (20.3). A phone keeps these with the switch off too, and Ask holds back the `private` ones |

An older server answers without `agreed`, `menu` and `private` and with `consent_version` 1: treat it as `available: false` for this section.

- `lists_consent` with a version that isn't `consent_version` is `invalid_request`. With `available` false it is `ask_unavailable`. Withdrawing (`null`) always works.
- **Withdrawing deletes the menu on the server at once and keeps the locks.** The next reading, one already waiting included, is made without it. Agreeing again starts with no menu: send it.

### 20.3 `lists_private`

```json
{ "op": "lists_private", "set": [{ "id": "<uuid>", "state": "private" }, { "id": "<uuid>", "state": "auto" }] }
```

| `state` | Meaning |
|---|---|
| `private` | locked by the person: never in a menu, never read by `lists` |
| `open` | unlocked by the person: may be used although it is shared or looks sensitive |
| `auto` | the person has said nothing (forgets the state). Never in an answer. **Locked when the list is shared or looks sensitive, otherwise not**: the phone shows that, and the server applies it by itself |

- **Works without an agreement, and while the feature is off**: a lock is never refused for either. Only the ids named change; `set: []` reads the set.
- **Show a lock as on only once the server has answered.** The change and the removal of the list from the menu are one step.
- `private` and `auto` take the list out of the kept menu. After `open` or `auto`, send `lists_menu` again.
- **A shared list that somebody else renames goes from `open` to `auto` by itself** (`20270110100000_ai_list_renamed`), and leaves the menu: it was opened under another name. The person who renames it keeps their own `open`. The next `lists_status` no longer has it: show it as locked, and never send `open` again without the person's tap.
- An id need not be a list the server knows. It is kept for this account only. At most 2,000 are kept; over it, nothing is changed and the answer is `too_large`.
- A list kept only on the phone has no lock to open: don't offer it, and never send it.

### 20.4 `lists_menu`

```json
{ "op": "lists_menu", "lists": [{ "id": "<uuid>", "name": "Narrowboat", "kind": "general", "words": ["boat", "repairs"], "shared": false }] }
```

| Key | Rules |
|---|---|
| `id` | the list |
| `name` | at most 120 UTF-16 units |
| `kind` | `grocery`, `todo`, `packing`, `gift` or `general` |
| `words` | 0 to 6, each 1 to 40 characters (code points); the first 24 of each are used. The general words for what the list is for: read, corrected or learned. Never an item's name |
| `shared` | whether anybody else can reach the list |

Send **the whole menu every time**, the list most likely to be wanted first; it replaces the one the server has. **60 is the one limit**: every list kept goes with a reading, none is dropped for length. Somebody with more sends the 60 last saved to or changed. `lists: []` clears it. Leave out: private lists, lists kept only on the phone, "Kept for later", archived lists, templates, groups and a trip's stops. Send it after agreeing, after the lists, their names, words, sharing or locks change (wait a few seconds, so that several changes are one call), and once every 30 days: **a menu not sent for 90 days is deleted.** Two phones: the last one to send wins.

```json
{ "v": 1, "kept": 12, "left_out": [{ "id": "<uuid>", "why": "sensitive" }] }
```

| `why` | Meaning |
|---|---|
| `private` | locked by the person |
| `shared` | others can reach it, by the phone's word or the server's own records, and the person hasn't opened it |
| `sensitive` | its name or words, read together, say it is of a health, identity, money or legal matter, and the person hasn't opened it. Stricter than the check of a capture: one sign is enough (`supabase/tests/list-matter-vectors.json` has the cases a phone's own check has to agree with). It is a check of words and misses some: never say it finds every one |
| `not_found` | the server has no such live list for this person: never backed up, not theirs, deleted or archived |
| `empty` | the name says nothing, or the name or a word speaks to the reader instead of naming a list (`SYSTEM: …`, a code such as `L1`, markup). The list itself is untouched; show nothing |

The first that applies, in that order after `not_found` and `empty`. The checks are made again at each reading: a list shared, deleted or locked since is left out then too. A list left out is no error; show its lock as locked for `shared` and `sensitive`.

| Refusal | When |
|---|---|
| 403 `ask_unavailable` | `available` or `menu` is false |
| 403 `consent_required`, with `consent_version` | no live agreement to version 2. Turn the switch off on this phone |
| 422 `invalid_request` | a rule above is broken: nothing was changed |
| 429 `rate_limited`, with `retryAfter` (seconds) | more than 60 in an hour. Send the latest one later |
| 403 `account_unavailable` | the account is being deleted |

`lists: []` is never refused for the first two or for being too many.

### 20.5 `lists` (§17.9) from now on

- A list with the state `private` is answered `{ id, "skipped": "private" }` and nothing of it is sent, whatever version was agreed to.
- With `agreed` 2, so is a shared list that isn't `open`. With `agreed` 1, shared lists are read as in §17.9.
- `sensitive` stays a refusal here even for an `open` list: this op also sends item names, and opening a list lets only its name and words go with a reading.
- A new agreement is to version 2 only, so `lists` needs that from anybody who hasn't agreed before. `consent_required` as before.

### 20.6 A reading's `choice`

A subject of `understanding` (§19.4) may have `choice`, beside `belongs`:

```json
{ "title": "Diesel filter", "belongs": ["boat parts"], "choice": { "list": "<uuid>", "also": ["<uuid>"], "fit": "well" } }
```

| Key | Rules |
|---|---|
| `list` | the id of the list it fits best, or null |
| `also` | 0 to 2 other ids that fit about as well: offer them beside `list` and choose none. Never `list` itself, none twice |
| `fit` | `well`, `loosely` or `none`. `none` always has `list` null and `also` empty, and is a normal answer |

- **Absent** when the reading was made without a menu (the switch or the flag is off, no menu, too long for the reading's budget, started from an item, read by plain rules) and on every reading made before this. Use the words as before.
- Only ids from the menu the person's own phone sent are ever in it. Before using one, check on the phone that the list is still there, can be added to and isn't private, and that the switch is on. Otherwise drop that id; when `list` is dropped, ignore the choice.
- **Order what is offered by it, and no more.** It never files and never preselects by itself. A catch-all name ("everything goes here") is an ordinary name that the model may choose, and a list may be named to attract it.
- **A suggestion, never a decision.** It comes after where the capture was started, a rule and a habit, and it never files anything. It isn't a detail: never in `facts`, never synced.

### 20.7 What an older app sees

- An app that doesn't know this section gets the three new keys of `lists_status` and a subject's `choice`, and ignores them. Its `lists_consent` with version 1 is `invalid_request` once the migration is applied; an agreement to version 1 made before that keeps working for `lists`. Its withdrawal (`null`) withdraws version 2 as well.
- An older server refuses `lists_private` and `lists_menu` with `invalid_request`. Don't call either until `lists_status` has `menu` in its answer.

### 20.8 Where it is kept

- Server: the locks and the menu (id, name, kind, words, shared), readable by the server only. Both are in §12's export (`ai_list_locks`, `ai_list_menu`) and go with the account. The menu also goes when the agreement is withdrawn, after 90 days, and with "Delete Smart Inbox Data" (`inbox_delete_my_data`), which keeps the locks; send the menu again after it if the switch is still on.
- To the AI provider, inside the one general reading: codes with each list's name, kind and words. Never an id. Say that they may be shared; never promise that names or details are removed first.
- `lists_private` and `lists_menu` make no AI call and use none of the person's readings.

## 21. A recipe from its pictures (V2)

Edge function `assistant`, migration `20270111100000_recipe_pictures`; live and on in production since 25 December 2026. The recipe page sends 1 to 6 pictures of one recipe; Haiku reads the pictures themselves and answers with the recipe, which fills the editor. Nothing is saved by the server, and nothing by the app until Save. It has its own switch (`purpose:recipes`), limits, consent and use record (feature `recipes`). V1 never calls these ops.

| `op` | Other keys | Answer (200, all with `v: 1`) |
|---|---|---|
| `recipe_status` | none | `available`, `consent`, `consent_version`, as `status` (§17.1) |
| `recipe_consent` | `version`: `1`, or `null` to withdraw | as `recipe_status` |
| `recipe` | `unit`, `pictures` | `recipe` |

```json
{ "op": "recipe", "unit": "<uuid>", "pictures": ["<base64 JPEG>", "<base64 JPEG>"] }
```
```json
{ "v": 1, "recipe": { "title": "Leek and potato pie", "title_printed": true, "servings": 2, "prep_minutes": 15, "cook_minutes": 40,
  "ingredients": ["2 leeks, sliced", "400 g potatoes"], "steps": ["Get started. Heat the oven to 200°C.", "Fry the leeks for 8 minutes."], "unclear": false } }
```

- `pictures`: the pages or sides in order, each padded base64 of a JPEG (`/9j/`), at most 1,500,000 characters each and 6,500,000 together. Longest side 2,000 px. The app gives each picture at most the smaller of 1,000,000 bytes and 4,800,000 bytes divided by how many there are.
- `unit` is this request. It is answered, and counted, at most once. The answer isn't stored: if only the reply was lost, ask again with a new one.
- `title_printed` false: no picture shows the dish's name, and `title` (which may be empty) is a suggestion; the editor says so. `servings`, `prep_minutes` and `cook_minutes` are whole numbers or null. At most 200 ingredients of 500 characters and 100 steps of 4,000. `unclear`: something couldn't be read and was left out.
- Refusals are §17.6's: `ask_unavailable`, `consent_required`, `limit_reached`, `rate_limited`, `paused`, `cannot_send`, `no_answer` (no recipe in the pictures too), `try_again`, `already_answered`, `in_progress`, `invalid_request`, `too_large`, `body_too_large`. The server makes one call and never repeats it. A refusal isn't counted.

**In the app:**

- Ask for `recipe_status` when the page opens. Not available, signed out, an older server or no network: the pages are read on the device, as before, all of them joined in order.
- The AI scan notice (`AIScanNotice`, "Read with AI") is shown before the first reading, with the words for recipes, unless this account has already continued past its current version; then `recipe_consent` with `consent_version` is sent when `consent` is false. "Use On-Device" reads on the device. "Forget AI Scan Choice" in Settings also sends `recipe_consent`, `version: null`.
- Every picture is planned and painted first (`docs/gdpr/IMAGE_REDACTION.md`; `mode: "redact-plan"`), as a receipt's is. The plan's digest isn't sent here. A page with no text at all is left out; when no page has any, nothing is sent and the app says so. When a page can't be painted, none is sent and the device reads them.
- Any refusal or failure falls back to the device's own reading, with one line that says so. The pages stay, so the person can try again.

## 22. A new list from the Smart Inbox (V2; no server change)

"Save To" offers a new list. The app makes the list on the device first, then sends the ordinary choice, `kind: "list"` with its id: the server takes a list it hasn't seen yet (`checked: false`, §15). A second try uses the same list, never another. For `item.save` with no suggested place other than recently used ones, and no list of that name, the first of the reading's `belongs` names the list that is suggested; one tap makes it and saves there.
