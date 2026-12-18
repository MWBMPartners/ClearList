-- End-to-end encrypted push alert text (GDPR sweep P-01, 18 December 2026; docs/gdpr/PUSH_E2E.md; findings 3P-04 to
-- 3P-07). Each device sends a random 256-bit key with its push token. list-notify and the Smart Inbox notifier seal the
-- alert's title, body and routing ids with it (AES-256-GCM), so Apple (APNs) and Google (FCM) carry only ciphertext
-- and a generic "ClearList" / "New activity", while the device shows the same alert as before.
--
-- A device that sends no key (an older app) keeps today's plaintext alert until the owner sets PUSH_LEGACY_PLAINTEXT=off
-- on the functions (the transition; see PUSH_E2E.md section 8).
--
-- The keys live in their own table that nobody but its owner can touch: no client privilege and no service-role
-- privilege. Only two SECURITY DEFINER functions reach it: the register call writes it, and the notifiers'
-- service-role lookup reads it. No other function, view, export or log reads it. A key goes with its device row:
-- unregister (sign-out), a dead token forgotten, the 20-device cap and account deletion (auth.users cascades to the
-- device, the device to its key). A registration without a key removes the stored one.
--
-- Needs 20261027120000_android_push_devices. Non-destructive: one new table and one new service-role function.
-- The register function gains a fourth argument with a default, so the iPhone app's two-argument call and the
-- Android app's three-argument call resolve to it unchanged, as 20261027120000 did for the third.

CREATE TABLE public.clearlist_push_device_keys (
  token text PRIMARY KEY REFERENCES public.clearlist_push_devices(token) ON DELETE CASCADE ON UPDATE CASCADE,
  key bytea NOT NULL CHECK (octet_length(key) = 32),
  created_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.clearlist_push_device_keys ENABLE ROW LEVEL SECURITY;
-- No policy and no grant: nobody but the owner, the definer functions below and the foreign key's cascade reaches a row.
REVOKE ALL ON TABLE public.clearlist_push_device_keys FROM PUBLIC, anon, authenticated, service_role;

-- As in 20261027120000, plus p_key: the device's key, standard base64 (RFC 4648 section 4) of 32 random bytes, so 44
-- characters ending in one "=". A malformed key refuses the whole call ('Invalid push key', never echoing it). A call
-- with no key (an older app) removes any key stored for the token, so its alerts are never sealed to a key it lacks.
DROP FUNCTION public.clearlist_register_push_device(text, text, text);
CREATE FUNCTION public.clearlist_register_push_device(p_token text, p_environment text, p_platform text DEFAULT 'apns',
  p_key text DEFAULT NULL)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_token text := CASE WHEN p_platform = 'apns' THEN lower(p_token) ELSE p_token END;
  v_key bytea;
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF v_token IS NULL OR p_environment IS NULL OR p_environment NOT IN ('production', 'sandbox')
     OR p_platform IS NULL OR NOT (
       (p_platform = 'apns' AND v_token ~ '^[0-9a-f]{64,200}$')
       OR (p_platform = 'fcm' AND v_token ~ '^[A-Za-z0-9_:-]{32,}$' AND length(v_token) <= 1024)) THEN
    RAISE EXCEPTION 'Invalid push device' USING ERRCODE = '22023';
  END IF;
  IF p_key IS NOT NULL THEN
    -- Canonical base64 of exactly 32 bytes: the 43rd character carries no stray bits. All zeros is a client bug.
    IF p_key !~ '^[A-Za-z0-9+/]{42}[AEIMQUYcgkosw048]=$' THEN
      RAISE EXCEPTION 'Invalid push key' USING ERRCODE = '22023';
    END IF;
    v_key := decode(p_key, 'base64');
    IF octet_length(v_key) <> 32 OR v_key = decode(repeat('00', 32), 'hex') THEN
      RAISE EXCEPTION 'Invalid push key' USING ERRCODE = '22023';
    END IF;
  END IF;

  INSERT INTO public.clearlist_push_devices (token, user_id, environment, platform)
  VALUES (v_token, auth.uid(), p_environment, p_platform)
  ON CONFLICT (token) DO UPDATE
    SET user_id = EXCLUDED.user_id, environment = EXCLUDED.environment, platform = EXCLUDED.platform, updated_at = now();
  -- The key the device sent last is the one alerts are sealed with (rotation is the device's: PUSH_E2E.md section 4).
  -- Sending the same key again keeps its created_at.
  IF v_key IS NULL THEN
    DELETE FROM public.clearlist_push_device_keys WHERE token = v_token;
  ELSE
    INSERT INTO public.clearlist_push_device_keys AS k (token, key) VALUES (v_token, v_key)
    ON CONFLICT (token) DO UPDATE SET key = EXCLUDED.key, created_at = now() WHERE k.key IS DISTINCT FROM EXCLUDED.key;
  END IF;
  -- At most 20 devices per account: the least recently seen go, and their keys with them.
  DELETE FROM public.clearlist_push_devices WHERE token IN (
    SELECT d.token FROM public.clearlist_push_devices d WHERE d.user_id = auth.uid()
    ORDER BY d.updated_at DESC OFFSET 20);
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_register_push_device(text, text, text, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_register_push_device(text, text, text, text) TO authenticated;

-- The notifiers' lookup (list-notify, inbox-worker): the keys of the given tokens, [{token, key (standard base64)}],
-- only for tokens that have one. Service role only; the Edge functions hold the answer in memory for one send.
CREATE FUNCTION public.clearlist_push_keys_for(p_tokens text[])
RETURNS json
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE(json_agg(json_build_object('token', k.token, 'key', encode(k.key, 'base64')) ORDER BY k.token), '[]'::json)
  FROM public.clearlist_push_device_keys k
  WHERE k.token = ANY(COALESCE(p_tokens, '{}'::text[]));
$$;

REVOKE ALL ON FUNCTION public.clearlist_push_keys_for(text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_push_keys_for(text[]) TO service_role;
