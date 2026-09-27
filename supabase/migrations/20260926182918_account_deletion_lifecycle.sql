-- Verified against the live FK/storage catalog on 2026-09-26. This adds new
-- lifecycle infrastructure; it does not reconstruct missing historical DDL.
CREATE TABLE public.clearlist_account_deletions (
  request_hash text PRIMARY KEY CHECK (request_hash ~ '^[0-9a-f]{64}$'),
  user_id uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  phase text NOT NULL CHECK (phase IN ('apple_revoked', 'complete')),
  created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX clearlist_account_deletions_user ON public.clearlist_account_deletions(user_id);
ALTER TABLE public.clearlist_account_deletions ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.clearlist_account_deletions FROM PUBLIC, anon, authenticated;
GRANT SELECT, INSERT, UPDATE, DELETE ON public.clearlist_account_deletions TO service_role;
CREATE POLICY "deletion lifecycle: service only" ON public.clearlist_account_deletions
  FOR ALL TO service_role USING (true) WITH CHECK (true);

-- Keep nonidentifying completion receipts so a lost response can be retried
-- after an arbitrarily long offline period. A completed row has no user UUID;
-- its hash only acknowledges the original request and cannot delete an account.
CREATE FUNCTION public.clearlist_find_deletion_request(p_hash text)
RETURNS TABLE(user_id uuid, phase text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT d.user_id, d.phase FROM public.clearlist_account_deletions d
  WHERE d.request_hash = p_hash;
$$;
REVOKE ALL ON FUNCTION public.clearlist_find_deletion_request(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_find_deletion_request(text) TO service_role;

CREATE FUNCTION public.clearlist_account_active()
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER
SET search_path = ''
AS $$
  SELECT EXISTS (SELECT 1 FROM auth.users WHERE id = (SELECT auth.uid()))
    AND NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
      WHERE user_id = (SELECT auth.uid()) AND phase = 'apple_revoked');
$$;
REVOKE ALL ON FUNCTION public.clearlist_account_active() FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.clearlist_account_active() TO authenticated, service_role;

-- A deleted user's old JWT must not retain broad profile/community access.
-- A restrictive policy intersects every existing permissive access policy.
DO $$ DECLARE tab record; BEGIN
  FOR tab IN SELECT schemaname, tablename FROM pg_tables
    WHERE (schemaname = 'public' AND tablename <> 'clearlist_account_deletions')
       OR (schemaname = 'storage' AND tablename = 'objects')
  LOOP
    EXECUTE format('CREATE POLICY "clearlist: active account" ON %I.%I AS RESTRICTIVE FOR ALL TO authenticated USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab.schemaname, tab.tablename);
  END LOOP;
END $$;

-- Collaborator display names come from list_shares. Profiles also contain
-- email, preferences and subscription fields, and are private to their owner.
DROP POLICY IF EXISTS "profiles: read" ON public.clearlist_profiles;
CREATE POLICY "profiles: owner read" ON public.clearlist_profiles
  FOR SELECT TO authenticated USING (id = (SELECT auth.uid()));

-- Preserve actual constraint names where possible, replacing only these
-- catalog-confirmed user references with deletion-safe semantics.
DO $$ DECLARE spec record; fk record; BEGIN
  FOR spec IN SELECT * FROM (VALUES
    ('list_activity', 'user_id', 'CASCADE'),
    ('share_invites', 'invited_by', 'CASCADE'),
    ('share_invites', 'used_by', 'SET NULL'),
    ('receipt_scan_log', 'user_id', 'CASCADE')
  ) AS refs(tab, col, action)
  LOOP
    FOR fk IN SELECT c.conname FROM pg_constraint c
      JOIN pg_attribute a ON a.attrelid = c.conrelid AND a.attnum = ANY(c.conkey)
      WHERE c.contype = 'f' AND c.conrelid = format('public.%I', spec.tab)::regclass
        AND c.confrelid = 'auth.users'::regclass AND a.attname = spec.col
    LOOP
      EXECUTE format('ALTER TABLE public.%I DROP CONSTRAINT %I', spec.tab, fk.conname);
      EXECUTE format('ALTER TABLE public.%I ADD CONSTRAINT %I FOREIGN KEY (%I) REFERENCES auth.users(id) ON DELETE %s', spec.tab, fk.conname, spec.col, spec.action);
    END LOOP;
  END LOOP;
END $$;

CREATE FUNCTION public.clearlist_deletion_storage(p_user uuid)
RETURNS TABLE(bucket_id text, name text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
  SELECT o.bucket_id, o.name FROM storage.objects o
  WHERE (o.owner_id = p_user::text OR o.owner = p_user)
    AND EXISTS (SELECT 1 FROM public.clearlist_account_deletions d
      WHERE d.user_id = p_user AND d.phase = 'apple_revoked')
  ORDER BY o.bucket_id, o.name LIMIT 500;
$$;
REVOKE ALL ON FUNCTION public.clearlist_deletion_storage(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_deletion_storage(uuid) TO service_role;

-- Legacy shared_lists membership helpers: no policy, view or client uses them
-- (sharing_security_hardening removed their last policy references). No
-- CASCADE, so an unexpected live dependency stops the migration.
DROP FUNCTION IF EXISTS public.has_shared_write(uuid, uuid);
DROP FUNCTION IF EXISTS public.is_shared_collaborator(uuid, uuid);

-- list_items.user_id cascades from auth.users, so deleting a collaborator
-- would hard-delete items they added to other owners' shared lists. Those
-- lists belong to their owners: hand the items to the list owner first. The
-- UPDATE bumps updated_at/version, so delta pulls and realtime see the row.
-- Pin user_id only for end-user writes; service-role maintenance (no JWT
-- subject, as in grocery_lists_guard_owner_columns) may reassign it.
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified() RETURNS trigger
LANGUAGE plpgsql SET search_path = public, pg_temp AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL THEN
      NEW.user_id = OLD.user_id;
    END IF;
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

CREATE FUNCTION public.clearlist_handover_shared_items(p_user uuid)
RETURNS integer LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE v_count integer;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  UPDATE public.list_items li SET user_id = gl.user_id
  FROM public.grocery_lists gl
  WHERE li.list_id = gl.id AND li.user_id = p_user AND gl.user_id <> p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_handover_shared_items(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_handover_shared_items(uuid) TO service_role;

-- Live catalog verified: refresh_tokens.session_id and mfa_amr_claims.session_id
-- reference auth.sessions(id) ON DELETE CASCADE. This fallback handles exact
-- authorized retries whose original bearer can no longer call Auth sign-out.
CREATE FUNCTION public.clearlist_revoke_deletion_sessions(p_user uuid)
RETURNS void LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  DELETE FROM auth.sessions WHERE user_id = p_user;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_revoke_deletion_sessions(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_revoke_deletion_sessions(uuid) TO service_role;
