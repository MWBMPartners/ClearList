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
-- publication change. No other function, trigger or view lists grocery_lists'
-- columns for copying (checked: accept_invite and preview_invite name the
-- fields they return, which carry no event; clearlist_stamp_modified,
-- grocery_lists_guard_owner_columns, clearlist_prepare_list_notification and
-- the assignee triggers read none of these columns), and lists go with their
-- owner's account by FK cascade.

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
--
-- An UPDATE that names none of the nine columns (an older app's PATCH of the
-- name, or a merge-duplicates upsert without the keys) leaves them as they
-- were. BEFORE triggers on grocery_lists fire in name order (this one, then
-- grocery_lists_guard_owner_columns, trg_grocery_lists_stamp,
-- trg_grocery_lists_updated_at); none of the others reads or writes these
-- columns, and BEFORE triggers run before CHECKs, so a place cleared here
-- passes grocery_lists_place_complete. SECURITY INVOKER: it reads no table.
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
-- (20261107120000), one lock per service. Any other p_service is refused, so
-- this can't spend another endpoint's rows. The scan allowance counts only
-- 'parse-receipt'. p_user comes from the Edge function's server-side getUser:
-- only service_role may call it.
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
  -- Concurrent requests for one account and service queue here, so neither
  -- limit can be passed by sending them together.
  PERFORM pg_advisory_xact_lock(hashtextextended('apple:' || p_service || ':' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'), count(*)
    INTO v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours';
  IF v_hour >= v_hour_limit OR v_day >= v_day_limit THEN
    -- When the full window's oldest call ages out (greatest ignores NULLs).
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
-- The functions' breakers ('places:v1:quota', 'weather:v1:quota', written when
-- Apple answers 429) are entries too, so one account's 429 pauses every call.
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

-- {key: value} for each unexpired key of p_keys (at most 200); a negative entry
-- maps to null and a miss is absent.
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
-- the TTL (a number, fractions allowed) is clamped to 60 s - 30 days, and a
-- missing one counts as 60 s; a repeated key keeps its first entry. A key that
-- fails clearlist_apple_cache_key_format fails the whole put.
CREATE FUNCTION public.clearlist_apple_cache_put(p_entries jsonb) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  -- Separate checks: SQL doesn't promise to evaluate OR's operands in order.
  IF jsonb_typeof(p_entries) IS DISTINCT FROM 'array' THEN
    RAISE EXCEPTION 'Invalid cache entries' USING ERRCODE = '22023';
  END IF;
  IF jsonb_array_length(p_entries) > 200 OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_entries) e(value)
      WHERE jsonb_typeof(e.value) <> 'object' OR jsonb_typeof(e.value->'key') IS DISTINCT FROM 'string') THEN
    RAISE EXCEPTION 'Invalid cache entries' USING ERRCODE = '22023';
  END IF;
  INSERT INTO public.clearlist_apple_cache AS c (key, value, expires_at)
  SELECT DISTINCT ON (e.value->>'key') e.value->>'key',
         CASE WHEN jsonb_typeof(e.value->'value') = 'null' THEN NULL ELSE e.value->'value' END,
         now() + make_interval(secs => least(greatest(coalesce((e.value->>'ttl')::numeric, 0), 60), 2592000)::double precision)
  FROM jsonb_array_elements(p_entries) WITH ORDINALITY AS e(value, n)
  ORDER BY e.value->>'key', e.n
  ON CONFLICT (key) DO UPDATE SET value = EXCLUDED.value, expires_at = EXCLUDED.expires_at;
  -- Rows another put holds are skipped, so pruning never waits on (or
  -- deadlocks with) a concurrent put that is re-writing an expired key.
  DELETE FROM public.clearlist_apple_cache
  WHERE key IN (SELECT key FROM public.clearlist_apple_cache WHERE expires_at <= now()
                ORDER BY expires_at LIMIT 200 FOR UPDATE SKIP LOCKED);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_apple_cache_get(text[]) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.clearlist_apple_cache_put(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_apple_cache_get(text[]) TO service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_apple_cache_put(jsonb) TO service_role;
