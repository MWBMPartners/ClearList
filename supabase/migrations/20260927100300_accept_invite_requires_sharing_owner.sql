-- An invite is the list owner's delegation, valid only while that owner still
-- owns the list AND the list is still shared (the owner's own list_shares row
-- exists). Stop Sharing deletes every membership, the owner's included.
--
-- Before this patch an unused link that outlived Stop Sharing (its DELETE lost
-- to the network while the membership DELETE succeeded) let anyone holding it
-- join: accept_invite re-created the owner's membership row itself, so the
-- stranger could read and edit the owner's items and the owner's device
-- re-imported the list as shared (R2-J3-04; harness in full-schema.test.mjs).
--
-- has_list_role() cannot be used here: it refuses cross-user probes
-- (p_user must be auth.uid()), and the caller is the invitee, not the owner.
-- The check is inlined; this SECURITY DEFINER function reads list_shares
-- without RLS. The rest of the body is unchanged from
-- 20260926190855_guard_deleting_account_rpc_access.

CREATE OR REPLACE FUNCTION "public"."accept_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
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
  IF NOT public.clearlist_account_active() THEN
    RETURN json_build_object('error', 'Account unavailable');
  END IF;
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

  -- Checked before the already-member shortcut, so after Stop Sharing even
  -- the owner's own leftover link cannot mark the list shared again.
  IF v_list.user_id IS DISTINCT FROM v_invite.invited_by
     OR NOT EXISTS (
       SELECT 1 FROM list_shares
       WHERE list_id = v_list.id AND user_id = v_invite.invited_by AND role = 'owner'
     ) THEN
    RETURN json_build_object('error', 'This list is no longer shared');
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

  -- The owner row exists (checked above); kept as a no-op for symmetry.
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

-- CREATE OR REPLACE keeps the existing grants; restate them so the result
-- does not depend on what an earlier patch left behind.
REVOKE ALL ON FUNCTION public.accept_invite(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_invite(text) TO authenticated, service_role;

-- The anonymous join page previews a token's list (name, emoji, inviter, item
-- count). A link that outlived Stop Sharing must not keep describing it.
CREATE OR REPLACE FUNCTION "public"."preview_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_invite  share_invites%ROWTYPE;
  v_list    grocery_lists%ROWTYPE;
  v_inviter text;
  v_count   integer;
BEGIN
  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  SELECT * INTO v_invite FROM share_invites
  WHERE token_hash = encode(extensions.digest(trim(p_token), 'sha256'), 'hex');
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
  IF v_list.user_id IS DISTINCT FROM v_invite.invited_by
     OR NOT EXISTS (
       SELECT 1 FROM list_shares
       WHERE list_id = v_list.id AND user_id = v_invite.invited_by AND role = 'owner'
     ) THEN
    RETURN json_build_object('error', 'This list is no longer shared');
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
