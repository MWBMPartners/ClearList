-- Operational measures of live AI use: speed, success and corrections (docs/clearlist-v2/BRIEF.md §7, PLAN.md G11;
-- how to read them: docs/clearlist-v2/OPERATIONS.md, "AI measures").
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261218100100_inbox_queue_ledger and, before the report is run, 20261225100000_inbox_destinations.
-- Additive: one new table and two functions. No existing table, function or row changes.
--
-- Most figures are read from what the server already stores. The one thing it didn't keep is how Ask ClearList's requests
-- ended, how long they took and what was done with its proposals. clearlist_ai_measures keeps that and nothing else: a day,
-- a purpose, a model, codes and counts. No person, no task, no time of day and no content, so there is nothing in it for
-- account deletion or the export to take.

CREATE TABLE public.clearlist_ai_measures (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  day date NOT NULL DEFAULT ((now() AT TIME ZONE 'UTC')::date),
  purpose text NOT NULL CONSTRAINT clearlist_ai_measures_purpose_values CHECK (purpose IN ('assistant.command')),
  model text NOT NULL CONSTRAINT clearlist_ai_measures_model_format CHECK (model ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  -- 'request': one question that reserved a unit. The others: what was later done with a proposal.
  event text NOT NULL CONSTRAINT clearlist_ai_measures_event_values CHECK (event IN ('request', 'edited', 'approved', 'undone')),
  outcome text CONSTRAINT clearlist_ai_measures_outcome_code CHECK (outcome ~ '^[a-z][a-z0-9_]{0,39}$'),
  ms integer CONSTRAINT clearlist_ai_measures_ms_range CHECK (ms BETWEEN 0 AND 600000),
  second_reading boolean NOT NULL DEFAULT false,
  proposals smallint NOT NULL DEFAULT 0 CONSTRAINT clearlist_ai_measures_proposals_range CHECK (proposals BETWEEN 0 AND 8),
  CONSTRAINT clearlist_ai_measures_request CHECK ((event = 'request') = (outcome IS NOT NULL) AND (event = 'request') = (ms IS NOT NULL))
);
CREATE INDEX clearlist_ai_measures_day ON public.clearlist_ai_measures (day);

ALTER TABLE public.clearlist_ai_measures ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.clearlist_ai_measures FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, DELETE ON TABLE public.clearlist_ai_measures TO service_role;
CREATE POLICY "clearlist: active account" ON public.clearlist_ai_measures AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));
REVOKE ALL ON SEQUENCE public.clearlist_ai_measures_id_seq FROM PUBLIC, anon, authenticated;

-- One measure, from the assistant function. It never takes a person.
CREATE FUNCTION public.clearlist_ai_measure(p_purpose text, p_model text, p_event text, p_outcome text DEFAULT NULL,
  p_ms integer DEFAULT NULL, p_second boolean DEFAULT false, p_proposals integer DEFAULT 0)
RETURNS void
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
  INSERT INTO public.clearlist_ai_measures (purpose, model, event, outcome, ms, second_reading, proposals)
  VALUES (p_purpose, p_model, p_event, p_outcome, CASE WHEN p_ms IS NOT NULL THEN least(p_ms, 600000) END, COALESCE(p_second, false), COALESCE(p_proposals, 0));
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_measure(text, text, text, text, integer, boolean, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_measure(text, text, text, text, integer, boolean, integer) TO service_role;

-- The last p_days UTC days (1 to 400, today included), a row for each day, feature, purpose and model. Read only, totals
-- only. A null figure is one that can't be measured for that feature.
-- requests: assistant, questions that reserved a unit; inbox, items a model was called for; receipts and trips, scans and
-- generations. succeeded and success_share leave out those still open. failures: {reason code: requests}.
-- p50_ms and p95_ms: assistant, the whole request in the gateway; inbox, its standard calls added up (batch ones have no
-- meaningful time); receipts and trips, the time the function recorded. Costs are micro-USD, a running call at its most.
-- The correction figures are counted on the day of the request (inbox, trips) or of the act (assistant).
CREATE FUNCTION public.clearlist_ai_report(p_days integer DEFAULT 30)
RETURNS TABLE (day date, feature text, purpose text, model text,
  requests integer, succeeded integer, open integer, success_share numeric, failures jsonb, p50_ms integer, p95_ms integer,
  cost_micro_usd bigint, p50_cost_micro_usd bigint, p95_cost_micro_usd bigint, cost_per_success_micro_usd bigint,
  tokens_in bigint, tokens_out bigint, cache_read_tokens bigint, cache_write_tokens bigint, second_readings integer,
  suggested integer, accepted integer, corrected integer, edited integer, undone integer, dismissed integer, elsewhere integer)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
DECLARE
  v_day date;
  v_from timestamptz;
BEGIN
  IF p_days IS NULL OR p_days NOT BETWEEN 1 AND 400 THEN
    RAISE EXCEPTION 'Invalid AI report' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_day := (now() AT TIME ZONE 'UTC')::date - (p_days - 1);
  v_from := v_day::timestamp AT TIME ZONE 'UTC';
  RETURN QUERY
  -- The ledger's calls, added up by task.
  WITH calls AS (
    SELECT s.task_id,
      (array_agg(s.model ORDER BY s.id))[1] AS model,
      (min(s.at) AT TIME ZONE 'UTC')::date AS day,
      sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END)::bigint AS cost,
      sum(s.tokens_in)::bigint AS tokens_in, sum(s.tokens_out)::bigint AS tokens_out,
      sum(s.cache_read_tokens)::bigint AS cache_read, sum(s.cache_write_tokens)::bigint AS cache_write,
      count(DISTINCT s.model) > 1 AS second,
      CASE WHEN bool_and(s.mode = 'standard' AND s.state = 'done') THEN sum(extract(epoch FROM s.ended_at - s.at) * 1000) END AS ms
    FROM public.clearlist_ai_spend s
    WHERE s.at >= v_from AND s.task_id IS NOT NULL
    GROUP BY s.task_id
  -- Each inbox item a model was called for, and what the person then did with what it proposed.
  ), inbox AS (
    SELECT c.*, t.state,
      CASE WHEN t.state = 'released' THEN COALESCE(CASE WHEN i.status = 'failed' THEN i.last_error END, t.release_reason) END AS reason,
      COALESCE(a.suggested, false) AS suggested, COALESCE(a.accepted, false) AS accepted, COALESCE(a.undone, false) AS undone,
      COALESCE(a.dismissed, false) AS dismissed, COALESCE(a.elsewhere, false) AS elsewhere,
      EXISTS (SELECT 1 FROM public.inbox_events e WHERE e.import_id = i.id AND e.owner_id = i.owner_id AND e.event = 'action.corrected') AS edited
    FROM calls c
    JOIN public.clearlist_ai_tasks t ON t.id = c.task_id AND t.feature = 'inbox'
    LEFT JOIN public.inbox_imports i ON i.id = CASE WHEN t.unit_ref ~ '^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$' THEN t.unit_ref::uuid END
    LEFT JOIN LATERAL (
      SELECT true AS suggested,
        bool_or(x.state IN ('approved', 'applying', 'applied')) AS accepted,
        bool_or(x.state = 'undone') AS undone,
        bool_or(x.state = 'dismissed') AS dismissed,
        -- A trip was suggested (an earlier item's, or a shared one) and the person chose anything else.
        bool_or(x.kind = 'trip.add_plans' AND d.action_id IS NOT NULL AND s.ids IS NOT NULL
          AND NOT COALESCE(d.kind = 'trip' AND d.target_id::text = ANY (s.ids), false)) AS elsewhere
      FROM public.inbox_actions x
      LEFT JOIN public.inbox_destinations d ON d.action_id = x.id AND d.released_at IS NULL
      LEFT JOIN LATERAL (
        SELECT array_agg(lower(v.id)) AS ids FROM (
          SELECT x.match ->> 'reuse_trip_id' AS id
          UNION ALL
          SELECT m ->> 'id' FROM jsonb_array_elements(CASE WHEN jsonb_typeof(x.match -> 'candidates') = 'array' THEN x.match -> 'candidates' END) m
          WHERE m ->> 'kind' = 'shared_trip' AND m ->> 'matched' = 'true') v
        WHERE v.id IS NOT NULL
      ) s ON true
      WHERE x.import_id = i.id AND x.state <> 'superseded'
      HAVING count(*) > 0
    ) a ON true
  -- Receipt scans and trip generations have their own rows of use (kept 90 days), with no cost.
  ), used AS (
    SELECT (u.called_at AT TIME ZONE 'UTC')::date AS day, u.endpoint, COALESCE(u.model, 'none') AS model, u.latency_ms,
      u.input_tokens, u.output_tokens, COALESCE(u.error_code, '') = 'PENDING' AS pending, u.success, u.error_code,
      u.called_at > now() - interval '15 minutes' AS recent
    FROM public.clearlist_api_usage u
    WHERE u.called_at >= v_from AND u.endpoint IN ('parse-receipt', 'trip-ai-generation')
  -- One row for each thing counted. A column a source can't say is null.
  ), facts (day, feature, purpose, model, req, ok, open, reason, ms, cost, tokens_in, tokens_out, cache_read, cache_write, second,
      suggested, accepted, corrected, edited, undone, dismissed, elsewhere) AS (
    SELECT m.day, 'assistant', m.purpose, m.model,
      (m.event = 'request')::integer, (m.event = 'request' AND m.outcome IN ('answer', 'draft', 'clarification', 'action_proposals'))::integer, 0,
      CASE WHEN m.outcome NOT IN ('answer', 'draft', 'clarification', 'action_proposals') THEN m.outcome END,
      m.ms::numeric, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint, NULL::bigint, m.second_reading::integer,
      m.proposals::integer, (m.event = 'approved')::integer, NULL::integer, (m.event = 'edited')::integer, (m.event = 'undone')::integer,
      NULL::integer, NULL::integer
    FROM public.clearlist_ai_measures m WHERE m.day >= v_day
    UNION ALL
    SELECT c.day, 'assistant', 'assistant.command', c.model, 0, 0, 0, NULL, NULL, c.cost, c.tokens_in, c.tokens_out, c.cache_read, c.cache_write, NULL,
      NULL, NULL, NULL, NULL, NULL, NULL, NULL
    FROM calls c JOIN public.clearlist_ai_tasks t ON t.id = c.task_id AND t.feature = 'assistant'
    UNION ALL
    SELECT x.day, 'inbox', 'inbox', x.model, 1, (x.state = 'settled')::integer, (x.state = 'reserved')::integer, x.reason, x.ms, x.cost,
      x.tokens_in, x.tokens_out, x.cache_read, x.cache_write, x.second::integer,
      x.suggested::integer, x.accepted::integer, (x.edited OR x.undone OR x.dismissed OR x.elsewhere)::integer, x.edited::integer,
      x.undone::integer, x.dismissed::integer, x.elsewhere::integer
    FROM inbox x
    UNION ALL
    SELECT u.day, CASE u.endpoint WHEN 'parse-receipt' THEN 'receipts' ELSE 'trips' END, u.endpoint, u.model,
      1, (u.success AND NOT u.pending)::integer, (u.pending AND u.recent)::integer,
      CASE WHEN u.pending THEN CASE WHEN NOT u.recent THEN 'unfinished' END WHEN NOT u.success THEN COALESCE(lower(u.error_code), 'failed') END,
      u.latency_ms::numeric, NULL, u.input_tokens::bigint, u.output_tokens::bigint, NULL, NULL, NULL,
      NULL, NULL, NULL, NULL, NULL, NULL, NULL
    FROM used u
    UNION ALL
    SELECT (r.created_at AT TIME ZONE 'UTC')::date, 'trips', 'trip-ai-generation', COALESCE(r.model, 'none'), 0, 0, 0, NULL, NULL, NULL,
      NULL, NULL, NULL, NULL, NULL,
      1, (g.status = 'accepted')::integer, (g.status = 'discarded' OR g.revision > 1)::integer, (g.revision > 1)::integer, NULL,
      (g.status = 'discarded')::integer, NULL
    FROM public.trip_ai_suggestions g JOIN public.trip_ai_runs r ON r.id = g.run_id
    WHERE r.created_at >= v_from AND g.status <> 'superseded'
  ), reasons AS (
    SELECT q.day, q.feature, q.purpose, q.model, jsonb_object_agg(q.reason, q.n) AS failures
    FROM (SELECT f.day, f.feature, f.purpose, f.model, f.reason, count(*) AS n FROM facts f WHERE f.reason IS NOT NULL GROUP BY 1, 2, 3, 4, 5) q
    GROUP BY 1, 2, 3, 4
  ), totals AS (
    SELECT f.day, f.feature, f.purpose, f.model,
      sum(f.req)::integer AS requests, sum(f.ok)::integer AS succeeded, sum(f.open)::integer AS open,
      percentile_cont(0.5) WITHIN GROUP (ORDER BY f.ms) AS p50_ms, percentile_cont(0.95) WITHIN GROUP (ORDER BY f.ms) AS p95_ms,
      sum(f.cost) AS cost, percentile_cont(0.5) WITHIN GROUP (ORDER BY f.cost) AS p50_cost,
      percentile_cont(0.95) WITHIN GROUP (ORDER BY f.cost) AS p95_cost,
      sum(f.tokens_in) AS tokens_in, sum(f.tokens_out) AS tokens_out, sum(f.cache_read) AS cache_read, sum(f.cache_write) AS cache_write,
      sum(f.second) AS second, sum(f.suggested) AS suggested, sum(f.accepted) AS accepted, sum(f.corrected) AS corrected,
      sum(f.edited) AS edited, sum(f.undone) AS undone, sum(f.dismissed) AS dismissed, sum(f.elsewhere) AS elsewhere
    FROM facts f GROUP BY 1, 2, 3, 4
  )
  SELECT t.day, t.feature, t.purpose, t.model, t.requests, t.succeeded, t.open,
    round(t.succeeded::numeric / nullif(t.requests - t.open, 0), 4), COALESCE(r.failures, '{}'::jsonb),
    round(t.p50_ms)::integer, round(t.p95_ms)::integer, t.cost::bigint, round(t.p50_cost)::bigint, round(t.p95_cost)::bigint,
    round(t.cost / nullif(t.succeeded, 0))::bigint,
    t.tokens_in::bigint, t.tokens_out::bigint, t.cache_read::bigint, t.cache_write::bigint, t.second::integer,
    t.suggested::integer, t.accepted::integer, t.corrected::integer, t.edited::integer, t.undone::integer, t.dismissed::integer,
    t.elsewhere::integer
  FROM totals t
  LEFT JOIN reasons r ON (r.day, r.feature, r.purpose, r.model) = (t.day, t.feature, t.purpose, t.model)
  ORDER BY t.day, t.feature, t.purpose, t.model;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_report(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_ai_report(integer) TO service_role;
