-- Two query plans (backend cleanup, 6 November 2026). Both functions return
-- exactly what they did; only how Postgres finds the rows changes.
--
-- clearlist_prepare_list_notification: "collected" and "shopping" chose their
-- audience with `d.user_id = owner OR d.user_id IN (members)`. Postgres can't
-- make that OR an index condition, so every batch walked every registered
-- device. One IN over the owner and the members is the same set (a NULL owner
-- matches nobody either way), found with one clearlist_push_devices_user
-- lookup per person. The muted check is unchanged.
--
-- clearlist_scan_usage: the u CTE read the account's whole parse-receipt
-- history on every reservation and balance check, though a row only counts
-- from this UTC month (scans_used) or the last 24 hours (recent_failures). It
-- now starts at the earlier of the two, a range on
-- idx_clearlist_api_usage_user_called, so both counts are unchanged.
--
-- Needs 20261016120000_receipt_scan_allowance and 20261027120000_android_push_devices.
-- Non-destructive: two function bodies. CREATE OR REPLACE keeps each one's
-- owner and grants; SECURITY DEFINER, search_path and the grants are as before.

-- As in 20261016120000, with u bounded to the rows c can count.
CREATE OR REPLACE FUNCTION public.clearlist_scan_usage(p_user uuid)
RETURNS TABLE (free_per_month integer, free_remaining integer, scans_used integer,
  recent_failures integer, resets_at text)
LANGUAGE sql STABLE SET search_path = '' AS $$
  WITH b AS (
    SELECT 4 AS free_per_month,
      date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC' AS month_start,
      (date_trunc('month', now() AT TIME ZONE 'UTC') + interval '1 month') AT TIME ZONE 'UTC' AS next_month
  ), u AS (
    SELECT a.called_at, a.success, COALESCE(a.error_code, '') = 'PENDING' AS pending
    FROM public.clearlist_api_usage a
    WHERE a.user_id = p_user AND a.endpoint = 'parse-receipt'
      AND a.called_at >= (SELECT least(b.month_start, now() - interval '24 hours') FROM b)
  ), c AS (
    SELECT
      count(*) FILTER (WHERE u.called_at >= b.month_start AND u.success
        AND NOT (u.pending AND u.called_at < now() - interval '15 minutes'))::integer AS scans_used,
      count(*) FILTER (WHERE u.called_at >= now() - interval '24 hours' AND (NOT u.success OR u.pending))::integer AS recent_failures
    FROM b LEFT JOIN u ON true
  )
  SELECT b.free_per_month, greatest(0, b.free_per_month - c.scans_used), c.scans_used, c.recent_failures,
    to_char(b.next_month AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"')
  FROM b, c;
$$;
REVOKE ALL ON FUNCTION public.clearlist_scan_usage(uuid) FROM PUBLIC, anon, authenticated, service_role;

-- As in 20261027120000 (each batch device's platform), with the "collected" /
-- "shopping" audience as one IN.
CREATE OR REPLACE FUNCTION public.clearlist_prepare_list_notification(p_list uuid, p_actor uuid, p_kind text,
  p_items uuid[] DEFAULT '{}')
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list record;
  v_gap interval := CASE p_kind WHEN 'collected' THEN interval '60 seconds'
                                WHEN 'shopping' THEN interval '10 minutes' ELSE interval '30 seconds' END;
  v_last timestamptz;
  v_actor text;
  v_batches json;
BEGIN
  IF p_list IS NULL OR p_actor IS NULL OR p_kind IS NULL OR p_kind NOT IN ('collected', 'given', 'shopping', 'noted')
     OR p_items IS NULL OR cardinality(p_items) > 500 THEN
    RAISE EXCEPTION 'Invalid list notification' USING ERRCODE = '22023';
  END IF;
  SELECT l.id, l.name, l.emoji, l.list_type, l.user_id INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  IF NOT FOUND OR NOT public.clearlist_user_active(p_actor) OR NOT (v_list.user_id = p_actor OR EXISTS (
      SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = p_actor AND s.role IN ('owner', 'editor'))) THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || p_list || ':' || p_actor || ':' || p_kind, 0));
  SELECT n.sent_at INTO v_last FROM public.clearlist_list_notifications n
  WHERE n.list_id = p_list AND n.actor_id = p_actor AND n.kind = p_kind;
  IF v_last > now() - v_gap THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + v_gap - now())))::int);
  END IF;

  IF p_kind IN ('collected', 'shopping') THEN
    WITH ticked AS (
      SELECT li.name, li.updated_at FROM public.list_items li
      WHERE p_kind = 'collected' AND li.list_id = p_list AND li.deleted_at IS NULL AND li.is_checked
        AND li.last_modified_by = p_actor
        AND li.updated_at > COALESCE(v_last, now() - interval '12 hours')
    ), audience AS (
      SELECT d.token, d.environment, d.platform FROM public.clearlist_push_devices d
      WHERE d.user_id <> p_actor
        AND d.user_id IN (SELECT v_list.user_id UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = p_list)
        AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = d.user_id AND s.alerts_muted)
        AND public.clearlist_user_active(d.user_id)
        AND COALESCE((SELECT p.items_collected FROM public.clearlist_notification_prefs p WHERE p.user_id = d.user_id), true)
    )
    SELECT CASE WHEN p_kind = 'collected' AND count(*) = 0 THEN NULL ELSE json_build_array(json_build_object(
      'count', count(*),
      'names', COALESCE((array_agg(t.name ORDER BY t.updated_at))[1:3], '{}'),
      'note', NULL,
      'all_done', p_kind = 'collected' AND NOT EXISTS (SELECT 1 FROM public.list_items li
                              WHERE li.list_id = p_list AND li.deleted_at IS NULL AND NOT li.is_checked),
      'devices', COALESCE((SELECT json_agg(json_build_object('token', a.token, 'environment', a.environment, 'platform', a.platform))
                           FROM audience a), '[]'::json)))
    END INTO v_batches FROM ticked t;
  ELSE
    WITH theirs AS (
      SELECT li.assignee_id, li.name, li.notes, li.updated_at FROM public.list_items li
      WHERE li.list_id = p_list AND li.id = ANY(p_items) AND li.deleted_at IS NULL AND NOT li.is_checked
        AND li.assignee_id IS NOT NULL AND li.assignee_id <> p_actor AND li.last_modified_by = p_actor
        AND (p_kind = 'given' OR NULLIF(trim(li.notes), '') IS NOT NULL)
    ), per_person AS (
      SELECT t.assignee_id, count(*) AS n, (array_agg(t.name ORDER BY t.updated_at))[1:3] AS names,
        (array_agg(left(trim(t.notes), 120) ORDER BY t.updated_at))[1] AS note
      FROM theirs t GROUP BY t.assignee_id
    )
    SELECT json_agg(json_build_object(
      'count', pp.n, 'names', pp.names, 'all_done', false,
      'note', CASE WHEN p_kind = 'noted' THEN pp.note END,
      'devices', COALESCE((SELECT json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform))
                           FROM public.clearlist_push_devices d WHERE d.user_id = pp.assignee_id), '[]'::json)))
    INTO v_batches FROM per_person pp
    WHERE public.clearlist_user_active(pp.assignee_id)
      AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = pp.assignee_id AND s.alerts_muted)
      AND COALESCE((SELECT p.items_given FROM public.clearlist_notification_prefs p WHERE p.user_id = pp.assignee_id), true);
  END IF;

  IF v_batches IS NULL THEN
    RETURN json_build_object('status', 'nothing');
  END IF;
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, p_kind)
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();
  SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO v_actor FROM public.clearlist_profiles p WHERE p.id = p_actor;
  RETURN json_build_object('status', 'send', 'actor', COALESCE(v_actor, 'Someone'),
    'list', json_build_object('name', v_list.name, 'emoji', v_list.emoji, 'type', v_list.list_type),
    'batches', v_batches);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) TO service_role;
