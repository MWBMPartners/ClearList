-- Apple call budget and cache privacy for the places and weather functions
-- (security review of holiday plan M4, 7 November 2026). Follows
-- 20261107140000_list_places_and_weather, which stays as it was.
--
-- Step A, right after 20261107140000. Non-destructive: one service-only table,
-- two CHECKs on grocery_lists, and replacements for the M4 functions. It
-- changes no rows. Nothing calls these functions yet (places and weather are
-- deployed after step A), so the new reservation signature and the cache read's
-- new reply shape break no deployed caller.
--
-- 1. clearlist_reserve_apple_call takes a cost: the Apple calls the request
--    will make (0 when the cache answers it). Each request still counts at
--    least once against the account's limits, which gain a per-minute cap and
--    a separate, small 'weather-history' service for typical days. A global
--    daily budget per Apple product, about 80% of Apple's quota, refuses Apple
--    calls (never cache hits) for every account once it is spent.
-- 2. clearlist_apple_cache_get also returns each entry's remaining life, so an
--    isolate's memory never keeps an answer longer than the table does.
-- 3. clearlist_apple_cache_put rounds each expiry up to the next 10 minutes, so
--    a row's expiry no longer dates the call that wrote it to the second.
-- 4. grocery_lists: event_at and event_end_at must be finite, and the
--    consistency trigger also drops an end more than 366 days after the start.

-- ── The global budget (service role, through the reservation only) ─────────

-- Apple calls made per product and UTC day by every account together: 'maps'
-- (places and eta) and 'weatherkit' (weather and weather-history). One row per
-- product a day, kept 60 days so the owner can watch the quotas. It holds no
-- user. RLS is on with no permissive policy and no grants: only the SECURITY
-- DEFINER reservation (owned by postgres) reads or writes it.
CREATE TABLE public.clearlist_apple_budget (
  product text NOT NULL CONSTRAINT clearlist_apple_budget_product CHECK (product IN ('maps', 'weatherkit')),
  day date NOT NULL,
  calls integer NOT NULL CONSTRAINT clearlist_apple_budget_calls CHECK (calls >= 0),
  PRIMARY KEY (product, day)
);
ALTER TABLE public.clearlist_apple_budget ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.clearlist_apple_budget FROM PUBLIC, anon, authenticated, service_role;
CREATE POLICY "clearlist: active account" ON public.clearlist_apple_budget AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- ── Apple service rate limit and budget (service role: places, weather) ─────

-- The signature gains p_cost, so the two-argument function is replaced rather
-- than overloaded (a two-argument call then reaches the new one, cost 1).
DROP FUNCTION public.clearlist_reserve_apple_call(uuid, text);

-- p_cost is the number of Apple calls the request will make, 0-12 (12 is the
-- most one request makes: weather's history windows for a 31-day range in 3
-- years). A request counts max(p_cost, 1) rows in clearlist_api_usage under
-- endpoint p_service (no query, place or coordinate is stored), so a cache hit
-- costs the account one and each Apple call one. Limits per account, rolling,
-- in those rows:
--
--   service           a minute  an hour  a day
--   places                  30      240   1000
--   eta                     20      120    600
--   weather                 20      120    600
--   weather-history         12       36     60   (typical days' history windows)
--
-- Over a limit: 'rate_limited' with retry_after, when enough of that window's
-- rows have aged out for this request (the window that frees last decides).
-- Then the product's budget for the UTC day, spent only by Apple calls
-- (p_cost > 0): maps 20,000 (80% of the Maps Server API's 25,000 calls a day),
-- weatherkit 12,900 (80% of WeatherKit's 500,000 a month, spread over a
-- 31-day month). Spent: 'budget_exhausted' with retry_after until the next UTC
-- midnight, for every account. A refusal records nothing. The budget row's
-- lock serialises concurrent reservations of one product, so the budget can't
-- be passed by sending requests together; the per-account limits keep the
-- same per-user, per-service lock as before (taken first, so the two locks are
-- always taken in one order). Any other p_service, or a cost outside 0-12, is
-- refused with 22023. p_user comes from the Edge function's server-side
-- getUser: only service_role may call it. The scan allowance counts only
-- 'parse-receipt' and the link-preview limit only 'link-preview'.
CREATE FUNCTION public.clearlist_reserve_apple_call(p_user uuid, p_service text, p_cost integer DEFAULT 1)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  -- The budgets: change them here.
  c_maps_daily_budget CONSTANT integer := 20000;
  c_weatherkit_daily_budget CONSTANT integer := 12900;
  c_max_cost CONSTANT integer := 12;
  v_minute_limit integer := CASE p_service WHEN 'places' THEN 30 WHEN 'eta' THEN 20 WHEN 'weather' THEN 20 WHEN 'weather-history' THEN 12 END;
  v_hour_limit integer := CASE p_service WHEN 'places' THEN 240 WHEN 'eta' THEN 120 WHEN 'weather' THEN 120 WHEN 'weather-history' THEN 36 END;
  v_day_limit integer := CASE p_service WHEN 'places' THEN 1000 WHEN 'eta' THEN 600 WHEN 'weather' THEN 600 WHEN 'weather-history' THEN 60 END;
  v_product text := CASE WHEN p_service IN ('places', 'eta') THEN 'maps' WHEN p_service IN ('weather', 'weather-history') THEN 'weatherkit' END;
  v_units integer := greatest(p_cost, 1);
  v_minute integer;
  v_hour integer;
  v_day integer;
  v_until timestamptz;
  v_today date := (now() AT TIME ZONE 'UTC')::date;
  v_spent integer;
BEGIN
  IF p_user IS NULL OR v_product IS NULL OR p_cost IS NULL OR p_cost < 0 OR p_cost > c_max_cost THEN
    RAISE EXCEPTION 'Invalid Apple service reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  -- Concurrent requests for one account and service queue here, so no limit
  -- can be passed by sending them together.
  PERFORM pg_advisory_xact_lock(hashtextextended('apple:' || p_service || ':' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 minute'),
         count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'),
         count(*)
    INTO v_minute, v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours';
  IF v_minute + v_units > v_minute_limit OR v_hour + v_units > v_hour_limit OR v_day + v_units > v_day_limit THEN
    -- A full window frees enough when its (count + units - limit)-th oldest row
    -- ages out (units never exceed a limit, so that row exists); greatest
    -- ignores the NULLs of windows that aren't full.
    v_until := greatest(
      CASE WHEN v_minute + v_units > v_minute_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '1 minute'
        ORDER BY a.called_at OFFSET v_minute + v_units - v_minute_limit - 1 LIMIT 1) + interval '1 minute' END,
      CASE WHEN v_hour + v_units > v_hour_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '1 hour'
        ORDER BY a.called_at OFFSET v_hour + v_units - v_hour_limit - 1 LIMIT 1) + interval '1 hour' END,
      CASE WHEN v_day + v_units > v_day_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours'
        ORDER BY a.called_at OFFSET v_day + v_units - v_day_limit - 1 LIMIT 1) + interval '24 hours' END);
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  IF p_cost > 0 THEN
    -- Takes the product's row for today, or creates it; the WHERE leaves a
    -- spent budget untouched, and then nothing is returned.
    INSERT INTO public.clearlist_apple_budget AS b (product, day, calls) VALUES (v_product, v_today, p_cost)
    ON CONFLICT (product, day) DO UPDATE SET calls = b.calls + EXCLUDED.calls
      WHERE b.calls + EXCLUDED.calls <= CASE v_product WHEN 'maps' THEN c_maps_daily_budget ELSE c_weatherkit_daily_budget END
    RETURNING b.calls INTO v_spent;
    IF v_spent IS NULL THEN
      RETURN json_build_object('allowed', false, 'reason', 'budget_exhausted',
        'retry_after', greatest(1, ceil(extract(epoch FROM ((v_today + 1)::timestamp AT TIME ZONE 'UTC') - now())))::int);
    END IF;
    DELETE FROM public.clearlist_apple_budget WHERE day < v_today - 60;
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success)
  SELECT p_user, p_service, true FROM generate_series(1, v_units);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_apple_call(uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_apple_call(uuid, text, integer) TO service_role;

-- ── Apple result cache (service role only) ──────────────────────────────────

-- {key: {"value": value, "ttl": seconds left}} for each unexpired key of
-- p_keys (at most 200); a negative entry's value is null and a miss is absent.
-- The functions keep a table hit in memory for at most its ttl.
CREATE OR REPLACE FUNCTION public.clearlist_apple_cache_get(p_keys text[]) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE v_result jsonb;
BEGIN
  IF p_keys IS NULL OR cardinality(p_keys) > 200 THEN
    RAISE EXCEPTION 'Invalid cache keys' USING ERRCODE = '22023';
  END IF;
  SELECT coalesce(jsonb_object_agg(c.key, jsonb_build_object(
           'value', c.value, 'ttl', greatest(1, ceil(extract(epoch FROM c.expires_at - now())))::int)), '{}'::jsonb)
    INTO v_result
  FROM public.clearlist_apple_cache c
  WHERE c.key = ANY (p_keys) AND c.expires_at > now();
  RETURN v_result;
END;
$$;

-- As in 20261107140000, except the expiry: the TTL (clamped to 60 s - 30 days)
-- is added to now() and rounded up to the next whole 10 minutes (UTC epoch),
-- so rows written within the same 10 minutes share an expiry and a row no
-- longer dates its writer's call (clearlist_api_usage.called_at) to the second.
-- An entry can live up to 10 minutes past its TTL; the functions' breaker and
-- refused entries carry their own `until`, and forecasts their fetch time, so
-- neither lasts longer for it.
CREATE OR REPLACE FUNCTION public.clearlist_apple_cache_put(p_entries jsonb) RETURNS void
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
         to_timestamp((ceil(extract(epoch FROM now() + make_interval(
           secs => least(greatest(coalesce((e.value->>'ttl')::numeric, 0), 60), 2592000)::double precision)) / 600) * 600)::double precision)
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

-- ── The event's dates: finite, and an end within 366 days of the start ──────

-- 'infinity' and '-infinity' are valid timestamptz input that no app can
-- parse or show. event_end_at is new in 20261107140000 (pushed with this
-- file), so every row passes and its CHECK is validated now. event_at has
-- existing rows, so its CHECK is NOT VALID: it holds for every write from now
-- on, and ROLLOUT.md's step A pre-check counts the rows it would refuse (any is
-- a stop condition: a NOT VALID check still refuses every later UPDATE of that
-- row). The trigger below drops an infinite end before the CHECK sees it.
ALTER TABLE public.grocery_lists
  ADD CONSTRAINT grocery_lists_event_end_at_finite CHECK (isfinite(event_end_at)),
  ADD CONSTRAINT grocery_lists_event_at_finite CHECK (isfinite(event_at)) NOT VALID;

-- 20261107140000's body with one change: an end more than 366 days after the
-- start is dropped too (which also drops an infinite end, since an interval
-- added to an infinite start leaves it infinite: no subtraction of infinities).
-- Dropped, not refused, for the reasons given there. The apps' ServerBounds
-- .eventEnd don't apply the 366-day rule yet (android/docs/API_CONTRACT.md
-- §2.1). The trigger itself (its columns and order) is unchanged.
CREATE OR REPLACE FUNCTION public.grocery_lists_event_consistency() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.event_end_at IS NOT NULL AND (NEW.event_at IS NULL OR NEW.event_end_at < NEW.event_at
      OR NEW.event_end_at > NEW.event_at + interval '366 days') THEN
    NEW.event_end_at := NULL;
  END IF;
  IF NEW.place_name IS NOT NULL AND NEW.event_place IS DISTINCT FROM NEW.place_name THEN
    NEW.place_name := NULL; NEW.place_address := NULL; NEW.place_lat := NULL;
    NEW.place_lng := NULL; NEW.place_maps_id := NULL; NEW.place_tz := NULL;
  END IF;
  RETURN NEW;
END;
$$;
