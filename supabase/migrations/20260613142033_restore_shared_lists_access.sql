-- =============================================================================
-- 013 — Restore shared_lists-based access (un-break the deployed client)
-- =============================================================================
--
-- REGRESSION FIX. The production app build joins a shared list by writing an
-- accepted row to the LEGACY `shared_lists` table (list_id, owner_id,
-- collaborator_id, role, accepted_at) — the substrate from migrations 002–008.
--
-- Migration 009 rewrote the `grocery_lists` / `list_items` RLS to derive
-- membership ONLY from the NEW `list_shares` table and dropped the original
-- `shared_lists`-based read/write clauses. Result: a collaborator joins
-- successfully (a `shared_lists` row is created), but is then invisible to RLS
-- and cannot read the list — surfacing in the app as
-- "Joined the list, but couldn't load it" (an empty/!200 fetch).
--
-- Verified live: a collaborator with an accepted `shared_lists` row reads
-- 0 lists / 0 items under the post-009 policies.
--
-- This migration re-adds `shared_lists` access ADDITIVELY (the `list_shares`
-- clauses stay, so the newer token-based client keeps working) using
-- recursion-safe SECURITY DEFINER helpers, one permissive policy per action
-- (keeps the Session 18 perf cleanup intact).
--
-- SECURITY NOTE: this restores the app's original "possession of the share
-- link grants access" model — a `shared_lists` membership is self-insertable by
-- a collaborator who knows the list UUID (the link is the bearer secret, same
-- as before 009). The newer `list_shares` + single-use-token `accept_invite`
-- flow is stronger; migrating the client to it is the recommended long-term
-- path. We are NOT tightening `shared_lists` INSERT here because the deployed
-- client depends on self-insert to join.
-- =============================================================================

-- ── Recursion-safe membership helpers for the legacy table ──────────────────

CREATE OR REPLACE FUNCTION public.is_shared_collaborator(p_list_id uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT EXISTS (
    SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id
      AND collaborator_id = p_user
      AND accepted_at IS NOT NULL
  );
$$;

CREATE OR REPLACE FUNCTION public.has_shared_write(p_list_id uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT EXISTS (
    SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id
      AND collaborator_id = p_user
      AND accepted_at IS NOT NULL
      AND role IN ('owner', 'editor')
  );
$$;

REVOKE EXECUTE ON FUNCTION public.is_shared_collaborator(uuid, uuid) FROM PUBLIC;
REVOKE EXECUTE ON FUNCTION public.has_shared_write(uuid, uuid)        FROM PUBLIC;
GRANT  EXECUTE ON FUNCTION
  public.is_shared_collaborator(uuid, uuid),
  public.has_shared_write(uuid, uuid)
TO authenticated, service_role;

-- ── grocery_lists: read + update ────────────────────────────────────────────

DROP POLICY IF EXISTS "grocery_lists: read" ON grocery_lists;
CREATE POLICY "grocery_lists: read" ON grocery_lists
  FOR SELECT
  USING (
    user_id = (SELECT auth.uid())
    OR public.is_list_member(id, (SELECT auth.uid()))
    OR public.is_shared_collaborator(id, (SELECT auth.uid()))
  );

DROP POLICY IF EXISTS "grocery_lists: update" ON grocery_lists;
CREATE POLICY "grocery_lists: update" ON grocery_lists
  FOR UPDATE
  USING (
    user_id = (SELECT auth.uid())
    OR public.has_list_role(id, (SELECT auth.uid()), ARRAY['owner','editor'])
    OR public.has_shared_write(id, (SELECT auth.uid()))
  )
  WITH CHECK (
    user_id = (SELECT auth.uid())
    OR public.has_list_role(id, (SELECT auth.uid()), ARRAY['owner','editor'])
    OR public.has_shared_write(id, (SELECT auth.uid()))
  );

-- ── list_items: read / insert / update / delete ─────────────────────────────

DROP POLICY IF EXISTS "list_items: read" ON list_items;
CREATE POLICY "list_items: read" ON list_items
  FOR SELECT
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.is_list_member(list_id, (SELECT auth.uid()))
    OR public.is_shared_collaborator(list_id, (SELECT auth.uid()))
  );

DROP POLICY IF EXISTS "list_items: insert" ON list_items;
CREATE POLICY "list_items: insert" ON list_items
  FOR INSERT
  WITH CHECK (
    user_id = (SELECT auth.uid())
    AND (
      public.is_list_owner(list_id, (SELECT auth.uid()))
      OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
      OR public.has_shared_write(list_id, (SELECT auth.uid()))
    )
  );

DROP POLICY IF EXISTS "list_items: update" ON list_items;
CREATE POLICY "list_items: update" ON list_items
  FOR UPDATE
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
    OR public.has_shared_write(list_id, (SELECT auth.uid()))
  )
  WITH CHECK (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
    OR public.has_shared_write(list_id, (SELECT auth.uid()))
  );

DROP POLICY IF EXISTS "list_items: delete" ON list_items;
CREATE POLICY "list_items: delete" ON list_items
  FOR DELETE
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
    OR public.has_shared_write(list_id, (SELECT auth.uid()))
  );
