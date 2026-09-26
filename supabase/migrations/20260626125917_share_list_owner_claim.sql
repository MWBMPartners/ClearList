-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
-- 015 — Share This List: owner-claim RPC + guarded owner-transfer trigger
-- See supabase/migrations/015_share_list_owner_claim.sql for full rationale.

-- 1. Guarded owner-immutability in the shared stamp trigger
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified()
RETURNS trigger
LANGUAGE plpgsql
SET search_path TO 'public', 'pg_temp'
AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    -- Owner is immutable for ordinary writes; transfer allowed ONLY inside a
    -- transaction that opted in via set_config('app.allow_owner_transfer','on',true).
    IF coalesce(current_setting('app.allow_owner_transfer', true), '') <> 'on' THEN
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

-- 2. share_list — owner-claim RPC
CREATE OR REPLACE FUNCTION public.share_list(p_list_id uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
  v_uid      uuid := auth.uid();
  v_owner    uuid;
  v_found    boolean;
  v_others   integer;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to share a list');
  END IF;

  SELECT user_id INTO v_owner
    FROM grocery_lists
   WHERE id = p_list_id AND deleted_at IS NULL;
  v_found := FOUND;

  IF NOT v_found THEN
    PERFORM set_config('app.allow_owner_transfer', 'on', true);
    INSERT INTO grocery_lists (id, user_id, name)
    VALUES (p_list_id, v_uid, 'Shared list')
    ON CONFLICT (id) DO NOTHING;
    v_owner := v_uid;

  ELSIF v_owner <> v_uid THEN
    SELECT count(*) INTO v_others
      FROM list_shares
     WHERE list_id = p_list_id AND user_id <> v_uid;

    IF v_others > 0 THEN
      RETURN json_build_object(
        'error',
        'This list is owned by another account. Ask them to share it with you.'
      );
    END IF;

    PERFORM set_config('app.allow_owner_transfer', 'on', true);
    UPDATE grocery_lists SET user_id = v_uid WHERE id = p_list_id;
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

-- 3. Grants — authenticated only
REVOKE ALL ON FUNCTION public.share_list(uuid) FROM public, anon;
GRANT EXECUTE ON FUNCTION public.share_list(uuid) TO authenticated;

-- 4. Safety net for ON CONFLICT (list_id, user_id) — no-op on prod (index exists)
DO $$
BEGIN
  IF NOT EXISTS (
    SELECT 1
    FROM pg_index ix
    JOIN pg_class i ON i.oid = ix.indexrelid
    JOIN pg_attribute a ON a.attrelid = ix.indrelid AND a.attnum = ANY (ix.indkey)
    WHERE ix.indrelid = 'public.list_shares'::regclass
      AND ix.indisunique
      AND a.attname IN ('list_id', 'user_id')
    GROUP BY ix.indexrelid, ix.indkey
    HAVING array_length(ix.indkey, 1) = 2
       AND count(*) = 2
  ) THEN
    CREATE UNIQUE INDEX list_shares_list_user_uniq
      ON public.list_shares (list_id, user_id);
  END IF;
END $$;
