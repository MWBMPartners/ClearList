-- The AI circuit breaker closes by itself after the provider turned the account away.
--
-- Since 20270103's worker, a provider that refuses the account (no credit, a wrong key) opens the breaker with reason
-- 'provider_account', and it stayed open until an operator closed it. Now one capture is let through as a probe:
--
-- - inbox_breaker_probe_claim(): true for one caller when the breaker is open for 'provider_account' and it was opened,
--   and last probed, at least 20 minutes ago. Any other reason (an operator's stop) never probes.
-- - inbox_breaker_probe_bind(task): names the one AI task that may call while the breaker is open. Only the claimer's,
--   within five minutes of its claim; a second bind is refused, so there is one probe at a time across workers.
-- - clearlist_ai_call_begin lets that task through, and nothing else, while the breaker is open for that reason.
-- - inbox_breaker_probe_end(task, ok): ends the probe; when the provider answered, the breaker closes ('probe_ok' in the
--   operator log). When it did not, the breaker stays open and the next probe is 20 minutes on.
--
-- Additive: two columns, three functions for the service role, and one condition edited where it stands.

ALTER TABLE public.clearlist_inbox_ops
  ADD COLUMN breaker_probe_at timestamptz,
  ADD COLUMN breaker_probe_task uuid;

CREATE FUNCTION public.inbox_breaker_probe_claim()
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ops public.clearlist_inbox_ops%ROWTYPE;
BEGIN
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id FOR UPDATE;
  IF v_ops.breaker_open IS NOT TRUE OR v_ops.breaker_reason IS DISTINCT FROM 'provider_account'
     OR greatest(v_ops.breaker_changed_at, v_ops.breaker_probe_at) > now() - interval '20 minutes' THEN
    RETURN false;
  END IF;
  UPDATE public.clearlist_inbox_ops o SET breaker_probe_at = now(), breaker_probe_task = NULL WHERE o.id;
  RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_breaker_probe_claim() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_breaker_probe_claim() TO service_role;

CREATE FUNCTION public.inbox_breaker_probe_bind(p_task uuid)
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ops public.clearlist_inbox_ops%ROWTYPE;
BEGIN
  IF p_task IS NULL THEN
    RAISE EXCEPTION 'Invalid probe' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id FOR UPDATE;
  IF v_ops.breaker_open IS NOT TRUE OR v_ops.breaker_reason IS DISTINCT FROM 'provider_account' OR v_ops.breaker_probe_task IS NOT NULL
     OR v_ops.breaker_probe_at IS NULL OR v_ops.breaker_probe_at < now() - interval '5 minutes' THEN
    RETURN false;
  END IF;
  UPDATE public.clearlist_inbox_ops o SET breaker_probe_task = p_task WHERE o.id;
  PERFORM public.clearlist_inbox_ops_note('inbox-worker', 'breaker.probe', 'provider_account', '{}'::jsonb);
  RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_breaker_probe_bind(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_breaker_probe_bind(uuid) TO service_role;

CREATE FUNCTION public.inbox_breaker_probe_end(p_task uuid, p_ok boolean)
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ops public.clearlist_inbox_ops%ROWTYPE;
BEGIN
  IF p_task IS NULL OR p_ok IS NULL THEN
    RAISE EXCEPTION 'Invalid probe' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id FOR UPDATE;
  IF v_ops.breaker_probe_task IS DISTINCT FROM p_task THEN
    RETURN false;
  END IF;
  UPDATE public.clearlist_inbox_ops o SET breaker_probe_task = NULL WHERE o.id;
  IF p_ok AND v_ops.breaker_open AND v_ops.breaker_reason = 'provider_account' THEN
    PERFORM public.inbox_set_breaker(false, 'inbox-worker', 'probe_ok');
    RETURN true;
  END IF;
  RETURN false;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_breaker_probe_end(uuid, boolean) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_breaker_probe_end(uuid, boolean) TO service_role;

-- clearlist_ai_call_begin: the probe's task passes the breaker. Edited where it stands, so what other migrations made of
-- it is kept; a missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_ai_call_begin(uuid, text, text, bigint)'::regprocedure);
  v_anchor text := $a$  ELSIF v_ops.breaker_open THEN$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_ai_call_begin has changed: let the probe task through by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor,
    $a$  ELSIF v_ops.breaker_open AND NOT coalesce(v_ops.breaker_reason = 'provider_account' AND v_ops.breaker_probe_task = v_task.id, false) THEN$a$);
END $$;
