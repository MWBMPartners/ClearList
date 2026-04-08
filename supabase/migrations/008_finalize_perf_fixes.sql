-- =============================================================================
-- 008_finalize_perf_fixes.sql  (applied 2026-04-08 via MCP)
--
-- 1. Re-creates the FK-covering indexes that 007 dropped. They appeared
--    "unused" only because the database was newly created — in a fresh DB
--    pg_stat_user_indexes reports zero scans on every index. They are
--    load-bearing for CASCADE delete and join performance.
--
-- 2. Consolidates the remaining multiple_permissive_policies findings on
--    share_invites, shared_list_presence, shared_list_spending, shared_lists.
--    006 covered the bulk; this finishes the job.
--
-- After this migration the perf advisor reports 0 WARNs (down from 133).
-- Only INFO findings remain — all "unused index" notes for FK indexes that
-- haven't been queried yet, which is expected on a fresh database.
-- =============================================================================

-- ── 1. Re-add FK covering indexes ────────────────────────────────────────────
CREATE INDEX IF NOT EXISTS idx_clearlist_api_usage_user_id   ON public.clearlist_api_usage(user_id);
CREATE INDEX IF NOT EXISTS idx_grocery_lists_user_id         ON public.grocery_lists(user_id);
CREATE INDEX IF NOT EXISTS idx_list_items_list_id            ON public.list_items(list_id);
CREATE INDEX IF NOT EXISTS idx_list_items_user_id            ON public.list_items(user_id);
CREATE INDEX IF NOT EXISTS idx_purchase_history_user_id      ON public.purchase_history(user_id);
CREATE INDEX IF NOT EXISTS idx_purchase_items_receipt_id     ON public.purchase_items(receipt_id);
CREATE INDEX IF NOT EXISTS idx_purchase_items_user_id        ON public.purchase_items(user_id);
CREATE INDEX IF NOT EXISTS idx_receipt_scan_log_user_id      ON public.receipt_scan_log(user_id);
CREATE INDEX IF NOT EXISTS idx_recipe_imports_recipe_id      ON public.recipe_imports(recipe_id);
CREATE INDEX IF NOT EXISTS idx_recipe_imports_user_id        ON public.recipe_imports(user_id);
CREATE INDEX IF NOT EXISTS idx_recipe_ingredients_recipe_id  ON public.recipe_ingredients(recipe_id);
CREATE INDEX IF NOT EXISTS idx_recipe_saves_user_id          ON public.recipe_saves(user_id);
CREATE INDEX IF NOT EXISTS idx_recipes_author_id             ON public.recipes(author_id);
CREATE INDEX IF NOT EXISTS idx_shared_item_comments_list_id  ON public.shared_item_comments(list_id);
CREATE INDEX IF NOT EXISTS idx_shared_list_activity_list_id  ON public.shared_list_activity(list_id);
CREATE INDEX IF NOT EXISTS idx_shared_lists_collaborator_id  ON public.shared_lists(collaborator_id);

-- ── 2. Consolidate remaining permissive policies ─────────────────────────────

-- share_invites
DROP POLICY IF EXISTS "Authenticated users can read invite" ON public.share_invites;
DROP POLICY IF EXISTS "Owner can view invites" ON public.share_invites;

CREATE POLICY "share_invites: read" ON public.share_invites FOR SELECT
  USING (
    (SELECT auth.uid()) IS NOT NULL
    OR list_id IN (SELECT list_shares.list_id FROM list_shares WHERE list_shares.user_id = (SELECT auth.uid()) AND list_shares.role = 'owner'::text)
  );

-- shared_list_presence
DROP POLICY IF EXISTS "presence: read shared" ON public.shared_list_presence;
DROP POLICY IF EXISTS "presence: user manage own" ON public.shared_list_presence;

CREATE POLICY "presence: read" ON public.shared_list_presence FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_presence.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_presence.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
CREATE POLICY "presence: own insert" ON public.shared_list_presence FOR INSERT WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "presence: own update" ON public.shared_list_presence FOR UPDATE USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "presence: own delete" ON public.shared_list_presence FOR DELETE USING ((SELECT auth.uid()) = user_id);

-- shared_list_spending
DROP POLICY IF EXISTS "spending: read shared" ON public.shared_list_spending;
DROP POLICY IF EXISTS "spending: user manage own" ON public.shared_list_spending;

CREATE POLICY "spending: read" ON public.shared_list_spending FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_spending.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_spending.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
CREATE POLICY "spending: own insert" ON public.shared_list_spending FOR INSERT WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "spending: own update" ON public.shared_list_spending FOR UPDATE USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "spending: own delete" ON public.shared_list_spending FOR DELETE USING ((SELECT auth.uid()) = user_id);

-- shared_lists
DROP POLICY IF EXISTS "shared_lists: collaborator read" ON public.shared_lists;
DROP POLICY IF EXISTS "shared_lists: collaborator update own" ON public.shared_lists;
DROP POLICY IF EXISTS "shared_lists: owner manage" ON public.shared_lists;

CREATE POLICY "shared_lists: read" ON public.shared_lists FOR SELECT
  USING ((SELECT auth.uid()) = owner_id OR (SELECT auth.uid()) = collaborator_id);
CREATE POLICY "shared_lists: owner insert" ON public.shared_lists FOR INSERT WITH CHECK ((SELECT auth.uid()) = owner_id);
CREATE POLICY "shared_lists: update" ON public.shared_lists FOR UPDATE
  USING ((SELECT auth.uid()) = owner_id OR (SELECT auth.uid()) = collaborator_id)
  WITH CHECK ((SELECT auth.uid()) = owner_id OR (SELECT auth.uid()) = collaborator_id);
CREATE POLICY "shared_lists: owner delete" ON public.shared_lists FOR DELETE USING ((SELECT auth.uid()) = owner_id);
