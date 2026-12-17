-- Smart Inbox, Part 1: operations, retention, export and notification
-- preferences (docs/universal-inbox/BRIEF.md §1 "Settings" and §5 "Security"
-- and "Operations"; PLAN.md §3, §4 and §5; batch S2-12).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core, 20261218100100_inbox_queue_ledger,
-- 20261218100200_inbox_device_rpcs, 20261218100300_inbox_worker,
-- 20261218110000_inbox_rules and 20261218110100_inbox_reconcile. Every
-- function here that reads a table of a later file than the core is
-- PL/pgSQL, so the file still applies where a test leaves one of them out.
--
-- What it adds:
-- - kill switches. Global AI: clearlist_inbox_ops.breaker_open and the 'ai'
--   flag (clearlist_ai_call_begin refuses every model call). Automatic
--   filing: the 'auto_file' flag. Channels: 'channel:<channel>' (the submit
--   core refuses new items). New here: 'pause:<domain>' flags (on: that
--   import domain is never filed automatically) and 'notify:digest' and
--   'notify:urgent' (off: no notification candidates). The trigger
--   inbox_actions_auto_file_gate holds any automatic approval written under a
--   worker's lease while the 'auto_file' flag is off for the owner, the
--   owner hasn't opted in, or the import's domain is paused: the action is
--   stored as a proposal instead, so the worker's own status follows (it
--   reads the states inbox_worker_write returns). The operator flips switches
--   with inbox_set_flag and inbox_set_breaker (logged in
--   clearlist_inbox_ops_log) and can pull back approvals no device has
--   claimed yet with inbox_recall_auto_approved;
-- - the internal dashboard (service role only): inbox_queue_health,
--   inbox_cost_daily, inbox_cost_summary and inbox_ops_alerts;
-- - inbox_requeue_dead: an operator sends dead-lettered jobs back to the
--   queue, with an 'operator' event on each import;
-- - retention (pg_cron hourly, clearlist-inbox-retention): holds past their
--   limit end; stored originals are deleted retention_days (0, 30 or 90; 30
--   when unset) after their import ended; old events, notification records,
--   finished jobs and batches are pruned. Every step is idempotent. Storage
--   objects can't be removed from SQL (the bytes live behind the Storage API),
--   so the purge marks the attachment deleted at once (no signed URL, no
--   upload, no sidecar text from then on) and QUEUES its object in
--   inbox_storage_purge; the worker drains the queue through the Storage API
--   (inbox_purge_claim, remove, inbox_purge_done;
--   supabase/functions/_shared/inbox/purge.ts). Objects in inbox-private that
--   no live attachment names are queued too ('orphan');
-- - export (UK GDPR access): inbox_export for the signed-in user and its
--   service twin inbox_export_for, which inbox-api's "export" operation calls
--   to add a signed link to each retained original;
-- - notification preferences: inbox_notify_prefs (the digest's local time
--   and time zone; the on/off switches stay in inbox_settings) and the RPCs
--   inbox_get_notify_prefs and inbox_set_notify_prefs; the candidates S2-13
--   sends (inbox_notify_candidates: digests grouped with low-value items
--   suppressed, and urgent exceptions) and its send record
--   (inbox_notify_record, in inbox_notifications).
--
-- Access (PLAN.md §2): RLS is on everywhere with the restrictive "active
-- account" policy. Owners read their own notification preferences and send
-- records; nobody but the service role reads the purge queue or the ops log.
-- Every function is a SECURITY DEFINER with an empty search_path, executable
-- by exactly one role (the internal clearlist_inbox_* helpers by nobody).
-- Refusals raise with HINT = the error code, as in 20261218100200.
--
-- Step A. Non-destructive: four new tables, six new flag rows (all 'off'),
-- three indexes on inbox tables, one trigger on inbox_actions (it only ever
-- turns an automatic approval written under a lease into a proposal), new
-- functions and one cron job where pg_cron exists. No existing row, policy,
-- grant or function changes.

-- ── Indexes on the inbox tables ────────────────────────────────────────────

-- Originals still stored, for the retention purge.
CREATE INDEX inbox_attachments_live ON public.inbox_attachments (import_id) WHERE deleted_at IS NULL;
-- Old events, for the prune.
CREATE INDEX inbox_events_created ON public.inbox_events (created_at);
-- Proposals waiting on a person, for the urgent candidates.
CREATE INDEX inbox_actions_proposed ON public.inbox_actions (updated_at) WHERE state = 'proposed';

-- ── Switches ────────────────────────────────────────────────────────────────

-- 'pause:<domain>' on: imports of that domain (inbox_imports.domain) are
-- never filed automatically (review only); any domain may be paused, a
-- missing key is not paused. 'notify:digest' and 'notify:urgent': the
-- notification candidates (off until the owner starts S2-13's sends).
INSERT INTO public.clearlist_inbox_flags (key) VALUES
  ('pause:booking'), ('pause:receipt'), ('pause:recipe'), ('pause:link'), ('notify:digest'), ('notify:urgent')
ON CONFLICT (key) DO NOTHING;

-- What an operator did with the switches and the queue: never a user's
-- content (keys, states, counts and short codes only). actor names the
-- operator; reason is a short code.
CREATE TABLE public.clearlist_inbox_ops_log (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  at timestamptz NOT NULL DEFAULT now(),
  actor text NOT NULL CONSTRAINT clearlist_inbox_ops_log_actor_text
    CHECK (char_length(actor) BETWEEN 1 AND 100 AND actor !~ '[\u0001-\u001f\u007f-\u009f]'),
  action text NOT NULL CONSTRAINT clearlist_inbox_ops_log_action_format
    CHECK (char_length(action) <= 64 AND action ~ '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){0,3}$'),
  reason text CONSTRAINT clearlist_inbox_ops_log_reason_code CHECK (reason ~ '^[a-z][a-z0-9_]{0,39}$'),
  detail jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT clearlist_inbox_ops_log_detail_shape
    CHECK (jsonb_typeof(detail) = 'object' AND octet_length(detail::text) <= 4096)
);
CREATE INDEX clearlist_inbox_ops_log_at ON public.clearlist_inbox_ops_log (at);

-- ── Notification preferences and the send record ────────────────────────────

-- When the daily digest goes out: digest_time in time_zone (an IANA name;
-- null follows the device, the zone of the owner's latest capture, else
-- Europe/London). Whether the digest and urgent alerts are on stays in
-- inbox_settings (digest, urgent_alerts), so inbox_set_settings keeps working.
CREATE TABLE public.inbox_notify_prefs (
  owner_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  digest_time time NOT NULL DEFAULT '08:00' CONSTRAINT inbox_notify_prefs_digest_time_minute CHECK (extract(second FROM digest_time) = 0),
  time_zone text CONSTRAINT inbox_notify_prefs_time_zone_format
    CHECK (char_length(time_zone) BETWEEN 1 AND 64 AND time_zone ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE TRIGGER inbox_notify_prefs_updated_at BEFORE UPDATE ON public.inbox_notify_prefs
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();
CREATE TRIGGER inbox_notify_prefs_keep_owner BEFORE UPDATE OF owner_id ON public.inbox_notify_prefs
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner();

-- One notification S2-13 sent (or is sending): a digest for the owner's
-- local day, or an urgent alert about one action for one reason. Recording
-- it first is the claim, so a digest goes once a day and an alert once.
-- action_id and import_id are provenance only (no foreign key): the record
-- goes with the account and is pruned after 90 days.
CREATE TABLE public.inbox_notifications (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  kind text NOT NULL CONSTRAINT inbox_notifications_kind_values CHECK (kind IN ('digest', 'urgent')),
  digest_day date,
  action_id uuid,
  import_id uuid,
  reason text CONSTRAINT inbox_notifications_reason_code CHECK (reason ~ '^[a-z][a-z0-9_]{0,39}$'),
  items integer NOT NULL DEFAULT 0 CONSTRAINT inbox_notifications_items_range CHECK (items BETWEEN 0 AND 100000),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_notifications_digest CHECK ((kind = 'digest') = (digest_day IS NOT NULL)),
  CONSTRAINT inbox_notifications_urgent CHECK ((kind = 'urgent') = (action_id IS NOT NULL AND import_id IS NOT NULL AND reason IS NOT NULL))
);
CREATE UNIQUE INDEX inbox_notifications_digest_day ON public.inbox_notifications (owner_id, digest_day) WHERE kind = 'digest';
CREATE UNIQUE INDEX inbox_notifications_urgent_action ON public.inbox_notifications (action_id, reason) WHERE kind = 'urgent';
CREATE INDEX inbox_notifications_owner ON public.inbox_notifications (owner_id, created_at);
CREATE INDEX inbox_notifications_import ON public.inbox_notifications (import_id) WHERE import_id IS NOT NULL;
CREATE TRIGGER inbox_notifications_keep_owner BEFORE UPDATE OF owner_id ON public.inbox_notifications
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner();

-- ── The storage purge queue ─────────────────────────────────────────────────

-- An object in inbox-private waiting to be removed through the Storage API:
-- an original past retention ('retention') or an object no live attachment
-- names ('orphan'). The worker claims a batch (claimed_at; a claim older than
-- 10 minutes is taken again), removes the objects, then reports them done,
-- which deletes the rows. attachment_id is provenance only. The row goes with
-- the account (delete-account removes the account's whole prefix anyway).
CREATE TABLE public.inbox_storage_purge (
  object_path text PRIMARY KEY,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  attachment_id uuid,
  reason text NOT NULL CONSTRAINT inbox_storage_purge_reason_values CHECK (reason IN ('retention', 'orphan')),
  queued_at timestamptz NOT NULL DEFAULT now(),
  claimed_at timestamptz,
  attempts integer NOT NULL DEFAULT 0 CONSTRAINT inbox_storage_purge_attempts_range CHECK (attempts BETWEEN 0 AND 1000000),
  CONSTRAINT inbox_storage_purge_path CHECK (char_length(object_path) BETWEEN 38 AND 1024 AND starts_with(object_path, owner_id::text || '/')
    AND object_path !~ '[\u0001-\u001f\u007f]')
);
CREATE INDEX inbox_storage_purge_queued ON public.inbox_storage_purge (queued_at);
CREATE INDEX inbox_storage_purge_owner ON public.inbox_storage_purge (owner_id);

-- ── Row-level security and grants ───────────────────────────────────────────

-- As 20261218100000: take back Supabase's default grants, then grant exactly
-- what is needed. Owners read their notification preferences and records.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_inbox_ops_log', 'inbox_notify_prefs', 'inbox_notifications', 'inbox_storage_purge'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
  FOREACH tab IN ARRAY ARRAY['inbox_notify_prefs', 'inbox_notifications'] LOOP
    EXECUTE format('GRANT SELECT ON TABLE public.%I TO authenticated', tab);
    EXECUTE format('CREATE POLICY "%s: owner read" ON public.%I FOR SELECT TO authenticated USING (owner_id = (SELECT auth.uid()))', tab, tab);
  END LOOP;
END $$;
REVOKE ALL ON SEQUENCE public.clearlist_inbox_ops_log_id_seq, public.inbox_notifications_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.clearlist_inbox_ops_log_id_seq, public.inbox_notifications_id_seq TO service_role;

-- ── Internal helpers (no client or service EXECUTE) ─────────────────────────

-- Whether p_zone is a time zone the database knows.
CREATE FUNCTION public.clearlist_inbox_zone_ok(p_zone text)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT p_zone IS NOT NULL AND char_length(p_zone) <= 64 AND EXISTS (SELECT 1 FROM pg_catalog.pg_timezone_names z WHERE z.name = p_zone);
$$;

-- The zone p_owner's notifications are timed in: the one they set, else the
-- zone their latest capture came from, else Europe/London; and where it came
-- from ('set', 'device', 'default').
CREATE FUNCTION public.clearlist_inbox_notify_zone(p_owner uuid, OUT zone text, OUT source text)
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
BEGIN
  SELECT p.time_zone INTO zone FROM public.inbox_notify_prefs p WHERE p.owner_id = p_owner;
  IF public.clearlist_inbox_zone_ok(zone) THEN
    source := 'set';
    RETURN;
  END IF;
  SELECT i.source ->> 'time_zone' INTO zone FROM public.inbox_imports i
  WHERE i.owner_id = p_owner AND jsonb_typeof(i.source -> 'time_zone') = 'string' ORDER BY i.created_at DESC, i.id DESC LIMIT 1;
  IF public.clearlist_inbox_zone_ok(zone) THEN
    source := 'device';
    RETURN;
  END IF;
  zone := 'Europe/London';
  source := 'default';
END;
$$;

-- p_owner's notification preferences as the apps read them, at p_now:
-- {digest, digest_time "HH:MM", time_zone, time_zone_source, urgent_alerts,
-- next_digest_at (null while the digest is off)}.
CREATE FUNCTION public.clearlist_inbox_notify_json(p_owner uuid, p_now timestamptz)
RETURNS json
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_digest boolean;
  v_urgent boolean;
  v_time time;
  z record;
  v_local timestamp;
  v_next timestamptz;
BEGIN
  SELECT COALESCE(s.digest, false), COALESCE(s.urgent_alerts, true) INTO v_digest, v_urgent
  FROM (SELECT 1) x LEFT JOIN public.inbox_settings s ON s.owner_id = p_owner;
  v_time := COALESCE((SELECT p.digest_time FROM public.inbox_notify_prefs p WHERE p.owner_id = p_owner), '08:00'::time);
  SELECT * INTO z FROM public.clearlist_inbox_notify_zone(p_owner);
  IF v_digest THEN
    v_local := p_now AT TIME ZONE z.zone;
    v_next := (v_local::date + v_time) AT TIME ZONE z.zone;
    IF v_next <= p_now THEN
      v_next := (v_local::date + 1 + v_time) AT TIME ZONE z.zone;
    END IF;
  END IF;
  RETURN json_build_object('digest', v_digest, 'digest_time', to_char(v_time, 'HH24:MI'), 'time_zone', z.zone,
    'time_zone_source', z.source, 'urgent_alerts', v_urgent, 'next_digest_at', public.clearlist_utc_z(v_next));
END;
$$;

-- A payload date or instant as a date, or null when it isn't one.
CREATE FUNCTION public.clearlist_inbox_day_of(p_value jsonb)
RETURNS date
LANGUAGE plpgsql IMMUTABLE SET search_path = '' AS $$
DECLARE
  v text;
BEGIN
  IF jsonb_typeof(p_value) IS DISTINCT FROM 'string' THEN
    RETURN NULL;
  END IF;
  v := p_value #>> '{}';
  IF v ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' THEN
    RETURN v::date;
  ELSIF v ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T' THEN
    RETURN (v::timestamptz AT TIME ZONE 'UTC')::date;
  END IF;
  RETURN NULL;
EXCEPTION WHEN OTHERS THEN
  RETURN NULL;
END;
$$;

-- The days proposal p_action touches: a new plan's start and end, an
-- updated plan's dates before and after, a cancelled plan's dates as the
-- booking's latest version holds them. Empty when none is known.
CREATE FUNCTION public.clearlist_inbox_action_days(p_action public.inbox_actions)
RETURNS date[]
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_days date[] := '{}';
  v_snapshot jsonb;
BEGIN
  IF p_action.kind = 'trip.add_plans' THEN
    SELECT COALESCE(array_agg(d) FILTER (WHERE d IS NOT NULL), '{}') INTO v_days
    FROM jsonb_array_elements(CASE WHEN jsonb_typeof(p_action.payload -> 'plans') = 'array' THEN p_action.payload -> 'plans' ELSE '[]' END) p
    CROSS JOIN LATERAL unnest(ARRAY[public.clearlist_inbox_day_of(p -> 'starts_at'), public.clearlist_inbox_day_of(p -> 'start_date'),
                                    public.clearlist_inbox_day_of(p -> 'ends_at'), public.clearlist_inbox_day_of(p -> 'end_date')]) d;
  ELSIF p_action.kind = 'trip.update_plans' THEN
    SELECT COALESCE(array_agg(d) FILTER (WHERE d IS NOT NULL), '{}') INTO v_days
    FROM jsonb_array_elements(CASE WHEN jsonb_typeof(p_action.payload -> 'plans') = 'array' THEN p_action.payload -> 'plans' ELSE '[]' END) p
    CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(p -> 'changes') = 'array' THEN p -> 'changes' ELSE '[]' END) c
    CROSS JOIN LATERAL unnest(ARRAY[public.clearlist_inbox_day_of(c -> 'from'), public.clearlist_inbox_day_of(c -> 'to')]) d
    WHERE c ->> 'field' IN ('starts_at', 'ends_at', 'start_date', 'end_date');
  ELSIF p_action.kind = 'trip.cancel_plans' THEN
    SELECT v.snapshot INTO v_snapshot FROM public.inbox_entity_versions l
    JOIN public.inbox_entities e ON e.id = l.entity_id AND e.owner_id = l.owner_id
    JOIN public.inbox_entity_versions v ON v.entity_id = e.id AND v.version = e.version
    WHERE l.import_id = p_action.import_id AND l.owner_id = p_action.owner_id;
    SELECT COALESCE(array_agg(d) FILTER (WHERE d IS NOT NULL), '{}') INTO v_days
    FROM jsonb_array_elements(CASE WHEN jsonb_typeof(v_snapshot -> 'legs') = 'array' THEN v_snapshot -> 'legs' ELSE '[]' END) leg
    CROSS JOIN LATERAL unnest(ARRAY[public.clearlist_inbox_day_of(leg -> 'starts_at'), public.clearlist_inbox_day_of(leg -> 'start_date'),
                                    public.clearlist_inbox_day_of(leg -> 'ends_at'), public.clearlist_inbox_day_of(leg -> 'end_date')]) d
    WHERE lower(leg ->> 'plan') IN (SELECT lower(x ->> 'id') FROM jsonb_array_elements(
      CASE WHEN jsonb_typeof(p_action.payload -> 'plans') = 'array' THEN p_action.payload -> 'plans' ELSE '[]' END) x);
  END IF;
  RETURN v_days;
END;
$$;

-- Why proposal p_action is worth an alert now, or null (S2-13's urgent
-- exceptions): 'cancellation' (a booking cancelled, always for review),
-- 'schedule_change' (an update that moves a plan's time or date) or
-- 'time_conflict' (a booking whose dates conflict with what it matched,
-- match.conflicts 'date_mismatch', or a check that put 'time_conflict' in
-- match.policy_reasons, as S2-05's overlap check may). Strongest first.
CREATE FUNCTION public.clearlist_inbox_urgent_reason(p_action public.inbox_actions)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN p_action.kind = 'trip.cancel_plans' THEN 'cancellation'
    WHEN p_action.kind = 'trip.update_plans' AND EXISTS (
      SELECT 1 FROM jsonb_array_elements(CASE WHEN jsonb_typeof(p_action.payload -> 'plans') = 'array' THEN p_action.payload -> 'plans' ELSE '[]' END) p
      CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(p -> 'changes') = 'array' THEN p -> 'changes' ELSE '[]' END) c
      WHERE c ->> 'field' IN ('starts_at', 'ends_at', 'start_date', 'end_date')) THEN 'schedule_change'
    WHEN p_action.kind IN ('trip.add_plans', 'trip.update_plans')
      AND ((jsonb_typeof(p_action.match -> 'conflicts') = 'array' AND p_action.match -> 'conflicts' ? 'date_mismatch')
        OR (jsonb_typeof(p_action.match -> 'policy_reasons') = 'array' AND p_action.match -> 'policy_reasons' ? 'time_conflict')) THEN 'time_conflict'
  END;
$$;

-- Writes one line of the operator's log.
CREATE FUNCTION public.clearlist_inbox_ops_note(p_actor text, p_action text, p_reason text, p_detail jsonb)
RETURNS void
LANGUAGE sql VOLATILE SET search_path = '' AS $$
  INSERT INTO public.clearlist_inbox_ops_log (actor, action, reason, detail) VALUES (p_actor, p_action, p_reason, COALESCE(p_detail, '{}'::jsonb));
$$;

-- Whether p_actor names an operator as the log keeps it, and p_reason is a short code or null.
CREATE FUNCTION public.clearlist_inbox_operator_ok(p_actor text, p_reason text)
RETURNS boolean
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT p_actor IS NOT NULL AND char_length(p_actor) BETWEEN 1 AND 100 AND p_actor !~ '[\u0001-\u001f\u007f-\u009f]'
    AND (p_reason IS NULL OR p_reason ~ '^[a-z][a-z0-9_]{0,39}$');
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_inbox_zone_ok(text)', 'clearlist_inbox_notify_zone(uuid)',
    'clearlist_inbox_notify_json(uuid,timestamptz)', 'clearlist_inbox_day_of(jsonb)', 'clearlist_inbox_action_days(public.inbox_actions)',
    'clearlist_inbox_urgent_reason(public.inbox_actions)', 'clearlist_inbox_ops_note(text,text,text,jsonb)',
    'clearlist_inbox_operator_ok(text,text)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── Kill switches ───────────────────────────────────────────────────────────

-- The backstop under the policy step's own gates (policy.ts): an action
-- written as an automatic approval (state approved, policy auto) while a
-- worker holds a lease on its import is stored as a proposal for review when
-- the operator's 'auto_file' flag is off for the owner, the owner hasn't
-- opted in (inbox_settings.smart_filing and auto_file), or the import's
-- domain is paused ('pause:<domain>'). The code (auto_file_off,
-- not_opted_in, domain_paused) is added to match.policy_reasons. The owner's
-- own decisions are never touched, and neither is a write outside a lease.
CREATE FUNCTION public.inbox_hold_auto_file()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE
  v_domain text;
  v_reason text;
  v_reasons jsonb;
BEGIN
  IF auth.uid() IS NOT DISTINCT FROM NEW.owner_id THEN
    RETURN NEW;
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.inbox_jobs j WHERE j.import_id = NEW.import_id AND j.state = 'leased') THEN
    RETURN NEW;
  END IF;
  SELECT i.domain INTO v_domain FROM public.inbox_imports i WHERE i.id = NEW.import_id;
  IF NOT public.inbox_flag_on('auto_file', NEW.owner_id) THEN
    v_reason := 'auto_file_off';
  ELSIF NOT COALESCE((SELECT s.smart_filing AND s.auto_file FROM public.inbox_settings s WHERE s.owner_id = NEW.owner_id), false) THEN
    v_reason := 'not_opted_in';
  ELSIF v_domain IS NOT NULL AND public.inbox_flag_on('pause:' || v_domain, NEW.owner_id) THEN
    v_reason := 'domain_paused';
  END IF;
  IF v_reason IS NULL THEN
    RETURN NEW;
  END IF;
  NEW.state := 'proposed';
  NEW.policy := 'review';
  v_reasons := CASE WHEN jsonb_typeof(NEW.match -> 'policy_reasons') = 'array' THEN NEW.match -> 'policy_reasons' ELSE '[]'::jsonb END;
  IF NOT v_reasons ? v_reason AND octet_length(NEW.match::text) < 16000 THEN
    NEW.match := jsonb_set(NEW.match, '{policy_reasons}', v_reasons || to_jsonb(v_reason));
  END IF;
  RETURN NEW;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls it directly.
REVOKE ALL ON FUNCTION public.inbox_hold_auto_file() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_actions_auto_file_gate BEFORE INSERT OR UPDATE OF state, policy ON public.inbox_actions
  FOR EACH ROW WHEN (NEW.state = 'approved' AND NEW.policy = 'auto') EXECUTE FUNCTION public.inbox_hold_auto_file();

-- Sets flag p_key to p_state ('off', 'beta' or 'on'), creating it if needed,
-- and logs it. p_actor names the operator; p_reason is a short code or
-- null. Returns {key, from, to, changed}; from is null for a new key.
CREATE FUNCTION public.inbox_set_flag(p_key text, p_state text, p_actor text, p_reason text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_from text;
BEGIN
  IF p_key IS NULL OR char_length(p_key) > 64 OR p_key !~ '^[a-z][a-z0-9_]*(:[a-z][a-z0-9_]*)?$'
     OR p_state IS NULL OR p_state NOT IN ('off', 'beta', 'on') OR NOT public.clearlist_inbox_operator_ok(p_actor, p_reason) THEN
    RAISE EXCEPTION 'Invalid inbox flag change' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT f.state INTO v_from FROM public.clearlist_inbox_flags f WHERE f.key = p_key FOR UPDATE;
  IF v_from IS NOT DISTINCT FROM p_state THEN
    RETURN jsonb_build_object('key', p_key, 'from', v_from, 'to', p_state, 'changed', false);
  END IF;
  INSERT INTO public.clearlist_inbox_flags (key, state) VALUES (p_key, p_state)
  ON CONFLICT (key) DO UPDATE SET state = EXCLUDED.state;
  PERFORM public.clearlist_inbox_ops_note(p_actor, 'flag.set', p_reason, jsonb_build_object('key', p_key, 'from', v_from, 'to', p_state));
  RETURN jsonb_build_object('key', p_key, 'from', v_from, 'to', p_state, 'changed', true);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_set_flag(text, text, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_set_flag(text, text, text, text) TO service_role;

-- Opens (p_open true: no model call starts, deterministic work goes on) or
-- closes the AI circuit breaker, and logs it. p_reason is kept as
-- breaker_reason while it is open. Returns {open, reason, changed_at,
-- changed}.
CREATE FUNCTION public.inbox_set_breaker(p_open boolean, p_actor text, p_reason text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_changed boolean;
BEGIN
  IF p_open IS NULL OR NOT public.clearlist_inbox_operator_ok(p_actor, p_reason) THEN
    RAISE EXCEPTION 'Invalid breaker change' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id FOR UPDATE;
  v_changed := v_ops.breaker_open IS DISTINCT FROM p_open;
  IF v_changed OR (p_open AND v_ops.breaker_reason IS DISTINCT FROM p_reason) THEN
    UPDATE public.clearlist_inbox_ops o SET breaker_open = p_open, breaker_reason = CASE WHEN p_open THEN p_reason END,
      breaker_changed_at = CASE WHEN v_changed THEN now() ELSE o.breaker_changed_at END
    WHERE o.id RETURNING * INTO v_ops;
    PERFORM public.clearlist_inbox_ops_note(p_actor, CASE WHEN p_open THEN 'breaker.opened' ELSE 'breaker.closed' END, p_reason, '{}'::jsonb);
  END IF;
  RETURN jsonb_build_object('open', v_ops.breaker_open, 'reason', v_ops.breaker_reason, 'changed_at', v_ops.breaker_changed_at, 'changed', v_changed);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_set_breaker(boolean, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_set_breaker(boolean, text, text) TO service_role;

-- Pulls automatic approvals back to review before a device applies them:
-- every approved action with policy auto (of imports in domain p_domain, or
-- all), at most 1,000 a call, becomes a proposal (policy review, version + 1,
-- 'recalled' in match.policy_reasons) with an 'operator' event, and its
-- import's status follows. Actions a device has claimed ('applying') or
-- applied are left alone: the person can undo those. Logged. Returns
-- {recalled, more}.
CREATE FUNCTION public.inbox_recall_auto_approved(p_actor text, p_reason text DEFAULT NULL, p_domain text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_row record;
  v_action public.inbox_actions%ROWTYPE;
  v_n integer := 0;
BEGIN
  IF NOT public.clearlist_inbox_operator_ok(p_actor, p_reason) OR p_domain !~ '^[a-z][a-z0-9_]{0,39}$' THEN
    RAISE EXCEPTION 'Invalid recall' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  FOR v_row IN SELECT a.id, a.import_id FROM public.inbox_actions a JOIN public.inbox_imports i ON i.id = a.import_id
               WHERE a.state = 'approved' AND a.policy = 'auto' AND (p_domain IS NULL OR i.domain = p_domain)
               ORDER BY a.updated_at, a.id LIMIT 1001 LOOP
    IF v_n = 1000 THEN
      PERFORM public.clearlist_inbox_ops_note(p_actor, 'actions.recalled', p_reason, jsonb_build_object('domain', p_domain, 'recalled', v_n));
      RETURN jsonb_build_object('recalled', v_n, 'more', true);
    END IF;
    PERFORM 1 FROM public.inbox_imports i WHERE i.id = v_row.import_id FOR UPDATE;
    UPDATE public.inbox_actions a SET state = 'proposed', policy = 'review', version = a.version + 1,
      match = CASE WHEN octet_length(a.match::text) < 16000
                   THEN jsonb_set(a.match, '{policy_reasons}',
                          CASE WHEN jsonb_typeof(a.match -> 'policy_reasons') = 'array' THEN a.match -> 'policy_reasons' ELSE '[]'::jsonb END
                          || '"recalled"'::jsonb)
                   ELSE a.match END
    WHERE a.id = v_row.id AND a.state = 'approved' AND a.policy = 'auto' RETURNING * INTO v_action;
    IF FOUND THEN
      PERFORM public.inbox_record_event(v_action.owner_id, v_action.import_id, 'operator', 'action.recalled',
        jsonb_build_object('action_id', v_action.id, 'version', v_action.version));
      PERFORM public.inbox_refresh_import(v_action.import_id);
      v_n := v_n + 1;
    END IF;
  END LOOP;
  PERFORM public.clearlist_inbox_ops_note(p_actor, 'actions.recalled', p_reason, jsonb_build_object('domain', p_domain, 'recalled', v_n));
  RETURN jsonb_build_object('recalled', v_n, 'more', false);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_recall_auto_approved(text, text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_recall_auto_approved(text, text, text) TO service_role;

-- ── The internal dashboard (service role) ───────────────────────────────────

-- The queue's depth by lane and state: jobs, those ready to run now, pending
-- ones that already failed once (retrying), leases past their end (the
-- sweep requeues them within a minute), and the oldest (pending and leased:
-- since it was queued; done and dead: since it ended) with its age.
CREATE FUNCTION public.inbox_queue_health()
RETURNS TABLE (lane text, state text, jobs integer, ready integer, retrying integer, lease_expired integer, oldest_at timestamptz,
  oldest_age_s integer)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
BEGIN
  RETURN QUERY
  SELECT j.lane, j.state, count(*)::integer,
    (count(*) FILTER (WHERE j.state = 'pending' AND j.run_after <= now()))::integer,
    (count(*) FILTER (WHERE j.state = 'pending' AND j.attempts > 0))::integer,
    (count(*) FILTER (WHERE j.state = 'leased' AND j.leased_until < now()))::integer,
    min(CASE WHEN j.state IN ('pending', 'leased') THEN j.created_at ELSE j.updated_at END),
    floor(extract(epoch FROM now() - min(CASE WHEN j.state IN ('pending', 'leased') THEN j.created_at ELSE j.updated_at END)))::integer
  FROM public.inbox_jobs j
  GROUP BY j.lane, j.state
  ORDER BY j.lane, array_position(ARRAY['pending', 'leased', 'dead', 'done'], j.state);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_queue_health() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_queue_health() TO service_role;

-- AI spend of the last p_days UTC days (1 to 400; today included) by day,
-- model, lane and mode (standard or batch): calls, the ones still running,
-- tokens, and what they cost (a running call at its maximum), in micro-USD
-- and in pence at the operator's rate.
CREATE FUNCTION public.inbox_cost_daily(p_days integer DEFAULT 30)
RETURNS TABLE (day date, model text, lane text, mode text, calls integer, pending integer, tokens_in bigint, tokens_out bigint,
  cache_read_tokens bigint, cache_write_tokens bigint, cost_micro_usd bigint, cost_pence numeric)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
DECLARE
  v_rate numeric := (SELECT o.usd_per_gbp FROM public.clearlist_inbox_ops o WHERE o.id);
  v_from timestamptz;
BEGIN
  IF p_days IS NULL OR p_days NOT BETWEEN 1 AND 400 THEN
    RAISE EXCEPTION 'Invalid cost report' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_from := (date_trunc('day', now() AT TIME ZONE 'UTC') - make_interval(days => p_days - 1)) AT TIME ZONE 'UTC';
  RETURN QUERY
  SELECT (s.at AT TIME ZONE 'UTC')::date, s.model, COALESCE(t.lane, 'unknown'), s.mode, count(*)::integer,
    (count(*) FILTER (WHERE s.state = 'pending'))::integer, sum(s.tokens_in)::bigint, sum(s.tokens_out)::bigint,
    sum(s.cache_read_tokens)::bigint, sum(s.cache_write_tokens)::bigint,
    sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END)::bigint,
    round(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END) / (v_rate * 10000), 4)
  FROM public.clearlist_ai_spend s LEFT JOIN public.clearlist_ai_tasks t ON t.id = s.task_id
  WHERE s.at >= v_from
  GROUP BY 1, s.model, COALESCE(t.lane, 'unknown'), s.mode
  ORDER BY 1, s.model, 3, s.mode;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_cost_daily(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_cost_daily(integer) TO service_role;

-- The inbox's tasks and holds of the last p_days UTC days (1 to 400), by the
-- day a task was reserved: tasks, settled (successful imports, charged),
-- released (no charge: deterministic, duplicate, failed or dead), still open;
-- settled per lane; what every call of those tasks cost (failed ones
-- included) and the effective cost per successful import; and the imports
-- held that day for no task left (quota_exhausted), no money left
-- (spend_cap) or no consent.
CREATE FUNCTION public.inbox_cost_summary(p_days integer DEFAULT 30)
RETURNS TABLE (day date, tasks integer, settled integer, released integer, open integer, instant_settled integer, overnight_settled integer,
  cost_micro_usd bigint, cost_per_success_micro_usd bigint, cost_pence numeric, held_quota integer, held_spend_cap integer, held_consent integer)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
DECLARE
  v_rate numeric := (SELECT o.usd_per_gbp FROM public.clearlist_inbox_ops o WHERE o.id);
  v_from timestamptz;
BEGIN
  IF p_days IS NULL OR p_days NOT BETWEEN 1 AND 400 THEN
    RAISE EXCEPTION 'Invalid cost report' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_from := (date_trunc('day', now() AT TIME ZONE 'UTC') - make_interval(days => p_days - 1)) AT TIME ZONE 'UTC';
  RETURN QUERY
  WITH days AS (
    SELECT g::date AS d FROM generate_series((v_from AT TIME ZONE 'UTC')::date, (now() AT TIME ZONE 'UTC')::date, interval '1 day') g
  ), t AS (
    SELECT (x.reserved_at AT TIME ZONE 'UTC')::date AS d, count(*) AS tasks,
      count(*) FILTER (WHERE x.state = 'settled') AS settled, count(*) FILTER (WHERE x.state = 'released') AS released,
      count(*) FILTER (WHERE x.state = 'reserved') AS open,
      count(*) FILTER (WHERE x.state = 'settled' AND x.lane = 'instant') AS instant_settled,
      count(*) FILTER (WHERE x.state = 'settled' AND x.lane = 'overnight') AS overnight_settled,
      COALESCE(sum(x.cost_micro_usd), 0) AS cost
    FROM public.clearlist_ai_tasks x WHERE x.feature = 'inbox' AND x.reserved_at >= v_from GROUP BY 1
  ), h AS (
    SELECT (e.created_at AT TIME ZONE 'UTC')::date AS d,
      count(*) FILTER (WHERE e.event = 'import.held' AND e.detail ->> 'reason' = 'quota_exhausted') AS quota,
      count(*) FILTER (WHERE e.event = 'import.held' AND e.detail ->> 'reason' = 'spend_cap') AS spend,
      count(*) FILTER (WHERE e.event = 'job.completed' AND e.detail ->> 'status' = 'consent_held') AS consent
    FROM public.inbox_events e WHERE e.created_at >= v_from AND e.event IN ('import.held', 'job.completed') GROUP BY 1
  )
  SELECT days.d, COALESCE(t.tasks, 0)::integer, COALESCE(t.settled, 0)::integer, COALESCE(t.released, 0)::integer,
    COALESCE(t.open, 0)::integer, COALESCE(t.instant_settled, 0)::integer, COALESCE(t.overnight_settled, 0)::integer,
    COALESCE(t.cost, 0)::bigint, CASE WHEN t.settled > 0 THEN (t.cost / t.settled)::bigint END,
    round(COALESCE(t.cost, 0) / (v_rate * 10000), 4),
    COALESCE(h.quota, 0)::integer, COALESCE(h.spend, 0)::integer, COALESCE(h.consent, 0)::integer
  FROM days LEFT JOIN t ON t.d = days.d LEFT JOIN h ON h.d = days.d
  ORDER BY days.d;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_cost_summary(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_cost_summary(integer) TO service_role;

-- What an operator's monitor should page about, at p_now:
-- {at, ok, alerts: [{code, severity ('warning' | 'critical'), value,
-- threshold}], summary}. Codes: dead_letter (jobs dead-lettered in the last
-- 24 h: warning from 1, critical from 10), queue_stale (the oldest instant
-- job ready to run has waited over 10 minutes; critical over an hour),
-- overnight_stale (an overnight job ready for over 26 hours), lease_expired
-- (a lease over 5 minutes past its end: the sweep isn't running),
-- batch_stale (a submitted batch older than 26 hours), breaker_open,
-- spend_daily and spend_monthly (the global AI spend at 80% of its cap;
-- critical at 100%), spend_cap_holds (imports held because their owner's
-- money ran out, PLAN.md §5) and purge_backlog (a storage purge waiting over
-- an hour; critical over a day).
CREATE FUNCTION public.clearlist_inbox_ops_alerts(p_now timestamptz)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_ops public.clearlist_inbox_ops%ROWTYPE;
  v_alerts jsonb := '[]'::jsonb;
  v_dead integer;
  v_dead_all integer;
  v_ready_instant numeric;
  v_ready_overnight numeric;
  v_expired integer;
  v_pending integer;
  v_leased integer;
  v_batch numeric;
  v_day bigint;
  v_month bigint;
  v_day_cap bigint;
  v_month_cap bigint;
  v_holds jsonb;
  v_spend_holds integer;
  v_purge integer;
  v_purge_age numeric;
  v_flags jsonb;
  c_warn CONSTANT text := 'warning';
  c_crit CONSTANT text := 'critical';
BEGIN
  SELECT * INTO v_ops FROM public.clearlist_inbox_ops o WHERE o.id;
  SELECT count(*) FILTER (WHERE j.state = 'dead' AND j.updated_at > p_now - interval '24 hours'), count(*) FILTER (WHERE j.state = 'dead'),
    count(*) FILTER (WHERE j.state = 'pending'), count(*) FILTER (WHERE j.state = 'leased'),
    count(*) FILTER (WHERE j.state = 'leased' AND j.leased_until < p_now - interval '5 minutes'),
    extract(epoch FROM p_now - min(j.run_after) FILTER (WHERE j.state = 'pending' AND j.lane = 'instant' AND j.run_after <= p_now)),
    extract(epoch FROM p_now - min(j.run_after) FILTER (WHERE j.state = 'pending' AND j.lane = 'overnight' AND j.run_after <= p_now))
  INTO v_dead, v_dead_all, v_pending, v_leased, v_expired, v_ready_instant, v_ready_overnight
  FROM public.inbox_jobs j;
  SELECT extract(epoch FROM p_now - min(b.submitted_at)) INTO v_batch FROM public.inbox_batches b WHERE b.state = 'submitted';
  v_day := (SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END), 0)
            FROM public.clearlist_ai_spend s WHERE s.at >= date_trunc('day', p_now AT TIME ZONE 'UTC') AT TIME ZONE 'UTC');
  v_month := (SELECT COALESCE(sum(CASE WHEN s.state = 'pending' THEN greatest(s.max_cost_micro_usd, s.cost_micro_usd) ELSE s.cost_micro_usd END), 0)
              FROM public.clearlist_ai_spend s WHERE s.at >= date_trunc('month', p_now AT TIME ZONE 'UTC') AT TIME ZONE 'UTC');
  v_day_cap := floor(v_ops.global_daily_cap_pence * v_ops.usd_per_gbp * 10000)::bigint;
  v_month_cap := floor(v_ops.global_monthly_cap_pence * v_ops.usd_per_gbp * 10000)::bigint;
  SELECT jsonb_build_object('quota_exhausted', count(*) FILTER (WHERE i.status = 'quota_held' AND i.last_error = 'quota_exhausted'),
           'spend_cap', count(*) FILTER (WHERE i.status = 'quota_held' AND i.last_error = 'spend_cap'),
           'consent', count(*) FILTER (WHERE i.status = 'consent_held')),
         count(*) FILTER (WHERE i.status = 'quota_held' AND i.last_error = 'spend_cap')
  INTO v_holds, v_spend_holds
  FROM public.inbox_imports i WHERE i.status IN ('quota_held', 'consent_held');
  SELECT count(*), extract(epoch FROM p_now - min(q.queued_at)) INTO v_purge, v_purge_age FROM public.inbox_storage_purge q;
  SELECT COALESCE(jsonb_object_agg(f.key, f.state ORDER BY f.key), '{}'::jsonb) INTO v_flags FROM public.clearlist_inbox_flags f WHERE f.state <> 'off';

  IF v_dead > 0 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'dead_letter', 'severity', CASE WHEN v_dead >= 10 THEN c_crit ELSE c_warn END, 'value', v_dead, 'threshold', 1);
  END IF;
  IF v_ready_instant > 600 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'queue_stale', 'severity', CASE WHEN v_ready_instant > 3600 THEN c_crit ELSE c_warn END,
      'value', floor(v_ready_instant)::integer, 'threshold', 600);
  END IF;
  IF v_ready_overnight > 93600 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'overnight_stale', 'severity', c_warn, 'value', floor(v_ready_overnight)::integer, 'threshold', 93600);
  END IF;
  IF v_expired > 0 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'lease_expired', 'severity', c_warn, 'value', v_expired, 'threshold', 1);
  END IF;
  IF v_batch > 93600 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'batch_stale', 'severity', c_warn, 'value', floor(v_batch)::integer, 'threshold', 93600);
  END IF;
  IF v_ops.breaker_open THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'breaker_open', 'severity', c_warn, 'value', v_ops.breaker_reason, 'threshold', NULL);
  END IF;
  IF v_day_cap > 0 AND v_day * 10 >= v_day_cap * 8 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'spend_daily', 'severity', CASE WHEN v_day >= v_day_cap THEN c_crit ELSE c_warn END,
      'value', v_day, 'threshold', v_day_cap);
  END IF;
  IF v_month_cap > 0 AND v_month * 10 >= v_month_cap * 8 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'spend_monthly', 'severity', CASE WHEN v_month >= v_month_cap THEN c_crit ELSE c_warn END,
      'value', v_month, 'threshold', v_month_cap);
  END IF;
  IF v_spend_holds > 0 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'spend_cap_holds', 'severity', c_warn, 'value', v_spend_holds, 'threshold', 1);
  END IF;
  IF v_purge_age > 3600 THEN
    v_alerts := v_alerts || jsonb_build_object('code', 'purge_backlog', 'severity', CASE WHEN v_purge_age > 86400 THEN c_crit ELSE c_warn END,
      'value', floor(v_purge_age)::integer, 'threshold', 3600);
  END IF;

  RETURN jsonb_build_object('at', p_now, 'ok', jsonb_array_length(v_alerts) = 0, 'alerts', v_alerts, 'summary', jsonb_build_object(
    'jobs', jsonb_build_object('pending', v_pending, 'leased', v_leased, 'lease_expired', v_expired, 'dead_24h', v_dead, 'dead', v_dead_all),
    'oldest_ready_s', jsonb_build_object('instant', floor(v_ready_instant)::integer, 'overnight', floor(v_ready_overnight)::integer),
    'spend_micro_usd', jsonb_build_object('today', v_day, 'today_cap', v_day_cap, 'month', v_month, 'month_cap', v_month_cap),
    'breaker', jsonb_build_object('open', v_ops.breaker_open, 'reason', v_ops.breaker_reason, 'changed_at', v_ops.breaker_changed_at),
    'holds', v_holds,
    'purge', jsonb_build_object('queued', v_purge, 'oldest_s', floor(v_purge_age)::integer),
    'flags_on', v_flags));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_ops_alerts(timestamptz) FROM PUBLIC, anon, authenticated, service_role;

-- clearlist_inbox_ops_alerts now.
CREATE FUNCTION public.inbox_ops_alerts()
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN public.clearlist_inbox_ops_alerts(now());
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_ops_alerts() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_ops_alerts() TO service_role;

-- ── Dead letters (operator) ────────────────────────────────────────────────

-- Sends dead-lettered jobs p_jobs (1 to 500) back to the queue after the
-- cause is fixed. For each, in order: the job must be dead, its import
-- failed, its owner's account active, a file import's original still stored
-- (not past retention), and no other job live for the import; then a task is
-- reserved again for the import in the job's lane (the released one, in
-- place; the lane may fall back), the job is pending at once with its
-- attempts reset, the import queued, and an 'operator' event 'job.requeued'
-- recorded on it. Anything else is skipped with a reason: not_found, not_dead,
-- import_not_failed, account_unavailable, original_purged, already_queued,
-- quota_exhausted or spend_cap. Logged. Returns {requeued: [{job_id,
-- import_id, lane}], skipped: [{job_id, reason}]}.
CREATE FUNCTION public.inbox_requeue_dead(p_jobs uuid[], p_actor text, p_reason text DEFAULT NULL)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_id uuid;
  v_job public.inbox_jobs%ROWTYPE;
  v_imp public.inbox_imports%ROWTYPE;
  v_res jsonb;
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
    ELSE
      v_res := public.clearlist_ai_reserve(v_imp.owner_id, 'inbox', v_imp.id::text, v_job.lane);
      IF NOT (v_res ->> 'reserved')::boolean THEN
        v_why := v_res ->> 'reason';
      END IF;
    END IF;
    IF v_why IS NOT NULL THEN
      v_skipped := v_skipped || jsonb_build_object('job_id', v_id, 'reason', v_why);
      CONTINUE;
    END IF;
    UPDATE public.inbox_jobs j SET state = 'pending', attempts = 0, run_after = now(), lease_token = NULL, leased_until = NULL,
      last_error = NULL, carry = NULL, task_id = (v_res ->> 'task_id')::uuid, lane = v_res ->> 'lane'
    WHERE j.id = v_id;
    UPDATE public.inbox_imports i SET status = 'queued', lane = v_res ->> 'lane', last_error = NULL WHERE i.id = v_imp.id;
    PERFORM public.inbox_record_event(v_imp.owner_id, v_imp.id, 'operator', 'job.requeued',
      jsonb_build_object('job_id', v_id, 'attempts', v_job.attempts, 'error', v_job.last_error, 'lane', v_res ->> 'lane'));
    v_done := v_done || jsonb_build_object('job_id', v_id, 'import_id', v_imp.id, 'lane', v_res ->> 'lane');
  END LOOP;
  PERFORM public.clearlist_inbox_ops_note(p_actor, 'jobs.requeued', p_reason, jsonb_build_object('asked', cardinality(p_jobs),
    'requeued', jsonb_array_length(v_done), 'skipped', jsonb_array_length(v_skipped)));
  RETURN jsonb_build_object('requeued', v_done, 'skipped', v_skipped);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_requeue_dead(uuid[], text, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_requeue_dead(uuid[], text, text) TO service_role;

-- ── Retention (service role; pg_cron hourly) ───────────────────────────────

-- The retention pass at p_now. In order, each step idempotent and bounded
-- (1,000 rows, events and the prunes 10,000):
-- 1. holds end: a quota_held import past retain_until, and a consent_held
--    one untouched for quota_hold_days (45), becomes failed 'hold_expired'
--    with an 'import.hold_expired' event ({hold: 'quota' | 'consent'});
-- 2. originals: an import that has ended keeps its stored originals for its
--    owner's retention_days (0, 30 or 90; 30 without a settings row),
--    counted from when it ended: filed, dismissed or undone from resolved_at,
--    and duplicate or failed (couldn't read, dead-lettered, hold expired)
--    from its last change. Then each attachment is marked deleted (deleted_at;
--    its sidecar text is dropped with it), its object queued in
--    inbox_storage_purge ('retention'), and an 'original.deleted' event
--    written. Imports in flight, waiting for review or ready, and holds, keep
--    theirs. Text and URL imports have no stored original: their body is the
--    import and stays with it;
-- 3. orphans: an inbox-private object that no live attachment names, of an
--    account that exists, is queued ('orphan');
-- 4. prunes: events after 365 days, notification records after 90, finished
--    jobs and batches after 30, dead jobs after 90, the operator's log after
--    400.
-- Returns {holds_expired, originals, orphans, events, notifications, jobs,
-- batches, ops_log}.
CREATE FUNCTION public.clearlist_inbox_retention_purge(p_now timestamptz)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_hold_days integer := (SELECT o.quota_hold_days FROM public.clearlist_inbox_ops o WHERE o.id);
  v_row record;
  v_holds integer := 0;
  v_originals integer := 0;
  v_orphans integer := 0;
  v_events integer := 0;
  v_notes integer := 0;
  v_jobs integer := 0;
  v_batches integer := 0;
  v_log integer := 0;
BEGIN
  IF p_now IS NULL OR NOT isfinite(p_now) THEN
    RAISE EXCEPTION 'Invalid retention pass' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  FOR v_row IN SELECT i.id, i.owner_id, i.status FROM public.inbox_imports i
               WHERE (i.status = 'quota_held' AND i.retain_until < p_now)
                  OR (i.status = 'consent_held' AND i.updated_at < p_now - make_interval(days => v_hold_days))
               ORDER BY i.created_at, i.id LIMIT 1000 FOR UPDATE SKIP LOCKED LOOP
    UPDATE public.inbox_imports i SET status = 'failed', last_error = 'hold_expired' WHERE i.id = v_row.id;
    PERFORM public.inbox_record_event(v_row.owner_id, v_row.id, 'system', 'import.hold_expired',
      jsonb_build_object('hold', CASE v_row.status WHEN 'quota_held' THEN 'quota' ELSE 'consent' END));
    v_holds := v_holds + 1;
  END LOOP;

  FOR v_row IN SELECT a.id, a.import_id, a.owner_id, a.object_path, r.days
               FROM public.inbox_attachments a
               JOIN public.inbox_imports i ON i.id = a.import_id AND i.owner_id = a.owner_id
               LEFT JOIN public.inbox_settings s ON s.owner_id = a.owner_id
               CROSS JOIN LATERAL (SELECT COALESCE(s.retention_days, 30) AS days) r
               WHERE a.deleted_at IS NULL AND i.status IN ('filed', 'dismissed', 'undone', 'duplicate', 'failed')
                 AND COALESCE(CASE WHEN i.status IN ('filed', 'dismissed', 'undone') THEN i.resolved_at END, i.updated_at)
                     <= p_now - make_interval(days => r.days)
               ORDER BY a.created_at, a.id LIMIT 1000 FOR UPDATE OF a, i SKIP LOCKED LOOP
    UPDATE public.inbox_attachments a SET deleted_at = now(), sidecar_text = NULL WHERE a.id = v_row.id;
    INSERT INTO public.inbox_storage_purge (object_path, owner_id, attachment_id, reason)
    VALUES (v_row.object_path, v_row.owner_id, v_row.id, 'retention') ON CONFLICT (object_path) DO NOTHING;
    PERFORM public.inbox_record_event(v_row.owner_id, v_row.import_id, 'system', 'original.deleted',
      jsonb_build_object('attachment_id', v_row.id, 'retention_days', v_row.days));
    v_originals := v_originals + 1;
  END LOOP;

  WITH found AS (
    SELECT o.name, u.id AS owner_id FROM storage.objects o
    JOIN auth.users u ON u.id = CASE WHEN split_part(o.name, '/', 1) ~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                                     THEN split_part(o.name, '/', 1)::uuid END
    WHERE o.bucket_id = 'inbox-private' AND char_length(o.name) BETWEEN 38 AND 1024 AND o.name !~ '[\u0001-\u001f\u007f]'
      AND NOT EXISTS (SELECT 1 FROM public.inbox_attachments a WHERE a.object_path = o.name AND a.deleted_at IS NULL)
      AND NOT EXISTS (SELECT 1 FROM public.inbox_storage_purge q WHERE q.object_path = o.name)
    ORDER BY o.name LIMIT 1000
  ), queued AS (
    INSERT INTO public.inbox_storage_purge (object_path, owner_id, reason) SELECT f.name, f.owner_id, 'orphan' FROM found f
    ON CONFLICT (object_path) DO NOTHING RETURNING 1
  )
  SELECT count(*) INTO v_orphans FROM queued;

  DELETE FROM public.inbox_events e WHERE e.id IN (
    SELECT x.id FROM public.inbox_events x WHERE x.created_at < p_now - interval '365 days' ORDER BY x.created_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_events = ROW_COUNT;
  DELETE FROM public.inbox_notifications n WHERE n.id IN (
    SELECT x.id FROM public.inbox_notifications x WHERE x.created_at < p_now - interval '90 days' ORDER BY x.created_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_notes = ROW_COUNT;
  DELETE FROM public.inbox_jobs j WHERE j.id IN (
    SELECT x.id FROM public.inbox_jobs x
    WHERE (x.state = 'done' AND x.updated_at < p_now - interval '30 days') OR (x.state = 'dead' AND x.updated_at < p_now - interval '90 days')
    ORDER BY x.updated_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_jobs = ROW_COUNT;
  DELETE FROM public.inbox_batches b WHERE b.id IN (
    SELECT x.id FROM public.inbox_batches x WHERE x.state IN ('ended', 'failed') AND x.ended_at < p_now - interval '30 days'
    ORDER BY x.ended_at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_batches = ROW_COUNT;
  DELETE FROM public.clearlist_inbox_ops_log l WHERE l.id IN (
    SELECT x.id FROM public.clearlist_inbox_ops_log x WHERE x.at < p_now - interval '400 days' ORDER BY x.at, x.id LIMIT 10000);
  GET DIAGNOSTICS v_log = ROW_COUNT;

  RETURN jsonb_build_object('holds_expired', v_holds, 'originals', v_originals, 'orphans', v_orphans, 'events', v_events,
    'notifications', v_notes, 'jobs', v_jobs, 'batches', v_batches, 'ops_log', v_log);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_retention_purge(timestamptz) FROM PUBLIC, anon, authenticated, service_role;

-- The retention pass now (pg_cron's job, and callable by the worker).
CREATE FUNCTION public.inbox_retention_purge()
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN public.clearlist_inbox_retention_purge(now());
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_retention_purge() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_retention_purge() TO service_role;

-- Up to p_limit (1 to 1,000) queued objects for the worker to remove from
-- inbox-private through the Storage API, oldest first, skipping ones another
-- worker claimed in the last 10 minutes: {object_path, reason, attempts}.
-- Removing an object that is already gone is not an error, so a claim that
-- is retried does no harm.
CREATE FUNCTION public.inbox_purge_claim(p_limit integer DEFAULT 100)
RETURNS TABLE (object_path text, reason text, attempts integer)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
#variable_conflict use_column
BEGIN
  IF p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 THEN
    RAISE EXCEPTION 'Invalid purge claim' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  RETURN QUERY
  WITH picked AS (
    SELECT q.object_path FROM public.inbox_storage_purge q
    WHERE q.claimed_at IS NULL OR q.claimed_at < now() - interval '10 minutes'
    ORDER BY q.queued_at, q.object_path LIMIT p_limit FOR UPDATE SKIP LOCKED
  ), claimed AS (
    UPDATE public.inbox_storage_purge q SET claimed_at = now(), attempts = q.attempts + 1
    FROM picked p WHERE q.object_path = p.object_path
    RETURNING q.object_path, q.reason, q.attempts, q.queued_at
  )
  SELECT c.object_path, c.reason, c.attempts FROM claimed c ORDER BY c.queued_at, c.object_path;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_purge_claim(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_purge_claim(integer) TO service_role;

-- The worker removed objects p_paths (at most 1,000) from inbox-private:
-- their queue rows are deleted. Paths not in the queue are ignored. Returns
-- how many rows went.
CREATE FUNCTION public.inbox_purge_done(p_paths text[])
RETURNS integer
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_n integer;
BEGIN
  IF p_paths IS NULL OR cardinality(p_paths) > 1000 THEN
    RAISE EXCEPTION 'Invalid purge report' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  DELETE FROM public.inbox_storage_purge q WHERE q.object_path = ANY (p_paths);
  GET DIAGNOSTICS v_n = ROW_COUNT;
  RETURN v_n;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_purge_done(text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_purge_done(text[]) TO service_role;

-- ── Export (UK GDPR access) ────────────────────────────────────────────────

-- One page of p_owner's inbox data, every row of theirs as stored except
-- secrets (a capture key's hash) and the keyed hashes of references (a
-- derivation of data the export already holds), in (created_at, id) order of
-- imports from cursor p_cursor (null: the first page), p_limit (1 to 100)
-- imports a page:
--   {v: 1, generated_at, owner_id, cursor, more,
--    account (first page only): {settings, settings_effective,
--      notify_prefs, notifications, capture_keys, plan_grants, rules,
--      rule_evidence, entities: [{entity, versions, refs: [{ref_kind,
--      import_id, created_at}]}], events (account-level), counts},
--    imports: [{import, attachments, extractions, actions, events, task,
--      calls, entity_link}],
--    originals: [{import_id, attachment_id, mime, byte_size, page_count}]}
-- originals lists the page's retained originals (not past retention), whose
-- signed links inbox-api adds. Pass cursor back while more is true.
CREATE FUNCTION public.clearlist_inbox_export(p_owner uuid, p_cursor text, p_limit integer)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_from timestamptz := '-infinity';
  v_from_id uuid := '00000000-0000-0000-0000-000000000000';
  v_ids uuid[];
  v_more boolean;
  v_last record;
  v_account jsonb;
  v_imports jsonb;
  v_originals jsonb;
BEGIN
  IF p_owner IS NULL OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 100
     OR p_cursor !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}\.[0-9]{6}Z\|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$' THEN
    RAISE EXCEPTION 'Invalid inbox export request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_cursor IS NOT NULL THEN
    BEGIN
      v_from := split_part(p_cursor, '|', 1)::timestamptz;
    EXCEPTION WHEN datetime_field_overflow OR invalid_datetime_format THEN
      RAISE EXCEPTION 'Invalid inbox export request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END;
    v_from_id := split_part(p_cursor, '|', 2)::uuid;
  END IF;

  SELECT COALESCE(array_agg(x.id ORDER BY x.created_at, x.id), '{}') INTO v_ids FROM (
    SELECT i.id, i.created_at FROM public.inbox_imports i
    WHERE i.owner_id = p_owner AND (i.created_at, i.id) > (v_from, v_from_id)
    ORDER BY i.created_at, i.id LIMIT p_limit + 1) x;
  v_more := cardinality(v_ids) > p_limit;
  v_ids := v_ids[1:p_limit];
  SELECT i.created_at, i.id INTO v_last FROM public.inbox_imports i WHERE i.id = v_ids[cardinality(v_ids)];

  SELECT COALESCE(jsonb_agg(jsonb_build_object(
      'import', to_jsonb(i),
      'attachments', (SELECT COALESCE(jsonb_agg(to_jsonb(a) ORDER BY a.created_at, a.id), '[]'::jsonb)
                      FROM public.inbox_attachments a WHERE a.import_id = i.id AND a.owner_id = p_owner),
      'extractions', (SELECT COALESCE(jsonb_agg(to_jsonb(x) ORDER BY x.version), '[]'::jsonb)
                      FROM public.inbox_extractions x WHERE x.import_id = i.id AND x.owner_id = p_owner),
      'actions', (SELECT COALESCE(jsonb_agg(to_jsonb(a) ORDER BY a.extraction_version, a.ordinal), '[]'::jsonb)
                  FROM public.inbox_actions a WHERE a.import_id = i.id AND a.owner_id = p_owner),
      'events', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.id), '[]'::jsonb)
                 FROM public.inbox_events e WHERE e.import_id = i.id AND e.owner_id = p_owner),
      'task', (SELECT to_jsonb(t) FROM public.clearlist_ai_tasks t WHERE t.feature = 'inbox' AND t.unit_ref = i.id::text AND t.user_id = p_owner),
      'calls', (SELECT COALESCE(jsonb_agg(jsonb_build_object('model', s.model, 'mode', s.mode, 'state', s.state, 'tokens_in', s.tokens_in,
                  'tokens_out', s.tokens_out, 'cache_read_tokens', s.cache_read_tokens, 'cache_write_tokens', s.cache_write_tokens,
                  'cost_micro_usd', s.cost_micro_usd, 'at', s.at, 'ended_at', s.ended_at) ORDER BY s.at, s.id), '[]'::jsonb)
                FROM public.clearlist_ai_spend s JOIN public.clearlist_ai_tasks t ON t.id = s.task_id
                WHERE t.feature = 'inbox' AND t.unit_ref = i.id::text AND t.user_id = p_owner AND s.user_id = p_owner),
      'entity_link', (SELECT to_jsonb(v) FROM public.inbox_entity_versions v WHERE v.import_id = i.id AND v.owner_id = p_owner))
    ORDER BY i.created_at, i.id), '[]'::jsonb) INTO v_imports
  FROM public.inbox_imports i WHERE i.id = ANY (v_ids) AND i.owner_id = p_owner;

  SELECT COALESCE(jsonb_agg(jsonb_build_object('import_id', a.import_id, 'attachment_id', a.id, 'mime', a.sniffed_mime,
      'byte_size', a.byte_size, 'page_count', a.page_count) ORDER BY i.created_at, i.id, a.created_at, a.id), '[]'::jsonb) INTO v_originals
  FROM public.inbox_attachments a JOIN public.inbox_imports i ON i.id = a.import_id
  WHERE a.import_id = ANY (v_ids) AND a.owner_id = p_owner AND a.deleted_at IS NULL;

  IF p_cursor IS NULL THEN
    v_account := jsonb_build_object(
      'settings', (SELECT to_jsonb(s) FROM public.inbox_settings s WHERE s.owner_id = p_owner),
      'settings_effective', public.inbox_settings_json(p_owner)::jsonb,
      'notify_prefs', public.clearlist_inbox_notify_json(p_owner, now())::jsonb,
      'notifications', (SELECT COALESCE(jsonb_agg(to_jsonb(n) ORDER BY n.id), '[]'::jsonb) FROM public.inbox_notifications n WHERE n.owner_id = p_owner),
      'capture_keys', (SELECT COALESCE(jsonb_agg(to_jsonb(k) - 'key_hash' ORDER BY k.created_at, k.id), '[]'::jsonb)
                       FROM public.inbox_capture_keys k WHERE k.owner_id = p_owner),
      'plan_grants', (SELECT COALESCE(jsonb_agg(to_jsonb(g) ORDER BY g.created_at, g.id), '[]'::jsonb)
                      FROM public.clearlist_plan_grants g WHERE g.user_id = p_owner),
      'rules', (SELECT COALESCE(jsonb_agg(to_jsonb(r) ORDER BY r.created_at, r.id), '[]'::jsonb) FROM public.inbox_rules r WHERE r.owner_id = p_owner),
      'rule_evidence', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.decided_at, e.id), '[]'::jsonb)
                        FROM public.inbox_rule_evidence e WHERE e.owner_id = p_owner),
      'entities', (SELECT COALESCE(jsonb_agg(jsonb_build_object(
                      'entity', to_jsonb(e),
                      'versions', (SELECT COALESCE(jsonb_agg(to_jsonb(v) ORDER BY v.created_at, v.id), '[]'::jsonb)
                                   FROM public.inbox_entity_versions v WHERE v.entity_id = e.id AND v.owner_id = p_owner),
                      'refs', (SELECT COALESCE(jsonb_agg(jsonb_build_object('ref_kind', r.ref_kind, 'import_id', r.import_id, 'created_at', r.created_at)
                                 ORDER BY r.created_at, r.id), '[]'::jsonb)
                               FROM public.inbox_entity_refs r WHERE r.entity_id = e.id AND r.owner_id = p_owner))
                    ORDER BY e.created_at, e.id), '[]'::jsonb)
                   FROM public.inbox_entities e WHERE e.owner_id = p_owner),
      'events', (SELECT COALESCE(jsonb_agg(to_jsonb(e) ORDER BY e.id), '[]'::jsonb)
                 FROM public.inbox_events e WHERE e.owner_id = p_owner AND e.import_id IS NULL),
      'counts', jsonb_build_object('imports', (SELECT count(*) FROM public.inbox_imports i WHERE i.owner_id = p_owner),
        'originals', (SELECT count(*) FROM public.inbox_attachments a WHERE a.owner_id = p_owner AND a.deleted_at IS NULL)));
  END IF;

  RETURN jsonb_build_object('v', 1, 'generated_at', now(), 'owner_id', p_owner,
    'cursor', CASE WHEN v_more THEN to_char(v_last.created_at AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS.US"Z"') || '|' || v_last.id::text END,
    'more', v_more, 'account', v_account, 'imports', v_imports, 'originals', v_originals);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_export(uuid, text, integer) FROM PUBLIC, anon, authenticated, service_role;

-- The signed-in user's own inbox data, one page at a time
-- (clearlist_inbox_export). The first page records an 'export.requested'
-- event. 'account_unavailable' (42501) without a session or once the
-- account's deletion has started; 'invalid_request' (22023) for a bad cursor
-- or limit. The originals' signed links come from inbox-api ("export").
CREATE FUNCTION public.inbox_export(p_cursor text DEFAULT NULL, p_limit integer DEFAULT 25)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_page jsonb;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  v_page := public.clearlist_inbox_export(v_uid, p_cursor, p_limit);
  IF p_cursor IS NULL THEN
    PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'export.requested', '{}'::jsonb);
  END IF;
  RETURN v_page::json;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_export(text, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_export(text, integer) TO authenticated;

-- inbox_export for user p_owner, whom inbox-api has authenticated (its
-- "export" operation adds a signed link to each original). The same
-- refusals, and the same event on the first page.
CREATE FUNCTION public.inbox_export_for(p_owner uuid, p_cursor text DEFAULT NULL, p_limit integer DEFAULT 25)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_page jsonb;
BEGIN
  IF p_owner IS NULL OR NOT public.clearlist_user_active(p_owner) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  v_page := public.clearlist_inbox_export(p_owner, p_cursor, p_limit);
  IF p_cursor IS NULL THEN
    PERFORM public.inbox_record_event(p_owner, NULL, 'user', 'export.requested', '{}'::jsonb);
  END IF;
  RETURN v_page;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_export_for(uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_export_for(uuid, text, integer) TO service_role;

-- ── Notification preferences (authenticated clients) ───────────────────────

-- The caller's notification preferences: {digest, digest_time "HH:MM",
-- time_zone, time_zone_source ('set', 'device' or 'default'), urgent_alerts,
-- next_digest_at}.
CREATE FUNCTION public.inbox_get_notify_prefs()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  RETURN public.clearlist_inbox_notify_json(v_uid, now());
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_get_notify_prefs() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_get_notify_prefs() TO authenticated;

-- Changes the caller's notification preferences. p_prefs is a JSON object
-- holding any of digest and urgent_alerts (booleans; kept in inbox_settings,
-- as inbox_set_settings keeps them), digest_time ("HH:MM", 00:00 to 23:59)
-- and time_zone (an IANA name the server knows, or null to follow the
-- device); keys left out keep their value. Anything else is refused whole
-- ('invalid_request'). Answers as inbox_get_notify_prefs.
CREATE FUNCTION public.inbox_set_notify_prefs(p_prefs jsonb)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_keys text[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_prefs IS NULL OR jsonb_typeof(p_prefs) <> 'object' THEN
    RAISE EXCEPTION 'Invalid notification preferences' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(array_agg(k ORDER BY k), '{}') INTO v_keys FROM jsonb_object_keys(p_prefs) k;
  IF NOT v_keys <@ ARRAY['digest', 'digest_time', 'time_zone', 'urgent_alerts']
     OR EXISTS (SELECT 1 FROM unnest(ARRAY['digest', 'urgent_alerts']) b WHERE p_prefs ? b AND jsonb_typeof(p_prefs -> b) <> 'boolean')
     OR (p_prefs ? 'digest_time' AND (jsonb_typeof(p_prefs -> 'digest_time') <> 'string'
         OR p_prefs ->> 'digest_time' !~ '^([01][0-9]|2[0-3]):[0-5][0-9]$'))
     OR (p_prefs ? 'time_zone' AND jsonb_typeof(p_prefs -> 'time_zone') <> 'null'
         AND (jsonb_typeof(p_prefs -> 'time_zone') <> 'string'
              OR p_prefs ->> 'time_zone' !~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'
              OR NOT public.clearlist_inbox_zone_ok(p_prefs ->> 'time_zone'))) THEN
    RAISE EXCEPTION 'Invalid notification preferences' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF cardinality(v_keys) = 0 THEN
    RETURN public.clearlist_inbox_notify_json(v_uid, now());
  END IF;
  IF p_prefs ? 'digest' OR p_prefs ? 'urgent_alerts' THEN
    INSERT INTO public.inbox_settings (owner_id) VALUES (v_uid) ON CONFLICT (owner_id) DO NOTHING;
    UPDATE public.inbox_settings s SET digest = COALESCE((p_prefs ->> 'digest')::boolean, s.digest),
      urgent_alerts = COALESCE((p_prefs ->> 'urgent_alerts')::boolean, s.urgent_alerts)
    WHERE s.owner_id = v_uid;
  END IF;
  IF p_prefs ? 'digest_time' OR p_prefs ? 'time_zone' THEN
    INSERT INTO public.inbox_notify_prefs (owner_id) VALUES (v_uid) ON CONFLICT (owner_id) DO NOTHING;
    UPDATE public.inbox_notify_prefs p SET digest_time = COALESCE((p_prefs ->> 'digest_time')::time, p.digest_time),
      time_zone = CASE WHEN p_prefs ? 'time_zone' THEN p_prefs ->> 'time_zone' ELSE p.time_zone END
    WHERE p.owner_id = v_uid;
  END IF;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'notify_prefs.updated', jsonb_build_object('keys', to_jsonb(v_keys)));
  RETURN public.clearlist_inbox_notify_json(v_uid, now());
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_set_notify_prefs(jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_set_notify_prefs(jsonb) TO authenticated;

-- ── Notification candidates (service role; S2-13 sends them) ───────────────

-- What S2-13 should send at p_now, at most p_limit (1 to 1,000) of each kind:
-- {at, digest: [...], urgent: [...]}. Only accounts that are active, have
-- the kind on (inbox_settings.digest; urgent_alerts, on by default) and are
-- let in by the operator's flag ('notify:digest', 'notify:urgent').
--
-- digest: one per account whose local time (clearlist_inbox_notify_zone) has
-- reached its digest_time and that has no digest recorded for its local day:
-- {owner_id, local_day, time_zone, unresolved, total, new, groups: [{group,
-- count, new, low_value, import_ids (newest 10)}]}. Only imports that need
-- the person are listed (routine successes, work in flight and duplicates
-- never are), grouped: questions (a proposal with one focused question),
-- review (other proposals, or an item with nothing to propose), links (only
-- links waiting for a list), couldnt_read (failed), expired (a hold that ran
-- out), needs_consent and on_hold (out of tasks or money). Low-value items
-- are suppressed: links, expired and on_hold are counted (low_value: true)
-- but never make a digest go out by themselves; an item an urgent alert
-- already covered, unchanged since, is left out; and a digest goes out only
-- when an item that isn't low-value is new or changed since the account's
-- last digest, so an unchanged backlog doesn't send the same digest daily.
--
-- urgent: one per proposal (state proposed, its import needs_review) about a
-- booking, changed in the last 48 hours, with an urgent reason
-- (clearlist_inbox_urgent_reason): {owner_id, import_id, action_id, kind,
-- reason, version, updated_at}. Suppressed: a reason already recorded for the
-- action, a proposal whose known days are all more than a day past or more
-- than 30 days ahead (the digest carries it), and an account's sixth alert in
-- 24 hours.
CREATE FUNCTION public.clearlist_inbox_notify_candidates(p_now timestamptz, p_limit integer)
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_owner record;
  v_local timestamp;
  v_last timestamptz;
  v_groups jsonb;
  v_total integer;
  v_new integer;
  v_worth boolean;
  v_digest jsonb := '[]'::jsonb;
  v_urgent jsonb := '[]'::jsonb;
  v_action public.inbox_actions%ROWTYPE;
  v_reason text;
  v_days date[];
  v_today date := (p_now AT TIME ZONE 'UTC')::date;
  v_sent jsonb := '{}'::jsonb;
  v_count integer;
BEGIN
  IF p_now IS NULL OR NOT isfinite(p_now) OR p_limit IS NULL OR p_limit NOT BETWEEN 1 AND 1000 THEN
    RAISE EXCEPTION 'Invalid notification request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  FOR v_owner IN SELECT s.owner_id, z.zone, COALESCE(p.digest_time, '08:00'::time) AS digest_time
                 FROM public.inbox_settings s
                 LEFT JOIN public.inbox_notify_prefs p ON p.owner_id = s.owner_id
                 CROSS JOIN LATERAL public.clearlist_inbox_notify_zone(s.owner_id) z
                 WHERE s.digest AND public.clearlist_user_active(s.owner_id) AND public.inbox_flag_on('notify:digest', s.owner_id)
                   AND (p_now AT TIME ZONE z.zone)::time >= COALESCE(p.digest_time, '08:00'::time)
                   AND NOT EXISTS (SELECT 1 FROM public.inbox_notifications n WHERE n.owner_id = s.owner_id AND n.kind = 'digest'
                                   AND n.digest_day = (p_now AT TIME ZONE z.zone)::date)
                 ORDER BY s.owner_id LOOP
    EXIT WHEN jsonb_array_length(v_digest) >= p_limit;
    v_local := p_now AT TIME ZONE v_owner.zone;
    SELECT max(n.created_at) INTO v_last FROM public.inbox_notifications n WHERE n.owner_id = v_owner.owner_id AND n.kind = 'digest';
    WITH items AS (
      SELECT i.id, i.updated_at, (v_last IS NULL OR i.updated_at > v_last) AS fresh,
        CASE
          WHEN i.status = 'needs_review' AND EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = i.id AND a.state = 'proposed'
                                                     AND a.question IS NOT NULL) THEN 'questions'
          WHEN i.status = 'needs_review' AND EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = i.id AND a.state = 'proposed')
               AND NOT EXISTS (SELECT 1 FROM public.inbox_actions a WHERE a.import_id = i.id AND a.state = 'proposed'
                               AND a.kind <> 'list.add_link') THEN 'links'
          WHEN i.status = 'needs_review' THEN 'review'
          WHEN i.status = 'failed' AND i.last_error = 'hold_expired' THEN 'expired'
          WHEN i.status = 'failed' THEN 'couldnt_read'
          WHEN i.status = 'consent_held' THEN 'needs_consent'
          ELSE 'on_hold' END AS grp
      FROM public.inbox_imports i
      WHERE i.owner_id = v_owner.owner_id AND i.status IN ('needs_review', 'failed', 'quota_held', 'consent_held')
        AND NOT EXISTS (SELECT 1 FROM public.inbox_notifications n WHERE n.owner_id = v_owner.owner_id AND n.kind = 'urgent'
                        AND n.import_id = i.id AND n.created_at >= i.updated_at)
    ), g AS (
      SELECT it.grp, count(*) AS n, count(*) FILTER (WHERE it.fresh) AS fresh, it.grp IN ('links', 'expired', 'on_hold') AS low,
        (array_agg(it.id ORDER BY it.updated_at DESC, it.id))[1:10] AS ids
      FROM items it GROUP BY it.grp
    )
    SELECT COALESCE(jsonb_agg(jsonb_build_object('group', g.grp, 'count', g.n, 'new', g.fresh, 'low_value', g.low, 'import_ids', to_jsonb(g.ids))
             ORDER BY array_position(ARRAY['questions', 'review', 'couldnt_read', 'needs_consent', 'links', 'on_hold', 'expired'], g.grp)), '[]'::jsonb),
           COALESCE(sum(g.n), 0), COALESCE(sum(g.fresh), 0), COALESCE(bool_or(NOT g.low AND g.fresh > 0), false)
    INTO v_groups, v_total, v_new, v_worth FROM g;
    IF v_worth THEN
      v_digest := v_digest || jsonb_build_object('owner_id', v_owner.owner_id, 'local_day', v_local::date, 'time_zone', v_owner.zone,
        'unresolved', public.inbox_unresolved(v_owner.owner_id), 'total', v_total, 'new', v_new, 'groups', v_groups);
    END IF;
  END LOOP;

  FOR v_action IN SELECT a.* FROM public.inbox_actions a
                  JOIN public.inbox_imports i ON i.id = a.import_id AND i.owner_id = a.owner_id
                  LEFT JOIN public.inbox_settings s ON s.owner_id = a.owner_id
                  WHERE a.state = 'proposed' AND i.status = 'needs_review' AND a.updated_at >= p_now - interval '48 hours'
                    AND a.kind IN ('trip.add_plans', 'trip.update_plans', 'trip.cancel_plans')
                    AND COALESCE(s.urgent_alerts, true) AND public.clearlist_user_active(a.owner_id)
                    AND public.inbox_flag_on('notify:urgent', a.owner_id)
                  ORDER BY a.updated_at, a.id LOOP
    EXIT WHEN jsonb_array_length(v_urgent) >= p_limit;
    v_reason := public.clearlist_inbox_urgent_reason(v_action);
    CONTINUE WHEN v_reason IS NULL;
    CONTINUE WHEN EXISTS (SELECT 1 FROM public.inbox_notifications n WHERE n.kind = 'urgent' AND n.action_id = v_action.id AND n.reason = v_reason);
    v_days := public.clearlist_inbox_action_days(v_action);
    CONTINUE WHEN cardinality(v_days) > 0 AND NOT EXISTS (SELECT 1 FROM unnest(v_days) d WHERE d BETWEEN v_today - 1 AND v_today + 30);
    v_count := COALESCE((v_sent ->> v_action.owner_id::text)::integer, 0)
      + (SELECT count(*) FROM public.inbox_notifications n WHERE n.owner_id = v_action.owner_id AND n.kind = 'urgent'
         AND n.created_at > p_now - interval '24 hours')::integer;
    CONTINUE WHEN v_count >= 5;
    v_sent := v_sent || jsonb_build_object(v_action.owner_id::text, COALESCE((v_sent ->> v_action.owner_id::text)::integer, 0) + 1);
    v_urgent := v_urgent || jsonb_build_object('owner_id', v_action.owner_id, 'import_id', v_action.import_id, 'action_id', v_action.id,
      'kind', v_action.kind, 'reason', v_reason, 'version', v_action.version, 'updated_at', v_action.updated_at);
  END LOOP;

  RETURN jsonb_build_object('at', p_now, 'digest', v_digest, 'urgent', v_urgent);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_inbox_notify_candidates(timestamptz, integer) FROM PUBLIC, anon, authenticated, service_role;

-- clearlist_inbox_notify_candidates now.
CREATE FUNCTION public.inbox_notify_candidates(p_limit integer DEFAULT 200)
RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN public.clearlist_inbox_notify_candidates(now(), p_limit);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_notify_candidates(integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_notify_candidates(integer) TO service_role;

-- S2-13 records a notification of p_owner before sending it (the claim):
-- kind 'digest' with p_ref {local_day: "YYYY-MM-DD", items: n}, or 'urgent'
-- with p_ref {action_id, reason} (one of the owner's actions). Answers
-- {recorded: true, id} the first time and {recorded: false, id: null} when
-- it was already recorded (another sender has it: don't send). So a digest
-- goes at most once a day and an alert at most once (at most once: a send
-- that then fails is not retried; the item stays in the app and the next
-- digest). 'invalid_request' (22023) for a bad argument, 'not_found' (P0002)
-- for an action that isn't the owner's.
CREATE FUNCTION public.inbox_notify_record(p_owner uuid, p_kind text, p_ref jsonb)
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_import uuid;
  v_id bigint;
BEGIN
  IF p_owner IS NULL OR p_kind IS NULL OR p_kind NOT IN ('digest', 'urgent') OR jsonb_typeof(p_ref) IS DISTINCT FROM 'object'
     OR (p_kind = 'digest' AND (EXISTS (SELECT 1 FROM jsonb_object_keys(p_ref) k WHERE k NOT IN ('local_day', 'items'))
         OR jsonb_typeof(p_ref -> 'local_day') IS DISTINCT FROM 'string' OR public.clearlist_inbox_day_of(p_ref -> 'local_day') IS NULL
         OR p_ref ->> 'local_day' !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$'
         OR (p_ref ? 'items' AND (jsonb_typeof(p_ref -> 'items') <> 'number' OR p_ref ->> 'items' !~ '^[0-9]{1,5}$'))))
     OR (p_kind = 'urgent' AND (EXISTS (SELECT 1 FROM jsonb_object_keys(p_ref) k WHERE k NOT IN ('action_id', 'reason'))
         OR jsonb_typeof(p_ref -> 'action_id') IS DISTINCT FROM 'string'
         OR lower(p_ref ->> 'action_id') !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
         OR jsonb_typeof(p_ref -> 'reason') IS DISTINCT FROM 'string' OR p_ref ->> 'reason' !~ '^[a-z][a-z0-9_]{0,39}$')) THEN
    RAISE EXCEPTION 'Invalid notification record' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_kind = 'digest' THEN
    INSERT INTO public.inbox_notifications (owner_id, kind, digest_day, items)
    VALUES (p_owner, 'digest', (p_ref ->> 'local_day')::date, COALESCE((p_ref ->> 'items')::integer, 0))
    ON CONFLICT (owner_id, digest_day) WHERE kind = 'digest' DO NOTHING RETURNING id INTO v_id;
  ELSE
    SELECT a.import_id INTO v_import FROM public.inbox_actions a WHERE a.id = (p_ref ->> 'action_id')::uuid AND a.owner_id = p_owner;
    IF v_import IS NULL THEN
      RAISE EXCEPTION 'Inbox action not found' USING ERRCODE = 'P0002', HINT = 'not_found';
    END IF;
    INSERT INTO public.inbox_notifications (owner_id, kind, action_id, import_id, reason, items)
    VALUES (p_owner, 'urgent', (p_ref ->> 'action_id')::uuid, v_import, p_ref ->> 'reason', 1)
    ON CONFLICT (action_id, reason) WHERE kind = 'urgent' DO NOTHING RETURNING id INTO v_id;
  END IF;
  RETURN jsonb_build_object('recorded', v_id IS NOT NULL, 'id', v_id);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_notify_record(uuid, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_notify_record(uuid, text, jsonb) TO service_role;

-- ── The schedule (pg_cron, where it exists) ─────────────────────────────────

-- clearlist-inbox-retention at 23 minutes past every hour:
-- inbox_retention_purge(). Nothing is scheduled where pg_cron isn't
-- installed. (The storage purge queue is drained by the worker, not here.)
DO $$ BEGIN
  IF to_regprocedure('cron.schedule(text,text,text)') IS NOT NULL THEN
    EXECUTE 'SELECT cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = $1' USING 'clearlist-inbox-retention';
    EXECUTE 'SELECT cron.schedule($1, $2, $3)' USING 'clearlist-inbox-retention', '23 * * * *', 'SELECT public.inbox_retention_purge()';
  END IF;
END $$;
