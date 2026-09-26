-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
CREATE OR REPLACE FUNCTION public.accept_invite(p_token text)
RETURNS json
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_uid           uuid := auth.uid();
  v_hash          text;
  v_invite        share_invites%ROWTYPE;
  v_list          grocery_lists%ROWTYPE;
  v_display_name  text;
  v_existing_role text;
  v_updated       uuid;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to join a shared list');
  END IF;

  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  v_hash := encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  SELECT * INTO v_invite
  FROM share_invites
  WHERE token_hash = v_hash
  FOR UPDATE;

  IF NOT FOUND THEN
    SELECT * INTO v_invite
    FROM share_invites
    WHERE token = trim(p_token)
    FOR UPDATE;
  END IF;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;

  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;

  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  SELECT * INTO v_list
  FROM grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  IF v_list.user_id = v_uid THEN
    v_existing_role := 'owner';
  ELSE
    SELECT role INTO v_existing_role
    FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
  END IF;

  IF v_existing_role IS NOT NULL THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', v_existing_role,
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id
    );
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_display_name
  FROM clearlist_profiles WHERE id = v_uid;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  SELECT v_list.id, v_list.user_id, 'owner',
         COALESCE((SELECT NULLIF(trim(display_name), '')
                     FROM clearlist_profiles WHERE id = v_list.user_id), 'Owner')
  ON CONFLICT (list_id, user_id) DO NOTHING;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (v_invite.list_id, v_uid, v_invite.role, COALESCE(v_display_name, 'Collaborator'))
  ON CONFLICT (list_id, user_id) DO NOTHING;

  UPDATE share_invites
  SET use_count = use_count + 1,
      used_by = CASE WHEN use_count + 1 >= max_uses THEN v_uid ELSE used_by END,
      used_at = CASE WHEN use_count + 1 >= max_uses THEN now() ELSE used_at END
  WHERE id = v_invite.id
    AND use_count < max_uses
    AND revoked_at IS NULL
    AND expires_at > now()
  RETURNING id INTO v_updated;

  IF v_updated IS NULL THEN
    DELETE FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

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

CREATE OR REPLACE FUNCTION public.preview_invite(p_token text)
RETURNS json
LANGUAGE plpgsql
STABLE
SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_hash    text;
  v_invite  share_invites%ROWTYPE;
  v_list    grocery_lists%ROWTYPE;
  v_inviter text;
  v_count   integer;
BEGIN
  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  v_hash := encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  SELECT * INTO v_invite FROM share_invites WHERE token_hash = v_hash;
  IF NOT FOUND THEN
    SELECT * INTO v_invite FROM share_invites WHERE token = trim(p_token);
  END IF;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;
  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;
  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;
  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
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

