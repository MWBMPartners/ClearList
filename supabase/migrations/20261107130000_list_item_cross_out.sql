-- Crossing out (owner request, holiday plan M2, 7 November 2026): an item can be
-- crossed out. It stays on the list, struck through, isn't collected, and every
-- member reads who crossed it out ("Crossed out by Sam"), as checked_by names who
-- collected it (a display name, written by the app like checked_by).
--
-- Step A. Non-destructive: two nullable columns, two checks, one trigger, one
-- function body. Older apps never send the new columns and show a crossed-out
-- item as an ordinary one; a tick from them clears the cross-out (below).
-- list_items' RLS and grants are table-wide, so owners and editors write the
-- columns and viewers can't, with no policy change. Realtime publishes
-- list_items without a column list, so the columns reach subscribers with no
-- publication change.

-- ── The cross-out pair (synced together, like the check group) ──────────────

ALTER TABLE public.list_items
  ADD COLUMN crossed_out_at timestamptz,
  ADD COLUMN crossed_out_by text
    CONSTRAINT list_items_crossed_out_by_length CHECK (char_length(crossed_out_by) <= 200),
  ADD CONSTRAINT list_items_crossed_out_by_needs_time
    CHECK (crossed_out_by IS NULL OR crossed_out_at IS NOT NULL);

-- A collected item is never also crossed out: a tick, from any app version,
-- clears the cross-out, and a cross-out sent for a ticked item is dropped rather
-- than refused, so a stale offline edit can't fail on every retry. A name
-- without a time is dropped the same way. Unticking restores nothing.
--
-- The column list covers every write that can break the rule: an UPDATE that
-- names none of the three columns keeps them as they were (an older app's
-- PATCH or merge-duplicates upsert sends no cross-out keys, so it keeps a
-- cross-out unless it ticks the item). BEFORE triggers on list_items fire in
-- name order (list_items_added_by, list_items_assignee, list_items_cross_out,
-- trg_list_items_stamp, trg_list_items_updated_at); none of the others reads or
-- writes these columns, so the order doesn't matter. Account deletion's
-- handover sets only user_id, so it never fires this. SECURITY INVOKER: it
-- reads no table.
CREATE FUNCTION public.list_items_cross_out() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.is_checked THEN NEW.crossed_out_at := NULL; END IF;
  IF NEW.crossed_out_at IS NULL THEN NEW.crossed_out_by := NULL; END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_cross_out() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_cross_out
  BEFORE INSERT OR UPDATE OF is_checked, crossed_out_at, crossed_out_by ON public.list_items
  FOR EACH ROW EXECUTE FUNCTION public.list_items_cross_out();

-- ── "Everything's done 🎉" ignores crossed-out items ─────────────────────────

-- As in 20261106120000, with all_done also skipping crossed-out items: a list
-- whose only unticked items are crossed out is done. Nothing else changes, and
-- CREATE OR REPLACE keeps the owner; SECURITY DEFINER, search_path and the
-- grants are as before.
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
                              WHERE li.list_id = p_list AND li.deleted_at IS NULL AND NOT li.is_checked
                                AND li.crossed_out_at IS NULL),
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
