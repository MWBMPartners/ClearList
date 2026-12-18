-- Smart Inbox, S2-20: loose ends the earlier batches recorded.
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); a merged migration is never edited.
-- Needs 20261218110000_inbox_rules and 20261218110200_inbox_ops.
--
-- What it changes:
-- - Rules learn from shared pages. A capture stores the page it was shared
--   from as source->>'source_url' (inbox_submit_core), but the rules SQL read
--   source->>'url', so a host-scoped rule never learned from a shared page.
--   inbox_record_rule_evidence and inbox_rule_from_action now read
--   'source_url'. The TypeScript engine (rules.ts scopesOf, fed by the
--   pipeline from source_url) already agreed.
-- - inbox_requeue_dead is lazy, like submit: it reserves no task.
-- - clearlist_inbox_kick reads the cron lanes' own Vault secret (S1-M2 step 3).
-- (The ICS cancellation route, the worker's two secrets and the iOS items are
-- code and scripts, not SQL.)


-- ── Rules learn from shared pages ──────────────────────────────────────────

-- Records the owner's decision p_kind on action p_action as evidence, and
-- learns from it: 'confirmed' or 'corrected' (filed, with the learnable
-- fields of the payload as it now stands), 'dismissed', 'undone', or
-- 'withdrawn' (an approval sent back to review: its evidence is removed).
-- The action's earlier evidence is replaced, so one decision counts once.
-- Nothing is recorded for an action that doesn't exist, has no scope, or
-- whose owner's account is being deleted. Returns the rows written.
CREATE OR REPLACE FUNCTION public.inbox_record_rule_evidence(p_action uuid, p_kind text)
RETURNS integer
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_action public.inbox_actions%ROWTYPE;
  v_url text;
  v_det boolean;
  v_outcome text;
  v_fields jsonb := '{}'::jsonb;
  v_supports boolean;
  v_scopes jsonb;
  v_new jsonb;
  v_scope record;
  v_written integer := 0;
BEGIN
  IF p_action IS NULL OR p_kind IS NULL OR p_kind NOT IN ('confirmed', 'corrected', 'dismissed', 'undone', 'withdrawn') THEN
    RAISE EXCEPTION 'Invalid rule evidence' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_action FROM public.inbox_actions a WHERE a.id = p_action;
  IF v_action.id IS NULL OR NOT public.clearlist_user_active(v_action.owner_id) THEN
    RETURN 0;
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-rules:' || v_action.owner_id::text, 0));

  -- The scopes its earlier evidence counted in are refreshed too.
  WITH gone AS (
    DELETE FROM public.inbox_rule_evidence e WHERE e.action_id = p_action RETURNING e.domain, e.signal, e.value_key)
  SELECT COALESCE(jsonb_agg(jsonb_build_object('domain', g.domain, 'signal', g.signal, 'value_key', g.value_key)), '[]'::jsonb)
  INTO v_scopes FROM gone g;

  IF p_kind <> 'withdrawn' THEN
    SELECT COALESCE(i.url, CASE WHEN jsonb_typeof(i.source -> 'source_url') = 'string' THEN i.source ->> 'source_url' END) INTO v_url
    FROM public.inbox_imports i WHERE i.id = v_action.import_id;
    SELECT x.kind = 'det' INTO v_det FROM public.inbox_extractions x
    WHERE x.import_id = v_action.import_id AND x.version = v_action.extraction_version;
    v_outcome := CASE p_kind WHEN 'dismissed' THEN 'dismiss' WHEN 'undone' THEN 'undo' ELSE 'file' END;
    -- The user approved these values; a dismissal teaches only from a deterministic reading; an undo never supports.
    v_supports := CASE p_kind WHEN 'dismissed' THEN COALESCE(v_det, false) WHEN 'undone' THEN false ELSE true END;
    IF v_outcome = 'file' THEN
      v_fields := public.clearlist_inbox_rule_fields(v_action.kind, v_action.payload);
    END IF;
    WITH added AS (
      INSERT INTO public.inbox_rule_evidence (owner_id, action_id, kind, domain, signal, value_key, label, outcome, fields, supports)
      SELECT v_action.owner_id, p_action, p_kind, s.domain, s.signal, s.value_key, s.label, v_outcome, v_fields, v_supports
      FROM public.clearlist_inbox_rule_scopes(v_action.kind, v_action.payload, v_url) s
      RETURNING domain, signal, value_key)
    SELECT COALESCE(jsonb_agg(jsonb_build_object('domain', a.domain, 'signal', a.signal, 'value_key', a.value_key)), '[]'::jsonb), count(*)
    INTO v_new, v_written FROM added a;
    v_scopes := v_scopes || v_new;
  END IF;

  FOR v_scope IN SELECT DISTINCT x ->> 'domain' AS domain, x ->> 'signal' AS signal, x ->> 'value_key' AS value_key
                 FROM jsonb_array_elements(v_scopes) x LOOP
    PERFORM public.clearlist_inbox_rule_learn(v_action.owner_id, v_scope.domain, v_scope.signal, v_scope.value_key);
  END LOOP;
  RETURN v_written;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_record_rule_evidence(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_record_rule_evidence(uuid, text) TO service_role;

-- The user makes a rule from their action p_action ("always do this"): an
-- explicit rule with target p_outcome and p_fields (as inbox_rule_edit) for
-- the action's most specific scope, created, or replacing the scope's rule
-- and turning it back on. The server derives the scope; the app never names
-- one. 'no_scope' when the action has none.
CREATE OR REPLACE FUNCTION public.inbox_rule_from_action(p_action uuid, p_outcome text, p_fields jsonb DEFAULT '{}'::jsonb)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_action public.inbox_actions%ROWTYPE;
  v_url text;
  v_scope record;
  v_rule public.inbox_rules%ROWTYPE;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_action IS NULL OR p_outcome IS NULL OR p_outcome NOT IN ('file', 'dismiss') OR p_fields IS NULL OR jsonb_typeof(p_fields) <> 'object' THEN
    RAISE EXCEPTION 'Invalid inbox rule' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-rules:' || v_uid::text, 0));
  SELECT * INTO v_action FROM public.inbox_actions a WHERE a.id = p_action AND a.owner_id = v_uid;
  IF v_action.id IS NULL THEN
    RAISE EXCEPTION 'Inbox action not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  SELECT COALESCE(i.url, CASE WHEN jsonb_typeof(i.source -> 'source_url') = 'string' THEN i.source ->> 'source_url' END) INTO v_url
  FROM public.inbox_imports i WHERE i.id = v_action.import_id;
  SELECT * INTO v_scope FROM public.clearlist_inbox_rule_scopes(v_action.kind, v_action.payload, v_url) LIMIT 1;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Nothing in this item can be matched by a rule' USING ERRCODE = 'P0001', HINT = 'no_scope';
  END IF;
  IF NOT public.clearlist_inbox_rule_fields_ok(v_scope.domain, p_outcome, p_fields) THEN
    RAISE EXCEPTION 'Invalid inbox rule' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  INSERT INTO public.inbox_rules AS r (owner_id, origin, domain, signal, value_key, label, outcome, fields, counted_from)
  VALUES (v_uid, 'explicit', v_scope.domain, v_scope.signal, v_scope.value_key, v_scope.label, p_outcome, p_fields, now())
  ON CONFLICT (owner_id, domain, signal, value_key) DO UPDATE SET origin = 'explicit', label = EXCLUDED.label, outcome = EXCLUDED.outcome,
    fields = EXCLUDED.fields, counted_from = EXCLUDED.counted_from, disabled_at = NULL, version = r.version + 1, updated_at = now()
  RETURNING * INTO v_rule;
  PERFORM public.clearlist_inbox_rule_learn(v_uid, v_rule.domain, v_rule.signal, v_rule.value_key);
  SELECT * INTO v_rule FROM public.inbox_rules r WHERE r.id = v_rule.id;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'rule.stated', jsonb_build_object('rule_id', v_rule.id, 'version', v_rule.version));
  RETURN json_build_object('rule', public.clearlist_inbox_rule_view(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rule_from_action(uuid, text, jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rule_from_action(uuid, text, jsonb) TO authenticated;

-- ── Dead letters: a lazy requeue ───────────────────────────────────────────

-- Sends dead-lettered jobs p_jobs (1 to 500) back to the queue after the
-- cause is fixed. For each, in order: the job must be dead, its import
-- failed, its owner's account active, a file import's original still stored
-- (not past retention), and no other job live for the import; then the job is
-- pending at once with its attempts reset and NO task (lazy, like a capture:
-- the worker reserves one through inbox_reserve_for_job just before its first
-- model call, so a deterministic route never uses a task and a spent quota or
-- spend cap holds the import there, not here), the import queued in the job's
-- lane, and an 'operator' event 'job.requeued' recorded on it. Anything else
-- is skipped with a reason: not_found, not_dead, import_not_failed,
-- account_unavailable, original_purged or already_queued. Logged. Returns {requeued: [{job_id,
-- import_id, lane}], skipped: [{job_id, reason}]}.
CREATE OR REPLACE FUNCTION public.inbox_requeue_dead(p_jobs uuid[], p_actor text, p_reason text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_id uuid;
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_why text;
  v_done jsonb := '[]'::jsonb;
  v_skipped jsonb := '[]'::jsonb;
BEGIN
  IF p_jobs IS NULL OR cardinality(p_jobs) NOT BETWEEN 1 AND 500 OR array_position(p_jobs, NULL) IS NOT NULL
     OR NOT public.clearlist_inbox_operator_ok(p_actor, p_reason) THEN
    RAISE EXCEPTION 'Invalid requeue' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  FOR v_id IN SELECT x FROM unnest(p_jobs) WITH ORDINALITY u(x, n) GROUP BY x ORDER BY min(n) LOOP
    v_why := NULL;
    v_job := NULL;
    v_imp := NULL;
    SELECT j.import_id INTO v_job.import_id FROM public.inbox_jobs j WHERE j.id = v_id;
    IF v_job.import_id IS NOT NULL THEN
      -- The import first, then the job: the lock order of every inbox writer.
      SELECT * INTO v_imp FROM public.inbox_imports i WHERE i.id = v_job.import_id FOR UPDATE;
      SELECT * INTO v_job FROM public.inbox_jobs j WHERE j.id = v_id FOR UPDATE;
    END IF;
    IF v_job.id IS NULL THEN
      v_why := 'not_found';
    ELSIF v_job.state <> 'dead' THEN
      v_why := 'not_dead';
    ELSIF v_imp.status IS DISTINCT FROM 'failed' THEN
      v_why := 'import_not_failed';
    ELSIF NOT public.clearlist_user_active(v_imp.owner_id) THEN
      v_why := 'account_unavailable';
    ELSIF v_imp.kind = 'file' AND NOT EXISTS (SELECT 1 FROM public.inbox_attachments a WHERE a.import_id = v_imp.id AND a.deleted_at IS NULL) THEN
      v_why := 'original_purged';
    ELSIF EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = v_imp.id AND j.state IN ('pending', 'leased')) THEN
      v_why := 'already_queued';
    END IF;
    IF v_why IS NOT NULL THEN
      v_skipped := v_skipped || jsonb_build_object('job_id', v_id, 'reason', v_why);
      CONTINUE;
    END IF;
    UPDATE public.inbox_jobs j SET state = 'pending', attempts = 0, run_after = now(), lease_token = NULL, leased_until = NULL,
      last_error = NULL, carry = NULL, task_id = NULL
    WHERE j.id = v_id;
    UPDATE public.inbox_imports i SET status = 'queued', lane = v_job.lane, last_error = NULL WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'operator', 'job.requeued',
      jsonb_build_object('job_id', v_id, 'attempts', v_job.attempts, 'error', v_job.last_error, 'lane', v_job.lane));
    v_done := v_done || jsonb_build_object('job_id', v_id, 'import_id', v_imp.id, 'lane', v_job.lane);
  END LOOP;
  PERFORM public.clearlist_inbox_ops_note(p_actor, 'jobs.requeued', p_reason, jsonb_build_object('asked', cardinality(p_jobs),
    'requeued', jsonb_array_length(v_done), 'skipped', jsonb_array_length(v_skipped)));
  RETURN jsonb_build_object('requeued', v_done, 'skipped', v_skipped);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_requeue_dead(uuid[], text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_requeue_dead(uuid[], text, text) TO service_role;

-- ── A separate secret for the cron lanes ───────────────────────────────────

-- The pg_cron kick reads its own Vault secret, 'inbox_cron_secret', and falls
-- back to 'inbox_worker_secret' until it exists (S1-M2 step 3). The worker
-- takes the cron secret for every mode and, once INBOX_CRON_SECRET is set on
-- it, the worker secret for 'instant' only, so a leaked ingest or api secret
-- can't start the batch lanes. Otherwise 20261218120000's body.
CREATE OR REPLACE FUNCTION public.clearlist_inbox_kick(p_mode text)
RETURNS bigint
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_url text;
  v_secret text;
  v_request bigint;
BEGIN
  IF p_mode IS NULL OR p_mode NOT IN ('instant', 'batch-submit', 'batch-poll') THEN
    RAISE EXCEPTION 'Invalid worker kick' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF to_regprocedure('net.http_post(text,jsonb,jsonb,jsonb,integer)') IS NULL OR to_regclass('vault.decrypted_secrets') IS NULL THEN
    RETURN NULL;
  END IF;
  IF NOT (CASE p_mode
           WHEN 'instant' THEN EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.state = 'pending' AND j.lane = 'instant' AND j.run_after <= now())
                            OR EXISTS (SELECT 1 FROM public.inbox_storage_purge q WHERE q.claimed_at IS NULL OR q.claimed_at < now() - interval '10 minutes')
           WHEN 'batch-submit' THEN EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.state = 'pending' AND j.lane = 'overnight' AND j.run_after <= now())
           ELSE EXISTS (SELECT 1 FROM public.inbox_batches b WHERE b.state = 'submitted') END) THEN
    RETURN NULL;
  END IF;
  EXECUTE 'SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = $1 LIMIT 1' INTO v_url USING 'inbox_worker_url';
  -- The cron lanes' own secret, else the one shared secret of before (until inbox_cron_secret exists).
  EXECUTE 'SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = $1 AND decrypted_secret <> '''' LIMIT 1' INTO v_secret USING 'inbox_cron_secret';
  IF v_secret IS NULL THEN
    EXECUTE 'SELECT decrypted_secret FROM vault.decrypted_secrets WHERE name = $1 LIMIT 1' INTO v_secret USING 'inbox_worker_secret';
  END IF;
  IF v_url IS NULL OR v_url !~ '^https?://' OR v_secret IS NULL OR v_secret = '' THEN
    RETURN NULL;
  END IF;
  EXECUTE 'SELECT net.http_post(url => $1, body => $2, params => $3, headers => $4, timeout_milliseconds => 5000)' INTO v_request
    USING v_url, jsonb_build_object('mode', p_mode), '{}'::jsonb,
      jsonb_build_object('Content-Type', 'application/json', 'Authorization', 'Bearer ' || v_secret);
  RETURN v_request;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_kick(text) FROM PUBLIC, anon, authenticated, service_role;
