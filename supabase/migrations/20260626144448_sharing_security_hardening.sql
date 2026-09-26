-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
-- 016 — Sharing security hardening: close two CRITICAL access-control holes
-- (B1 legacy shared_lists self-grant IDOR, B2 share_list cross-account takeover).
-- Full rationale in supabase/migrations/016_sharing_security_hardening.sql.

-- Fix #1 — Owner immutability is unconditional again (removes B2 at the trigger)
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified()
RETURNS trigger
LANGUAGE plpgsql
SET search_path TO 'public', 'pg_temp'
AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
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

-- Fix #2 — share_list() never reclaims (closes B2 at the RPC level)
CREATE OR REPLACE FUNCTION public.share_list(p_list_id uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
  v_uid   uuid := auth.uid();
  v_owner uuid;
  v_found boolean;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to share a list');
  END IF;

  SELECT user_id INTO v_owner
    FROM grocery_lists
   WHERE id = p_list_id AND deleted_at IS NULL;
  v_found := FOUND;

  IF NOT v_found THEN
    INSERT INTO grocery_lists (id, user_id, name)
    VALUES (p_list_id, v_uid, 'Shared list')
    ON CONFLICT (id) DO NOTHING;
    v_owner := v_uid;

  ELSIF v_owner <> v_uid THEN
    RETURN json_build_object(
      'error',
      'This list is linked to a different account. Sign in with the account that created it to share it.'
    );
  END IF;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (
    p_list_id, v_uid, 'owner',
    (SELECT NULLIF(trim(display_name), '') FROM clearlist_profiles WHERE id = v_uid)
  )
  ON CONFLICT (list_id, user_id) DO UPDATE SET role = 'owner';

  RETURN json_build_object(
    'success', true,
    'role', 'owner',
    'list_id', p_list_id,
    'owner_id', v_uid
  );
END;
$$;

REVOKE ALL ON FUNCTION public.share_list(uuid) FROM public, anon;
GRANT EXECUTE ON FUNCTION public.share_list(uuid) TO authenticated;

-- Fix #5 — Preserve existing legitimate legacy collaborators (run BEFORE #3/#4)
INSERT INTO list_shares (list_id, user_id, role)
SELECT DISTINCT gl.id, gl.user_id, 'owner'
FROM shared_lists sl
JOIN grocery_lists gl ON gl.id = sl.list_id AND gl.deleted_at IS NULL
WHERE sl.accepted_at IS NOT NULL AND sl.declined_at IS NULL
  AND (sl.expires_at IS NULL OR sl.expires_at > now())
  AND sl.owner_id = gl.user_id
ON CONFLICT (list_id, user_id) DO NOTHING;

INSERT INTO list_shares (list_id, user_id, role)
SELECT sl.list_id, sl.collaborator_id,
       CASE WHEN sl.role = 'viewer' THEN 'viewer' ELSE 'editor' END
FROM shared_lists sl
JOIN grocery_lists gl ON gl.id = sl.list_id AND gl.deleted_at IS NULL
WHERE sl.accepted_at IS NOT NULL AND sl.declined_at IS NULL
  AND (sl.expires_at IS NULL OR sl.expires_at > now())
  AND sl.owner_id = gl.user_id
  AND sl.collaborator_id <> gl.user_id
ON CONFLICT (list_id, user_id) DO NOTHING;

-- Fix #3 — Strip the legacy shared_lists access path from the real tables (B1)
ALTER POLICY "grocery_lists: read" ON public.grocery_lists
  USING (
    (user_id = (select auth.uid()))
    OR is_list_member(id, (select auth.uid()))
  );

ALTER POLICY "grocery_lists: update" ON public.grocery_lists
  USING (
    (user_id = (select auth.uid()))
    OR has_list_role(id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
  )
  WITH CHECK (
    (user_id = (select auth.uid()))
    OR has_list_role(id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
  );

ALTER POLICY "list_items: read" ON public.list_items
  USING (
    is_list_owner(list_id, (select auth.uid()))
    OR is_list_member(list_id, (select auth.uid()))
  );

ALTER POLICY "list_items: insert" ON public.list_items
  WITH CHECK (
    (user_id = (select auth.uid()))
    AND (
      is_list_owner(list_id, (select auth.uid()))
      OR has_list_role(list_id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
    )
  );

ALTER POLICY "list_items: update" ON public.list_items
  USING (
    is_list_owner(list_id, (select auth.uid()))
    OR has_list_role(list_id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
  )
  WITH CHECK (
    is_list_owner(list_id, (select auth.uid()))
    OR has_list_role(list_id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
  );

ALTER POLICY "list_items: delete" ON public.list_items
  USING (
    is_list_owner(list_id, (select auth.uid()))
    OR has_list_role(list_id, (select auth.uid()), ARRAY['owner'::text, 'editor'::text])
  );

-- Fix #4 — Tighten shared_lists INSERT at the source (defense-in-depth, B3)
ALTER POLICY "shared_lists: insert" ON public.shared_lists
  WITH CHECK (
    ((select auth.uid()) = owner_id)
    AND is_list_owner(list_id, (select auth.uid()))
  );
