-- Ideas board voting (holiday plan M9.4, 12 November 2026). Members of a
-- shared trip vote for the plans in a stop's Ideas, and the board sorts by
-- votes (docs/plans/designs/M9c-votes-web-trip.md, part A).
--
-- A vote is one row per (plan, member) holding an absolute flag. Taking a
-- vote back sets the flag false, so realtime carries it as an UPDATE, which
-- RLS filters per subscriber. Rows are deleted only by the server's
-- clean-ups: a member leaving the trip (or Stop Sharing), a list leaving its
-- trip, a plan or list deleted for good, an account deleted.
--
-- Who may vote: every member of the trip, viewers included. A vote is the
-- voter's own row, as an RSVP is (20261019120000). Clients read the table
-- through RLS and write it only through clearlist_set_plan_vote, which
-- refuses a non-member before it reads the plan (the 20261107160000 rule).
--
-- Step A. Non-destructive: one table, one RPC, two trigger functions and the
-- realtime publication. Older apps never read the table.

-- ── Table ───────────────────────────────────────────────────────────────────

CREATE TABLE public.plan_votes (
  -- A random key the server makes. Realtime can't filter a DELETE event or
  -- check it against RLS, so a clean-up's DELETE may reach other trips'
  -- subscribers: with only this key, it names neither the plan nor the person.
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  item_id uuid NOT NULL REFERENCES public.list_items(id) ON DELETE CASCADE,
  -- The plan's list, which clearlist_set_plan_vote checks: RLS reads the role
  -- through it and the trip's channel filters on it. The apps never move a
  -- plan to another list (M5: a move is a copy and a delete).
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  voted boolean NOT NULL,
  -- clock_timestamp() under the row lock, so one row's stamps follow commit
  -- order; the apps order rows by it (SYNC_SPEC §12.6).
  updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  CONSTRAINT plan_votes_one_per_member UNIQUE (item_id, user_id)
);
-- Pulls and realtime (list_id) and the clean-ups (user_id). The unique
-- constraint's index serves a plan's votes.
CREATE INDEX plan_votes_list ON public.plan_votes (list_id);
CREATE INDEX plan_votes_user ON public.plan_votes (user_id);

-- ── Row-level security and grants ───────────────────────────────────────────

ALTER TABLE public.plan_votes ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.plan_votes FROM PUBLIC, anon, authenticated;
GRANT SELECT ON TABLE public.plan_votes TO authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.plan_votes TO service_role;
CREATE POLICY "clearlist: active account" ON public.plan_votes AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
-- Every member of the trip reads every vote on its lists. clearlist_bill_role
-- (20261107160000) is the caller's role on a live list through its trip's
-- root: it's the bills' helper, but nothing in it is about bills.
CREATE POLICY "plan_votes: member read" ON public.plan_votes FOR SELECT TO authenticated
  USING (public.clearlist_bill_role(list_id) IS NOT NULL);

-- ── Voting ──────────────────────────────────────────────────────────────────

-- The caller's vote on p_item, a plan of p_list: p_voted true to vote, false
-- to take it back. Absolute and idempotent, so a retried or replayed call
-- lands the same row. Returns the stored row (the apps keep its stamp).
--
-- Order of checks: the caller must be an active member of p_list (any role)
-- before the plan is read, so a stranger learns nothing, not even whether
-- the plan exists (42501, one message). Then the plan must be p_list's
-- (P0002). A vote (not taking one back) needs a live plan on a trip node
-- (23514): taking a vote back always works, so an offline un-vote of a plan
-- deleted meanwhile still lands. Nothing locks the plan: a vote racing its
-- plan's deletion leaves a vote on a tombstone, which no app shows.
CREATE FUNCTION public.clearlist_set_plan_vote(p_list uuid, p_item uuid, p_voted boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_plan record;
  v_row record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_account_active()
     OR p_list IS NULL OR public.clearlist_bill_list_role(p_list, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF p_item IS NULL OR p_voted IS NULL THEN
    RAISE EXCEPTION 'Invalid vote' USING ERRCODE = '22023';
  END IF;
  SELECT i.deleted_at, l.layout INTO v_plan
  FROM public.list_items i JOIN public.grocery_lists l ON l.id = i.list_id
  WHERE i.id = p_item AND i.list_id = p_list;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'No such plan on this list' USING ERRCODE = 'P0002';
  END IF;
  IF p_voted AND v_plan.layout IS DISTINCT FROM 'itinerary' THEN
    RAISE EXCEPTION 'Votes are for trips' USING ERRCODE = '23514';
  END IF;
  IF p_voted AND v_plan.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'The plan was deleted' USING ERRCODE = '23514';
  END IF;
  -- ON CONFLICT locks the existing row before SET runs, so of two writers the
  -- second stamps after the first committed.
  INSERT INTO public.plan_votes AS v (item_id, list_id, user_id, voted, updated_at)
  VALUES (p_item, p_list, v_uid, p_voted, clock_timestamp())
  ON CONFLICT (item_id, user_id) DO UPDATE SET voted = EXCLUDED.voted, updated_at = clock_timestamp()
  RETURNING v.id, v.item_id, v.list_id, v.user_id, v.voted, v.updated_at INTO v_row;
  RETURN json_build_object('id', v_row.id, 'item_id', v_row.item_id, 'list_id', v_row.list_id,
                           'user_id', v_row.user_id, 'voted', v_row.voted, 'updated_at', v_row.updated_at);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_set_plan_vote(uuid, uuid, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_set_plan_vote(uuid, uuid, boolean) TO authenticated;

-- ── Clean-ups ───────────────────────────────────────────────────────────────

-- Leaving a trip (or being removed, or Stop Sharing, which deletes every
-- membership) takes the person's votes in every list of the tree, as
-- list_shares_release_assignments (20261107150000) releases their plans.
-- Memberships exist only on roots, so OLD.list_id is the trip. Skipped when
-- the list itself is going (its votes go with it by cascade).
CREATE FUNCTION public.list_shares_release_votes() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    DELETE FROM public.plan_votes v
    WHERE v.user_id = OLD.user_id
      AND v.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = OLD.list_id OR l.root_list_id = OLD.list_id);
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_votes() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_votes AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_votes();

-- A list that leaves its trip (or a trip that moves into another) drops its
-- votes: they were cast by members of a trip that no longer holds it. The
-- trigger also lists parent_list_id because a move always sets it, while
-- root_list_id may be set only by grocery_lists_tree_guard, and a
-- column-specific trigger ignores a change a BEFORE trigger makes. WHEN
-- compares the stored roots.
CREATE FUNCTION public.grocery_lists_release_votes() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.plan_votes WHERE list_id = NEW.id;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_release_votes() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_release_votes AFTER UPDATE OF parent_list_id, root_list_id ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.root_list_id IS DISTINCT FROM NEW.root_list_id)
  EXECUTE FUNCTION public.grocery_lists_release_votes();

-- ── Realtime ────────────────────────────────────────────────────────────────

-- Every column (the binding filters on list_id; the apps read voted and
-- updated_at). Default replica identity: a DELETE carries only id. Guarded,
-- because the test databases have no publication (bootstrap.py creates it).
DO $$ BEGIN
  IF EXISTS (SELECT 1 FROM pg_publication WHERE pubname = 'supabase_realtime') THEN
    BEGIN
      ALTER PUBLICATION supabase_realtime ADD TABLE public.plan_votes;
    EXCEPTION WHEN duplicate_object THEN NULL;
    END;
  END IF;
END $$;
