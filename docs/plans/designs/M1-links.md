# M1 design: links on items

Design for milestone M1 of `docs/plans/2026-11-holidays-itineraries-bills.md`. Builders implement this
without more design decisions. Order: backend and iOS in parallel, then Android, then docs. Citations
are `file:line` on `feature/holiday-planning` at `f190d964`, which is after M0. Anchors are named as
well, in case lines move.

**Scope:** the Link section in Item Details (add, paste, edit, open, copy, remove), with a preview card
(picture, title, price); a URL pasted or typed into a list's add bar; the link chip on item rows; opening
links in SFSafariViewController or Custom Tabs; the `link` column and its sync; the `link-preview` Edge
function.
**Not in scope** (follow-ups): links from the Share extension, Bulk Add, Home's Compact quick add,
Shopping mode rows, exports and share-out text, M9.11 "Check price now" (designed in
`docs/plans/designs/M9e-link-price-check.md`). The owner dropped M9.11 and the preview's price on 13 November
and reinstated both on 14 November, so the preview card shows the page's price again (§4.4, "Preview card").

---

## 0. A bug this milestone has to fix first: bulk upserts with mixed columns

PostgREST refuses a JSON-array body whose objects have different keys unless `?columns=` is given:
`400 PGRST102 "All object keys must match"`. The check is in PostgREST
`src/library/PostgREST/ApiRequest/Payload.hs:53-56`, and `test/spec/Feature/Query/InsertSpec.hs` pins it.

Our full rows already carry optional keys only once they're set:
- items: `assignee_*` and `due_at`, in `ServicesSharedListItemMerge.swift:192-200` and Android `SyncedItemFields.kt:77-98`;
- lists: `event_*`, in `ServicesSupabaseManager.swift:405-406`.

Two calls send several rows in one request:
- the first share of a list, `ServicesSharedListSyncEngine.swift:407` (Android `SharedListSyncEngine.kt:674`);
- personal backup, `ServicesSupabaseService.swift:74` (Android `PersonalBackup`).

So a list where only some items have a due date, an assignee or (now) a link fails both, once those
migrations are live. Android's comment "Every row has the same keys" (`SupabaseRows.kt:50-51`) is already
false.

**Fix, in M1 and on both platforms:** `upsertListItemRows` and `upsertListRows` split their rows into
groups with identical key sets, kept in order of first appearance, and send one POST per group (same
`Prefer`).
- iOS: `ServicesSupabaseManager.swift:1215-1223`, plus the list version next to it. Add
  `static func columnGroups(_ rows: [[String: Any]]) -> [[[String: Any]]]`.
- Android: `SupabaseRest.kt:87-95`, with `SupabaseRows.columnGroups(rows: List<JsonObject>): List<List<JsonObject>>`
  in `core/sync` so it's testable on the JVM.
- Upserts are idempotent (merge-duplicates), so a partial failure is retried as before.
- Record this as invariant 15 in API_CONTRACT §10.

---

## 1. Data model

### 1.1 iOS (SwiftData, synced through CloudKit)

`ios/Clearlist/ModelsListItem.swift`: add after `dueDate` (:35):
```swift
/// The item's web page: an https link (`LinkURL`), nil for none. Synced on shared lists (`list_items.link`).
var link: String? = nil
```
- Optional with a default, so older builds keep decoding (§1 of the plan). Don't add it to `init`; set it
  after construction.
- No new enum cases and no new `@Model`.
- `ClearlistApp.swift:96-122` doesn't change.

**Preview cache: local files, not SwiftData.** A new `@Model` in the CloudKit store would sync to every
device and grow CloudKit's schema for throwaway data. A second, local-only `ModelConfiguration` would
complicate `openContainer` (`ClearlistApp.swift:129-153`).
- Location: `Library/Caches/link-previews/<sha256-hex of the link string>.json`. Use CryptoKit
  `SHA256`, lowercase hex.
- The OS may purge it. It's never backed up and never synced.
- Format, identical on Android:
  `{"v":1,"link":"https://…","fetchedAt":<epoch s>,"preview":{"title":…,"imageURL"?,"price"?:{"amountMinor","currency"},"icon"?:{"mimeType","base64"}}}`.
- At most 300 files. After each write, delete the oldest by `fetchedAt` beyond 300.
- An entry is fresh for 7 days. A stale one is still shown, and Item Details refreshes it in the background.
- Not cleared on sign-out. It's device data derived from public pages, and the links are already in the
  lists.

**Copies keep the link:** in `ListTemplates.copy(of:keepChecked:)` (`ModelsList.swift:545-567`) add
`copy.link = item.link`. This covers templates, archives (:440) and account-copy (`ServicesAccountLifecycle.swift:132`).

### 1.2 Server

Migration `supabase/migrations/20261107120000_item_links.sql`. It follows `20261106120000`. If another
milestone has taken that version, use the next free `2026110712xxxx`.

```sql
-- Links on items (holiday plan M1, 7 November 2026). A shared item can carry one
-- https link. Its page's title, picture and price come from the link-preview Edge
-- function and are cached on each device only.
--
-- Non-destructive: one nullable column with a CHECK, and one service-only RPC.
-- Apps send the column only once an item has a link; older apps ignore it.
ALTER TABLE public.list_items
  ADD COLUMN link text CONSTRAINT list_items_link_check CHECK (
    char_length(link) <= 2048
    AND left(link, 8) = 'https://'
    AND link !~ '[[:space:][:cntrl:]]'
    AND strpos(link, E'\\') = 0);

-- link-preview's limit per account: 60 previews per rolling hour and 300 per rolling
-- 24 hours, counted in clearlist_api_usage (endpoint 'link-preview'; no URL is stored).
-- Every attempt counts, because each one makes the server fetch a page. Same per-user
-- lock pattern as clearlist_reserve_receipt_scan (20261016120000).
CREATE FUNCTION public.clearlist_reserve_link_preview(p_user uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_hour integer;
  v_day integer;
  v_until timestamptz;
BEGIN
  IF p_user IS NULL THEN
    RAISE EXCEPTION 'Invalid link preview reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('link-preview:' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'), count(*)
    INTO v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = 'link-preview' AND a.called_at > now() - interval '24 hours';
  IF v_hour >= 60 OR v_day >= 300 THEN
    -- When the full window's oldest attempt ages out (greatest ignores NULLs).
    SELECT greatest(
        CASE WHEN v_hour >= 60 THEN min(a.called_at) FILTER (WHERE a.called_at > now() - interval '1 hour') + interval '1 hour' END,
        CASE WHEN v_day >= 300 THEN min(a.called_at) + interval '24 hours' END)
      INTO v_until
    FROM public.clearlist_api_usage a
    WHERE a.user_id = p_user AND a.endpoint = 'link-preview' AND a.called_at > now() - interval '24 hours';
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (p_user, 'link-preview', true);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_link_preview(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_link_preview(uuid) TO service_role;
```

How this fits the existing schema:
- **Rate limit:** this reuses the existing table and its index `idx_clearlist_api_usage_user_called`
  (`20260927100100:13-14`), and needs no new table. The table is in `001_clearlist_schema.sql:720-733`,
  RLS owner-read and service-insert.
- **Scan allowance:** `clearlist_scan_usage` counts only `endpoint = 'parse-receipt'`
  (`20261106120000:33`), so the allowance is unaffected.
- **Account deletion:** rows go with the account (FK `ON DELETE CASCADE`).
- **RLS:** list_items RLS is unchanged, so viewers can't set `link`, and owners and editors can.
- **Realtime:** realtime sends whole rows, so the column arrives with no publication change.
- **Gateway:** add `[functions.link-preview]` with `verify_jwt = true` to `supabase/config.toml`, as at
  :32-37.

### 1.3 Android (Room)

- `core/model` `ListItem.kt:34`: add `val link: String? = null` after `dueDate`.
- `core/database` `entity/ListEntities.kt:127`: add `val link: String? = null` to `ListItemEntity`, and map
  it both ways in `toDomain` (:239) and `toEntity` (:265).
- `ClearlistDatabase.kt:118`: set `VERSION = 2`.
- `ClearlistMigrations.kt:12-14`: add `MIGRATION_1_2`, which runs
  `ALTER TABLE \`list_items\` ADD COLUMN \`link\` TEXT`. Match Room 3's `Migration.migrate(connection)`
  signature, then set `all = listOf(MIGRATION_1_2)`.
- Commit the exported `schemas/com.mwbm.clearlist.core.database.ClearlistDatabase/2.json`.
- The preview cache is **not** in Room. It's the same JSON files in `context.cacheDir/link-previews/`
  (§5).
- `core/features-logic` `Shopping.kt:289-313` `copyOf`: add `link = item.link`.

### 1.4 Shared-list wire and sync

`link` is an ordinary replicated column, written by the same row paths as `notes`:
- inserts send it in the full body, **only once set**;
- edits PATCH it alone, with **explicit `null` when it's cleared**;
- merges are field-level (local edit wins against the base, like `notes`);
- it's not grouped with any other column;
- no server-owned column is ever sent.

The iOS changes, in `ServicesSharedListItemMerge.swift`:

- **`ServerBounds` (:16-68):**
  - Add `static let linkLength = 2048`.
  - Add `static func link(_ value: String?) -> String?`. It returns the value unchanged when all of these
    hold, and nil otherwise:
    - it starts with `"https://"`;
    - it has at most 2048 Unicode scalars;
    - it has no scalar from set **S** (§2);
    - it has no `\`.
  - A link is **dropped, never cut**: a cut URL is a different, broken page.
- **`fitServerBounds()` (:72-84):** add
  `let link = ServerBounds.link(self.link); if link != self.link { self.link = link }`.
- **`SyncedItemFields`:**
  - Add `var link: String?`. Synthesized Codable decodes old journal JSON (`ServicesOfflineItemJournal.swift:8-14`)
    as nil.
  - `init(_ item:)` (:119): `link = ServerBounds.link(item.link)`.
  - `init(_ remote:fallback:)` (:140): `link = ServerBounds.link(remote.link)`.
  - `merging` (:168-170): add `keep(\.link)`.
  - `fullBodyFields` (:192-200): `if let link { fields["link"] = link }`.
  - `changes(since:)` (:212-239): `add("link", \.link) { $0.map { $0 as Any } ?? NSNull() }`.
  - `apply(to:)` (:241-260): `if item.link != link { item.link = link }`.

Elsewhere on iOS:
- **`RemoteListItem`** (`ServicesSupabaseManager.swift:310-354`): add `var link: String? = nil` and
  `link` to the `case id, name, …` line. A server before `20261107120000` sends no such key.
- **Echo hash** (`ServicesSharedListSyncEngine.swift:1667-1683` `contentHash`): add
  `hasher.combine(item.link)`.
- No other engine change is needed. Journals, pulls, realtime and backup all go through
  `SyncedItemFields` and `SupabaseRows.item` (:415-423).

The Android ports are line for line:
- `core/sync` `SyncedItemFields.kt`:
  - add `val link: String? = null`;
  - `merging` (:50-61): `link = if (local.link != base.link) local.link else link`;
  - `fullBodyFields` (:77-98): `if (link != null) put("link", JsonPrimitive(link))`;
  - `changes` (:101-126): `if (link != base.link) put("link", text(link))`;
  - `applyTo` (:129-154): `link = link`;
  - both `from(...)` (:158, :182): wrap in `ServerBounds.link`.
- `RemoteListItem.kt:34`: add `val link: String? = null`.
- `ServerBoundsFitting.kt:8-15`: add `link = ServerBounds.link(link)`.
- `core/common` `ServerBounds.kt`: add `LINK_LENGTH = 2048` and `fun link(value: String?): String?`. Count
  code points, and check the same set S (§2) by code point, with no regex.

Known gap, already documented for `due_at` (API_CONTRACT §8): a link cleared on a **personal** list isn't
sent by the backup's full-row upsert, so the server's backup copy keeps the old link. Shared lists clear
it with PATCH. That's acceptable and stays documented.

**Older servers:** an app that sends `link` to a server without the column gets
`PGRST204 "Could not find the 'link' column"`, but only for items that have a link. ROLLOUT must push
the migration before either app ships.

**CloudKit (owner step):** deploy the CloudKit schema to Production (new `CD_link` on `CD_ListItem`)
before the iOS build ships, as for `dueDate`.

---

## 2. Link rules (one spec: iOS `LinkURL`, Android `LinkUrl`, server `normalizeLink`)

Everything is string-based, with no URLComponents, `java.net.URI` or WHATWG parsing in the decision, so
all three platforms give one answer.

**Set S**, rejected anywhere in a link and trimmed from the ends of input:
- Unicode White_Space: U+0009–000D, 0020, 0085, 00A0, 1680, 2000–200A, 2028, 2029, 202F, 205F, 3000;
- C0 and C1 controls: U+0000–001F, 007F–009F;
- zero-width characters: U+200B, 200C, 200D, 2060, FEFF.

`normalized(raw, allowSchemeless) -> String?`:
1. Trim S from both ends. If anything left is in S, or the text contains `\`, the answer is nil.
2. If it doesn't match `^[A-Za-z][A-Za-z0-9+.-]*:`:
   - with `allowSchemeless` (the Item Details field only), prefix `https://`;
   - otherwise, nil.
3. Match `^([A-Za-z][A-Za-z0-9+.-]*)://([^/?#]*)(.*)$`, or answer nil. The scheme, lowercased, must be
   `https`.
4. The authority must not contain `@` or start with `[`.
5. Split off the port at the last `:`. It must be empty, or digits whose value is 443 (other ports give
   nil). The port is dropped.
6. Lowercase the host and remove one trailing `.`. The host must be **ASCII only** (an IDN must already
   be punycode; Unicode hosts give nil). It must be at most 253 characters, with at least 2 labels. Each
   label is 1–63 characters of `[a-z0-9-]` and doesn't start or end with `-`. The last label must
   contain a letter, which refuses every IPv4 form ("127.0.0.1", "127.1", "0x7f.1", "2130706433").
7. The host must not be `localhost`, and must not end in `.localhost`, `.local`, `.internal`, `.arpa` or
   `.invalid`.
8. `rest` (path, query and fragment) is kept byte for byte. If it doesn't start with `/`, prefix one.
9. The result is `"https://" + host + rest`. It must have at most 2048 Unicode scalars.

Helpers:
- **`pastedLink(text)`** is `normalized(text, allowSchemeless: false)`. An add-bar input counts as a link
  only when **the whole input, trimmed, is one https URL**.
- **`AddBarPaste.link(from old, to new) -> String?`** is `pastedLink(new)` when `old` (trimmed) is empty
  and `new` grew by more than one grapheme, otherwise nil. It is checked **before** `AddBarPaste.items`,
  so a URL with commas isn't split into a bulk paste.
- **`displayHost(link)`** is the host, minus a leading `www.` when what remains contains a dot.
- **`edit(draft) -> .clear | .set(String) | .invalid`** handles the Item Details field:
  - a draft that is empty after trimming gives `.clear`;
  - a draft that passes `normalized(draft, true)` gives `.set(normalized)`;
  - anything else gives `.invalid`.

Test vectors. Every platform's tests run this whole table. "s" means `allowSchemeless`. A value of `=`
means the output equals the input.

| Input | Output |
|---|---|
| `https://www.johnlewis.com/le-creuset/p123` | `=` |
| `"  https://Example.COM/Path?q=1#frag \n"` | `https://example.com/Path?q=1#frag` |
| `HTTPS://example.com` | `https://example.com/` |
| `https://example.com:443/a` | `https://example.com/a` |
| `https://example.com.:443` | `https://example.com/` |
| `https://example.com?x=1` | `https://example.com/?x=1` |
| `https://example.com/café` | `=` |
| `https://xn--bcher-kva.de/` | `=` |
| `https://shop.example.co.uk/` | `=` |
| `example.com/item` (s) | `https://example.com/item` |
| `example.com/item`, `www.example.com` (not s) | nil |
| `http://example.com/`, `ftp://example.com`, `javascript:alert(1)`, `localhost:3000` (s) | nil |
| `https://example.com:8443/`, `https://user:pw@example.com/` | nil |
| `https://localhost/`, `https://printer.local/`, `https://db.internal/`, `https://1.0.0.127.in-addr.arpa/` | nil |
| `https://127.0.0.1/`, `https://2130706433/`, `https://0x7f.1/`, `https://[::1]/` | nil |
| `https://exa mple.com/`, `https://example.com/a b`, `https://example.com/\u{200B}x` | nil |
| `https://bücher.de/`, `https://a_b.example.com/`, `https://-bad-.com/`, `https://example/` | nil |
| `https://example.com\\@evil.com/`, `https:/example.com`, `https://` | nil |
| a 2048-scalar link / a 2049-scalar link | `=` / nil |

`displayHost`:
- `https://www.johnlewis.com/x` gives `johnlewis.com`;
- `https://www.com/` gives `www.com`;
- `https://m.example.com/` gives `m.example.com`.

The add-bar check: `AddBarPaste.link(from: "", to: "https://example.com/a,b,c,d")` gives the link, and
`AddBarPaste.items` is not consulted.

---

## 3. Edge function `link-preview`

### 3.1 Contract
`POST /functions/v1/link-preview`, with `Authorization: Bearer <jwt>` (gateway `verify_jwt` and
`authenticate`, `_shared/auth.ts:18-23`).

Request, at most 4096 bytes (`readJson`, `_shared/http.ts:49-70`):
`{ "url": "<link>", "language": "en-GB" }`.
- `language` is optional. It must match `^[A-Za-z]{2,3}(-[A-Za-z0-9]{1,8}){0,4}$`, otherwise
  `en-GB` is used.
- The server sends `Accept-Language: <language>,en;q=0.5`.

Reply 200:
```json
{ "title": "Le Creuset Signature Cast Iron Casserole, 24cm",
  "imageURL": "https://media.example/p/123.jpg",
  "price": { "amountMinor": 23900, "currency": "GBP" },
  "icon": { "mimeType": "image/png", "base64": "iVBORw0…" } }
```
- `title` is always a non-empty string.
- `imageURL`, `price` and `icon` are left out when absent.
- `icon` is the server-fetched favicon (§3.4), at most 32 KiB decoded.

Errors are `{ "error": <message>, "code": <code> }`. 401 uses the shared `{error}` form, and 429 adds
`"retryAfter": <s>`.

| Status | code | When |
|---|---|---|
| 400 / 413 | `invalid_body` / `body_too_large` | `BodyError`; not an object; `url` missing or not a string |
| 422 | `invalid_url` | fails §2 (`allowSchemeless: false`). No reservation is taken. |
| 403 | `account_unavailable` | RPC reason |
| 429 | `rate_limited` (+`retryAfter`) | RPC reason |
| 500 | (none) | reservation RPC threw (`"Could not check rate limit"`) |
| 502 | `fetch_failed` | no DNS answer; **any address not public**; refused redirect; > 5 redirects; connect or TLS failure; final status ≠ 200; malformed HTTP; unsupported encoding |
| 504 | `timeout` | the 8 s deadline |
| 422 | `not_html` / `too_large` / `no_preview` | wrong content type / > 5 MiB / no title, image or price |

A blocked address answers `fetch_failed`, the same as an unresolvable name, so the function can't be
used to probe which internal names resolve. Tests prove the block by asserting that no connection was
made. Log only codes, never URLs.

### 3.2 Files
Handlers stay SDK-free and import only erasable TypeScript, so `node --test` loads them. The pattern is
`parse-receipt`.

| File | Contents |
|---|---|
| `link-preview/index.ts` | `Deno.serve(createLinkPreviewHandler(supabaseLinkPreviewStore(serviceAdapter), denoNet))`, plus a doc header in the style of `parse-receipt/index.ts:1-34` |
| `handler.ts` | `LinkPreviewStore { user(jwt); reserve(userID): Promise<Reservation> }`; `supabaseLinkPreviewStore(client: ServiceClient)` (rpc `clearlist_reserve_link_preview`, `{p_user}`); `createLinkPreviewHandler(store, net, config = DEFAULT_CONFIG)` |
| `address.ts` | `normalizeLink(raw, allowSchemeless)`, `displayHost`, `parseIP(text): Uint8Array \| null` (strict dotted IPv4; RFC 4291 IPv6 with an embedded IPv4 and a zone stripped), `isPublicAddress(bytes)` |
| `fetch.ts` | `Net`, `Conn`, `safeFetch`, the HTTP/1.1 reader, `FetchError(code)` |
| `parse.ts` | `parsePreview(html, pageURL)`, entity decoding, `minorUnits`, the exponent table |
| `deno-net.ts` | `denoNet: Net` (Deno APIs). Imported **only** by index.ts. |

```ts
export interface Net {
  resolve(host: string): Promise<string[]>;                       // every A and AAAA as text; rejects on failure
  connect(ip: string, serverName: string): Promise<Conn>;         // TLS to ip:443, certificate verified for serverName
}
export interface Conn { readable: ReadableStream<Uint8Array>; writable: WritableStream<Uint8Array>; close(): void }
export const DEFAULT_CONFIG = { deadlineMs: 8000, maxRedirects: 5, maxPageBytes: 5 * 1024 * 1024,
  maxIconBytes: 32 * 1024, iconBudgetMs: 2000 };
```

`denoNet` works like this:
- `resolve`: `Promise.allSettled([Deno.resolveDns(h,"A"), Deno.resolveDns(h,"AAAA")])`. It rejects when
  both are rejected, otherwise it returns the union, IPv4 first.
- `connect`: `Deno.connect({hostname: ip, port: 443})`, then
  `Deno.startTls(tcp, {hostname: serverName, alpnProtocols: ["http/1.1"]})`. On error, close the TCP
  connection.

### 3.3 Handler order and the SSRF guard
1. `postHandler` (`_shared/http.ts:28-39`) handles OPTIONS (204), non-POST (405) and crashes (500).
2. `authenticate`.
3. `readJson(req, 4096)`, then validate `url` with `normalizeLink(url, false)`. This step makes no
   network calls.
4. `store.reserve(user.id)`. Map account_unavailable to 403 and rate_limited to 429. The reservation
   comes before any DNS lookup, so every request that touches the network counts.
5. Take `signal = AbortSignal.timeout(config.deadlineMs)`. Every await below races it, and an abort
   closes the open `Conn`.
6. `safeFetch(link, {accept: html})`. For each hop, at most `maxRedirects + 1` hops:
   1. The hop URL must pass `normalizeLink(href, false)`. Redirect targets are `new URL(location, current).href`;
      a target that fails answers `fetch_failed`.
   2. `addresses = net.resolve(hostname)`. An empty answer gives `fetch_failed`. If **any** address fails
      `isPublicAddress(parseIP(a))`, the answer is `fetch_failed`, before any connection (Android
      `PublicDns` rule, `RecipePageFetcher.kt:179-189`).
   3. `connect` to the first address and fall back to the second on a connection error. The connection
      goes to the vetted address with SNI and certificate checked for the hostname, so DNS rebinding
      can't swap the address between the check and the connection. This mirrors Android, which
      "connects to exactly those" (`RecipePageFetcher.kt:49-54`).
   4. Write this request. It sends no cookies and no credentials.
      ```
      GET <pathname+search> HTTP/1.1\r\nHost: <hostname>\r\nUser-Agent: Mozilla/5.0 (compatible; ClearListLinkPreview/1.0)\r\n
      Accept: <html: text/html,application/xhtml+xml;q=0.9,*/*;q=0.5 | icon: image/*>\r\nAccept-Language: …\r\n
      Accept-Encoding: gzip, deflate\r\nConnection: close\r\n\r\n
      ```
   5. Read the reply (§3.3.1).
      - **301/302/303/307/308** with a `Location`: cancel the body, close the connection, follow the
        redirect.
      - **Any other status ≠ 200:** `fetch_failed`.
      - **200:** the page is checked as follows.
        - A `Content-Type` whose media type isn't `text/html` or `application/xhtml+xml`: `not_html`,
          before reading the body.
        - No `Content-Type` at all: read the body, then sniff `^\s*<(!doctype html|html|head|meta|title)`
          case-insensitively in the first 1024 characters.
        - `Content-Length` over the cap: `too_large`, unread.
        - A streamed body over 5 MiB (counted after decompression): `too_large`.
7. **Decode** the page with the `charset=` from Content-Type when `TextDecoder` accepts it; otherwise
   UTF-8 with `fatal: true`, falling back to `windows-1252`. This mirrors `RecipePageFetcher.kt:148-159`.
8. Run `parsePreview` (§3.4). If there's no title, image or price, answer `no_preview`. If there's no
   title, use `displayHost(finalURL)`.
9. **Favicon:** fetch it only when at least 1.5 s of the deadline remain, within
   `min(iconBudgetMs, remaining − 500)`.
   - Use the same `safeFetch` (accept `image/*`, cap `maxIconBytes`).
   - Ignore Content-Type and sniff magic bytes:
     - `89 50 4E 47` gives `image/png`;
     - `00 00 01 00` gives `image/x-icon`;
     - `47 49 46 38` gives `image/gif`;
     - `FF D8 FF` gives `image/jpeg`;
     - `RIFF…WEBP` gives `image/webp`;
     - anything else, including SVG, is skipped.
   - Try the first candidate, then `/favicon.ico` at the final origin if it differs; at most 2 fetches.
     Any failure just omits `icon`.
10. Answer `json({...})` 200 (`_shared/http.ts:11-16`, which sets `no-store`).

`isPublicAddress` is an exact port of Android `PublicAddress.isPublicV4/isPublicV6`
(`core/network/PublicAddress.kt:43-88`). Refused:
- IPv4: 0/8, 10/8, 127/8, 100.64/10, 169.254/16 (metadata), 172.16/12, 192.0.0/24, 192.0.2/24,
  192.168/16, 198.18/15, 198.51.100/24, 203.0.113/24, and ≥ 224 (multicast, reserved, broadcast).
- IPv6 outside 2000::/3, plus 2001::/23, 2001:db8::/32 and 3fff::/20.
- IPv6 that embeds IPv4 is judged by its IPv4 part: `::/96`, `::ffff:0:0/96`, `64:ff9b::/96` and
  `2002::/16`. This covers `::`, `::1` and `::ffff:10.0.0.1`.
- Anything that `parseIP` can't read is refused.

#### 3.3.1 HTTP/1.1 reader (pure, in `fetch.ts`, tested from node)
- **Head:** read until `\r\n\r\n`, within 32 KiB and at most 100 header lines; otherwise `fetch_failed`.
  - The status line must match `^HTTP/1\.[01] (\d{3})`.
  - Header lines are `name: value`. Names are lowercased, and duplicate headers are joined with `", "`.
    Obsolete line folding gives `fetch_failed`.
  - A 1xx reply other than 101 is skipped, and the next head is read.
- **Framing:**
  - `transfer-encoding` must be exactly `chunked` (anything else gives `fetch_failed`). Chunk sizes are
    hex with at most 16 digits, extensions are ignored and trailers are dropped.
  - Otherwise `content-length` (`^\d+$`) is read exactly.
  - Otherwise the body is read to EOF.
- **Content encoding:** `gzip`/`x-gzip` pipes through `DecompressionStream("gzip")` and `deflate` through
  `DecompressionStream("deflate")`. `identity` or no header leaves the body as it is. Anything else gives
  `fetch_failed`. The byte caps apply to the **decompressed** stream, against zip bombs, and to the raw
  stream.

### 3.4 Parsing (`parsePreview(html, pageURL) → {title?, imageURL?, price?, iconCandidates: string[]}`)

Where it looks:
- `<meta>`, `<link>` and `<title>` tags are scanned in `<head>…</head>`, or in the first 512 KiB when
  there's no `</head>`.
- JSON-LD is read from the whole page: at most 20 `<script type="application/ld+json…">` blocks (the
  type is compared case-insensitively), each at most 512 KiB.
- Tags use the regex `/<meta\b[^>]*>/gi`.
- Attributes use `/([A-Za-z_:][-A-Za-z0-9_:.]*)\s*=\s*("([^"]*)"|'([^']*)'|([^\s"'=<>\x60]+))/g`.
- A meta tag's key is `property`, else `name`, else `itemprop`, lowercased. Its value is `content`. The
  first occurrence of each key wins.

Entities are decoded:
- named: `amp lt gt quot apos nbsp`, plus `ndash mdash hellip lsquo rsquo ldquo rdquo pound euro copy reg trade middot times`;
- numeric: decimal and hex;
- anything unknown is left as it is.

Text is then cleaned: runs of whitespace collapse to one space, and the ends are trimmed.

| Field | Precedence (the first usable value wins) |
|---|---|
| title | `og:title` → `twitter:title` → JSON-LD Product `name` → `<title>` |
| image | `og:image:secure_url` → `og:image` → `og:image:url` → `twitter:image` → `twitter:image:src` → JSON-LD Product `image` (a string; an array's first; an ImageObject's `url` or `contentUrl`) |
| price | JSON-LD Product `offers` (Offer, AggregateOffer's `lowPrice` else `price`, an array's first priced Offer, an Offer's `priceSpecification`) → a top-level JSON-LD Offer → `og:price:amount` + `og:price:currency` → `product:price:amount` + `product:price:currency` → `itemprop` `price` + `priceCurrency` |
| icon candidates | `<link>`s whose `rel` tokens include `icon` (excluding `type=image/svg+xml` and `.svg` hrefs; prefer the largest `sizes` ≤ 96, else the first) → `apple-touch-icon` or `apple-touch-icon-precomposed` → `/favicon.ico` |

More rules:
- **JSON-LD:** strip `<!-- -->` and `<![CDATA[ ]]>`, then `JSON.parse` in a try. The candidates are:
  - the top-level object, or each element of a top-level array;
  - their `@graph` entries;
  - their `mainEntity`, whether an object or an array.
- **Types:** an `@type` is read after its last `/` or `:`. `Product` matches the string or an array
  containing it.
- **Titles:**
  - If `og:site_name` S exists and the title ends, case-insensitively, with ` | S`, ` - S`, ` – S`,
    ` — S`, ` · S` or ` :: S` with something before it, strip that ending.
  - Cut to 200 code points at a grapheme boundary (`Intl.Segmenter`).
- **URLs** (image, icons): `new URL(value, finalPageURL).href` must pass `normalizeLink(…, false)`.
  Anything else, including `http:`, is dropped.

**Money**, `minorUnits(value, currency) → {amountMinor, currency} | null`:
- **Currency:** trimmed and uppercased, it must match `^[A-Z]{3}$` and be in `Intl.supportedValuesOf("currency")`.
  It must not be one of the codes with no minor unit:
  `XAG XAU XBA XBB XBC XBD XDR XPD XPT XSU XTS XUA XXX`.
- **ISO 4217 exponents:**
  - 0: `BIF CLP DJF GNF ISK JPY KMF KRW PYG RWF UGX UYI VND VUV XAF XOF XPF`;
  - 3: `BHD IQD JOD KWD LYD OMR TND`;
  - 4: `CLF UYW`;
  - every other code: 2.

  The clients use the same table (§4, §5) and **not** CLDR's digits. CLDR gives IQD 0, but ISO gives 3,
  for example.
- **A value given as a number:** it must be finite, at least 0, and have no `e` in `String(n)`. Then use
  that string.
- **A value given as a string:**
  1. Remove all Unicode spaces.
  2. Trim leading and trailing characters that aren't digits.
  3. What remains must match `^[0-9.,]+$`.
  4. Read it with the first of these that matches:
     - `^\d+$`;
     - `^\d+\.\d+$` (dot decimal);
     - `^\d{1,3}(,\d{3})+(\.\d+)?$` (drop the commas);
     - `^\d+,\d{1,2}$` (comma decimal);
     - `^\d{1,3}(\.\d{3})+,\d{1,2}$` (drop the dots, comma becomes dot);
     - `^\d{1,3}(\.\d{3}){2,}$` (drop the dots).
  5. Anything else gives null.
- **Conversion** uses `BigInt` on the digit strings, with no floating point. Fraction digits beyond the
  exponent round half up.
- **Bounds:** keep the result only when `1 ≤ amountMinor ≤ 9_999_999_999`, which is `ServerBounds.maxAmount`
  in pence. Otherwise give null.

Examples:
- `"£12.99"` GBP gives 1299;
- `"1.299,00"` EUR gives 129900;
- `1500` JPY gives 1500;
- `"12.3456"` KWD gives 12346;
- `"0"` gives null;
- `"From £10 to £20"` gives null.

### 3.5 Backend tests (`supabase/tests`; PGlite and stubbed `Net`, no network)
- `link-address.test.mjs`:
  - **"link rules match the shared table"**: the whole §2 table;
  - **"public addresses: every refused range, mapped and NAT64 forms"**: 169.254.169.254, 100.100.100.200,
    0.0.0.0, 255.255.255.255, ::, ::1, ::ffff:10.0.0.1, ::ffff:7f00:1, 64:ff9b::7f00:1, 2002:7f00:1::,
    fe80::1, fd00:ec2::254, 2001:db8::1, and the public 93.184.216.34 and 2606:2800:220:1::.
- `link-fixtures.mjs` (HTML strings) and `link-parse.test.mjs`, with one test per precedence row:
  - og over twitter over JSON-LD over `<title>`;
  - `@graph` and `mainEntity`;
  - offers as an array, `AggregateOffer.lowPrice` and `priceSpecification`;
  - og and product price tags, and microdata;
  - entities;
  - stripping the site-name suffix;
  - a relative `og:image` resolved, and an http image dropped;
  - JPY, KWD and EUR comma formats;
  - an unknown currency, a zero price and an over-cap price dropped;
  - icon candidate order, with SVG skipped;
  - a page with nothing on it.
- `link-handler.test.mjs`. Its harness mirrors `receipt-handler.test.mjs:9-38`, with a recording store
  and a fake `Net` that serves canned raw HTTP bytes per `ip|host` and records `resolve` and `connect`
  calls (`ip`, `serverName`) and each request's bytes. Tests:
  - 401/405/204; 400/413;
  - 422 `invalid_url` with **no reservation and no resolve**;
  - 429 `retryAfter` and 403, both with no resolve;
  - reserve comes before resolve;
  - a name that resolves to 10.0.0.5 or 169.254.169.254, or to a public and a private mix, gives 502
    with **0 connects**;
  - redirects:
    - to http, to `https://localhost`, to a name resolving privately, and a 6th hop: each gives 502,
      and nothing is connected after the refused hop;
    - a relative `Location` is resolved against the current URL;
  - the connection goes to the resolved IP with `serverName` equal to the hostname;
  - the request carries `Host`, `Connection: close` and the `Accept-Language` built from `language`,
    and no Cookie;
  - chunked, gzip and deflate bodies; an unknown encoding gives 502;
  - an oversized `Content-Length` gives 422 `too_large` with the body unread; a streamed body
    over the cap gives `too_large`; a gzip bomb gives `too_large`;
  - a `Content-Type: application/pdf` gives `not_html`; a page with no Content-Type is sniffed;
  - a connect that never resolves, with `deadlineMs: 50`, gives 504;
  - the full success shape; the icon sniffed; an icon too large is omitted; an SVG icon is skipped;
  - `no_preview`.
- `link-quota.test.mjs` (with `scan-fixture.mjs`):
  - **60 per hour, then `rate_limited`**, with `retry_after` about 1800 after 60 rows inserted 30 min ago;
  - **300 per 24 h**;
  - limits are per account;
  - an inactive account gives `account_unavailable`;
  - `authenticated` gets "permission denied" executing it;
  - link-preview rows don't change `clearlist_scan_balance()`;
  - **`list_items.link` CHECK**: 2049 characters, an `http://` link, a newline and a backslash are all
    rejected; null and a valid link are accepted; a viewer's UPDATE matches 0 rows; an editor's succeeds.
- `full-schema.test.mjs:578-646` (the "every RPC the app uses" test): add a `clearlist_reserve_link_preview`
  call as service_role. The rollout-order test (:175-185) needs the ROLLOUT entry (§7).

---

## 4. iOS client and UI

### 4.1 New files (folder-synced groups, so the Clearlist target picks them up)
- **`UtilitiesLinkURL.swift`:**
  - `enum LinkURL`: `normalized(_:allowSchemeless:)`, `pastedLink(_:)`, `displayHost(_:)`, `edit(_:)` (§2);
  - `enum LinkItemNaming`:
    - `name(title: String?, host: String) -> String` collapses whitespace and cuts to
      `ServerBounds.nameLength`. An empty result gives `host`.
    - `lateName(current:host:itemLink:link:title:) -> String?` answers non-nil only when
      `itemLink == link && current == host` and the title-based name differs from `host`.
- **`UtilitiesCurrency.swift`** (append):
  - `enum MinorUnits { static func exponent(_ code: String) -> Int }`, with the §3.4 table;
  - `static func text(_ minor: Int64, code: String, locale: Locale = .current) -> String`, which uses
    `CurrencyFormat.string(Double(minor) / pow(10, e), fractionDigits: e, code:)` (:106-110).
  - The existing CLDR-based `fractionDigits` (:82-91) is not used for minor units.
- **`ServicesLinkPreviewService.swift`:**
  - `struct LinkPreview: Codable, Equatable, Sendable { title; imageURL?; price: Price? {amountMinor: Int64; currency}; icon: Icon? {mimeType; base64} }`.
  - `enum LinkPreviewOutcome { case preview(LinkPreview), retryAfter(TimeInterval), unavailable, offline }`.
  - `static func outcome(status: Int, data: Data) -> LinkPreviewOutcome`. A 200 is validated:
    - the title must be non-empty after trimming;
    - `imageURL` must pass `LinkURL.normalized`, otherwise it's dropped;
    - the price must be in 1…9_999_999_999 with `^[A-Z]{3}$`;
    - the icon's mimeType must be in the §3.3 list and decode to at most 32 KiB.

    Other statuses map like this:
    - 429 with `retryAfter` gives `.retryAfter`;
    - any other non-200 gives `.unavailable`.
  - **`@MainActor @Observable final class LinkPreviews`**, `static let shared`. Its `init` takes
    `fetch: @escaping (String) async -> LinkPreviewOutcome`, `isSignedIn: () -> Bool`,
    `directory: URL?` and `now: () -> Date`, so tests inject them. Its API:
    - `private(set) var previews: [String: LinkPreview]`.
    - `prime(_ links: Set<String>) async` reads the cache files of links not yet in memory, with no
      network.
    - `load(_ link: String) -> Task<LinkPreview?, Never>`:
      - a fresh in-memory or disk entry is returned with no network;
      - in-flight loads for the same link are de-duplicated;
      - signed out, or within backoff, it returns nil with no network.
      - After `fetch`, `.preview` is stored and written to disk. The other outcomes set an in-memory
        backoff: `.unavailable` 1 h, `.retryAfter(n)` max(n, 60 s), `.offline` 5 min. A stale entry is
        returned and refreshed.
    - `within(_ link: String, limit: Duration) async -> LinkPreview?` races `load(link).value` against
      `Task.sleep(for: limit)` in a task group and returns the first answer. A quick failure answers
      nil at once. The unstructured load **keeps running** after the limit.
    - `iconImage(for:) -> UIImage?` (`#if canImport(UIKit)`), decoded once and kept in an `NSCache`.
  - `LinkPreviews.shared` wires `fetch` to `SupabaseManager.shared.linkPreview(url:language:)` with
    `Locale.current.identifier(.bcp47)`. A thrown error gives `.offline`. `isSignedIn` is
    `SupabaseManager.shared.isAuthenticated` (:584). The directory is the Caches path from §1.1.
  - `enum LinkPreviewCache` (nonisolated file I/O): `read(link)`, `write(entry)` (atomic, then prune to
    300), `key(link)` (SHA-256 hex).
  - `enum LinkImageLoader { static func data(for: String) async -> Data? }`:
    - the URL must pass `LinkURL.normalized`;
    - it uses an ephemeral `URLSession` with `PublicRedirectGuard`, a copy of `RecipeRedirectGuard`
      (`ServicesRecipeImportService.swift:46-58`) whose test is `LinkURL.normalized(redirect) != nil`;
    - `Accept: image/*`, a timeout of 15 s;
    - the reply must be 200 with an `image/*` MIME type that isn't svg;
    - it reads with `bytes(for:)` and gives up past 2 MiB;
    - results are kept in an `NSCache` of at most 8 images.
- **`ViewsComponentsSafariView.swift`**, under `#if canImport(SafariServices) && canImport(UIKit)`,
  importing only SwiftUI and SafariServices, as `ViewsComponentsImagePicker.swift:10-12` does:
  - `struct SafariView: UIViewControllerRepresentable`:
    - its configuration has `entersReaderIfAvailable = false` and `barCollapsingEnabled = true`;
    - it sets `dismissButtonStyle = .close`;
    - a Coordinator `SFSafariViewControllerDelegate.safariViewControllerDidFinish` calls `onDone`.
  - Always compiled:
    - `struct LinkTarget: Identifiable, Equatable { let url: URL; var id: String { url.absoluteString } }`;
    - `extension View { func linkPresenter(_ target: Binding<LinkTarget?>) -> some View }`, which shows
      `.fullScreenCover(item:)` with `SafariView(...).ignoresSafeArea()` where UIKit exists, and
      otherwise `onChange` calls `@Environment(\.openURL)` and resets the binding.
- **`ViewsItemLinkSection.swift`:** `ItemLinkSection` and `LinkPreviewCard` (§4.4).

### 4.2 Sync and network changes
- **Sync:** §1.4.
- **Bulk upserts:** §0.
- **`ServicesSupabaseManager.swift`:** add next to `notifyList` (:804-809)
  `func linkPreview(url: String, language: String) async throws -> (status: Int, data: Data)`, which calls
  `edgeFunction("link-preview", body: ["url": url, "language": language], timeout: 12)` (:812-826).

### 4.3 Add bar and item row (`ViewsListDetailView.swift`, `ViewsComponentsItemRow.swift`)

**`insertItem(named:into:…)` (:1394-1429):** add a `link: String? = nil` parameter and set `item.link = link`
before `context.insert` and `SharedListSyncEngine.shared.itemAdded`, so the first push carries it. Pass
it through the private `insertItem(name:…)` (:1438-1452).

**`AddItemPanel` (:2229):**
- New inputs: `let onAddLink: (String) async -> Bool` and `@State private var addingLink = false`.
- In `textChanged(from:)` (:2356), before the bulk-paste check:
  `if !isRecording, let link = AddBarPaste.link(from: previous, to: text) { addLink(link); return }`.
- In `add(_:category:quantity:)` (:2346): `if category == nil, quantity == nil, let link = LinkURL.pastedLink(name) { addLink(link); return }`.
- `addLink`:
  ```swift
  guard !addingLink else { return }
  addingLink = true
  Task { let added = await onAddLink(link); addingLink = false
         if added { text = ""; focused = true } }
  ```
- `AddItemBar` (:2516) gets `var isBusy = false`. When it's busy:
  - the TextField is `.disabled(true)`;
  - the camera and barcode buttons are replaced by
    `ProgressView().controlSize(.small).accessibilityLabel("Adding link").accessibilityIdentifier("add-item-link-progress")`.

**`ListDetailView.addLinkItem(_ link: String) async -> Bool`**, passed as `onAddLink`:
1. `guard !isReadOnlyShare`, then `let host = LinkURL.displayHost(link) ?? link`.
2. `let preview = await LinkPreviews.shared.within(link, limit: .seconds(3))`. The wait ends at the
   first of a preview, a failure, sign-out or 3 s.
3. `insertItem(name: LinkItemNaming.name(title: preview?.title, host: host), link: link, learnsCustomItem: false)`.
   Page titles stay out of "Your Items", and no bought-together strip is shown. Play
   `HapticFeedback.notification(.success)`.
4. **A title that arrives late** (decision): if `preview == nil`, run
   `Task { let late = await LinkPreviews.shared.load(link).value }`. When it lands, check
   `ListViewSafety.isAvailable(item, in: modelContext)` and
   `LinkItemNaming.lateName(current: item.name, host: host, itemLink: item.link, link: link, title: late?.title)`.
   If both pass:
   - set `item.name`;
   - call `list.markAsUpdated()`;
   - if the list `isSharedRemotely`, call `syncEngine.pushItem(item, listID: list.id)`, as
     `addOrIncrement` does (:1489-1499).

   A name the user has changed is never overwritten.

**Row chip** (`ViewsComponentsItemRow.swift`):
- `ItemRow` gains `var onOpenLink: ((URL) -> Void)? = nil`, and so does the `EmptyView` init at :204.
- After the compact meta (:68-73) and before the quantity pill:
  `if let onOpenLink, let link = item.link, let url = URL(string: link), let host = LinkURL.displayHost(link) { LinkChip(...) }`.
- `LinkChip` is a `Button`, nested like `CheckboxButton` (:234) inside the row's plain Button (`ViewsListDetailView.swift:834-861`):
  - its label is `HStack(spacing: 4) { icon 14×14 (LinkPreviews.shared.iconImage, clipped to radius 3) else Image(systemName: "link").font(.app(size: 10, weight: .semibold)); Text(host).font(.app(size: 12, weight: .medium)).lineLimit(1).truncationMode(.middle) }`;
  - the label is styled `.foregroundStyle(theme.textSecondary)`, padded 8 by 4, with
    `.background(theme.field, in: Capsule())`, `.frame(maxWidth: 140)`, `.frame(minHeight: 44)` and
    `.contentShape(Rectangle())`;
  - the chip has `.opacity(item.isChecked ? 0.45 : 1)`;
  - its accessibility is `.accessibilityLabel("Open \(host)")` and
    `.accessibilityIdentifier("item-link-\(item.name)")`.
- **Favicon source** (decision): only the cached preview's server-fetched `icon`. Rows never touch the
  network, so on a shared list no member's phone contacts the linked site just by showing the list.
  Without a cached icon the row shows the `link` glyph.

**`ListDetailView` wiring:**
- `@State private var linkTarget: LinkTarget?` and `.linkPresenter($linkTarget)` on the screen.
- The `itemRow` builder (:834) passes `onOpenLink: { linkTarget = LinkTarget(url: $0) }`.
- In `.contextMenu` (:883), also for viewers:
  `if let url = item.link.flatMap(LinkURL.openURL) { Button { linkTarget = LinkTarget(url: url) } label: { Label("Open Link", systemImage: "safari") } }`.
  Since M2 the menu runs View Details, Mark Collected, Cross Out / Restore, Open Link, Who's Getting
  It, Delete (`ViewsListDetailView.swift:911-946`): Open Link comes after the collect and cross-out
  actions, which viewers don't get, so for a viewer it still follows View Details. Android's
  `ItemRowFor` (`ListDetailItems.kt:378-396`) builds the same order.
- The same goes in the row's `.accessibilityActions`, after Cross Out / Restore when the row offers it
  (`ViewsListDetailView.swift:1912-1919`).
- `.task(id: Set(list.items.compactMap(\.link))) { await LinkPreviews.shared.prime($0) }` reads the disk
  only.

### 4.4 Item Details Link section (`ViewsItemLinkSection.swift`; three insertions in `ViewsItemDetailSheet.swift`)

The three insertions in `ViewsItemDetailSheet.swift`:
- In `editorContent` (:93-107), after `photoSection`:
  `ItemLinkSection(link: editableBinding(\.link), accentColor: accentColor, isReadOnly: isReadOnly) { linkTarget = LinkTarget(url: $0) }`.
  `editableBinding` (:60-68) already blocks read-only and deleted-item writes.
- Add `@State private var linkTarget: LinkTarget?`.
- Add `.linkPresenter($linkTarget)` after `.toolbar` (:125).

The section is `sectionHeader`-style: the title `"Link"` (13 pt semibold uppercase, as at :627-634). Its
content sits on `Theme.current.field` with a 14 pt continuous radius and 16 pt padding.

| State | UI |
|---|---|
| No link, editable | Full-width tinted button `Label("Add Link", systemImage: "link")`, styled like "Add Photo" (:287-302), id `item-link-add`. Tapping it enters **Editing** with an empty draft and focuses the field. |
| No link, read-only | Section hidden. |
| Editing | `TextField("Paste or type a link", text: $draft)` with `.textContentType(.URL)`, plus `#if canImport(UIKit)` `.keyboardType(.URL)` and `.textInputAutocapitalization(.never)`. It has `.autocorrectionDisabled()`, `.submitLabel(.done)` and id `item-link-field`. The trailing `PasteButton(payloadType: String.self)` (system label, no paste prompt) has `.labelStyle(.iconOnly)` and id `item-link-paste`. When `showsError`, `Text("Enter a link starting with https://")` shows in 13 pt red, id `item-link-error`. |
| Has link | An HStack: the icon (20 pt, or the `link` glyph); a VStack of `displayHost` (15 pt semibold) and the link (13 pt secondary, 1 line, `.truncationMode(.middle)`); then a Spacer. A `Button` with `Image(systemName: "arrow.up.right.square")` at 44×44 has `.accessibilityLabel("Open Link")` and id `item-link-open`. A `Menu` with `Image(systemName: "ellipsis.circle")` has `.accessibilityLabel("Link Options")` and id `item-link-menu`. The menu holds `Label("Edit Link", systemImage: "pencil")` (editable only), `Label("Copy Link", systemImage: "doc.on.doc")` (`OutgoingShare.copy`, `UtilitiesOutgoingShare.swift:51-54`) and `Label("Remove Link", systemImage: "trash")` with role `.destructive` (editable only; sets nil; no confirmation). Below them, the preview card when one exists. |

Committing (Return, or the field losing focus via the keyboard's Done, `.keyboardDoneButton()` :123)
uses `LinkURL.edit(draft)`:
- `.clear` sets `link = nil` and leaves editing;
- `.set(l)` sets `link = l`, leaves editing and hides the error;
- `.invalid` sets `showsError = true`, stays in editing and keeps the old link.

A `PasteButton` payload commits the same way. An invalid paste fills `draft` and shows the error.
"Edit Link" enters editing with `draft = link`. Closing the sheet with an invalid draft discards it.

**Preview card** (`LinkPreviewCard`):
- It's a `Button`, `.buttonStyle(.plain)`, with id `item-link-preview`, that opens the link.
- Its content is a VStack (alignment leading, spacing 8):
  - the image (`LinkImageView`: `.task(id: imageURL)` with `LinkImageLoader`; `scaledToFill`, height
    160, full width, 12 pt clip; hidden when there's none or it fails, with no placeholder);
  - the title (15 pt semibold, `lineLimit(3)`);
  - the price, as `MinorUnits.text(...)` in 15 pt semibold with `accentColor`, when present.
- Accessibility: `.accessibilityElement(children: .combine)`, `.accessibilityAddTraits(.isLink)` and
  `.accessibilityHint("Opens the page")`.
- Loading is silent. There's no spinner and no error UI; a failed preview just doesn't appear.
- The section runs `.task(id: link) { if let link { _ = await LinkPreviews.shared.load(link).value } }`.
  It never renames the item.

### 4.5 New iOS strings and identifiers (verbatim; Android copies them)

| iOS text | Where | Android `strings.xml` name (module) |
|---|---|---|
| `Link` | section header | `item_link` (itemdetail) |
| `Add Link` | empty-state button | `item_add_link` (itemdetail) |
| `Paste or type a link` | field placeholder | `item_link_placeholder` (itemdetail) |
| `Enter a link starting with https://` | validation | `item_link_invalid` (itemdetail) |
| `Open Link` | open button label; context menu; row action | `item_open_link` (itemdetail), `menu_open_link` (listdetail) |
| `Link Options` | menu label | `item_link_options` (itemdetail) |
| `Edit Link` / `Copy Link` / `Remove Link` | menu items | `item_edit_link` / `item_copy_link` / `item_remove_link` (itemdetail) |
| `Opens the page` | card hint | `item_link_preview_hint` = `open the page`, following the `event_card_hint` precedent (EventSourcesTest.kt:47-48) |
| `Open \(host)` | row chip label | `item_link_open_host` = `Open %1$s` (designsystem, or listdetail if designsystem has no strings) |
| `Adding link` | add-bar progress | `add_link_progress` (listdetail) |
| (Android only) `Paste` | the paste icon button's description | `item_link_paste`, in StringResourcesTest's `ANDROID_ONLY` with the reason "iOS uses the system PasteButton, whose label the system provides" |

Accessibility identifiers (Android testTags are identical): `item-link-add`, `item-link-field`,
`item-link-paste`, `item-link-error`, `item-link-open`, `item-link-menu`, `item-link-preview`,
`item-link-<item name>` (row chip), `add-item-link-progress`.

---

## 5. Android port

| iOS | Android |
|---|---|
| `LinkURL`, `LinkItemNaming` (`UtilitiesLinkURL.swift`) | `core/features-logic` `LinkUrl.kt` (`LinkUrl`, `LinkItemNaming`). Explicit code-point checks, no `\s`/`\d` regex (android/CLAUDE.md; otherwise `UnicodeRegex`). |
| `AddBarPaste.link` | `core/features-logic` `AddSources.kt:112` `AddBarPaste.link(old, new)`, using `graphemeCount()` as `items` does |
| `MinorUnits` | `core/common` `MinorUnits.kt` (`exponent`, `text(minor, code, locale)` through `CurrencyFormat.string(value, fractionDigits, code, locale)`, `CurrencyFormat.kt:90-114`) |
| `ServerBounds.link`, sync fields, `RemoteListItem`, fitting, `columnGroups` | §1.4 and §0 (`core/common`, `core/sync`, `core/network` `SupabaseRest.kt:87-95`) |
| `ListTemplates.copy` | `Shopping.copyOf` (§1.3) |
| `SupabaseManager.linkPreview`, `LinkPreviews.outcome` | `core/network` `SupabaseRpc.linkPreview(url, language): HttpResponse` (`edgeFunction`, `SupabaseRpc.kt:202-213`, `LINK_PREVIEW_TIMEOUT = 12.seconds`); `LinkPreviewReply.kt` with `@Serializable LinkPreview` and the sealed `LinkPreviewOutcome { Preview, RetryAfter(seconds), Unavailable, Offline }` from `outcome(status, body)` |
| `LinkPreviews`, `LinkPreviewCache` | `core/data` `LinkPreviews.kt`: `class LinkPreviews(scope, isSignedIn, fetch, cache, clock)` with `previews: StateFlow<Map<String, LinkPreview>>`, `prime(links)`, `load(link): Deferred<LinkPreview?>` (in `scope`, de-duplicated, same backoffs), `within(link, limit)` (`withTimeoutOrNull` on the shared Deferred, which keeps running). `LinkPreviewCache(dir: File)` uses the same JSON and SHA-256 names (`MessageDigest`), prunes to 300 and is fresh for 7 days. |
| `LinkImageLoader` + `PublicRedirectGuard` | `core/network` `LinkImageFetcher`: the OkHttp configuration of `RecipePageFetcher.kt:63-75` (no redirects followed automatically, `PublicDns`, `PublicSocketFactory`, `NO_PROXY`, no cache) and its manual redirect loop (:96-128, at most 5 hops, each checked with `LinkUrl.normalized`). Accept `image/*`; the reply must be 200 with `image/*` and not svg; 2 MiB cap; returns `ByteArray?`. |
| `SafariView`, `linkPresenter` | `core/platform` `LinkOpener.kt`: `fun Context.openLink(url: String)` builds `CustomTabsIntent.Builder().setShowTitle(true).setShareState(SHARE_STATE_ON).build().launchUrl(this, uri)` for https only. On `ActivityNotFoundException` it falls back to `ACTION_VIEW` with `CATEGORY_BROWSABLE`, and then to nothing (the pattern of `EventSheet.kt:554-565`). |
| `LinkChip` in `ItemRow` | `core/designsystem` `component/LinkChip.kt`. `ItemRow` (`ItemRow.kt:74-89`) gains `link: ItemLinkChip? = null` (`host`, `icon: ImageBitmap?`, `onOpen`), shown before the quantity pill with the same metrics: `testTag("item-link-$name")`, a content description from `item_link_open_host`, alpha 0.45 when checked, 48 dp touch target. |
| `ListDetailView` add-bar link | `feature/listdetail` `ListDetailViewModel`: `addLink(link)` (`within` 3 s, then `insert(…)` (:929-949) gains `link`, `learns = false`, then the late rename through `repository.editItem(list, id) { … }` (`ListRepository.kt:462`) with `LinkItemNaming.lateName`). The paste check goes before `AddBarPaste.items` (:1086). Panel state gains `addingLink`; the bar shows `CircularProgressIndicator` with tag `add-item-link-progress`. Prime the links whenever the items change. Run it in `viewModelScope`: leaving the screen within 3 s cancels that one add (minor deviation). |
| Row wiring and context menu | `ItemRowFor` (`ListDetailItems.kt:413-470`) passes the host, the icon (decoded with `remember(bytes) { BitmapFactory.decodeByteArray(...)?.asImageBitmap() }` from `linkPreviews.previews`) and `onOpen = { context.openLink(link) }`. `Menus.kt` gains "Open Link". |
| `ItemLinkSection` | `feature/itemdetail` `LinkSection.kt`: the same states, with the draft in `rememberSaveable`. `ItemDetailViewModel` gains `setLink(link: String?) = edit { it.copy(link = link) }` (pattern :262-265, :346), `preview: StateFlow<LinkPreview?>` (loads on each link change) and `image: StateFlow<ByteArray?>` (from `LinkImageFetcher`, shown with Coil's `AsyncImage(model = bytes)`, which the module already uses). The paste `IconButton` reads `ClipboardManager`. |

Build changes:
- `gradle/libs.versions.toml`: `androidx-browser = "1.10.0"`, with a dated comment as elsewhere. It's the
  version in the local Gradle cache.
- Library entry: `androidx-browser = { module = "androidx.browser:browser", version.ref = "androidx-browser" }`.
- `core/platform` gets `implementation(libs.androidx.browser)`.
- `feature/itemdetail` gets `implementation(project(":core:platform"))`.
- DI, in `app/di` (new `LinkPreviewModule`): a `@Singleton LinkPreviews` with the `@ApplicationScope`
  scope (`CoroutinesModule.kt`), `context.cacheDir.resolve("link-previews")`,
  `fetch = { LinkPreviewReply.outcome(rpc.linkPreview(it, Locale.getDefault().toLanguageTag())) }` (an
  IOException gives `Offline`) and isSignedIn from the AuthClient. Also a `@Singleton LinkImageFetcher(client)`,
  as `NetworkModule.kt:93` does.

Rules that apply throughout:
- Comments cite the iOS `file:line` they port.
- strings.xml comments cite the Swift lines, because StringResourcesTest checks every string against
  the Swift file cited.
- **Screenshots:** the Item Details screenshots change (the new "Add Link" button). Re-record them
  deliberately and give the reason in the commit. The RTL item-details screenshot is one of the 5 known
  baseline failures: leave it failing, and don't re-record it.

---

## 6. Tests

**iOS:**

`ClearlistTests/ItemLinkTests.swift` (Swift Testing, `@MainActor @Suite`):
- `linkRulesMatchTheSharedTable`
- `aPastedLinkIsALinkNotABulkPaste`
- `displayHostDropsOnlyALeadingWww`
- `editingALinkClearsSetsOrRefuses`
- `serverBoundsKeepValidLinksAndDropOthers`
- `linksSyncOnlyOnceSetAndClearAsNull`: fullBodyFields, changes both ways, merging keeps a local link
  against a remote rename, apply
- `remoteRowsCarryLinksAndOlderServersSendNone`
- `journalEntriesWithoutLinksStillDecode`
- `templatesAndArchivesKeepTheLink`
- `bulkUpsertsGroupRowsWithTheSameColumns`
- `itemNamesComeFromTheTitleElseTheHost`
- `aLateTitleRenamesOnlyAnUntouchedHostName`
- `previewPricesUseISOExponents` (en_GB: GBP 23900 gives "£239.00"; JPY 1500 gives "¥1,500"; KWD 1234
  gives "KWD 1.234")

`ClearlistTests/LinkPreviewTests.swift`:
- `repliesDecodeAndBadFieldsAreDropped`
- `rateLimitAndFailuresBackOff`
- `signedOutDevicesNeverAskForPreviews`
- `withinReturnsNilAtTheLimitAndTheLoadStillCompletes` (stub fetch that sleeps 300 ms, limit 50 ms)
- `aQuickFailureEndsTheWaitAtOnce`
- `concurrentLoadsOfOneLinkFetchOnce`
- `cacheRoundTripsAndPrunesTheOldest` (temporary directory)
- `staleEntriesShowAndRefresh`
- `insertedLinksArePushedWithTheFirstRow` (insertItem with a link: the journal entry's fullBodyFields
  has `link`)

UI test, `ClearlistUITests/ClearlistUITests.swift`:
- `testTypedLinkMakesAnItemNamedAfterItsHostWithALinkChip`, run signed out (`-clearlist.skippedAuth YES`,
  so there's no preview and the run is deterministic):
  1. Type `https://www.example.com/kettle` into `add-item` and submit.
  2. Assert `item-toggle-example.com` and `item-link-example.com` appear.
  3. Open the details and assert `item-link-open` exists. Don't tap it (it would load the network).
  4. Choose `item-link-menu` → "Remove Link", then assert `item-link-add` appears.
- This brings the gate's UI tests to 10.

**Android:** names follow iOS (android/CLAUDE.md).
- `core/features-logic` `LinkUrlTest`, which also runs on ART through `:compat:device`:
  - `link rules match the shared table`
  - `display host drops only a leading www`
  - `editing a link clears, sets or refuses`
- `core/features-logic` `AddBarPasteTest`: `a pasted link is a link, not a bulk paste`.
- `core/features-logic` `ShoppingTest`: `templates and archives keep the link`.
- `core/features-logic` `LinkItemNamingTest`: `item names come from the title else the host`,
  `a late title renames only an untouched host name`.
- `core/common` `ServerBoundsTest`: `links within the server's check are kept and others dropped`.
- `core/common` `MinorUnitsTest`: `preview prices use ISO exponents`.
- `core/sync` `SyncedItemFieldsTest`:
  - `links sync only once set and clear as null`
  - `remote rows carry links and older servers send none`
  - `bulk upserts group rows with the same columns` (`SupabaseRows.columnGroups`)
- `core/sync` `OfflineItemJournalTest`: `journal entries without links still decode`.
- `core/network` `LinkPreviewReplyTest`: `replies decode and bad fields are dropped`, `rate limit is read`.
- `core/network` `LinkImageFetcherTest` (MockWebServer and a fake `Dns`, as `RecipePageFetcherTest.kt:120-130`
  does):
  - `only https images on public addresses are fetched`
  - `a redirect to a private address isn't followed`
  - `images over 2 MiB and svg are refused`
- `core/data` `LinkPreviewsTest` (virtual time):
  - `within returns null at the limit and the load still completes`
  - `a quick failure ends the wait at once`
  - `concurrent loads of one link fetch once`
  - `signed-out devices never ask for previews`
  - `rate limit and failures back off`
  - `cache round trips and prunes the oldest` (temporary dir; pins one SHA-256 name)
  - `stale entries show and refresh`
- `core/database` `ClearlistMigrationsTest`: `a version 1 database migrates to version 2 with its items
  and no links`. The existing test (:36-42) then validates 1→2.
- `core/database` `ListItemDaoTest`: `an item's link round-trips`.
- `core/database` `ServerBoundsOverRoomTest`: `a link outside the server's check is dropped where the row
  is written`.
- `feature/itemdetail` `ItemDetailViewModelTest`: `a link is set, normalised and removed`,
  `a viewer can't change the link`.
- `feature/itemdetail` `LinkSectionScreenTest` (Compose with Robolectric): `add, invalid, valid, open
  and remove`, with Custom Tabs launching captured through Robolectric's `shadowOf(app).nextStartedActivity`.
- `feature/itemdetail` `LinkSourcesTest`, in the style of `EventSourcesTest.kt`: §4.5 strings and testTags
  against `ViewsItemLinkSection.swift`, `ViewsComponentsItemRow.swift` and `ViewsListDetailView.swift`.
- `feature/listdetail` `ListDetailViewModelTest`:
  - `a pasted link adds an item named after the page`
  - `a link with no preview in 3 s is named after its host`
  - `a late title renames an untouched host name`
  - `the add bar is busy while a link is added`

**Backend:** §3.5.

---

## 7. Docs to update (in the same commits)

**`android/docs/API_CONTRACT.md`:**
- §2.2: a `link` row (`text`, CHECK ≤ 2048 / `https://` / no whitespace, control or backslash,
  `20261107120000`, W/R), and the migration in the "Base…" line (:223).
- §2.9: `clearlist_reserve_link_preview` (service only).
- §2.10: a `linkLength 2048` row; a link failing it is dropped, not cut.
- New §3.14 "Edge function `link-preview`": §3.1's tables and the SSRF summary.
- §5.2: `"link":"https://…" // only when set`, and the §0 grouping rule.
- §5.3: `link` in the possible columns; cleared as `null`.
- §5.6: `link?` in RemoteListItem's field list (:868).
- §5.8: `link` merges field by field.
- §8: a cleared link isn't sent by backup (:1126).
- §10: invariant 15, bulk bodies are sent one column group at a time.

**`supabase/ROLLOUT.md`:**
- Step A list: add `#   20261107120000_item_links` after :116 (the rollout-order test needs it),
  and fix the file counts in the text (:65 and :98-99).
- A paragraph after :161: what the migration does; push it **before** either app ships links; nothing
  older is affected.
- "Configure and deploy": add `supabase functions deploy link-preview --project-ref awflqeelefizohkgcopn`,
  after step A, since it calls `clearlist_reserve_link_preview`.
- Smoke checks: a signed-in preview of a public page; `https://localhost/` gives 422; a name resolving
  to 127.0.0.1 (e.g. `127.0.0.1.nip.io`) gives 502; confirm `Deno.resolveDns`, `Deno.connect` and
  `Deno.startTls` are allowed in the Edge runtime.

**Other docs:**
- **`supabase/BACKEND_REVIEW.md`:** a new section "7 November: item links and link previews (local
  only, not deployed)" covering the threat model (authenticated server-side fetch of user URLs), the
  pinned-address TLS, the address ranges, redirects re-checked, the caps, the deadline, rate limits, no
  URL stored or logged, and the column CHECK.
- **`android/docs/PLAY_DATA_SAFETY.md`:** §2.1 "Other user-generated content" gains "links on items".
  §2.2 "Web browsing history" is reworded: a recipe link is still fetched by the phone; an item's link
  is sent to our `link-preview` function, which fetches the page and stores nothing; the phone loads
  the preview picture from the site. §3 gains a row "Linked websites" (our server fetches the page and
  favicon; the phone loads the preview image and opens the page in Custom Tabs).
- **`web/src/pages/Legal.tsx`** (draft for the owner): "If you add a web link to an item, it's saved
  with the item and shared with the list's members. To show the page's title, picture and price, the
  app sends the link to our server, which fetches the page and doesn't keep the link. Seeing a preview's
  picture or opening the link contacts that website from your device."
- **`android/docs/IOS_FEATURE_INVENTORY.md`** §6 (identifiers), **`android/docs/TEST_PORT_MAP.md`** (the
  §6 iOS↔Android pairs), and a `## Log` line in **`android/STATUS.md`**.
- **Owner steps** (for the final report):
  - deploy the CloudKit schema (`CD_link`) to Production;
  - review the privacy and Data Safety drafts;
  - App Store privacy label: links count as Other User Content, already declared in
    `PrivacyInfo.xcprivacy`.

---

## 8. Decisions made here

1. **Bulk upserts are split by column set on both platforms (§0).** This fixes an existing PGRST102
   failure for lists that mix items with and without due dates or assignees. Links would have made it
   common.
2. **The preview cache is JSON files in the Caches directory on both platforms.** It's not SwiftData or
   Room, so it never syncs and needs no migration. It isn't purged on account change.
3. **Favicons come from the server, inline in the preview** (base64, ≤ 32 KiB, magic-byte sniffed, no
   SVG).
   - Rows never fetch anything, so showing a list never contacts third-party sites.
   - The server already fetches the page, so it learns nothing new.
   - The only device contacts with the site are the preview picture in Item Details and opening the
     link, both user actions.
4. **The server pins the vetted IP.** It uses `Deno.connect` and `Deno.startTls(hostname)` with a small
   HTTP/1.1 client, not `fetch` with `redirect: "manual"`, which would leave a DNS-rebinding gap. This
   mirrors Android's pinned `PublicDns`/socket factory.
5. **Server limits:**
   - 5 redirects (not 16), an 8 s deadline, port 443 only;
   - hosts that are IP literals are refused;
   - blocked and unresolvable addresses give the same `fetch_failed`;
   - URLs are never stored or logged.
6. **The rate limit is 60 per hour and 300 per 24 h per account,** counted in `clearlist_api_usage`.
   Every attempt counts. It's not part of the AI-scan allowance.
7. **The add bar waits up to 3 s with the field busy,** then adds the item. It doesn't add at once and
   rename. A quick failure, or being signed out, adds at once under the host's name.
   - A title that arrives after 3 s renames the item only if its name is still the host and its link is
     unchanged.
   - Link items don't teach "Your Items" and don't show the bought-together strip.
8. **What counts as a link:**
   - In the add bar, only a whole trimmed input that is a single `https://` URL. `www.x.com` and
     `http://` stay plain text.
   - The Item Details field also accepts input with no scheme (it adds `https://`), but never http.
9. **Hosts must be ASCII.** IDN links must already be punycode, so the three platforms can't differ on
   IDNA.
10. **Bounds drop an invalid link rather than cutting it.**
11. **Titles drop an `og:site_name` suffix on the server.**
12. **Prices use ISO 4217 exponents on all three platforms,** not CLDR's digits.
13. **The preview image is loaded on the device** (`imageURL`) by a guarded loader with a 2 MiB cap. iOS
    doesn't use `AsyncImage`, which has no cap.
14. **Out of scope:** links from the Share extension, Bulk Add, Home's quick add, Shopping mode and
    exports.
