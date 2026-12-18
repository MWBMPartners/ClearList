-- Smart Inbox, S2-22: the final security review's open low findings that need SQL
-- (docs/universal-inbox/SECURITY_REVIEW_P1.md: P1-L1, P1-L13, P1-L15).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md section 10); this file is never edited once merged.
-- Needs 20261218100200_inbox_device_rpcs, 20261218100300_inbox_worker and
-- 20261218120100_inbox_notify.
--
-- - P1-L1 (server half): a reconciling action (trip.update_plans,
--   trip.cancel_plans, receipt.refund) may only name what its target action
--   allocated, in the same account. inbox_action_target_error(owner, kind,
--   payload) answers why not (NULL when it does). inbox_worker_write refuses
--   such an action that fails it, and inbox_decide('correct') refuses a
--   corrected payload that fails it, so a person's correction can't repoint
--   the target or the plan ids (they stay as the server wrote them).
-- - inbox_reconcile_lookup also answers origin_ids (the ids the entity's origin
--   action allocated), which reconcile.ts now requires of every plan or receipt
--   an update, a cancellation or a refund names.
-- - inbox_decide('correct') also keeps new_ids {} as {} (it stored a NULL payload for an update or a
--   cancellation, so such a correction always failed).
-- - P1-L13: inbox_worker_write refuses {state: approved, policy: review}. Only
--   the auto-file policy is written approved by the worker; a person's
--   approval is inbox_decide, which keeps policy review. (A table trigger would
--   also stop the fixtures and the device approvals, so the writer is the gate.)
-- - P1-L15: inbox_notify_owners filtered after cutting at p_limit, so accounts
--   with later ids were never reached. It now filters first, starts after the
--   last account of the previous call (inbox_notify_cursor, one row) and wraps
--   around, so every eligible account is reached over successive passes.
--
-- Step A. Non-destructive: one function and one single-row table added, four
-- functions replaced in place with the same signature and grants.

-- ── P1-L1: a reconciling action names only its target's ids ─────────────────

-- NULL when p_payload's target is one of p_owner's actions and every id it names was allocated by that action
-- (trip.*: plans[].id in the target's new_ids.plans; receipt.refund: target.receipt is the target's new_ids.receipt).
-- Other kinds, and a payload the shape check will refuse anyway, answer NULL.
CREATE FUNCTION public.inbox_action_target_error(p_owner uuid, p_kind text, p_payload jsonb)
RETURNS text
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_target public.inbox_actions%ROWTYPE;
  v_ids jsonb;
BEGIN
  IF p_kind IS NULL OR p_kind NOT IN ('trip.update_plans', 'trip.cancel_plans', 'receipt.refund') OR jsonb_typeof(p_payload) IS DISTINCT FROM 'object' THEN
    RETURN NULL;
  END IF;
  IF jsonb_typeof(p_payload -> 'target') IS DISTINCT FROM 'object' OR NOT public.inbox_payload_value_ok('uuid', p_payload #> '{target,action}') THEN
    RETURN NULL;
  END IF;
  SELECT * INTO v_target FROM public.inbox_actions a WHERE a.id = (p_payload #>> '{target,action}')::uuid AND a.owner_id = p_owner;
  IF v_target.id IS NULL THEN
    RETURN 'target.action is not one of your actions.';
  END IF;
  IF p_kind = 'receipt.refund' THEN
    IF NOT public.inbox_payload_value_ok('uuid', p_payload #> '{target,receipt}') THEN
      RETURN NULL;
    END IF;
    IF jsonb_typeof(v_target.payload #> '{new_ids,receipt}') IS DISTINCT FROM 'string'
       OR lower(p_payload #>> '{target,receipt}') <> lower(v_target.payload #>> '{new_ids,receipt}') THEN
      RETURN 'target.receipt is not the target action''s receipt.';
    END IF;
    RETURN NULL;
  END IF;
  IF jsonb_typeof(p_payload -> 'plans') IS DISTINCT FROM 'array' THEN
    RETURN NULL;
  END IF;
  v_ids := CASE WHEN jsonb_typeof(v_target.payload #> '{new_ids,plans}') = 'array' THEN v_target.payload #> '{new_ids,plans}' ELSE '[]'::jsonb END;
  IF EXISTS (SELECT 1 FROM jsonb_array_elements(p_payload -> 'plans') e
             WHERE jsonb_typeof(e) <> 'object' OR jsonb_typeof(e -> 'id') IS DISTINCT FROM 'string'
                OR lower(e ->> 'id') NOT IN (SELECT lower(x) FROM jsonb_array_elements_text(v_ids) x)) THEN
    RETURN 'A plan is not one the target action created.';
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_action_target_error(uuid, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_action_target_error(uuid, text, jsonb) TO service_role;

-- ── The worker's writer (20261218100300), with P1-L13 and P1-L1 ─────────────

CREATE OR REPLACE FUNCTION public.inbox_worker_write(p_job uuid, p_token uuid, p_extraction jsonb, p_actions jsonb DEFAULT '[]'::jsonb,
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
    -- P1-L13: only the auto-file policy writes an approval; a person's approval goes through inbox_decide.
    IF v_state = 'approved' AND v_policy <> 'auto' THEN
      RAISE EXCEPTION 'Invalid inbox worker write' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
    -- P1-L1: a reconciling action only names what its target action allocated, in this account.
    IF public.inbox_action_payload_error(v_a ->> 'kind', v_a -> 'payload') IS NULL
       AND public.inbox_action_target_error(v_owner, v_a ->> 'kind', v_a -> 'payload') IS NOT NULL THEN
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

-- ── The device's decision (20261218100200), with P1-L1 ──────────────────────

CREATE OR REPLACE FUNCTION public.inbox_decide(p_action uuid, p_decision text, p_payload jsonb DEFAULT NULL, p_version integer DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_old jsonb;
  v_ids jsonb;
  v_payload jsonb;
  v_error text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_decision IS NULL OR p_decision NOT IN ('confirm', 'correct', 'dismiss', 'needs_review') OR p_version IS NULL
     OR (p_decision = 'correct') <> (p_payload IS NOT NULL) THEN
    RAISE EXCEPTION 'Invalid inbox decision' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_action := public.inbox_lock_action(p_action, v_uid);
  IF v_action.version <> p_version THEN
    RAISE EXCEPTION 'The inbox action has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_action.version, 'state', v_action.state)::text;
  END IF;
  IF v_action.state = 'applying' THEN
    RAISE EXCEPTION 'The inbox action is being applied' USING ERRCODE = 'P0001', HINT = 'claimed',
      DETAIL = json_build_object('claim_device', v_action.claim_device, 'claim_until', v_action.claim_until)::text;
  END IF;
  IF NOT ((v_action.state = 'proposed' AND p_decision IN ('confirm', 'correct', 'dismiss'))
          OR (v_action.state = 'approved' AND p_decision IN ('correct', 'dismiss', 'needs_review'))) THEN
    RAISE EXCEPTION 'The inbox action can''t take that decision now' USING ERRCODE = 'P0001', HINT = 'invalid_state',
      DETAIL = json_build_object('state', v_action.state)::text;
  END IF;

  v_payload := v_action.payload;
  IF p_decision = 'correct' THEN
    v_error := CASE WHEN octet_length(p_payload::text) > 65536 THEN 'The payload is over 64 KiB.'
                    ELSE COALESCE(public.inbox_action_payload_error(v_action.kind, p_payload),
                                  public.inbox_action_target_error(v_uid, v_action.kind, p_payload)) END;
    IF v_error IS NOT NULL THEN
      RAISE EXCEPTION 'Invalid inbox action payload' USING ERRCODE = '22023', HINT = 'invalid_payload', DETAIL = v_error;
    END IF;
    -- Keep the ids the server allocated, slot by slot; replace any other.
    v_old := CASE WHEN jsonb_typeof(v_action.payload -> 'new_ids') = 'object' THEN v_action.payload -> 'new_ids' ELSE '{}'::jsonb END;
    SELECT jsonb_object_agg(o.key, CASE WHEN jsonb_typeof(o.value) = 'array' THEN
        (SELECT COALESCE(jsonb_agg(to_jsonb(CASE WHEN lower(e.x) IN (
            SELECT lower(k.x) FROM jsonb_array_elements_text(CASE WHEN jsonb_typeof(v_old -> o.key) = 'array' THEN v_old -> o.key END) k(x))
          THEN lower(e.x) ELSE gen_random_uuid()::text END) ORDER BY e.n), '[]'::jsonb)
         FROM jsonb_array_elements_text(o.value) WITH ORDINALITY e(x, n))
      ELSE to_jsonb(CASE WHEN jsonb_typeof(v_old -> o.key) = 'string' AND lower(o.value #>> '{}') = lower(v_old ->> o.key)
                         THEN lower(o.value #>> '{}') ELSE gen_random_uuid()::text END) END)
    INTO v_ids FROM jsonb_each(p_payload -> 'new_ids') o;
    -- A payload with no ids to keep (an update, a cancellation) has new_ids {}: jsonb_object_agg answers NULL for it, and
    -- jsonb_set with NULL would store a NULL payload, so every correction of those kinds failed.
    v_payload := jsonb_set(p_payload, '{new_ids}', COALESCE(v_ids, '{}'::jsonb));
  END IF;

  UPDATE public.inbox_actions a SET payload = v_payload, version = a.version + 1,
    state = CASE p_decision WHEN 'dismiss' THEN 'dismissed' WHEN 'needs_review' THEN 'proposed' ELSE 'approved' END
  WHERE a.id = v_action.id RETURNING * INTO v_action;
  PERFORM public.inbox_record_event(v_uid, v_action.import_id, 'user',
    'action.' || CASE p_decision WHEN 'confirm' THEN 'confirmed' WHEN 'correct' THEN 'corrected' WHEN 'dismiss' THEN 'dismissed'
                 ELSE 'reopened' END,
    jsonb_build_object('action_id', v_action.id, 'version', v_action.version));
  PERFORM public.inbox_refresh_import(v_action.import_id);
  RETURN json_build_object('action', public.inbox_action_json(v_action.id), 'import', public.inbox_import_json(v_action.import_id),
    'unresolved', public.inbox_unresolved(v_uid));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_decide(uuid, text, jsonb, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_decide(uuid, text, jsonb, integer) TO authenticated;

-- ── P1-L1: the lookup also answers the ids the origin action allocated ──────
-- (origin_ids: {plans, receipt}; reconcile.ts names no other plan or receipt in an update, a cancellation or a refund.)

CREATE OR REPLACE FUNCTION public.inbox_reconcile_lookup(p_owner uuid, p_import uuid, p_refs jsonb)
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_self public.inbox_entity_versions%ROWTYPE;
BEGIN
  IF p_owner IS NULL OR p_import IS NULL OR jsonb_typeof(p_refs) IS DISTINCT FROM 'array'
     OR (CASE WHEN jsonb_typeof(p_refs) = 'array' THEN jsonb_array_length(p_refs) > 50
           OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_refs) x
                      WHERE jsonb_typeof(x) <> 'object'
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'kind' END, '') NOT IN ('ref', 'content', 'receipt')
                         OR COALESCE(CASE WHEN jsonb_typeof(x) = 'object' THEN x ->> 'hash' END, '') !~ '^[0-9a-f]{64}$') END) THEN
    RAISE EXCEPTION 'Invalid reconcile lookup' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_self FROM public.inbox_entity_versions v WHERE v.import_id = p_import AND v.owner_id = p_owner;
  RETURN COALESCE((
    SELECT jsonb_agg(jsonb_build_object(
      'id', x.id, 'kind', x.kind, 'state', x.state, 'version', x.base, 'latest_version', x.version,
      'origin_import', x.origin_import, 'origin_action', x.origin_action,
      'origin_state', (SELECT a.state FROM public.inbox_actions a WHERE a.id = x.origin_action),
      'origin_ids', (SELECT jsonb_build_object(
          'plans', CASE WHEN jsonb_typeof(a.payload #> '{new_ids,plans}') = 'array' THEN a.payload #> '{new_ids,plans}' ELSE '[]'::jsonb END,
          'receipt', CASE WHEN jsonb_typeof(a.payload #> '{new_ids,receipt}') = 'string' THEN a.payload #> '{new_ids,receipt}' END)
        FROM public.inbox_actions a WHERE a.id = x.origin_action AND a.owner_id = p_owner),
      'matches', x.matches,
      'snapshot', (SELECT v.snapshot FROM public.inbox_entity_versions v WHERE v.entity_id = x.id AND v.version = x.base),
      'linked', CASE WHEN v_self.entity_id = x.id
                     THEN jsonb_build_object('relation', v_self.relation, 'version', v_self.version, 'action', v_self.action_id) END)
      ORDER BY x.updated_at DESC, x.id)
    FROM (
      SELECT e.id, e.kind, e.state, e.version, e.origin_import, e.origin_action, e.updated_at, m.matches,
             CASE WHEN v_self.entity_id = e.id AND v_self.version IS NOT NULL THEN v_self.version - 1 ELSE e.version END AS base
      FROM (SELECT r.entity_id, jsonb_agg(DISTINCT jsonb_build_object('kind', r.ref_kind, 'hash', r.ref_hash, 'import', r.import_id)) AS matches
            FROM public.inbox_entity_refs r
            WHERE r.owner_id = p_owner AND r.import_id <> p_import
              AND (r.ref_kind, r.ref_hash) IN (SELECT y ->> 'kind', y ->> 'hash' FROM jsonb_array_elements(p_refs) y)
            GROUP BY r.entity_id) m
      JOIN public.inbox_entities e ON e.id = m.entity_id AND e.owner_id = p_owner
      WHERE e.origin_import <> p_import
      ORDER BY e.updated_at DESC, e.id
      LIMIT 20) x), '[]'::jsonb);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_reconcile_lookup(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_reconcile_lookup(uuid, uuid, jsonb) TO service_role;

-- ── P1-L15: every eligible owner is reached ─────────────────────────────────

CREATE TABLE public.inbox_notify_cursor (
  id boolean PRIMARY KEY DEFAULT true CONSTRAINT inbox_notify_cursor_single CHECK (id),
  after_owner uuid,
  updated_at timestamptz NOT NULL DEFAULT now()
);
ALTER TABLE public.inbox_notify_cursor ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.inbox_notify_cursor FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.inbox_notify_cursor TO service_role;
CREATE POLICY "clearlist: active account" ON public.inbox_notify_cursor AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- The eligible accounts (the same test as before), at most p_limit of them, starting after the last one the previous
-- call returned and wrapping around: a call that returns a full page moves the cursor, so later accounts are reached.
CREATE OR REPLACE FUNCTION public.inbox_notify_owners(p_limit integer DEFAULT 200)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_after uuid;
  v_rows jsonb;
  v_last uuid;
BEGIN
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 THEN
    RAISE EXCEPTION 'Invalid notification request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  INSERT INTO public.inbox_notify_cursor (id) VALUES (true) ON CONFLICT (id) DO NOTHING;
  SELECT c.after_owner INTO v_after FROM public.inbox_notify_cursor c WHERE c.id FOR UPDATE;
  WITH eligible AS (
    SELECT s.owner_id,
           (s.digest AND public.inbox_flag_on('notify:digest', s.owner_id)) AS dg,
           (COALESCE(s.urgent_alerts, true) AND public.inbox_flag_on('notify:urgent', s.owner_id)) AS ur
    FROM public.inbox_settings s
    WHERE public.clearlist_user_active(s.owner_id)
      AND EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.owner_id = s.owner_id
                  AND a.state IN ('proposed', 'approved', 'applying', 'applied') AND a.created_at >= now() - interval '60 days')),
  picked AS (
    SELECT e.owner_id, e.dg, e.ur, row_number() OVER (ORDER BY COALESCE(e.owner_id <= v_after, false), e.owner_id) AS n
    FROM eligible e WHERE e.dg OR e.ur
    ORDER BY COALESCE(e.owner_id <= v_after, false), e.owner_id LIMIT p_limit)
  SELECT COALESCE(jsonb_agg(jsonb_build_object('owner_id', p.owner_id, 'digest', p.dg, 'urgent', p.ur) ORDER BY p.n), '[]'::jsonb),
         (SELECT p2.owner_id FROM picked p2 ORDER BY p2.n DESC LIMIT 1)
  INTO v_rows, v_last FROM picked p;
  UPDATE public.inbox_notify_cursor c SET after_owner = v_last, updated_at = now() WHERE c.id;
  RETURN v_rows;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_notify_owners(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_notify_owners(integer) TO service_role;
