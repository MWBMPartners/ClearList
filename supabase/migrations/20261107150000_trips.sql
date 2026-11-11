-- Trips and itineraries (holiday plan M5, 7 November 2026). A list can be a
-- trip (layout 'itinerary') holding stops, and stops can hold sub-stops: at
-- most three levels, one owner for the whole tree. Items gain plan fields: a
-- local day, times, a place, a booking reference, a cost and the travel mode
-- to the next plan (M6).
--
-- Sharing a trip shares the whole tree. Memberships (list_shares) and invites
-- exist only on the root, and every policy on list content resolves a list to
-- its root (clearlist_tree_role). Older apps enumerate shared lists through
-- their own list_shares rows, so they see the trip and its own items, never
-- its stops. Only the owner shapes a tree; a non-owner's write keeps the old
-- shape, as grocery_lists_guard_owner_columns does for pin/archive/delete.
--
-- Step A. Non-destructive: nullable columns with CHECKs, four trigger
-- functions, two helpers, rewritten policy expressions with the same meaning
-- for every existing list (root_list_id is NULL everywhere until a client
-- makes a tree), and three function bodies that now resolve the root. Apps
-- send the new columns only once a list or item uses them; older apps never
-- send them. Realtime publishes both tables without a column list, so the new
-- columns reach subscribers with no publication change.

-- ── Tree columns ────────────────────────────────────────────────────────────

ALTER TABLE public.grocery_lists
  ADD COLUMN layout text CONSTRAINT grocery_lists_layout_format CHECK (layout ~ '^[a-z]{1,32}$'),
  ADD COLUMN parent_list_id uuid
    CONSTRAINT grocery_lists_parent_fk REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  ADD COLUMN root_list_id uuid
    CONSTRAINT grocery_lists_root_fk REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  ADD COLUMN sort_order_in_parent integer
    CONSTRAINT grocery_lists_sort_order_in_parent_range CHECK (sort_order_in_parent BETWEEN -1000000 AND 1000000),
  -- A root has neither; a child has both, and neither is itself.
  ADD CONSTRAINT grocery_lists_tree_shape CHECK (
    (parent_list_id IS NULL) = (root_list_id IS NULL)
    AND (parent_list_id IS NOT NULL OR sort_order_in_parent IS NULL)
    AND parent_list_id IS DISTINCT FROM id
    AND root_list_id IS DISTINCT FROM id);

-- Tree pulls (root_list_id=eq.<root>), size checks and the FK cascades.
CREATE INDEX idx_grocery_lists_root ON public.grocery_lists (root_list_id) WHERE root_list_id IS NOT NULL;
CREATE INDEX idx_grocery_lists_parent ON public.grocery_lists (parent_list_id) WHERE parent_list_id IS NOT NULL;

-- ── Plan columns ────────────────────────────────────────────────────────────

-- The place columns and their CHECKs are grocery_lists' (20261107140000),
-- under the same names.
ALTER TABLE public.list_items
  ADD COLUMN start_at timestamptz
    -- As grocery_lists_event_at_finite (20261107140100): no app reads 'infinity'.
    CONSTRAINT list_items_start_at_finite CHECK (isfinite(start_at)),
  ADD COLUMN end_at timestamptz
    CONSTRAINT list_items_end_at_finite CHECK (isfinite(end_at)),
  ADD COLUMN duration_minutes integer
    CONSTRAINT list_items_duration_range CHECK (duration_minutes BETWEEN 1 AND 10080),
  ADD COLUMN day_date date
    CONSTRAINT list_items_day_date_range CHECK (day_date BETWEEN DATE '1970-01-01' AND DATE '9999-12-31'),
  ADD COLUMN place_name text
    CONSTRAINT list_items_place_name_length CHECK (char_length(place_name) BETWEEN 1 AND 200),
  ADD COLUMN place_address text
    CONSTRAINT list_items_place_address_length CHECK (char_length(place_address) BETWEEN 1 AND 500),
  ADD COLUMN place_lat double precision
    CONSTRAINT list_items_place_lat_range CHECK (place_lat BETWEEN -90 AND 90),
  ADD COLUMN place_lng double precision
    CONSTRAINT list_items_place_lng_range CHECK (place_lng BETWEEN -180 AND 180),
  ADD COLUMN place_maps_id text
    CONSTRAINT list_items_place_maps_id_format CHECK (place_maps_id ~ '^[!-~]{1,200}$'),
  ADD COLUMN place_tz text
    CONSTRAINT list_items_place_tz_format
    CHECK (char_length(place_tz) <= 64 AND place_tz ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  ADD COLUMN booking_ref text
    CONSTRAINT list_items_booking_ref_format
    CHECK (char_length(booking_ref) BETWEEN 1 AND 200 AND booking_ref !~ '[\u0001-\u001f\u007f-\u009f]'),
  ADD COLUMN cost_minor bigint
    CONSTRAINT list_items_cost_range CHECK (cost_minor BETWEEN 0 AND 1000000000),
  ADD COLUMN currency text
    CONSTRAINT list_items_currency_format CHECK (currency ~ '^[A-Z]{3}$'),
  ADD COLUMN travel_mode_to_next text
    CONSTRAINT list_items_travel_mode_format CHECK (travel_mode_to_next ~ '^[a-z]{1,16}$'),
  -- As grocery_lists_place_complete (20261107140000): a name and both coordinates, or nothing.
  ADD CONSTRAINT list_items_place_complete CHECK (
    (place_name IS NULL) = (place_lat IS NULL)
    AND (place_lat IS NULL) = (place_lng IS NULL)
    AND (place_name IS NOT NULL OR (place_address IS NULL AND place_maps_id IS NULL AND place_tz IS NULL))),
  ADD CONSTRAINT list_items_cost_pair CHECK ((cost_minor IS NULL) = (currency IS NULL));

-- An end needs a start and can't precede it or run past a week; with an end,
-- a duration is redundant. Dropped rather than refused, so a stale offline
-- edit from any app version can't fail on every retry (M4 decision 3). The
-- apps apply the same rule first (ServerBounds.planTimes). BEFORE triggers on
-- list_items fire in name order (list_items_added_by, list_items_assignee,
-- list_items_cross_out, this one, trg_list_items_stamp,
-- trg_list_items_updated_at); none of the others reads or writes these
-- columns. SECURITY INVOKER: it reads no table.
CREATE FUNCTION public.list_items_plan_times() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.end_at IS NOT NULL AND (NEW.start_at IS NULL OR NEW.end_at < NEW.start_at
                                 OR NEW.end_at > NEW.start_at + interval '7 days') THEN
    NEW.end_at := NULL;
  END IF;
  IF NEW.end_at IS NOT NULL AND NEW.duration_minutes IS NOT NULL THEN
    NEW.duration_minutes := NULL;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_plan_times() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_plan_times BEFORE INSERT OR UPDATE OF start_at, end_at, duration_minutes
  ON public.list_items FOR EACH ROW EXECUTE FUNCTION public.list_items_plan_times();

-- ── Who may reach a list: its tree's root decides ───────────────────────────

-- The caller's role on the tree p_list belongs to: 'owner' for the owner (the
-- whole tree has one owner), else their list_shares role on the root, else
-- NULL. Policies call it per row: one primary-key lookup and one unique-index
-- lookup, as is_list_owner + is_list_member cost before. It answers only for
-- auth.uid(), so it can't probe anyone else's membership, and NULL both for a
-- list the caller isn't on and for one that doesn't exist.
CREATE FUNCTION public.clearlist_tree_role(p_list uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = (SELECT auth.uid()) THEN 'owner'
              ELSE (SELECT s.role FROM public.list_shares s
                    WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = (SELECT auth.uid())) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND (SELECT auth.uid()) IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_tree_role(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_tree_role(uuid) TO authenticated, service_role;

-- The same for any user. Internal: only definer code calls it (triggers,
-- list-notify, M7's bills), so clients can't probe others' memberships. It
-- doesn't look at deleted_at; callers that care check it themselves.
CREATE FUNCTION public.clearlist_list_role(p_list uuid, p_user uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = p_user THEN 'owner'
              ELSE (SELECT s.role FROM public.list_shares s
                    WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = p_user) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND p_user IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_list_role(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_list_role(uuid, uuid) TO service_role;

-- Same names, same roles, same answers for every list that isn't in a tree.
-- grocery_lists uses the row's own root, so it needs no extra lookup.
ALTER POLICY "grocery_lists: read" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.is_list_member(COALESCE(root_list_id, id), (SELECT auth.uid())));
ALTER POLICY "grocery_lists: update" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor']))
  WITH CHECK (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor']));
-- "grocery_lists: owner insert" (user_id = auth.uid()) and "owner delete" are
-- unchanged: only the owner creates lists, stops included.
ALTER POLICY "list_items: read" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IS NOT NULL);
ALTER POLICY "list_items: insert" ON public.list_items
  WITH CHECK (user_id = (SELECT auth.uid()) AND public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_items: update" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IN ('owner', 'editor'))
  WITH CHECK (public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_items: delete" ON public.list_items
  USING (public.clearlist_tree_role(list_id) IN ('owner', 'editor'));
ALTER POLICY "list_activity: member read" ON public.list_activity
  USING (public.clearlist_tree_role(list_id) IS NOT NULL);
ALTER POLICY "list_activity: member insert" ON public.list_activity
  WITH CHECK (user_id = (SELECT auth.uid()) AND public.clearlist_tree_role(list_id) IS NOT NULL);
-- list_shares, share_invites and list_rsvps keep their policies: their rows
-- exist only on roots (list_shares_tree_root below), and RSVPs are the trip's.

-- ── Only the owner shapes a tree ────────────────────────────────────────────

-- Runs for writes of the four tree columns. A non-owner's write keeps the old
-- values (no app sends them, but a stale full row could). For the owner:
-- roots get no root, order or (with live stops) a cleared layout; a child's
-- parent must be a trip node of the same owner, at most two deep, and the
-- child gets the parent's root, the itinerary layout and, under a deleted
-- parent, the parent's deletion. Moving is for lists without children only,
-- which rules out cycles and subtree rewrites; a shared list can't move in.
-- The parent row is locked FOR SHARE, so a concurrent move of that parent
-- (which takes a row lock) waits, and the depth check reads committed shape.
-- Violations raise 23514 'clearlist_tree: …' with a HINT the apps read.
--
-- The owner compared with the parent's is the row's final user_id: this
-- trigger sorts before trg_grocery_lists_stamp, which pins user_id to its old
-- value for end users, so on their UPDATEs NEW.user_id is only what the client
-- sent and OLD.user_id is what will be stored. FK checks bypass RLS, so the
-- guard (definer) checks the parent's owner itself.
CREATE FUNCTION public.grocery_lists_tree_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_owner uuid;
  v_parent record;
  v_moved boolean;
BEGIN
  IF TG_OP = 'UPDATE' AND v_uid IS NOT NULL AND OLD.user_id IS DISTINCT FROM v_uid THEN
    NEW.layout := OLD.layout; NEW.parent_list_id := OLD.parent_list_id;
    NEW.root_list_id := OLD.root_list_id; NEW.sort_order_in_parent := OLD.sort_order_in_parent;
    RETURN NEW;
  END IF;
  v_owner := CASE WHEN TG_OP = 'UPDATE' AND v_uid IS NOT NULL THEN OLD.user_id ELSE NEW.user_id END;
  v_moved := TG_OP = 'INSERT' OR NEW.parent_list_id IS DISTINCT FROM OLD.parent_list_id;
  IF TG_OP = 'UPDATE' AND v_moved
     AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id) THEN
    RAISE EXCEPTION 'clearlist_tree: only a list without stops can move' USING ERRCODE = '23514', HINT = 'has_children';
  END IF;

  IF NEW.parent_list_id IS NULL THEN
    NEW.root_list_id := NULL;
    NEW.sort_order_in_parent := NULL;
    IF NEW.layout IS DISTINCT FROM 'itinerary' AND TG_OP = 'UPDATE'
       AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id AND c.deleted_at IS NULL) THEN
      NEW.layout := 'itinerary';
    END IF;
    RETURN NEW;
  END IF;

  SELECT l.id, l.user_id, l.layout, l.parent_list_id, l.root_list_id, l.deleted_at INTO v_parent
  FROM public.grocery_lists l WHERE l.id = NEW.parent_list_id FOR SHARE;
  IF NOT FOUND OR (v_moved AND TG_OP = 'UPDATE' AND v_parent.deleted_at IS NOT NULL) THEN
    RAISE EXCEPTION 'clearlist_tree: the trip or stop is gone' USING ERRCODE = '23514', HINT = 'parent_missing';
  END IF;
  IF v_parent.user_id IS DISTINCT FROM v_owner THEN
    RAISE EXCEPTION 'clearlist_tree: a stop belongs to its trip''s owner' USING ERRCODE = '23514', HINT = 'other_owner';
  END IF;
  IF v_parent.layout IS DISTINCT FROM 'itinerary' THEN
    RAISE EXCEPTION 'clearlist_tree: stops go in trips' USING ERRCODE = '23514', HINT = 'not_a_trip';
  END IF;
  -- The parent is a root (child at depth 2), a stop of the root (depth 3), or deeper (refused).
  IF v_parent.parent_list_id IS NOT NULL AND v_parent.parent_list_id IS DISTINCT FROM v_parent.root_list_id THEN
    RAISE EXCEPTION 'clearlist_tree: trips go three levels deep' USING ERRCODE = '23514', HINT = 'too_deep';
  END IF;
  NEW.root_list_id := COALESCE(v_parent.root_list_id, v_parent.id);
  NEW.layout := 'itinerary';
  IF v_moved THEN
    IF EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = NEW.id) THEN
      RAISE EXCEPTION 'clearlist_tree: a shared list can''t become a stop' USING ERRCODE = '23514', HINT = 'shared';
    END IF;
    IF (SELECT count(*) FROM public.grocery_lists c
        WHERE c.root_list_id = NEW.root_list_id AND c.deleted_at IS NULL AND c.id <> NEW.id) >= 49 THEN
      RAISE EXCEPTION 'clearlist_tree: a trip holds at most 50 lists' USING ERRCODE = '23514', HINT = 'too_many';
    END IF;
    IF TG_OP = 'INSERT' AND v_parent.deleted_at IS NOT NULL THEN
      NEW.deleted_at := COALESCE(NEW.deleted_at, v_parent.deleted_at);
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_tree_guard() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_tree_guard
  BEFORE INSERT OR UPDATE OF layout, parent_list_id, root_list_id, sort_order_in_parent
  ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION public.grocery_lists_tree_guard();

-- Deleting a trip or stop (owner-only deleted_at) deletes its live stops, and
-- a deleted stop's plans are tombstoned for every member. A top-level list's
-- own items are left to the client, as before (API_CONTRACT §5.10). Runs with
-- the caller's rights: the owner may update the whole tree; the recursion
-- stops at depth 3.
CREATE FUNCTION public.grocery_lists_tree_delete() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  UPDATE public.grocery_lists SET deleted_at = NEW.deleted_at
  WHERE parent_list_id = NEW.id AND deleted_at IS NULL;
  IF NEW.parent_list_id IS NOT NULL THEN
    UPDATE public.list_items SET deleted_at = NEW.deleted_at WHERE list_id = NEW.id AND deleted_at IS NULL;
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_tree_delete() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_tree_delete AFTER UPDATE OF deleted_at ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL)
  EXECUTE FUNCTION public.grocery_lists_tree_delete();

-- A stop is shared with its trip: no membership or invite of its own. An
-- older app that tries (sharing a stop it shows as a plain list) gets this
-- message. Refused, not dropped: dropping would report a share that never
-- happened. The list row is locked FOR SHARE, so a concurrent move of that
-- list into a tree (a row lock) either waits for this row and then sees it
-- (the guard's 'shared'), or commits first and this sees the new parent.
CREATE FUNCTION public.list_shares_tree_root() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_stop boolean;
BEGIN
  SELECT l.parent_list_id IS NOT NULL INTO v_stop
  FROM public.grocery_lists l WHERE l.id = NEW.list_id FOR SHARE;
  IF v_stop THEN
    RAISE EXCEPTION 'Share the whole trip instead.' USING ERRCODE = '42501', HINT = 'share_root';
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_tree_root() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_tree_root();
CREATE TRIGGER share_invites_tree_root BEFORE INSERT OR UPDATE OF list_id ON public.share_invites
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_tree_root();

-- ── Bodies that now resolve the root ────────────────────────────────────────

-- As in 20261017120000, with membership read through the tree's root.
CREATE OR REPLACE FUNCTION public.list_items_assignee() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_name text;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.assignee_id IS NOT DISTINCT FROM OLD.assignee_id
     AND NEW.assignee_name IS NOT DISTINCT FROM OLD.assignee_name THEN
    RETURN NEW;
  END IF;
  NEW.assignee_name := left(NULLIF(trim(NEW.assignee_name), ''), 200);
  IF NEW.assignee_id IS NOT NULL THEN
    IF public.clearlist_list_role(NEW.list_id, NEW.assignee_id) IS NOT NULL THEN
      SELECT left(NULLIF(trim(p.display_name), ''), 200) INTO v_name
      FROM public.clearlist_profiles p WHERE p.id = NEW.assignee_id;
      NEW.assignee_name := COALESCE(v_name, NEW.assignee_name, 'Member');
    ELSE
      NEW.assignee_id := NULL;
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_assignee() FROM PUBLIC, anon, authenticated;

-- As in 20261017120000: leaving a trip releases the leaver's plans in every stop.
CREATE OR REPLACE FUNCTION public.list_shares_release_assignments() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    UPDATE public.list_items SET assignee_id = NULL, assignee_name = NULL
    WHERE assignee_id = OLD.user_id
      AND list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = OLD.list_id OR l.root_list_id = OLD.list_id);
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_assignments() FROM PUBLIC, anon, authenticated;

-- As in 20261106120000, with the actor's role, the audience and mutes read on
-- the trip's root. The body is 20261107130000's (all_done skips crossed-out
-- items), changed only there: items, the rate-limit key and the batch rows
-- stay on p_list. CREATE OR REPLACE keeps the owner; SECURITY DEFINER,
-- search_path and the grants are as before.
CREATE OR REPLACE FUNCTION public.clearlist_prepare_list_notification(p_list uuid, p_actor uuid, p_kind text,
  p_items uuid[] DEFAULT '{}')
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list record;
  v_root uuid;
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
  SELECT l.id, l.name, l.emoji, l.list_type, l.user_id, COALESCE(l.root_list_id, l.id) AS root INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  v_root := v_list.root;
  IF NOT FOUND OR NOT public.clearlist_user_active(p_actor) OR NOT (v_list.user_id = p_actor OR EXISTS (
      SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_actor AND s.role IN ('owner', 'editor'))) THEN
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
        AND d.user_id IN (SELECT v_list.user_id UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = v_root)
        AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = d.user_id AND s.alerts_muted)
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
      AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = pp.assignee_id AND s.alerts_muted)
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
