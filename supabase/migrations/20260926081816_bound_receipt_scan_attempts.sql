-- Count every paid attempt, including failures, while retaining the existing
-- allowance of 30 successful scans. Uses only the checked-in API usage schema.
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

REVOKE ALL ON FUNCTION public.reserve_receipt_scan_attempt(uuid, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.reserve_receipt_scan_attempt(uuid, integer) TO service_role;
