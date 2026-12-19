-- Join codes for standalone watches (docs/widgets/DESIGN.md §7.6, P3-S3, W37; contract android/docs/API_CONTRACT.md
-- §2.9, §3.43, §3.44).
--
-- NOT APPLIED to any database. The owner applies it (supabase/ROLLOUT.md, "Live Activities and join codes"), after
-- 20261220100000.
--
-- A watch signed in on its own (Family Setup, or a standalone Wear watch) has no share sheet and can't open an invite
-- link. The phone's "Code for a Watch" turns one of the list's invites into a short code (ABCDE-FGHJK, 15 minutes,
-- single use) that the watch types in; redeeming it joins exactly as accept_invite does.
--
-- THE SWITCH IS OFF. Standalone watch accounts may belong to children, and an under-13 account holder needs a lawful
-- basis and possibly parental consent (UK GDPR Article 8, the Age Appropriate Design Code) that the privacy text doesn't
-- cover yet (DESIGN §13 question 1, an owner decision). Until the owner switches clearlist_watch_settings.standalone on,
-- both RPCs refuse with 0A000 'join_codes_off' and nothing is stored. The apps' own compile-time switches
-- (CLEARLIST_WATCH_STANDALONE, BuildConfig.WATCH_STANDALONE) are off too, so no released app calls them.
--
-- Codes are short-lived (at most 15 minutes, never past the invite's expiry), single use (redeeming deletes the row),
-- rate-limited (10 redemptions an hour per account) and hashed at rest (SHA-256 of the normalised code; the code itself
-- is returned once, to its creator, and never stored or logged). They go with their invite, their creator's account and
-- once expired (swept by every create and redeem); the attempts go after an hour and with the account.
--
-- accept_invite's body moves, unchanged, into clearlist_accept_invite_row(p_invite, p_user), which no role may call;
-- accept_invite keeps its signature, security, search_path, grants and every reply.
--
-- Step A. Non-destructive and re-runnable: three new server-only tables (one of them a one-row switch, off), four new
-- functions, and accept_invite replaced in place. Today's apps never use join codes, and no existing row changes.

-- ── The switch (off) ────────────────────────────────────────────────────────

-- One row (id is always true). The owner changes it with SQL, through the service role; nothing in the apps writes it.
CREATE TABLE IF NOT EXISTS public.clearlist_watch_settings (
  id boolean PRIMARY KEY DEFAULT true CONSTRAINT clearlist_watch_settings_one_row CHECK (id),
  -- Standalone watch accounts may join lists with a code. OFF until the owner decides (DESIGN §13 question 1).
  standalone boolean NOT NULL DEFAULT false,
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.clearlist_watch_settings (id) VALUES (true) ON CONFLICT (id) DO NOTHING;

-- ── The codes and the attempts ──────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS public.clearlist_join_codes (
  code_hash bytea PRIMARY KEY CONSTRAINT clearlist_join_codes_hash_length CHECK (octet_length(code_hash) = 32), -- sha256 of the normalised code
  invite_id uuid NOT NULL REFERENCES public.share_invites(id) ON DELETE CASCADE,
  created_by uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL CONSTRAINT clearlist_join_codes_expiry_check CHECK (expires_at <= created_at + interval '15 minutes')
);
-- A creator's codes of one invite (replaced at each create), the cascades, and the sweep.
CREATE INDEX IF NOT EXISTS clearlist_join_codes_invite ON public.clearlist_join_codes (invite_id, created_by);
CREATE INDEX IF NOT EXISTS clearlist_join_codes_creator ON public.clearlist_join_codes (created_by);
CREATE INDEX IF NOT EXISTS clearlist_join_codes_expiry ON public.clearlist_join_codes (expires_at);

-- One row per redemption attempt (well-formed codes only), kept an hour: the rate limit.
CREATE TABLE IF NOT EXISTS public.clearlist_join_code_attempts (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX IF NOT EXISTS clearlist_join_code_attempts_user ON public.clearlist_join_code_attempts (user_id, at);
CREATE INDEX IF NOT EXISTS clearlist_join_code_attempts_at ON public.clearlist_join_code_attempts (at);

-- As clearlist_push_devices (20261018120000): RLS on, no client privilege, plain DML for the service role (the owner's
-- switch goes through it), and the restrictive active-account policy. In no realtime publication.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_watch_settings', 'clearlist_join_codes', 'clearlist_join_code_attempts'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('DROP POLICY IF EXISTS "clearlist: active account" ON public.%I', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- Expired codes and attempts older than an hour go. It never waits: rows another transaction holds are left for the
-- next sweep. Internal (the two RPCs call it last, after every lock they take, so it can't close a lock cycle).
CREATE OR REPLACE FUNCTION public.clearlist_sweep_join_codes()
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_join_codes c WHERE c.code_hash IN (
    SELECT x.code_hash FROM public.clearlist_join_codes x WHERE x.expires_at <= now() LIMIT 1000 FOR UPDATE SKIP LOCKED);
  DELETE FROM public.clearlist_join_code_attempts a WHERE a.id IN (
    SELECT x.id FROM public.clearlist_join_code_attempts x WHERE x.at <= now() - interval '1 hour' LIMIT 1000 FOR UPDATE SKIP LOCKED);
$$;
REVOKE ALL ON FUNCTION public.clearlist_sweep_join_codes() FROM PUBLIC, anon, authenticated, service_role;

-- Whether standalone watches may use join codes: the switch, false when its row is missing. Internal.
CREATE OR REPLACE FUNCTION public.clearlist_watch_standalone()
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE((SELECT s.standalone FROM public.clearlist_watch_settings s WHERE s.id), false);
$$;
REVOKE ALL ON FUNCTION public.clearlist_watch_standalone() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_watch_standalone() TO service_role;

-- ── accept_invite, split ────────────────────────────────────────────────────

-- accept_invite's body as of 20261219100000, from the invite's row on, for any invite and user: every check, the
-- 50-membership cap, the membership, the use count and the feed row, with the same replies. Callable by no role: only
-- accept_invite and clearlist_redeem_join_code (definer code, as its owner) run it, with p_user = auth.uid().
CREATE OR REPLACE FUNCTION public.clearlist_accept_invite_row(p_invite uuid, p_user uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid           uuid := p_user;
  v_invite        public.share_invites%ROWTYPE;
  v_list          public.grocery_lists%ROWTYPE;
  v_display_name  text;
  v_existing_role text;
  v_updated       uuid;
BEGIN
  IF NOT public.clearlist_user_active(v_uid) THEN
    RETURN json_build_object('error', 'Account unavailable');
  END IF;
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to join a shared list');
  END IF;

  SELECT * INTO v_invite
  FROM public.share_invites
  WHERE id = p_invite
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
  FROM public.grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  IF v_list.user_id IS DISTINCT FROM v_invite.invited_by
     OR NOT EXISTS (
       SELECT 1 FROM public.list_shares
       WHERE list_id = v_list.id AND user_id = v_invite.invited_by AND role = 'owner'
     ) THEN
    RETURN json_build_object('error', 'This list is no longer shared');
  END IF;

  IF v_list.user_id = v_uid THEN
    v_existing_role := 'owner';
  ELSE
    SELECT role INTO v_existing_role
    FROM public.list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
  END IF;

  IF v_existing_role IS NOT NULL THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', v_existing_role,
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id, 'layout', v_list.layout
    );
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('members-cap:' || v_list.id::text, 0));
  IF (SELECT count(*) FROM public.list_shares WHERE list_id = v_list.id) >= 50 THEN
    RETURN json_build_object('error', CASE WHEN v_list.layout = 'group' THEN 'This group already has 50 members'
                                           ELSE 'This list already has 50 members' END);
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_display_name
  FROM public.clearlist_profiles WHERE id = v_uid;

  -- The owner row exists (checked above); kept as a no-op for symmetry.
  INSERT INTO public.list_shares (list_id, user_id, role, display_name)
  SELECT v_list.id, v_list.user_id, 'owner',
         COALESCE((SELECT NULLIF(trim(display_name), '')
                     FROM public.clearlist_profiles WHERE id = v_list.user_id), 'Owner')
  ON CONFLICT (list_id, user_id) DO NOTHING;

  INSERT INTO public.list_shares (list_id, user_id, role, display_name)
  VALUES (v_invite.list_id, v_uid, v_invite.role, COALESCE(v_display_name, 'Collaborator'))
  ON CONFLICT (list_id, user_id) DO NOTHING;

  UPDATE public.share_invites
  SET use_count = use_count + 1,
      used_by = CASE WHEN use_count + 1 >= max_uses THEN v_uid ELSE used_by END,
      used_at = CASE WHEN use_count + 1 >= max_uses THEN now() ELSE used_at END
  WHERE id = v_invite.id
    AND use_count < max_uses
    AND revoked_at IS NULL
    AND expires_at > now()
  RETURNING id INTO v_updated;

  IF v_updated IS NULL THEN
    DELETE FROM public.list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  INSERT INTO public.list_activity (list_id, user_id, user_name, action)
  VALUES (v_invite.list_id, v_uid, COALESCE(v_display_name, 'Someone'), 'joined');

  RETURN json_build_object(
    'success', true, 'already_member', false, 'role', v_invite.role,
    'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
    'budget', v_list.budget, 'owner_id', v_list.user_id, 'layout', v_list.layout
  );
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_accept_invite_row(uuid, uuid) FROM PUBLIC, anon, authenticated, service_role;

-- As in 20261219100000 (same signature, security, search_path, grants and replies): the caller's checks and the token's
-- lookup, then the row helper above.
CREATE OR REPLACE FUNCTION "public"."accept_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid    uuid := auth.uid();
  v_invite uuid;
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

  SELECT i.id INTO v_invite
  FROM public.share_invites i
  WHERE i.token_hash = encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  RETURN public.clearlist_accept_invite_row(v_invite, v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.accept_invite(text) FROM PUBLIC, anon;
GRANT EXECUTE ON FUNCTION public.accept_invite(text) TO authenticated, service_role;

-- ── Join codes (authenticated) ──────────────────────────────────────────────

-- The caller's code for p_invite: ten symbols of Crockford's alphabet, shown as ABCDE-FGHJK, for at most 15 minutes and
-- never past the invite's expiry. The caller must be the invite's creator, or an admin of its list's root (the owner,
-- or a delegated admin of the root or of its group: clearlist_member_admin, D9). Only the code's SHA-256 is stored; the
-- caller's other codes for this invite go, and so does every expired code.
-- Errors: 42501 NOT_AUTHENTICATED; 0A000 join_codes_off (the switch, off by default); 42501 forbidden (not theirs, or no
-- such invite); 23514 invite_unusable (revoked, expired, used up, or its list deleted).
CREATE OR REPLACE FUNCTION public.clearlist_create_join_code(p_invite uuid)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_alphabet constant text := '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
  v_invite record;
  v_bytes bytea;
  v_code text;
  v_expires timestamptz;
  v_stored boolean := false;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_watch_standalone() THEN
    RAISE EXCEPTION 'join_codes_off' USING ERRCODE = '0A000', HINT = 'join_codes_off';
  END IF;

  SELECT i.id, i.invited_by, i.expires_at, i.revoked_at, i.use_count, i.max_uses, l.deleted_at AS list_deleted,
         COALESCE(l.root_list_id, l.id) AS root
  INTO v_invite
  FROM public.share_invites i JOIN public.grocery_lists l ON l.id = i.list_id
  WHERE i.id = p_invite
  FOR UPDATE OF i;
  IF NOT FOUND OR NOT (v_invite.invited_by = v_uid OR public.clearlist_member_admin(v_invite.root, v_uid)) THEN
    RAISE EXCEPTION 'forbidden' USING ERRCODE = '42501';
  END IF;
  IF v_invite.revoked_at IS NOT NULL OR v_invite.expires_at <= now() OR v_invite.use_count >= v_invite.max_uses
     OR v_invite.list_deleted IS NOT NULL THEN
    RAISE EXCEPTION 'invite_unusable' USING ERRCODE = '23514';
  END IF;

  -- Under the invite's lock (a redemption takes it before it touches a code of this invite).
  DELETE FROM public.clearlist_join_codes c WHERE c.invite_id = p_invite AND c.created_by = v_uid;

  v_expires := least(now() + interval '15 minutes', v_invite.expires_at);
  -- 50 random bits: a clash with a live code is all but impossible; a fresh draw covers it.
  FOR attempt IN 1 .. 5 LOOP
    v_bytes := extensions.gen_random_bytes(10);
    v_code := '';
    FOR i IN 0 .. 9 LOOP
      v_code := v_code || substr(v_alphabet, (get_byte(v_bytes, i) & 31) + 1, 1);
    END LOOP;
    INSERT INTO public.clearlist_join_codes (code_hash, invite_id, created_by, expires_at)
    VALUES (extensions.digest(v_code, 'sha256'), p_invite, v_uid, v_expires)
    ON CONFLICT (code_hash) DO NOTHING
    RETURNING true INTO v_stored;
    EXIT WHEN v_stored;
  END LOOP;
  IF NOT COALESCE(v_stored, false) THEN
    RAISE EXCEPTION 'Could not create a join code' USING ERRCODE = '55000';
  END IF;
  PERFORM public.clearlist_sweep_join_codes();

  RETURN json_build_object('code', substr(v_code, 1, 5) || '-' || substr(v_code, 6, 5),
    'expiresAt', to_char(v_expires AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"'));
END;
$$;

-- Joins the caller with a code, exactly as accept_invite would with the invite's link: the same success reply
-- (already_member included) and the same error replies ({"error": …}, not exceptions).
-- 1. Normalise: upper-case, drop whitespace and dashes, O becomes 0, I and L become 1. Anything but 10 symbols of the
--    alphabet is 22023 invalid_code (not counted as an attempt).
-- 2. Count the attempt: 10 a rolling hour per account; the 11th is 42501 rate_limited (hint rate_limited).
-- 3. A code that is unknown, expired or already used answers {"error":"This code is not valid","code":"invalid_code"}:
--    a reply, not an exception, so that the attempt above is kept (an exception would roll it back and the rate limit
--    would never count a wrong guess).
-- 4. Otherwise the code is deleted (single use, whatever the join's outcome) and the invite accepted for the caller.
-- Errors: 42501 NOT_AUTHENTICATED; 0A000 join_codes_off (the switch, off by default); 22023 invalid_code; 42501
-- rate_limited.
CREATE OR REPLACE FUNCTION public.clearlist_redeem_join_code(p_code text)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_code text;
  v_hash bytea;
  v_invite uuid;
  v_spent uuid;
  v_reply json;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_watch_standalone() THEN
    RAISE EXCEPTION 'join_codes_off' USING ERRCODE = '0A000', HINT = 'join_codes_off';
  END IF;
  IF p_code IS NULL OR char_length(p_code) > 40 THEN
    RAISE EXCEPTION 'invalid_code' USING ERRCODE = '22023', HINT = 'invalid_code';
  END IF;
  v_code := translate(regexp_replace(upper(p_code), '[[:space:]-]', '', 'g'), 'OIL', '011');
  IF v_code !~ '^[0-9ABCDEFGHJKMNPQRSTVWXYZ]{10}$' THEN
    RAISE EXCEPTION 'invalid_code' USING ERRCODE = '22023', HINT = 'invalid_code';
  END IF;

  -- One account's attempts queue here, so ten can't race past the count.
  PERFORM pg_advisory_xact_lock(hashtextextended('join-code:' || v_uid::text, 0));
  IF (SELECT count(*) FROM public.clearlist_join_code_attempts a WHERE a.user_id = v_uid AND a.at > now() - interval '1 hour') >= 10 THEN
    RAISE EXCEPTION 'rate_limited' USING ERRCODE = '42501', HINT = 'rate_limited';
  END IF;
  INSERT INTO public.clearlist_join_code_attempts (user_id) VALUES (v_uid);

  v_hash := extensions.digest(v_code, 'sha256');
  SELECT c.invite_id INTO v_invite FROM public.clearlist_join_codes c WHERE c.code_hash = v_hash AND c.expires_at > now();
  IF v_invite IS NOT NULL THEN
    -- The invite's lock first, as clearlist_create_join_code takes it, then the code (one of two at once wins it).
    PERFORM 1 FROM public.share_invites i WHERE i.id = v_invite FOR UPDATE;
    DELETE FROM public.clearlist_join_codes c WHERE c.code_hash = v_hash AND c.expires_at > now() RETURNING c.invite_id INTO v_spent;
  END IF;
  IF v_spent IS NULL THEN
    v_reply := json_build_object('error', 'This code is not valid', 'code', 'invalid_code');
  ELSE
    v_reply := public.clearlist_accept_invite_row(v_spent, v_uid);
  END IF;
  PERFORM public.clearlist_sweep_join_codes();
  RETURN v_reply;
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_create_join_code(uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_redeem_join_code(text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_create_join_code(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_redeem_join_code(text) TO authenticated;
