-- =============================================================================
-- Close the legacy shared_lists self-join and guard list ownership
-- =============================================================================
--
-- 1. Joining now always goes through accept_invite (single-use, hashed token,
--    written to list_shares). The legacy shared_lists table no longer has any
--    client writer, yet its UPDATE policy still lets a collaborator rewrite their own row (role,
--    acceptance). sharing_security_hardening already removed shared_lists
--    from the grocery_lists / list_items policies; this closes the table
--    itself. Only the list owner may write shared_lists from here on.
--
-- 2. grocery_lists UPDATE allows editors. user_id is already pinned by
--    clearlist_stamp_modified (009), but an editor's metadata upsert still
--    rewrote the owner's is_archived / is_pinned / deleted_at, and the app
--    treats deleted_at as "the owner stopped sharing". A trigger now keeps
--    those columns owner-only.
-- =============================================================================

-- ── 1. shared_lists: owner-only writes ──────────────────────────────────────

DO $$
DECLARE
  pol record;
BEGIN
  FOR pol IN
    SELECT policyname
    FROM pg_policies
    WHERE schemaname = 'public'
      AND tablename  = 'shared_lists'
      AND cmd IN ('INSERT', 'UPDATE', 'DELETE', 'ALL')
  LOOP
    EXECUTE format('DROP POLICY IF EXISTS %I ON public.shared_lists', pol.policyname);
  END LOOP;
END $$;

CREATE POLICY "shared_lists: owner insert" ON public.shared_lists
  FOR INSERT
  WITH CHECK (
    owner_id = (SELECT auth.uid())
    AND public.is_list_owner(list_id, (SELECT auth.uid()))
  );

CREATE POLICY "shared_lists: owner update" ON public.shared_lists
  FOR UPDATE
  USING (owner_id = (SELECT auth.uid()))
  WITH CHECK (
    owner_id = (SELECT auth.uid())
    AND public.is_list_owner(list_id, (SELECT auth.uid()))
  );

-- A collaborator may still remove themselves (leave).
CREATE POLICY "shared_lists: owner or self delete" ON public.shared_lists
  FOR DELETE
  USING (
    owner_id = (SELECT auth.uid())
    OR collaborator_id = (SELECT auth.uid())
  );

-- ── 2. grocery_lists: owner-only columns ────────────────────────────────────

CREATE OR REPLACE FUNCTION public.grocery_lists_guard_owner_columns()
RETURNS trigger
LANGUAGE plpgsql
SET search_path = public, pg_temp
AS $$
BEGIN
  -- Service role and SECURITY DEFINER maintenance run without a JWT subject.
  IF (SELECT auth.uid()) IS NULL OR OLD.user_id = (SELECT auth.uid()) THEN
    RETURN NEW;
  END IF;

  NEW.is_archived := OLD.is_archived;
  NEW.is_pinned   := OLD.is_pinned;
  NEW.deleted_at  := OLD.deleted_at;
  RETURN NEW;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.grocery_lists_guard_owner_columns() FROM PUBLIC;

DROP TRIGGER IF EXISTS grocery_lists_guard_owner_columns ON public.grocery_lists;
CREATE TRIGGER grocery_lists_guard_owner_columns
  BEFORE UPDATE ON public.grocery_lists
  FOR EACH ROW
  EXECUTE FUNCTION public.grocery_lists_guard_owner_columns();
