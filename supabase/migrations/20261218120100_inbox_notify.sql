-- Smart Inbox, S2-13: what the notifier reads about one account
-- (docs/universal-inbox/CONTRACT.md section 16.6 and 18).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md section 10); this file is never edited once merged.
-- Needs 20261218110200_inbox_ops (the candidates and the claim) and
-- 20261218120000_inbox_s1_fixes.
--
-- inbox_notify_context(p_owner) (service role only) answers what the worker
-- needs to run the proactive checks and send a push for one account:
-- {time_zone, today (the account's local day), actions (its live import
-- actions), shared_trips (trips it owns or is shared on, with their plans),
-- devices (its push devices)}. It reads; it sends and records nothing.
-- inbox_notify_owners(p_limit) (service role only) lists the accounts whose
-- own checks the notifier runs: active, with the digest or the urgent alerts
-- on and the operator's flag admitting it, and with a live import action in
-- the last 60 days: [{owner_id, digest, urgent}], at most p_limit (1 to 1,000).
-- Nothing here is for a client: EXECUTE goes to service_role alone.

CREATE FUNCTION public.inbox_notify_context(p_owner uuid)
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  z record;
  v_today date;
BEGIN
  IF p_owner IS NULL THEN
    RAISE EXCEPTION 'Invalid notification request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO z FROM public.clearlist_inbox_notify_zone(p_owner);
  v_today := (now() AT TIME ZONE z.zone)::date;
  RETURN jsonb_build_object(
    'time_zone', z.zone,
    'today', v_today,
    'actions', COALESCE((SELECT jsonb_agg(jsonb_build_object('id', a.id, 'import_id', a.import_id, 'kind', a.kind, 'state', a.state,
        'payload', a.payload, 'match', a.match, 'created_on', (a.created_at AT TIME ZONE z.zone)::date) ORDER BY a.created_at, a.id)
      FROM (SELECT x.* FROM public.inbox_actions x WHERE x.owner_id = p_owner AND x.state IN ('proposed', 'approved', 'applying', 'applied')
            ORDER BY x.created_at DESC, x.id LIMIT 200) a), '[]'::jsonb),
    'shared_trips', COALESCE((SELECT jsonb_agg(jsonb_build_object(
        'list', jsonb_build_object('id', l.id, 'name', l.name, 'event_date', (l.event_at AT TIME ZONE z.zone)::date,
                                   'event_end_at', l.event_end_at),
        'plans', COALESCE((SELECT jsonb_agg(jsonb_build_object('id', li.id, 'name', li.name, 'start_at', li.start_at, 'end_at', li.end_at,
                                   'day_date', li.day_date, 'place_name', li.place_name, 'deleted_at', li.deleted_at) ORDER BY li.start_at, li.id)
                           FROM public.list_items li WHERE li.list_id = l.id AND li.deleted_at IS NULL), '[]'::jsonb)))
      FROM public.grocery_lists l
      WHERE l.list_type = 'trip' AND l.deleted_at IS NULL
        AND (l.user_id = p_owner OR EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id = p_owner))), '[]'::jsonb),
    'devices', COALESCE((SELECT jsonb_agg(jsonb_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform))
      FROM public.clearlist_push_devices d WHERE d.user_id = p_owner AND d.platform IN ('apns', 'fcm')), '[]'::jsonb));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_notify_context(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_notify_context(uuid) TO service_role;

CREATE FUNCTION public.inbox_notify_owners(p_limit integer DEFAULT 200)
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 THEN
    RAISE EXCEPTION 'Invalid notification request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN COALESCE((SELECT jsonb_agg(jsonb_build_object('owner_id', o.owner_id, 'digest', o.dg, 'urgent', o.ur) ORDER BY o.owner_id)
    FROM (SELECT s.owner_id,
            (s.digest AND public.inbox_flag_on('notify:digest', s.owner_id)) AS dg,
            (COALESCE(s.urgent_alerts, true) AND public.inbox_flag_on('notify:urgent', s.owner_id)) AS ur
          FROM public.inbox_settings s
          WHERE public.clearlist_user_active(s.owner_id)
            AND EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.owner_id = s.owner_id
                        AND a.state IN ('proposed', 'approved', 'applying', 'applied') AND a.created_at >= now() - interval '60 days')
          ORDER BY s.owner_id LIMIT p_limit) o
    WHERE o.dg OR o.ur), '[]'::jsonb);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_notify_owners(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_notify_owners(integer) TO service_role;
