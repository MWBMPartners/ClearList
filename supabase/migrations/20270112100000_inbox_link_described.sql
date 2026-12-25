-- Links described by the general reading (docs/clearlist-v2/ARCHITECTURE.md A12; contract: android/docs/API_CONTRACT.md §19).
-- A shared link is filed by rules, with no model and no task. With the general reading on, one small call now also says what its
-- page is about. That call must never hold the link up, and inbox_reserve_for_job does when it has no task to give: it ends the
-- job and holds the import, or moves it to tonight.
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261221100000_inbox_smart_lanes.
--
-- Additive: one function for the worker. Without it (or with the general reading off) links are filed as before.

-- The job's task, as inbox_reserve_for_job reserves it, when one is free now in the job's own lane; else null, and everything that
-- function did is taken back.
CREATE FUNCTION public.inbox_reserve_if_free(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_res jsonb;
BEGIN
  v_res := public.inbox_reserve_for_job(p_job, p_token);
  IF NOT (v_res ->> 'reserved')::boolean OR (v_res ->> 'moved')::boolean THEN
    RAISE EXCEPTION 'No task free now' USING ERRCODE = 'CL001';
  END IF;
  RETURN v_res;
EXCEPTION WHEN SQLSTATE 'CL001' THEN
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_reserve_if_free(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reserve_if_free(uuid, uuid) TO service_role;
