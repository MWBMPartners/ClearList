-- SECURITY DEFINER bypasses table RLS: explicitly guard every caller-facing
-- function that mutates account data or reads membership for another user.
-- Inventory of the recovered public functions after this patch:
-- Guarded mutators: accept_invite, set_display_name (active account required).
-- Membership readers has_list_role, is_list_member, is_list_owner reject
-- cross-user probes. They deliberately do NOT re-check the account state per
-- row: the restrictive "clearlist: active account" policy on every public
-- table already denies pending/deleted accounts once per statement.
-- Service-only: reserve_receipt_scan_attempt (active account required).
-- preview_invite is an anonymous token capability (hash lookup only);
-- handle_new_user is an Auth INSERT trigger, not callable as an RPC.
-- Dead, dropped instead of patched: check_scan_rate_limit and
-- reserve_receipt_scan (superseded by reserve_receipt_scan_attempt);
-- share_list, has_shared_write and is_shared_collaborator are dropped by the
-- earlier pending patches. Raw invite tokens were nulled by
-- hash_only_invites_and_scan_quota, so the raw `token =` lookup is removed.

CREATE FUNCTION public.clearlist_user_active(p_user uuid)
RETURNS boolean LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT EXISTS (SELECT 1 FROM auth.users WHERE id = p_user)
    AND NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
      WHERE user_id = p_user AND phase = 'apple_revoked');
$$;
REVOKE ALL ON FUNCTION public.clearlist_user_active(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_user_active(uuid) TO service_role;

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

CREATE OR REPLACE FUNCTION "public"."set_display_name"("p_name" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid  uuid := auth.uid();
  v_name text := NULLIF(trim(p_name), '');
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED';
  END IF;
  IF v_name IS NULL OR length(v_name) > 60 THEN
    RAISE EXCEPTION 'INVALID_NAME';
  END IF;

  UPDATE clearlist_profiles SET display_name = v_name WHERE id = v_uid;
  UPDATE list_shares        SET display_name = v_name WHERE user_id = v_uid;
END;
$$;

CREATE OR REPLACE FUNCTION public.reserve_receipt_scan_attempt(p_user uuid, p_limit integer)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER
SET search_path = public, pg_temp
AS $$
DECLARE
  v_used integer;
  v_attempts integer;
  v_id uuid;
BEGIN
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'used', 0, 'reason', 'account_unavailable');
  END IF;
  IF p_user IS NULL OR p_limit IS NULL OR p_limit < 1 OR p_limit > 30 THEN
    RAISE EXCEPTION 'Invalid scan quota parameters' USING ERRCODE = '22023';
  END IF;
  -- Per-user transaction lock: concurrent requests cannot all pass the count.
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE success)::integer, count(*)::integer
  INTO v_used, v_attempts
  FROM public.clearlist_api_usage
  WHERE user_id = p_user AND endpoint = 'parse-receipt'
    AND called_at >= now() - interval '24 hours';

  IF v_used >= p_limit OR v_attempts >= p_limit * 2 THEN
    RETURN json_build_object('allowed', false, 'used', v_used,
      'reason', CASE WHEN v_used >= p_limit THEN 'scans' ELSE 'attempts' END);
  END IF;

  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_user, 'parse-receipt', true, 'PENDING') RETURNING id INTO v_id;
  RETURN json_build_object('allowed', true, 'used', v_used + 1, 'reservation_id', v_id);
END;
$$;

DROP FUNCTION IF EXISTS public.check_scan_rate_limit(uuid, text, integer);
DROP FUNCTION IF EXISTS public.reserve_receipt_scan(uuid, integer);

CREATE OR REPLACE FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user AND role = ANY (p_roles)
  );
$$;

CREATE OR REPLACE FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user
  );
$$;

CREATE OR REPLACE FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND EXISTS (
    SELECT 1 FROM grocery_lists
    WHERE id = p_list_id AND user_id = p_user
  );
$$;
