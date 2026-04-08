-- =============================================================================
-- 006_consolidate_permissive_policies.sql  (applied 2026-04-08 via MCP)
--
-- Resolves the bulk of multiple_permissive_policies WARNs from the perf
-- advisor. Postgres evaluates every permissive policy on every query, so
-- having 3 SELECT policies on list_items meant 3 evaluations per row.
-- Combining them with OR collapses that to 1 evaluation while preserving
-- every existing access guarantee.
--
-- Tables touched: grocery_lists, household_members, list_items,
-- recipe_ingredients, recipe_saves, recipes
-- =============================================================================

-- ── grocery_lists ────────────────────────────────────────────────────────────
DROP POLICY IF EXISTS "grocery_lists: collaborator read" ON public.grocery_lists;
DROP POLICY IF EXISTS "grocery_lists: owner read/write" ON public.grocery_lists;

CREATE POLICY "grocery_lists: read" ON public.grocery_lists FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = grocery_lists.id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
CREATE POLICY "grocery_lists: owner insert" ON public.grocery_lists FOR INSERT WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "grocery_lists: owner update" ON public.grocery_lists FOR UPDATE USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "grocery_lists: owner delete" ON public.grocery_lists FOR DELETE USING ((SELECT auth.uid()) = user_id);

-- ── household_members ────────────────────────────────────────────────────────
DROP POLICY IF EXISTS "household: collaborator read" ON public.household_members;
DROP POLICY IF EXISTS "household: user manage own" ON public.household_members;

CREATE POLICY "household: read" ON public.household_members FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.owner_id = household_members.user_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.collaborator_id = household_members.user_id AND sl.owner_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
CREATE POLICY "household: own insert" ON public.household_members FOR INSERT WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "household: own update" ON public.household_members FOR UPDATE USING ((SELECT auth.uid()) = user_id) WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "household: own delete" ON public.household_members FOR DELETE USING ((SELECT auth.uid()) = user_id);

-- ── list_items ───────────────────────────────────────────────────────────────
-- Note: there are TWO sharing tables in the schema (list_shares from migration
-- 003 and shared_lists from migration 001). Both are referenced by separate
-- policy sets. We OR them together so iOS code that uses either model works.
DROP POLICY IF EXISTS "list_items: owner read/write" ON public.list_items;
DROP POLICY IF EXISTS "list_items: collaborator read" ON public.list_items;
DROP POLICY IF EXISTS "list_items: editor delete" ON public.list_items;
DROP POLICY IF EXISTS "list_items: editor insert" ON public.list_items;
DROP POLICY IF EXISTS "list_items: editor update" ON public.list_items;
DROP POLICY IF EXISTS "Collaborators can read shared items" ON public.list_items;
DROP POLICY IF EXISTS "Collaborators can insert shared items" ON public.list_items;
DROP POLICY IF EXISTS "Collaborators can update shared items" ON public.list_items;
DROP POLICY IF EXISTS "Collaborators can delete shared items" ON public.list_items;

CREATE POLICY "list_items: read" ON public.list_items FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL)
  );
CREATE POLICY "list_items: insert" ON public.list_items FOR INSERT
  WITH CHECK (
    (SELECT auth.uid()) = user_id
    OR list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text]))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text)
  );
CREATE POLICY "list_items: update" ON public.list_items FOR UPDATE
  USING (
    (SELECT auth.uid()) = user_id
    OR list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text]))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text)
  );
CREATE POLICY "list_items: delete" ON public.list_items FOR DELETE
  USING (
    (SELECT auth.uid()) = user_id
    OR list_id IN (SELECT ls.list_id FROM list_shares ls WHERE ls.user_id = (SELECT auth.uid()) AND ls.role = ANY (ARRAY['owner'::text, 'editor'::text]))
    OR EXISTS (SELECT 1 FROM shared_lists sl WHERE sl.list_id = list_items.list_id AND sl.collaborator_id = (SELECT auth.uid()) AND sl.accepted_at IS NOT NULL AND sl.role = 'editor'::text)
  );

-- ── recipe_ingredients ───────────────────────────────────────────────────────
DROP POLICY IF EXISTS "recipe_ingredients: author full access" ON public.recipe_ingredients;
DROP POLICY IF EXISTS "recipe_ingredients: public recipe read" ON public.recipe_ingredients;

CREATE POLICY "recipe_ingredients: read" ON public.recipe_ingredients FOR SELECT
  USING (
    EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.author_id = (SELECT auth.uid()))
    OR EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.is_public = true AND r.deleted_at IS NULL)
  );
CREATE POLICY "recipe_ingredients: author insert" ON public.recipe_ingredients FOR INSERT
  WITH CHECK (EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.author_id = (SELECT auth.uid())));
CREATE POLICY "recipe_ingredients: author update" ON public.recipe_ingredients FOR UPDATE
  USING (EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.author_id = (SELECT auth.uid())));
CREATE POLICY "recipe_ingredients: author delete" ON public.recipe_ingredients FOR DELETE
  USING (EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_ingredients.recipe_id AND r.author_id = (SELECT auth.uid())));

-- ── recipe_saves ─────────────────────────────────────────────────────────────
DROP POLICY IF EXISTS "recipe_saves: owner read/write" ON public.recipe_saves;
DROP POLICY IF EXISTS "recipe_saves: public count read" ON public.recipe_saves;

CREATE POLICY "recipe_saves: read" ON public.recipe_saves FOR SELECT
  USING (
    (SELECT auth.uid()) = user_id
    OR EXISTS (SELECT 1 FROM recipes r WHERE r.id = recipe_saves.recipe_id AND r.is_public = true)
  );
CREATE POLICY "recipe_saves: own insert" ON public.recipe_saves FOR INSERT WITH CHECK ((SELECT auth.uid()) = user_id);
CREATE POLICY "recipe_saves: own delete" ON public.recipe_saves FOR DELETE USING ((SELECT auth.uid()) = user_id);

-- ── recipes ──────────────────────────────────────────────────────────────────
DROP POLICY IF EXISTS "recipes: author full access" ON public.recipes;
DROP POLICY IF EXISTS "recipes: public read" ON public.recipes;

CREATE POLICY "recipes: read" ON public.recipes FOR SELECT
  USING (
    (SELECT auth.uid()) = author_id
    OR (is_public = true AND deleted_at IS NULL)
  );
CREATE POLICY "recipes: author insert" ON public.recipes FOR INSERT WITH CHECK ((SELECT auth.uid()) = author_id);
CREATE POLICY "recipes: author update" ON public.recipes FOR UPDATE USING ((SELECT auth.uid()) = author_id) WITH CHECK ((SELECT auth.uid()) = author_id);
CREATE POLICY "recipes: author delete" ON public.recipes FOR DELETE USING ((SELECT auth.uid()) = author_id);
