-- Links on items (holiday plan M1, 7 November 2026). A shared item can carry one
-- https link. Its page's title, picture and price come from the link-preview Edge
-- function and are cached on each device only.
--
-- Step A (uses its account guards). Non-destructive: one nullable column with a
-- CHECK, and one service-only RPC. Apps send the column only once an item has a
-- link; older apps never send it and ignore it in replies. Realtime publishes
-- list_items without a column list, so the column reaches subscribers with no
-- publication change. No other function or trigger lists list_items' columns.

-- ── The link column (synced like notes) ─────────────────────────────────────

-- The server's backstop for the apps' ServerBounds.link: at most 2048 characters,
-- lowercase "https://" first, and none of the shared rules' set S (Unicode
-- White_Space, C0 and C1 controls, U+200B-U+200D, U+2060, U+FEFF) nor a
-- backslash. S is spelled out by code point rather than as [[:space:][:cntrl:]],
-- whose meaning follows the database's locale provider (libc leaves out U+00A0
-- and U+200B; ICU adds format characters such as U+00AD that the apps accept,
-- and a link the apps keep but the server refuses would retry forever). Apps
-- drop a link that fails, never cut it, so the CHECK only stops other writers.
ALTER TABLE public.list_items
  ADD COLUMN link text CONSTRAINT list_items_link_check CHECK (
    char_length(link) <= 2048
    AND left(link, 8) = 'https://'
    AND link !~ E'[\\u0000-\\u0020\\u007F-\\u00A0\\u1680\\u2000-\\u200D\\u2028\\u2029\\u202F\\u205F\\u2060\\u3000\\uFEFF]'
    AND strpos(link, E'\\') = 0);

-- ── Preview rate limit (service role: link-preview) ─────────────────────────

-- link-preview's limit per account: 60 previews per rolling hour and 300 per rolling
-- 24 hours, counted in clearlist_api_usage (endpoint 'link-preview'; no URL is stored).
-- Every attempt counts, because each one makes the server fetch a page. Same per-user
-- lock pattern as clearlist_reserve_receipt_scan (20261016120000). The scan
-- allowance counts only endpoint 'parse-receipt', so these rows never touch it.
-- p_user comes from the Edge function's server-side getUser, never from a
-- client: only service_role may call it.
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
  -- Concurrent requests for one account queue here, so neither limit can be
  -- passed by sending them together.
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
