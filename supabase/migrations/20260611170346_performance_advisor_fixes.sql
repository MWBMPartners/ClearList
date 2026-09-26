-- =============================================================================
-- 012 — Performance-advisor fixes
-- =============================================================================
--
-- From `get_advisors --type performance` (2026-06-11). Only the genuinely
-- actionable WARNs are addressed:
--
--   1. duplicate_index — migration 009 added user_id/list_id indexes that
--      duplicate ones the 002–008 substrate already created. Drop the 009
--      copies (keep the originals).
--   2. multiple_permissive_policies on clearlist_profiles (SELECT) — the
--      "owner write" policy was FOR ALL, so it ALSO ran as a second permissive
--      SELECT policy alongside "profiles: read". Split it into INSERT/UPDATE/
--      DELETE so exactly one SELECT policy remains. Read/write behaviour is
--      unchanged (still: any signed-in user may read profiles; owner writes own).
--   3. multiple_permissive_policies on shared_lists (INSERT) — "collaborator
--      accept" (uid = collaborator_id) is a strict subset of "insert"
--      (uid = owner_id OR uid = collaborator_id). Drop the redundant one.
--      (shared_lists is the legacy table; the live co-op uses list_shares.)
--
-- The 31 "unused_index" INFOs are intentionally NOT acted on: the database has
-- no production data yet, so every index reads as unused. They are correct
-- anticipatory FK / RLS-join indexes and must stay.
-- =============================================================================

-- 1. Duplicate indexes (drop the 009 copies)
DROP INDEX IF EXISTS public.idx_list_shares_user;    -- == idx_list_shares_user_id
DROP INDEX IF EXISTS public.idx_share_invites_list;  -- == idx_share_invites_list_id

-- 2. clearlist_profiles — one SELECT policy only
DROP POLICY IF EXISTS "profiles: owner write" ON clearlist_profiles;

CREATE POLICY "profiles: owner insert" ON clearlist_profiles
  FOR INSERT WITH CHECK ((SELECT auth.uid()) = id);

CREATE POLICY "profiles: owner update" ON clearlist_profiles
  FOR UPDATE USING ((SELECT auth.uid()) = id) WITH CHECK ((SELECT auth.uid()) = id);

CREATE POLICY "profiles: owner delete" ON clearlist_profiles
  FOR DELETE USING ((SELECT auth.uid()) = id);
-- "profiles: read" (FOR SELECT) is left as the sole SELECT policy.

-- 3. shared_lists — drop the redundant INSERT policy
DROP POLICY IF EXISTS "shared_lists: collaborator accept" ON shared_lists;
