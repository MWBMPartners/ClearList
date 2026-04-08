-- =============================================================================
-- 005_rls_initplan_optimization.sql
-- Applied: 2026-04-08 via Supabase MCP
--
-- Resolves all 49 auth_rls_initplan WARN-level findings from the perf advisor.
-- The pattern is to wrap auth.uid() and auth.role() in (SELECT ...) so that
-- Postgres evaluates them once per query instead of once per row. For tables
-- that grow into the thousands (list_items, purchase_items, list_activity)
-- this is the difference between O(rows) and O(1) auth lookups.
-- =============================================================================

ALTER POLICY "budget_history: owner read/write" ON public.budget_history
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "api_usage: owner read" ON public.clearlist_api_usage
  USING ((SELECT auth.uid()) = user_id);
ALTER POLICY "api_usage: service_role insert" ON public.clearlist_api_usage
  WITH CHECK ((SELECT auth.role()) = 'service_role'::text);

ALTER POLICY "profiles: owner read/write" ON public.clearlist_profiles
  USING ((SELECT auth.uid()) = id) WITH CHECK ((SELECT auth.uid()) = id);

ALTER POLICY "fbt: owner read/write" ON public.frequently_bought_together
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "grocery_lists: collaborator read" ON public.grocery_lists
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = grocery_lists.id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL));
ALTER POLICY "grocery_lists: owner read/write" ON public.grocery_lists
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "household: collaborator read" ON public.household_members
  USING (
    EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.owner_id = household_members.user_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.collaborator_id = household_members.user_id AND sl.owner_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
ALTER POLICY "household: user manage own" ON public.household_members
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "item_variants: owner read/write" ON public.item_variants
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "Members can log activity" ON public.list_activity
  WITH CHECK (user_id = (SELECT auth.uid()) AND list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid())));
ALTER POLICY "Members can view activity" ON public.list_activity
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid())));

ALTER POLICY "Collaborators can delete shared items" ON public.list_items
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text])));
ALTER POLICY "Collaborators can insert shared items" ON public.list_items
  WITH CHECK (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text])));
ALTER POLICY "Collaborators can read shared items" ON public.list_items
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid())));
ALTER POLICY "Collaborators can update shared items" ON public.list_items
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text])));
ALTER POLICY "list_items: collaborator read" ON public.list_items
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL));
ALTER POLICY "list_items: editor delete" ON public.list_items
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text));
ALTER POLICY "list_items: editor insert" ON public.list_items
  WITH CHECK (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text));
ALTER POLICY "list_items: editor update" ON public.list_items
  USING (EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text));
ALTER POLICY "list_items: owner read/write" ON public.list_items
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "Members can view shares" ON public.list_shares
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid())));
ALTER POLICY "Owner can update shares" ON public.list_shares
  USING (list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = 'owner'::text));
ALTER POLICY "Users can insert own membership" ON public.list_shares
  WITH CHECK (user_id = (SELECT auth.uid()));
ALTER POLICY "Users can leave or owner can remove" ON public.list_shares
  USING (user_id = (SELECT auth.uid()) OR list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = 'owner'::text));

ALTER POLICY "purchase_history: owner read/write" ON public.purchase_history
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
ALTER POLICY "purchase_items: owner read/write" ON public.purchase_items
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "scan_log: owner read" ON public.receipt_scan_log
  USING ((SELECT auth.uid()) = user_id);
ALTER POLICY "scan_log: service_role insert" ON public.receipt_scan_log
  WITH CHECK ((SELECT auth.role()) = 'service_role'::text);

ALTER POLICY "recipe_imports: owner read/write" ON public.recipe_imports
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
ALTER POLICY "recipe_ingredients: author full access" ON public.recipe_ingredients
  USING (EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.author_id = (SELECT auth.uid())));
ALTER POLICY "recipe_saves: owner read/write" ON public.recipe_saves
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
ALTER POLICY "recipes: author full access" ON public.recipes
  USING ((SELECT auth.uid()) = author_id) WITH CHECK ((SELECT auth.uid()) = author_id);

ALTER POLICY "Authenticated users can read invite" ON public.share_invites
  USING ((SELECT auth.uid()) IS NOT NULL);
ALTER POLICY "Owner can create invites" ON public.share_invites
  WITH CHECK (invited_by = (SELECT auth.uid()) AND list_id IN (SELECT list_shares.list_id FROM list_shares WHERE list_shares.user_id = (SELECT auth.uid()) AND list_shares.role = 'owner'::text));
ALTER POLICY "Owner can revoke invites" ON public.share_invites
  USING (list_id IN (SELECT list_shares.list_id FROM list_shares WHERE list_shares.user_id = (SELECT auth.uid()) AND list_shares.role = 'owner'::text));
ALTER POLICY "Owner can view invites" ON public.share_invites
  USING (list_id IN (SELECT list_shares.list_id FROM list_shares WHERE list_shares.user_id = (SELECT auth.uid()) AND list_shares.role = 'owner'::text));

ALTER POLICY "item_comments: read shared" ON public.shared_item_comments
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_item_comments.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_item_comments.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
ALTER POLICY "item_comments: user delete own" ON public.shared_item_comments
  USING ((SELECT auth.uid()) = user_id);
ALTER POLICY "item_comments: user insert" ON public.shared_item_comments
  WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "shared_activity: read shared" ON public.shared_list_activity
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_activity.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_activity.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
ALTER POLICY "shared_activity: user insert" ON public.shared_list_activity
  WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "presence: read shared" ON public.shared_list_presence
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_presence.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_presence.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
ALTER POLICY "presence: user manage own" ON public.shared_list_presence
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "spending: read shared" ON public.shared_list_spending
  USING (
    EXISTS (SELECT 1 FROM grocery_lists gl WHERE gl.id = shared_list_spending.list_id AND gl.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = shared_list_spending.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
ALTER POLICY "spending: user manage own" ON public.shared_list_spending
  USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);

ALTER POLICY "shared_lists: collaborator read" ON public.shared_lists
  USING ((SELECT auth.uid()) = collaborator_id);
ALTER POLICY "shared_lists: collaborator update own" ON public.shared_lists
  USING ((SELECT auth.uid()) = collaborator_id) WITH CHECK ((SELECT auth.uid()) = collaborator_id);
ALTER POLICY "shared_lists: owner manage" ON public.shared_lists
  USING ((SELECT auth.uid()) = owner_id) WITH CHECK ((SELECT auth.uid()) = owner_id);
