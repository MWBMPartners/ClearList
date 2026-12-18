-- GDPR sweep, G-D1 (docs/gdpr/PII_LAYER.md; docs/gdpr/REDTEAM_1.md, "a bare first name ... in a sentence"): the Smart
-- Inbox worker's load answers the names its placeholder detector looks for, as parse-receipt's caller already has its
-- own from Auth (_shared/auth.ts jwtUserWithNames).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later migration (PLAN.md §10); this file is never
-- edited once merged. Needs 20261218120000_inbox_s1_fixes (the definition it replaces).
--
-- inbox_worker_load(uuid, uuid) is replaced in place (CREATE OR REPLACE, the same signature, and 20261218120000's body
-- unchanged) with one key added, known_names: a JSON array of at most 20 strings, owner first:
-- - the owner's display name (clearlist_profiles.display_name, which set_display_name keeps and copies onto the owner's
--   list_shares rows), then the owner's e-mail (auth.users.email);
-- - then the display name of each other person who shares a live (not deleted) list or trip with the owner through
--   list_shares, most recently joined first: list_shares.display_name (the name the owner sees on that list), or the
--   person's profile name when that is blank or one of the apps' stand-ins ('Owner', 'Collaborator', 'Someone').
--   Nobody else: not a person the owner shares no list with, not one removed from a list, not one on a deleted list.
-- Each is trimmed (a run of whitespace becomes one space) and cut to 200 characters; blanks and stand-ins are dropped;
-- duplicates ignoring case are dropped (the first kept). The detector reads only the first 20 (detect.ts knownNames).
--
-- What they are for: inbox-worker passes them as ExtractionInput.knownNames and the router hands them only to the
-- detector (prompts.ts placeholdered), so a bare first name in a note ("Remind <member> to bring the tent") becomes a
-- placeholder before any model request. They go nowhere else: not into a prompt, a log line, an event, a stored row, a
-- draft, the overnight carry or a notification. This RPC's answer is the only place they appear. An overnight import
-- whose owner's names change between its batch submit and its result is rebuilt with different placeholders; the
-- digest check (router.ts resumeOvernight) then sends it to review, uncharged, as for a detector changed by a deploy.
--
-- Access: unchanged. SECURITY DEFINER with an empty search_path, EXECUTE to service_role alone.
--
-- Step A. Non-destructive: one function replaced in place. No table, row, policy or grant changes.

-- 20261218120000's load, with one key added: known_names, the names the placeholder detector looks for (G-D1).
CREATE OR REPLACE FUNCTION public.inbox_worker_load(p_job uuid, p_token uuid)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_att public.inbox_attachments%ROWTYPE;
  v_task public.clearlist_ai_tasks%ROWTYPE;
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_set public.inbox_settings%ROWTYPE;
  v_ext public.inbox_extractions%ROWTYPE;
  v_ceiling numeric;
  v_flags jsonb;
  v_actions jsonb := '[]'::jsonb;
  v_related jsonb;
  v_trips jsonb;
  v_names jsonb;
BEGIN
  IF p_job IS NULL OR p_token IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = v_job.import_id;
  SELECT * INTO v_att FROM public.inbox_attachments a
  WHERE a.import_id = v_imp.id AND a.deleted_at IS NULL ORDER BY a.created_at, a.id LIMIT 1;
  SELECT * INTO v_task FROM public.clearlist_ai_tasks t WHERE t.id = v_job.task_id;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id;
  SELECT * INTO v_set FROM public.inbox_settings s WHERE s.owner_id = v_imp.owner_id;
  SELECT t.task_ceiling_pence INTO v_ceiling FROM public.clearlist_plan_tiers t WHERE t.tier = COALESCE(v_task.tier, public.clearlist_plan_tier(v_imp.owner_id));
  SELECT COALESCE(jsonb_object_agg(f.key, public.inbox_flag_on(f.key, v_imp.owner_id)), '{}'::jsonb) INTO v_flags FROM public.clearlist_inbox_flags f;

  SELECT * INTO v_ext FROM public.inbox_extractions x
  WHERE x.import_id = v_imp.id AND x.validation ->> 'job_id' = p_job::text ORDER BY x.version DESC LIMIT 1;
  IF v_ext.id IS NOT NULL THEN
    SELECT COALESCE(jsonb_agg(jsonb_build_object('ordinal', a.ordinal, 'kind', a.kind, 'state', a.state, 'payload', a.payload) ORDER BY a.ordinal), '[]'::jsonb)
    INTO v_actions FROM public.inbox_actions a WHERE a.import_id = v_imp.id AND a.extraction_version = v_ext.version;
  END IF;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('id', r.id, 'status', r.status, 'content_hash', r.content_hash, 'url', r.url,
      'created_at', r.created_at, 'domain', r.domain, 'draft', r.draft, 'evidence', r.evidence, 'trip_id', r.trip_id)
    ORDER BY r.created_at DESC, r.id DESC), '[]'::jsonb) INTO v_related
  FROM (
    SELECT i.id, i.status, i.content_hash, i.url, i.created_at, e.domain, e.draft, e.evidence,
      (SELECT a.payload #>> '{new_ids,trip}' FROM public.inbox_actions a
        WHERE a.import_id = i.id AND a.extraction_version = e.version AND a.state <> 'superseded' ORDER BY a.ordinal LIMIT 1) AS trip_id
    FROM public.inbox_imports i
    LEFT JOIN LATERAL (SELECT x.* FROM public.inbox_extractions x WHERE x.import_id = i.id ORDER BY x.version DESC LIMIT 1) e ON true
    WHERE i.owner_id = v_imp.owner_id AND i.id <> v_imp.id AND (i.created_at, i.id) < (v_imp.created_at, v_imp.id)
    ORDER BY i.created_at DESC, i.id DESC LIMIT 200
  ) r;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('id', t.id, 'name', t.name,
      'stops', (SELECT COALESCE(jsonb_agg(s.name), '[]'::jsonb) FROM (SELECT l.name FROM public.grocery_lists l
                WHERE l.parent_list_id = t.id AND l.deleted_at IS NULL ORDER BY l.name LIMIT 20) s),
      'plans', (SELECT COALESCE(jsonb_agg(p.name), '[]'::jsonb) FROM (SELECT li.name FROM public.list_items li
                JOIN public.grocery_lists l ON l.id = li.list_id
                WHERE li.deleted_at IS NULL AND l.deleted_at IS NULL
                  AND (l.id = t.id OR l.parent_list_id = t.id OR l.parent_list_id IN (SELECT c.id FROM public.grocery_lists c WHERE c.parent_list_id = t.id))
                ORDER BY li.created_at, li.id LIMIT 100) p))
    ORDER BY t.name, t.id), '[]'::jsonb) INTO v_trips
  FROM (SELECT g.id, g.name FROM public.grocery_lists g
        JOIN public.list_shares me ON me.list_id = g.id AND me.user_id = v_imp.owner_id
        WHERE g.layout = 'itinerary' AND g.parent_list_id IS NULL AND g.deleted_at IS NULL
          AND EXISTS (SELECT 1 FROM public.list_shares o WHERE o.list_id = g.id AND o.user_id <> v_imp.owner_id)
        ORDER BY g.name, g.id LIMIT 20) t;

  -- G-D1: the names the placeholder detector looks for in this import (detect.ts knownNames); nothing else reads them.
  -- The owner's display name and e-mail, then the display name of each other person who shares a live list or trip
  -- with the owner, most recently joined first: the name on the list, or their profile name when that is blank or a
  -- stand-in. Whitespace runs become one space; trimmed, at most 200 characters each, distinct ignoring case, 20 in all.
  SELECT COALESCE(jsonb_agg(k.n ORDER BY k.o, k.t DESC NULLS LAST, k.f, k.n), '[]'::jsonb) INTO v_names
  FROM (
    SELECT d.n, d.o, d.t, d.f FROM (
      SELECT DISTINCT ON (lower(c.n)) c.n, c.o, c.t, lower(c.n) AS f
      FROM (
        SELECT 0 AS o, NULL::timestamptz AS t, left(btrim(regexp_replace(p.display_name, '\s+', ' ', 'g')), 200) AS n
        FROM public.clearlist_profiles p WHERE p.id = v_imp.owner_id
        UNION ALL
        SELECT 1, NULL, left(btrim(regexp_replace(u.email, '\s+', ' ', 'g')), 200) FROM auth.users u WHERE u.id = v_imp.owner_id
        UNION ALL
        SELECT 2, max(s.joined_at),
          CASE WHEN v.shared <> '' AND lower(v.shared) NOT IN ('owner', 'collaborator', 'someone') THEN v.shared ELSE v.profile END
        FROM public.list_shares me
        JOIN public.grocery_lists g ON g.id = me.list_id AND g.deleted_at IS NULL
        JOIN public.list_shares s ON s.list_id = me.list_id AND s.user_id <> me.user_id
        LEFT JOIN public.clearlist_profiles p ON p.id = s.user_id
        CROSS JOIN LATERAL (SELECT left(btrim(regexp_replace(s.display_name, '\s+', ' ', 'g')), 200) AS shared,
                                   left(btrim(regexp_replace(p.display_name, '\s+', ' ', 'g')), 200) AS profile) v
        WHERE me.user_id = v_imp.owner_id
        GROUP BY 3
      ) c
      WHERE c.n <> '' AND lower(c.n) NOT IN ('owner', 'collaborator', 'someone')
      ORDER BY lower(c.n), c.o, c.t DESC NULLS LAST, c.n
    ) d
    ORDER BY d.o, d.t DESC NULLS LAST, d.f, d.n LIMIT 20
  ) k;

  RETURN jsonb_build_object(
    'job', jsonb_build_object('id', v_job.id, 'attempts', v_job.attempts, 'lane', v_job.lane, 'carry', v_job.carry),
    'import', jsonb_build_object('id', v_imp.id, 'owner_id', v_imp.owner_id, 'kind', v_imp.kind, 'channel', v_imp.channel,
      'status', v_imp.status, 'lane', v_imp.lane, 'content_hash', v_imp.content_hash, 'text_body', v_imp.text_body, 'url', v_imp.url,
      'source', v_imp.source, 'captured_at', v_imp.captured_at, 'created_at', v_imp.created_at),
    'attachment', CASE WHEN v_att.id IS NULL THEN NULL ELSE jsonb_build_object('id', v_att.id, 'object_path', v_att.object_path,
      'sniffed_mime', v_att.sniffed_mime, 'declared_mime', v_att.declared_mime, 'byte_size', v_att.byte_size,
      'page_count', v_att.page_count, 'sidecar_text', v_att.sidecar_text) END,
    'consent', public.inbox_consent_ok(v_imp.owner_id),
    'settings', jsonb_build_object('smart_filing', COALESCE(v_set.smart_filing, false), 'auto_file', COALESCE(v_set.auto_file, false)),
    'flags', v_flags,
    'ops', jsonb_build_object('breaker_open', v_ops.breaker_open, 'model_classify', v_ops.model_classify,
      'model_extract', v_ops.model_extract, 'model_escalate', v_ops.model_escalate, 'usd_per_gbp', v_ops.usd_per_gbp),
    'ceiling_pence', v_ceiling,
    'task', CASE WHEN v_task.id IS NULL THEN NULL ELSE jsonb_build_object('id', v_task.id, 'state', v_task.state, 'lane', v_task.lane,
      'ceiling_micro_usd', v_task.ceiling_micro_usd, 'cost_micro_usd', v_task.cost_micro_usd, 'ceiling_pence', v_ceiling) END,
    'extraction', CASE WHEN v_ext.id IS NULL THEN NULL ELSE jsonb_build_object('version', v_ext.version, 'kind', v_ext.kind,
      'model', v_ext.model, 'prompt_version', v_ext.prompt_version, 'schema_version', v_ext.schema_version, 'domain', v_ext.domain,
      'draft', v_ext.draft, 'evidence', v_ext.evidence, 'validation', v_ext.validation) END,
    'actions', v_actions,
    'related', v_related,
    'shared_trips', v_trips,
    'known_names', v_names);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_load(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_load(uuid, uuid) TO service_role;
