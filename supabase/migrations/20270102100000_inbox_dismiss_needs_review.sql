-- Smart Inbox: an import waiting for review that proposes nothing can be dismissed
-- (docs/universal-inbox/CONTRACT.md §11.8).
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261218120000_inbox_s1_fixes (inbox_dismiss_import) and nothing later: not the task-based lanes
-- (20261221100000), and none of the V2 files. It can be applied by itself, before or after any of them.
--
-- The worker leaves an import in needs_review with no action when nothing could be proposed (sensitive content, a
-- document nothing was read from, an unreadable notice). inbox_decide needs an action, and inbox_dismiss_import refused
-- needs_review, so the person had no way to clear it, and its original was never deleted: retention counts from when an
-- import ends, and this one never ended.
--
-- What it changes: one function, replaced in place with the same signature, grants and answer. needs_review joins the
-- statuses it accepts. The guards stay as they were: a job still running or an open action (proposed, approved,
-- applying, applied) is refused, so a proposal is still dismissed as an action. A dismissed import gets resolved_at, as
-- before, and 20261218120000's retention pass then deletes its original, its sidecar text and its body retention_days
-- after that, like any resolved import. No table, column, policy, trigger, grant or existing row changes.
--
-- Step A. Non-destructive and re-runnable. Undo: supabase/ROLLOUT.md, "Dismissing an import with nothing to add".

-- The caller dismisses import p_import, which has no action they could dismiss: needs_review with nothing proposed,
-- consent_held, quota_held, failed or duplicate. It becomes dismissed with resolved_at now (its retention counts from
-- there), and is no longer unresolved. Answers {import, unresolved} (the import as inbox_state shows it). Dismissing it
-- again answers the same. Refusals: 'account_unavailable' (42501), 'invalid_request' (22023), 'not_found' (P0002: no
-- such import of the caller's; another account's is the same), 'invalid_state' (P0001, DETAIL {"state"}: another
-- status, a job still running, or a live action: dismiss or undo the action instead).
CREATE OR REPLACE FUNCTION public.inbox_dismiss_import(p_import uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_imp public.inbox_imports%ROWTYPE;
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
       OR EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = v_imp.id AND a.state IN ('proposed', 'approved', 'applying', 'applied')) THEN
      RAISE EXCEPTION 'This import can''t be dismissed' USING ERRCODE = 'P0001', HINT = 'invalid_state',
        DETAIL = json_build_object('state', v_imp.status)::text;
    END IF;
    UPDATE public.inbox_imports i SET status = 'dismissed', resolved_at = now() WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_uid, v_imp.id, 'user', 'import.dismissed', jsonb_build_object('from', v_imp.status));
  END IF;
  RETURN json_build_object('import', public.inbox_import_json(v_imp.id), 'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_dismiss_import(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_dismiss_import(uuid) TO authenticated;
