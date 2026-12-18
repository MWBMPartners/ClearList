-- Smart Inbox, Part 1: learned rules (docs/universal-inbox/BRIEF.md §4 "Learning",
-- PLAN.md §8 "Learned rules", batch S2-01).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
-- Needs 20261218100000_inbox_core.
--
-- What it adds:
-- - inbox_rule_evidence: the user's own filing decisions and corrections,
--   one row per decided action and scope, written only when the owner's own
--   session moves an action (inbox_decide, inbox_undo). The worker, an
--   operator and an auto-filed action never write evidence;
-- - inbox_rules: one rule per scope (domain, signal, key), explicit (the
--   user stated it) or learned (from evidence), with its target, minimum
--   evidence, the counts behind it, its conflict state and its expiry;
-- - the device RPCs of the Learned Rules screen: list (each rule with its
--   state and an explanation), edit, disable, reset one, reset all, and make
--   a rule from an action;
-- - the service functions: record evidence, the rules as the policy step
--   reads them (S2-02), stamp a rule used, and the retention sweep, which
--   pg_cron runs daily where it exists.
-- The engine that applies rules is supabase/functions/_shared/inbox/rules.ts;
-- the SQL here learns and explains with the same thresholds and words
-- (supabase/tests/inbox-rules.test.mjs checks that the two agree).
--
-- Learning, in order:
-- - Scope. A decision teaches about what it can be matched by again: a
--   receipt's merchant (signal 'merchant'), and the host of the item's URL
--   (signal 'host': a link's URL, a recipe's source, or the page a booking or
--   receipt was shared from). Keys are normalised the same way as rules.ts.
-- - Target. Confirming or correcting files it ('file', with the learnable
--   fields: a link's list_hint); dismissing it is 'dismiss'; undoing it is
--   'undo', which only ever counts against a rule.
-- - Unconfirmed inferences are never preferences: evidence supports a target
--   only when the user approved the values (a confirmation or correction) or
--   when they are facts of a deterministic extraction (a dismissal of one).
--   A dismissal of a model's reading and every undo count only against.
-- - Window. Evidence counts for 180 days, then the sweep deletes it.
-- - Suggest at 3, act at min_evidence (5). A scope with no rule gets a
--   learned rule once its latest 3 choices are consistent (supporting, same
--   target): a suggestion. It acts by itself only with min_evidence
--   supporting choices and automation on (inbox_settings.auto_file and the
--   operator's 'auto_file' flag); otherwise it stays a suggestion.
-- - Conflict. Any counted choice with another target pauses a rule
--   (state 'conflict'). A learned rule re-learns from the latest run of 3
--   consistent choices, dropping what came before; an explicit rule is never
--   changed by behaviour: the user edits or resets it.
-- - Expiry. A learned rule expires 180 days after its 3rd most recent
--   supporting choice (it then has fewer than 3); an explicit one 180 days
--   after it was stated or last chosen again.
-- - Precedence (rules.ts): an active explicit rule, then an active learned
--   rule, then the policy's own (contextual) inference. Nothing is ever
--   trained across accounts: every row belongs to one owner.
--
-- Access (PLAN.md §2): RLS is on, with the restrictive "active account"
-- policy; owners read their own rows and write none; every write is a
-- SECURITY DEFINER function with an empty search_path. Refusals raise with
-- HINT = the error code, as in 20261218100200.
--
-- Step A. Non-destructive: two new tables, one trigger on inbox_actions (it
-- only reads the row and writes the new tables), new functions and one cron
-- job where pg_cron exists. No existing row, policy, grant or function changes.

-- ── Evidence ────────────────────────────────────────────────────────────────

-- One user decision about one action, per scope it can be matched by. A new
-- decision on the same action replaces its rows; sending an approved action
-- back to review removes them. action_id is provenance only (no foreign key):
-- evidence has its own 180-day retention, independent of the import's.
-- supports: the row may count for its target (see the header); otherwise it
-- only ever counts against a rule with another target.
CREATE TABLE public.inbox_rule_evidence (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  action_id uuid NOT NULL,
  kind text NOT NULL CONSTRAINT inbox_rule_evidence_kind_values CHECK (kind IN ('confirmed', 'corrected', 'dismissed', 'undone')),
  domain text NOT NULL CONSTRAINT inbox_rule_evidence_domain_values CHECK (domain IN ('booking', 'receipt', 'recipe', 'link')),
  signal text NOT NULL CONSTRAINT inbox_rule_evidence_signal_values CHECK (signal IN ('merchant', 'host')),
  value_key text NOT NULL CONSTRAINT inbox_rule_evidence_value_key_format
    CHECK (char_length(value_key) BETWEEN 2 AND 253 AND (signal <> 'host' OR value_key ~ '^[a-z0-9.-]+$')),
  label text NOT NULL CONSTRAINT inbox_rule_evidence_label_text
    CHECK (char_length(label) BETWEEN 1 AND 253 AND label !~ '[\u0001-\u001f\u007f-\u009f]'),
  outcome text NOT NULL CONSTRAINT inbox_rule_evidence_outcome_values CHECK (outcome IN ('file', 'dismiss', 'undo')),
  fields jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_rule_evidence_fields_shape
    CHECK (jsonb_typeof(fields) = 'object' AND octet_length(fields::text) <= 1024),
  supports boolean NOT NULL,
  decided_at timestamptz NOT NULL DEFAULT now() CONSTRAINT inbox_rule_evidence_decided_at_finite CHECK (isfinite(decided_at)),
  CONSTRAINT inbox_rule_evidence_action UNIQUE (action_id, signal),
  CONSTRAINT inbox_rule_evidence_undo CHECK (outcome <> 'undo' OR NOT supports),
  CONSTRAINT inbox_rule_evidence_fields_file CHECK (outcome = 'file' OR fields = '{}'::jsonb)
);
CREATE INDEX inbox_rule_evidence_scope ON public.inbox_rule_evidence (owner_id, domain, signal, value_key, decided_at);
CREATE INDEX inbox_rule_evidence_decided ON public.inbox_rule_evidence (decided_at);

-- ── Rules ───────────────────────────────────────────────────────────────────

-- One rule per scope and owner. The condition is (domain, signal,
-- value_key); label is how the app names it ("Tesco", "youtube.com"). The
-- target is outcome plus fields. counted_from: evidence before it no longer
-- counts (a learned rule counts from the run it learned from; an explicit
-- one from when the user last stated it). support, against, conflict_since,
-- last_evidence_at and expires_at are kept by clearlist_inbox_rule_learn
-- whenever the scope's evidence changes, and daily by the sweep; the state
-- (active, suggested, conflict, expired, disabled) is derived from them, the
-- caller's automation setting and the clock.
CREATE TABLE public.inbox_rules (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  origin text NOT NULL CONSTRAINT inbox_rules_origin_values CHECK (origin IN ('explicit', 'learned')),
  domain text NOT NULL CONSTRAINT inbox_rules_domain_values CHECK (domain IN ('booking', 'receipt', 'recipe', 'link')),
  signal text NOT NULL CONSTRAINT inbox_rules_signal_values CHECK (signal IN ('merchant', 'host')),
  value_key text NOT NULL CONSTRAINT inbox_rules_value_key_format
    CHECK (char_length(value_key) BETWEEN 2 AND 253 AND (signal <> 'host' OR value_key ~ '^[a-z0-9.-]+$')),
  label text NOT NULL CONSTRAINT inbox_rules_label_text
    CHECK (char_length(label) BETWEEN 1 AND 253 AND label !~ '[\u0001-\u001f\u007f-\u009f]'),
  outcome text NOT NULL CONSTRAINT inbox_rules_outcome_values CHECK (outcome IN ('file', 'dismiss')),
  fields jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_rules_fields_shape
    CHECK (jsonb_typeof(fields) = 'object' AND octet_length(fields::text) <= 1024),
  min_evidence integer NOT NULL DEFAULT 5 CONSTRAINT inbox_rules_min_evidence_range CHECK (min_evidence BETWEEN 3 AND 100),
  counted_from timestamptz NOT NULL CONSTRAINT inbox_rules_counted_from_finite CHECK (isfinite(counted_from)),
  support integer NOT NULL DEFAULT 0 CONSTRAINT inbox_rules_support_range CHECK (support >= 0),
  against integer NOT NULL DEFAULT 0 CONSTRAINT inbox_rules_against_range CHECK (against >= 0),
  conflict_since timestamptz,
  last_evidence_at timestamptz,
  expires_at timestamptz,
  disabled_at timestamptz,
  last_used_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  version integer NOT NULL DEFAULT 1 CONSTRAINT inbox_rules_version_range CHECK (version BETWEEN 1 AND 1000000),
  CONSTRAINT inbox_rules_scope UNIQUE (owner_id, domain, signal, value_key),
  CONSTRAINT inbox_rules_fields_file CHECK (outcome = 'file' OR fields = '{}'::jsonb),
  CONSTRAINT inbox_rules_conflict CHECK ((against > 0) = (conflict_since IS NOT NULL))
);

-- Rows keep their owner (the S1-01 trigger function).
CREATE TRIGGER inbox_rule_evidence_keep_owner BEFORE UPDATE OF owner_id ON public.inbox_rule_evidence
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner();
CREATE TRIGGER inbox_rules_keep_owner BEFORE UPDATE OF owner_id ON public.inbox_rules
  FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner();

-- ── Row-level security and grants ───────────────────────────────────────────

-- As 20261218100000: take back Supabase's default grants; the owner reads
-- their own rows and writes none; an account being deleted reads nothing.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_rule_evidence', 'inbox_rules'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('GRANT SELECT ON TABLE public.%I TO authenticated', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
    EXECUTE format('CREATE POLICY "%s: owner read" ON public.%I FOR SELECT TO authenticated USING (owner_id = (SELECT auth.uid()))', tab, tab);
  END LOOP;
END $$;
REVOKE ALL ON SEQUENCE public.inbox_rule_evidence_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.inbox_rule_evidence_id_seq TO service_role;

-- ── Internal helpers (no client or service EXECUTE) ─────────────────────────

-- The host a rule keys an http(s) URL by: the authority's host, ASCII letters
-- lower-cased, without a trailing dot or a leading "www."; null unless it is a
-- plain ASCII host name (rules.ts hostKey).
CREATE FUNCTION public.clearlist_inbox_rule_host(p_url text)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN char_length(h) <= 253 AND h ~ '^[a-z0-9]([a-z0-9-]*[a-z0-9])?(\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*$' THEN h END
  FROM (SELECT regexp_replace(regexp_replace(
          translate(substring(p_url FROM '^[hH][tT][tT][pP][sS]?://(?:[^/?#@]*@)?([^/?#:]*)'), 'ABCDEFGHIJKLMNOPQRSTUVWXYZ', 'abcdefghijklmnopqrstuvwxyz'),
          '\.$', ''), '^www\.', '') AS h) x;
$$;

-- A merchant's key: NFKC, lower case, letters and digits only, at most 100
-- characters; null under 2 (rules.ts merchantKey).
CREATE FUNCTION public.clearlist_inbox_rule_merchant(p_name text)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN char_length(k) >= 2 THEN left(k, 100) END
  FROM (SELECT regexp_replace(lower(normalize(p_name, NFKC)), '[^[:alnum:]]+', '', 'g') AS k) x;
$$;

-- How the app names a scope: control characters removed, spaces trimmed, at
-- most 100 characters; null when nothing is left (rules.ts ruleLabel).
CREATE FUNCTION public.clearlist_inbox_rule_label(p_text text)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT NULLIF(rtrim(left(btrim(regexp_replace(p_text, '[\u0001-\u001f\u007f-\u009f]', '', 'g'), ' '), 100), ' '), '');
$$;

-- The scopes an action can be matched by, most specific first: a receipt's
-- merchant, then the host of the item's URL (a link's url, a recipe's
-- source_url or else the import's URL, otherwise the import's URL, which is
-- its url or the page it was shared from). Kinds outside Actions v1 have none
-- (rules.ts scopesOf).
CREATE FUNCTION public.clearlist_inbox_rule_scopes(p_kind text, p_payload jsonb, p_import_url text)
RETURNS TABLE (domain text, signal text, value_key text, label text)
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  WITH k AS (
    SELECT CASE p_kind WHEN 'trip.add_plans' THEN 'booking' WHEN 'receipt.create' THEN 'receipt' WHEN 'recipe.create' THEN 'recipe'
                       WHEN 'list.add_link' THEN 'link' END AS domain,
           CASE WHEN p_kind = 'receipt.create' AND jsonb_typeof(p_payload -> 'merchant') = 'string' THEN p_payload ->> 'merchant' END AS merchant,
           CASE p_kind
             WHEN 'list.add_link' THEN CASE WHEN jsonb_typeof(p_payload -> 'url') = 'string' THEN p_payload ->> 'url' END
             WHEN 'recipe.create' THEN COALESCE(CASE WHEN jsonb_typeof(p_payload -> 'source_url') = 'string' THEN p_payload ->> 'source_url' END, p_import_url)
             ELSE p_import_url END AS url
  ), s AS (
    SELECT k.domain, 'merchant' AS signal, public.clearlist_inbox_rule_merchant(k.merchant) AS value_key,
           public.clearlist_inbox_rule_label(k.merchant) AS label, 1 AS n FROM k
    UNION ALL
    SELECT k.domain, 'host', public.clearlist_inbox_rule_host(k.url), public.clearlist_inbox_rule_host(k.url), 2 FROM k
  )
  SELECT s.domain, s.signal, s.value_key, s.label FROM s
  WHERE s.domain IS NOT NULL AND s.value_key IS NOT NULL AND s.label IS NOT NULL ORDER BY s.n;
$$;

-- The learnable fields a filing decision sets: a link's list_hint (1 to 200
-- characters, no control character); {} otherwise (rules.ts fieldsOf).
CREATE FUNCTION public.clearlist_inbox_rule_fields(p_kind text, p_payload jsonb)
RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_kind = 'list.add_link' AND jsonb_typeof(p_payload -> 'list_hint') = 'string'
                   AND char_length(p_payload ->> 'list_hint') BETWEEN 1 AND 200
                   AND (p_payload ->> 'list_hint') !~ '[\u0001-\u001f\u007f-\u009f]'
              THEN jsonb_build_object('list_hint', p_payload -> 'list_hint') ELSE '{}'::jsonb END;
$$;

-- Whether rules may act by themselves for p_user: their own opt-in
-- (inbox_settings.auto_file) and the operator's 'auto_file' flag, the same
-- gates the policy needs (PLAN.md §8).
CREATE FUNCTION public.clearlist_inbox_rule_automation(p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SET search_path = '' AS $$
  SELECT COALESCE((SELECT s.auto_file FROM public.inbox_settings s WHERE s.owner_id = p_user), false)
     AND public.inbox_flag_on('auto_file', p_user);
$$;

-- Learns and refreshes one scope of p_owner at p_now (rules.ts learn and
-- summarise). Counted evidence is the scope's within the 180-day window and
-- from the rule's counted_from on. The latest run is the newest counted
-- evidence back to the newest one that doesn't support the same target.
-- 1. No rule, or a learned rule the user hasn't turned off: a run of 3 or more
--    creates a learned rule, or re-learns one whose target differs or that
--    has counted evidence against it (target, label and counted_from then
--    come from the run; version + 1). An explicit or disabled rule is never
--    changed here.
-- 2. The rule's counts, conflict and expiry are recomputed (no new version).
-- Returns the scope's rule id, or null when it has none.
CREATE FUNCTION public.clearlist_inbox_rule_learn(p_owner uuid, p_domain text, p_signal text, p_key text, p_now timestamptz DEFAULT now())
RETURNS uuid
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_rule public.inbox_rules%ROWTYPE;
  v_since timestamptz := p_now - interval '4320 hours';
  v_outcome text;
  v_fields jsonb;
  v_label text;
  v_start timestamptz;
  v_length integer;
BEGIN
  SELECT * INTO v_rule FROM public.inbox_rules r
  WHERE r.owner_id = p_owner AND r.domain = p_domain AND r.signal = p_signal AND r.value_key = p_key FOR UPDATE;

  IF v_rule.id IS NULL OR (v_rule.origin = 'learned' AND v_rule.disabled_at IS NULL) THEN
    WITH ev AS (
      SELECT e.outcome, e.fields, e.label, e.supports, e.decided_at, row_number() OVER (ORDER BY e.decided_at DESC, e.id DESC) AS rn
      FROM public.inbox_rule_evidence e
      WHERE e.owner_id = p_owner AND e.domain = p_domain AND e.signal = p_signal AND e.value_key = p_key
        AND e.decided_at > v_since AND e.decided_at <= p_now AND e.decided_at >= COALESCE(v_rule.counted_from, '-infinity'::timestamptz)
    ), head AS (
      SELECT ev.* FROM ev WHERE ev.rn = 1 AND ev.supports
    ), brk AS (
      SELECT min(ev.rn) AS rn FROM ev, head WHERE NOT ev.supports OR ev.outcome <> head.outcome OR ev.fields <> head.fields
    )
    SELECT head.outcome, head.fields, head.label,
           (SELECT min(ev.decided_at) FROM ev, brk WHERE ev.rn < COALESCE(brk.rn, 2147483647)),
           (SELECT count(*)::integer FROM ev, brk WHERE ev.rn < COALESCE(brk.rn, 2147483647))
    INTO v_outcome, v_fields, v_label, v_start, v_length
    FROM head;

    IF COALESCE(v_length, 0) >= 3 THEN
      IF v_rule.id IS NULL THEN
        INSERT INTO public.inbox_rules (owner_id, origin, domain, signal, value_key, label, outcome, fields, counted_from, created_at, updated_at)
        VALUES (p_owner, 'learned', p_domain, p_signal, p_key, v_label, v_outcome, v_fields, v_start, p_now, p_now)
        RETURNING * INTO v_rule;
      ELSIF v_rule.outcome <> v_outcome OR v_rule.fields <> v_fields OR EXISTS (
          SELECT 1 FROM public.inbox_rule_evidence e
          WHERE e.owner_id = p_owner AND e.domain = p_domain AND e.signal = p_signal AND e.value_key = p_key
            AND e.decided_at > v_since AND e.decided_at >= v_rule.counted_from AND e.decided_at < v_start
            AND (e.outcome <> v_rule.outcome OR e.fields <> v_rule.fields)) THEN
        UPDATE public.inbox_rules r SET outcome = v_outcome, fields = v_fields, label = v_label, counted_from = v_start,
          version = r.version + 1, updated_at = p_now
        WHERE r.id = v_rule.id RETURNING * INTO v_rule;
      END IF;
    END IF;
  END IF;

  IF v_rule.id IS NULL THEN
    RETURN NULL;
  END IF;
  UPDATE public.inbox_rules r SET support = s.support, against = s.against, conflict_since = s.conflict_since,
    last_evidence_at = s.last_at,
    expires_at = CASE WHEN r.origin = 'explicit' THEN greatest(r.counted_from, s.last_support_at) + interval '4320 hours'
                      ELSE s.third_support_at + interval '4320 hours' END
  FROM (
    SELECT count(*) FILTER (WHERE c.supports AND c.agrees)::integer AS support,
           count(*) FILTER (WHERE NOT c.agrees)::integer AS against,
           min(c.decided_at) FILTER (WHERE NOT c.agrees) AS conflict_since,
           max(c.decided_at) AS last_at,
           max(c.decided_at) FILTER (WHERE c.supports AND c.agrees) AS last_support_at,
           (SELECT c3.decided_at FROM (
              SELECT e.decided_at, e.id FROM public.inbox_rule_evidence e
              WHERE e.owner_id = p_owner AND e.domain = p_domain AND e.signal = p_signal AND e.value_key = p_key
                AND e.decided_at > v_since AND e.decided_at <= p_now AND e.decided_at >= v_rule.counted_from
                AND e.supports AND e.outcome = v_rule.outcome AND e.fields = v_rule.fields) c3
            ORDER BY c3.decided_at DESC, c3.id DESC OFFSET 2 LIMIT 1) AS third_support_at
    FROM (
      SELECT e.decided_at, e.supports, (e.outcome = v_rule.outcome AND e.fields = v_rule.fields) AS agrees
      FROM public.inbox_rule_evidence e
      WHERE e.owner_id = p_owner AND e.domain = p_domain AND e.signal = p_signal AND e.value_key = p_key
        AND e.decided_at > v_since AND e.decided_at <= p_now AND e.decided_at >= v_rule.counted_from) c
  ) s
  WHERE r.id = v_rule.id;
  RETURN v_rule.id;
END;
$$;

-- A rule's state at p_now (rules.ts ruleState): disabled; expired (no expiry
-- yet, or past it); conflict (any counted choice against it); active (an
-- explicit rule, or a learned one with min_evidence supporting choices while
-- automation is on); otherwise suggested.
CREATE FUNCTION public.clearlist_inbox_rule_state(p_rule public.inbox_rules, p_automation boolean, p_now timestamptz)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE
    WHEN p_rule.disabled_at IS NOT NULL THEN 'disabled'
    WHEN p_rule.expires_at IS NULL OR p_now >= p_rule.expires_at THEN 'expired'
    WHEN p_rule.against > 0 THEN 'conflict'
    WHEN p_rule.origin = 'explicit' THEN 'active'
    WHEN p_rule.support >= p_rule.min_evidence AND p_automation THEN 'active'
    ELSE 'suggested' END;
$$;

-- A rule's explanation in the app's words (rules.ts explainRule, word for
-- word): what it does, why, and until when.
CREATE FUNCTION public.clearlist_inbox_rule_explain(p_rule public.inbox_rules, p_automation boolean, p_now timestamptz)
RETURNS text
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN p_rule.origin = 'explicit' THEN 'Your rule for ' || x.subject || ': ' || x.action || '.'
              ELSE 'Learned from ' || p_rule.support || ' matching choice' || CASE WHEN p_rule.support = 1 THEN '' ELSE 's' END
                   || ' for ' || x.subject || ': ' || x.action || '.' END
    || ' ' || CASE x.state
      WHEN 'disabled' THEN 'Turned off: it isn''t used or suggested.'
      WHEN 'expired' THEN CASE WHEN p_rule.origin = 'learned' THEN 'Expired: fewer than 3 matching choices in the last 180 days.'
        WHEN p_rule.expires_at IS NULL THEN 'Expired: confirm it to use it again.'
        ELSE 'Expired on ' || to_char(p_rule.expires_at AT TIME ZONE 'UTC', 'FMDD FMMonth YYYY') || ': confirm it to use it again.' END
      WHEN 'conflict' THEN 'Paused: ' || p_rule.against || CASE WHEN p_rule.against = 1 THEN ' choice' ELSE ' choices' END
        || ' went against it. Edit or reset it to use it again.'
      WHEN 'active' THEN CASE
        WHEN p_rule.outcome = 'dismiss' THEN 'Shown as a suggestion: nothing is dismissed for you.'
        WHEN p_automation THEN 'Filed without asking while automatic filing is on.'
        ELSE 'You still confirm each one while automatic filing is off.' END
      ELSE CASE WHEN p_rule.support < p_rule.min_evidence
        THEN 'Only a suggestion until you make this choice '
          || CASE p_rule.min_evidence - p_rule.support WHEN 1 THEN 'once' WHEN 2 THEN 'twice' ELSE (p_rule.min_evidence - p_rule.support) || ' times' END
          || ' more' || CASE WHEN p_automation THEN '' ELSE ' and turn on automatic filing' END || '.'
        ELSE 'Only a suggestion while automatic filing is off.' END END
    || CASE WHEN x.state IN ('active', 'suggested')
         THEN ' It expires on ' || to_char(p_rule.expires_at AT TIME ZONE 'UTC', 'FMDD FMMonth YYYY') || ' unless you make this choice again.'
         ELSE '' END
  FROM (SELECT public.clearlist_inbox_rule_state(p_rule, p_automation, p_now) AS state,
               CASE p_rule.domain WHEN 'booking' THEN 'bookings' WHEN 'receipt' THEN 'receipts' WHEN 'recipe' THEN 'recipes' ELSE 'links' END
                 || ' from ' || p_rule.label AS subject,
               CASE WHEN p_rule.outcome = 'dismiss' THEN 'dismiss them'
                    WHEN p_rule.fields ? 'list_hint' THEN 'file them in “' || (p_rule.fields ->> 'list_hint') || '”'
                    ELSE 'file them' END AS action) x;
$$;

-- A rule as the app and the policy step read it, at p_now: every column but
-- owner_id and counted_from, plus its state, how many more supporting choices
-- it needs to act by itself (needed) and its explanation.
CREATE FUNCTION public.clearlist_inbox_rule_view(p_rule public.inbox_rules, p_automation boolean, p_now timestamptz)
RETURNS jsonb
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT jsonb_build_object(
    'id', p_rule.id, 'origin', p_rule.origin, 'domain', p_rule.domain, 'signal', p_rule.signal, 'value_key', p_rule.value_key,
    'label', p_rule.label, 'outcome', p_rule.outcome, 'fields', p_rule.fields, 'min_evidence', p_rule.min_evidence,
    'support', p_rule.support, 'against', p_rule.against, 'conflict_since', p_rule.conflict_since,
    'last_evidence_at', p_rule.last_evidence_at, 'expires_at', p_rule.expires_at, 'disabled_at', p_rule.disabled_at,
    'last_used_at', p_rule.last_used_at, 'created_at', p_rule.created_at, 'updated_at', p_rule.updated_at, 'version', p_rule.version,
    'state', public.clearlist_inbox_rule_state(p_rule, p_automation, p_now),
    'needed', CASE WHEN p_rule.origin = 'learned' THEN greatest(p_rule.min_evidence - p_rule.support, 0) ELSE 0 END,
    'explanation', public.clearlist_inbox_rule_explain(p_rule, p_automation, p_now));
$$;

-- Locks rule p_rule of p_owner for a change and returns it, after the
-- owner's learning lock (the order every rules writer takes). Another
-- account's rule and no rule are the same 'not_found' (P0002).
CREATE FUNCTION public.clearlist_inbox_rule_lock(p_rule uuid, p_owner uuid)
RETURNS public.inbox_rules
LANGUAGE plpgsql VOLATILE SET search_path = '' AS $$
DECLARE
  v_rule public.inbox_rules%ROWTYPE;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-rules:' || p_owner::text, 0));
  SELECT * INTO v_rule FROM public.inbox_rules r WHERE r.id = p_rule AND r.owner_id = p_owner FOR UPDATE;
  IF v_rule.id IS NULL THEN
    RAISE EXCEPTION 'Inbox rule not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  RETURN v_rule;
END;
$$;

-- Whether p_fields is a valid learnable-fields object for p_domain and
-- p_outcome: a 'dismiss' target has none; a link may set list_hint (1 to 200
-- characters, no control character); nothing else is learnable.
CREATE FUNCTION public.clearlist_inbox_rule_fields_ok(p_domain text, p_outcome text, p_fields jsonb)
RETURNS boolean
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT p_fields IS NOT NULL AND jsonb_typeof(p_fields) = 'object'
    AND (p_fields = '{}'::jsonb OR (
      p_outcome = 'file' AND p_domain = 'link'
      AND NOT EXISTS (SELECT 1 FROM jsonb_object_keys(p_fields) k WHERE k <> 'list_hint')
      AND jsonb_typeof(p_fields -> 'list_hint') = 'string'
      AND char_length(p_fields ->> 'list_hint') BETWEEN 1 AND 200
      AND (p_fields ->> 'list_hint') !~ '[\u0001-\u001f\u007f-\u009f]'));
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_inbox_rule_host(text)', 'clearlist_inbox_rule_merchant(text)', 'clearlist_inbox_rule_label(text)',
    'clearlist_inbox_rule_scopes(text,jsonb,text)', 'clearlist_inbox_rule_fields(text,jsonb)', 'clearlist_inbox_rule_automation(uuid)',
    'clearlist_inbox_rule_learn(uuid,text,text,text,timestamptz)', 'clearlist_inbox_rule_state(public.inbox_rules,boolean,timestamptz)',
    'clearlist_inbox_rule_explain(public.inbox_rules,boolean,timestamptz)', 'clearlist_inbox_rule_view(public.inbox_rules,boolean,timestamptz)',
    'clearlist_inbox_rule_lock(uuid,uuid)', 'clearlist_inbox_rule_fields_ok(text,text,jsonb)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated, service_role', fn);
  END LOOP;
END $$;

-- ── Recording evidence (service role, and the trigger) ──────────────────────

-- Records the owner's decision p_kind on action p_action as evidence, and
-- learns from it: 'confirmed' or 'corrected' (filed, with the learnable
-- fields of the payload as it now stands), 'dismissed', 'undone', or
-- 'withdrawn' (an approval sent back to review: its evidence is removed).
-- The action's earlier evidence is replaced, so one decision counts once.
-- Nothing is recorded for an action that doesn't exist, has no scope, or
-- whose owner's account is being deleted. Returns the rows written.
CREATE FUNCTION public.inbox_record_rule_evidence(p_action uuid, p_kind text)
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
    SELECT COALESCE(i.url, CASE WHEN jsonb_typeof(i.source -> 'url') = 'string' THEN i.source ->> 'url' END) INTO v_url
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

-- The hook on inbox_actions. Only the owner's own session teaches (auth.uid()
-- is the action's owner: inbox_decide and inbox_undo); the worker, operators
-- and auto-approval never do. proposed -> approved unchanged: confirmed;
-- -> approved with another payload: corrected; -> dismissed: dismissed;
-- applied -> undone: undone; approved -> proposed: withdrawn. Learning is
-- best effort: a failure here never stops the decision it follows.
CREATE FUNCTION public.inbox_rule_evidence_hook()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
DECLARE
  v_kind text;
BEGIN
  IF auth.uid() IS DISTINCT FROM NEW.owner_id THEN
    RETURN NULL;
  END IF;
  v_kind := CASE
    WHEN NEW.state = 'approved' AND OLD.state = 'proposed' AND (NEW.payload - 'new_ids') = (OLD.payload - 'new_ids') THEN 'confirmed'
    WHEN NEW.state = 'approved' AND OLD.state IN ('proposed', 'approved') THEN 'corrected'
    WHEN NEW.state = 'dismissed' AND OLD.state IN ('proposed', 'approved') THEN 'dismissed'
    WHEN NEW.state = 'undone' AND OLD.state = 'applied' THEN 'undone'
    WHEN NEW.state = 'proposed' AND OLD.state = 'approved' THEN 'withdrawn' END;
  IF v_kind IS NOT NULL THEN
    BEGIN
      PERFORM public.inbox_record_rule_evidence(NEW.id, v_kind);
    EXCEPTION WHEN OTHERS THEN
      NULL;
    END;
  END IF;
  RETURN NULL;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls it directly.
REVOKE ALL ON FUNCTION public.inbox_rule_evidence_hook() FROM PUBLIC, anon, authenticated, service_role;
CREATE TRIGGER inbox_actions_rule_evidence AFTER UPDATE OF state, payload ON public.inbox_actions
  FOR EACH ROW WHEN (OLD.state IS DISTINCT FROM NEW.state OR OLD.payload IS DISTINCT FROM NEW.payload)
  EXECUTE FUNCTION public.inbox_rule_evidence_hook();

-- ── The policy step's reads (service role) ──────────────────────────────────

-- p_owner's rules as the policy step reads them (S2-02 passes them to
-- rules.ts decideRules): {automation, rules: [view]}, oldest first. An
-- account being deleted has none.
CREATE FUNCTION public.inbox_rules_for(p_owner uuid)
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_auto boolean;
BEGIN
  IF p_owner IS NULL OR NOT public.clearlist_user_active(p_owner) THEN
    RETURN json_build_object('automation', false, 'rules', '[]'::json);
  END IF;
  v_auto := public.clearlist_inbox_rule_automation(p_owner);
  RETURN json_build_object('automation', v_auto,
    'rules', COALESCE((SELECT jsonb_agg(public.clearlist_inbox_rule_view(r, v_auto, now()) ORDER BY r.created_at, r.id)
                       FROM public.inbox_rules r WHERE r.owner_id = p_owner), '[]'::jsonb));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rules_for(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_rules_for(uuid) TO service_role;

-- The policy step applied rule p_rule of p_owner: stamps last_used_at (no new
-- version). Whether it was found.
CREATE FUNCTION public.inbox_rule_used(p_owner uuid, p_rule uuid)
RETURNS boolean
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  UPDATE public.inbox_rules r SET last_used_at = now() WHERE r.id = p_rule AND r.owner_id = p_owner;
  RETURN FOUND;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rule_used(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_rule_used(uuid, uuid) TO service_role;

-- ── Retention (service role; pg_cron daily) ─────────────────────────────────

-- In order:
-- 1. evidence older than the 180-day window is deleted (at most 10,000 rows
--    a run), and the rules of its scopes refreshed;
-- 2. learned rules nothing supports any more are deleted (not ones the user
--    turned off: those keep the scope from being suggested again);
-- 3. rules turned off a year ago, and explicit rules expired a year ago, are
--    deleted.
-- Returns {evidence, refreshed, rules}.
CREATE FUNCTION public.inbox_rules_sweep()
RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_scopes jsonb;
  v_scope record;
  v_evidence integer := 0;
  v_refreshed integer := 0;
  v_rules integer := 0;
  v_n integer;
BEGIN
  WITH gone AS (
    DELETE FROM public.inbox_rule_evidence e WHERE e.id IN (
      SELECT o.id FROM public.inbox_rule_evidence o WHERE o.decided_at <= now() - interval '4320 hours' ORDER BY o.decided_at, o.id LIMIT 10000)
    RETURNING e.owner_id, e.domain, e.signal, e.value_key)
  SELECT count(*), COALESCE(jsonb_agg(DISTINCT jsonb_build_object('owner_id', g.owner_id, 'domain', g.domain, 'signal', g.signal,
           'value_key', g.value_key)), '[]'::jsonb)
  INTO v_evidence, v_scopes FROM gone g;
  FOR v_scope IN SELECT (x ->> 'owner_id')::uuid AS owner_id, x ->> 'domain' AS domain, x ->> 'signal' AS signal, x ->> 'value_key' AS value_key
                 FROM jsonb_array_elements(v_scopes) x LOOP
    PERFORM pg_advisory_xact_lock(hashtextextended('inbox-rules:' || v_scope.owner_id::text, 0));
    IF public.clearlist_inbox_rule_learn(v_scope.owner_id, v_scope.domain, v_scope.signal, v_scope.value_key) IS NOT NULL THEN
      v_refreshed := v_refreshed + 1;
    END IF;
  END LOOP;

  DELETE FROM public.inbox_rules r
  WHERE (r.origin = 'learned' AND r.disabled_at IS NULL AND r.support = 0 AND (r.expires_at IS NULL OR r.expires_at <= now()))
     OR r.disabled_at <= now() - interval '8760 hours'
     OR (r.origin = 'explicit' AND r.expires_at <= now() - interval '8760 hours');
  GET DIAGNOSTICS v_n = ROW_COUNT;
  v_rules := v_n;
  RETURN jsonb_build_object('evidence', v_evidence, 'refreshed', v_refreshed, 'rules', v_rules);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rules_sweep() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_rules_sweep() TO service_role;

-- ── Device RPCs (authenticated clients) ─────────────────────────────────────
--
-- Refusals raise with HINT = the error code, and a JSON DETAIL where it helps:
-- - 'account_unavailable' (42501): no session, or the account's deletion has started;
-- - 'invalid_request' (22023): a missing or malformed argument, or fields the rule's domain can't learn;
-- - 'not_found' (P0002): no such rule or action of the caller's (another account's is the same);
-- - 'stale_version' (P0001): DETAIL {"version", "state"} as they are now;
-- - 'no_scope' (P0001): the action has nothing a rule can match.
-- The writers answer {rule} (the rule as inbox_rules shows it), except the resets.

-- The caller's rules for the Learned Rules screen, newest first:
-- {automation, thresholds: {suggest, activate, window_days}, rules: [rule]}.
-- A rule is {id, origin, domain, signal, value_key, label, outcome, fields,
-- min_evidence, support, against, conflict_since, last_evidence_at,
-- expires_at, disabled_at, last_used_at, created_at, updated_at, version,
-- state, needed, explanation}.
CREATE FUNCTION public.inbox_rules()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_auto boolean;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  v_auto := public.clearlist_inbox_rule_automation(v_uid);
  RETURN json_build_object('automation', v_auto,
    'thresholds', json_build_object('suggest', 3, 'activate', 5, 'window_days', 180),
    'rules', COALESCE((SELECT jsonb_agg(public.clearlist_inbox_rule_view(r, v_auto, now()) ORDER BY r.created_at DESC, r.id)
                       FROM public.inbox_rules r WHERE r.owner_id = v_uid), '[]'::jsonb));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rules() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rules() TO authenticated;

-- The user states rule p_rule, read at version p_version: p_changes holds
-- any of outcome ('file' or 'dismiss') and fields (the learnable fields: a
-- link's list_hint; {} clears them; a 'dismiss' target has none); {} keeps
-- the target as it is (accepting a suggestion, or confirming a paused or
-- expired rule). The rule becomes explicit and counts from now, so earlier
-- choices against it no longer pause it, and it expires 180 days on. A
-- turned-off rule stays off.
CREATE FUNCTION public.inbox_rule_edit(p_rule uuid, p_version integer, p_changes jsonb DEFAULT '{}'::jsonb)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rule public.inbox_rules%ROWTYPE;
  v_outcome text;
  v_fields jsonb;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_rule IS NULL OR p_version IS NULL OR p_changes IS NULL OR jsonb_typeof(p_changes) <> 'object'
     OR EXISTS (SELECT 1 FROM jsonb_object_keys(p_changes) k WHERE k NOT IN ('outcome', 'fields'))
     OR (p_changes ? 'outcome' AND (jsonb_typeof(p_changes -> 'outcome') <> 'string' OR p_changes ->> 'outcome' NOT IN ('file', 'dismiss')))
     OR (p_changes ? 'fields' AND jsonb_typeof(p_changes -> 'fields') <> 'object') THEN
    RAISE EXCEPTION 'Invalid inbox rule change' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_rule := public.clearlist_inbox_rule_lock(p_rule, v_uid);
  IF v_rule.version <> p_version THEN
    RAISE EXCEPTION 'The inbox rule has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_rule.version,
                                 'state', public.clearlist_inbox_rule_state(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()))::text;
  END IF;
  v_outcome := COALESCE(p_changes ->> 'outcome', v_rule.outcome);
  v_fields := CASE WHEN p_changes ? 'fields' THEN p_changes -> 'fields' WHEN v_outcome = 'dismiss' THEN '{}'::jsonb ELSE v_rule.fields END;
  IF NOT public.clearlist_inbox_rule_fields_ok(v_rule.domain, v_outcome, v_fields) THEN
    RAISE EXCEPTION 'Invalid inbox rule change' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.inbox_rules r SET origin = 'explicit', outcome = v_outcome, fields = v_fields, counted_from = now(),
    version = r.version + 1, updated_at = now()
  WHERE r.id = v_rule.id;
  PERFORM public.clearlist_inbox_rule_learn(v_uid, v_rule.domain, v_rule.signal, v_rule.value_key);
  SELECT * INTO v_rule FROM public.inbox_rules r WHERE r.id = p_rule;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'rule.edited', jsonb_build_object('rule_id', v_rule.id, 'version', v_rule.version));
  RETURN json_build_object('rule', public.clearlist_inbox_rule_view(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rule_edit(uuid, integer, jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rule_edit(uuid, integer, jsonb) TO authenticated;

-- Turns rule p_rule, read at version p_version, off (p_disabled true: it is
-- neither used nor suggested, and its scope isn't learned again while it is
-- kept) or back on. Asking for the state it is already in changes nothing.
CREATE FUNCTION public.inbox_rule_disable(p_rule uuid, p_version integer, p_disabled boolean DEFAULT true)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rule public.inbox_rules%ROWTYPE;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_rule IS NULL OR p_version IS NULL OR p_disabled IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox rule change' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_rule := public.clearlist_inbox_rule_lock(p_rule, v_uid);
  IF v_rule.version <> p_version THEN
    RAISE EXCEPTION 'The inbox rule has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_rule.version,
                                 'state', public.clearlist_inbox_rule_state(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()))::text;
  END IF;
  IF (v_rule.disabled_at IS NOT NULL) <> p_disabled THEN
    UPDATE public.inbox_rules r SET disabled_at = CASE WHEN p_disabled THEN now() END, version = r.version + 1, updated_at = now()
    WHERE r.id = v_rule.id RETURNING * INTO v_rule;
    PERFORM public.inbox_record_event(v_uid, NULL, 'user', CASE WHEN p_disabled THEN 'rule.disabled' ELSE 'rule.enabled' END,
      jsonb_build_object('rule_id', v_rule.id, 'version', v_rule.version));
  END IF;
  RETURN json_build_object('rule', public.clearlist_inbox_rule_view(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()));
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rule_disable(uuid, integer, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rule_disable(uuid, integer, boolean) TO authenticated;

-- Forgets rule p_rule, read at version p_version: the rule and every piece
-- of evidence in its scope are deleted, so learning there starts over.
-- {rule_id, evidence}. A repeat is 'not_found' (the rule is gone).
CREATE FUNCTION public.inbox_rule_reset(p_rule uuid, p_version integer)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rule public.inbox_rules%ROWTYPE;
  v_evidence integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_rule IS NULL OR p_version IS NULL THEN
    RAISE EXCEPTION 'Invalid inbox rule reset' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_rule := public.clearlist_inbox_rule_lock(p_rule, v_uid);
  IF v_rule.version <> p_version THEN
    RAISE EXCEPTION 'The inbox rule has changed' USING ERRCODE = 'P0001', HINT = 'stale_version',
      DETAIL = json_build_object('version', v_rule.version,
                                 'state', public.clearlist_inbox_rule_state(v_rule, public.clearlist_inbox_rule_automation(v_uid), now()))::text;
  END IF;
  DELETE FROM public.inbox_rule_evidence e
  WHERE e.owner_id = v_uid AND e.domain = v_rule.domain AND e.signal = v_rule.signal AND e.value_key = v_rule.value_key;
  GET DIAGNOSTICS v_evidence = ROW_COUNT;
  DELETE FROM public.inbox_rules r WHERE r.id = v_rule.id;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'rule.reset', jsonb_build_object('rule_id', v_rule.id, 'evidence', v_evidence));
  RETURN json_build_object('rule_id', v_rule.id, 'evidence', v_evidence);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rule_reset(uuid, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rule_reset(uuid, integer) TO authenticated;

-- Forgets every rule and every piece of evidence of the caller: {rules, evidence}.
CREATE FUNCTION public.inbox_rules_reset()
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_rules integer;
  v_evidence integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-rules:' || v_uid::text, 0));
  DELETE FROM public.inbox_rule_evidence e WHERE e.owner_id = v_uid;
  GET DIAGNOSTICS v_evidence = ROW_COUNT;
  DELETE FROM public.inbox_rules r WHERE r.owner_id = v_uid;
  GET DIAGNOSTICS v_rules = ROW_COUNT;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'rules.reset', jsonb_build_object('rules', v_rules, 'evidence', v_evidence));
  RETURN json_build_object('rules', v_rules, 'evidence', v_evidence);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_rules_reset() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_rules_reset() TO authenticated;

-- The user makes a rule from their action p_action ("always do this"): an
-- explicit rule with target p_outcome and p_fields (as inbox_rule_edit) for
-- the action's most specific scope, created, or replacing the scope's rule
-- and turning it back on. The server derives the scope; the app never names
-- one. 'no_scope' when the action has none.
CREATE FUNCTION public.inbox_rule_from_action(p_action uuid, p_outcome text, p_fields jsonb DEFAULT '{}'::jsonb)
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
  SELECT COALESCE(i.url, CASE WHEN jsonb_typeof(i.source -> 'url') = 'string' THEN i.source ->> 'url' END) INTO v_url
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

-- ── The schedule (pg_cron, where it exists) ─────────────────────────────────

-- clearlist-inbox-rules-sweep at 03:17 UTC daily: inbox_rules_sweep().
-- Nothing is scheduled where pg_cron isn't installed.
DO $$ BEGIN
  IF to_regprocedure('cron.schedule(text,text,text)') IS NOT NULL THEN
    EXECUTE 'SELECT cron.unschedule(j.jobid) FROM cron.job j WHERE j.jobname = $1' USING 'clearlist-inbox-rules-sweep';
    EXECUTE 'SELECT cron.schedule($1, $2, $3)' USING 'clearlist-inbox-rules-sweep', '17 3 * * *', 'SELECT public.inbox_rules_sweep()';
  END IF;
END $$;
