-- ClearList V2: a capture about something saved before. The general reading only ever proposed a new item, so "moved
-- to 12 February" became a second item beside the first. The worker now compares what it understood with what the same
-- person's earlier captures were saved as, and this gives it those: for the owner of leased job p_job, the item.save
-- proposals of their other captures that are waiting or were accepted (not dismissed, undone or replaced), newest
-- first, at most 100: [{import, state, item, title, facts}]. `item` is the id the item has, or will have, on the
-- person's devices (payload.new_ids.item). Nothing about items the person made by hand: the server doesn't see those.
-- Read only; service role only; no flag of its own (the worker asks only when 'universal' and 'destinations' are on).
CREATE FUNCTION public.inbox_worker_saved(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
BEGIN
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  RETURN COALESCE((
    SELECT jsonb_agg(s.row ORDER BY s.at DESC, s.id)
    FROM (
      SELECT a.id, a.created_at AS at, jsonb_build_object('import', a.import_id, 'state', a.state,
               'item', a.payload #>> '{new_ids,item}', 'title', a.payload -> 'title', 'facts', a.payload -> 'facts') AS row
      FROM public.inbox_actions a
      WHERE a.owner_id = v_owner AND a.import_id <> v_job.import_id AND a.kind = 'item.save'
        AND a.state IN ('proposed', 'approved', 'applying', 'applied')
      ORDER BY a.created_at DESC, a.id
      LIMIT 100
    ) s), '[]'::jsonb);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_saved(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_saved(uuid, uuid) TO service_role;
