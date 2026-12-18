-- Item rules, the removal history and List Rules (docs/groups/DESIGN.md §2.5-§2.6, §3.2; scope
-- docs/groups/SCOPE.md C-D; contract android/docs/API_CONTRACT.md §2.1, §2.2, §2.5, §3.12, §3.38-§3.42, §5.3,
-- §5.7, §12).
--
-- NOT APPLIED to any database. The owner applies it (scope 37), after 20261219100000 and before list-notify is
-- deployed and before any app build that reads the new columns (supabase/ROLLOUT.md, "List groups").
--
-- On every shared list:
-- - Removing an item is the existing tombstone (deleted_at), now stamped by the server (removed_at,
--   removed_by, removed_kind). A ticked item may be cleared by any editor; an unticked one only by whoever
--   added it, or by an admin (the owner, or a delegated admin of the root or of the group). The tombstones of
--   the last 30 days are the list's "Done and removed" history: its author and the admins restore from it,
--   and admins may empty it. After 30 days a tombstone's content is scrubbed (purged_at); the row stays.
-- - The server records who ticked (checked_by_id).
-- - The owner's List Rules (five typed columns on the root: a trip's on the trip, a group's copied into every
--   list that follows it) limit what non-admin editors may add, tick, clear and delete, and may make their
--   ticks wait for an admin's approval (a pending tick is stored unticked, with tick_pending_*).
--
-- Older apps keep working with no error and no sync loop (DESIGN §2.7). A refused or pending write is never
-- an error: the server stores what the rules allow, bumps updated_at, and answers 2xx with the row, so the
-- sender's next pull brings the stored state. A refused removal stays live (the app acknowledged it and
-- re-creates the item at its next pull); a refused add is stored as a "not_added" tombstone (its next pull
-- deletes it, and a full pull sees the tombstone so the app never re-pushes it); a refused tick, untick or
-- cross-out keeps the old values. A write to a scrubbed row is skipped. Feed rows an older app posts for an
-- action that didn't happen are skipped, and its "deleted" row for a refused removal is retracted.
--
-- Step A. Non-destructive and re-runnable: nullable columns and columns with defaults, CHECKs that every
-- existing row meets, indexes, triggers on client writes only, new RPCs, one server-only table, an hourly
-- pg_cron job, and function bodies replaced in place. One policy narrows: a client's hard DELETE of an item
-- is the owner's, on a personal list (no app hard-deletes items).

-- ── Columns ─────────────────────────────────────────────────────────────────

ALTER TABLE public.grocery_lists
  ADD COLUMN IF NOT EXISTS rule_members_add boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS rule_members_tick boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS rule_tick_approval boolean NOT NULL DEFAULT false,
  ADD COLUMN IF NOT EXISTS rule_members_clear boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS rule_members_delete_own boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS rules_follow_group boolean NOT NULL DEFAULT true,
  ADD COLUMN IF NOT EXISTS rules_rev integer NOT NULL DEFAULT 0
    CONSTRAINT grocery_lists_rules_rev_range CHECK (rules_rev BETWEEN 0 AND 100000000);

-- The ids have no foreign key, like last_modified_by: account deletion clears them.
ALTER TABLE public.list_items
  ADD COLUMN IF NOT EXISTS checked_by_id uuid,
  ADD COLUMN IF NOT EXISTS tick_pending_by uuid,
  ADD COLUMN IF NOT EXISTS tick_pending_at timestamptz CONSTRAINT list_items_tick_pending_at_finite CHECK (isfinite(tick_pending_at)),
  ADD COLUMN IF NOT EXISTS tick_pending_name text CONSTRAINT list_items_tick_pending_name_length CHECK (char_length(tick_pending_name) <= 200),
  ADD COLUMN IF NOT EXISTS removed_at timestamptz,
  ADD COLUMN IF NOT EXISTS removed_by uuid,
  ADD COLUMN IF NOT EXISTS removed_kind text CONSTRAINT list_items_removed_kind_check CHECK (removed_kind IN ('removed', 'cleared', 'not_added')),
  ADD COLUMN IF NOT EXISTS purged_at timestamptz;
-- A pending tick is whole (who, when and the name, or none of them) and never on a ticked item.
ALTER TABLE public.list_items DROP CONSTRAINT IF EXISTS list_items_tick_pending_whole;
ALTER TABLE public.list_items ADD CONSTRAINT list_items_tick_pending_whole CHECK (
  (tick_pending_by IS NULL) = (tick_pending_at IS NULL)
  AND (tick_pending_by IS NULL) = (tick_pending_name IS NULL)
  AND (tick_pending_by IS NULL OR NOT is_checked));
-- The history (newest first) and the purge (oldest first).
CREATE INDEX IF NOT EXISTS idx_list_items_history ON public.list_items (list_id, removed_at DESC, id DESC)
  WHERE deleted_at IS NOT NULL AND purged_at IS NULL;
CREATE INDEX IF NOT EXISTS idx_list_items_purge ON public.list_items ((COALESCE(removed_at, deleted_at)))
  WHERE deleted_at IS NOT NULL AND purged_at IS NULL;

ALTER TABLE public.list_activity ADD COLUMN IF NOT EXISTS item_count integer
  CONSTRAINT list_activity_item_count_range CHECK (item_count BETWEEN 1 AND 100000);

-- "Sam cleared 6 ticked items" (cleared, posted by the apps), and the server's own rows: restored,
-- rules_changed (item_name is the preset: everyday, chores, custom, or group for a reset), tick_confirmed,
-- tick_rejected and history_emptied. Older apps drop actions they don't know.
ALTER TABLE public.list_activity DROP CONSTRAINT IF EXISTS list_activity_action_check;
ALTER TABLE public.list_activity ADD CONSTRAINT list_activity_action_check CHECK (action = ANY (ARRAY[
  'added', 'checked', 'unchecked', 'deleted', 'joined', 'left', 'claimed', 'assigned', 'unassigned',
  'admin_added', 'admin_removed', 'owner_changed', 'became_owner',
  'cleared', 'restored', 'rules_changed', 'tick_confirmed', 'tick_rejected', 'history_emptied']));
DROP TRIGGER IF EXISTS list_activity_admin_actions ON public.list_activity;
CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity
  FOR EACH ROW WHEN (NEW.action IN ('admin_added', 'admin_removed', 'owner_changed', 'became_owner',
                                    'restored', 'rules_changed', 'tick_confirmed', 'tick_rejected', 'history_emptied'))
  EXECUTE FUNCTION public.list_activity_admin_actions();

-- list-notify's two new kinds: "pending" (to the admins) and "reviewed" (to the person who ticked, P6).
ALTER TABLE public.clearlist_list_notifications DROP CONSTRAINT IF EXISTS clearlist_list_notifications_kind_check;
ALTER TABLE public.clearlist_list_notifications ADD CONSTRAINT clearlist_list_notifications_kind_check
  CHECK (kind IN ('collected', 'given', 'shopping', 'noted', 'bill', 'pending', 'reviewed'));

-- ── Reviews, for the "reviewed" alert (P6) ──────────────────────────────────

-- One row per pending tick an admin confirmed or rejected (clearlist_review_ticks), read by list-notify's
-- "reviewed" kind to tell the person who ticked. Server only, like clearlist_list_notifications. Rows go after
-- a day (the hourly purge) and with the item, the list or either account (the foreign keys).
CREATE TABLE IF NOT EXISTS public.clearlist_tick_reviews (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  item_id uuid NOT NULL REFERENCES public.list_items(id) ON DELETE CASCADE,
  ticker_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  reviewer_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  outcome text NOT NULL CONSTRAINT clearlist_tick_reviews_outcome_check CHECK (outcome IN ('confirmed', 'rejected')),
  reviewed_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS clearlist_tick_reviews_reviewer ON public.clearlist_tick_reviews (list_id, reviewer_id, reviewed_at);
CREATE INDEX IF NOT EXISTS clearlist_tick_reviews_item ON public.clearlist_tick_reviews (item_id);
CREATE INDEX IF NOT EXISTS clearlist_tick_reviews_ticker ON public.clearlist_tick_reviews (ticker_id);
CREATE INDEX IF NOT EXISTS clearlist_tick_reviews_reviewed_by ON public.clearlist_tick_reviews (reviewer_id);
CREATE INDEX IF NOT EXISTS clearlist_tick_reviews_age ON public.clearlist_tick_reviews (reviewed_at);
ALTER TABLE public.clearlist_tick_reviews ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.clearlist_tick_reviews FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.clearlist_tick_reviews TO service_role;
DROP POLICY IF EXISTS "clearlist: active account" ON public.clearlist_tick_reviews;
CREATE POLICY "clearlist: active account" ON public.clearlist_tick_reviews AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- ── Internal helpers ────────────────────────────────────────────────────────

-- The effective rules of p_list: its root's columns (a stop's are its trip's; a grouped list's own columns
-- hold its group's while it follows the group). No row for a list that doesn't exist.
CREATE OR REPLACE FUNCTION public.clearlist_item_rules(p_list uuid)
RETURNS TABLE(r_add boolean, r_tick boolean, r_approval boolean, r_clear boolean, r_delete_own boolean)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT r.rule_members_add, r.rule_members_tick, r.rule_tick_approval, r.rule_members_clear, r.rule_members_delete_own
  FROM public.grocery_lists l JOIN public.grocery_lists r ON r.id = COALESCE(l.root_list_id, l.id)
  WHERE l.id = p_list;
$$;

-- The preset the five values make: everyday (the defaults), chores (approval on, clearing and deleting
-- off, adding and ticking on), or custom.
CREATE OR REPLACE FUNCTION public.clearlist_rules_preset(p_add boolean, p_tick boolean, p_approval boolean, p_clear boolean, p_delete_own boolean)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_add AND p_tick AND NOT p_approval AND p_clear AND p_delete_own THEN 'everyday'
              WHEN p_add AND p_tick AND p_approval AND NOT p_clear AND NOT p_delete_own THEN 'chores'
              ELSE 'custom' END;
$$;

-- The name a pending tick shows: the ticker's profile name, else the name the app sent, else 'Someone'.
CREATE OR REPLACE FUNCTION public.clearlist_ticker_name(p_user uuid, p_sent text) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_user),
                  left(NULLIF(trim(p_sent), ''), 200), 'Someone');
$$;

-- An older app posts its "deleted" feed row before the removal (contract §5.7). When the removal is refused,
-- the newest such row of the last 10 minutes, by p_user, naming the item, goes.
CREATE OR REPLACE FUNCTION public.clearlist_retract_removal_feed(p_list uuid, p_user uuid, p_name text) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.list_activity a WHERE a.id = (
    SELECT x.id FROM public.list_activity x
    WHERE x.list_id = p_list AND x.user_id = p_user AND x.action = 'deleted'
      AND x.item_name IS NOT DISTINCT FROM left(p_name, 1000) AND x.created_at > now() - interval '10 minutes'
    ORDER BY x.created_at DESC, x.id DESC LIMIT 1);
END;
$$;

-- Whether the caller owns p_list and nobody else can reach it: no membership on its root or its group.
CREATE OR REPLACE FUNCTION public.clearlist_list_personal(p_list uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM public.grocery_lists l
                 WHERE l.id = p_list AND l.user_id = (SELECT auth.uid())
                   AND NOT EXISTS (SELECT 1 FROM public.list_shares s
                                   WHERE s.list_id IN (COALESCE(l.root_list_id, l.id), l.group_id)));
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_item_rules(uuid)', 'clearlist_rules_preset(boolean,boolean,boolean,boolean,boolean)',
    'clearlist_ticker_name(uuid,text)', 'clearlist_retract_removal_feed(uuid,uuid,text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;
-- Called from the DELETE policy, so clients need it; it answers only about the caller's own lists.
REVOKE ALL ON FUNCTION public.clearlist_list_personal(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_list_personal(uuid) TO authenticated, service_role;

-- ── The scrub may write what a client never can ─────────────────────────────

-- As in 20261219100000, plus: the scrub (clearlist_scrub_items, definer code) names itself in the
-- transaction-local setting clearlist.item_scrub, and its write then keeps the list owner it sets as user_id
-- and sets no last_modified_by. A client's own statement runs as anon or authenticated, so it is pinned
-- whatever is set, as for clearlist.owner_transfer.
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified() RETURNS trigger
LANGUAGE plpgsql SET search_path TO 'public', 'pg_temp' AS $$
DECLARE
  v_scrub boolean := TG_TABLE_NAME = 'list_items' AND current_user NOT IN ('anon', 'authenticated')
                     AND current_setting('clearlist.item_scrub', true) IS NOT DISTINCT FROM 'on';
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL AND NEW.user_id IS DISTINCT FROM OLD.user_id AND NOT v_scrub THEN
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

  IF auth.uid() IS NOT NULL AND NOT v_scrub THEN
    NEW.last_modified_by = auth.uid();
  END IF;

  IF TG_TABLE_NAME = 'list_items' THEN
    NEW.last_modified_at = now();
  END IF;

  RETURN NEW;
END;
$$;

-- As before (the adder's display name on insert, kept on update), except in the scrub, which clears it.
CREATE OR REPLACE FUNCTION public.list_items_added_by() RETURNS trigger
LANGUAGE plpgsql SET search_path TO '' AS $$
BEGIN
  IF auth.uid() IS NOT NULL
     AND NOT (current_user NOT IN ('anon', 'authenticated')
              AND current_setting('clearlist.item_scrub', true) IS NOT DISTINCT FROM 'on') THEN
    IF TG_OP = 'UPDATE' THEN
      NEW.added_by := OLD.added_by;
    ELSE
      NEW.added_by := left(COALESCE(
        (SELECT NULLIF(trim(p.display_name), '')
         FROM public.clearlist_profiles p WHERE p.id = auth.uid()),
        NULLIF(trim(NEW.added_by), '')), 200);
    END IF;
  END IF;
  RETURN NEW;
END;
$$;

-- ── Rules on lists (D29-D31) ────────────────────────────────────────────────

-- Clients never write the seven rule columns (clearlist_set_list_rules does). A client's UPDATE keeps them;
-- a client's INSERT gets the defaults, or its group's five values when it is created in a group.
CREATE OR REPLACE FUNCTION public.grocery_lists_rules_pin() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_group record;
BEGIN
  IF TG_OP = 'UPDATE' THEN
    NEW.rule_members_add := OLD.rule_members_add; NEW.rule_members_tick := OLD.rule_members_tick;
    NEW.rule_tick_approval := OLD.rule_tick_approval; NEW.rule_members_clear := OLD.rule_members_clear;
    NEW.rule_members_delete_own := OLD.rule_members_delete_own; NEW.rules_follow_group := OLD.rules_follow_group;
    NEW.rules_rev := OLD.rules_rev;
    RETURN NEW;
  END IF;
  NEW.rule_members_add := true; NEW.rule_members_tick := true; NEW.rule_tick_approval := false;
  NEW.rule_members_clear := true; NEW.rule_members_delete_own := true;
  NEW.rules_follow_group := true; NEW.rules_rev := 0;
  IF NEW.group_id IS NOT NULL THEN
    SELECT g.rule_members_add, g.rule_members_tick, g.rule_tick_approval, g.rule_members_clear, g.rule_members_delete_own
      INTO v_group FROM public.grocery_lists g WHERE g.id = NEW.group_id;
    IF FOUND THEN
      NEW.rule_members_add := v_group.rule_members_add; NEW.rule_members_tick := v_group.rule_members_tick;
      NEW.rule_tick_approval := v_group.rule_tick_approval; NEW.rule_members_clear := v_group.rule_members_clear;
      NEW.rule_members_delete_own := v_group.rule_members_delete_own;
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_rules_pin() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_rules_pin ON public.grocery_lists;
CREATE TRIGGER grocery_lists_rules_pin
  BEFORE INSERT OR UPDATE OF rule_members_add, rule_members_tick, rule_tick_approval, rule_members_clear,
    rule_members_delete_own, rules_follow_group, rules_rev ON public.grocery_lists
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.grocery_lists_rules_pin();

-- Moving in starts following the group (its five values, follow on, rev + 1). Moving out keeps the list's
-- current values, which are its effective rules, as its own. Every role; sorts after the group guard and the
-- pin, so a client's pinned values can't undo the copy.
CREATE OR REPLACE FUNCTION public.grocery_lists_rules_sync() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_group record;
BEGIN
  IF NEW.group_id IS NOT NULL AND NEW.group_id IS DISTINCT FROM OLD.group_id THEN
    SELECT g.rule_members_add, g.rule_members_tick, g.rule_tick_approval, g.rule_members_clear, g.rule_members_delete_own
      INTO v_group FROM public.grocery_lists g WHERE g.id = NEW.group_id;
    IF FOUND THEN
      NEW.rule_members_add := v_group.rule_members_add; NEW.rule_members_tick := v_group.rule_members_tick;
      NEW.rule_tick_approval := v_group.rule_tick_approval; NEW.rule_members_clear := v_group.rule_members_clear;
      NEW.rule_members_delete_own := v_group.rule_members_delete_own;
    END IF;
    NEW.rules_follow_group := true;
    NEW.rules_rev := LEAST(OLD.rules_rev + 1, 100000000);
  ELSIF NEW.group_id IS NULL AND OLD.group_id IS NOT NULL THEN
    NEW.rules_follow_group := true;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_rules_sync() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS grocery_lists_rules_sync ON public.grocery_lists;
CREATE TRIGGER grocery_lists_rules_sync BEFORE UPDATE OF group_id ON public.grocery_lists
  FOR EACH ROW EXECUTE FUNCTION public.grocery_lists_rules_sync();

-- ── Rules on items (D20-D23, D32-D35) ───────────────────────────────────────

-- BEFORE triggers on list_items fire in name order: list_items_added_by, list_items_assignee,
-- list_items_cross_out, list_items_plan_times, list_items_purged_frozen, list_items_rules_insert,
-- list_items_rules_remove, list_items_rules_tick, trg_list_items_stamp, trg_list_items_updated_at. The four
-- new ones run only for a client's own statement (WHEN current_user is anon or authenticated): definer RPCs,
-- the service role and the account deletion write as before.

-- A client's insert. The upsert of a row that already exists goes on to its UPDATE pass unchanged. Otherwise
-- the server columns start empty (checked_by_id is the inserter when the row comes ticked), and for a
-- non-admin: with "Members can add items" off, the row is stored as a not_added tombstone (D34); with
-- approval on, a tick becomes the inserter's pending tick and a cross-out is dropped.
CREATE OR REPLACE FUNCTION public.list_items_rules_insert() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rules record;
BEGIN
  IF EXISTS (SELECT 1 FROM public.list_items li WHERE li.id = NEW.id) THEN
    RETURN NEW;
  END IF;
  NEW.removed_at := NULL; NEW.removed_by := NULL; NEW.removed_kind := NULL; NEW.purged_at := NULL;
  NEW.tick_pending_by := NULL; NEW.tick_pending_at := NULL; NEW.tick_pending_name := NULL;
  NEW.checked_by_id := CASE WHEN NEW.is_checked THEN v_uid END;
  IF v_uid IS NULL OR public.clearlist_item_admin(NEW.list_id, v_uid) THEN
    RETURN NEW;
  END IF;
  SELECT * INTO v_rules FROM public.clearlist_item_rules(NEW.list_id);
  IF NOT COALESCE(v_rules.r_add, true) THEN
    NEW.deleted_at := now(); NEW.removed_at := now(); NEW.removed_by := v_uid; NEW.removed_kind := 'not_added';
    RETURN NEW;
  END IF;
  IF COALESCE(v_rules.r_approval, false) THEN
    IF NEW.is_checked THEN
      NEW.tick_pending_by := v_uid; NEW.tick_pending_at := now();
      NEW.tick_pending_name := public.clearlist_ticker_name(v_uid, NEW.checked_by);
      NEW.is_checked := false; NEW.checked_at := NULL; NEW.checked_by := NULL; NEW.checked_by_id := NULL;
    END IF;
    NEW.crossed_out_at := NULL; NEW.crossed_out_by := NULL;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_rules_insert() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_items_rules_insert ON public.list_items;
CREATE TRIGGER list_items_rules_insert BEFORE INSERT ON public.list_items
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.list_items_rules_insert();

-- A client's tick, untick or cross-out (D32, D33, D35). The server columns are pinned. An admin's change is
-- kept and stamped. A non-admin may tick, untick, cross out or restore an item when "Members can tick items
-- off" is on or the item is theirs; with approval on, a tick becomes their pending tick (stored unticked) and
-- a cross-out is dropped (P1). Whatever isn't allowed keeps the stored values; the write still goes through,
-- so updated_at moves and the sender's next pull brings the stored state.
CREATE OR REPLACE FUNCTION public.list_items_rules_tick() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_sent text := NEW.checked_by;
  v_rules record;
  v_tick_on boolean := NOT OLD.is_checked AND NEW.is_checked;
  v_tick_off boolean := OLD.is_checked AND NOT NEW.is_checked;
  v_cross_on boolean := OLD.crossed_out_at IS NULL AND NEW.crossed_out_at IS NOT NULL;
  v_cross_off boolean := OLD.crossed_out_at IS NOT NULL AND NEW.crossed_out_at IS NULL AND NOT NEW.is_checked;
  v_may boolean;
  v_approval boolean;
BEGIN
  NEW.checked_by_id := OLD.checked_by_id;
  -- A removal allowed in this same write (list_items_rules_remove, before this) cleared the pending tick.
  IF NOT (OLD.deleted_at IS NULL AND NEW.deleted_at IS NOT NULL AND NEW.removed_at IS NOT NULL) THEN
    NEW.tick_pending_by := OLD.tick_pending_by; NEW.tick_pending_at := OLD.tick_pending_at;
    NEW.tick_pending_name := OLD.tick_pending_name;
  END IF;

  IF v_uid IS NOT NULL AND public.clearlist_item_admin(OLD.list_id, v_uid) THEN
    IF v_tick_on THEN NEW.checked_by_id := v_uid; END IF;
    IF v_tick_on OR v_cross_on THEN
      NEW.tick_pending_by := NULL; NEW.tick_pending_at := NULL; NEW.tick_pending_name := NULL;
    END IF;
    IF v_tick_off THEN NEW.checked_by_id := NULL; END IF;
    RETURN NEW;
  END IF;

  SELECT * INTO v_rules FROM public.clearlist_item_rules(OLD.list_id);
  v_approval := COALESCE(v_rules.r_approval, false);
  v_may := COALESCE(v_rules.r_tick, true) OR OLD.user_id IS NOT DISTINCT FROM v_uid;
  IF v_tick_on THEN
    IF NOT v_may OR v_approval THEN
      NEW.is_checked := OLD.is_checked; NEW.checked_by := OLD.checked_by; NEW.checked_at := OLD.checked_at;
      NEW.crossed_out_at := OLD.crossed_out_at; NEW.crossed_out_by := OLD.crossed_out_by;
      IF v_may AND NEW.tick_pending_by IS NULL AND v_uid IS NOT NULL THEN
        NEW.tick_pending_by := v_uid; NEW.tick_pending_at := now();
        NEW.tick_pending_name := public.clearlist_ticker_name(v_uid, v_sent);
      END IF;
    ELSE
      NEW.checked_by_id := v_uid;
      NEW.tick_pending_by := NULL; NEW.tick_pending_at := NULL; NEW.tick_pending_name := NULL;
    END IF;
    RETURN NEW;
  END IF;
  IF v_tick_off THEN
    IF NOT v_may THEN
      NEW.is_checked := OLD.is_checked; NEW.checked_by := OLD.checked_by; NEW.checked_at := OLD.checked_at;
      NEW.crossed_out_at := OLD.crossed_out_at; NEW.crossed_out_by := OLD.crossed_out_by;
    ELSE
      NEW.checked_by_id := NULL;
    END IF;
    RETURN NEW;
  END IF;
  -- No tick change. Someone who may not tick this item changes nothing of the check group or the cross-out (not
  -- even the names in them); with approval on, a cross-out is an admin's (P1).
  IF NOT v_may THEN
    NEW.checked_by := OLD.checked_by; NEW.checked_at := OLD.checked_at;
    NEW.crossed_out_at := OLD.crossed_out_at; NEW.crossed_out_by := OLD.crossed_out_by;
  ELSIF v_cross_on AND v_approval THEN
    NEW.crossed_out_at := OLD.crossed_out_at; NEW.crossed_out_by := OLD.crossed_out_by;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_rules_tick() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_items_rules_tick ON public.list_items;
CREATE TRIGGER list_items_rules_tick
  BEFORE UPDATE OF is_checked, checked_by, checked_at, crossed_out_at, crossed_out_by, checked_by_id,
    tick_pending_by, tick_pending_at, tick_pending_name ON public.list_items
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.list_items_rules_tick();

-- A client's removal (D19-D22). It judges the stored row (OLD: an UPDATE re-reads the latest committed row
-- under its row lock, so a tick and a removal racing on one item apply one after the other). Allowed: an
-- admin; a ticked item with "Members can clear ticked items"; an unticked item its author removes with
-- "Members can delete items they added". Allowed removals are stamped (removed_at is the server's clock).
-- A refused one keeps deleted_at NULL and returns the row (2xx); the "deleted" feed row an older app posted
-- first is retracted. A tombstone is never revived or re-dated by a client (restores go through
-- clearlist_restore_items).
CREATE OR REPLACE FUNCTION public.list_items_rules_remove() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rules record;
  v_ticked boolean := OLD.is_checked;
BEGIN
  NEW.removed_at := OLD.removed_at; NEW.removed_by := OLD.removed_by; NEW.removed_kind := OLD.removed_kind;
  NEW.purged_at := OLD.purged_at;
  IF OLD.deleted_at IS NOT NULL THEN
    NEW.deleted_at := OLD.deleted_at;
    RETURN NEW;
  END IF;
  IF NEW.deleted_at IS NULL THEN
    RETURN NEW;
  END IF;
  IF v_uid IS NULL OR NOT public.clearlist_item_admin(OLD.list_id, v_uid) THEN
    SELECT * INTO v_rules FROM public.clearlist_item_rules(OLD.list_id);
    IF v_uid IS NULL OR NOT ((v_ticked AND COALESCE(v_rules.r_clear, true))
                             OR (NOT v_ticked AND OLD.user_id = v_uid AND COALESCE(v_rules.r_delete_own, true))) THEN
      NEW.deleted_at := NULL;
      PERFORM public.clearlist_retract_removal_feed(OLD.list_id, v_uid, OLD.name);
      RETURN NEW;
    END IF;
  END IF;
  NEW.removed_at := now(); NEW.removed_by := v_uid;
  NEW.removed_kind := CASE WHEN v_ticked THEN 'cleared' ELSE 'removed' END;
  NEW.tick_pending_by := NULL; NEW.tick_pending_at := NULL; NEW.tick_pending_name := NULL;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_rules_remove() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_items_rules_remove ON public.list_items;
CREATE TRIGGER list_items_rules_remove
  BEFORE UPDATE OF deleted_at, removed_at, removed_by, removed_kind, purged_at ON public.list_items
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.list_items_rules_remove();

-- A client's write to a scrubbed tombstone is skipped (PostgREST still answers 2xx), so a stale device can't
-- write content back into it (D24). INVOKER: it reads nothing.
CREATE OR REPLACE FUNCTION public.list_items_purged_frozen() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_purged_frozen() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_items_purged_frozen ON public.list_items;
CREATE TRIGGER list_items_purged_frozen BEFORE UPDATE ON public.list_items
  FOR EACH ROW WHEN (OLD.purged_at IS NOT NULL AND current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.list_items_purged_frozen();

-- A client's hard DELETE of an item: the owner's, on a personal list only (D26). No app hard-deletes items;
-- this closes the way round the history. The owner's backup prune is an RPC and is unchanged.
ALTER POLICY "list_items: delete" ON public.list_items
  USING (public.clearlist_tree_role(list_id) = 'owner' AND public.clearlist_list_personal(list_id));

-- ── The feed gate (D36) ─────────────────────────────────────────────────────

-- A non-admin's feed row for an action the rules refused or made pending is skipped (the INSERT answers 2xx
-- and stores nothing): "added" with adding off; "checked" with approval on, or with ticking off unless the
-- poster added a live item of that name; "unchecked" with ticking off, the same way; "cleared" with clearing
-- off. Older apps post these rows next to the write the server refused.
CREATE OR REPLACE FUNCTION public.list_activity_rules_gate() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rules record;
  v_own boolean;
BEGIN
  IF v_uid IS NULL OR public.clearlist_item_admin(NEW.list_id, v_uid) THEN
    RETURN NEW;
  END IF;
  SELECT * INTO v_rules FROM public.clearlist_item_rules(NEW.list_id);
  IF NEW.action = 'added' THEN
    RETURN CASE WHEN COALESCE(v_rules.r_add, true) THEN NEW END;
  END IF;
  IF NEW.action = 'cleared' THEN
    RETURN CASE WHEN COALESCE(v_rules.r_clear, true) THEN NEW END;
  END IF;
  IF NEW.action = 'checked' AND COALESCE(v_rules.r_approval, false) THEN
    RETURN NULL;
  END IF;
  IF COALESCE(v_rules.r_tick, true) THEN
    RETURN NEW;
  END IF;
  v_own := EXISTS (SELECT 1 FROM public.list_items li
                   WHERE li.list_id = NEW.list_id AND li.deleted_at IS NULL AND li.user_id = v_uid
                     AND li.name IS NOT DISTINCT FROM NEW.item_name);
  RETURN CASE WHEN v_own THEN NEW END;
END;
$$;
REVOKE ALL ON FUNCTION public.list_activity_rules_gate() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_activity_rules_gate ON public.list_activity;
CREATE TRIGGER list_activity_rules_gate BEFORE INSERT ON public.list_activity
  FOR EACH ROW WHEN (current_user IN ('anon', 'authenticated') AND NEW.action IN ('added', 'checked', 'unchecked', 'cleared'))
  EXECUTE FUNCTION public.list_activity_rules_gate();

-- ── The purge (D24) ─────────────────────────────────────────────────────────

-- Scrubs the tombstones p_ids that aren't yet: the row keeps its id, list, deletion and removal times, kind,
-- order and creation time; user_id becomes the list's owner, name '' and purged_at now; every other column
-- becomes NULL, or its default where it can't be NULL. Every NOT VALID CHECK holds afterwards. Internal.
CREATE OR REPLACE FUNCTION public.clearlist_scrub_items(p_ids uuid[]) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_n integer;
BEGIN
  PERFORM set_config('clearlist.item_scrub', 'on', true);
  UPDATE public.list_items li SET
    user_id = gl.user_id, name = '', purged_at = now(),
    emoji = NULL, quantity = 1, unit = 'each', category = 'other', is_checked = false, checked_at = NULL, checked_by = NULL,
    source = 'manual', recipe_source = NULL, added_by = NULL, estimated_price = NULL, notes = NULL, price = NULL,
    cloudkit_record_id = NULL, last_modified_by = NULL, assignee_id = NULL, assignee_name = NULL, due_at = NULL, link = NULL,
    crossed_out_at = NULL, crossed_out_by = NULL, start_at = NULL, end_at = NULL, duration_minutes = NULL, day_date = NULL,
    place_name = NULL, place_address = NULL, place_lat = NULL, place_lng = NULL, place_maps_id = NULL, place_tz = NULL,
    booking_ref = NULL, cost_minor = NULL, currency = NULL, travel_mode_to_next = NULL,
    link_price_minor = NULL, link_price_currency = NULL, link_price_at = NULL, link_price_key = NULL,
    checked_by_id = NULL, tick_pending_by = NULL, tick_pending_at = NULL, tick_pending_name = NULL, removed_by = NULL
  FROM public.grocery_lists gl
  WHERE gl.id = li.list_id AND li.id = ANY (p_ids) AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL;
  GET DIAGNOSTICS v_n = ROW_COUNT;
  PERFORM set_config('clearlist.item_scrub', '', true);
  RETURN v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_scrub_items(uuid[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_scrub_items(uuid[]) TO service_role;

-- The hourly purge (service role, pg_cron): up to p_limit (1-100000) tombstones removed more than 30 days ago
-- (removed_at, the server's clock; a tombstone from before this migration has none and goes by deleted_at),
-- oldest first, plus the review rows older than a day. Returns the tombstones scrubbed.
CREATE OR REPLACE FUNCTION public.clearlist_purge_item_history(p_limit integer DEFAULT 5000) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ids uuid[];
  v_n integer;
BEGIN
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 100000 THEN
    RAISE EXCEPTION 'Invalid purge limit' USING ERRCODE = '22023';
  END IF;
  SELECT COALESCE(array_agg(x.id), '{}') INTO v_ids FROM (
    SELECT li.id FROM public.list_items li
    WHERE li.deleted_at IS NOT NULL AND li.purged_at IS NULL
      AND COALESCE(li.removed_at, li.deleted_at) < now() - interval '30 days'
    ORDER BY COALESCE(li.removed_at, li.deleted_at), li.id
    LIMIT p_limit
    FOR UPDATE SKIP LOCKED) x;
  v_n := public.clearlist_scrub_items(v_ids);
  DELETE FROM public.clearlist_tick_reviews r WHERE r.reviewed_at < now() - interval '1 day';
  RETURN v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_purge_item_history(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_purge_item_history(integer) TO service_role;

-- Hourly at :17, so the first backlog of old tombstones spreads over several runs. As 20261128180000
-- schedules its jobs (unschedule by name, then schedule), where pg_cron is installed (it is in production).
DO $do$
BEGIN
  IF EXISTS (SELECT 1 FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
             WHERE n.nspname = 'cron' AND p.proname = 'schedule') THEN
    PERFORM cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = 'purge-item-history';
    PERFORM cron.schedule('purge-item-history', '17 * * * *', 'SELECT public.clearlist_purge_item_history(5000)');
  END IF;
END
$do$;

-- ── Client RPCs (§3.38-§3.42) ───────────────────────────────────────────────

-- Common to the five: SECURITY DEFINER, search_path '', EXECUTE for authenticated only, no caller id among the
-- arguments. Refusals (PostgREST: 42501 → 403, 22023 → 400):
-- - 42501 "Not a member of this list": no session or an account being deleted (hint account_unavailable); not
--   on the live list, or no such list (hint forbidden; the same answer for any id).
-- - 22023 "Invalid request" (hint invalid_request): a null or malformed argument.
-- - 42501 "Only admins can do this" (hint not_admin); "Only the owner can do this" (hint owner_only).

-- The owner sets the List Rules of p_list's root (a stop's: its trip's), or resets a grouped list to follow
-- its group (p_follow_group). For a group root, every list that follows the group gets the same five values.
-- Each changed row gets rules_rev + 1; one rules_changed feed row on the root (item_name: the preset, or
-- 'group' for a reset) and, for a group, one on each following list with memberships of its own, so its
-- list-only members see it. An unchanged call writes nothing. Reply: {"listId" (the root), "rules":
-- {membersAdd, membersTick, tickApproval, membersClear, membersDeleteOwn}, "followGroup", "inGroup",
-- "groupId", "rev", "preset" (of the values now: everyday, chores or custom)}.
CREATE OR REPLACE FUNCTION public.clearlist_set_list_rules(p_list uuid, p_rules jsonb DEFAULT NULL, p_follow_group boolean DEFAULT false)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_r record;
  v_add boolean; v_tick boolean; v_approval boolean; v_clear boolean; v_delete boolean;
  v_follow boolean;
  v_name text;
  v_at timestamptz := clock_timestamp();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_follow_group IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  SELECT l.* INTO v_r FROM public.grocery_lists l WHERE l.id = v_root FOR UPDATE;
  IF v_r.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_r.user_id <> v_uid THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;

  IF p_follow_group THEN
    IF v_r.group_id IS NULL THEN
      RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    SELECT g.rule_members_add, g.rule_members_tick, g.rule_tick_approval, g.rule_members_clear, g.rule_members_delete_own
      INTO v_add, v_tick, v_approval, v_clear, v_delete
    FROM public.grocery_lists g WHERE g.id = v_r.group_id;
    v_follow := true;
  ELSE
    IF p_rules IS NULL OR jsonb_typeof(p_rules) <> 'object'
       OR (SELECT count(*) FROM jsonb_object_keys(p_rules)) <> 5
       OR EXISTS (SELECT 1 FROM unnest(ARRAY['membersAdd', 'membersTick', 'tickApproval', 'membersClear', 'membersDeleteOwn']) k
                  WHERE jsonb_typeof(p_rules -> k) IS DISTINCT FROM 'boolean') THEN
      RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_add := (p_rules ->> 'membersAdd')::boolean; v_tick := (p_rules ->> 'membersTick')::boolean;
    v_approval := (p_rules ->> 'tickApproval')::boolean; v_clear := (p_rules ->> 'membersClear')::boolean;
    v_delete := (p_rules ->> 'membersDeleteOwn')::boolean;
    v_follow := CASE WHEN v_r.group_id IS NOT NULL THEN false ELSE v_r.rules_follow_group END;
  END IF;
  IF v_r.layout = 'group' THEN
    PERFORM 1 FROM public.grocery_lists c WHERE c.group_id = v_root AND c.rules_follow_group ORDER BY c.id FOR UPDATE;
  END IF;

  IF (v_r.rule_members_add, v_r.rule_members_tick, v_r.rule_tick_approval, v_r.rule_members_clear, v_r.rule_members_delete_own,
      v_r.rules_follow_group) IS DISTINCT FROM (v_add, v_tick, v_approval, v_clear, v_delete, v_follow) THEN
    UPDATE public.grocery_lists l SET rule_members_add = v_add, rule_members_tick = v_tick, rule_tick_approval = v_approval,
      rule_members_clear = v_clear, rule_members_delete_own = v_delete, rules_follow_group = v_follow,
      rules_rev = LEAST(l.rules_rev + 1, 100000000)
    WHERE l.id = v_root;
    v_name := COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone');
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, created_at)
    VALUES (v_root, v_uid, v_name, 'rules_changed',
            CASE WHEN p_follow_group THEN 'group' ELSE public.clearlist_rules_preset(v_add, v_tick, v_approval, v_clear, v_delete) END, v_at);
    IF v_r.layout = 'group' THEN
      WITH changed AS (
        UPDATE public.grocery_lists c SET rule_members_add = v_add, rule_members_tick = v_tick, rule_tick_approval = v_approval,
          rule_members_clear = v_clear, rule_members_delete_own = v_delete, rules_rev = LEAST(c.rules_rev + 1, 100000000)
        WHERE c.group_id = v_root AND c.rules_follow_group
          AND (c.rule_members_add, c.rule_members_tick, c.rule_tick_approval, c.rule_members_clear, c.rule_members_delete_own)
              IS DISTINCT FROM (v_add, v_tick, v_approval, v_clear, v_delete)
        RETURNING c.id)
      INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, created_at)
      SELECT ch.id, v_uid, v_name, 'rules_changed', public.clearlist_rules_preset(v_add, v_tick, v_approval, v_clear, v_delete), v_at
      FROM changed ch WHERE EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = ch.id);
    END IF;
  END IF;

  SELECT l.* INTO v_r FROM public.grocery_lists l WHERE l.id = v_root;
  RETURN json_build_object(
    'listId', v_root,
    'rules', json_build_object('membersAdd', v_r.rule_members_add, 'membersTick', v_r.rule_members_tick,
                               'tickApproval', v_r.rule_tick_approval, 'membersClear', v_r.rule_members_clear,
                               'membersDeleteOwn', v_r.rule_members_delete_own),
    'followGroup', v_r.group_id IS NOT NULL AND v_r.rules_follow_group,
    'inGroup', v_r.group_id IS NOT NULL,
    'groupId', v_r.group_id,
    'rev', v_r.rules_rev,
    'preset', public.clearlist_rules_preset(v_r.rule_members_add, v_r.rule_members_tick, v_r.rule_tick_approval,
                                            v_r.rule_members_clear, v_r.rule_members_delete_own));
END;
$$;

-- An admin confirms or rejects pending ticks on p_list; the person who ticked may withdraw their own (an
-- admin's withdraw is a reject). 1-500 ids. Items of p_list that are live and pending (and, for a withdraw,
-- the caller's) are locked in id order and acted on; the others are skipped. A confirm ticks the item in the
-- ticker's name and at the time they ticked; a reject or withdraw clears the pending tick. Feed: one
-- tick_confirmed or tick_rejected row (none for a withdraw), with item_count, item_name for one item and
-- target_name for one ticker. Each confirm and reject is kept a day for list-notify's "reviewed" alert (P6).
-- Reply: {"listId", "confirmed", "rejected", "withdrawn", "skipped"} (ids, sorted).
CREATE OR REPLACE FUNCTION public.clearlist_review_ticks(p_list uuid, p_items uuid[], p_action text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_admin boolean;
  v_action text;
  v_ids uuid[];
  v_rows record;
  v_skipped uuid[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_items IS NULL OR cardinality(p_items) NOT BETWEEN 1 AND 500 OR array_position(p_items, NULL) IS NOT NULL
     OR p_action IS NULL OR p_action NOT IN ('confirm', 'reject', 'withdraw') THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL)
     OR public.clearlist_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  v_admin := public.clearlist_item_admin(p_list, v_uid);
  IF p_action IN ('confirm', 'reject') AND NOT v_admin THEN
    RAISE EXCEPTION 'Only admins can do this' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  v_action := CASE WHEN p_action = 'withdraw' AND v_admin THEN 'reject' ELSE p_action END;

  SELECT COALESCE(array_agg(x.id ORDER BY x.id), '{}') INTO v_ids FROM (
    SELECT li.id FROM public.list_items li
    WHERE li.list_id = p_list AND li.id = ANY (p_items) AND li.deleted_at IS NULL AND li.tick_pending_by IS NOT NULL
      AND (v_action <> 'withdraw' OR li.tick_pending_by = v_uid)
    ORDER BY li.id FOR UPDATE) x;
  SELECT COALESCE(array_agg(DISTINCT s ORDER BY s), '{}') INTO v_skipped FROM unnest(p_items) s WHERE s <> ALL (v_ids);

  IF cardinality(v_ids) > 0 THEN
    SELECT count(*) AS n, min(li.name) AS item, count(DISTINCT li.tick_pending_by) AS tickers, min(li.tick_pending_name) AS ticker
      INTO v_rows FROM public.list_items li WHERE li.id = ANY (v_ids);
    IF v_action <> 'withdraw' THEN
      INSERT INTO public.clearlist_tick_reviews (list_id, item_id, ticker_id, reviewer_id, outcome)
      SELECT p_list, li.id, li.tick_pending_by, v_uid, CASE WHEN v_action = 'confirm' THEN 'confirmed' ELSE 'rejected' END
      FROM public.list_items li
      WHERE li.id = ANY (v_ids) AND li.tick_pending_by <> v_uid AND EXISTS (SELECT 1 FROM auth.users u WHERE u.id = li.tick_pending_by)
      ORDER BY li.id;
    END IF;
    IF v_action = 'confirm' THEN
      UPDATE public.list_items li SET is_checked = true, checked_at = li.tick_pending_at, checked_by = li.tick_pending_name,
        checked_by_id = li.tick_pending_by, crossed_out_at = NULL, crossed_out_by = NULL,
        tick_pending_by = NULL, tick_pending_at = NULL, tick_pending_name = NULL
      WHERE li.id = ANY (v_ids);
    ELSE
      UPDATE public.list_items li SET tick_pending_by = NULL, tick_pending_at = NULL, tick_pending_name = NULL
      WHERE li.id = ANY (v_ids);
    END IF;
    IF v_action <> 'withdraw' THEN
      INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, target_name, item_count)
      VALUES (p_list, v_uid,
        COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone'),
        CASE WHEN v_action = 'confirm' THEN 'tick_confirmed' ELSE 'tick_rejected' END,
        CASE WHEN v_rows.n = 1 THEN left(v_rows.item, 1000) END,
        CASE WHEN v_rows.tickers = 1 THEN left(v_rows.ticker, 200) END,
        v_rows.n);
    END IF;
  END IF;

  RETURN json_build_object('listId', p_list,
    'confirmed', CASE WHEN v_action = 'confirm' THEN to_json(v_ids) ELSE '[]'::json END,
    'rejected', CASE WHEN v_action = 'reject' THEN to_json(v_ids) ELSE '[]'::json END,
    'withdrawn', CASE WHEN v_action = 'withdraw' THEN to_json(v_ids) ELSE '[]'::json END,
    'skipped', to_json(v_skipped));
END;
$$;

-- The "Done and removed" history of p_list, newest first: tombstones removed in the last 30 days and not yet
-- scrubbed. Any role, viewers included: an admin gets every entry, anyone else only the items they added.
-- p_limit 1-200; p_before is the previous page's cursor "<removed_at, ISO 8601 UTC with microseconds>|<id>".
-- Reply: {"listId", "entries": [...], "cursor" (null on the last page), "canEmpty" (admin)}.
CREATE OR REPLACE FUNCTION public.clearlist_item_history(p_list uuid, p_before text DEFAULT NULL, p_limit integer DEFAULT 100)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_admin boolean;
  v_role text;
  v_list record;
  v_rules record;
  v_at timestamptz;
  v_id uuid;
  v_entries json;
  v_count integer;
  v_last_at timestamptz;
  v_last_id uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 200
     OR (p_before IS NOT NULL AND p_before !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\.[0-9]{1,6})?Z\|[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$') THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT l.id, l.user_id, COALESCE(l.root_list_id, l.id) AS root, l.group_id INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  v_role := public.clearlist_list_role(p_list, v_uid);
  IF NOT FOUND OR v_role IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF p_before IS NOT NULL THEN
    BEGIN
      v_at := split_part(p_before, '|', 1)::timestamptz;
      v_id := split_part(p_before, '|', 2)::uuid;
    EXCEPTION WHEN OTHERS THEN
      RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END;
  END IF;
  v_admin := public.clearlist_item_admin(p_list, v_uid);
  SELECT * INTO v_rules FROM public.clearlist_item_rules(p_list);

  WITH page AS (
    SELECT li.* FROM public.list_items li
    WHERE li.list_id = p_list AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL
      AND li.removed_at > now() - interval '30 days'
      AND (v_admin OR li.user_id = v_uid)
      AND (v_at IS NULL OR (li.removed_at, li.id) < (v_at, v_id))
    ORDER BY li.removed_at DESC, li.id DESC
    LIMIT p_limit)
  SELECT json_agg(json_build_object(
      'id', pg.id, 'name', pg.name, 'emoji', pg.emoji, 'quantity', pg.quantity, 'unit', pg.unit, 'notes', pg.notes,
      'addedBy', pg.added_by, 'addedById', pg.user_id, 'addedAt', public.clearlist_utc_z(pg.created_at),
      'checkedBy', pg.checked_by, 'checkedById', pg.checked_by_id, 'checkedAt', public.clearlist_utc_z(pg.checked_at),
      'crossedOutBy', pg.crossed_out_by, 'crossedOutAt', public.clearlist_utc_z(pg.crossed_out_at),
      'kind', pg.removed_kind, 'removedById', pg.removed_by, 'removedAt', public.clearlist_utc_z(pg.removed_at),
      'removedBy', COALESCE(
        (SELECT left(NULLIF(trim(s.display_name), ''), 200) FROM public.list_shares s WHERE s.list_id = v_list.root AND s.user_id = pg.removed_by),
        (SELECT left(NULLIF(trim(s.display_name), ''), 200) FROM public.list_shares s WHERE s.list_id = v_list.group_id AND s.user_id = pg.removed_by),
        (SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = pg.removed_by)),
      'canRestore', v_admin OR (pg.user_id = v_uid AND v_role IN ('owner', 'editor') AND COALESCE(v_rules.r_add, true)))
    ORDER BY pg.removed_at DESC, pg.id DESC), count(*)::integer
    INTO v_entries, v_count FROM page pg;

  IF v_count = p_limit THEN
    SELECT li.removed_at, li.id INTO v_last_at, v_last_id FROM public.list_items li
    WHERE li.list_id = p_list AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL
      AND li.removed_at > now() - interval '30 days' AND (v_admin OR li.user_id = v_uid)
      AND (v_at IS NULL OR (li.removed_at, li.id) < (v_at, v_id))
    ORDER BY li.removed_at DESC, li.id DESC OFFSET p_limit - 1 LIMIT 1;
    IF NOT EXISTS (SELECT 1 FROM public.list_items li
                   WHERE li.list_id = p_list AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL
                     AND li.removed_at > now() - interval '30 days' AND (v_admin OR li.user_id = v_uid)
                     AND (li.removed_at, li.id) < (v_last_at, v_last_id)) THEN
      v_last_id := NULL;
    END IF;
  END IF;

  RETURN json_build_object('listId', p_list, 'entries', COALESCE(v_entries, '[]'::json),
    'cursor', CASE WHEN v_last_id IS NOT NULL THEN
      to_char(v_last_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') || '|' || v_last_id END,
    'canEmpty', v_admin);
END;
$$;

-- Restores items from p_list's history (1-100 ids): a tombstone of p_list removed within 30 days and not
-- scrubbed, for an admin, or for its author while they can edit the list and members may add items. Others
-- are skipped. A restored item is as it was, except that one cleared while ticked comes back unticked;
-- restoring a not_added entry approves the addition. Feed: one restored row (item_count; item_name for one).
-- Reply: {"listId", "restored", "skipped"} (ids, sorted).
CREATE OR REPLACE FUNCTION public.clearlist_restore_items(p_list uuid, p_items uuid[]) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_admin boolean;
  v_role text;
  v_rules record;
  v_ids uuid[];
  v_skipped uuid[];
  v_item text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_items IS NULL OR cardinality(p_items) NOT BETWEEN 1 AND 100 OR array_position(p_items, NULL) IS NOT NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_role := public.clearlist_list_role(p_list, v_uid);
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL) OR v_role IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  v_admin := public.clearlist_item_admin(p_list, v_uid);
  SELECT * INTO v_rules FROM public.clearlist_item_rules(p_list);

  SELECT COALESCE(array_agg(x.id ORDER BY x.id), '{}') INTO v_ids FROM (
    SELECT li.id FROM public.list_items li
    WHERE li.list_id = p_list AND li.id = ANY (p_items) AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL
      AND li.removed_at > now() - interval '30 days'
      AND (v_admin OR (li.user_id = v_uid AND v_role IN ('owner', 'editor') AND COALESCE(v_rules.r_add, true)))
    ORDER BY li.id FOR UPDATE) x;
  SELECT COALESCE(array_agg(DISTINCT s ORDER BY s), '{}') INTO v_skipped FROM unnest(p_items) s WHERE s <> ALL (v_ids);

  IF cardinality(v_ids) > 0 THEN
    SELECT min(li.name) INTO v_item FROM public.list_items li WHERE li.id = ANY (v_ids);
    UPDATE public.list_items li SET deleted_at = NULL, removed_at = NULL, removed_by = NULL, removed_kind = NULL,
      tick_pending_by = NULL, tick_pending_at = NULL, tick_pending_name = NULL,
      is_checked = CASE WHEN li.removed_kind = 'cleared' THEN false ELSE li.is_checked END,
      checked_at = CASE WHEN li.removed_kind = 'cleared' THEN NULL ELSE li.checked_at END,
      checked_by = CASE WHEN li.removed_kind = 'cleared' THEN NULL ELSE li.checked_by END,
      checked_by_id = CASE WHEN li.removed_kind = 'cleared' THEN NULL ELSE li.checked_by_id END
    WHERE li.id = ANY (v_ids);
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_name, item_count)
    VALUES (p_list, v_uid,
      COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone'),
      'restored', CASE WHEN cardinality(v_ids) = 1 THEN left(v_item, 1000) END, cardinality(v_ids));
  END IF;
  RETURN json_build_object('listId', p_list, 'restored', to_json(v_ids), 'skipped', to_json(v_skipped));
END;
$$;

-- An admin empties p_list's history now: every tombstone of it not yet scrubbed is scrubbed (as the purge
-- does), and one history_emptied feed row is written when anything was. Reply: {"listId", "purged": n}.
CREATE OR REPLACE FUNCTION public.clearlist_empty_item_history(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_ids uuid[];
  v_n integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL)
     OR public.clearlist_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF NOT public.clearlist_item_admin(p_list, v_uid) THEN
    RAISE EXCEPTION 'Only admins can do this' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  SELECT COALESCE(array_agg(x.id ORDER BY x.id), '{}') INTO v_ids FROM (
    SELECT li.id FROM public.list_items li
    WHERE li.list_id = p_list AND li.deleted_at IS NOT NULL AND li.purged_at IS NULL
    ORDER BY li.id FOR UPDATE) x;
  v_n := public.clearlist_scrub_items(v_ids);
  IF v_n > 0 THEN
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, item_count)
    VALUES (p_list, v_uid,
      COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone'),
      'history_emptied', v_n);
  END IF;
  RETURN json_build_object('listId', p_list, 'purged', v_n);
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_set_list_rules(uuid,jsonb,boolean)', 'clearlist_review_ticks(uuid,uuid[],text)',
    'clearlist_item_history(uuid,text,integer)', 'clearlist_restore_items(uuid,uuid[])', 'clearlist_empty_item_history(uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, service_role', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO authenticated', fn);
  END LOOP;
END $$;

-- ── Notifications (D33, D37, P6) ────────────────────────────────────────────

-- As in 20261219100000, plus two kinds:
-- - pending: the actor's pending ticks since their last such batch (12 hours at most), to the list's admins
--   (the owner and the delegated admins of its root and its group, active, not muted on the root or the
--   group, with "items collected" alerts on), at most once a minute. An older app's collected from a
--   non-admin on a list whose rules ask for approval is handled as pending.
-- - reviewed: the ticks the actor confirmed or rejected since their last such batch, one batch per person
--   who ticked and outcome ("outcome": confirmed or rejected), to that person while they still reach the list
--   and haven't muted it or turned "items collected" alerts off.
-- A send carries "kind": the kind that was prepared (pending for a converted collected). The collected batch
-- leaves out ticks the server recorded for someone else (a refused untick leaves the item ticked).
CREATE OR REPLACE FUNCTION public.clearlist_prepare_list_notification(p_list uuid, p_actor uuid, p_kind text,
  p_items uuid[] DEFAULT '{}')
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list record;
  v_root uuid;
  v_kind text := p_kind;
  v_gap interval;
  v_last timestamptz;
  v_actor text;
  v_batches json;
  v_rules record;
BEGIN
  IF p_list IS NULL OR p_actor IS NULL OR p_kind IS NULL
     OR p_kind NOT IN ('collected', 'given', 'shopping', 'noted', 'pending', 'reviewed')
     OR p_items IS NULL OR cardinality(p_items) > 500 THEN
    RAISE EXCEPTION 'Invalid list notification' USING ERRCODE = '22023';
  END IF;
  SELECT l.id, l.name, l.emoji, l.list_type, l.user_id, l.group_id, COALESCE(l.root_list_id, l.id) AS root INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  IF NOT FOUND OR NOT public.clearlist_user_active(p_actor)
     OR COALESCE(public.clearlist_list_role(p_list, p_actor), '') NOT IN ('owner', 'editor') THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;
  v_root := v_list.root;
  IF v_kind = 'collected' AND NOT public.clearlist_item_admin(p_list, p_actor) THEN
    SELECT * INTO v_rules FROM public.clearlist_item_rules(p_list);
    IF COALESCE(v_rules.r_approval, false) THEN
      v_kind := 'pending';
    END IF;
  END IF;
  v_gap := CASE v_kind WHEN 'collected' THEN interval '60 seconds' WHEN 'pending' THEN interval '60 seconds'
                       WHEN 'shopping' THEN interval '10 minutes' ELSE interval '30 seconds' END;

  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || p_list || ':' || p_actor || ':' || v_kind, 0));
  SELECT n.sent_at INTO v_last FROM public.clearlist_list_notifications n
  WHERE n.list_id = p_list AND n.actor_id = p_actor AND n.kind = v_kind;
  IF v_last > now() - v_gap THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + v_gap - now())))::int);
  END IF;

  IF v_kind IN ('collected', 'shopping') THEN
    WITH ticked AS (
      SELECT li.name, li.updated_at FROM public.list_items li
      WHERE v_kind = 'collected' AND li.list_id = p_list AND li.deleted_at IS NULL AND li.is_checked
        AND li.last_modified_by = p_actor AND (li.checked_by_id IS NULL OR li.checked_by_id = p_actor)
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
    SELECT CASE WHEN v_kind = 'collected' AND count(*) = 0 THEN NULL ELSE json_build_array(json_build_object(
      'count', count(*),
      'names', COALESCE((array_agg(t.name ORDER BY t.updated_at))[1:3], '{}'),
      'note', NULL,
      'all_done', v_kind = 'collected' AND NOT EXISTS (SELECT 1 FROM public.list_items li
                              WHERE li.list_id = p_list AND li.deleted_at IS NULL AND NOT li.is_checked
                                AND li.crossed_out_at IS NULL),
      'devices', COALESCE((SELECT json_agg(json_build_object('token', a.token, 'environment', a.environment, 'platform', a.platform))
                           FROM audience a), '[]'::json)))
    END INTO v_batches FROM ticked t;
  ELSIF v_kind = 'pending' THEN
    WITH waiting AS (
      SELECT li.name, li.tick_pending_at FROM public.list_items li
      WHERE li.list_id = p_list AND li.deleted_at IS NULL AND li.tick_pending_by = p_actor
        AND li.tick_pending_at > COALESCE(v_last, now() - interval '12 hours')
    ), audience AS (
      SELECT d.token, d.environment, d.platform FROM public.clearlist_push_devices d
      WHERE d.user_id <> p_actor
        AND d.user_id IN (SELECT v_list.user_id UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = v_root
                          UNION ALL SELECT s.user_id FROM public.list_shares s WHERE s.list_id = v_list.group_id)
        AND public.clearlist_item_admin(p_list, d.user_id)
        AND NOT EXISTS (SELECT 1 FROM public.list_shares s
                        WHERE s.list_id IN (v_root, v_list.group_id) AND s.user_id = d.user_id AND s.alerts_muted)
        AND COALESCE((SELECT p.items_collected FROM public.clearlist_notification_prefs p WHERE p.user_id = d.user_id), true)
    )
    SELECT CASE WHEN count(*) = 0 THEN NULL ELSE json_build_array(json_build_object(
      'count', count(*),
      'names', COALESCE((array_agg(w.name ORDER BY w.tick_pending_at))[1:3], '{}'),
      'note', NULL,
      'all_done', false,
      'devices', COALESCE((SELECT json_agg(json_build_object('token', a.token, 'environment', a.environment, 'platform', a.platform))
                           FROM audience a), '[]'::json)))
    END INTO v_batches FROM waiting w;
  ELSIF v_kind = 'reviewed' THEN
    WITH reviews AS (
      SELECT r.ticker_id, r.outcome, li.name, r.reviewed_at FROM public.clearlist_tick_reviews r
      JOIN public.list_items li ON li.id = r.item_id
      WHERE r.list_id = p_list AND r.reviewer_id = p_actor AND r.ticker_id <> p_actor
        AND r.reviewed_at > COALESCE(v_last, now() - interval '12 hours')
    ), per_person AS (
      SELECT x.ticker_id, x.outcome, count(*) AS n, (array_agg(x.name ORDER BY x.reviewed_at))[1:3] AS names
      FROM reviews x GROUP BY x.ticker_id, x.outcome
    )
    SELECT json_agg(json_build_object(
      'count', pp.n, 'names', pp.names, 'all_done', false, 'note', NULL, 'outcome', pp.outcome,
      'devices', COALESCE((SELECT json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform))
                           FROM public.clearlist_push_devices d WHERE d.user_id = pp.ticker_id), '[]'::json))
      ORDER BY pp.ticker_id, pp.outcome)
    INTO v_batches FROM per_person pp
    WHERE public.clearlist_user_active(pp.ticker_id)
      AND public.clearlist_list_role(p_list, pp.ticker_id) IS NOT NULL
      AND NOT EXISTS (SELECT 1 FROM public.list_shares s
                      WHERE s.list_id IN (v_root, v_list.group_id) AND s.user_id = pp.ticker_id AND s.alerts_muted)
      AND COALESCE((SELECT p.items_collected FROM public.clearlist_notification_prefs p WHERE p.user_id = pp.ticker_id), true);
  ELSE
    WITH theirs AS (
      SELECT li.assignee_id, li.name, li.notes, li.updated_at FROM public.list_items li
      WHERE li.list_id = p_list AND li.id = ANY(p_items) AND li.deleted_at IS NULL AND NOT li.is_checked
        AND li.assignee_id IS NOT NULL AND li.assignee_id <> p_actor AND li.last_modified_by = p_actor
        AND (v_kind = 'given' OR NULLIF(trim(li.notes), '') IS NOT NULL)
    ), per_person AS (
      SELECT t.assignee_id, count(*) AS n, (array_agg(t.name ORDER BY t.updated_at))[1:3] AS names,
        (array_agg(left(trim(t.notes), 120) ORDER BY t.updated_at))[1] AS note
      FROM theirs t GROUP BY t.assignee_id
    )
    SELECT json_agg(json_build_object(
      'count', pp.n, 'names', pp.names, 'all_done', false,
      'note', CASE WHEN v_kind = 'noted' THEN pp.note END,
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
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, v_kind)
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();
  SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO v_actor FROM public.clearlist_profiles p WHERE p.id = p_actor;
  RETURN json_build_object('status', 'send', 'kind', v_kind, 'actor', COALESCE(v_actor, 'Someone'),
    'list', json_build_object('name', v_list.name, 'emoji', v_list.emoji, 'type', v_list.list_type),
    'batches', v_batches);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) TO service_role;


-- ── The account export (D42) ────────────────────────────────────────────────

-- As in 20261218150200, with two changes. items also covers the rows the person removed, ticked or has a pending
-- tick on, on lists they are still on (their own history and approvals); lists carry the rule columns and
-- group_id as columns of grocery_lists. And one section at the end, tick_reviews: the reviews of their pending
-- ticks, and those they made, kept a day for the "reviewed" alert. Sections keep their order, so a cursor from
-- before stays valid.
CREATE OR REPLACE FUNCTION public.clearlist_account_export(p_cursor text DEFAULT NULL, p_limit integer DEFAULT 500)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  -- name, FROM clause (alias x), key expression (text, unique per caller), row expression (jsonb),
  -- predicate. $1 is the caller in both. Constants: nothing from the request reaches the SQL text.
  v_sections text[][] := ARRAY[
    ['lists', 'public.grocery_lists x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']', 'x.user_id = $1'],
    ['memberships', 'public.list_shares x', 'x.id::text',
     'to_jsonb(x) || jsonb_build_object(''list_name'', (SELECT l.name FROM public.grocery_lists l WHERE l.id = x.list_id))', 'x.user_id = $1'],
    ['items', 'public.list_items x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.user_id = $1 OR ((x.assignee_id = $1 OR x.last_modified_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL) '
       || 'OR ((x.removed_by = $1 OR x.checked_by_id = $1 OR x.tick_pending_by = $1) AND public.clearlist_list_role(x.list_id, $1) IS NOT NULL)'],
    ['activity', 'public.list_activity x', 'x.id::text', 'to_jsonb(x)',
     'x.user_id = $1 OR (public.clearlist_list_role(x.list_id, $1) IS NOT NULL AND trim(x.target_name) IN ('
       || 'SELECT trim(p.display_name) FROM public.clearlist_profiles p WHERE p.id = $1 '
       || 'UNION SELECT trim(s.display_name) FROM public.list_shares s WHERE s.user_id = $1))'],
    ['plan_votes', 'public.plan_votes x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['rsvps', 'public.list_rsvps x', 'x.list_id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_admins', 'public.trip_admins x', 'x.trip_id::text || ''|'' || x.user_id::text', 'to_jsonb(x)', 'x.user_id = $1 OR x.granted_by = $1'],
    ['invites', 'public.share_invites x', 'x.id::text',
     '(to_jsonb(x) - ARRAY[''token'', ''token_hash'']) - CASE WHEN x.used_by = $1 THEN '''' ELSE ''used_by'' END',
     'x.invited_by = $1 OR x.used_by = $1'],
    ['bills', 'public.bills x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']', 'x.created_by = $1'],
    ['bill_lines', 'public.bill_lines x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['bill_participants', 'public.bill_participants x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.user_id = $1 OR x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['bill_claims', 'public.bill_claims x', 'x.line_id::text || ''|'' || x.participant_id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.participant_id IN (SELECT p.id FROM public.bill_participants p WHERE p.user_id = $1) '
       || 'OR x.bill_id IN (SELECT b.id FROM public.bills b WHERE b.created_by = $1)'],
    ['settlements', 'public.bill_settlements x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     '$1 IN (x.from_user_id, x.to_user_id, x.created_by, x.confirmed_by)'],
    ['recurring_bills', 'public.bill_recurrences x', 'x.id::text', 'to_jsonb(x) - ARRAY[''last_modified_by'']',
     'x.created_by = $1 OR x.payer_user_id = $1 OR x.shares @> jsonb_build_array(jsonb_build_object(''user_id'', $1))'],
    ['recipes', 'public.recipes x', 'x.id::text', 'to_jsonb(x)', 'x.author_id = $1'],
    ['recipe_ingredients', 'public.recipe_ingredients x', 'x.id::text', 'to_jsonb(x)',
     'x.recipe_id IN (SELECT r.id FROM public.recipes r WHERE r.author_id = $1)'],
    ['recipe_imports', 'public.recipe_imports x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_ai_runs', 'public.trip_ai_runs x', 'x.id::text', 'to_jsonb(x) - ARRAY[''snapshot_hash'']', 'x.user_id = $1'],
    ['trip_ai_suggestions', 'public.trip_ai_suggestions x', 'x.id::text', 'to_jsonb(x)',
     'x.owner_user_id = $1 OR x.decided_by = $1 OR x.run_id IN (SELECT r.id FROM public.trip_ai_runs r WHERE r.user_id = $1)'],
    ['trip_ai_votes', 'public.trip_ai_votes x', 'x.suggestion_id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['trip_ai_consents', 'public.trip_ai_consents x', 'x.trip_id::text || ''|'' || x.mode', 'to_jsonb(x)', 'x.user_id = $1'],
    ['api_usage', 'public.clearlist_api_usage x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['ai_tasks', 'public.clearlist_ai_tasks x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['ai_spend', 'public.clearlist_ai_spend x', 'x.id::text', 'to_jsonb(x)', 'x.user_id = $1'],
    ['list_notifications', 'public.clearlist_list_notifications x', 'x.list_id::text || ''|'' || x.kind', 'to_jsonb(x)', 'x.actor_id = $1'],
    ['tick_reviews', 'public.clearlist_tick_reviews x', 'x.id::text', 'to_jsonb(x)', 'x.ticker_id = $1 OR x.reviewer_id = $1']];
  v_count integer := array_length(v_sections, 1);
  v_start integer := 1;
  v_after text := '';
  v_left integer;
  v_rows jsonb;
  v_n integer;
  v_last text;
  v_out jsonb := '{}'::jsonb;
  v_cursor text;
  v_more boolean := false;
  v_account jsonb;
  m text[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 OR char_length(p_cursor) > 300 THEN
    RAISE EXCEPTION 'Invalid account export request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_cursor IS NOT NULL THEN
    m := regexp_match(p_cursor, '^([0-9]{1,3}):([A-Za-z0-9_|.:-]{0,200})$');
    IF m IS NULL OR m[1]::integer NOT BETWEEN 1 AND v_count THEN
      RAISE EXCEPTION 'Invalid account export request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    v_start := m[1]::integer;
    v_after := m[2];
  END IF;

  -- Fill the page section by section, from the cursor on.
  v_left := p_limit;
  FOR i IN v_start .. v_count LOOP
    IF v_left = 0 THEN
      v_cursor := i || ':';
      v_more := true;
      EXIT;
    END IF;
    EXECUTE format('SELECT COALESCE(jsonb_agg(r.j ORDER BY r.k), ''[]''::jsonb), count(*)::integer, max(r.k) '
                   'FROM (SELECT %s AS k, %s AS j FROM %s WHERE (%s) AND %s > $2 ORDER BY 1 LIMIT $3) r',
                   v_sections[i][3], v_sections[i][4], v_sections[i][2], v_sections[i][5], v_sections[i][3])
      INTO v_rows, v_n, v_last USING v_uid, CASE WHEN i = v_start THEN v_after ELSE '' END, v_left;
    IF v_n > 0 THEN
      v_out := v_out || jsonb_build_object(v_sections[i][1], v_rows);
    END IF;
    IF v_n = v_left THEN
      v_left := 0;
      EXECUTE format('SELECT EXISTS (SELECT 1 FROM %s WHERE (%s) AND %s > $2)', v_sections[i][2], v_sections[i][5], v_sections[i][3])
        INTO v_more USING v_uid, v_last;
      IF v_more THEN
        v_cursor := i || ':' || v_last;
        EXIT;
      END IF;
    ELSE
      v_left := v_left - v_n;
    END IF;
  END LOOP;

  IF p_cursor IS NULL THEN
    v_account := jsonb_build_object(
      'profile', (SELECT to_jsonb(p) FROM public.clearlist_profiles p WHERE p.id = v_uid),
      'auth', (SELECT jsonb_strip_nulls(jsonb_build_object('id', a.j -> 'id', 'email', a.j -> 'email', 'phone', a.j -> 'phone',
                 'created_at', a.j -> 'created_at', 'last_sign_in_at', a.j -> 'last_sign_in_at',
                 'email_confirmed_at', a.j -> 'email_confirmed_at', 'providers', a.j #> '{raw_app_meta_data,providers}'))
               FROM (SELECT to_jsonb(u) AS j FROM auth.users u WHERE u.id = v_uid) a),
      'notification_prefs', (SELECT to_jsonb(n) FROM public.clearlist_notification_prefs n WHERE n.user_id = v_uid),
      'push_devices', (SELECT COALESCE(jsonb_agg(to_jsonb(d) - 'token' ORDER BY d.updated_at, d.platform), '[]'::jsonb)
                       FROM public.clearlist_push_devices d WHERE d.user_id = v_uid),
      'plan_grants', (SELECT COALESCE(jsonb_agg(to_jsonb(g) ORDER BY g.created_at, g.id), '[]'::jsonb)
                      FROM public.clearlist_plan_grants g WHERE g.user_id = v_uid),
      'betas', jsonb_build_object(
        'smart_inbox', (SELECT to_jsonb(b) FROM public.clearlist_inbox_beta_users b WHERE b.user_id = v_uid),
        'trip_ai', (SELECT to_jsonb(b) FROM public.clearlist_trip_ai_beta_users b WHERE b.user_id = v_uid)),
      'storage_objects', (SELECT COALESCE(jsonb_agg(jsonb_strip_nulls(jsonb_build_object('id', s.j -> 'id', 'bucket_id', s.j -> 'bucket_id', 'name', s.j -> 'name',
                            'created_at', s.j -> 'created_at', 'size', s.j #> '{metadata,size}', 'mimetype', s.j #> '{metadata,mimetype}'))
                            ORDER BY s.j ->> 'bucket_id', s.j ->> 'name'), '[]'::jsonb)
                          FROM (SELECT to_jsonb(o) AS j FROM storage.objects o
                                WHERE o.bucket_id <> 'inbox-private'
                                  AND (o.owner_id = v_uid::text OR o.owner = v_uid OR starts_with(o.name, v_uid::text || '/'))
                                ORDER BY o.bucket_id, o.name LIMIT 1000) s),
      'inbox', jsonb_build_object(
        'rpc', 'inbox_export', 'api', jsonb_build_object('function', 'inbox-api', 'op', 'export'),
        'imports', (SELECT count(*) FROM public.inbox_imports i WHERE i.owner_id = v_uid)));
  END IF;

  RETURN json_build_object('v', 1, 'generated_at', now(), 'user_id', v_uid, 'cursor', v_cursor, 'more', v_more,
    'account', v_account, 'sections', v_out);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_account_export(text, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_account_export(text, integer) TO authenticated;

-- ── Account deletion (D44) ──────────────────────────────────────────────────

-- As in 20261219100000, plus the leaver's id in the new columns of other people's rows: removed_by and
-- checked_by_id become NULL where they are the leaver, and the leaver's pending ticks are dropped.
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
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END,
    checked_by_id = CASE WHEN li.checked_by_id = p_user THEN NULL ELSE li.checked_by_id END,
    removed_by = CASE WHEN li.removed_by = p_user THEN NULL ELSE li.removed_by END,
    tick_pending_by = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_by END,
    tick_pending_at = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_at END,
    tick_pending_name = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_name END
  WHERE li.user_id IS DISTINCT FROM p_user
    AND (li.last_modified_by = p_user OR li.checked_by_id = p_user OR li.removed_by = p_user OR li.tick_pending_by = p_user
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

-- As in 20261219100000, with the leaver's own items also cleared of the leaver's id in checked_by_id and
-- removed_by, and of the leaver's pending tick, in the write that hands them over.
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
    last_modified_by = CASE WHEN li.last_modified_by = p_user THEN NULL ELSE li.last_modified_by END,
    checked_by_id = CASE WHEN li.checked_by_id = p_user THEN NULL ELSE li.checked_by_id END,
    removed_by = CASE WHEN li.removed_by = p_user THEN NULL ELSE li.removed_by END,
    tick_pending_by = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_by END,
    tick_pending_at = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_at END,
    tick_pending_name = CASE WHEN li.tick_pending_by = p_user THEN NULL ELSE li.tick_pending_name END
  FROM public.grocery_lists gl
  WHERE li.list_id = gl.id AND li.user_id = p_user AND gl.user_id <> p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;
