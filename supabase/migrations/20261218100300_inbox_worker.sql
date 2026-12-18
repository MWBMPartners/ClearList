-- Smart Inbox, Part 1: the worker's database calls (docs/universal-inbox/PLAN.md §1 and §3, batch S1-08).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core, 20261218100100_inbox_queue_ledger and
-- 20261218100200_inbox_device_rpcs.
--
-- The inbox-worker Edge function (supabase/functions/inbox-worker) talks to the
-- database only through RPCs (its client is rpc-only, as inbox-ingest's is), so
-- everything it reads or writes beyond the queue and the ledger is here:
-- - inbox_worker_load: one leased job's whole working set in one call: the
--   import, its attachment, the owner's consent, settings, flags and the
--   operator's ops row, the task's ledger state, the extraction an earlier run of
--   this same job already wrote (a rerun reuses it), the owner's earlier imports
--   with their latest drafts (what the server can match, PLAN.md §0 decision 5)
--   and the shared trips the owner can see;
-- - inbox_worker_write: the extraction (first) and its actions, in one
--   transaction, under the job's lease (a late worker is refused as stale_lease);
--   a rerun of the same job rewrites the same version and the same action slots,
--   so a crash and a rerun leave one extraction and one action set;
-- - the overnight lane's bookkeeping: inbox_jobs.carry (what a job needs when
--   its Message Batches result arrives) and the batch rows.
--
-- Access: SECURITY DEFINER with an empty search_path, EXECUTE to service_role
-- alone. Refusals raise with HINT = the error code ('invalid_request' 22023,
-- 'stale_lease' P0001), as the queue's do.
--
-- Step A. Non-destructive: one nullable column on a service-only table, new
-- functions. No existing row, policy or grant changes.

-- What a job keeps between submitting an overnight batch request and reading its
-- result (the router's state, the ledger call, the batch it went in). It goes with the job, so with the
-- import and its owner's account.
ALTER TABLE public.inbox_jobs ADD COLUMN carry jsonb
  CONSTRAINT inbox_jobs_carry_shape CHECK (jsonb_typeof(carry) = 'object' AND octet_length(carry::text) <= 262144);

-- ── Load ────────────────────────────────────────────────────────────────────

CREATE FUNCTION public.inbox_worker_load(p_job uuid, p_token uuid)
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

  -- The owner's earlier imports (strictly earlier by creation time, then id) with their latest draft and the trip id
  -- their action creates: the candidates for matching, and the earlier imports a booking reference is compared with.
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

  -- Shared trips the owner belongs to (an itinerary shared with someone else): the trip's name, its stops' names and its
  -- plans' names. Enough to propose a match, never to file into one (PLAN.md §8: shared targets are review-only).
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
    'task', CASE WHEN v_task.id IS NULL THEN NULL ELSE jsonb_build_object('id', v_task.id, 'state', v_task.state, 'lane', v_task.lane,
      'ceiling_micro_usd', v_task.ceiling_micro_usd, 'cost_micro_usd', v_task.cost_micro_usd, 'ceiling_pence', v_ceiling) END,
    'extraction', CASE WHEN v_ext.id IS NULL THEN NULL ELSE jsonb_build_object('version', v_ext.version, 'kind', v_ext.kind,
      'model', v_ext.model, 'prompt_version', v_ext.prompt_version, 'schema_version', v_ext.schema_version, 'domain', v_ext.domain,
      'draft', v_ext.draft, 'evidence', v_ext.evidence, 'validation', v_ext.validation) END,
    'actions', v_actions,
    'related', v_related,
    'shared_trips', v_trips);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_load(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_load(uuid, uuid) TO service_role;

-- ── Write ───────────────────────────────────────────────────────────────────

-- Stores what job p_job (fencing token p_token) found: the extraction p_extraction (null: nothing was extracted, so no
-- action either; {"reuse": true}: keep the one this job already wrote and write only its actions) and its actions p_actions, an array of {ordinal, kind, payload, match, question, policy, state} (state
-- 'proposed' or 'approved'), and sets the import's domain. In one transaction:
-- - the extraction is version 1 the first time and the same version when this job writes again (the job id is kept in
--   its validation), so a rerun rewrites it; another job's extraction gets the next version;
-- - each action goes into its (version, ordinal) slot; a rerun rewrites a slot still proposed or approved and leaves one a
--   person or a device has moved on; an approved action whose payload fails the SQL check (inbox_action_payload_error) is
--   stored as a proposal instead, so the trigger never refuses a job's write;
-- - the import's other live actions (older versions, or slots this write no longer fills) that are still proposed or
--   approved become superseded;
-- - p_duplicate_of, when given, is recorded on the import.
-- Returns {version, actions: [{ordinal, id, state}]}.
CREATE FUNCTION public.inbox_worker_write(p_job uuid, p_token uuid, p_extraction jsonb, p_actions jsonb DEFAULT '[]'::jsonb,
  p_domain text DEFAULT NULL, p_duplicate_of uuid DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_job public.inbox_jobs%ROWTYPE;
  v_owner uuid;
  v_version integer;
  v_a jsonb;
  v_state text;
  v_policy text;
  v_row public.inbox_actions%ROWTYPE;
  v_out jsonb := '[]'::jsonb;
  v_ordinals integer[] := '{}';
BEGIN
  IF jsonb_typeof(p_extraction) = 'null' THEN p_extraction := NULL; END IF;
  IF p_job IS NULL OR p_token IS NULL OR (p_extraction IS NOT NULL AND jsonb_typeof(p_extraction) <> 'object')
     OR jsonb_typeof(COALESCE(p_actions, '[]'::jsonb)) <> 'array' OR jsonb_array_length(COALESCE(p_actions, '[]'::jsonb)) > 20
     OR (p_extraction IS NULL AND jsonb_array_length(COALESCE(p_actions, '[]'::jsonb)) > 0) THEN
    RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_job := public.clearlist_inbox_leased(p_job, p_token);
  SELECT i.owner_id INTO v_owner FROM public.inbox_imports i WHERE i.id = v_job.import_id FOR UPDATE;

  IF p_domain IS NOT NULL THEN
    UPDATE public.inbox_imports i SET domain = p_domain WHERE i.id = v_job.import_id;
  END IF;
  IF p_duplicate_of IS NOT NULL THEN
    UPDATE public.inbox_imports i SET duplicate_of = p_duplicate_of WHERE i.id = v_job.import_id AND i.id <> p_duplicate_of;
  END IF;
  IF p_extraction IS NULL THEN
    RETURN jsonb_build_object('version', NULL, 'actions', '[]'::jsonb);
  END IF;

  SELECT x.version INTO v_version FROM public.inbox_extractions x
  WHERE x.import_id = v_job.import_id AND x.validation ->> 'job_id' = p_job::text ORDER BY x.version DESC LIMIT 1;
  IF p_extraction ? 'reuse' THEN
    -- A rerun keeping the extraction this job already wrote: only its actions are written again.
    IF v_version IS NULL THEN
      RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
  ELSE
    IF v_version IS NULL THEN
      SELECT COALESCE(max(x.version), 0) + 1 INTO v_version FROM public.inbox_extractions x WHERE x.import_id = v_job.import_id;
    END IF;
    INSERT INTO public.inbox_extractions (import_id, owner_id, version, kind, model, prompt_version, schema_version, domain, draft,
      evidence, validation, tokens_in, tokens_out, cost_micro_usd)
    VALUES (v_job.import_id, v_owner, v_version, p_extraction ->> 'kind', p_extraction ->> 'model', p_extraction ->> 'prompt_version',
      p_extraction ->> 'schema_version', p_extraction ->> 'domain', COALESCE(p_extraction -> 'draft', '{}'::jsonb),
      COALESCE(p_extraction -> 'evidence', '{}'::jsonb), COALESCE(p_extraction -> 'validation', '{}'::jsonb) || jsonb_build_object('job_id', p_job),
      COALESCE((p_extraction ->> 'tokens_in')::integer, 0), COALESCE((p_extraction ->> 'tokens_out')::integer, 0),
      COALESCE((p_extraction ->> 'cost_micro_usd')::bigint, 0))
    ON CONFLICT (import_id, version) DO UPDATE SET kind = EXCLUDED.kind, model = EXCLUDED.model, prompt_version = EXCLUDED.prompt_version,
      schema_version = EXCLUDED.schema_version, domain = EXCLUDED.domain, draft = EXCLUDED.draft, evidence = EXCLUDED.evidence,
      validation = EXCLUDED.validation, tokens_in = EXCLUDED.tokens_in, tokens_out = EXCLUDED.tokens_out,
      cost_micro_usd = EXCLUDED.cost_micro_usd;
  END IF;

  FOR v_a IN SELECT * FROM jsonb_array_elements(COALESCE(p_actions, '[]'::jsonb)) LOOP
    v_state := v_a ->> 'state';
    v_policy := v_a ->> 'policy';
    IF v_state NOT IN ('proposed', 'approved') OR v_policy NOT IN ('auto', 'review') THEN
      RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    IF v_state = 'approved' AND public.inbox_action_payload_error(v_a ->> 'kind', v_a -> 'payload') IS NOT NULL THEN
      v_state := 'proposed';
      v_policy := 'review';
    END IF;
    v_ordinals := v_ordinals || (v_a ->> 'ordinal')::integer;
    SELECT * INTO v_row FROM public.inbox_actions a
    WHERE a.import_id = v_job.import_id AND a.extraction_version = v_version AND a.ordinal = (v_a ->> 'ordinal')::integer FOR UPDATE;
    IF v_row.id IS NULL THEN
      INSERT INTO public.inbox_actions (import_id, owner_id, extraction_version, ordinal, kind, payload, match, question, policy, state)
      VALUES (v_job.import_id, v_owner, v_version, (v_a ->> 'ordinal')::integer, v_a ->> 'kind', v_a -> 'payload',
        COALESCE(v_a -> 'match', '{}'::jsonb), NULLIF(v_a -> 'question', 'null'::jsonb), v_policy, v_state)
      RETURNING * INTO v_row;
    ELSIF v_row.state IN ('proposed', 'approved') THEN
      UPDATE public.inbox_actions a SET kind = v_a ->> 'kind', payload = v_a -> 'payload', match = COALESCE(v_a -> 'match', '{}'::jsonb),
        question = NULLIF(v_a -> 'question', 'null'::jsonb), policy = v_policy, state = v_state,
        version = CASE WHEN a.payload IS DISTINCT FROM v_a -> 'payload' OR a.state <> v_state THEN a.version + 1 ELSE a.version END
      WHERE a.id = v_row.id RETURNING * INTO v_row;
    END IF;
    v_out := v_out || jsonb_build_array(jsonb_build_object('ordinal', v_row.ordinal, 'id', v_row.id, 'state', v_row.state));
  END LOOP;

  UPDATE public.inbox_actions a SET state = 'superseded', version = a.version + 1
  WHERE a.import_id = v_job.import_id AND a.state IN ('proposed', 'approved')
    AND (a.extraction_version <> v_version OR NOT (a.ordinal = ANY (v_ordinals)));
  RETURN jsonb_build_object('version', v_version, 'actions', v_out);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_write(uuid, uuid, jsonb, jsonb, text, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_write(uuid, uuid, jsonb, jsonb, text, uuid) TO service_role;

-- ── The overnight lane ──────────────────────────────────────────────────────

-- Keeps (or, with null, clears) what leased job p_job needs when its batch result arrives.
CREATE FUNCTION public.inbox_worker_set_carry(p_job uuid, p_token uuid, p_carry jsonb)
RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF jsonb_typeof(p_carry) = 'null' THEN p_carry := NULL; END IF;
  IF p_job IS NULL OR p_token IS NULL OR (p_carry IS NOT NULL AND jsonb_typeof(p_carry) <> 'object') THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM public.clearlist_inbox_leased(p_job, p_token);
  UPDATE public.inbox_jobs j SET carry = p_carry WHERE j.id = p_job;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_set_carry(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_set_carry(uuid, uuid, jsonb) TO service_role;

-- A batch row in 'preparing' for the given jobs (before the provider is asked); its id.
CREATE FUNCTION public.inbox_worker_batch_open(p_job_ids uuid[])
RETURNS uuid
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_id uuid;
BEGIN
  IF p_job_ids IS NULL OR cardinality(p_job_ids) NOT BETWEEN 1 AND 10000 THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  INSERT INTO public.inbox_batches (job_ids) VALUES (p_job_ids) RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_batch_open(uuid[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_batch_open(uuid[]) TO service_role;

-- Moves batch p_batch to 'submitted' (with the provider's id), 'ended' or 'failed'. A batch already ended or failed stays so.
CREATE FUNCTION public.inbox_worker_batch_mark(p_batch uuid, p_state text, p_provider_batch_id text DEFAULT NULL)
RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_batch IS NULL OR p_state IS NULL OR p_state NOT IN ('submitted', 'ended', 'failed')
     OR (p_state = 'submitted' AND (p_provider_batch_id IS NULL OR p_provider_batch_id !~ '^[A-Za-z0-9_-]{1,200}$')) THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.inbox_batches b SET state = p_state,
    provider_batch_id = COALESCE(p_provider_batch_id, b.provider_batch_id),
    submitted_at = CASE WHEN p_state = 'submitted' THEN now() ELSE b.submitted_at END,
    ended_at = CASE WHEN p_state IN ('ended', 'failed') THEN now() ELSE NULL END
  WHERE b.id = p_batch AND b.state IN ('preparing', 'submitted');
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_batch_mark(uuid, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_batch_mark(uuid, text, text) TO service_role;

-- The open batches in state p_state ('preparing' or 'submitted'), oldest first (at most 50).
CREATE FUNCTION public.inbox_worker_batch_list(p_state text)
RETURNS TABLE (batch_id uuid, provider_batch_id text, job_ids uuid[], created_at timestamptz)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
BEGIN
  IF p_state IS NULL OR p_state NOT IN ('preparing', 'submitted') THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN QUERY SELECT b.id, b.provider_batch_id, b.job_ids, b.created_at FROM public.inbox_batches b
  WHERE b.state = p_state ORDER BY b.created_at, b.id LIMIT 50;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_batch_list(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_batch_list(text) TO service_role;

-- The jobs of batch p_batch that are still leased (a lease the sweep reclaimed is no longer the batch's), with the fencing
-- token each one holds and what it carried.
CREATE FUNCTION public.inbox_worker_batch_jobs(p_batch uuid)
RETURNS TABLE (job_id uuid, lease_token uuid, import_id uuid, owner_id uuid, task_id uuid, lane text, stage text, attempts integer,
  leased_until timestamptz, carry jsonb)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
BEGIN
  IF p_batch IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox worker call' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN QUERY SELECT j.id, j.lease_token, j.import_id, i.owner_id, j.task_id, j.lane, j.stage, j.attempts, j.leased_until, j.carry
  FROM public.inbox_batches b JOIN public.inbox_jobs j ON j.id = ANY (b.job_ids) JOIN public.inbox_imports i ON i.id = j.import_id
  WHERE b.id = p_batch AND j.state = 'leased' AND (j.carry IS NULL OR j.carry ->> 'batch_id' = p_batch::text) ORDER BY j.created_at, j.id;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_worker_batch_jobs(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_worker_batch_jobs(uuid) TO service_role;
