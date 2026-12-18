-- Smart Inbox: "Delete Smart Inbox Data" (S2-14; docs/universal-inbox/BRIEF.md section 5, CONTRACT.md 16.4).
--
-- One owner-only RPC, inbox_delete_my_data(), that removes everything the Smart Inbox holds for the caller and
-- leaves what it already filed. Removed: imports (with their attachments, extractions, actions, drafts, jobs,
-- entity history and import events, which cascade), the account-level events, the learned rules and their
-- evidence, the entity records, and the notification records. Kept: the records the inbox filed into the
-- person's lists and trips (they have no foreign key into the inbox), their settings and notification
-- preferences, their capture keys (this device can still capture; "forget" on the device clears its own copy),
-- and the AI cost ledger (money, not content).
--
-- The stored originals are not deleted from SQL (the database can't remove an object's bytes). Every object
-- under the caller's inbox-private prefix is queued in inbox_storage_purge, which the worker drains
-- (CONTRACT 16.4), so the bytes go within a pass of the worker. The attachment rows go in the same call, so no
-- link to an original can be signed after it.
--
-- Idempotent: a second call finds nothing and answers zeros. It touches only auth.uid()'s rows. It records
-- no event (an event is inbox data too).
--
-- Step A. Non-destructive: one new function, EXECUTE to authenticated only. No table, policy or grant changes.
-- It deletes rows only when a signed-in person calls it.

CREATE FUNCTION public.inbox_delete_my_data()
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_queued integer := 0;
  v_imports integer := 0;
  v_events integer := 0;
  v_rules integer := 0;
  v_entities integer := 0;
  v_notifications integer := 0;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  -- One deletion at a time per person.
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox_delete_my_data:' || v_uid::text, 0));

  -- 1. Queue every stored object: the live attachments, and anything else under the caller's prefix.
  WITH found AS (
    SELECT a.object_path AS name, a.id AS attachment_id FROM public.inbox_attachments a
    WHERE a.owner_id = v_uid AND a.deleted_at IS NULL
    UNION
    SELECT o.name, NULL::uuid FROM storage.objects o
    WHERE o.bucket_id = 'inbox-private' AND starts_with(o.name, v_uid::text || '/')
      AND char_length(o.name) BETWEEN 38 AND 1024 AND o.name !~ '[\u0001-\u001f\u007f]'
  ), queued AS (
    INSERT INTO public.inbox_storage_purge (object_path, owner_id, attachment_id, reason)
    SELECT DISTINCT ON (f.name) f.name, v_uid, f.attachment_id, 'retention' FROM found f
    ORDER BY f.name, f.attachment_id NULLS LAST
    ON CONFLICT (object_path) DO NOTHING RETURNING 1
  )
  SELECT count(*) INTO v_queued FROM queued;

  -- 2. The rows. Imports first: their children cascade.
  DELETE FROM public.inbox_imports WHERE owner_id = v_uid;
  GET DIAGNOSTICS v_imports = ROW_COUNT;
  DELETE FROM public.inbox_events WHERE owner_id = v_uid;
  GET DIAGNOSTICS v_events = ROW_COUNT;
  DELETE FROM public.inbox_rule_evidence WHERE owner_id = v_uid;
  DELETE FROM public.inbox_rules WHERE owner_id = v_uid;
  GET DIAGNOSTICS v_rules = ROW_COUNT;
  DELETE FROM public.inbox_entities WHERE owner_id = v_uid;
  GET DIAGNOSTICS v_entities = ROW_COUNT;
  DELETE FROM public.inbox_notifications WHERE owner_id = v_uid;
  GET DIAGNOSTICS v_notifications = ROW_COUNT;

  RETURN json_build_object('imports', v_imports, 'events', v_events, 'rules', v_rules, 'entities', v_entities,
    'notifications', v_notifications, 'objects_queued', v_queued);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_delete_my_data() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_delete_my_data() TO authenticated;
