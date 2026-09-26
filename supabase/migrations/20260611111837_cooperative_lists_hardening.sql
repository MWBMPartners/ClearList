-- =============================================================================
-- 009 — Cooperative Lists: hardening + realtime enablement
-- =============================================================================
--
-- The live project (awflqeelefizohkgcopn) already contains a collaboration
-- substrate created in migrations 002–008 (list_shares, share_invites,
-- list_activity, last_modified_by/version columns). It had never been
-- exercised (all tables empty) and audit found four blocking defects:
--
--   1. share_invites "read" policy leaked EVERY invite token to ANY
--      authenticated user  →  anyone could harvest tokens and join any list.
--   2. list_shares "insert own membership" let any user grant themselves a
--      row (any role!) on any list  →  privilege escalation.
--   3. Several policies queried their own table (list_shares policies
--      selecting from list_shares)  →  infinite RLS recursion at query time.
--   4. accept_invite() queried clearlist_profiles.user_id — a column that
--      does not exist (PK is `id`)  →  runtime failure on every call.
--
-- This migration rewrites the policy set around three SECURITY DEFINER
-- helpers (recursion-free), repairs accept_invite, adds preview_invite,
-- adds server-side stamping (last_modified_by / version / owner
-- preservation), and adds the tables to the realtime publication.
--
-- Client contract (iOS SharedListSyncEngine):
--   • membership   = list_shares   (owner bootstraps their own 'owner' row)
--   • invites      = share_invites (single-use token, client sets expiry)
--   • accept       = rpc/accept_invite(p_token)   → json
--   • preview      = rpc/preview_invite(p_token)  → json (pre-auth OK)
--   • activity     = list_activity (client-inserted, RLS member-checked)
--   • echo filter  = list_items.last_modified_by / grocery_lists.last_modified_by
--   • soft delete  = list_items.deleted_at (never hard-delete shared items)
-- =============================================================================


-- ---------------------------------------------------------------------------
-- 1. SECURITY DEFINER membership helpers (break RLS recursion)
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION public.is_list_owner(p_list_id uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT EXISTS (
    SELECT 1 FROM grocery_lists
    WHERE id = p_list_id AND user_id = p_user
  );
$$;

CREATE OR REPLACE FUNCTION public.is_list_member(p_list_id uuid, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user
  );
$$;

CREATE OR REPLACE FUNCTION public.has_list_role(p_list_id uuid, p_user uuid, p_roles text[])
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
  SELECT EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user AND role = ANY (p_roles)
  );
$$;


-- ---------------------------------------------------------------------------
-- 2. Server-side stamping: last_modified_by, version, owner preservation
-- ---------------------------------------------------------------------------
-- last_modified_by is the echo-suppression field: clients ignore realtime
-- events whose last_modified_by equals their own user id.

ALTER TABLE grocery_lists ADD COLUMN IF NOT EXISTS last_modified_by uuid;

CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified()
RETURNS trigger
LANGUAGE plpgsql
AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    -- The creating user / list owner is immutable. This makes idempotent
    -- client upserts safe: a collaborator re-pushing a row cannot steal it.
    NEW.user_id = OLD.user_id;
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

DROP TRIGGER IF EXISTS trg_list_items_stamp ON list_items;
CREATE TRIGGER trg_list_items_stamp
  BEFORE INSERT OR UPDATE ON list_items
  FOR EACH ROW EXECUTE FUNCTION public.clearlist_stamp_modified();

DROP TRIGGER IF EXISTS trg_grocery_lists_stamp ON grocery_lists;
CREATE TRIGGER trg_grocery_lists_stamp
  BEFORE INSERT OR UPDATE ON grocery_lists
  FOR EACH ROW EXECUTE FUNCTION public.clearlist_stamp_modified();


-- ---------------------------------------------------------------------------
-- 3. list_shares — rewritten policies
-- ---------------------------------------------------------------------------

DROP POLICY IF EXISTS "Members can view shares"            ON list_shares;
DROP POLICY IF EXISTS "Users can insert own membership"    ON list_shares;
DROP POLICY IF EXISTS "Owner can update shares"            ON list_shares;
DROP POLICY IF EXISTS "Users can leave or owner can remove" ON list_shares;

-- Members of a list can see who else is on it.
CREATE POLICY "list_shares: member read" ON list_shares
  FOR SELECT
  USING (public.is_list_member(list_id, (SELECT auth.uid())));

-- The ONLY direct insert allowed is the list owner bootstrapping their own
-- 'owner' row. Collaborator rows are created exclusively by accept_invite()
-- (SECURITY DEFINER), closing the self-grant escalation hole.
CREATE POLICY "list_shares: owner bootstrap" ON list_shares
  FOR INSERT
  WITH CHECK (
    user_id = (SELECT auth.uid())
    AND role = 'owner'
    AND public.is_list_owner(list_id, (SELECT auth.uid()))
  );

-- Owner can change member roles.
CREATE POLICY "list_shares: owner update" ON list_shares
  FOR UPDATE
  USING      (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']))
  WITH CHECK (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']));

-- A member can remove themselves (leave); the owner can remove anyone.
CREATE POLICY "list_shares: leave or owner remove" ON list_shares
  FOR DELETE
  USING (
    user_id = (SELECT auth.uid())
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner'])
  );


-- ---------------------------------------------------------------------------
-- 4. share_invites — close the token leak
-- ---------------------------------------------------------------------------

DROP POLICY IF EXISTS "share_invites: read"      ON share_invites;
DROP POLICY IF EXISTS "Owner can create invites" ON share_invites;
DROP POLICY IF EXISTS "Owner can revoke invites" ON share_invites;

CREATE POLICY "share_invites: owner read" ON share_invites
  FOR SELECT
  USING (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']));

CREATE POLICY "share_invites: owner create" ON share_invites
  FOR INSERT
  WITH CHECK (
    invited_by = (SELECT auth.uid())
    AND public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner'])
  );

CREATE POLICY "share_invites: owner revoke" ON share_invites
  FOR DELETE
  USING (public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner']));


-- ---------------------------------------------------------------------------
-- 5. list_items — owner OR member access (drops legacy shared_lists clauses
--    and the "creator keeps rights forever" hole)
-- ---------------------------------------------------------------------------

DROP POLICY IF EXISTS "list_items: read"   ON list_items;
DROP POLICY IF EXISTS "list_items: insert" ON list_items;
DROP POLICY IF EXISTS "list_items: update" ON list_items;
DROP POLICY IF EXISTS "list_items: delete" ON list_items;

CREATE POLICY "list_items: read" ON list_items
  FOR SELECT
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.is_list_member(list_id, (SELECT auth.uid()))
  );

CREATE POLICY "list_items: insert" ON list_items
  FOR INSERT
  WITH CHECK (
    user_id = (SELECT auth.uid())
    AND (
      public.is_list_owner(list_id, (SELECT auth.uid()))
      OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
    )
  );

CREATE POLICY "list_items: update" ON list_items
  FOR UPDATE
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
  )
  WITH CHECK (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
  );

CREATE POLICY "list_items: delete" ON list_items
  FOR DELETE
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.has_list_role(list_id, (SELECT auth.uid()), ARRAY['owner','editor'])
  );


-- ---------------------------------------------------------------------------
-- 6. grocery_lists — member read, editor update
-- ---------------------------------------------------------------------------

DROP POLICY IF EXISTS "grocery_lists: read"         ON grocery_lists;
DROP POLICY IF EXISTS "grocery_lists: owner update" ON grocery_lists;

CREATE POLICY "grocery_lists: read" ON grocery_lists
  FOR SELECT
  USING (
    user_id = (SELECT auth.uid())
    OR public.is_list_member(id, (SELECT auth.uid()))
  );

CREATE POLICY "grocery_lists: update" ON grocery_lists
  FOR UPDATE
  USING (
    user_id = (SELECT auth.uid())
    OR public.has_list_role(id, (SELECT auth.uid()), ARRAY['owner','editor'])
  )
  WITH CHECK (
    user_id = (SELECT auth.uid())
    OR public.has_list_role(id, (SELECT auth.uid()), ARRAY['owner','editor'])
  );
-- (owner insert / owner delete policies from 001/006 are kept as-is)


-- ---------------------------------------------------------------------------
-- 7. list_activity — member-scoped read/insert
-- ---------------------------------------------------------------------------

DROP POLICY IF EXISTS "Members can view activity" ON list_activity;
DROP POLICY IF EXISTS "Members can log activity"  ON list_activity;

CREATE POLICY "list_activity: member read" ON list_activity
  FOR SELECT
  USING (
    public.is_list_owner(list_id, (SELECT auth.uid()))
    OR public.is_list_member(list_id, (SELECT auth.uid()))
  );

CREATE POLICY "list_activity: member insert" ON list_activity
  FOR INSERT
  WITH CHECK (
    user_id = (SELECT auth.uid())
    AND (
      public.is_list_owner(list_id, (SELECT auth.uid()))
      OR public.is_list_member(list_id, (SELECT auth.uid()))
    )
  );


-- ---------------------------------------------------------------------------
-- 8. accept_invite — repaired (profiles.id, idempotent re-join, richer payload)
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION public.accept_invite(p_token text)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_invite       share_invites%ROWTYPE;
  v_list         grocery_lists%ROWTYPE;
  v_display_name text;
  v_existing_role text;
  v_uid          uuid := auth.uid();
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to join a shared list');
  END IF;

  SELECT * INTO v_invite FROM share_invites WHERE token = p_token;
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'Invalid or expired invite');
  END IF;

  SELECT * INTO v_list FROM grocery_lists
   WHERE id = v_invite.list_id AND deleted_at IS NULL;
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  -- Owner tapping their own link → succeed without membership changes.
  IF v_list.user_id = v_uid THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', 'owner',
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id
    );
  END IF;

  -- Already a member (e.g. re-tapping a used link) → idempotent success.
  SELECT role INTO v_existing_role FROM list_shares
   WHERE list_id = v_invite.list_id AND user_id = v_uid;
  IF FOUND THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', v_existing_role,
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id
    );
  END IF;

  -- For a brand-new join the invite must be unused and unexpired.
  IF v_invite.used_by IS NOT NULL OR v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'Invalid or expired invite');
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_display_name
    FROM clearlist_profiles WHERE id = v_uid;

  -- Defensive: make sure the owner has their membership row.
  INSERT INTO list_shares (list_id, user_id, role, display_name)
  SELECT v_list.id, v_list.user_id, 'owner',
         COALESCE((SELECT NULLIF(trim(display_name), '')
                     FROM clearlist_profiles WHERE id = v_list.user_id), 'Owner')
  ON CONFLICT (list_id, user_id) DO NOTHING;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (v_invite.list_id, v_uid, v_invite.role, COALESCE(v_display_name, 'Collaborator'))
  ON CONFLICT (list_id, user_id) DO NOTHING;

  UPDATE share_invites SET used_by = v_uid, used_at = now() WHERE id = v_invite.id;

  INSERT INTO list_activity (list_id, user_id, user_name, action)
  VALUES (v_invite.list_id, v_uid, COALESCE(v_display_name, 'Someone'), 'joined');

  RETURN json_build_object(
    'success', true, 'already_member', false, 'role', v_invite.role,
    'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
    'budget', v_list.budget, 'owner_id', v_list.user_id
  );
END;
$$;


-- ---------------------------------------------------------------------------
-- 9. preview_invite — join-screen metadata (token itself is the secret)
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION public.preview_invite(p_token text)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_invite  share_invites%ROWTYPE;
  v_list    grocery_lists%ROWTYPE;
  v_inviter text;
  v_count   integer;
BEGIN
  SELECT * INTO v_invite FROM share_invites
   WHERE token = p_token AND used_by IS NULL AND expires_at > now();
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'Invalid or expired invite');
  END IF;

  SELECT * INTO v_list FROM grocery_lists
   WHERE id = v_invite.list_id AND deleted_at IS NULL;
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_inviter
    FROM clearlist_profiles WHERE id = v_invite.invited_by;

  SELECT count(*)::integer INTO v_count
    FROM list_items WHERE list_id = v_list.id AND deleted_at IS NULL;

  RETURN json_build_object(
    'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'role', v_invite.role,
    'inviter_name', COALESCE(v_inviter, 'A ClearList user'),
    'item_count', v_count
  );
END;
$$;


-- ---------------------------------------------------------------------------
-- 10. handle_new_user — also capture the sign-up email into the profile
-- ---------------------------------------------------------------------------

CREATE OR REPLACE FUNCTION public.handle_new_user()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
BEGIN
  INSERT INTO clearlist_profiles (id, email)
  VALUES (NEW.id, NEW.email)
  ON CONFLICT (id) DO UPDATE
    SET email = COALESCE(clearlist_profiles.email, EXCLUDED.email);
  RETURN NEW;
END;
$$;


-- ---------------------------------------------------------------------------
-- 11. Realtime publication + replica identity
-- ---------------------------------------------------------------------------
-- DELETE events only carry the full old row with REPLICA IDENTITY FULL;
-- needed on list_shares so a removed member's client can recognise its own
-- revocation. Items use soft deletes (UPDATEs), so default identity is fine.

ALTER TABLE list_shares REPLICA IDENTITY FULL;

DO $$ BEGIN
  ALTER PUBLICATION supabase_realtime ADD TABLE public.list_items;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER PUBLICATION supabase_realtime ADD TABLE public.grocery_lists;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER PUBLICATION supabase_realtime ADD TABLE public.list_activity;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;

DO $$ BEGIN
  ALTER PUBLICATION supabase_realtime ADD TABLE public.list_shares;
EXCEPTION WHEN duplicate_object THEN NULL; END $$;


-- ---------------------------------------------------------------------------
-- 12. Indexes for the hot paths
-- ---------------------------------------------------------------------------

CREATE INDEX IF NOT EXISTS idx_list_shares_user          ON list_shares(user_id);
CREATE INDEX IF NOT EXISTS idx_list_shares_list          ON list_shares(list_id);
CREATE INDEX IF NOT EXISTS idx_share_invites_list        ON share_invites(list_id);
CREATE INDEX IF NOT EXISTS idx_list_activity_list_created ON list_activity(list_id, created_at DESC);
CREATE INDEX IF NOT EXISTS idx_list_items_list_updated   ON list_items(list_id, updated_at);
