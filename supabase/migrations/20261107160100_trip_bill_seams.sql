-- Trips x bills seams (12 November 2026): three fixes from the review of the
-- seams between M5 (trips, 20261107150000) and M7 (bills, 20261107160000).
--
-- 1. A list that holds bills or settlements stays in its tree (review S3).
--    A bill's access is read at query time from its list's current root
--    (clearlist_bill_list_role), and bills.list_id never changes. So when the
--    owner moved a stop to another trip, or out to the top level, its bills,
--    people, claims, guest names and settlements went to the new tree's
--    members, and the old trip's members lost them. grocery_lists_tree_guard
--    now refuses an owner's move that changes a list's root while any bills
--    or bill_settlements row names the list, live or soft-deleted: the
--    member read policies don't filter deleted_at, so members still read a
--    deleted bill's rows (its tombstone, people, guest names and claims) and
--    a deleted settlement's parties, and the apps pull those tombstones. Only
--    a hard delete (service role) unpins a list. A move within the same tree
--    stays allowed.
--    The refusal is 23514 with a 'clearlist_tree: ' message and HINT
--    'has_bills', like the guard's other refusals, so every app build that
--    knows trees already treats it as a tree refusal.
-- 2. clearlist_set_list_muted resolves a stop to its tree's root (review S2).
--    Memberships, and so the mutes that list-notify reads, exist only on the
--    root. It still returns whether a row matched, so a non-member, or a list
--    that doesn't exist, still gets false.
-- 3. clearlist_bill_list_role needs every list above the list to be live, not
--    just the list and its root (review S8). Before this, a sub-stop restored
--    under a stop that was still deleted showed its bills again.
--
-- Additive: three function bodies are replaced. CREATE OR REPLACE keeps each
-- function's owner and grants; SECURITY DEFINER, volatility and search_path
-- are restated as they were. No table, column, policy, trigger, grant or row
-- changes.

-- ── 1. A list with bills stays in its tree ──────────────────────────────────

-- As in 20261107150000, plus the has_bills refusal in both places a move can
-- change the root: out to the top level (the new root is the list itself),
-- and under a parent in another tree (the parent's root). Only an UPDATE can
-- refuse it. A merge-duplicates upsert of an existing row runs the INSERT
-- pass on the proposed row and then the UPDATE pass against the stored one,
-- and only the UPDATE pass knows whether the list moved. A new row has no
-- bills. A non-owner's write still keeps the old shape (it never moves, so it
-- is never refused). The lookups use bills_list and bill_settlements_list.
CREATE OR REPLACE FUNCTION public.grocery_lists_tree_guard() RETURNS trigger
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
    -- An UPDATE that moved a list here took it out of a trip: its root was another list.
    IF TG_OP = 'UPDATE' AND v_moved
       AND (EXISTS (SELECT 1 FROM public.bills b WHERE b.list_id = OLD.id)
            OR EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.list_id = OLD.id)) THEN
      RAISE EXCEPTION 'clearlist_tree: a list with bills can''t change trips' USING ERRCODE = '23514', HINT = 'has_bills';
    END IF;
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
    -- Into another tree: a stop moving across trips, or a top-level list moving into one.
    IF TG_OP = 'UPDATE' AND COALESCE(OLD.root_list_id, OLD.id) IS DISTINCT FROM NEW.root_list_id
       AND (EXISTS (SELECT 1 FROM public.bills b WHERE b.list_id = OLD.id)
            OR EXISTS (SELECT 1 FROM public.bill_settlements s WHERE s.list_id = OLD.id)) THEN
      RAISE EXCEPTION 'clearlist_tree: a list with bills can''t change trips' USING ERRCODE = '23514', HINT = 'has_bills';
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

-- ── 2. Muting from a stop mutes the trip ────────────────────────────────────

-- As in 20261018120000, with the caller's membership looked up on the root of
-- p_list's tree (a list outside a tree is its own root, so every existing
-- call gets the same answer). A stop's id now mutes or unmutes the trip.
CREATE OR REPLACE FUNCTION public.clearlist_set_list_muted(p_list uuid, p_muted boolean)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_list IS NULL OR p_muted IS NULL THEN
    RAISE EXCEPTION 'Invalid mute' USING ERRCODE = '22023';
  END IF;
  UPDATE public.list_shares SET alerts_muted = p_muted
  WHERE list_id = (SELECT COALESCE(l.root_list_id, l.id) FROM public.grocery_lists l WHERE l.id = p_list)
    AND user_id = auth.uid();
  RETURN FOUND;
END;
$$;

-- ── 3. A bill's list and every list above it must be live ───────────────────

-- As in 20261107160000, with the parent checked too. A tree is at most three
-- levels deep (grocery_lists_tree_guard), so a list's ancestors are its parent
-- and its root: the same list for a stop, the stop and the trip for a
-- sub-stop.
CREATE OR REPLACE FUNCTION public.clearlist_bill_list_role(p_list uuid, p_user uuid)
RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_list_role(p_list, p_user)
  WHERE EXISTS (SELECT 1 FROM public.grocery_lists l
                LEFT JOIN public.grocery_lists p ON p.id = l.parent_list_id
                LEFT JOIN public.grocery_lists r ON r.id = l.root_list_id
                WHERE l.id = p_list AND l.deleted_at IS NULL AND p.deleted_at IS NULL AND r.deleted_at IS NULL);
$$;
