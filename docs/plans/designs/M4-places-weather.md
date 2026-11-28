# M4 design: places, dates and weather on holiday lists

Design for plan §6 M4 (`docs/plans/2026-11-holidays-itineraries-bills.md:320-353`), with the shared
foundations of §5 (`:168-206`): the Place type, the `places` and `weather` Edge functions, place time
zones and the temperature setting. Builders implement this without more design decisions. Order:
backend and iOS in parallel, then Android, then docs.

Citations are `file:line` at `6bc59f20`. That commit has M1's backend, but not M1's iOS and Android
edits or M2, which are in flight. Rebase onto M1 and M2, then re-find each anchor by the symbol name
given next to it. iOS paths are relative to `ios/Clearlist/` unless they start with `ClearlistTests/`.
Android paths are relative to `android/`, and `…/` stands for `src/main/kotlin/com/mwbm/clearlist/<module path>/`.

Numbering follows M1 and M2. The migration is **`20261107140000`** and Room goes to **version 4**
(`MIGRATION_3_4`). If either number is taken when you start, use the next free one.

**In scope:**
- the Place value type;
- a date range on a list's event (`eventEndDate`);
- the structured place on lists, with its sync;
- the place picker: MapKit on iPhone, the `places` function on Android;
- the `places` function, with all three ops, including `eta` for M6;
- the `weather` function: days, hours and attribution;
- the list header's weather strip, the day sheet and Apple's attribution;
- the temperature setting;
- weather-aware packing suggestions.

**Not in scope:** places on items (M5 adds them by reusing §1); trips and stops (M5); travel gaps
(M6); weather on Home cards, widgets, the Watch or share-out text.

---

## 0. The model in one paragraph

A list's event has:
- a start (`eventDate`, unchanged);
- an optional end (`eventEndDate`), which counts only when it isn't before the start;
- the display text `eventPlace`, unchanged, which older apps keep reading;
- an optional structured **Place**.

The place **counts only while `eventPlace` equals its name** (`ClearList.effectivePlace`). The apps
write both together. An older app that edits or clears the text thereby "removes" the place: new
apps ignore it, and on shared lists the server drops it. The list header shows a weather strip
when all of these hold:
- the list has an effective place and a start;
- the trip hasn't ended;
- it starts within a year;
- the weather service answered;
- Apple's Weather mark has loaded.

Everything else hides quietly. Days are the place's local dates from start to end. Forecasts come
from WeatherKit for the next 10 days. Days beyond that are "typical": the average of the same dates
over the last 3 years, where WeatherKit REST has them (§3.6, a smoke test).

---

## 1. Data model

### 1.1 Place (one type, both platforms)

| Field | Swift | Kotlin | Wire column (lists) | Rule (`ServerBounds.place`, §1.5) |
|---|---|---|---|---|
| name | `name: String` | `name: String` | `place_name` | trimmed (Swift `.whitespacesAndNewlines`, Android `SwiftText.trimmed`), cut to 200 scalars (`displayNameLength`); empty → no place |
| address | `address: String?` | `address: String?` | `place_address` | lines split at `\n`/`\r`, each trimmed, empty lines dropped, joined with `", "`, cut to 500; empty → nil |
| latitude | `latitude: Double` | `latitude: Double` | `place_lat` | finite, in −90…90, else no place; then `coordinate()` |
| longitude | `longitude: Double` | `longitude: Double` | `place_lng` | finite, in −180…180, else no place; then `coordinate()` |
| Apple Maps ID | `appleMapsID: String?` | `appleMapsId: String?` | `place_maps_id` | 1–200 scalars, each U+0021…U+007E; otherwise **dropped** (never cut) |
| time zone | `timeZoneID: String?` | `timeZoneId: String?` | `place_tz` | ≤ 64, `^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$` (checked by character, no regex on Android); otherwise dropped |

`coordinate(v)` rounds to 6 decimal places (about 11 cm). It's written as the same IEEE operations
on both platforms, so they agree bit for bit:
- Swift: `let r = (v.sign == .minus ? -1.0 : 1.0) * (abs(v) * 1_000_000 + 0.5).rounded(.down) / 1_000_000; return r == 0 ? 0 : r`
- Kotlin: `val r = sign(v) * floor(abs(v) * 1_000_000.0 + 0.5) / 1_000_000.0; return if (r == 0.0) 0.0 else r`

Vectors: `51.50735095` → `51.507351`; `-0.12775829` → `-0.127758`; `-0.0000004` → `0.0`;
`89.99999995` → `90.0`; `90.0000001` → no place.

**iOS.** The new file `ModelsPlace.swift` (nonisolated; the synchronized folder picks it up, so
`project.pbxproj` isn't touched):

```swift
/// A place on a list (and, from M5, an item): Apple Maps' name, address, coordinates, place ID and IANA zone.
nonisolated struct Place: Codable, Equatable, Hashable, Sendable {
    var name: String
    var address: String?
    var latitude: Double
    var longitude: Double
    var appleMapsID: String?
    var timeZoneID: String?
    /// The zone to read local dates in: the place's, when the system knows it, else the device's.
    var timeZone: TimeZone { timeZoneID.flatMap(TimeZone.init(identifier:)) ?? .current }
}
```

**Android.** `core/model/…/Place.kt`: `public data class Place(val name: String, val address: String? = null, val latitude: Double, val longitude: Double, val appleMapsId: String? = null, val timeZoneId: String? = null)`.
`core/model` has no serialization plugin, so the journal uses a `@Serializable SyncedPlace` mirror
in `core/sync` (§1.6).

**Do items need Place now?** No. M4 only defines the type, `ServerBounds.place`, `SyncedPlace` and
the column CHECKs. M5 adds `list_items.place_*` with the same CHECKs, but without the `event_place`
rule, plus a place group in `SyncedItemFields`.

### 1.2 iOS list fields (SwiftData, CloudKit-mirrored)

In `ModelsList.swift`, after `eventPlace` (`:29`):

```swift
/// When the event ends (a trip's last day); counts only when it isn't before `eventDate` (`effectiveEventEnd`).
var eventEndDate: Date? = nil
/// The event's structured place (see `place`). Counts only while `eventPlace` is its name (`effectivePlace`).
var placeName: String? = nil
var placeAddress: String? = nil
var placeLatitude: Double? = nil
var placeLongitude: Double? = nil
var placeMapsID: String? = nil
var placeTimeZoneID: String? = nil
```

- All the fields are optional with nil defaults. There's no enum and no `init` parameter, so
  CloudKit gets an additive change. An old build ignores the new `CD_` keys.
- **Owner step:** deploy the CloudKit schema to Production. The new keys are `CD_eventEndDate`,
  `CD_placeName`, `CD_placeAddress`, `CD_placeLatitude`, `CD_placeLongitude`, `CD_placeMapsID` and
  `CD_placeTimeZoneID`.

`ModelsPlace.swift` also adds:

```swift
extension ClearList {
    /// The stored place (raw), nil unless name and both coordinates are set. The setter writes only what changes.
    var place: Place? { get set }
    /// The place the app uses: bounded, and only while `eventPlace` still names it (an older build may have
    /// edited or cleared the text, which leaves stale place fields behind).
    var effectivePlace: Place? {
        guard let place = ServerBounds.place(place), eventPlace == place.name else { return nil }
        return place
    }
    var effectiveEventEnd: Date? { ServerBounds.eventEnd(eventEndDate, start: eventDate) }
}

enum EventRange {
    /// Packing lists and the Holiday, Travel and Camping kinds (ViewsComponentsListKinds.swift:64-71); M5 adds trips.
    static func isTripLike(_ list: ClearList) -> Bool
    /// A trip's end defaults to 7 days after its start, anything else to 3 hours.
    static func defaultEnd(start: Date, tripLike: Bool) -> Date
    /// Local dates "yyyy-MM-dd" from start to end (inclusive) in `timeZone`, at most `limit`.
    static func days(start: Date, end: Date?, in timeZone: TimeZone, limit: Int = 31) -> [String]
}
```

`isTripLike` is `list.listType == .packing || ["holiday", "travel", "camping"].contains(ListKind.matching(emoji: list.emoji)?.id)`.

**Copies:** templates, archives and account copies don't copy the event today
(`ModelsList.swift:504-543`, `:415-441`). The place and the end follow that rule, so nothing changes.

### 1.3 Android list fields (Room)

- **Domain model.** In `core/model/…/ClearList.kt`, after `eventPlace` (`:23`), add
  `val eventEndDate: Instant? = null` and `val place: Place? = null`.
- **Entity.** In `core/database/…/entity/ListEntities.kt`, after `eventPlace` (`:55`), add flat
  columns:
  - `val eventEndDate: Instant? = null`
  - `val placeName: String? = null`
  - `val placeAddress: String? = null`
  - `val placeLatitude: Double? = null`
  - `val placeLongitude: Double? = null`
  - `val placeMapsId: String? = null`
  - `val placeTimeZoneId: String? = null`

  There's no `@Embedded`: a nullable embedded type with non-null fields is ambiguous in Room.
  - `toDomain` (`:162`): `place` is built when `placeName`, `placeLatitude` and `placeLongitude`
    are all non-null.
  - `toEntity` (`:199`): spread `place` back into the columns.
- **Version.** In `ClearlistDatabase.kt:119`, `VERSION` becomes **4**. Export
  `schemas/com.mwbm.clearlist.core.database.ClearlistDatabase/4.json`.
- **Migration.** In `ClearlistMigrations.kt`, keeping versions in order:

  ```kotlin
  /** M4: an event's end and its structured place (iOS ClearList.eventEndDate/place*, ModelsList.swift). */
  internal val MIGRATION_3_4 = object : Migration(3, 4) {
      override fun migrate(connection: SQLiteConnection) {
          for (column in listOf("eventEndDate TEXT", "placeName TEXT", "placeAddress TEXT", "placeLatitude REAL",
                                "placeLongitude REAL", "placeMapsId TEXT", "placeTimeZoneId TEXT")) {
              connection.execSQL("ALTER TABLE lists ADD COLUMN $column")
          }
      }
  }
  ```
- **Logic.** `core/features-logic/…/EventDetails.kt` gains `EventPlace.effective(list)`,
  `EventRange.effectiveEnd(list)`, `isTripLike(list)`, `defaultEnd(start, tripLike)` and
  `days(start, end, zone, limit)`, ported from §1.2.

### 1.4 Server: migration `20261107140000_list_places_and_weather.sql` (step A)

```sql
-- Places, date ranges and weather on lists (holiday plan M4, 7 November 2026).
-- A list's event gains an end (event_end_at) and a structured place: its name,
-- address, coordinates, Apple Maps place ID and IANA time zone, from Apple Maps
-- (MapKit on iPhone, the places Edge function on Android). The places and
-- weather Edge functions reach the Apple Maps Server API and WeatherKit, with a
-- per-account rate limit and a shared, service-only cache.
--
-- Step A (uses its account guards). Non-destructive: nullable columns with
-- CHECKs, one trigger, one service-only table and three service-only RPCs.
-- Apps send the new columns only once a list has an end or a place; older apps
-- never send them and ignore them in replies. event_place stays the place's
-- display text, so older apps still show where the event is. Realtime publishes
-- grocery_lists without a column list, so the columns reach subscribers with no
-- publication change.

-- ── The event's end and place (synced like event_at / event_place) ─────────

ALTER TABLE public.grocery_lists
  ADD COLUMN event_end_at timestamptz,
  ADD COLUMN place_name text
    CONSTRAINT grocery_lists_place_name_length CHECK (char_length(place_name) BETWEEN 1 AND 200),
  ADD COLUMN place_address text
    CONSTRAINT grocery_lists_place_address_length CHECK (char_length(place_address) BETWEEN 1 AND 500),
  ADD COLUMN place_lat double precision
    CONSTRAINT grocery_lists_place_lat_range CHECK (place_lat BETWEEN -90 AND 90),
  ADD COLUMN place_lng double precision
    CONSTRAINT grocery_lists_place_lng_range CHECK (place_lng BETWEEN -180 AND 180),
  ADD COLUMN place_maps_id text
    CONSTRAINT grocery_lists_place_maps_id_format CHECK (place_maps_id ~ '^[!-~]{1,200}$'),
  ADD COLUMN place_tz text
    CONSTRAINT grocery_lists_place_tz_format
    CHECK (char_length(place_tz) <= 64 AND place_tz ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  -- A place is a name and both coordinates, or nothing; its optional parts need it.
  ADD CONSTRAINT grocery_lists_place_complete CHECK (
    (place_name IS NULL) = (place_lat IS NULL)
    AND (place_lat IS NULL) = (place_lng IS NULL)
    AND (place_name IS NOT NULL OR (place_address IS NULL AND place_maps_id IS NULL AND place_tz IS NULL)));

-- Whoever writes them, the end and the place stay consistent with the rest of
-- the event. An end without a start, or before it, is dropped. A place whose
-- name event_place no longer gives (an older app edited or cleared the text,
-- or Remove Event Details there) is dropped. Values are dropped rather than
-- refused, so a stale offline edit from any app version can't fail on every
-- retry. The apps apply the same rules (ServerBounds.eventEnd,
-- ClearList.effectivePlace) before they write. NaN coordinates fail the range
-- CHECKs (NaN sorts above every number).
CREATE FUNCTION public.grocery_lists_event_consistency() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.event_end_at IS NOT NULL AND (NEW.event_at IS NULL OR NEW.event_end_at < NEW.event_at) THEN
    NEW.event_end_at := NULL;
  END IF;
  IF NEW.place_name IS NOT NULL AND NEW.event_place IS DISTINCT FROM NEW.place_name THEN
    NEW.place_name := NULL; NEW.place_address := NULL; NEW.place_lat := NULL;
    NEW.place_lng := NULL; NEW.place_maps_id := NULL; NEW.place_tz := NULL;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_event_consistency() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_event_consistency
  BEFORE INSERT OR UPDATE OF event_at, event_end_at, event_place,
    place_name, place_address, place_lat, place_lng, place_maps_id, place_tz
  ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION public.grocery_lists_event_consistency();

-- ── Apple service rate limit (service role: places, weather) ────────────────

-- Per account, counted in clearlist_api_usage under endpoint p_service (no query,
-- place or coordinate is stored): places 240 an hour / 1000 a day, eta 120 / 600,
-- weather 120 / 600, rolling. Every validated request counts, cache hits
-- included. Same per-user lock as clearlist_reserve_link_preview
-- (20261107120000). The scan allowance counts only 'parse-receipt'. p_user comes
-- from the Edge function's server-side getUser: only service_role may call it.
CREATE FUNCTION public.clearlist_reserve_apple_call(p_user uuid, p_service text)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_hour_limit integer := CASE p_service WHEN 'places' THEN 240 WHEN 'eta' THEN 120 WHEN 'weather' THEN 120 END;
  v_day_limit integer := CASE p_service WHEN 'places' THEN 1000 WHEN 'eta' THEN 600 WHEN 'weather' THEN 600 END;
  v_hour integer;
  v_day integer;
  v_until timestamptz;
BEGIN
  IF p_user IS NULL OR v_hour_limit IS NULL THEN
    RAISE EXCEPTION 'Invalid Apple service reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('apple:' || p_service || ':' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'), count(*)
    INTO v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours';
  IF v_hour >= v_hour_limit OR v_day >= v_day_limit THEN
    SELECT greatest(
        CASE WHEN v_hour >= v_hour_limit THEN min(a.called_at) FILTER (WHERE a.called_at > now() - interval '1 hour') + interval '1 hour' END,
        CASE WHEN v_day >= v_day_limit THEN min(a.called_at) + interval '24 hours' END)
      INTO v_until
    FROM public.clearlist_api_usage a
    WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours';
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (p_user, p_service, true);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_apple_call(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_apple_call(uuid, text) TO service_role;

-- ── Apple result cache (service role only) ──────────────────────────────────

-- Apple's answers, shared by every account so one forecast or place lookup
-- serves everyone at that place: Maps results 24 h, forecasts 3 h, typical
-- days 30 days. Keys hold no user id; free-text queries appear only as SHA-256
-- hashes. A NULL value is a negative entry (Apple has nothing for that key).
-- Rows expire; each put deletes up to 200 expired rows. RLS is on with no
-- permissive policy and no grants, so client roles can't see it.
CREATE TABLE public.clearlist_apple_cache (
  key text PRIMARY KEY CONSTRAINT clearlist_apple_cache_key_format CHECK (key ~ '^[a-z]+:v[0-9]+:[!-~]{1,180}$'),
  value jsonb CONSTRAINT clearlist_apple_cache_value_size CHECK (value IS NULL OR octet_length(value::text) <= 262144),
  expires_at timestamptz NOT NULL
);
CREATE INDEX idx_clearlist_apple_cache_expires ON public.clearlist_apple_cache (expires_at);
ALTER TABLE public.clearlist_apple_cache ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.clearlist_apple_cache FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.clearlist_apple_cache TO service_role;
CREATE POLICY "clearlist: active account" ON public.clearlist_apple_cache AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

CREATE FUNCTION public.clearlist_apple_cache_get(p_keys text[]) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE v_result jsonb;
BEGIN
  IF p_keys IS NULL OR cardinality(p_keys) > 200 THEN
    RAISE EXCEPTION 'Invalid cache keys' USING ERRCODE = '22023';
  END IF;
  SELECT coalesce(jsonb_object_agg(c.key, c.value), '{}'::jsonb) INTO v_result
  FROM public.clearlist_apple_cache c
  WHERE c.key = ANY (p_keys) AND c.expires_at > now();
  RETURN v_result;
END;
$$;

-- p_entries: [{ "key": text, "value": json | null, "ttl": seconds }], at most 200;
-- the TTL is clamped to 60 s - 30 days; a repeated key keeps its first entry.
CREATE FUNCTION public.clearlist_apple_cache_put(p_entries jsonb) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF jsonb_typeof(p_entries) IS DISTINCT FROM 'array' OR jsonb_array_length(p_entries) > 200 THEN
    RAISE EXCEPTION 'Invalid cache entries' USING ERRCODE = '22023';
  END IF;
  INSERT INTO public.clearlist_apple_cache AS c (key, value, expires_at)
  SELECT DISTINCT ON (e.value->>'key') e.value->>'key',
         CASE WHEN jsonb_typeof(e.value->'value') = 'null' THEN NULL ELSE e.value->'value' END,
         now() + make_interval(secs => least(greatest(coalesce((e.value->>'ttl')::int, 0), 60), 2592000))
  FROM jsonb_array_elements(p_entries) WITH ORDINALITY AS e(value, n)
  ORDER BY e.value->>'key', e.n
  ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, expires_at = EXCLUDED.expires_at;
  DELETE FROM public.clearlist_apple_cache
  WHERE key IN (SELECT key FROM public.clearlist_apple_cache WHERE expires_at <= now() ORDER BY expires_at LIMIT 200);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_apple_cache_get(text[]) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.clearlist_apple_cache_put(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_apple_cache_get(text[]) TO service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_apple_cache_put(jsonb) TO service_role;
```

How this fits the existing schema:
- **RLS.** `grocery_lists` RLS is unchanged (API_CONTRACT §2.1). Owners and editors can write the
  new columns and viewers can't. The table grants cover new columns.
- **Triggers.** The new trigger sorts before `grocery_lists_guard_owner_columns` and `trg_*`, and
  touches none of their columns. BEFORE triggers run before CHECKs, so a place the trigger has
  cleared passes `grocery_lists_place_complete`.
- **Merge-duplicates upserts** (`INSERT … ON CONFLICT DO UPDATE SET <payload columns>`) fire
  `UPDATE OF` for the columns in the payload. So an old app's full row that changes `event_place`
  drops a stale place, and one that doesn't send the text leaves the place alone.
- **Account deletion.** Lists go with their owner (FK cascade), and usage rows go with the user.
  Cache rows hold no user. `delete-account` needs no change.
- **Gateway.** Add `[functions.places]` and `[functions.weather]`, each with `verify_jwt = true`,
  to `supabase/config.toml` after `[functions.link-preview]` (`:39-42`), with comments in that
  style.

### 1.5 ServerBounds (both platforms)

Add to `ServerBounds` (iOS `ServicesSharedListItemMerge.swift:16-68`; Android
`core/common/…/ServerBounds.kt`):

| Member | Value / behaviour |
|---|---|
| `addressLength` / `ADDRESS_LENGTH` | 500 |
| `mapsIDLength` / `MAPS_ID_LENGTH` | 200 |
| `timeZoneIDLength` / `TIME_ZONE_ID_LENGTH` | 64 |
| `coordinate(_:)` | §1.1 |
| `place(_ p: Place?) -> Place?` | §1.1, field by field. Idempotent: `place(place(p)) == place(p)`. |
| `eventEnd(_ end: Date?, start: Date?) -> Date?` | nil unless both are set and `epochSeconds(end) >= epochSeconds(start)`; otherwise `end` unchanged |

`ClearList.fitServerBounds()` (iOS `ServicesSharedListItemMerge.swift:86-96`; Android
`core/sync/…/ServerBoundsFitting.kt:17-23`) gains these lines. Write only what changes:

```swift
let place = ServerBounds.place(self.place); if place != self.place { self.place = place }
let end = ServerBounds.eventEnd(eventEndDate, start: eventDate); if end != eventEndDate { eventEndDate = end }
```

### 1.6 Shared-list wire and sync

There are two **merge groups**, new to list metadata, which until now merged field by field
(SYNC_SPEC §5.1):
- **Dates:** `event_at` and `event_end_at`.
- **Place:** `event_place` and the six `place_*` columns.

Each group merges as a whole: if any field of it changed locally since the baseline, all of its
local fields win. It also patches as a whole. So a concurrent text edit and place pick can't mix
into a mismatched pair.

**iOS `SyncedListMetadata`** (`ServicesListMetadataJournal.swift:3-82`):

```swift
var eventEndAt: Int? = nil       // whole seconds; nil without a start or before it
var place: Place? = nil          // within ServerBounds.place
```

- The memberwise `init` gains `eventEndAt: Int? = nil, place: Place? = nil`. The engine's join
  call site (`ServicesSharedListSyncEngine.swift:490-492`) compiles unchanged. As for the event
  today, join replies carry no place, and the first pull brings it.
- Synthesized `Decodable` uses `decodeIfPresent`, so older journals decode with nil.

| Member | Change |
|---|---|
| `init(_ list:)` (`:19-24`) | `eventEndAt = ServerBounds.eventEnd(list.eventEndDate, start: list.eventDate).flatMap(ServerBounds.epochSeconds)`; `place = ServerBounds.place(list.place)` |
| `init(_ remote:)` (`:26-31`) | `eventEndAt = SupabaseTimestamp.parse(remote.eventEndAt).flatMap(ServerBounds.epochSeconds)`, then nil when `eventAt` is nil or the end is before it. `place = ServerBounds.place(Place(remote))`, where `Place(remote)` is nil unless `placeName`, `placeLat` and `placeLng` are all present. Remote places **are** re-bounded, unlike `event_place`: rounding is idempotent, and it stops another writer's 7-decimal value from looking like a local edit. |
| `eventFields` (`:33-39`), full rows | Each part only when set: `event_at`; `event_end_at`; `event_place`; and, when `place != nil`, all six of `place_name`, `place_lat`, `place_lng`, `place_address`, `place_maps_id` and `place_tz`, with `NSNull` for the missing optionals. The name stays `eventFields`, so `SupabaseRows.list` (`ServicesSupabaseManager.swift:406`) needs no change. |
| `merging` (`:46-56`) | Replace the two event lines with the two groups: `if local.eventAt != baseline.eventAt \|\| local.eventEndAt != baseline.eventEndAt { result.eventAt = local.eventAt; result.eventEndAt = local.eventEndAt }` and `if local.eventPlace != baseline.eventPlace \|\| local.place != baseline.place { result.eventPlace = local.eventPlace; result.place = local.place }` |
| `changes(since:)` (`:58-72`) | **Dates:** if `b?.eventAt != eventAt \|\| b?.eventEndAt != eventEndAt`, then put `event_at` when `b != nil \|\| eventAt != nil`, and put `event_end_at` (`Z` string or `NSNull`) when `b?.eventEndAt != nil \|\| eventEndAt != nil`. **Place:** if `b?.eventPlace != eventPlace \|\| b?.place != place`, then put `event_place` when `b != nil \|\| eventPlace != nil`, and put all six `place_*` (values or `NSNull`) when `b?.place != nil \|\| place != nil`. A list that never had an end or a place never sends those columns, so it works against servers without them. |
| `apply(to:)` (`:74-81`) | `if list.eventEndDate.flatMap(ServerBounds.epochSeconds) != eventEndAt { list.eventEndDate = eventEndAt.map(ServerBounds.date(epochSeconds:)) }` and `if list.place != place { list.place = place }` |

Writes like these never set an `eventPlace` that disagrees with `place`:
- the UI sets both (§4.1);
- `apply` sets both from the same merged group.

**`RemoteList`** (`ServicesSupabaseManager.swift:357-385`) gains these, and the matching
`CodingKeys`:
- `var eventEndAt: String? = nil` (`event_end_at`)
- `var placeName: String? = nil`
- `var placeAddress: String? = nil`
- `var placeLat: Double? = nil`
- `var placeLng: Double? = nil`
- `var placeMapsID: String? = nil` (`place_maps_id`)
- `var placeTz: String? = nil` (`place_tz`)

A server before `20261107140000` sends none of them.

These paths need no change:
- **Engine.** `pushListMetadata` (`:766-772`), `sendListMetadata`, `applyRemoteList`
  (`:1019-1031`), `activateSharedCopy`, the deduplicator's survivor (`:1900`) and the backup all go
  through `SyncedListMetadata` and `SupabaseRows.list`.
- **Bulk upserts.** M1's `columnGroups` (M1 design §0) already splits list rows by key set.
- **Realtime.** `grocery_lists` events decode as `RemoteList` and merge as above. Echoes are still
  dropped by `last_modified_by` (`:895`, `:907`).

**Android** ports this line for line:
- `core/sync/…/SyncedListMetadata.kt` gains `val eventEndAt: Long? = null` and
  `val place: SyncedPlace? = null`, with the same `eventFields`, `merging`, `changes`, `applyTo`
  and both `from(...)`.
- `SyncedPlace` is `@Serializable`, with `name`, `address`, `latitude`, `longitude`, `appleMapsId`
  and `timeZoneId`, plus `toPlace()` and `from(Place)`.
- `RemoteList.kt:7-21` gains the seven `@SerialName` fields, each `= null`.
- `ServerBoundsFitting.kt` gets the `fitServerBounds` lines.
- `SupabaseRows.list` (`SupabaseRows.kt:22-43`) needs no change: it calls `eventFields()`.

**Personal backup:** the known gap for `due_at` and `link` applies here too. A cleared place or end
on a personal list isn't sent by backup's full-row upsert, so the backup copy keeps it. A restored
list's place is then ignored, because `eventPlace` was cleared too, and the trigger drops it on the
next write. Document it in API_CONTRACT §8.

**Older apps (shared lists):**
- They never send the new columns.
- An older app's edit of the text drops the place (the trigger, and `effectivePlace` on new apps).
- Its event-date move past the end drops the end (the trigger, and `eventEnd` on new apps).
- On personal lists synced through CloudKit, the same two rules run in the clients only.

**Older servers:** a new app writing `event_end_at` or `place_*` to a server without them gets
`PGRST204`, but only for lists that have an end or a place. ROLLOUT must push the migration before
either app ships, as for M1.

---

## 2. Edge function `places`

`POST /functions/v1/places` (gateway `verify_jwt` plus `authenticate`). The body is at most 4096
bytes. Files follow `link-preview`: the handler is SDK-free, and only `index.ts` imports
`_shared/supabase.ts`.

| File | Contents |
|---|---|
| `_shared/apple.ts` | `AppleService = "places" \| "eta" \| "weather"`; `AppleStore { user(jwt); reserve(userID, service): Promise<Reservation>; cacheGet(keys): Promise<Record<string, unknown>>; cachePut(entries: {key, value, ttl}[]): Promise<void> }`; `supabaseAppleStore(client: ServiceClient)` (rpc `clearlist_reserve_apple_call` `{p_user, p_service}`, `clearlist_apple_cache_get` `{p_keys}`, `clearlist_apple_cache_put` `{p_entries}`); `reservation(value)` (a copy of `link-preview/handler.ts:20-28`; don't edit link-preview); `MemoryCache` (L1, at most 300 entries, expiry per entry, oldest evicted); `cacheKey(prefix, parts)` = `prefix + sha256hex(JSON.stringify(parts))` (WebCrypto); `round(v, places)` (half away from zero, −0 → 0); `LANGUAGE` (the regex at `link-preview/handler.ts:46`); `fail(status, code, message, extra)`; `configured(config)` (a copy of `list-notify/index.ts:40`; list-notify keeps its own) |
| `_shared/timezone.ts` | `isTimeZone(id)` (`Intl.DateTimeFormat("en", {timeZone: id})` in a try, plus the §1.1 pattern); `timeZoneAt(lat, lng)` (the vendored lookup; if it throws, `Etc/GMT±n` from `round(-lng / 15)`); `localDate(instant, tz)` → `"yyyy-MM-dd"` (`Intl.DateTimeFormat("en-CA", {timeZone, year, month, day})`); `startOfLocalDay(date, tz): Date` (the UTC instant of that local midnight, found by correcting the offset twice, so DST days work); `addDays(date, n)` |
| `_shared/tz-lookup.js` | **Vendored** `@photostructure/tz-lookup@11.8.0` `tz.js` (CC0-1.0): `module.exports = …` becomes `export default …`, with a header naming the version, licence and source. No runtime dependency. |
| `places/index.ts` | The doc header (style of `link-preview/index.ts:1-27`), then `Deno.serve(createPlacesHandler(supabaseAppleStore(serviceAdapter), fetch, configured({ teamID: env("APPLE_TEAM_ID"), keyID: env("MAPS_KEY_ID"), privateKey: env("MAPS_PRIVATE_KEY") })))` |
| `places/handler.ts` | `createPlacesHandler(store, fetcher: typeof fetch, config: MapsConfig \| null, options = DEFAULT_PLACES_OPTIONS)`; request validation; reply mapping |
| `places/maps.ts` | `mapsAccessToken(fetcher, config, now)` with a module cache and `resetMapsToken()` (tests); `mapsGet(fetcher, token, pathAndQuery, signal)`; the mappers `toSuggestion`, `toPlace` and `toEta` |

`DEFAULT_PLACES_OPTIONS = { deadlineMs: 8000, now: () => Date.now() }`. Tests inject `now`.

### 2.1 Auth with Apple (Maps Server API)

- **Maps auth token**, signed with `signES256` (`_shared/jwt.ts:24-30`):
  - header `{ "alg": "ES256", "kid": MAPS_KEY_ID, "typ": "JWT" }`;
  - claims `{ "iss": APPLE_TEAM_ID, "iat": now, "exp": now + 300, "scope": "server_api" }`.
  - There's no `origin`: Apple requires it only for `mapkit_js`, `web_snapshots` and `embed_api`.
- **Exchange:** `GET https://maps-api.apple.com/v1/token` with `Authorization: Bearer <auth token>`.
  The reply is `{ accessToken, expiresInSeconds }` (documented example: 1800).
- **Cache:** module-level `{ key: teamID + ":" + keyID, accessToken, expiresAt }`, reused while
  `now < expiresAt − 120`. Concurrent requests in one isolate share one in-flight exchange
  promise. This is `providerToken`'s pattern (`list-notify/apns.ts:31-41`), but keyed to Apple's
  expiry.
- **Retry:** an API call answered 401 with a cached token drops the token, exchanges once and
  retries once.
- **Refusal:** an exchange answered 401 or 403 means the key is wrong. Answer
  `503 maps_unconfigured` with `retryAfter: 3600` and log `"Apple Maps refused the key"`, with no
  values.
- The access token is never stored in the database. A cold isolate exchanges again, at one call.

### 2.2 Ops: requests and replies

`lang` is optional on every op: it must match `LANGUAGE`, else `en-GB`. Coordinates are numbers,
finite and in range. `q` is trimmed, its whitespace runs collapsed to one space, and it must be
2–100 scalars long.

**autocomplete**

Request: `{ "op": "autocomplete", "q": "sagrada fam", "near": { "lat": 41.4, "lng": 2.17 }, "lang": "en-GB" }`. `near` is optional.

Apple: `GET /v1/searchAutocomplete?q=<q>&lang=<lang>&resultTypeFilter=address,poi,physicalFeature`,
plus `&searchLocation=<lat1>,<lng1>` when `near` is given, rounded to 1 decimal (about 11 km). It's
a hint only.

Reply 200:
```json
{ "results": [
  { "title": "Sagrada Família", "subtitle": "Carrer de Mallorca, 401, Barcelona, Spain",
    "completion": "/v1/search?q=Sagrada%20Fam%C3%ADlia&metadata=…",
    "place": { "name": "Sagrada Família", "address": "Carrer de Mallorca, 401, Barcelona, Spain",
               "lat": 41.403629, "lng": 2.174356, "tz": "Europe/Madrid" } } ] }
```

Mapping, from Apple's `results[]`:
- `title` is `displayLines[0]`, and `subtitle` is `displayLines[1…]` joined with `", "` (omitted
  when empty).
- `completion` is `completionUrl`. Results without one, or whose path isn't exactly `/v1/search`,
  are dropped.
- `place` is present only when Apple gives `location` (`{lat, lng}` in the documented example):
  - `name` = title, `address` = subtitle;
  - coordinates rounded to 6 decimals;
  - `tz` from `timeZoneAt`;
  - no maps ID.
- At most 8 results. An empty list gives `{ "results": [] }`.

Cache: `cacheKey("places:v1:ac:", [lang, q.toLowerCase(), near1dp ?? null])`, 24 h.

**geocode**

Request: `{ "op": "geocode", "q": "BCN Airport, Terminal 1" }` or
`{ "op": "geocode", "completion": "/v1/search?…" }`. Exactly one of `q` and `completion` is given.

Apple:
- With `q`: `GET /v1/search?q=<q>&lang=<lang>`. Search finds points of interest as well as
  addresses, which a free-text place such as an airport terminal needs.
- With `completion`: it must parse as `new URL(completion, "https://maps-api.apple.com")` with
  origin `https://maps-api.apple.com`, pathname exactly `/v1/search`, at most 2000 characters and
  no `#`.
  - `lang` is replaced with ours, and `enablePagination` and `pageToken` are deleted.
  - So the client can't make our token reach any other Apple endpoint.

Reply 200: `{ "results": [ { "name", "address"?, "lat", "lng", "mapsID"?, "tz" } ] }`, at most 5,
from `results[]`:
- `name` comes from `name`, else `formattedAddressLines[0]`;
- `address` is `formattedAddressLines` joined with `", "`, minus a first line equal to the name;
- `lat` and `lng` come from `coordinate.latitude` and `coordinate.longitude`;
- `mapsID` is `id`, when it passes §1.1;
- `tz` comes from `timeZoneAt`.

Apple's Place has **no time zone field**, so the zone always comes from the vendored lookup. Every
field passes the §1.1 bounds on the server too.

Cache: `cacheKey("places:v1:geo:", [lang, q?.toLowerCase() ?? completion])`, 24 h.

**eta** (defined now; M6 calls it)

Request:
```json
{ "op": "eta", "from": { "lat": 51.519413, "lng": -0.126957 },
  "to": [ { "lat": 51.508112, "lng": -0.075949 }, { "lat": 51.501364, "lng": -0.14189 } ],
  "mode": "walk", "departAt": "2026-11-21T09:30:00Z" }
```
- `to` has 1–10 entries.
- `mode` is one of `walk`, `drive` or `transit`. They map to Apple's `Walking`, `Automobile` and
  `Transit`.
- `departAt` is optional: whole-second UTC `Z`, between now − 1 day and now + 366 days.

Apple: `GET /v1/etas?origin=<lat>,<lng>&destinations=<lat>,<lng>|…&transportType=<T>&departureDate=<departAt>`,
with coordinates at 6 decimals.

Reply 200: `{ "etas": [ { "seconds": 840, "meters": 1100 }, null ] }`, in `to`'s order:
- `seconds` is `expectedTravelTimeSeconds`, else `staticTravelTimeSeconds`;
- `meters` is `distanceMeters`;
- `null` where Apple gave no route.
- Apple's entries are matched to `to` by their echoed `destination` rounded to 6 decimals. If that
  matches nothing and the counts are equal, they're matched by index (a smoke test).

Cache: `cacheKey("places:v1:eta:", [mode, from6, to6[], hourBucket])`, 24 h. `hourBucket` is
`floor(departAt / 3600)`, or the current hour without one. The reservation service is `eta`.

### 2.3 Handler order and errors

1. `postHandler` (`_shared/http.ts:28-39`): OPTIONS 204, other methods 405, a crash 500.
2. `authenticate`.
3. If `config === null`, answer `503 { error: "Place search isn't available yet.", code: "maps_unconfigured", retryAfter: 21600 }`
   with a `Retry-After: 21600` header. The body isn't read, and there's no reservation or fetch.
4. `readJson(req, 4096)` and validation. A failure gives 400/413 or
   `422 { code: "invalid_request" }`, with no reservation.
5. `store.reserve(user.id, op === "eta" ? "eta" : "places")`:
   - `account_unavailable` gives 403;
   - `rate_limited` gives 429 with `retryAfter` and `Retry-After`;
   - a thrown error gives 500 `"Could not check rate limit"`.
6. The L1 cache, then `store.cacheGet([key, "places:v1:quota"])`:
   - a quota entry gives `503 { code: "maps_unavailable", retryAfter }`;
   - a hit gives 200;
   - a `cacheGet` that throws counts as a miss, and only the code is logged.
7. Apple, within `AbortSignal.timeout(deadlineMs)`:
   - Apple 429: answer `503 maps_unavailable`, with `retryAfter` from Apple's `Retry-After`, else
     3600. Put `places:v1:quota` with that TTL.
   - 401 after the retry: `503 maps_unconfigured` (§2.1).
   - Other non-200 replies, a network error or a malformed reply: `502 { code: "upstream_failed" }`.
   - The deadline: `504 { code: "timeout" }`.
8. Map, `cachePut` (a failure is logged and ignored), then reply 200 with `json()`, which sets
   `no-store`.

Only codes are ever logged: never a query, a coordinate or a token.

### 2.4 Tests (`supabase/tests`, stubbed `fetch`, no network)

**`places-handler.test.mjs`.** The harness is a recording `AppleStore`, plus a URL-routed fetch
stub that records each URL and `Authorization` header. The test key is a P-256 key generated with
WebCrypto and exported as PKCS#8 PEM.

| Test | Asserts |
|---|---|
| `unconfigured places answer 503 without reading the body or calling out` | `config = null`: 503 `maps_unconfigured`, `retryAfter` 21600, header set, `bodyUsed === false`, no reserve, no fetch. 401 still comes first without a JWT. |
| `bad requests cost nothing` | 400/413; 422 for: an unknown op; `q` of 1 and 101 scalars; `near` out of range or not finite; both `q` and `completion`; a completion to `/v1/etas`, `https://evil.test/v1/search`, `//evil.test/v1/search`, with `#`, or over 2000 characters; `to` empty or with 11 entries; mode `fly`; `departAt` not `Z` or 2 years out. Each with no reserve and no fetch. |
| `rate limits and unavailable accounts answer before Apple` | 429 (`retryAfter`, header), 403 and 500 with no fetch; `eta` reserves service `eta`, the others `places` |
| `the maps token is exchanged once and reused until shortly before it expires` | The first request GETs `/v1/token` with a JWT whose header is exactly `{alg:"ES256",kid,typ:"JWT"}` and claims exactly `{iss,iat,exp,scope:"server_api"}`, verified with the public key. A second request makes no exchange. At `expiresAt − 119` it exchanges again. API calls carry `Bearer <accessToken>`. |
| `a refused token is retried once, then reported as unconfigured` | An API 401 leads to one re-exchange and a retry. An exchange 401 gives 503 `maps_unconfigured` with `retryAfter` 3600. |
| `autocomplete maps Apple's suggestions` | the `resultTypeFilter`, `lang` and a 1-decimal `searchLocation` in the URL; `title`/`subtitle`; `place` (6 dp, `tz` "Europe/Madrid" for Barcelona) only with a location; non-`/v1/search` completions dropped; at most 8 |
| `geocode by text or by completion maps Apple's places` | `/v1/search?q=`; the completion path with `lang` replaced and `pageToken` removed; `id` → `mapsID`; the address lines without the name; at most 5; a bad `id` dropped |
| `eta keeps the order of the destinations` | `destinations` joined with `\|`; `transportType`; `departureDate`; matching by coordinates; unmatched → null; expected time, else static |
| `answers are cached for a day and shared` | A second identical request (any user) makes no Apple fetch but still reserves. The stored key has no query text and is the SHA-256 form. TTL 86400. `cacheGet` and `cachePut` throwing still give 200. |
| `apple's quota and failures` | 429 gives 503 `maps_unavailable` and puts the quota key, and the next request makes no fetch; 500 gives 502; a hang with `deadlineMs: 50` gives 504 |

**`timezone.test.mjs`:**
- `time zones come from coordinates`: London → `Europe/London`; Barcelona → `Europe/Madrid`; New
  York → `America/New_York`; Sydney → `Australia/Sydney`; Honolulu → `Pacific/Honolulu`; mid-Pacific
  (0, −150) → an `Etc/GMT+10` form.
- `isTimeZone` accepts and refuses per §1.1.
- `local midnights across DST`: `startOfLocalDay("2026-03-29","Europe/London")` is
  `2026-03-29T00:00:00Z`, and `("2026-10-25","Europe/London")` is `2026-10-24T23:00:00Z`.

**`apple-quota.test.mjs`** (PGlite, `scan-fixture.mjs`):
- `places 240 an hour and 1000 a day; eta and weather 120 and 600`, with `retry_after` checked as
  in `link-quota.test.mjs`;
- `limits are per account and per service`;
- `an unknown service is refused`, with 22023;
- `an inactive account gives account_unavailable`;
- `authenticated can't execute the reservation or the cache functions, or read the cache table`;
- `apple calls don't change the scan balance`;
- `cache entries expire, clamp their TTL and keep the first of a repeated key`;
- `a put prunes expired rows`;
- `a null value is a negative entry`;
- `deleting a user removes their usage rows`.

**`list-places.test.mjs`** (PGlite):
- `place CHECKs`: lat 90.0000001 and −91; lng 181; a name without coordinates; coordinates without
  a name; an address, maps ID or tz without a place; a 201-character name and a 501-character
  address; a maps ID with a space; tz `Europe/London/X/Y` and `../etc` are all refused. A full
  valid place and an all-null place are accepted.
- `the end is dropped without a start or before it`: on insert and update, and when `event_at`
  moves after it.
- `an older app's text edit drops the place`: a PATCH of `event_place` alone clears all six
  columns; a merge-duplicates upsert without `event_place` keeps them; a consistent PATCH of all
  seven keeps them.
- `viewers can't set a place and editors can`.

**`full-schema.test.mjs`:**
- "every RPC the app uses" (`:578-646`): add calls to `clearlist_reserve_apple_call`,
  `clearlist_apple_cache_get` and `clearlist_apple_cache_put` as service_role;
- "clients cannot attach triggers…" (`:453`) must still pass;
- the rollout-order test (`:175-185`) needs the ROLLOUT entry (§7).

---

## 3. Edge function `weather`

`POST /functions/v1/weather`. The body is at most 2048 bytes.

| File | Contents |
|---|---|
| `weather/index.ts` | The doc header, then `Deno.serve(createWeatherHandler(supabaseAppleStore(serviceAdapter), fetch, configured({ teamID: env("APPLE_TEAM_ID"), serviceID: env("WEATHERKIT_SERVICE_ID"), keyID: env("WEATHERKIT_KEY_ID"), privateKey: env("WEATHERKIT_PRIVATE_KEY") }), { ...DEFAULT_WEATHER_OPTIONS, typical: env("WEATHERKIT_TYPICAL") !== "off" }))` |
| `weather/handler.ts` | validation, op dispatch, assembly |
| `weather/weatherkit.ts` | `weatherToken(config, now)` with a module cache and `resetWeatherToken()`; `fetchForecast`; `fetchHistory`; `fetchAttribution`; `reduceDay`; `reduceHour` |
| `weather/typical.ts` | pure: `sampleDates`, `windows`, `typicalDay` |

`DEFAULT_WEATHER_OPTIONS = { deadlineMs: 10000, callTimeoutMs: 6000, historyConcurrency: 3, typical: true, now: () => Date.now() }`.
`WEATHERKIT_TYPICAL=off` is an optional kill switch for typical days. It needs no deploy, only a
secret change.

### 3.1 WeatherKit developer token

`signES256(header, claims, WEATHERKIT_PRIVATE_KEY)`:
- header **exactly** `{ "alg": "ES256", "kid": WEATHERKIT_KEY_ID, "id": APPLE_TEAM_ID + "." + WEATHERKIT_SERVICE_ID }`;
- claims **exactly** `{ "iss": APPLE_TEAM_ID, "iat": now, "exp": now + 3600, "sub": WEATHERKIT_SERVICE_ID }`.

Apple: "Ensure that the token contains only the claims listed." The token is cached in the module,
keyed `teamID:keyID:serviceID`, and reused while `now − iat < 50 min`, like `providerToken`
(`list-notify/apns.ts:35-41`). It's sent as `Authorization: Bearer <token>`. A 401 or 403 from
WeatherKit drops the cache, re-signs once and retries once. A second refusal gives
`503 weather_unconfigured` with `retryAfter: 3600`.

### 3.2 Ops

All coordinates are rounded with `round(v, 2)` (about 1.1 km) before they're used for anything: the
Apple request, the cache keys and the reply. The apps round too (§4.3), so no more precise position
leaves the phone for weather.

**days** (`op` may be omitted)

Request: `{ "op": "days", "lat": 41.39, "lng": 2.17, "from": "2026-11-20", "to": "2026-11-23", "tz": "Europe/Madrid", "lang": "en-GB" }`
- `from` and `to` are real dates in `yyyy-MM-dd`, with `from ≤ to ≤ from + 30` (31 days).
- `tz` is optional. When it's missing or fails `isTimeZone`, `timeZoneAt(lat, lng)` is used.
- `lang` is used for the attribution only.

`today` is `localDate(now, tz)`:
- days before `today` are dropped;
- `to < today` gives `{ days: [] }`;
- `from > today + 400` gives 422 `out_of_range`.

Reply 200:
```json
{ "tz": "Europe/Madrid",
  "days": [
    { "date": "2026-11-20", "kind": "forecast", "condition": "PartlyCloudy", "highC": 18.4, "lowC": 11.0, "precipChance": 20, "hours": true },
    { "date": "2026-12-02", "kind": "typical", "condition": "MostlyClear", "highC": 15.9, "lowC": 8.1, "precipChance": 33, "samples": 3 } ],
  "attribution": { "serviceName": "Apple Weather",
    "logoLight": "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_blk_en_3X_090122.png",
    "logoDark": "https://weatherkit.apple.com/assets/branding/en/Apple_Weather_wht_en_3X_090122.png",
    "legalURL": "https://weatherkit.apple.com/legal-attribution.html" },
  "expiresIn": 10800 }
```
- Days are in date order.
- A requested date with no data is simply absent.
- `hours` is true when the cached forecast has at least one hour on that local date.
- `samples` appears on typical days only.
- `expiresIn` is `max(60, 10800 − age of the forecast)`, or 10800 when no forecast was needed.

**hours**

Request: `{ "op": "hours", "lat", "lng", "date": "2026-11-20", "tz"?, "lang"? }`.

Reply 200:
```json
{ "tz": "Europe/Madrid", "date": "2026-11-20",
  "hours": [ { "time": "2026-11-20T08:00:00Z", "condition": "Rain", "tempC": 12.3, "precipChance": 60, "night": false } ],
  "attribution": { … } }
```
- It's served from the same cached forecast as `days`: a cache hit makes no extra Apple call.
- `hours` are those whose local date in `tz` is `date`, or `[]`.

### 3.3 Apple calls and mapping

**Forecast:** `GET https://weatherkit.apple.com/api/v1/weather/en/<lat2>/<lng2>?dataSets=forecastDaily,forecastHourly&timezone=<tz>`.
- There are no `dailyStart`/`hourlyStart` parameters. Daily then defaults to 10 days from today,
  and hourly to "24 hours or the length of the daily forecast, whichever is longer", which should
  be about 240 h (a smoke test).
- The language segment is fixed at `en`, because only codes are used, which maximises cache hits.

| Ours | WeatherKit (DayWeatherConditions / HourWeatherConditions) |
|---|---|
| `date` | `localDate(forecastStart, tz)` |
| `condition` | `conditionCode`, kept when it matches `^[A-Za-z]{1,40}$`, else `"Unknown"` |
| `highC`, `lowC` | `temperatureMax`, `temperatureMin`, at 1 decimal (°C) |
| `precipChance` | `round(clamp(precipitationChance, 0, 1) × 100)`. Hourly is documented as 0–1; daily is assumed the same (a smoke test). |
| `precipMM` (cache only) | `precipitationAmount` |
| hour `time`, `tempC`, `night` | `forecastStart`; `temperature` at 1 decimal; `daylight === false` |

A day with non-finite numbers is dropped.

The stored forecast is
`{ fetchedAt, days: [{d, c, hi, lo, p, mm}], hours: [{t, c, te, p, n}] }`, with `t` in epoch
seconds and at most 240 hours. Key `weather:v1:forecast:<lat2>,<lng2>:<tz>`, TTL **3 h**. It's one
entry per place, whatever the requested dates.

**Attribution:** `GET https://weatherkit.apple.com/attribution/<lang>` needs no token. On a non-200
reply, the call is retried with `en`.
- `logoLight` = `"https://weatherkit.apple.com" + body["logoLight@3x"]`, and `logoDark` comes from
  `logoDark@3x` the same way.
- `serviceName` defaults to `"Apple Weather"`.
- `legalURL` is the fixed `https://weatherkit.apple.com/legal-attribution.html`, which today
  redirects to developer.apple.com/weatherkit/data-source-attribution.
- The REST Attribution object has no legal URL field.
- A path that isn't `^/assets/branding/[!-~]+\.png$` is refused.
- Cache key `weather:v1:attribution:<lang>`, 7 days.
- If both fetches fail, the handler uses the constant above with the `en` paths seen on 7 November
  2026, so a forecast is never served without attribution.

### 3.4 Handler order and errors

The order is the same as `places` (§2.3), with these differences:
- unconfigured: `503 { error: "Weather isn't available yet.", code: "weather_unconfigured", retryAfter: 21600 }`;
- service `weather`;
- quota key `weather:v1:quota` and `503 weather_unavailable`;
- the overall deadline is 10 s.

Within it:
1. The L1 cache, then `cacheGet([forecastKey, quotaKey, attributionKey])`.
2. Fetch the forecast when it's missing and any requested date is at most `today + 9`, or the op is
   `hours`.
3. The forecast fails with 429: answer `503 weather_unavailable`. With 401/403: answer
   `weather_unconfigured`. Anything else: 502 `upstream_failed`.
4. `forecastDates` are the requested dates the forecast has. Every other requested date is a
   typical candidate.
5. With `typical` on, take the candidates' sample dates (§3.6), then `cacheGet` of the day keys.
6. Fetch the missing windows, at most 3 at a time, each within `callTimeoutMs`.
   - A failed or timed-out window just leaves its days out, and isn't cached.
   - A window that answers 200 but has no entry for a sample date caches that date as `null` (a
     negative entry) for 30 days.
7. `cachePut` everything new, then reply.

### 3.5 Caching: decision and justification

The cache is a **table plus an L1 map**, not memory alone:
- Supabase Edge isolates are short-lived and many. A per-isolate cache would miss most of the time,
  and wouldn't give typical days their 30-day life.
- One database round trip of a few milliseconds is cheap next to an Apple call (about 300 ms) and
  the quotas:
  - Maps allows 25,000 calls a day per team, shared with MapKit JS;
  - WeatherKit allows 500,000 a month.
- The table is shared, so one user's forecast for Barcelona serves everyone near there for 3 hours.
- Only Apple's public answers, rounded coordinates and query hashes are stored, with no user. The
  access tokens stay in memory only.

| Key | TTL |
|---|---|
| `places:v1:ac:<sha>`, `places:v1:geo:<sha>`, `places:v1:eta:<sha>` | 24 h |
| `places:v1:quota`, `weather:v1:quota` | Apple's `Retry-After`, else 1 h |
| `weather:v1:forecast:<lat2>,<lng2>:<tz>` | 3 h |
| `weather:v1:day:<lat2>,<lng2>:<tz>:<yyyy-MM-dd>` (historical sample) | 30 days, including `null` |
| `weather:v1:attribution:<lang>` | 7 days |

### 3.6 Typical days: what WeatherKit REST actually offers

What the docs show (checked 7 November 2026):
- The REST `DataSet` has only `currentWeather`, `forecastDaily`, `forecastHourly`,
  `forecastNextHour` and `weatherAlerts`.
- The "historical averages by month and day of year" (`dailyStatistics`) and "comparisons to
  historical averages" are listed for the **Swift framework on iOS 18+** only. The REST reference
  has no statistics endpoint.
- REST's `DayWeatherConditions` is documented as "the historical or forecasted weather conditions
  for a specified day", and `dailyStart`/`dailyEnd` are free date-times. So history is requested by
  putting `dailyStart`/`dailyEnd` in the past.
- Developer-forum reports from 2022-23 are mixed: empty arrays, ignored starts, and a 10-day limit
  per request, with a later post saying it works when both are given.
- The Swift docs date history from 1 August 2021.
- **This must be smoke-tested** (§7) before relying on it.

Design:
- **Sample dates** (`sampleDates(target, today)`): for k = 1…10, take the target's month and day in
  year `target.year − k` (29 February becomes 28 February in a common year). Keep the date if it's
  strictly before `today` and on or after `2021-08-01`, and stop at 3. A target 14 months out
  therefore samples the three years before this one, never a date still to come.
- **Windows** (`windows(dates)`): sort the unique sample dates and cut them into runs of at most 10
  consecutive days.
  - Each run is one call:
    `GET …/weather/en/<lat2>/<lng2>?dataSets=forecastDaily&timezone=<tz>&dailyStart=<startOfLocalDay(first)>&dailyEnd=<startOfLocalDay(last + 1)>`,
    with whole-second `Z` instants.
  - A 31-day range 30 or more days out costs at most 4 windows × 3 years = 12 calls, once per 30
    days per place.
- **Averaging** (`typicalDay(samples)`, which needs at least 2 samples; otherwise the day is
  omitted):
  - `highC` and `lowC` are the means of the samples' highs and lows, at 1 decimal;
  - `precipChance` is `round(100 × count(mm ≥ 1.0) / n)`, the share of wet days (WMO's 1 mm
    threshold): 0, 33, 67 or 100 with 3 samples;
  - `condition` is the most frequent code, and on a tie, the latest sample's;
  - `samples` is n.
- **Fallback when REST history doesn't work:**
  - The negative entries make the cost one failed window per place-year per 30 days.
  - Days beyond the forecast are then simply absent, and the strip shows the forecast days only.
  - Once the smoke test shows it's broken, set `WEATHERKIT_TYPICAL=off`.
  - There's no third-party climate source (owner decision 1). The alternative, iOS-only
    `dailyStatistics` on the device, would break "weather through the Edge function on both" and
    needs the WeatherKit capability, so it's rejected.

### 3.7 Condition table (one table for both platforms)

Clients map `condition` to a symbol and a name. iOS uses `UtilitiesWeather.swift`
`WeatherConditions.table`. Android uses `core/features-logic` `WeatherConditions`, through
`ClearlistIcons.forSymbol(sf)`. The SF names drive both platforms. Android's Material glyph per SF
name goes in `tools/generate_icons.py` `SYMBOLS`.

| Code | SF Symbol (multicolor) | Name | Material Symbol |
|---|---|---|---|
| Clear | `sun.max.fill` (night `moon.stars.fill`) | Clear | `sunny:fill` (night `clear_night`) |
| MostlyClear | `sun.max.fill` (night `cloud.moon.fill`) | Mostly Clear | `sunny:fill` (night `partly_cloudy_night`) |
| PartlyCloudy | `cloud.sun.fill` (night `cloud.moon.fill`) | Partly Cloudy | `partly_cloudy_day` |
| MostlyCloudy | `cloud.fill` | Mostly Cloudy | `cloud:fill` |
| Cloudy | `cloud.fill` | Cloudy | `cloud:fill` |
| Foggy | `cloud.fog.fill` | Foggy | `foggy` |
| Haze | `sun.haze.fill` | Haze | `mist` |
| Smoky | `smoke.fill` | Smoky | `mist` |
| BlowingDust | `sun.dust.fill` | Blowing Dust | `mist` |
| Breezy | `wind` | Breezy | `air` |
| Windy | `wind` | Windy | `air` |
| Drizzle | `cloud.drizzle.fill` | Drizzle | `rainy_light` |
| Rain | `cloud.rain.fill` | Rain | `rainy` |
| HeavyRain | `cloud.heavyrain.fill` | Heavy Rain | `rainy_heavy` |
| SunShowers | `cloud.sun.rain.fill` | Sun Showers | `rainy_light` |
| IsolatedThunderstorms | `cloud.sun.bolt.fill` | Isolated Thunderstorms | `thunderstorm` |
| ScatteredThunderstorms | `cloud.bolt.fill` | Scattered Thunderstorms | `thunderstorm` |
| Thunderstorms | `cloud.bolt.rain.fill` | Thunderstorms | `thunderstorm` |
| StrongStorms | `cloud.bolt.rain.fill` | Strong Storms | `thunderstorm` |
| Frigid | `thermometer.snowflake` | Frigid | `severe_cold` |
| Hot | `thermometer.sun.fill` | Hot | `emergency_heat` |
| Hail | `cloud.hail.fill` | Hail | `weather_hail` |
| Flurries | `cloud.snow.fill` | Flurries | `weather_snowy` |
| SunFlurries | `sun.snow.fill` | Sun Flurries | `sunny_snowing` |
| Snow | `cloud.snow.fill` | Snow | `weather_snowy` |
| HeavySnow | `cloud.snow.fill` | Heavy Snow | `weather_snowy` |
| Sleet | `cloud.sleet.fill` | Sleet | `rainy_snow` |
| WintryMix | `cloud.sleet.fill` | Wintry Mix | `weather_mix` |
| FreezingDrizzle | `cloud.sleet.fill` | Freezing Drizzle | `rainy_snow` |
| FreezingRain | `cloud.sleet.fill` | Freezing Rain | `rainy_snow` |
| BlowingSnow | `wind.snow` | Blowing Snow | `snowing` |
| Blizzard | `wind.snow` | Blizzard | `snowing` |
| Hurricane | `hurricane` | Hurricane | `cyclone` |
| TropicalStorm | `tropicalstorm` | Tropical Storm | `storm` |
| *(anything else, including `Unknown`)* | `cloud.sun.fill` | Changeable | `partly_cloudy_day` |

Rain chance uses `drop.fill`, mapped to `water_drop:fill`.

These are the 34 cases of WeatherKit's `WeatherCondition` (developer.apple.com, 7 November 2026),
written in REST's PascalCase. Night variants apply to hourly rows with `night: true` only. If a
Material name is missing from the pinned 0.48.2 package, choose its nearest glyph and note it in
the generator's comment.

---

## 4. iOS client and UI

### 4.1 Event sheet (`ViewsListEventSheet.swift`)

New state (`:218-221`):
- `@State private var hasEnd = false`
- `@State private var endDate = Date()`
- `@State private var pickedPlace: Place?`
- `@State private var showPlaceSearch = false`

In `onAppear` (`:282-286`):
- `hasEnd = list.effectiveEventEnd != nil`;
- `endDate = list.effectiveEventEnd ?? EventRange.defaultEnd(start: date, tripLike: EventRange.isTripLike(list))`;
- `pickedPlace = list.effectivePlace`.

**When** (`:232-238`). After `DatePicker("Starts", …)`, while `hasDate`:
```swift
Toggle("End Date", isOn: $hasEnd).accessibilityIdentifier("event-end-toggle")
if hasEnd {
    DatePicker("Ends", selection: $endDate, in: date...).accessibilityIdentifier("event-ends")
}
```
- `.onChange(of: date)`: `if endDate < date { endDate = date }`.
- `.onChange(of: hasEnd)`: turning it on with `endDate < date` resets it to `defaultEnd`.

**Where** (`:240-249`):

| State | Rows |
|---|---|
| Structured place (`pickedPlace != nil`) | A `Button { showPlaceSearch = true }` (disabled for viewers) whose label is an `HStack` of `Image(systemName: "mappin.and.ellipse")` and a `VStack(alignment: .leading)` holding `Text(place.name)` (body) and `Text(address)` (`.app(.footnote)`, secondary, 2 lines, when set). It has `.accessibilityHint("Changes the place")` and id `event-place`. Then "Open in Maps" (existing label), which opens `https://maps.apple.com/?ll=<lat>,<lng>&q=<name, percent-encoded>`. Then, editable only, `Button("Remove Place", role: .destructive) { pickedPlace = nil; place = "" }` with id `event-place-remove`. |
| No structured place | The existing `TextField("Place or address", text: $place)`, now with id `event-place-field`. Then, editable only, `Button { showPlaceSearch = true } label: { Label("Find on Map", systemImage: "magnifyingglass") }` with id `event-place-search`. Then the existing text-query "Open in Maps". |

`.navigationDestination(isPresented: $showPlaceSearch) { PlaceSearchView(initialQuery: pickedPlace?.name ?? place) { picked in pickedPlace = picked; place = picked.name; showPlaceSearch = false } }`.
So a legacy text is the search's first query, which is how an old place gets "upgraded". It never
happens automatically.

**`save()`** (`:328-337`) becomes:
```swift
let newDate = hasDate ? date : nil
let newEnd = newDate.flatMap { start in hasEnd ? max(endDate, start) : nil }
let newPlace = ServerBounds.place(pickedPlace)
let newText = newPlace?.name ?? (trimmed.isEmpty ? nil : ServerBounds.text(trimmed, limit: ServerBounds.displayNameLength))
guard newDate != list.eventDate || newEnd != list.eventEndDate || newText != list.eventPlace || newPlace != list.place else { return }
list.eventDate = newDate; list.eventEndDate = newEnd; list.eventPlace = newText; list.place = newPlace
list.markAsUpdated()
```
- "Remove Event Details" (`:255-264`) also sets `hasEnd = false` and `pickedPlace = nil`. Its
  condition becomes `list.eventDate != nil || list.eventPlace != nil || list.place != nil`.
- Done saves, and a drag closes unsaved, as today.

**`EventText.range(_ start: Date, _ end: Date?, locale:timeZone:)`** (next to `when`, `:52-59`):
- with no end, it's `when(start)`;
- on the same local day, it's `when(start) + "–" + end.formatted(hour().minute())`, for example
  "Sat 25 Oct, 19:00–23:00";
- otherwise, it's `when(start) + " – " + end.formatted(weekday(.abbreviated).day().month(.abbreviated))`,
  for example "Fri 20 Nov, 09:00 – Mon 23 Nov".

`ListEventCard` (`:174-177`) shows `EventText.range(date, list.effectiveEventEnd)`. The card
keeps showing `eventPlace`, which is the place's name. M3 is replacing the countdown in the same
card: change only the date `Text`.

### 4.2 Place search (`ServicesPlaceSearch.swift`, `ViewsPlaceSearchView.swift`)

These files `import MapKit`, never UIKit. MapKit exists on macOS, so they need no guards.

```swift
@MainActor @Observable final class PlaceSearch: NSObject, MKLocalSearchCompleterDelegate {
    struct Suggestion: Identifiable, Equatable { let id: Int; let title: String; let subtitle: String }
    private(set) var suggestions: [Suggestion] = []
    private(set) var failed = false
    var query = "" { didSet { update() } }   // trims; under 2 characters clears results; else completer.queryFragment = trimmed
    // completer.resultTypes = [.address, .pointOfInterest]; completions kept alongside, first 8 shown.
    func resolve(_ suggestion: Suggestion) async -> Place?   // MKLocalSearch(request: .init(completion:)).start(), first mapItem
    nonisolated static func place(from item: MKMapItem, title: String, subtitle: String) -> Place?
}
```

`place(from:)` maps an `MKMapItem` to a Place:
- `name` is `item.name ?? title`;
- `address` is `item.address?.shortAddress ?? subtitle`;
- the coordinates come from `item.location.coordinate`;
- `appleMapsID` is `item.identifier?.rawValue`;
- `timeZoneID` is `item.timeZone?.identifier`.

Then it's passed through `ServerBounds.place`. These are the iOS 26 APIs, and the target is iOS
26.2. If one has been renamed, use its documented replacement. MapKit gives the real IANA zone, so
iOS never needs the server's lookup.

There's no debounce on iPhone: `MKLocalSearchCompleter` throttles itself, and it's free and on the
device. There are no network calls to our server.

`PlaceSearchView`:
- a `List` of results, each a `Button` with `Text(title)` (body) and `Text(subtitle)`
  (footnote, secondary), ids `place-result-0`, `place-result-1` and so on;
- `.searchable(text: $search.query, placement: .navigationBarDrawer(displayMode: .always), prompt: "Search for a place")`,
  where the placement is guarded with `#if canImport(UIKit)` and is `.automatic` otherwise, and the
  field's id is `place-search-field`;
- `.navigationTitle("Find a Place")`.

| State | Shows |
|---|---|
| Query under 2 characters | nothing |
| No results | `Text("No places found")`, id `place-search-empty` |
| Completer error | `Text("Place search isn't available right now.")`, id `place-search-error` |
| Resolving a tap | the rows disabled and a `ProgressView()` (id `place-search-progress`) in the toolbar |
| Resolve returns nil | the footer `Text("Couldn't find that place. Try another.")`, id `place-search-error` |

### 4.3 Weather client (`ServicesWeatherService.swift`, `UtilitiesWeather.swift`)

**`UtilitiesWeather.swift`:**
- `enum WeatherConditions { static let table: [String: (symbol: String, nightSymbol: String?, name: String)]; static func symbol(_ code: String, night: Bool = false) -> String; static func name(_ code: String) -> String }`,
  holding the §3.7 table. Unknown codes give the "Changeable" row.
- `enum TemperatureUnit: String, CaseIterable, Identifiable { case auto, celsius, fahrenheit }`:
  - `label` is "Automatic", "Celsius (°C)" or "Fahrenheit (°F)";
  - `static func from(_ raw: String)`: an unknown value gives `.auto`;
  - `resolved(locale: Locale = .current) -> Bool`, true for Fahrenheit. `.auto` uses
    `UnitTemperature(forLocale: locale, usage: .weather) == .fahrenheit`, which also follows
    Settings ▸ General ▸ Language & Region ▸ Temperature. If that initializer isn't available, use
    `locale.measurementSystem == .us`.
- `enum TemperatureText { static func degrees(_ celsius: Double, fahrenheit: Bool) -> String }`
  gives `"18°"`. Fahrenheit is `c × 9 / 5 + 32`. Both are rounded half away from zero, as
  `Int(x.rounded())` does; Android uses `sign(x) * floor(abs(x) + 0.5)`. The whole number is
  formatted in the reader's locale (iOS `Int.formatted()`, Android
  `NumberFormat.getIntegerInstance(locale)`), so Arabic digits follow the locale, then `°` is
  added. Vectors in en_GB: 2.5 → "3°"; −2.5 → "-3°"; 21.04 → "21°"; 37.0 °C → "99°" in
  Fahrenheit.
- `enum WeatherText`:
  - `dayLabel(day, placeTZ, fahrenheit) -> String`: the accessibility label (§4.4);
  - `longDate("yyyy-MM-dd") -> String`: `weekday(.wide).day().month(.wide)` in the reader's
    locale, for example "Saturday 21 November";
  - `shortDay(...) -> String`: "Sat 21".

**`ServicesWeatherService.swift`:**
- Types:
  - `WeatherDay: Codable, Equatable, Identifiable`, with `id` = `date`, `isTypical`, and optional
    `hours` and `samples`;
  - `WeatherHour`, with `time: Date`;
  - `WeatherAttribution`;
  - `WeatherForecast`, holding `tz`, `days`, `attribution` and `expiresIn`;
  - `enum WeatherOutcome { case forecast(WeatherForecast), hours([WeatherHour], WeatherAttribution), unavailable(TimeInterval), retryAfter(TimeInterval), failed, offline }`.
- `enum WeatherReplies { static func days(status:data:) -> WeatherOutcome; static func hours(status:data:) -> WeatherOutcome }`:
  - 200 is validated as follows:
    - a `date` must match `yyyy-MM-dd`;
    - `kind` must be `forecast` or `typical`, else the day is dropped;
    - temperatures must be finite and in −90…70;
    - `precipChance` must be in 0…100;
    - every attribution URL must start with `https://weatherkit.apple.com/`, or the reply is
      `.failed`: no attribution, no weather.
  - **503** (any code) gives `.unavailable(clamp(retryAfter ?? 21600, 3600...86400))`.
  - 429 gives `.retryAfter(max(n, 60))`.
  - Anything else gives `.failed`.
- `struct WeatherRequest: Hashable, Sendable`:
  - fields `latitude`, `longitude` (both already `round(v, 2)`), `timeZoneID?`, `from` and `to`;
  - `body` and `cacheKey`;
  - `static func trip(place: Place, start: Date, end: Date?, now: Date = .now) -> WeatherRequest?`:
    - the zone is `place.timeZone`, and `today` is today's local date there;
    - the days are `EventRange.days(start, end, zone)`, with dates before `today` dropped and at
      most 31 kept;
    - nil when no days remain or when the first is more than 365 days ahead;
  - `static func forList(_ list: ClearList, now:) -> WeatherRequest?` uses `effectivePlace`,
    `eventDate` and `effectiveEventEnd`. M5 calls `trip` for stops.
- `@MainActor @Observable final class WeatherStore`:
  - `static let shared`;
  - `init(fetch: @escaping (String, [String: Any]) async throws -> (status: Int, data: Data), isSignedIn: @escaping () -> Bool, directory: URL?, defaults: UserDefaults, now: @escaping () -> Date, markFetch: @escaping (URL) async -> Data?)`.

  | Member | Behaviour |
  |---|---|
  | `isAvailable` | `now < defaults.double(forKey: "clearlist.weather.unavailableUntil")` is false. Device state, not a setting; it isn't cleared on sign-out. |
  | `forecast(_ r) -> WeatherForecast?` | The in-memory reply, with days before today removed. It's returned while its age is under 48 h; older is nil. |
  | `load(_ r) async` | Does nothing when signed out, when the gate is closed, within backoff, or when a reply is fresh (age < `expiresIn`). A disk entry is read first. Loads for the same key are de-duplicated. `fetch("weather", r.body)` runs, and its outcome sets: `.forecast`, which is stored and written to disk; `.unavailable(t)`, which closes the gate until `now + t`; `.retryAfter(n)`, a backoff of n; `.failed`, a 5 min backoff; a throw, which is `.offline`, a 5 min backoff. |
  | `hours(_ r, date:) async -> [WeatherHour]?` | `op: "hours"`, cached in memory for 3 h, with the same gates |
  | `mark(_ a: WeatherAttribution, dark: Bool) -> Data?` / `loadMark` | `markFetch` of `logoLight`/`logoDark`. The URL must start with `https://weatherkit.apple.com/assets/branding/`. The loader is an ephemeral `URLSession` with no redirects followed (M1's `PublicRedirectGuard` pattern, refusing every redirect), 15 s, a 200 `image/png` reply, at most 256 KiB. Marks are cached as `Caches/weather/mark-<sha256(url)>.png` and refreshed after 30 days. |

  - The disk cache is `Caches/weather/<sha256(cacheKey)>.json`, holding
    `{"v":1,"key","fetchedAt","forecast"}`. At most 100 files; the oldest by `fetchedAt` are
    pruned. It's never synced or backed up.
  - `shared` wires `fetch` to the new `SupabaseManager.weather(_ body:)`, which is
    `edgeFunction("weather", body: body, timeout: 15)` next to `notifyList` (`:805-810`).
    `isSignedIn` is `SupabaseManager.shared.isAuthenticated`.
  - There's no iOS `places` method: iPhone uses MapKit, and M6 uses `MKDirections`.

  So weather needs an account. Signed out, the strip is simply absent.

- `enum WeatherStripContent { static func days(forecast: WeatherForecast?, hasMark: Bool, today: String) -> [WeatherDay]? }`:
  nil (hidden) unless the forecast exists, the mark has loaded, and at least one day ≥ today
  remains. A pure function, which the tests pin.

### 4.4 Weather strip, attribution and day sheet (`ViewsWeatherStrip.swift`)

**Which lists:** every list where `WeatherRequest.forList(list) != nil`. The plan's set (packing
lists; Holiday, Travel and Camping; trips; any list whose event has a place) comes down to "has an
effective place and a start", because every list has the event sheet. `isTripLike` only changes
the end's default (§4.1) and turns on packing suggestions (§4.6).

**Placement:** in `detailScreen` (`ViewsListDetailView.swift:357`), right after the
`ListEventCard` block (`:382-384`):
```swift
if let request = WeatherRequest.forList(list) {
    WeatherStrip(request: request, placeName: list.effectivePlace?.name ?? "", accentColor: accentColor) { weatherDay = $0 }
        .transition(.opacity)
}
```
Add `@State private var weatherDay: WeatherDay?` and
`.sheet(item: $weatherDay) { WeatherDaySheet(day: $0, request: …, placeName: …) }` next to the
event sheet (`:295`).

**`WeatherStrip`:**
- `@AppStorage("clearlist.temperatureUnit") private var temperatureUnitRaw = "auto"`.
- `.task(id: request) { await WeatherStore.shared.load(request) }`, and then the mark load.
- It renders only when `WeatherStripContent.days(...)` is non-nil. It has no spinner, no
  placeholder and no error. Loading, signed out, unconfigured, rate-limited, offline with no cache,
  no days and no mark are all **hidden**.
- Layout: a `VStack(alignment: .leading, spacing: 6)` holding:
  - a `ScrollView(.horizontal, showsIndicators: false) { HStack(spacing: 8) { ForEach(days) { WeatherChip } } .padding(.horizontal, 16) }`,
    with `.accessibilityElement(children: .contain)`,
    `.accessibilityLabel("Weather for \(placeName)")` and id `weather-strip`;
  - `WeatherAttributionRow`;
  - then `.padding(.top, 8)`.

**`WeatherChip`** is a `Button` (plain style). Its label is a `VStack(spacing: 4)`:
1. `Text(WeatherText.shortDay(...))`, 12 pt semibold, secondary;
2. `Image(systemName: WeatherConditions.symbol(day.condition)).symbolRenderingMode(.multicolor).font(.app(size: 22))`;
3. `Text("\(TemperatureText.degrees(day.highC, f)) / \(TemperatureText.degrees(day.lowC, f))")`,
   13 pt semibold, with `.monospacedDigit()`;
4. when `precipChance >= 10`, an `HStack(spacing: 2) { Image(systemName: "drop.fill").font(.app(size: 9)); Text("\(p)%") }`
   in 11 pt, with `.foregroundStyle(.blue)`. Otherwise `Color.clear` at the same height, so the
   chips line up;
5. when typical, `Text("Typical")` in 10 pt medium, padded 6 by 2, on `Capsule()` filled with
   `Color.systemFill`.

The chip's styling:
- `.frame(minWidth: 64)` and `.padding(8)`;
- `.background(accentColor.opacity(0.10), in: RoundedRectangle(cornerRadius: 12, style: .continuous))`,
  which is the event card's fill (`ViewsListEventSheet.swift:197`);
- `.fixedSize()`, so Dynamic Type grows the chip and the strip scrolls.

Its accessibility:
- `.accessibilityElement(children: .ignore)`;
- the label `WeatherText.dayLabel`: "Saturday 21 November, Partly Cloudy, high 18°, low 11°", plus
  ", 40% chance of rain" when ≥ 10, plus ", typical for this time of year" when typical;
- `.accessibilityHint("Shows the day's weather")` and the `.isButton` trait;
- id `weather-day-<yyyy-MM-dd>`.

**`WeatherAttributionRow`** (Apple: "clearly display the Apple Weather trademark … as well as the
legal link"):
- It's a `Button` that opens `legalURL` in M1's `linkPresenter` (SFSafariViewController).
- Its label is an `HStack(spacing: 6)`: the mark, an `Image` decoded from the cached PNG (dark
  variant in dark appearance) with `.resizable().scaledToFit().frame(height: 14)`, then
  `Text("Other data sources")` in 11 pt, secondary and underlined.
- `.accessibilityElement(children: .ignore)`,
  `.accessibilityLabel("\(attribution.serviceName). Other data sources")`, the `.isLink` trait and
  id `weather-attribution`.
- `.padding(.horizontal, 16)`.

Decision: **no mark, no strip.** The mark is Apple's own asset from the attribution endpoint,
loaded once and cached for 30 days, and the same rule holds on Android. There's no static copy in
the bundle and no U+F8FF Apple-logo glyph: the glyph doesn't render on Android, and Apple's current
asset is the mark the guideline names.

**`WeatherDaySheet`:**
- `NavigationStack { List { … } }` with `.navigationTitle(WeatherText.longDate(day.date))`, a
  "Done" confirmation button (existing `BarButton`), `.presentationDetents([.medium, .large])` and
  id `weather-day-sheet`.
- **Header section:**
  - the symbol at 44 pt in multicolor;
  - the condition name (title3 semibold);
  - `Text("High \(hi) · Low \(lo)")`;
  - when ≥ 10, `Text("\(p)% chance of rain")`;
  - when typical, `Text("Typical for this time of year, from the same dates in the last \(samples) years.")`
    in footnote, secondary.
- **Hourly** (`Section("Hourly")`), on forecast days only:
  - `.task { hours = await WeatherStore.shared.hours(request, date: day.date) }`;
  - each row is an `HStack`: the time (`HH:mm`, or the locale's, in `request` zone), the symbol
    (night-aware), `Spacer`, the temperature and the rain % when ≥ 10. Ids are
    `weather-hour-<HH>`.
  - When the day has `hours != true`, or the hours come back empty, the row is
    `Text("Hourly forecast isn't available for this day yet.")`.
- **Attribution row** last.

### 4.5 Temperature setting (`ViewsSettingsView.swift`)

Add `@AppStorage("clearlist.temperatureUnit") private var temperatureUnitRaw = "auto"` next to
`:83`. In `travelSection` (`:701-733`), after "Scan Calendar Now":
```swift
Picker(selection: $temperatureUnitRaw) {
    ForEach(TemperatureUnit.allCases) { Text($0.label).tag($0.rawValue) }
} label: { Label("Temperature", systemImage: "thermometer.medium") }
.accessibilityIdentifier("temperature-unit")
```
- Key `clearlist.temperatureUnit`; values `auto` (the default), `celsius` and `fahrenheit`;
  anything unknown reads as `auto`.
- It's stored like every setting: local and restored with the device (M2 design §4).
- The Travel footer is unchanged.

### 4.6 Packing suggestions use the real forecast

Today, weather drives two things:
- `PackingListGenerator.items(days:weather:tripType:)` (`ServicesPackingListGenerator.swift:50-60`).
  It's called only when generating a list from a `DetectedTrip`: Home's trip card, a shared booking
  and Siri. Its weather category is guessed from the destination text or the month
  (`ServicesTravelParsing.swift:211-223`).
- The quick-add chips of a packing list. Their "Seasonal" group is month-based
  (`ServicesSuggestionBankService.swift:99-108`, `:372-381`).

In M4:
- **`PackingWeather`** (new file `ServicesPackingWeather.swift`):
  - `static func category(for days: [WeatherDay]) -> WeatherCategory?`: nil when there are no days.
    Otherwise it uses the mean of the days' `highC`, forecast and typical alike: ≥ 30 °C
    `.tropical`, ≥ 20 `.warm`, ≥ 10 `.mild`, ≥ 0 `.cold`, else `.arctic`.
  - `static func isRainy(_ days: [WeatherDay]) -> Bool`: any day with `precipChance >= 50`.
  - `static func suggestions(listType: ListType, days: [WeatherDay]?) -> [SuggestionBankItem]?`:
    nil unless `listType == .packing` and a category exists. Otherwise it's
    `PackingListGenerator.weatherItems(for: category)` names, plus `["Umbrella", "Waterproof Jacket"]`
    when rainy, de-duplicated. Each is
    `SuggestionBankItem(catalogName:, subcategory: "For the Weather", isSeasonal: true)`.
- `PackingListGenerator.weatherItems(for:)` (`:134`) changes from `private` to internal.
- `SuggestionBankService.chips(...)` (`:67`) and `allItems(...)` (`:125`) gain
  `seasonalOverride: [SuggestionBankItem]? = nil`. When it's non-nil, it replaces the month's
  seasonal items: step 3 in `chips`, and the group in `allItems` under the subcategory "For the
  Weather". Every other caller is unchanged.
- In `ListDetailView`, move the chip build out of `.task` (`:479-500`) into
  `private func rebuildChips(override:)`. Call it from `.task` with
  `PackingWeather.suggestions(listType:, days: WeatherStore.shared.forecast(request)?.days)`, and
  again from `.onChange(of: override?.map(\.name))`.
- The "More" sheet's `allItems` call (`ViewsComponentsQuickAddChips.swift:248-249`) receives the
  same override.
- Generated lists (`PackingListGenerator.generate`) are unchanged: a `DetectedTrip` has no
  coordinates. Once the user picks the list's place, its chips follow the forecast.

### 4.7 New iOS strings and identifiers (verbatim; Android copies them)

| iOS text | Where | Android name (module) |
|---|---|---|
| `End Date` / `Ends` | event sheet | `event_end_date` / `event_ends` (listdetail) |
| `Find on Map` / `Remove Place` | event sheet | `event_find_on_map` / `event_remove_place` |
| `Changes the place` | place row hint | `event_place_hint` = `change the place` (the `event_card_hint` precedent, `EventSourcesTest.kt:47-48`) |
| `Find a Place` / `Search for a place` | place search | `place_search_title` / `place_search_prompt` |
| `No places found` | place search | `place_search_empty` |
| `Place search isn't available right now.` | place search | `place_search_unavailable` |
| `Couldn't find that place. Try another.` | place search | `place_search_failed` |
| `Weather for \(placeName)` | strip label | `weather_strip_label` = `Weather for %1$s` |
| `Typical` | chip badge | `weather_typical` |
| `high \(t)` / `low \(t)` | chip label parts | `weather_day_high` = `high %1$s` / `weather_day_low` = `low %1$s` |
| `\(p)% chance of rain` | chip label part; day sheet | `weather_day_rain` = `%1$d%% chance of rain` |
| `typical for this time of year` | chip label part | `weather_day_typical` |
| `Shows the day's weather` | chip hint | `weather_day_hint` = `show the day's weather` |
| `Other data sources` | attribution | `weather_other_sources` |
| `High \(hi) · Low \(lo)` | day sheet | `weather_high_low` = `High %1$s · Low %2$s` |
| `Hourly` | day sheet | `weather_hourly` |
| `Hourly forecast isn't available for this day yet.` | day sheet | `weather_hourly_unavailable` |
| `Typical for this time of year, from the same dates in the last \(n) years.` | day sheet | `weather_typical_detail` = `…last %1$d years.` |
| the 34 names in §3.7, and `Changeable` | conditions | `weather_condition_<snake_code>` (for example `weather_condition_partly_cloudy`), plus `weather_condition_changeable` |
| `Temperature` / `Automatic` / `Celsius (°C)` / `Fahrenheit (°F)` | Settings | `settings_temperature` / `settings_temperature_automatic` / `settings_temperature_celsius` / `settings_temperature_fahrenheit` (settings) |

Not translatable resources:
- `Apple Weather` is the attribution's fallback service name: Android `weather_service_name`
  (`translatable="false"`).
- `For the Weather` is a suggestion subcategory, like `Seasonal`. It's a data literal in
  `core/features-logic`, not a resource.

The chip label joins its parts with `", "`.

Identifiers (Android testTags are identical): `event-end-toggle`, `event-ends`, `event-place`,
`event-place-field`, `event-place-search`, `event-place-remove`, `place-search-field`,
`place-result-<n>`, `place-search-empty`, `place-search-error`, `place-search-progress`,
`weather-strip`, `weather-day-<yyyy-MM-dd>`, `weather-attribution`, `weather-day-sheet`,
`weather-hour-<HH>`, `temperature-unit`.

---

## 5. Android port

| iOS | Android |
|---|---|
| `Place`, `ServerBounds.place/coordinate/eventEnd` | `core/model` `Place.kt`; `core/common` `ServerBounds.kt` (code-point checks, no regex) |
| list fields, `effectivePlace`, `EventRange` | §1.3; `core/features-logic` `EventDetails.kt` |
| `SyncedListMetadata`, `RemoteList`, fitting | §1.6 (`core/sync`) |
| Event sheet When/Where, `save()` | `feature/listdetail` `EventSheet.kt`. `EventForm` (`EventDetails.kt:15-66`) gains `hasEnd`, `end: Instant` and `structured: Place?`, with `withStart(...)` clamping the end and `changes(list)` returning `EventDetails(date, end, placeText, place)` (`:69-72`). In the sheet, `eventSections` (`:204-264`) gains the "End Date" `FormToggleRow` and an "Ends" row, a copy of `StartsRow` (`:271-306`) that uses `EventDateDialog`/`EventTimeDialog` with a minimum of the start. `PlaceRow` (`:396-421`) keeps the text field (tag `event-place-field`), and a structured-place row (tag `event-place`) is added. `rememberSaveable` holds the Place through a `listSaver`. `ListRepository.setEvent` (`ListRepository.kt:136-142`) becomes `setEvent(list, date, end, placeText, place)`. `ListDetailViewModel.saveEvent` (`:811-815`) passes them. |
| "Open in Maps" | `openMaps` (`EventSheet.kt:554-565`) gains `openMaps(place: Place)`: `geo:<lat>,<lng>?q=<lat>,<lng>(<name>)`, falling back to `https://www.google.com/maps/search/?api=1&query=<lat>,<lng>` |
| `PlaceSearchView` (MapKit) | `feature/listdetail` `PlaceSearchPage.kt`, shown **inside** the Event sheet in place of its form, with a back chevron in the `SheetBar`, as iOS pushes. It has the same strings, states and tags. The search field focuses on open. |
| `MKLocalSearchCompleter` | `core/data` `PlaceSearch.kt`: `class PlaceSearch(scope, fetch: suspend (JsonObject) -> HttpResponse, isSignedIn, gate: ServiceGate, clock)`. **Debounce:** the query `StateFlow` → `debounce(350)` → `distinctUntilChanged` → `mapLatest`. `mapLatest` cancels a request in flight, so only the last pause is sent. Fewer than 2 graphemes or more than 100 give no request. An in-memory LRU holds 50 queries for 10 minutes, so backspacing doesn't re-ask. `resolve(suggestion)` uses `place` when present, else `geocode {completion}`'s first result. A Find on Map started with legacy text runs that text as its first query, after the debounce. |
| (none: iOS uses MapKit) | `core/network` `SupabaseRpc.places(body)` and `weather(body)` (`edgeFunction`, `SupabaseRpc.kt:202-213`; `PLACES_TIMEOUT = 12.seconds`, `WEATHER_TIMEOUT = 15.seconds`, next to `:215`). `PlacesReply.kt` and `WeatherReply.kt` hold the `@Serializable` DTOs and the `outcome(status, body)` mapping of §4.3. |
| `WeatherConditions`, `TemperatureUnit`, `TemperatureText`, `WeatherText`, `WeatherRequest`, `WeatherStripContent`, `PackingWeather` | `core/features-logic` `Weather.kt`. `TemperatureUnit` (with `raw` and `fromRaw`) is in `core/model`, next to `CrossOutGesture`. Fahrenheit is resolved in `core/platform` `TemperaturePreference.prefersFahrenheit(locale)`, as `LocalePreferences.getTemperatureUnit(locale) == LocalePreferences.TemperatureUnit.FAHRENHEIT` (androidx.core 1.19.1, already in the catalogue). It follows Android 14's regional preference, as iOS follows its setting. Kelvin counts as Celsius. |
| `WeatherStore` | `core/data` `WeatherStore.kt`, with `forecasts: StateFlow<Map<String, WeatherForecast>>`, `marks: StateFlow<Map<String, ByteArray>>`, `load(request)`, `hours(request, date)` and the same backoffs, freshness and 48 h staleness. Its disk cache is JSON files in `context.cacheDir/weather/` (the same format, SHA-256 names, 100 files). The mark comes from `core/network` `WeatherMarkFetcher`: OkHttp, no redirects, an exact-prefix allow-list, 200 `image/png`, ≤ 256 KiB. |
| the unavailable gate (`clearlist.weather.unavailableUntil`) | `core/data` `ServiceGate(prefs, key, clock)`, in the device-only preference file. It's **not** an `AppSetting` and is never backed up. Its keys are `WeatherStore.GATE_KEY = "clearlist.weather.unavailableUntil"` and `PlaceSearch.GATE_KEY = "clearlist.places.unavailableUntil"`. `IosSettingsSourcesTest.keptElsewhere` (`:32-49`) gains `WeatherStore.GATE_KEY to "WeatherStore gate"`; the places key never appears on iOS, so that test doesn't see it. The first 503 closes the gate for its `retryAfter`, clamped to 1 h…24 h. While it's closed, no request is made: **"Find on Map" is hidden** for places, and so is the strip for weather. This is how "hidden when unconfigured" is cached without hammering a 503. |
| `WeatherStrip`, `WeatherChip`, `WeatherAttributionRow` | `feature/listdetail` `WeatherStrip.kt`, under `EventCard` in `ListDetailScreen.kt:571`. A `LazyRow`, `contentPadding` 16 dp, 8 dp spacing; chip metrics from §4.4; `testTag`s and semantics (`contentDescription` = `WeatherText.dayLabel`, `Role.Button`, the hint as `onClickLabel`). The mark is an `ImageBitmap` from `BitmapFactory.decodeByteArray`, 14 dp tall. The legal link opens through M1's `Context.openLink`. |
| `WeatherDaySheet` | `feature/listdetail` `WeatherDaySheet.kt`, a design-system sheet with medium and large detents |
| Settings Temperature | `AppSettings.kt`, after `TRAVEL_DETECTION_ENABLED` (`:134`) and after it in `ALL` (`:185-211`): `public val TEMPERATURE_UNIT: AppSetting<TemperatureUnit> = choice("clearlist.temperatureUnit", TemperatureUnit.AUTO, TemperatureUnit::fromRaw) { it.raw }`. `SettingsSections.kt` `travelSection` (`:418-449`) gains a `TemperaturePicker` row (copying `ListTypePicker`, tag `temperature-unit`, symbol `thermometer.medium`). `SettingsViewModel` gets the state and setter as M2 §4 describes. `IosSettingsSourcesTest`'s `@AppStorage` count (`:111`) goes up by one. |
| `PackingWeather`, chip override | `PackingListGenerator.weatherItems` (`Travel.kt:650`) becomes `internal`. `SuggestionBank.chips` (`core/catalog/…/SuggestionBank.kt:58-89`) and `allItems` (`:91-105`) gain `seasonalOverride: List<SuggestionBankItem>? = null`. `AddPanel.kt:78` passes it from `ListDetailState.weatherOverride`. |
| icons | Add every §3.7 SF name, plus `drop.fill` and `thermometer.medium`, to `tools/generate_icons.py` `SYMBOLS`, then regenerate (`SfSymbolDrawables.kt`, `res/drawable/ic_sym_*.xml`). This needs the pinned Material Symbols 0.48.2 npm tarball, as the script's docstring says. `ClearlistIconsTest`'s count (`:67`, 217) goes up accordingly. |

**DI:** a new `app/di/WeatherModule.kt` provides these as `@Singleton`s, in the pattern of M1's
`LinkPreviewModule`:
- `WeatherStore`, with the `@ApplicationScope` scope (`CoroutinesModule.kt`),
  `context.cacheDir.resolve("weather")`, `fetch = { rpc.weather(it) }`, `isSignedIn` from the
  `AuthClient`, a `ServiceGate` and `clock`;
- `PlaceSearch`;
- `WeatherMarkFetcher(client)`.

Tests replace the module with fakes. `ListDetailViewModel` combines
`weatherStore.forecasts`/`marks` with `settings.flow(AppSetting.TEMPERATURE_UNIT)` into
`ListDetailState.weather`, which holds the days, the mark, the unit and the override.

**Rules:**
- Comments cite the iOS `file:line` they port.
- `strings.xml` comments cite the Swift lines.
- Signed out, Android has no place search: the gate and `isSignedIn` both hide "Find on Map".

**Screenshots:** the Event sheet screenshots change deliberately, with the reason in the commit:
the new "End Date" row and "Find on Map". New screenshots are the strip, the day sheet and the place
search page, in native style, light and dark, and at font scale 2.0. They come from a fake
`WeatherStore` with a fixture forecast and a 1×1 mark. The RTL list screenshot is a known baseline
failure: leave it.

---

## 6. Quota and privacy

**Quota:**
- **No prefetch.** Weather loads only while a list screen with a strip is on screen
  (`.task(id:)` or the ViewModel's collection). Home, widgets, the Watch, sync and background work
  never ask. Hours load only when a day sheet opens.
- **Debounce.**
  - iPhone place search is MapKit's, on the device: free, with no quota of ours.
  - Android waits for a 350 ms pause, needs at least 2 characters, cancels the previous request and
    remembers 50 queries.
- **Caches:**
  - each device keeps a forecast for up to 3 h (its `expiresIn`) and shows it up to 48 h;
  - the server keeps forecasts 3 h per place (shared by all users), typical days 30 days, Maps
    answers 24 h, and attribution 7 days.
- **Limits:**
  - per account: places 240/h and 1000/day; eta 120/600; weather 120/600;
  - a breaker on Apple's 429 stops every call for Apple's `Retry-After`;
  - an unconfigured service is asked at most once per 6 h per device.
- **Rough cost:**
  - one list open with a cold cache: 1 WeatherKit call, plus up to 12 history calls once per
    30 days per place;
  - one Android place pick: about 3–5 autocomplete calls and 0–1 geocode calls.
  - Both are far inside 500,000 a month and 25,000 a day for this app's audience.

**What leaves the phone, and where it goes:**

| Data | iPhone | Android | Our server | Apple |
|---|---|---|---|---|
| Place search text | MapKit (Apple, under Apple's privacy policy) | `places` function | used for one request. Stored only as a SHA-256 key next to Apple's public answer, 24 h, with no user. Never logged. | Maps Server API, from our server's IP |
| Chosen place (name, address, coordinates, Apple place ID, zone) | stored on the list: on the device, in iCloud for personal lists, and in our database for shared lists and personal backup | the same, with Android backup instead of iCloud | shared lists: visible to the list's members, deleted with the list or the account | — |
| Weather position | coordinates **rounded to 0.01° (about 1 km)**, the local dates and the zone | the same | used for one request. The cache key holds the rounded coordinates, with no user. The rate-limit row is user, endpoint and time, with no position. | WeatherKit, from our server's IP |
| Weather mark image | loaded from `weatherkit.apple.com` (Apple sees the device's IP, no location) | the same | — | — |

The device's own location is never read for any of this.

**Owner review:**
- **Privacy policy** (`web/src/pages/Legal.tsx`), draft for the owner: "If you add a place to a
  list, its name, address and map position are saved with the list, and shared with its members if
  you share it. On Android, what you type to find a place is sent to our server and to Apple Maps
  to suggest places; we don't keep it with your account. To show weather, the app sends the
  place's position rounded to two decimal places (about 1.1 km) and the dates to our server, which asks Apple
  Weather; neither learns who you are from it. Weather data is provided by Apple Weather."
- **Play Data Safety** (`android/docs/PLAY_DATA_SAFETY.md`):
  - §2.1 "Other user-generated content" gains "places on lists".
  - Add a row: "App activity ▸ In-app search history: place searches, processed by our server and
    Apple Maps, not stored with the account (processed ephemerally: yes)."
  - Location is collected, not shared. The form answers are in `PLAY_CONSOLE_ANSWERS.md`:
    weather at two decimal places (about 1.1 km) is Precise, and the ~11 km search centre is
    Approximate. The phone's live position is not sent.
  - §3 gains "Apple Maps Server API" and "Apple WeatherKit" (processors, through our server) and
    "weatherkit.apple.com" (the mark image, from the device).
- **App Store privacy decision:** declare both, linked to the user, for app functionality, not
  tracking, in `PrivacyInfo.xcprivacy`. **Precise Location:** a saved event or plan place syncs
  `place_lat` / `place_lng` (`ModelsPlace.swift` `columns`; `ServicesSharedListItemMerge.swift`)
  and Optimise Day sends those coordinates for a travel time (`ServicesDayOptimise.swift`
  `PlacesETAReply.body`). **Coarse Location:** weather sends the place rounded to two decimal
  places (`ServicesWeatherService.swift` `WeatherRequest.rounded`), which is coarser than Apple's
  three-decimal precise threshold. Place search stays in MapKit on the device and is not a location
  row. Places also remain Other User Content, already declared.
- **Apple's terms:** the owner confirms that the 24 h Maps cache and the stored place IDs and
  coordinates are within the Maps Server API terms (Apple describes place IDs as stable
  identifiers), and that the 3 h and 30-day weather caches are within the WeatherKit terms.

---

## 7. Tests and docs

### 7.1 iOS (Swift Testing; `@MainActor @Suite`)

`ClearlistTests/PlaceTests.swift`:
- `placeBoundsKeepValidPlacesAndDropOthers` (§1.1 vectors, idempotence)
- `aStructuredPlaceCountsOnlyWhileTheTextNamesIt`
- `eventEndDropsWithoutAStartOrBeforeIt`
- `placeAndDatesSyncAsGroupsOnlyOnceSet`: full row, changes in each direction, explicit nulls on
  clear, no `place_*` or `event_end_at` when never set
- `placeGroupMergesAsAWhole`: a local text edit against a remote place pick, and a local end
  against a remote start
- `remoteListsCarryPlacesAndOlderServersSendNone`
- `remotePlacesAreBoundedSoTheyDontEcho`
- `journalEntriesWithoutPlacesStillDecode`
- `placeFromAMapItemUsesItsNameCoordinatesAndZone` (`MKMapItem(location:address:)` built locally)
- `eventRangeTextReadsOneDayOrSeveral` (en_GB, Europe/London)
- `defaultEndIsAWeekForTripsAndThreeHoursOtherwise`
- `tripLikeListsArePackingHolidayTravelAndCamping`

`ClearlistTests/WeatherTests.swift`:
- `weatherRepliesDecodeAndBadDaysAreDropped`
- `repliesWithoutApplesAttributionAreRefused`
- `everyConditionHasASymbolAndAName` (the whole §3.7 table; `Unknown` and `Snowstorm` give
  Changeable; night variants)
- `weatherRequestCoversTheTripsLocalDays`: the Tokyo zone moves a London 23:30 start to the next
  day; clamped to 31 days; a past trip gives nil; more than 365 days out gives nil; a legacy text
  place gives nil; coordinates rounded to 2 dp
- `temperatureFollowsTheLocaleUnlessOverridden` (en_US gives F; en_GB gives C; overrides)
- `degreesRoundHalfAwayFromZero`
- `unconfiguredWeatherIsHiddenAndNotAskedAgainUntilRetryAfter` (a stub returning 503 once: one
  fetch, the gate set, a second load makes no fetch, the strip content is nil)
- `rateLimitAndFailuresBackOff`
- `signedOutDevicesNeverAskForWeather`
- `concurrentLoadsFetchOnce`
- `forecastsAreFreshForTheirExpiryAndShownForTwoDays`
- `diskCacheRoundTripsAndPrunes`
- `stripShowsOnlyWithDaysAndTheMark`
- `chipLabelsReadTheWholeDay`
- `marksLoadOnlyFromApplesBrandingPath`
- `packingWeatherCategoryComesFromTheForecast` (thresholds at 29.9 and 30; an empty list gives nil)
- `packingChipsUseTheForecastWhenThereIsOne` (the override replaces Seasonal; rain extras; non-packing
  lists unaffected)

UI test, `ClearlistUITests/ClearlistUITests.swift`:
- `testEventSheetSavesADateRange`:
  1. Open a list, then More ▸ "Add Event Details".
  2. Turn on `Date & Time`, then `event-end-toggle`, and tap Done.
  3. Assert that `event-card`'s label contains "–".
- It makes no network use. The gate's UI test count goes up by one.

### 7.2 Android (names follow iOS)

- `core/common` `ServerBoundsTest`: `place bounds keep valid places and drop others`, and `event
  end drops without a start or before it`. Also run on ART through `:compat:device`.
- `core/features-logic`:
  - `EventDetailsTest`: `a structured place counts only while the text names it`, `default end is
    a week for trips and three hours otherwise`, `trip-like lists are packing holiday travel and
    camping`, `event range text reads one day or several`, and `the form clamps the end and saves
    the place with its text`;
  - `WeatherTest`: `every condition has a symbol and a name`, `weather request covers the trip's
    local days`, `degrees round half away from zero`, `strip shows only with days and the mark`,
    `chip labels read the whole day`, `packing weather category comes from the forecast` and
    `packing chips use the forecast when there is one`.
- `core/catalog` `SuggestionBankTest`: `a seasonal override replaces the month's items`.
- `core/sync`:
  - `ListMetadataTest`: `place and dates sync as groups only once set`, `place group merges as a
    whole`, `remote lists carry places and older servers send none` and `remote places are bounded
    so they don't echo`;
  - `ListMetadataJournalTest`: `journal entries without places still decode`.
- `core/network`:
  - `WeatherReplyTest`: `weather replies decode and bad days are dropped`, `replies without
    Apple's attribution are refused` and `503 closes the gate for its retry after`;
  - `PlacesReplyTest`: `suggestions and places decode`;
  - `WeatherMarkFetcherTest` (MockWebServer): `marks load only from Apple's branding path`.
- `core/data`:
  - `WeatherStoreTest` (virtual time): `unconfigured weather is hidden and not asked again until
    retry after`, `rate limit and failures back off`, `signed-out devices never ask for weather`,
    `concurrent loads fetch once`, `forecasts are fresh for their expiry and shown for two days`
    and `disk cache round trips and prunes`;
  - `PlaceSearchTest`: `queries are debounced and the previous request cancelled`, `short and
    repeated queries aren't sent`, `a suggestion without a place is resolved by geocode` and
    `unconfigured place search hides find on map`;
  - `IosSettingsSourcesTest`: updated as in §5.
- `core/platform` `TemperaturePreferenceTest` (Robolectric): `temperature follows the locale
  unless overridden`.
- `core/database`:
  - `ClearlistMigrationsTest`: `a version 3 database migrates to version 4 with its lists and no
    places`;
  - `ListDaoTest`: `a list's place and end round-trip`;
  - `ServerBoundsOverRoomTest`: `a place outside the server's checks is dropped where the row is
    written`.
- `feature/listdetail`:
  - `ListDetailEventViewModelTest`: `the event saves a date range and a place`, and `remove place
    clears the text too`;
  - `EventScreenTest`: `end date toggles and clamps to the start`, and `find on map opens place
    search and a pick fills the place`;
  - `ListDetailScreenTest`: `the weather strip is hidden when weather is unconfigured`, `the strip
    shows typical badges and opens the day sheet`, and `the attribution opens the legal page`;
  - `WeatherSourcesTest`, in the style of `EventSourcesTest.kt`: the §4.7 strings and tags against
    `ViewsWeatherStrip.swift`, `ViewsListEventSheet.swift`, `ViewsPlaceSearchView.swift` and
    `UtilitiesWeather.swift`. It also parses the condition table from `UtilitiesWeather.swift` and
    asserts that Android's is identical and that every SF name has a drawable.
- `feature/settings` sources test: the Temperature strings, tag and values.
- `core/designsystem` `ClearlistIconsTest`: the new count, and `every drawable inflates`.

### 7.3 Backend

§2.4, plus `weather-handler.test.mjs`:
- `unconfigured weather answers 503 without reading the body or calling out`
- `bad requests cost nothing`: `lat` 91; `lng` NaN given as a string; `from` after `to`; a 32-day
  span; a bad date; `from` past today + 400 gives `out_of_range`
- `the weatherkit token has exactly Apple's header and claims and is reused for 50 minutes`
  (signature verified)
- `a refused token is re-signed once, then reported as unconfigured`
- `coordinates are rounded to 2 places for Apple, the cache and the reply`
- `the forecast maps days and hours in the place's time zone` (the URL has
  `dataSets=forecastDaily,forecastHourly&timezone=`; past days dropped; precip ×100; `hours` flag;
  `night`)
- `a missing or invalid zone is looked up from the coordinates`
- `forecasts are cached for 3 hours and shared` (a second request makes no fetch; `expiresIn`
  decreases)
- `days beyond the forecast are typical: 3 years, averaged, with the latest year breaking ties`
- `typical days need two samples and are cached for 30 days, negative entries too`
- `history is fetched in windows of at most 10 days in the place's local midnights`
- `typical days can be switched off`
- `a failed history window leaves its days out and isn't cached`
- `hours come from the cached forecast for that local date`
- `attribution is Apple's, with absolute URLs, and has a fallback`
- `apple's quota and failures` (429 gives 503 `weather_unavailable` and the breaker; 500 gives 502;
  the deadline gives 504)

`weather-typical.test.mjs` (pure):
- `sample dates skip the future and dates before August 2021`
- `29 February samples 28 February in common years`
- `windows split runs longer than 10 days`
- `wet-day share and mean temperatures`

### 7.4 Docs (in the same commits)

**`android/docs/API_CONTRACT.md`:**
- §2.1: seven rows for the new columns (types, CHECKs, `20261107140000`, W/R), the
  `grocery_lists_event_consistency` trigger in the trigger list, and the migration in the "Base…"
  line (`:178`).
- §2.9: the `clearlist_apple_cache` table and the three RPCs (service only).
- §2.10: rows for `place` (name 200, address 500, maps ID 200 printable ASCII, dropped not cut; tz
  64 by the pattern; coordinates rounded to 6 dp) and `eventEnd`.
- New §3.15 "Edge function `places`" (§2.2-2.3 tables) and §3.16 "Edge function `weather`"
  (§3.2-3.4, §3.6 summary).
- §4.3 (`:798`): the merge groups.
- §5.1 example row: `"event_end_at":"…Z","place_name":…,"place_lat":…,"place_lng":…,"place_address":…|null,"place_maps_id":…|null,"place_tz":…|null // only when set`.
- §5.4 PATCH columns and groups.
- §5.8 (`:953`): lists now have two merge groups.
- §8: the backup gap for a cleared place or end.
- §10: invariant 16, "a place counts only while `event_place` names it; send the place group and
  the dates group whole".
- Optional-keys list in invariant 15: add `event_end_at` and `place_*`.

**`android/docs/SYNC_SPEC.md`:**
- §5.1 (`:649-668`): the new fields, replacing "no merge groups" with the two groups.
- §5.2: the `changes` rules of §1.6.
- §9.2: the new iOS tests.

**`supabase/ROLLOUT.md`:**
- Step A list: add `#   20261107140000_list_places_and_weather` after M2's `20261107130000` line
  (`:119` onwards; the rollout test needs it), and fix the file counts in the text (`:65`,
  `:98-101`).
- A paragraph after M1's (`:169-180`): what the migration adds; that it must be pushed **before**
  either app ships places or end dates; that older apps are unaffected.
- "Verify locally" (`:40`): add `places` and `weather` to `deno check`.
- A new section "Apple Maps and WeatherKit (places, weather)":
  - **Owner, in the Apple Developer portal:**
    - create a **WeatherKit** Service ID (for example `com.mwbm.clearlist.weatherkit`) and a key
      with WeatherKit enabled;
    - create a **Maps ID** and a key with **MapKit JS / Maps Server API** enabled;
    - download each `.p8` once, outside the checkout.
  - **Secrets**, from a protected env file (`CLEARLIST_APPLE_SERVICES_ENV_FILE`):
    - `WEATHERKIT_SERVICE_ID`, `WEATHERKIT_KEY_ID`, `WEATHERKIT_PRIVATE_KEY`, `MAPS_KEY_ID` and
      `MAPS_PRIVATE_KEY`;
    - `APPLE_TEAM_ID` is already set, for Sign in with Apple (`:357-363`);
    - optionally `WEATHERKIT_TYPICAL=off`.
    - Run `supabase secrets set --project-ref awflqeelefizohkgcopn --env-file "$CLEARLIST_APPLE_SERVICES_ENV_FILE"`.
  - **Deploy**, after step A:
    `supabase functions deploy places --project-ref awflqeelefizohkgcopn` and
    `supabase functions deploy weather --project-ref awflqeelefizohkgcopn`. Without the secrets
    they answer 503 `*_unconfigured`, and the apps hide the features. Before step A they fail
    closed with 500 "Could not check rate limit".
  - **Smoke checks** (signed-in JWT, `curl`):
    1. `weather` `days` for London today to today + 3 gives 4 forecast days. Confirm that daily
       `precipitationChance` is 0–1, and that each day's `forecastStart` is local midnight in the
       requested `timezone`.
    2. The hourly length without `hourlyStart` is about 240 hours: count `forecastHourly.hours` in
       a direct call.
    3. **History:** one direct WeatherKit call with `dailyStart`/`dailyEnd` a year ago over
       10 days, then over 11, then dated 2021-07-30. Record whether days come back and the largest
       span accepted. If none come back, set `WEATHERKIT_TYPICAL=off`, and the strip shows
       forecast days only.
    4. `weather` `days` 20–25 days out gives `typical` days with `samples` 3.
    5. `https://weatherkit.apple.com/attribution/en-GB` answers (else `en`), and the logos load.
    6. The Maps token exchange gives `expiresInSeconds`.
    7. `places` `autocomplete` "sagrada" has `location` keyed `lat`/`lng` and `completionUrl`
       starting `/v1/search?`, and `resultTypeFilter=address,poi,physicalFeature` is accepted.
    8. `geocode {completion}` returns an `id`.
    9. `eta` with `mode: "transit"` and a `departAt` echoes the destination coordinates (check
       their precision for matching).
    10. Without the secrets, both functions give 503 `*_unconfigured` and the apps show no strip
        and no Find on Map.
    11. Watch the quotas in the Apple Developer account for a week after release.

**`supabase/BACKEND_REVIEW.md`:** a new section "7 November: places, date ranges and weather (local
only, not deployed)", covering:
- the column CHECKs and the consistency trigger (drop, not refuse);
- the service-only cache: RLS on, no grants, no user ids, hashed queries;
- the rate limits;
- the completion path allow-list, so our token can't reach other Apple endpoints;
- access tokens kept in memory only;
- exactly Apple's JWT claims;
- coordinates rounded before leaving the server, and logs carrying codes only;
- the 503 behaviour without secrets.

**Other docs:**
- **`android/docs/PLAY_DATA_SAFETY.md`** and **`web/src/pages/Legal.tsx`** (drafts, flagged for
  the owner): §6.
- **`android/docs/IOS_FEATURE_INVENTORY.md`** §6 (the identifiers), **`android/docs/TEST_PORT_MAP.md`**
  (the §7.1 ↔ §7.2 pairs), and a `## Log` line in **`android/STATUS.md`**.
- **Owner steps** for the final report:
  - deploy the CloudKit schema (§1.2);
  - the Apple keys and secrets;
  - the smoke checks;
  - the privacy and Data Safety review;
  - Apple's caching terms.

---

## 8. Decisions made here, and open questions

**Decisions:**
1. **The place counts only while `event_place` equals its name.** The apps write both together,
   and the server trigger drops a stale place. Older apps therefore keep working: they show and
   edit the text, and their edits can't leave wrong coordinates (and wrong weather) behind.
2. **Two merge groups on list metadata:** dates (`event_at` and `event_end_at`) and place
   (`event_place` and `place_*`). Optional columns are sent only once they've ever been set.
3. **Invalid values are dropped, not refused, everywhere.** The apps and the trigger apply the
   same rules for the end, the place, the maps ID and the zone. Name and address are cut; IDs and
   zones are dropped.
4. **Flat optional fields in SwiftData and Room,** not a Codable or embedded struct: it's the
   safest shape for CloudKit and Room.
5. **Coordinates:** 6 dp on lists, with identical rounding on both platforms. Weather uses 2 dp,
   applied on the device and the server. Autocomplete hints use 1 dp.
6. **Time zones:** MapKit's on iPhone. On Android and on the server, a vendored CC0 coordinate
   lookup (`@photostructure/tz-lookup` 11.8.0), because Apple's Place has no zone. Weather falls
   back to the lookup when a list has no zone.
7. **The server cache is a table plus L1 memory,** shared across users, with no user data.
   Access tokens stay in memory only.
8. **Rate limits:** places 240/h and 1000/day; eta 120/600; weather 120/600. Cache hits count.
   An Apple 429 trips a global breaker.
9. **One WeatherKit call** (`forecastDaily,forecastHourly`) serves both days and hours for 3 h, so
   the day sheet costs no extra Apple call.
10. **Typical days** come from REST history in windows of at most 10 days: the 3 most recent
    complete years, at least 2 samples, the wet-day share for rain, and the modal condition. They
    can be switched off. They're omitted if REST history doesn't work (a smoke test).
11. **Attribution:** Apple's mark from the attribution endpoint, cached for 30 days, plus a legal
    link labelled "Other data sources". No mark, no strip, on both platforms.
12. **Android place search** goes through `places`, with a 350 ms debounce, cancellation and a
    query LRU. `autocomplete` returns a ready Place when Apple gives a location, which saves the
    geocode call.
13. **The unavailable state is cached per device** for the server's `retryAfter` (6 h, clamped to
    1–24 h), in non-backed-up preferences, not in settings.
14. **The temperature setting** is Settings ▸ Travel ▸ Temperature: Automatic (the OS regional
    preference), Celsius or Fahrenheit. Key `clearlist.temperatureUnit`.
15. **Packing suggestions:** on packing-type lists with weather, the month's "Seasonal" chips give
    way to "For the Weather": `PackingListGenerator`'s weather items for the forecast's category,
    plus rain items. Generated lists are unchanged.
16. **Weather needs an account** (the Edge functions are authenticated). Signed out, there's no
    strip, and Android has no place search.
17. **The end defaults** to start + 7 days on trip-like lists and + 3 hours otherwise. Event
    times stay in the device's zone; only the weather days use the place's zone. M5 revisits
    display zones.

**Open questions for the owner:**
- Is REST history usable? This is smoke check 3. If not, accept forecast-only strips, which show
  at most 10 days, or approve an iOS-only `dailyStatistics` path, which needs the WeatherKit
  capability.
- Apple's terms on the caches (§6).
- Whether chosen places count as "Location" for Play and the App Store (§6).
- The attribution mark size: 14 pt/dp tall is our choice, as Apple states no minimum on the pages
  read.
- The lookup's accuracy near borders for places picked on Android (iPhone places carry MapKit's
  zone). It matters more for M5's local times than for weather.

---

## Addendum: changes after the security review (conductor, 2026-11-07)

These override §2.3, §3.4, §6 and the client sections where they differ.

### Server
- The new migration is `20261107140100_apple_call_budget.sql`.
- **Reservations are cost-weighted:** `clearlist_reserve_apple_call(p_user, p_service, p_cost)`.
- **Per-account limits, per minute / hour / day:**

  | Service | Limits |
  |---|---|
  | places | 30 / 240 / 1000 |
  | eta | 20 / 120 / 600 |
  | weather | 20 / 120 / 600 |
  | `weather-history` | 12 / 36 / 60 |

- **Global daily budget:** Maps 20,000 and WeatherKit 12,900, counted in `clearlist_apple_budget`. Cache hits never spend it.
- **Breaker:** 120 s by default; Apple's `Retry-After` is clamped to 60–900 s. A refused key pauses for 600 s.
- **Cache hits keep being served** while Apple is paused.
- **Cache keys** are HMAC-SHA-256, using `CACHE_KEY_SECRET` or else HKDF of the service-role key.
- **eta answers** are cached in memory only.
- **Dates:**
  - `event_end_at` and `event_at` must be finite.
  - The trigger drops an end more than 366 days after the start.

### Clients (the iOS and Android builders must do these)
1. **366-day rule:** `ServerBounds.eventEnd` (or wherever the end date is fitted) applies the same rule. An end more than 366 days after the start is dropped, never sent.
2. **Non-finite timestamps:** timestamp parsing must cope with PostgREST's `"infinity"` / `"-infinity"` by treating them as absent. They can't be stored any more, but older rows or other writers might send them.
3. **`retryAfter`:** honour a 503's `retryAfter` as sent, with a floor of 60 s and a ceiling of 6 h. Don't clamp it to at least 1 h: a 2-minute breaker must not hide the strip for an hour.
4. **Licence credit:** the vendored time-zone boundaries are ODbL-1.0 data from OpenStreetMap (via timezone-boundary-builder). The apps' acknowledgements or licences screen, wherever Android shows open-source licences and iOS shows acknowledgements, must credit "© OpenStreetMap contributors (ODbL)" for time-zone data. If neither app has such a screen, add the line to the weather/place attribution area's "Other data sources" page.
