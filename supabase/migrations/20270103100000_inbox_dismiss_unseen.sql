-- Smart Inbox: a capture whose only proposals a released app can't show can still be dismissed by it
-- (docs/universal-inbox/CONTRACT.md §11.8; android/docs/API_CONTRACT.md §19).
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20270101100000_universal_items (the kinds item.save and item.set_details) and
-- 20270102100000_inbox_dismiss_needs_review, whose function this replaces in place.
--
-- With the flag `universal` on, the worker may propose only item.save or item.set_details for a capture. inbox_state,
-- which released apps read, leaves those kinds out, so such an app shows the capture as waiting with nothing to decide;
-- and inbox_dismiss_import refused it, because a proposed action is open. The person on a released app could neither
-- act on it nor clear it.
--
-- What it changes: one function, same signature, grants and answer. An import waiting for review whose open actions
-- are all still only PROPOSED and all of those two kinds is dismissed, and those proposals with it, exactly as
-- inbox_decide dismisses one (state, version, event). Nothing the person approved, nothing being applied or applied,
-- and no proposal of any kind a released app shows is ever dismissed this way: those are refused as before, and are
-- dismissed or undone as actions. No table, column, policy, trigger, grant or existing row changes.
--
-- Step A. Non-destructive and re-runnable. Undo: apply 20270102100000's function again.

CREATE OR REPLACE FUNCTION public.inbox_dismiss_import(p_import uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_imp public.inbox_imports%ROWTYPE;
  v_action record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_import IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox import' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = p_import AND i.owner_id = v_uid FOR UPDATE;
  IF v_imp.id IS NULL THEN
    RAISE EXCEPTION 'Inbox import not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  IF v_imp.status <> 'dismissed' THEN
    IF v_imp.status NOT IN ('needs_review', 'consent_held', 'quota_held', 'failed', 'duplicate')
       OR EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = v_imp.id AND j.state IN ('pending', 'leased'))
       OR EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = v_imp.id
                    AND (a.state IN ('approved', 'applying', 'applied')
                         OR (a.state = 'proposed' AND (v_imp.status <> 'needs_review' OR a.kind NOT IN ('item.save', 'item.set_details'))))) THEN
      RAISE EXCEPTION 'This import can''t be dismissed' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_imp.status)::text;
    END IF;
    -- What is left open is only proposals a released app never shows: they go with the capture.
    FOR v_action IN UPDATE public.inbox_actions a SET state = 'dismissed', version = a.version + 1
                    WHERE a.import_id = v_imp.id AND a.state = 'proposed' RETURNING a.id, a.version LOOP
      PERFORM public.inbox_record_event(v_uid, v_imp.id, 'user', 'action.dismissed',
        jsonb_build_object('action_id', v_action.id, 'version', v_action.version));
    END LOOP;
    UPDATE public.inbox_imports i SET status = 'dismissed', resolved_at = now() WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_uid, v_imp.id, 'user', 'import.dismissed', jsonb_build_object('from', v_imp.status));
  END IF;
  RETURN json_build_object('import', public.inbox_import_json(v_imp.id), 'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_dismiss_import(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_dismiss_import(uuid) TO authenticated;
