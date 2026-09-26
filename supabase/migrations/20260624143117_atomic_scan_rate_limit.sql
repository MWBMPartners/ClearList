-- Applied to production directly; recovered from supabase_migrations.schema_migrations.
CREATE OR REPLACE FUNCTION public.reserve_scan_slot(p_user_id uuid, p_daily_limit integer DEFAULT 30)
RETURNS uuid
LANGUAGE plpgsql
SECURITY DEFINER
SET search_path TO 'public', 'pg_temp'
AS $$
DECLARE
  used   integer;
  new_id uuid;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtext('parse-receipt:' || p_user_id::text));

  SELECT count(*) INTO used
    FROM public.clearlist_api_usage
   WHERE user_id = p_user_id
     AND endpoint = 'parse-receipt'
     AND success = true
     AND called_at > now() - interval '24 hours';

  IF used >= p_daily_limit THEN
    RETURN NULL;
  END IF;

  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success, called_at)
  VALUES (p_user_id, 'parse-receipt', true, now())
  RETURNING id INTO new_id;

  RETURN new_id;
END;
$$;

REVOKE EXECUTE ON FUNCTION public.reserve_scan_slot(uuid, integer) FROM PUBLIC, anon, authenticated;
GRANT  EXECUTE ON FUNCTION public.reserve_scan_slot(uuid, integer) TO service_role;
