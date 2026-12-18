-- GDPR sweep S-01 (docs/gdpr/AUDIT_CLIENT.md DEV-05): deleting a personal list or item in the app now has
-- a way to reach the server's backup copy.
--
-- The personal backup (iOS SupabaseSyncService.syncAll, ServicesSupabaseService.swift; Android
-- PersonalBackup.kt) upserts each changed personal list and all its items into grocery_lists and
-- list_items, and never deletes: a list or item deleted on the device stays on the server until the
-- account is deleted. Owners may already DELETE their rows through PostgREST, but nothing on the server
-- tells a personal list from a shared one at that moment, and the device knows only what it holds now,
-- not which ids it sent before. This RPC takes exactly that, and refuses anything shared.
--
-- clearlist_backup_prune(p_lists jsonb = '[]', p_forget uuid[] = '{}') (authenticated) answers
-- {items_deleted, lists_deleted, skipped: [list ids]}:
-- - p_lists: [{"list_id": uuid, "item_ids": [uuid, ...]}, ...], at most 200 lists of at most 10,000 ids:
--   for each list, the full set of item ids the device has just backed up. Every other row of that
--   list on the server (live or tombstoned) is deleted.
-- - p_forget: at most 500 list ids the device backed up before and has since deleted. Each is deleted
--   with its items (and, for a trip or stop, its stops and their items, by the existing cascades).
-- A list is acted on only when the caller owns it and its tree is personal: no list_shares row on its
-- root, so never a list that is shared, or being shared, or a stop of a shared trip. Any other id (not
-- found, someone else's, shared) is skipped and named in `skipped`; it is never an error, so one stale
-- id can't block a backup. Deletes are hard deletes: a personal backup row has no other reader.
--
-- Wire contract: android/docs/API_CONTRACT.md "Personal backup prune". Until the apps call it, nothing
-- changes; the apps' change is specified there for the lead.

CREATE OR REPLACE FUNCTION public.clearlist_backup_prune(p_lists jsonb DEFAULT '[]'::jsonb, p_forget uuid[] DEFAULT '{}')
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_entry jsonb;
  v_list uuid;
  v_keep uuid[];
  v_items integer := 0;
  v_lists integer := 0;
  v_n integer;
  v_skipped uuid[] := '{}';
  v_uuid constant text := '^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$';
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_lists IS NULL OR jsonb_typeof(p_lists) <> 'array' OR jsonb_array_length(p_lists) > 200
     OR p_forget IS NULL OR cardinality(p_forget) > 500 OR array_position(p_forget, NULL) IS NOT NULL
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_lists) e
                WHERE jsonb_typeof(e) <> 'object'
                   OR (SELECT count(*) FROM jsonb_object_keys(e)) <> 2
                   OR jsonb_typeof(e -> 'list_id') IS DISTINCT FROM 'string' OR (e ->> 'list_id') !~ v_uuid
                   OR jsonb_typeof(e -> 'item_ids') IS DISTINCT FROM 'array' OR jsonb_array_length(e -> 'item_ids') > 10000
                   OR EXISTS (SELECT 1 FROM jsonb_array_elements(e -> 'item_ids') i
                              WHERE jsonb_typeof(i) <> 'string' OR (i #>> '{}') !~ v_uuid)) THEN
    RAISE EXCEPTION 'Invalid backup prune' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  FOR v_entry IN SELECT e FROM jsonb_array_elements(p_lists) e LOOP
    v_list := (v_entry ->> 'list_id')::uuid;
    IF NOT public.clearlist_backup_personal(v_list, v_uid) THEN
      v_skipped := v_skipped || v_list;
      CONTINUE;
    END IF;
    SELECT COALESCE(array_agg((i #>> '{}')::uuid), '{}') INTO v_keep FROM jsonb_array_elements(v_entry -> 'item_ids') i;
    DELETE FROM public.list_items li WHERE li.list_id = v_list AND li.id <> ALL (v_keep);
    GET DIAGNOSTICS v_n = ROW_COUNT;
    v_items := v_items + v_n;
  END LOOP;

  FOREACH v_list IN ARRAY p_forget LOOP
    IF NOT public.clearlist_backup_personal(v_list, v_uid) THEN
      v_skipped := v_skipped || v_list;
      CONTINUE;
    END IF;
    DELETE FROM public.grocery_lists l WHERE l.id = v_list;
    GET DIAGNOSTICS v_n = ROW_COUNT;
    v_lists := v_lists + v_n;
  END LOOP;

  RETURN json_build_object('items_deleted', v_items, 'lists_deleted', v_lists,
    'skipped', (SELECT COALESCE(json_agg(DISTINCT s), '[]'::json) FROM unnest(v_skipped) s));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_backup_prune(jsonb, uuid[]) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_backup_prune(jsonb, uuid[]) TO authenticated;

-- Whether p_list is p_user's own and wholly personal: p_user owns it, and its tree's root has no
-- membership row (a list being shared has its owner's row from the first share on). Locks the root
-- FOR UPDATE: a membership insert takes it FOR SHARE (list_shares_tree_root), so a concurrent first
-- share either waits for the prune or has committed and is seen by it.
CREATE OR REPLACE FUNCTION public.clearlist_backup_personal(p_list uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_root uuid;
BEGIN
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l
  WHERE l.id = p_list AND l.user_id = p_user FOR UPDATE;
  IF NOT FOUND THEN
    RETURN false;
  END IF;
  PERFORM 1 FROM public.grocery_lists r WHERE r.id = v_root FOR UPDATE;
  RETURN NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_backup_personal(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_backup_personal(uuid, uuid) TO service_role;
