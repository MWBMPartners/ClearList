-- SECURITY DEFINER bypasses table RLS: explicitly guard every caller-facing
-- function that mutates account data, and each authenticated membership helper.
-- Definitions below preserve the recovered deployed implementations and grants.
-- Original 19-function inventory:
-- Guarded mutators: accept_invite, share_list, set_display_name.
-- Guarded membership readers: has_list_role, has_shared_write, is_list_member,
-- is_list_owner, is_shared_collaborator. They also reject cross-user probes.
-- Service-only account targets: check_scan_rate_limit, reserve_receipt_scan,
-- plus reserve_receipt_scan_attempt introduced by the quota patch.
-- Intentionally unchanged: preview_invite is an anonymous token capability;
-- handle_new_user is an Auth INSERT trigger, not callable as an RPC.
-- Non-definer triggers: clearlist_stamp_modified, grocery_lists_guard_owner_columns,
-- increment_recipe_import_count, set_updated_at, share_invites_before_write,
-- sync_recipe_save_count; create_updated_at_trigger uses invoker privileges.
-- New lifecycle functions are already service-only or themselves check active
-- account/verified deletion state; they must remain usable during cleanup.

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
  IF NOT public.clearlist_account_active() THEN
    RETURN json_build_object('error', 'Account unavailable');
  END IF;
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

CREATE OR REPLACE FUNCTION "public"."check_scan_rate_limit"("p_user_id" "uuid" DEFAULT NULL::"uuid", "p_device_token" "text" DEFAULT NULL::"text", "p_daily_limit" integer DEFAULT 20) RETURNS boolean
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
    scan_count integer;
    window_start timestamptz := now() - interval '24 hours';
BEGIN
  IF NOT public.clearlist_user_active(p_user_id) THEN
    RETURN false;
  END IF;
    IF p_user_id IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE user_id = p_user_id AND created_at > window_start AND success = true;
    ELSIF p_device_token IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE device_token = p_device_token AND created_at > window_start AND success = true;
    ELSE
        RETURN false;
    END IF;
    RETURN scan_count < p_daily_limit;
END;
$$;

CREATE OR REPLACE FUNCTION "public"."reserve_receipt_scan"("p_user" "uuid", "p_limit" integer) RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_used integer;
  v_id   uuid;
BEGIN
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'used', 0, 'reason', 'account_unavailable');
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));

  SELECT count(*)::integer INTO v_used
  FROM clearlist_api_usage
  WHERE user_id  = p_user
    AND endpoint = 'parse-receipt'
    AND success
    AND called_at >= now() - interval '24 hours';

  IF v_used >= p_limit THEN
    RETURN json_build_object('allowed', false, 'used', v_used);
  END IF;

  INSERT INTO clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_user, 'parse-receipt', true, 'PENDING')
  RETURNING id INTO v_id;

  RETURN json_build_object('allowed', true, 'used', v_used + 1, 'reservation_id', v_id);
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
  -- Same lock key as the old RPC: a rolling deployment cannot race reservations.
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

CREATE OR REPLACE FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND public.clearlist_user_active(p_user)
    AND EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user AND role = ANY (p_roles)
  );
$$;

CREATE OR REPLACE FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND public.clearlist_user_active(p_user)
    AND EXISTS (SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id AND collaborator_id = p_user AND accepted_at IS NOT NULL
      AND role IN ('owner', 'editor'));
$$;

CREATE OR REPLACE FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND public.clearlist_user_active(p_user)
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
    AND public.clearlist_user_active(p_user)
    AND EXISTS (
    SELECT 1 FROM grocery_lists
    WHERE id = p_list_id AND user_id = p_user
  );
$$;

CREATE OR REPLACE FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT (auth.role() = 'service_role' OR p_user = auth.uid())
    AND public.clearlist_user_active(p_user)
    AND EXISTS (SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id AND collaborator_id = p_user AND accepted_at IS NOT NULL);
$$;

