-- List groups (docs/groups/DESIGN.md §2.1-§2.4, §3.1; scope docs/groups/SCOPE.md A-B; contract
-- android/docs/API_CONTRACT.md §2.1, §2.3, §2.4, §3.1, §3.2, §3.28, §3.31-§3.37).
--
-- NOT APPLIED to any database. The owner applies it (scope 37), before 20261219100100 and before any app
-- build that sends group_id (supabase/ROLLOUT.md, "List groups"). Pre-check: no row has layout = 'group'.
--
-- A group is a top-level grocery_lists row with layout = 'group'. A list joins it through the new column
-- group_id (never parent_list_id: both released apps file any row with a parent as a trip stop). Groups are
-- one level deep, have one owner (every grouped list has the group's user_id) and hold at most 50 live lists.
-- Memberships and invites sit either on the group root (every list in the group, present and future) or on
-- one grouped list (that list only); a person's role on a list is the higher of the two. Trips are untouched.
--
-- Delegated admins (trip_admins) now exist on every top-level root that isn't itself in a group: trips (as
-- before), groups, and plain shared lists (lead decision P2). A grouped list's admins are its group's.
-- Trip AI keeps its own check (clearlist_trip_ai_manager reads layout 'itinerary'), so no new admin gets AI
-- powers. A root holds at most 50 memberships for new joins (P3); nobody already on a list is removed.
--
-- Older apps keep working (DESIGN §2.7). They never send group_id, so a full-row write keeps it. A member of
-- a shared group sees its root as one plain list, as a trip's members did before they knew trips; a list
-- shared on its own inside a group is a plain list to them. An older owner app that makes a grouped list a
-- trip or a stop is refused with the 'clearlist_tree: ' prefix (hint in_group) that both apps already handle by
-- snapping the structure back. Deleting a group root, from any app, keeps its lists (they leave the group).
--
-- Step A. Non-destructive and re-runnable: one nullable column with a CHECK and an index, new trigger
-- functions and RPCs, rewritten policy expressions with the same answers for every list outside a group, and
-- function bodies replaced in place (same signatures, security and grants). No row changes.

-- ── The column ──────────────────────────────────────────────────────────────

ALTER TABLE public.grocery_lists
  ADD COLUMN IF NOT EXISTS group_id uuid CONSTRAINT grocery_lists_group_fk REFERENCES public.grocery_lists(id) ON DELETE SET NULL;
ALTER TABLE public.grocery_lists DROP CONSTRAINT IF EXISTS grocery_lists_group_shape;
-- A grouped list is top level and is neither a trip nor a group; a group is top level.
ALTER TABLE public.grocery_lists ADD CONSTRAINT grocery_lists_group_shape CHECK (
  group_id IS DISTINCT FROM id
  AND (group_id IS NULL OR (parent_list_id IS NULL AND layout IS DISTINCT FROM 'itinerary' AND layout IS DISTINCT FROM 'group'))
  AND (layout IS DISTINCT FROM 'group' OR parent_list_id IS NULL));
-- Group pulls (group_id=eq.<G>), the list count, and the foreign key's SET NULL.
CREATE INDEX IF NOT EXISTS idx_grocery_lists_group ON public.grocery_lists (group_id) WHERE group_id IS NOT NULL;
-- Realtime publishes grocery_lists without a column list: the column reaches subscribers as it is.

-- ── Roles: the higher of the root's and the group's ─────────────────────────

-- owner > editor > viewer; NULL when neither is set.
CREATE OR REPLACE FUNCTION public.clearlist_role_max(a text, b text) RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN 'owner' IN (a, b) THEN 'owner' WHEN 'editor' IN (a, b) THEN 'editor'
              WHEN 'viewer' IN (a, b) THEN 'viewer' END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_role_max(text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_role_max(text, text) TO service_role;

-- As in 20261107150000, plus the caller's role on the list's group. A stop never has a group_id and a
-- grouped list is its own root, so this is exact for every list. The same answers as before for every list
-- outside a group (group_id NULL finds no row).
CREATE OR REPLACE FUNCTION public.clearlist_tree_role(p_list uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = (SELECT auth.uid()) THEN 'owner'
              ELSE public.clearlist_role_max(
                (SELECT s.role FROM public.list_shares s
                 WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = (SELECT auth.uid())),
                (SELECT s.role FROM public.list_shares s
                 WHERE s.list_id = l.group_id AND s.user_id = (SELECT auth.uid()))) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND (SELECT auth.uid()) IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_tree_role(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_tree_role(uuid) TO authenticated, service_role;

-- The same for any user (internal).
CREATE OR REPLACE FUNCTION public.clearlist_list_role(p_list uuid, p_user uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE WHEN l.user_id = p_user THEN 'owner'
              ELSE public.clearlist_role_max(
                (SELECT s.role FROM public.list_shares s WHERE s.list_id = COALESCE(l.root_list_id, l.id) AND s.user_id = p_user),
                (SELECT s.role FROM public.list_shares s WHERE s.list_id = l.group_id AND s.user_id = p_user)) END
  FROM public.grocery_lists l
  WHERE l.id = p_list AND p_user IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_list_role(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_list_role(uuid, uuid) TO service_role;

-- ── Policies that read memberships directly ─────────────────────────────────

-- As in 20261107150000, plus a membership on the row's group. list_items, list_activity and the bill tables
-- follow through clearlist_tree_role / clearlist_list_role; list_shares and share_invites stay per
-- membership row (a list-only member never reads the group's memberships or invites).
ALTER POLICY "grocery_lists: read" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.is_list_member(COALESCE(root_list_id, id), (SELECT auth.uid()))
         OR (group_id IS NOT NULL AND public.is_list_member(group_id, (SELECT auth.uid()))));
ALTER POLICY "grocery_lists: update" ON public.grocery_lists
  USING (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor'])
         OR (group_id IS NOT NULL AND public.has_list_role(group_id, (SELECT auth.uid()), ARRAY['owner', 'editor'])))
  WITH CHECK (user_id = (SELECT auth.uid())
         OR public.has_list_role(COALESCE(root_list_id, id), (SELECT auth.uid()), ARRAY['owner', 'editor'])
         OR (group_id IS NOT NULL AND public.has_list_role(group_id, (SELECT auth.uid()), ARRAY['owner', 'editor'])));
ALTER POLICY "list_rsvps: member read" ON public.list_rsvps
  USING (public.clearlist_tree_role(list_id) IS NOT NULL);

-- As in 20261019120000, with the membership read as the effective role.
CREATE OR REPLACE FUNCTION public.clearlist_set_rsvp(p_list uuid, p_status text)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_list IS NULL OR (p_status IS NOT NULL AND p_status NOT IN ('going', 'maybe', 'not_going')) THEN
    RAISE EXCEPTION 'Invalid reply' USING ERRCODE = '22023';
  END IF;
  IF public.clearlist_list_role(p_list, auth.uid()) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF p_status IS NULL THEN
    DELETE FROM public.list_rsvps WHERE list_id = p_list AND user_id = auth.uid();
  ELSE
    INSERT INTO public.list_rsvps (list_id, user_id, status) VALUES (p_list, auth.uid(), p_status)
    ON CONFLICT (list_id, user_id) DO UPDATE SET status = EXCLUDED.status, updated_at = now();
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_set_rsvp(uuid, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_set_rsvp(uuid, text) TO authenticated;

-- ── The group guard (D2, D3, D5, D13, D15) ──────────────────────────────────

-- Runs for writes of group_id, layout, parent_list_id and user_id, before grocery_lists_tree_guard (name
-- order). Two triggers share it: 'client' for a statement a client role runs, 'server' for definer code and
-- the service role (a trigger's WHEN sees the statement's current_user; the function, being definer, can't).
-- 1. A client's UPDATE of someone else's list keeps group_id (the tree guard keeps the rest).
-- 2. The final owner: OLD.user_id for a client's UPDATE (trg_grocery_lists_stamp pins it), else NEW.user_id.
-- 3. A group keeps its layout while any list names it.
-- 4. A group stays at the top level, and a list with stops never becomes one.
-- 5. A list in a group is never a trip or a stop.
-- 6. Its group is a live top-level group of the same owner (a handover writing the whole group at once names
--    it in clearlist.owner_transfer). The group row is locked FOR NO KEY UPDATE, the lock the touch below
--    takes on a move: under a share lock, two moves into one group would deadlock at their touches, and could
--    both pass the count of 7.
-- 7. On a move (an INSERT, or group_id changed): not straight from another group, not into a deleted group (an
--    INSERT there is kept outside the group instead), not with stops, not with bills (UPDATE), and at most 50
--    live lists per group.
-- A client's move out of a group with bills is refused too (clearlist_group_remove_list checks it itself).
-- Every refusal is 23514 'clearlist_tree: …' with a HINT, as the tree guard's: both apps drop the structure
-- part of a refused write and snap back.
CREATE OR REPLACE FUNCTION public.grocery_lists_group_guard() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_client boolean := TG_ARGV[0] = 'client';
  v_owner uuid;
  v_moved boolean;
  v_group record;
BEGIN
  IF v_client AND TG_OP = 'UPDATE' AND OLD.user_id IS DISTINCT FROM auth.uid() THEN
    NEW.group_id := OLD.group_id;
    RETURN NEW;
  END IF;
  v_owner := CASE WHEN v_client AND TG_OP = 'UPDATE' THEN OLD.user_id ELSE NEW.user_id END;
  v_moved := TG_OP = 'INSERT' OR NEW.group_id IS DISTINCT FROM OLD.group_id;

  IF TG_OP = 'UPDATE' AND OLD.layout = 'group' AND NEW.layout IS DISTINCT FROM 'group'
     AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.group_id = NEW.id) THEN
    NEW.layout := 'group';
  END IF;
  IF NEW.layout = 'group' THEN
    IF NEW.parent_list_id IS NOT NULL OR NEW.group_id IS NOT NULL THEN
      RAISE EXCEPTION 'clearlist_tree: a group stays at the top level' USING ERRCODE = '23514', HINT = 'group_top_level';
    END IF;
    IF (TG_OP = 'INSERT' OR OLD.layout IS DISTINCT FROM 'group')
       AND EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id) THEN
      RAISE EXCEPTION 'clearlist_tree: a list with stops can''t become a group' USING ERRCODE = '23514', HINT = 'has_children';
    END IF;
  END IF;

  IF NEW.group_id IS NULL THEN
    IF v_client AND TG_OP = 'UPDATE' AND OLD.group_id IS NOT NULL
       AND (EXISTS (SELECT 1 FROM public.bills b WHERE b.list_id = OLD.id)
            OR EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.list_id = OLD.id)) THEN
      RAISE EXCEPTION 'clearlist_tree: a list with bills can''t leave its group' USING ERRCODE = '23514', HINT = 'has_bills';
    END IF;
    RETURN NEW;
  END IF;

  IF NEW.parent_list_id IS NOT NULL OR NEW.layout IS NOT DISTINCT FROM 'itinerary' THEN
    RAISE EXCEPTION 'clearlist_tree: a list in a group can''t be a trip or a stop' USING ERRCODE = '23514', HINT = 'in_group';
  END IF;
  -- Staying in its group with the same owner: nothing more to check (and the group row isn't locked). A handover
  -- writes the group and its lists in one statement, in no set order: nothing to check either.
  IF NOT v_moved AND (v_owner IS NOT DISTINCT FROM OLD.user_id
                      OR current_setting('clearlist.owner_transfer', true) IS NOT DISTINCT FROM NEW.group_id::text) THEN
    RETURN NEW;
  END IF;

  SELECT g.id, g.user_id, g.layout, g.parent_list_id, g.deleted_at INTO v_group
  FROM public.grocery_lists g WHERE g.id = NEW.group_id FOR NO KEY UPDATE;
  IF NOT FOUND OR v_group.layout IS DISTINCT FROM 'group' OR v_group.parent_list_id IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_tree: not a group' USING ERRCODE = '23514', HINT = 'not_a_group';
  END IF;
  IF v_group.user_id IS DISTINCT FROM v_owner
     AND current_setting('clearlist.owner_transfer', true) IS DISTINCT FROM NEW.group_id::text THEN
    RAISE EXCEPTION 'clearlist_tree: a list in a group belongs to its group''s owner' USING ERRCODE = '23514', HINT = 'other_owner';
  END IF;

  IF v_moved THEN
    IF TG_OP = 'UPDATE' AND OLD.group_id IS NOT NULL THEN
      RAISE EXCEPTION 'clearlist_tree: take the list out of its group first' USING ERRCODE = '23514', HINT = 'in_other_group';
    END IF;
    IF v_group.deleted_at IS NOT NULL THEN
      -- A row a device created offline in a group deleted meanwhile (or re-sends after that) is kept, outside the
      -- group, as the group's delete left its other lists. Moving an existing list in is refused.
      IF TG_OP = 'INSERT' THEN
        NEW.group_id := NULL;
        RETURN NEW;
      END IF;
      RAISE EXCEPTION 'clearlist_tree: the group is gone' USING ERRCODE = '23514', HINT = 'group_missing';
    END IF;
    IF EXISTS (SELECT 1 FROM public.grocery_lists c WHERE c.parent_list_id = NEW.id) THEN
      RAISE EXCEPTION 'clearlist_tree: only a list without stops can join a group' USING ERRCODE = '23514', HINT = 'has_children';
    END IF;
    IF TG_OP = 'UPDATE' AND (EXISTS (SELECT 1 FROM public.bills b WHERE b.list_id = OLD.id)
                             OR EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.list_id = OLD.id)) THEN
      RAISE EXCEPTION 'clearlist_tree: a list with bills can''t join a group' USING ERRCODE = '23514', HINT = 'has_bills';
    END IF;
    IF (SELECT count(*) FROM public.grocery_lists c
        WHERE c.group_id = NEW.group_id AND c.deleted_at IS NULL AND c.id <> NEW.id) >= 50 THEN
      RAISE EXCEPTION 'clearlist_tree: a group holds at most 50 lists' USING ERRCODE = '23514', HINT = 'too_many';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_group_guard() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_group_guard ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_guard
  BEFORE INSERT OR UPDATE OF group_id, layout, parent_list_id, user_id ON public.grocery_lists
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.grocery_lists_group_guard('client');
DROP TRIGGER IF EXISTS grocery_lists_group_guard_server ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_guard_server
  BEFORE INSERT OR UPDATE OF group_id, layout, parent_list_id, user_id ON public.grocery_lists
  FOR EACH ROW WHEN (current_user NOT IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.grocery_lists_group_guard('server');

-- Deleting a group root (owner-only deleted_at, from any app version) keeps its live lists: they leave the
-- group and stay the owner's top-level lists with their own memberships (D17). Lists already deleted keep
-- their group_id. "Delete the group and its lists" is the app deleting each list first.
CREATE OR REPLACE FUNCTION public.grocery_lists_group_delete() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  UPDATE public.grocery_lists SET group_id = NULL WHERE group_id = NEW.id AND deleted_at IS NULL;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_group_delete() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_group_delete ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_delete AFTER UPDATE OF deleted_at ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL AND NEW.layout = 'group')
  EXECUTE FUNCTION public.grocery_lists_group_delete();

-- A list that leaves its group (or moves) releases, for the people who lost every role on it, their
-- assignments and their RSVPs (D14), as leaving a list does.
CREATE OR REPLACE FUNCTION public.grocery_lists_group_release() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  UPDATE public.list_items li SET assignee_id = NULL, assignee_name = NULL
  WHERE li.list_id = NEW.id AND li.assignee_id IS NOT NULL
    AND public.clearlist_list_role(NEW.id, li.assignee_id) IS NULL;
  DELETE FROM public.list_rsvps r
  WHERE r.list_id = NEW.id AND public.clearlist_list_role(NEW.id, r.user_id) IS NULL;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_group_release() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_group_release ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_release AFTER UPDATE OF group_id ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.group_id IS NOT NULL AND NEW.group_id IS DISTINCT FROM OLD.group_id)
  EXECUTE FUNCTION public.grocery_lists_group_release();

-- ── The group's channel hears every move (GB-02) ────────────────────────────

-- A list that joins or leaves a live group touches the group's row in the same transaction, so the group's
-- channel (realtime:coop:<G>, binding id=eq.G) carries an UPDATE of G that every member of G may read. The
-- list's own row can't tell them: once it has left, its new row fails the binding group_id=eq.G and the read
-- policy of anyone who reached it only through G, and grocery_lists keeps no old row (replica identity
-- default). Every path: clearlist_group_add_list / _remove_list, an owner's direct write, a handover taking a
-- grouped list out, a list created in a group, a hard delete. A soft delete or an archive keeps group_id, so
-- that row still arrives through group_id=eq.G; a deleted group isn't touched (its own row was the event).
-- The touch names no column the triggers here watch, so it fires nothing further: no loop. last_modified_by
-- is the mover, or null on a server path, so no member's app drops the event as its own echo. To an older
-- app the group is a plain list whose row was saved with nothing visible changed.
CREATE OR REPLACE FUNCTION public.grocery_lists_group_touch() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_groups uuid[];
BEGIN
  v_groups := CASE TG_OP WHEN 'INSERT' THEN ARRAY[NEW.group_id] WHEN 'DELETE' THEN ARRAY[OLD.group_id]
                         ELSE ARRAY[OLD.group_id, NEW.group_id] END;
  UPDATE public.grocery_lists g SET updated_at = now(), last_modified_by = auth.uid()
  WHERE g.id = ANY (v_groups) AND g.deleted_at IS NULL;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_group_touch() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_group_touch ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_touch AFTER UPDATE ON public.grocery_lists
  FOR EACH ROW WHEN (NEW.group_id IS DISTINCT FROM OLD.group_id)
  EXECUTE FUNCTION public.grocery_lists_group_touch();
DROP TRIGGER IF EXISTS grocery_lists_group_touch_insert ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_touch_insert AFTER INSERT ON public.grocery_lists
  FOR EACH ROW WHEN (NEW.group_id IS NOT NULL)
  EXECUTE FUNCTION public.grocery_lists_group_touch();
DROP TRIGGER IF EXISTS grocery_lists_group_touch_delete ON public.grocery_lists;
CREATE TRIGGER grocery_lists_group_touch_delete AFTER DELETE ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.group_id IS NOT NULL)
  EXECUTE FUNCTION public.grocery_lists_group_touch();

-- ── Admins (D9, P2) ─────────────────────────────────────────────────────────

-- Whether p_user is a delegated admin of p_root: a grant on a top-level root that isn't in a group, held
-- while their role there is editor. As in 20261217120000, without the trip-only condition (P2): trips,
-- groups and plain shared lists. A grouped list has no admins of its own (its group's are its admins).
CREATE OR REPLACE FUNCTION public.clearlist_delegated_admin(p_root uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN EXISTS (
    SELECT 1 FROM public.trip_admins a
    JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
    JOIN public.grocery_lists l ON l.id = a.trip_id
    WHERE a.trip_id = p_root AND a.user_id = p_user AND s.role = 'editor'
      AND l.parent_list_id IS NULL AND l.group_id IS NULL AND l.user_id <> p_user);
END;
$$;

-- Whether p_user manages p_root's members: its owner, one of its delegated admins, or (for a grouped list)
-- one of its live group's delegated admins, with an active account, on a live top-level list. For a trip
-- this is clearlist_trip_ai_manager's answer, as before.
CREATE OR REPLACE FUNCTION public.clearlist_member_admin(p_root uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN p_root IS NOT NULL AND p_user IS NOT NULL AND public.clearlist_user_active(p_user)
    AND EXISTS (SELECT 1 FROM public.grocery_lists l
                WHERE l.id = p_root AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
                  AND (l.user_id = p_user OR public.clearlist_delegated_admin(p_root, p_user)
                       OR (l.group_id IS NOT NULL AND public.clearlist_delegated_admin(l.group_id, p_user)
                           AND EXISTS (SELECT 1 FROM public.grocery_lists g WHERE g.id = l.group_id AND g.deleted_at IS NULL))));
END;
$$;

-- Whether p_user is an admin of p_list for its items (removals, List Rules approvals, the history): the
-- owner, a delegated admin of its root (a trip's admins on every stop), or of its group. Internal.
CREATE OR REPLACE FUNCTION public.clearlist_item_admin(p_list uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN p_list IS NOT NULL AND p_user IS NOT NULL AND public.clearlist_user_active(p_user)
    AND EXISTS (SELECT 1 FROM public.grocery_lists l
                WHERE l.id = p_list
                  AND (l.user_id = p_user OR public.clearlist_delegated_admin(COALESCE(l.root_list_id, l.id), p_user)
                       OR (l.group_id IS NOT NULL AND public.clearlist_delegated_admin(l.group_id, p_user))));
END;
$$;

-- As in 20261217120000, for any top-level root (P2): the delegated admin with the earliest grant, else the
-- member who joined first. A grouped list has no admins of its own, so its successor is its earliest member.
CREATE OR REPLACE FUNCTION public.clearlist_successor(p_root uuid, p_leaving uuid) RETURNS uuid
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_next uuid;
BEGIN
  SELECT a.user_id INTO v_next FROM public.trip_admins a
  JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
  JOIN public.grocery_lists l ON l.id = a.trip_id
  WHERE a.trip_id = p_root AND s.role = 'editor' AND l.parent_list_id IS NULL AND l.group_id IS NULL
    AND a.user_id <> l.user_id AND a.user_id IS DISTINCT FROM p_leaving AND public.clearlist_user_active(a.user_id)
  ORDER BY a.granted_at, a.user_id LIMIT 1;
  IF v_next IS NULL THEN
    SELECT s.user_id INTO v_next FROM public.list_shares s
    JOIN public.grocery_lists l ON l.id = s.list_id
    WHERE s.list_id = p_root AND s.user_id <> l.user_id AND s.user_id IS DISTINCT FROM p_leaving
      AND public.clearlist_user_active(s.user_id)
    ORDER BY s.joined_at, s.user_id LIMIT 1;
  END IF;
  RETURN v_next;
END;
$$;

-- A root that stops being one (moved under a trip), changes layout (a list made a trip, a trip or an empty
-- group made a plain list), joins a group, or changes owner drops every grant on it and every "Always allow"
-- for it as a shared trip. As in 20261216150000 / 20261217120000, for every root (P2). A handover keeps the
-- root's other admins and sorts the two owners' grants itself.
CREATE OR REPLACE FUNCTION public.grocery_lists_release_trip_admins() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF NEW.parent_list_id IS NULL AND NEW.group_id IS NOT DISTINCT FROM OLD.group_id
     AND NEW.layout IS NOT DISTINCT FROM OLD.layout
     AND current_setting('clearlist.owner_transfer', true) IS NOT DISTINCT FROM NEW.id::text THEN
    RETURN NULL;
  END IF;
  DELETE FROM public.trip_admins a WHERE a.trip_id = NEW.id;
  DELETE FROM public.trip_ai_consents c WHERE c.trip_id = NEW.id AND c.mode = 'shared';
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_release_trip_admins() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_release_trip_admins ON public.grocery_lists;
CREATE TRIGGER grocery_lists_release_trip_admins AFTER UPDATE OF parent_list_id, user_id, layout, group_id ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.parent_list_id IS NULL
                     AND (NEW.parent_list_id IS NOT NULL OR NEW.layout IS DISTINCT FROM OLD.layout
                          OR NEW.user_id IS DISTINCT FROM OLD.user_id
                          OR (NEW.group_id IS NOT NULL AND NEW.group_id IS DISTINCT FROM OLD.group_id)))
  EXECUTE FUNCTION public.grocery_lists_release_trip_admins();

-- ── Locks ───────────────────────────────────────────────────────────────────

-- As in 20261217120000, with a group's lists: with p_rows, the invites of p_root then of its grouped lists,
-- the memberships of p_root then of its grouped lists, the grants on p_root, then every list of the tree or
-- the group (deleted ones too), each in key order. A membership change on a grouped list takes its group's
-- key first (clearlist_group_key_lock), then its own.
CREATE OR REPLACE FUNCTION public.clearlist_members_lock(p_root uuid, p_rows boolean) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended('trip-admins:' || p_root::text, 0));
  IF p_rows THEN
    PERFORM 1 FROM public.share_invites i WHERE i.list_id = p_root ORDER BY i.id FOR UPDATE;
    PERFORM 1 FROM public.share_invites i
    WHERE i.list_id IN (SELECT g.id FROM public.grocery_lists g WHERE g.group_id = p_root) ORDER BY i.id FOR UPDATE;
    PERFORM 1 FROM public.list_shares s WHERE s.list_id = p_root ORDER BY s.id FOR UPDATE;
    PERFORM 1 FROM public.list_shares s
    WHERE s.list_id IN (SELECT g.id FROM public.grocery_lists g WHERE g.group_id = p_root) ORDER BY s.id FOR UPDATE;
    PERFORM 1 FROM public.trip_admins a WHERE a.trip_id = p_root ORDER BY a.user_id FOR UPDATE;
    PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root OR l.group_id = p_root ORDER BY l.id FOR UPDATE;
  END IF;
END;
$$;

-- The group key of p_root, when p_root is a grouped list (nothing otherwise). Taken before p_root's own key.
CREATE OR REPLACE FUNCTION public.clearlist_group_key_lock(p_root uuid) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_group uuid;
BEGIN
  SELECT l.group_id INTO v_group FROM public.grocery_lists l WHERE l.id = p_root;
  IF v_group IS NOT NULL THEN
    PERFORM public.clearlist_members_lock(v_group, false);
  END IF;
  RETURN v_group;
END;
$$;

-- ── The stamp: a handover may write the owner ───────────────────────────────

-- As in 20261217120000, with one more name a handover may use: the list's group (a group's handover writes
-- every list in it).
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified() RETURNS trigger
LANGUAGE plpgsql SET search_path TO 'public', 'pg_temp' AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL AND NEW.user_id IS DISTINCT FROM OLD.user_id THEN
      IF TG_TABLE_NAME = 'grocery_lists' THEN
        IF current_user IN ('anon', 'authenticated')
           OR (current_setting('clearlist.owner_transfer', true) IS DISTINCT FROM COALESCE(OLD.root_list_id, OLD.id)::text
               AND current_setting('clearlist.owner_transfer', true) IS DISTINCT FROM OLD.group_id::text) THEN
          NEW.user_id = OLD.user_id;
        END IF;
      ELSE
        NEW.user_id = OLD.user_id;
      END IF;
    END IF;
    IF TG_TABLE_NAME = 'list_items' THEN
      NEW.version = COALESCE(OLD.version, 0) + 1;
    END IF;
  END IF;

  IF auth.uid() IS NOT NULL THEN
    NEW.last_modified_by = auth.uid();
  END IF;

  IF TG_TABLE_NAME = 'list_items' THEN
    NEW.last_modified_at = now();
  END IF;

  RETURN NEW;
END;
$$;

-- ── Handover (D11, D12) ─────────────────────────────────────────────────────

-- As in 20261217120000, with groups:
-- - a group's handover moves the group root and every list in it (deleted ones too); on each grouped list
--   that has memberships of its own, the previous owner's owner row becomes an editor's (p_keep_previous)
--   or goes, and p_to gets the owner row (inserted if missing); the usable invites of the group and of every
--   grouped list are revoked; the previous owner of a group becomes a delegated admin of it, as of a trip;
-- - a grouped list handed over alone (an account deletion whose group found no successor) leaves its group.
CREATE OR REPLACE FUNCTION public.clearlist_hand_over(p_root uuid, p_to uuid, p_keep_previous boolean) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_from uuid;
  v_trip boolean;
  v_group boolean;
  v_grouped boolean;
BEGIN
  SELECT l.user_id, l.layout IS NOT DISTINCT FROM 'itinerary', l.layout IS NOT DISTINCT FROM 'group', l.group_id IS NOT NULL
    INTO v_from, v_trip, v_group, v_grouped
  FROM public.grocery_lists l WHERE l.id = p_root AND l.parent_list_id IS NULL;
  IF NOT FOUND OR p_to IS NULL OR v_from = p_to THEN
    RETURN v_from;
  END IF;
  PERFORM set_config('clearlist.owner_transfer', p_root::text, true);
  IF v_grouped THEN
    UPDATE public.grocery_lists l SET user_id = p_to, group_id = NULL WHERE l.id = p_root;
  ELSE
    UPDATE public.grocery_lists l SET user_id = p_to WHERE l.id = p_root OR l.root_list_id = p_root OR l.group_id = p_root;
  END IF;
  PERFORM set_config('clearlist.owner_transfer', '', true);

  UPDATE public.list_shares s SET role = 'owner' WHERE s.list_id = p_root AND s.user_id = p_to AND s.role <> 'owner';
  UPDATE public.list_shares s SET role = 'editor' WHERE s.list_id = p_root AND s.user_id <> p_to AND s.role = 'owner';
  DELETE FROM public.trip_admins a WHERE a.trip_id = p_root AND a.user_id = p_to;
  IF p_keep_previous THEN
    INSERT INTO public.list_shares (list_id, user_id, role, display_name)
    VALUES (p_root, v_from, 'editor',
            COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = v_from), 'Owner'))
    ON CONFLICT (list_id, user_id) DO NOTHING;
    IF v_trip OR v_group THEN
      INSERT INTO public.trip_admins (trip_id, user_id, granted_by) VALUES (p_root, v_from, p_to)
      ON CONFLICT (trip_id, user_id) DO UPDATE SET granted_by = EXCLUDED.granted_by, granted_at = now();
    END IF;
  END IF;

  IF v_group THEN
    IF NOT p_keep_previous THEN
      DELETE FROM public.list_shares s USING public.grocery_lists l
      WHERE l.group_id = p_root AND s.list_id = l.id AND s.user_id = v_from AND s.role = 'owner';
    END IF;
    UPDATE public.list_shares s SET role = 'editor' FROM public.grocery_lists l
    WHERE l.group_id = p_root AND s.list_id = l.id AND s.user_id <> p_to AND s.role = 'owner';
    INSERT INTO public.list_shares (list_id, user_id, role, display_name)
    SELECT l.id, p_to, 'owner',
           COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_to), 'Owner')
    FROM public.grocery_lists l
    WHERE l.group_id = p_root AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id)
    ORDER BY l.id
    ON CONFLICT (list_id, user_id) DO UPDATE SET role = 'owner';
  END IF;

  UPDATE public.share_invites i SET revoked_at = now()
  WHERE (i.list_id = p_root OR i.list_id IN (SELECT g.id FROM public.grocery_lists g WHERE g.group_id = p_root))
    AND i.revoked_at IS NULL AND i.use_count < i.max_uses AND i.expires_at > now();
  RETURN v_from;
END;
$$;

-- As in 20261217120000, with a grouped list's group key taken first.
CREATE OR REPLACE FUNCTION public.clearlist_succeed(p_root uuid, p_leaving uuid, p_left_entry boolean) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_next uuid;
  v_at timestamptz;
BEGIN
  PERFORM public.clearlist_group_key_lock(p_root);
  PERFORM public.clearlist_members_lock(p_root, false);
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_root AND l.parent_list_id IS NULL AND l.user_id = p_leaving) THEN
    RETURN NULL;
  END IF;
  PERFORM public.clearlist_members_lock(p_root, true);
  v_next := public.clearlist_successor(p_root, p_leaving);
  IF v_next IS NULL THEN
    RETURN NULL;
  END IF;
  PERFORM public.clearlist_hand_over(p_root, v_next, false);
  v_at := clock_timestamp();
  IF p_left_entry THEN
    PERFORM public.clearlist_members_feed(p_root, p_leaving, 'left', NULL, v_at);
  END IF;
  DELETE FROM public.list_shares s WHERE s.list_id = p_root AND s.user_id = p_leaving;
  PERFORM public.clearlist_members_feed(p_root, v_next, 'became_owner', v_next, v_at + interval '1 millisecond');
  RETURN v_next;
END;
$$;

-- The members reply of §3.31-§3.35, as p_user sees p_root. As in 20261217120000, plus:
-- - isGroup; groupId (the list's group, only for someone with a role on the group, else null);
-- - groupMembers: for a grouped list, its group's memberships in the members shape (the people who reach the
--   list through the group, by name and role; never the group's name or id), else [];
-- - isAdmin for every root (P2); canManageAdmins and canTransfer for the owner of any root outside a group
--   (a grouped list's admins and owner are its group's: manage them on the group); successorId null for a
--   grouped list (it follows its group).
CREATE OR REPLACE FUNCTION public.clearlist_members_json(p_root uuid, p_user uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_owner uuid;
  v_trip boolean;
  v_group boolean;
  v_in uuid;
BEGIN
  SELECT l.user_id, l.layout IS NOT DISTINCT FROM 'itinerary', l.layout IS NOT DISTINCT FROM 'group', l.group_id
    INTO v_owner, v_trip, v_group, v_in
  FROM public.grocery_lists l WHERE l.id = p_root;
  RETURN json_build_object(
    'listId', p_root,
    'ownerId', v_owner,
    'isTrip', v_trip,
    'isGroup', v_group,
    'groupId', CASE WHEN v_in IS NOT NULL AND public.clearlist_list_role(v_in, p_user) IS NOT NULL THEN v_in END,
    'myRole', public.clearlist_list_role(p_root, p_user),
    'canManageMembers', public.clearlist_member_admin(p_root, p_user),
    'canManageAdmins', v_in IS NULL AND v_owner = p_user,
    'canTransfer', v_in IS NULL AND v_owner = p_user,
    'successorId', CASE WHEN v_in IS NULL THEN public.clearlist_successor(p_root, v_owner) END,
    'members', COALESCE((
      SELECT json_agg(json_build_object(
        'userId', s.user_id, 'role', s.role, 'displayName', s.display_name, 'joinedAt', public.clearlist_utc_z(s.joined_at),
        'isAdmin', s.user_id <> v_owner AND public.clearlist_user_active(s.user_id)
                   AND public.clearlist_delegated_admin(p_root, s.user_id))
        ORDER BY s.joined_at, s.user_id)
      FROM public.list_shares s WHERE s.list_id = p_root), '[]'::json),
    'groupMembers', CASE WHEN v_in IS NULL THEN '[]'::json ELSE COALESCE((
      SELECT json_agg(json_build_object(
        'userId', s.user_id, 'role', s.role, 'displayName', s.display_name, 'joinedAt', public.clearlist_utc_z(s.joined_at),
        'isAdmin', s.user_id <> v_owner AND public.clearlist_user_active(s.user_id)
                   AND public.clearlist_delegated_admin(v_in, s.user_id))
        ORDER BY s.joined_at, s.user_id)
      FROM public.list_shares s WHERE s.list_id = v_in), '[]'::json) END);
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_members_lock(uuid,boolean)', 'clearlist_group_key_lock(uuid)', 'clearlist_delegated_admin(uuid,uuid)',
    'clearlist_member_admin(uuid,uuid)', 'clearlist_item_admin(uuid,uuid)', 'clearlist_successor(uuid,uuid)',
    'clearlist_hand_over(uuid,uuid,boolean)', 'clearlist_succeed(uuid,uuid,boolean)', 'clearlist_members_json(uuid,uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- ── Membership RPCs at group level (D10) ────────────────────────────────────

-- As in 20261217120000. Given a group's id they act on the group's memberships; given a grouped list's id,
-- on that list's own memberships, and the group's admins are its admins. A membership change on a grouped
-- list takes the group's key first. Only the owner changes a delegated admin of the root or of its group.
CREATE OR REPLACE FUNCTION public.clearlist_set_member_role(p_list uuid, p_member uuid, p_role text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_group uuid;
  v_owner uuid;
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_member IS NULL OR p_role IS NULL OR p_role NOT IN ('editor', 'viewer') THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;

  v_group := public.clearlist_group_key_lock(v_root);
  PERFORM public.clearlist_members_lock(v_root, false);
  PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT s.role INTO v_role FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  IF p_member = v_owner OR v_role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_members: the owner''s role doesn''t change' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_role IS NULL OR NOT public.clearlist_user_active(p_member) THEN
    RAISE EXCEPTION 'clearlist_members: not a member of this list' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  IF v_uid <> v_owner AND (public.clearlist_delegated_admin(v_root, p_member)
                           OR (v_group IS NOT NULL AND public.clearlist_delegated_admin(v_group, p_member))) THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  IF v_role <> p_role THEN
    UPDATE public.list_shares s SET role = p_role WHERE s.list_id = v_root AND s.user_id = p_member;
  END IF;
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

CREATE OR REPLACE FUNCTION public.clearlist_remove_member(p_list uuid, p_member uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_group uuid;
  v_owner uuid;
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_member IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;

  v_group := public.clearlist_group_key_lock(v_root);
  PERFORM public.clearlist_members_lock(v_root, false);
  PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  IF p_member = v_uid THEN
    RAISE EXCEPTION 'clearlist_members: leave the list instead' USING ERRCODE = '23514', HINT = 'self';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT s.role INTO v_role FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  IF p_member = v_owner OR v_role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_members: the owner can''t be removed' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_role IS NOT NULL THEN
    IF v_uid <> v_owner AND (public.clearlist_delegated_admin(v_root, p_member)
                             OR (v_group IS NOT NULL AND public.clearlist_delegated_admin(v_group, p_member))) THEN
      RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
    END IF;
    DELETE FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  END IF;
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

-- As in 20261217120000. The owner of a grouped list can't leave that one list (ownership follows the group):
-- 23514 'clearlist_members: leave the group instead', hint in_group.
CREATE OR REPLACE FUNCTION public.clearlist_leave_list(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_list record;
  v_group uuid;
  v_next uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL THEN
    RETURN json_build_object('listId', p_list, 'left', false, 'newOwnerId', NULL);
  END IF;
  v_group := public.clearlist_group_key_lock(v_root);
  PERFORM public.clearlist_members_lock(v_root, false);
  SELECT l.user_id, l.deleted_at INTO v_list FROM public.grocery_lists l WHERE l.id = v_root;

  IF v_list.user_id IS DISTINCT FROM v_uid THEN
    PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = v_uid FOR UPDATE;
    IF NOT FOUND THEN
      RETURN json_build_object('listId', p_list, 'left', false, 'newOwnerId', NULL);
    END IF;
    PERFORM public.clearlist_members_feed(v_root, v_uid, 'left', NULL, clock_timestamp());
    DELETE FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = v_uid;
    RETURN json_build_object('listId', v_root, 'left', true, 'newOwnerId', NULL);
  END IF;

  IF v_group IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_members: leave the group instead' USING ERRCODE = '23514', HINT = 'in_group';
  END IF;
  IF v_list.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_members: the list was deleted' USING ERRCODE = '23514', HINT = 'deleted';
  END IF;
  v_next := public.clearlist_succeed(v_root, v_uid, true);
  IF v_next IS NULL THEN
    RAISE EXCEPTION 'clearlist_members: nobody else can take over' USING ERRCODE = '23514', HINT = 'sole_member';
  END IF;
  RETURN json_build_object('listId', v_root, 'left', true, 'newOwnerId', v_next);
END;
$$;

-- As in 20261217120000. A group's transfer moves the whole group (D11); one grouped list can't be
-- transferred on its own: 23514 'clearlist_members: transfer the group instead', hint in_group.
CREATE OR REPLACE FUNCTION public.clearlist_transfer_ownership(p_list uuid, p_new_owner uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_owner uuid;
  v_group uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_new_owner IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  v_group := public.clearlist_group_key_lock(v_root);
  PERFORM public.clearlist_members_lock(v_root, false);
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  IF p_new_owner = v_owner THEN
    RETURN public.clearlist_members_json(v_root, v_uid);
  END IF;
  IF v_uid <> v_owner THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  IF v_group IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_members: transfer the group instead' USING ERRCODE = '23514', HINT = 'in_group';
  END IF;
  PERFORM public.clearlist_members_lock(v_root, true);
  IF NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_new_owner)
     OR NOT public.clearlist_user_active(p_new_owner) THEN
    RAISE EXCEPTION 'clearlist_members: not a member of this list' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  PERFORM public.clearlist_hand_over(v_root, p_new_owner, true);
  PERFORM public.clearlist_members_feed(v_root, v_uid, 'owner_changed', p_new_owner, clock_timestamp());
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

-- As in 20261217120000 (checks, reply), for any live top-level root outside a group (P2): a trip, a group
-- or a plain list. The caller must manage its members (clearlist_member_admin: for a trip, the same answer as
-- clearlist_trip_ai_manager). A grouped list or a stop gets 22023 invalid_request.
CREATE OR REPLACE FUNCTION public.clearlist_set_trip_admin(p_trip uuid, p_member uuid, p_enabled boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_owner uuid;
  v_member record;
  v_changed boolean;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_trip IS NULL OR p_member IS NULL OR p_enabled IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_bill_list_role(p_trip, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l
  WHERE l.id = p_trip AND l.parent_list_id IS NULL AND l.group_id IS NULL AND l.deleted_at IS NULL;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_member_admin(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('trip-admins:' || p_trip::text, 0));
  PERFORM 1 FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_member_admin(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  -- Read again under the lock: a handover that committed meanwhile changed it.
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = p_trip;

  SELECT s.role, s.display_name INTO v_member FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id = p_member;
  IF p_member = v_owner OR v_member.role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the owner is always a trip admin' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_member.role IS NULL OR NOT public.clearlist_user_active(p_member) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: not a member of this trip' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  IF v_uid <> v_owner AND p_member <> v_uid THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;

  IF p_enabled THEN
    IF v_member.role = 'viewer' THEN
      UPDATE public.list_shares s SET role = 'editor' WHERE s.list_id = p_trip AND s.user_id = p_member;
    END IF;
    INSERT INTO public.trip_admins (trip_id, user_id, granted_by) VALUES (p_trip, p_member, v_uid)
    ON CONFLICT (trip_id, user_id) DO NOTHING;
    v_changed := FOUND;
  ELSE
    DELETE FROM public.trip_admins a WHERE a.trip_id = p_trip AND a.user_id = p_member;
    v_changed := FOUND;
    DELETE FROM public.trip_ai_consents c WHERE c.trip_id = p_trip AND c.user_id = p_member AND c.mode = 'shared';
  END IF;

  IF v_changed THEN
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, target_name)
    VALUES (p_trip, v_uid,
      COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone'),
      CASE WHEN p_enabled THEN 'admin_added' ELSE 'admin_removed' END,
      COALESCE(left(NULLIF(trim(v_member.display_name), ''), 200),
               (SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_member),
               'Someone'));
  END IF;

  RETURN json_build_object(
    'tripId', p_trip,
    'adminIds', COALESCE((
      SELECT json_agg(a.user_id ORDER BY a.user_id) FROM public.trip_admins a
      JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
      WHERE a.trip_id = p_trip AND s.role = 'editor' AND public.clearlist_user_active(a.user_id)), '[]'::json),
    'memberRole', (SELECT s.role FROM public.list_shares s WHERE s.list_id = p_trip AND s.user_id = p_member));
END;
$$;

-- ── Moving lists in and out (D13, D14) ──────────────────────────────────────

-- p_list joins p_group. The caller owns p_list and is the group's owner or one of its admins. If the caller
-- isn't the group's owner, the list is handed to the group's owner first (D3): the caller's owner row on it
-- (if it has memberships) becomes an editor's, the group owner gets the owner row, and its usable invites are
-- revoked. The list keeps its own memberships; group members gain access; it starts following the group's
-- rules. Refusals: the common ones (42501 account_unavailable / forbidden / not_admin / owner_only, 22023
-- invalid_request); 23514 'clearlist_tree: …' with hint not_a_group, group_missing, deleted, and the guard's
-- (in_group, group_top_level, in_other_group, has_children, has_bills, too_many). Returns
-- {"groupId", "listId", "ownerId", "moved"}; moved false when it was already in the group.
CREATE OR REPLACE FUNCTION public.clearlist_group_add_list(p_group uuid, p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_list record;
  v_group record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_group IS NULL OR p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT l.user_id, l.group_id, l.deleted_at INTO v_list FROM public.grocery_lists l WHERE l.id = p_list;
  IF NOT FOUND OR public.clearlist_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_list.user_id <> v_uid THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  IF public.clearlist_list_role(p_group, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  PERFORM public.clearlist_members_lock(p_group, true);
  PERFORM public.clearlist_members_lock(p_list, true);
  SELECT l.user_id, l.layout, l.parent_list_id, l.deleted_at INTO v_group FROM public.grocery_lists l WHERE l.id = p_group;
  IF v_group.layout IS DISTINCT FROM 'group' OR v_group.parent_list_id IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_tree: not a group' USING ERRCODE = '23514', HINT = 'not_a_group';
  END IF;
  IF v_group.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_tree: the group is gone' USING ERRCODE = '23514', HINT = 'group_missing';
  END IF;
  IF NOT public.clearlist_member_admin(p_group, v_uid) THEN
    RAISE EXCEPTION 'Only admins can do this' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  SELECT l.user_id, l.group_id, l.deleted_at INTO v_list FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_list.user_id <> v_uid THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  IF v_list.group_id IS NOT DISTINCT FROM p_group THEN
    RETURN json_build_object('groupId', p_group, 'listId', p_list, 'ownerId', v_list.user_id, 'moved', false);
  END IF;
  IF v_list.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_tree: the list was deleted' USING ERRCODE = '23514', HINT = 'deleted';
  END IF;
  -- Checked before the handover, which would take a grouped list out of its group.
  IF v_list.group_id IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_tree: take the list out of its group first' USING ERRCODE = '23514', HINT = 'in_other_group';
  END IF;

  IF v_group.user_id <> v_uid THEN
    PERFORM public.clearlist_hand_over(p_list, v_group.user_id, false);
    IF EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list) THEN
      INSERT INTO public.list_shares (list_id, user_id, role, display_name)
      VALUES (p_list, v_group.user_id, 'owner',
              COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = v_group.user_id), 'Owner'))
      ON CONFLICT (list_id, user_id) DO UPDATE SET role = 'owner';
    END IF;
  END IF;
  UPDATE public.grocery_lists l SET group_id = p_group WHERE l.id = p_list;
  RETURN json_build_object('groupId', p_group, 'listId', p_list, 'ownerId', v_group.user_id, 'moved', true);
END;
$$;

-- p_list leaves its group. The caller is the group's owner or one of its admins. The list stays the group
-- owner's top-level list with its own memberships and its current rules; people who reached it only through
-- the group lose it, with their assignments and RSVPs. A list with any bill or settlement stays (23514
-- has_bills). Returns {"groupId" (the group it left, or null), "listId", "ownerId", "moved"}.
CREATE OR REPLACE FUNCTION public.clearlist_group_remove_list(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_list record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT l.user_id, l.group_id INTO v_list FROM public.grocery_lists l WHERE l.id = p_list;
  IF NOT FOUND OR public.clearlist_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_list.group_id IS NULL THEN
    RETURN json_build_object('groupId', NULL, 'listId', p_list, 'ownerId', v_list.user_id, 'moved', false);
  END IF;
  IF NOT public.clearlist_member_admin(v_list.group_id, v_uid) THEN
    RAISE EXCEPTION 'Only admins can do this' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;

  PERFORM public.clearlist_members_lock(v_list.group_id, true);
  PERFORM public.clearlist_members_lock(p_list, false);
  SELECT l.user_id, l.group_id INTO v_list FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_list.group_id IS NULL THEN
    RETURN json_build_object('groupId', NULL, 'listId', p_list, 'ownerId', v_list.user_id, 'moved', false);
  END IF;
  IF NOT public.clearlist_member_admin(v_list.group_id, v_uid) THEN
    RAISE EXCEPTION 'Only admins can do this' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  IF EXISTS (SELECT 1 FROM public.bills b WHERE b.list_id = p_list)
     OR EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.list_id = p_list) THEN
    RAISE EXCEPTION 'clearlist_tree: a list with bills can''t leave its group' USING ERRCODE = '23514', HINT = 'has_bills';
  END IF;
  UPDATE public.grocery_lists l SET group_id = NULL WHERE l.id = p_list;
  RETURN json_build_object('groupId', v_list.group_id, 'listId', p_list, 'ownerId', v_list.user_id, 'moved', true);
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_group_add_list(uuid, uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_group_remove_list(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_group_add_list(uuid, uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_group_remove_list(uuid) TO authenticated;

-- ── Invites (P3, P5) ────────────────────────────────────────────────────────

-- As in 20260927100300, plus:
-- - both success replies carry "layout" (the root's: null, 'itinerary' or 'group');
-- - a new join over 50 memberships on the root (the owner's row included) is refused (P3): "This list
--   already has 50 members" ("This group …" for a group). Nobody already on it is affected, and the owner or a
--   member accepting their own link still gets already_member. Joins of one root queue on their own key, so
--   two can't both take the 50th place.
CREATE OR REPLACE FUNCTION "public"."accept_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid           uuid := auth.uid();
  v_hash          text;
  v_invite        share_invites%ROWTYPE;
  v_list          grocery_lists%ROWTYPE;
  v_display_name  text;
  v_existing_role text;
  v_updated       uuid;
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RETURN json_build_object('error', 'Account unavailable');
  END IF;
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to join a shared list');
  END IF;

  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  v_hash := encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  SELECT * INTO v_invite
  FROM share_invites
  WHERE token_hash = v_hash
  FOR UPDATE;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;

  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;

  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  SELECT * INTO v_list
  FROM grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  IF v_list.user_id IS DISTINCT FROM v_invite.invited_by
     OR NOT EXISTS (
       SELECT 1 FROM list_shares
       WHERE list_id = v_list.id AND user_id = v_invite.invited_by AND role = 'owner'
     ) THEN
    RETURN json_build_object('error', 'This list is no longer shared');
  END IF;

  IF v_list.user_id = v_uid THEN
    v_existing_role := 'owner';
  ELSE
    SELECT role INTO v_existing_role
    FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
  END IF;

  IF v_existing_role IS NOT NULL THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', v_existing_role,
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id, 'layout', v_list.layout
    );
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('members-cap:' || v_list.id::text, 0));
  IF (SELECT count(*) FROM list_shares WHERE list_id = v_list.id) >= 50 THEN
    RETURN json_build_object('error', CASE WHEN v_list.layout = 'group' THEN 'This group already has 50 members'
                                           ELSE 'This list already has 50 members' END);
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_display_name
  FROM clearlist_profiles WHERE id = v_uid;

  -- The owner row exists (checked above); kept as a no-op for symmetry.
  INSERT INTO list_shares (list_id, user_id, role, display_name)
  SELECT v_list.id, v_list.user_id, 'owner',
         COALESCE((SELECT NULLIF(trim(display_name), '')
                     FROM clearlist_profiles WHERE id = v_list.user_id), 'Owner')
  ON CONFLICT (list_id, user_id) DO NOTHING;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (v_invite.list_id, v_uid, v_invite.role, COALESCE(v_display_name, 'Collaborator'))
  ON CONFLICT (list_id, user_id) DO NOTHING;

  UPDATE share_invites
  SET use_count = use_count + 1,
      used_by = CASE WHEN use_count + 1 >= max_uses THEN v_uid ELSE used_by END,
      used_at = CASE WHEN use_count + 1 >= max_uses THEN now() ELSE used_at END
  WHERE id = v_invite.id
    AND use_count < max_uses
    AND revoked_at IS NULL
    AND expires_at > now()
  RETURNING id INTO v_updated;

  IF v_updated IS NULL THEN
    DELETE FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  INSERT INTO list_activity (list_id, user_id, user_name, action)
  VALUES (v_invite.list_id, v_uid, COALESCE(v_display_name, 'Someone'), 'joined');

  RETURN json_build_object(
    'success', true, 'already_member', false, 'role', v_invite.role,
    'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
    'budget', v_list.budget, 'owner_id', v_list.user_id, 'layout', v_list.layout
  );
END;
$$;
REVOKE ALL ON FUNCTION public.accept_invite(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_invite(text) TO authenticated, service_role;

-- As in 20260927100300, plus "layout" and "list_count" (a group's live lists; null for anything else), so the
-- join page can say "Join the group … (4 lists)" (P5).
CREATE OR REPLACE FUNCTION "public"."preview_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_invite  share_invites%ROWTYPE;
  v_list    grocery_lists%ROWTYPE;
  v_inviter text;
  v_count   integer;
BEGIN
  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  SELECT * INTO v_invite FROM share_invites
  WHERE token_hash = encode(extensions.digest(trim(p_token), 'sha256'), 'hex');
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;
  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;
  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;
  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  SELECT * INTO v_list FROM grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;
  IF v_list.user_id IS DISTINCT FROM v_invite.invited_by
     OR NOT EXISTS (
       SELECT 1 FROM list_shares
       WHERE list_id = v_list.id AND user_id = v_invite.invited_by AND role = 'owner'
     ) THEN
    RETURN json_build_object('error', 'This list is no longer shared');
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_inviter
  FROM clearlist_profiles WHERE id = v_invite.invited_by;

  SELECT count(*)::integer INTO v_count
  FROM list_items WHERE list_id = v_list.id AND deleted_at IS NULL;

  RETURN json_build_object(
    'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'role', v_invite.role,
    'inviter_name', COALESCE(v_inviter, 'A ClearList user'),
    'item_count', v_count,
    'layout', v_list.layout,
    'list_count', CASE WHEN v_list.layout = 'group' THEN
      (SELECT count(*)::integer FROM grocery_lists g WHERE g.group_id = v_list.id AND g.deleted_at IS NULL) END
  );
END;
$$;

-- ── Notifications (D37) ─────────────────────────────────────────────────────

-- As in 20261107150000, with the actor's role read as the effective role, the group's members in both
-- audiences, and a mute on the root or on the group silencing a person. 20261219100100 replaces it again.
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
  SELECT l.id, l.name, l.emoji, l.list_type, l.user_id, l.group_id, COALESCE(l.root_list_id, l.id) AS root INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  v_root := v_list.root;
  IF NOT FOUND OR NOT public.clearlist_user_active(p_actor)
     OR COALESCE(public.clearlist_list_role(p_list, p_actor), '') NOT IN ('owner', 'editor') THEN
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
        AND d.user_id IN (SELECT v_list.user_id UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = v_root
                          UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = v_list.group_id)
        AND NOT EXISTS (SELECT 1 FROM public.list_shares s
                        WHERE s.list_id IN (v_root, v_list.group_id) AND s.user_id = d.user_id AND s.alerts_muted)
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
      AND NOT EXISTS (SELECT 1 FROM public.list_shares s
                      WHERE s.list_id IN (v_root, v_list.group_id) AND s.user_id = pp.assignee_id AND s.alerts_muted)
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

-- The payment handles of everyone who reaches p_list: as in 20261107170000, plus the members of its group
-- (bill access follows the effective role, D41).
CREATE OR REPLACE FUNCTION public.clearlist_payment_links(p_list uuid)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_root uuid;
  v_group uuid;
  v_owner uuid;
  v_links json;
BEGIN
  IF auth.uid() IS NULL OR NOT public.clearlist_account_active()
     OR public.clearlist_bill_list_role(p_list, auth.uid()) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id), l.group_id INTO v_root, v_group FROM public.grocery_lists l WHERE l.id = p_list;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT COALESCE(json_agg(json_build_object('user_id', p.id, 'monzo', p.pay_monzo, 'paypal', p.pay_paypal,
                                             'revolut', p.pay_revolut) ORDER BY p.id), '[]'::json)
  INTO v_links
  FROM public.clearlist_profiles p
  WHERE (p.id = v_owner OR p.id IN (SELECT s.user_id FROM public.list_shares s
                                    WHERE s.list_id IN (v_root, v_group) AND s.role IN ('owner', 'editor', 'viewer')))
    AND (p.pay_monzo IS NOT NULL OR p.pay_paypal IS NOT NULL OR p.pay_revolut IS NOT NULL)
    AND public.clearlist_user_active(p.id);
  RETURN v_links;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_payment_links(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_payment_links(uuid) TO authenticated, service_role;

-- ── Leaving releases what needs a role (D14) ────────────────────────────────

-- As in 20261107150000, over the tree and (for a group's membership) every list in the group, and only for
-- lists where the leaver has no role left: leaving a group keeps the assignments on a list the leaver is
-- still on by its own membership, and leaving one list keeps them while the group still reaches it.
CREATE OR REPLACE FUNCTION public.list_shares_release_assignments() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    UPDATE public.list_items li SET assignee_id = NULL, assignee_name = NULL
    WHERE li.assignee_id = OLD.user_id
      AND li.list_id IN (SELECT l.id FROM public.grocery_lists l
                         WHERE l.id = OLD.list_id OR l.root_list_id = OLD.list_id OR l.group_id = OLD.list_id)
      AND public.clearlist_list_role(li.list_id, OLD.user_id) IS NULL;
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_assignments() FROM PUBLIC, anon, authenticated;

-- As in 20261019120000, plus the group's lists, where no role is left.
CREATE OR REPLACE FUNCTION public.list_shares_release_extras() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    DELETE FROM public.list_rsvps r WHERE r.list_id = OLD.list_id AND r.user_id = OLD.user_id;
    DELETE FROM public.list_rsvps r
    WHERE r.user_id = OLD.user_id
      AND r.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.group_id = OLD.list_id)
      AND public.clearlist_list_role(r.list_id, OLD.user_id) IS NULL;
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_extras() FROM PUBLIC, anon, authenticated;

-- ── Account deletion (D12, D43, D44) ────────────────────────────────────────

-- As in 20261218150000, with the lists of the leaver's groups in the set whose ticks and feed are cleared of
-- the leaver's names. 20261219100100 replaces it again (history and approval ids).
CREATE OR REPLACE FUNCTION public.clearlist_release_list_names(p_user uuid, p_names text[]) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_names text[] := COALESCE(p_names, '{}');
  v_lists uuid[];
  v_count integer := 0;
  v_n integer;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  -- Every list of every tree or group the leaver belongs to or owns.
  SELECT COALESCE(array_agg(l.id), '{}') INTO v_lists FROM public.grocery_lists l
  WHERE COALESCE(l.root_list_id, l.id) IN (
          SELECT s.list_id FROM public.list_shares s WHERE s.user_id = p_user
          UNION
          SELECT g.id FROM public.grocery_lists g WHERE g.user_id = p_user AND g.parent_list_id IS NULL)
     OR l.group_id IN (
          SELECT s.list_id FROM public.list_shares s WHERE s.user_id = p_user
          UNION
          SELECT g.id FROM public.grocery_lists g WHERE g.user_id = p_user AND g.parent_list_id IS NULL);

  UPDATE public.list_items li SET
    checked_by = CASE WHEN li.list_id = ANY (v_lists) AND trim(li.checked_by) = ANY (v_names) THEN NULL ELSE li.checked_by END,
    crossed_out_by = CASE WHEN li.list_id = ANY (v_lists) AND trim(li.crossed_out_by) = ANY (v_names) THEN NULL ELSE li.crossed_out_by END,
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END
  WHERE li.user_id IS DISTINCT FROM p_user
    AND (li.last_modified_by = p_user
         OR (li.list_id = ANY (v_lists) AND (trim(li.checked_by) = ANY (v_names) OR trim(li.crossed_out_by) = ANY (v_names))))
    AND char_length(li.name) <= 1000 AND COALESCE(char_length(li.notes), 0) <= 10000;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  v_count := v_count + v_n;

  UPDATE public.list_activity a SET target_name = NULL
  WHERE a.list_id = ANY (v_lists) AND trim(a.target_name) = ANY (v_names)
    AND COALESCE(char_length(a.user_name), 0) <= 200 AND COALESCE(char_length(a.item_name), 0) <= 1000;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  v_count := v_count + v_n;

  UPDATE public.grocery_lists l SET last_modified_by = NULL
  WHERE l.last_modified_by = p_user
    AND char_length(l.name) <= 1000 AND (l.event_at IS NULL OR isfinite(l.event_at));
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_count + v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_release_list_names(uuid, text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_release_list_names(uuid, text[]) TO service_role;

-- As in 20261218150000, with every live shared group the account owns handed whole to its successor first
-- (D12), then the other roots with members, as before (a grouped list whose group found no successor leaves
-- the group, to its own successor). 20261219100100 replaces it again.
CREATE OR REPLACE FUNCTION public.clearlist_handover_shared_items(p_user uuid) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path TO '' AS $$
DECLARE
  v_count integer;
  v_root uuid;
  v_names text[];
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  v_names := public.clearlist_leaver_names(p_user);
  PERFORM public.clearlist_release_list_names(p_user, v_names);
  FOR v_root IN
    SELECT l.id FROM public.grocery_lists l
    WHERE l.user_id = p_user AND l.parent_list_id IS NULL AND l.deleted_at IS NULL AND l.layout = 'group'
      AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id <> p_user)
    ORDER BY l.id
  LOOP
    PERFORM public.clearlist_succeed(v_root, p_user, false);
  END LOOP;
  FOR v_root IN
    SELECT l.id FROM public.grocery_lists l
    WHERE l.user_id = p_user AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
      AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id <> p_user)
    ORDER BY l.id
  LOOP
    PERFORM public.clearlist_succeed(v_root, p_user, false);
  END LOOP;
  UPDATE public.list_items li SET user_id = gl.user_id, added_by = NULL,
    checked_by = CASE WHEN trim(li.checked_by) = ANY (v_names) THEN NULL ELSE li.checked_by END,
    crossed_out_by = CASE WHEN trim(li.crossed_out_by) = ANY (v_names) THEN NULL ELSE li.crossed_out_by END,
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END
  FROM public.grocery_lists gl
  WHERE li.list_id = gl.id AND li.user_id = p_user AND gl.user_id <> p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;

-- ── Backup prune (D43) ──────────────────────────────────────────────────────

-- As in 20261218150300: a list is personal only if neither its root nor its group has a membership. The
-- group row is locked after the root, as a membership insert on it takes it FOR SHARE.
CREATE OR REPLACE FUNCTION public.clearlist_backup_personal(p_list uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_root uuid;
  v_group uuid;
BEGIN
  SELECT COALESCE(l.root_list_id, l.id), l.group_id INTO v_root, v_group FROM public.grocery_lists l
  WHERE l.id = p_list AND l.user_id = p_user FOR UPDATE;
  IF NOT FOUND THEN
    RETURN false;
  END IF;
  PERFORM 1 FROM public.grocery_lists r WHERE r.id = v_root FOR UPDATE;
  IF v_group IS NOT NULL THEN
    PERFORM 1 FROM public.grocery_lists g WHERE g.id = v_group FOR UPDATE;
  END IF;
  RETURN NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id IN (v_root, v_group));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_backup_personal(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_backup_personal(uuid, uuid) TO service_role;
