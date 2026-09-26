-- Never treat a tombstone or a conflicting concurrent insert as an unowned
-- list. Insert if absent, then authorize against the actual locked row.
CREATE OR REPLACE FUNCTION public.share_list(p_list_id uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_owner uuid;
  v_deleted_at timestamptz;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to share a list');
  END IF;
  IF p_list_id IS NULL THEN
    RETURN json_build_object('error', 'A list is required');
  END IF;

  INSERT INTO public.grocery_lists (id, user_id, name)
  VALUES (p_list_id, v_uid, 'Shared list')
  ON CONFLICT (id) DO NOTHING;

  SELECT user_id, deleted_at INTO v_owner, v_deleted_at
  FROM public.grocery_lists
  WHERE id = p_list_id
  FOR UPDATE;

  IF NOT FOUND OR v_owner IS DISTINCT FROM v_uid THEN
    RETURN json_build_object('error', 'This list is linked to a different account. Sign in with the account that created it to share it.');
  END IF;
  IF v_deleted_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  INSERT INTO public.list_shares (list_id, user_id, role, display_name)
  VALUES (
    p_list_id, v_uid, 'owner',
    (SELECT NULLIF(trim(display_name), '') FROM public.clearlist_profiles WHERE id = v_uid)
  )
  ON CONFLICT (list_id, user_id) DO UPDATE SET role = 'owner';

  RETURN json_build_object('success', true, 'role', 'owner', 'list_id', p_list_id, 'owner_id', v_uid);
END;
$$;

REVOKE ALL ON FUNCTION public.share_list(uuid) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.share_list(uuid) TO authenticated;
