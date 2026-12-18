-- Smart Inbox, Part 1: the core schema, row-level security and private storage
-- (docs/universal-inbox/PLAN.md §2 and §4, batch S1-01).
--
-- NOT APPLIED to any database. Until the inbox ships, a fix goes in a later
-- migration (PLAN.md §10); this file is never edited once merged.
--
-- What it adds:
-- - the per-user inbox tables: imports, attachments, extraction history,
--   proposed actions, audit events, settings and capture keys;
-- - the operator tables: flags (off | beta | on), beta users and the one
--   ops row (caps, the GBP rate, model ids and the AI circuit breaker);
-- - the private bucket inbox-private and a restrictive storage policy that
--   keeps every client out of it;
-- - capture keys: register (the secret is returned once and only its SHA-256
--   is kept), revoke, and the service-only resolve the ingest function uses;
-- - the settings and consent RPCs;
-- - the account-deletion hooks: every table cascades from auth.users, and
--   clearlist_deletion_storage also lists the user's inbox-private prefix.
-- The queue, the ledger, tiers and grants (S1-02), the device RPCs (S1-06)
-- and learned rules (S2-01) come in later files.
--
-- Access model (PLAN.md §2 "RLS, for every table"): RLS is on everywhere.
-- Authenticated users may only SELECT their own rows, and never insert,
-- update or delete; anon gets nothing. Every client write is a SECURITY
-- DEFINER RPC that pins auth.uid() and an empty search_path. The Edge
-- functions use the service role, which keeps plain DML; service-only
-- functions grant EXECUTE to service_role alone. Every table also carries the
-- restrictive "clearlist: active account" policy, so an account whose
-- deletion has started reads nothing, its own rows included.
--
-- Step A. Non-destructive: new tables, functions, one bucket and one storage
-- policy; clearlist_deletion_storage is replaced in place with one more
-- branch. No existing row, policy or grant changes.

-- ── Imports ─────────────────────────────────────────────────────────────────

-- One shared item (a text, a URL or a file) of one capture. A capture of N
-- items is N imports with the same capture_id (PLAN.md §0 decision 3). The
-- owner comes from the authenticated token, never from the envelope.
-- channel: the public app channels and the trusted-only test_synthetic.
-- 'email' is reserved for Part 2 and refused here until Part 2 widens it.
-- status: PLAN.md §1's server states ("Saved on Device" and "Uploading" exist
-- only on the device). last_error is a short error code, never free text.
CREATE TABLE public.inbox_imports (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  capture_id uuid NOT NULL,
  item_id uuid NOT NULL,
  channel text NOT NULL CONSTRAINT inbox_imports_channel_values
    CHECK (channel IN ('ios_share', 'ios_app', 'ios_shortcut', 'ios_safari', 'android_share', 'android_app', 'test_synthetic')),
  contract_version integer NOT NULL DEFAULT 1 CONSTRAINT inbox_imports_contract_version_range CHECK (contract_version BETWEEN 1 AND 100),
  kind text NOT NULL CONSTRAINT inbox_imports_kind_values CHECK (kind IN ('file', 'url', 'text')),
  status text NOT NULL DEFAULT 'received' CONSTRAINT inbox_imports_status_values
    CHECK (status IN ('received', 'queued', 'processing', 'needs_review', 'ready', 'duplicate', 'failed',
                      'quota_held', 'consent_held', 'filed', 'dismissed', 'undone')),
  lane text NOT NULL DEFAULT 'instant' CONSTRAINT inbox_imports_lane_values CHECK (lane IN ('instant', 'overnight')),
  domain text CONSTRAINT inbox_imports_domain_format CHECK (domain ~ '^[a-z][a-z0-9_]{0,39}$'),
  content_hash text NOT NULL CONSTRAINT inbox_imports_content_hash_format CHECK (content_hash ~ '^[0-9a-f]{64}$'),
  duplicate_of uuid,
  source jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_imports_source_shape
    CHECK (jsonb_typeof(source) = 'object' AND octet_length(source::text) <= 4096),
  text_body text CONSTRAINT inbox_imports_text_body_length CHECK (char_length(text_body) BETWEEN 1 AND 100000),
  url text CONSTRAINT inbox_imports_url_format
    CHECK (char_length(url) <= 2048 AND url ~* '^https?://' AND url !~ '[\u0001- \u007f-\u009f]'),
  device_id uuid,
  -- The capture key that submitted it (null for a JWT or trusted submission).
  capture_key_id uuid,
  captured_at timestamptz CONSTRAINT inbox_imports_captured_at_finite CHECK (isfinite(captured_at)),
  retain_until timestamptz CONSTRAINT inbox_imports_retain_until_finite CHECK (isfinite(retain_until)),
  -- When it reached filed, dismissed or undone (retention counts from here).
  resolved_at timestamptz,
  last_error text CONSTRAINT inbox_imports_last_error_code CHECK (last_error ~ '^[a-z][a-z0-9_.:-]{0,79}$'),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  -- Idempotency (CONTRACT §7): one row per (owner, capture, item).
  CONSTRAINT inbox_imports_item UNIQUE (owner_id, capture_id, item_id),
  -- The target of the same-owner foreign keys below and on every child table.
  CONSTRAINT inbox_imports_id_owner UNIQUE (id, owner_id),
  CONSTRAINT inbox_imports_text_kind CHECK (kind <> 'text' OR text_body IS NOT NULL),
  CONSTRAINT inbox_imports_url_kind CHECK (kind <> 'url' OR url IS NOT NULL),
  CONSTRAINT inbox_imports_not_own_duplicate CHECK (duplicate_of <> id),
  -- A duplicate points at an import of the same owner; the pointer goes when that import does.
  CONSTRAINT inbox_imports_duplicate_of FOREIGN KEY (duplicate_of, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE SET NULL (duplicate_of)
);
-- Hash dedupe within one account.
CREATE INDEX inbox_imports_owner_hash ON public.inbox_imports (owner_id, content_hash);
-- The device's state poll and the unresolved count.
CREATE INDEX inbox_imports_owner_updated ON public.inbox_imports (owner_id, updated_at);
CREATE INDEX inbox_imports_duplicate_of ON public.inbox_imports (duplicate_of) WHERE duplicate_of IS NOT NULL;
CREATE INDEX inbox_imports_capture_key ON public.inbox_imports (capture_key_id) WHERE capture_key_id IS NOT NULL;
CREATE TRIGGER inbox_imports_updated_at BEFORE UPDATE ON public.inbox_imports
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Attachments ─────────────────────────────────────────────────────────────

-- The stored original of a file import. Its object lives in inbox-private at
-- <owner_id>/<import_id>/<id>, which object_path always is. The declared type
-- is the client's (already normalised); the sniffed type is what the magic
-- bytes say, and both are in the same family (HEIC and HEIF are one). No file
-- name is kept here (CONTRACT §2's "name" is source metadata). deleted_at
-- marks the object purged (retention); the row stays for history.
CREATE TABLE public.inbox_attachments (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  import_id uuid NOT NULL,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  object_path text GENERATED ALWAYS AS (owner_id::text || '/' || import_id::text || '/' || id::text) STORED,
  sniffed_mime text NOT NULL CONSTRAINT inbox_attachments_sniffed_mime_values
    CHECK (sniffed_mime IN ('application/pdf', 'image/jpeg', 'image/png', 'image/heic', 'image/heif', 'text/plain')),
  declared_mime text NOT NULL CONSTRAINT inbox_attachments_declared_mime_values
    CHECK (declared_mime IN ('application/pdf', 'image/jpeg', 'image/png', 'image/heic', 'image/heif', 'text/plain')),
  byte_size integer NOT NULL CONSTRAINT inbox_attachments_byte_size_range CHECK (byte_size BETWEEN 1 AND 10000000),
  sha256 text NOT NULL CONSTRAINT inbox_attachments_sha256_format CHECK (sha256 ~ '^[0-9a-f]{64}$'),
  page_count integer CONSTRAINT inbox_attachments_page_count_range CHECK (page_count BETWEEN 1 AND 10000),
  sidecar_text text CONSTRAINT inbox_attachments_sidecar_text_length CHECK (char_length(sidecar_text) BETWEEN 1 AND 50000),
  created_at timestamptz NOT NULL DEFAULT now(),
  deleted_at timestamptz,
  CONSTRAINT inbox_attachments_object_path UNIQUE (object_path),
  CONSTRAINT inbox_attachments_mime_family CHECK (sniffed_mime = declared_mime
    OR (sniffed_mime IN ('image/heic', 'image/heif') AND declared_mime IN ('image/heic', 'image/heif'))),
  CONSTRAINT inbox_attachments_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_attachments_import ON public.inbox_attachments (import_id, owner_id);
CREATE INDEX inbox_attachments_owner ON public.inbox_attachments (owner_id);

-- ── Extraction history ──────────────────────────────────────────────────────

-- Every typed draft an import produced, one row per version: deterministic
-- (det: no model, no tokens, no cost) or model. A rerun after a crash writes
-- the same (import_id, version) again, so it duplicates nothing.
CREATE TABLE public.inbox_extractions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  import_id uuid NOT NULL,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  version integer NOT NULL CONSTRAINT inbox_extractions_version_range CHECK (version BETWEEN 1 AND 1000),
  kind text NOT NULL CONSTRAINT inbox_extractions_kind_values CHECK (kind IN ('det', 'model')),
  model text CONSTRAINT inbox_extractions_model_format CHECK (model ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  prompt_version text CONSTRAINT inbox_extractions_prompt_version_format CHECK (prompt_version ~ '^[A-Za-z0-9._-]{1,40}$'),
  schema_version text NOT NULL CONSTRAINT inbox_extractions_schema_version_format CHECK (schema_version ~ '^[A-Za-z0-9._-]{1,40}$'),
  domain text NOT NULL CONSTRAINT inbox_extractions_domain_format CHECK (domain ~ '^[a-z][a-z0-9_]{0,39}$'),
  draft jsonb NOT NULL CONSTRAINT inbox_extractions_draft_shape
    CHECK (jsonb_typeof(draft) = 'object' AND octet_length(draft::text) <= 65536),
  evidence jsonb NOT NULL DEFAULT '[]'::jsonb CONSTRAINT inbox_extractions_evidence_shape
    CHECK (jsonb_typeof(evidence) IN ('array', 'object') AND octet_length(evidence::text) <= 32768),
  validation jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_extractions_validation_shape
    CHECK (jsonb_typeof(validation) = 'object' AND octet_length(validation::text) <= 16384),
  tokens_in integer NOT NULL DEFAULT 0 CONSTRAINT inbox_extractions_tokens_in_range CHECK (tokens_in >= 0),
  tokens_out integer NOT NULL DEFAULT 0 CONSTRAINT inbox_extractions_tokens_out_range CHECK (tokens_out >= 0),
  cost_micro_usd bigint NOT NULL DEFAULT 0 CONSTRAINT inbox_extractions_cost_range CHECK (cost_micro_usd >= 0),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_extractions_version UNIQUE (import_id, version),
  CONSTRAINT inbox_extractions_model_kind CHECK ((kind = 'model') = (model IS NOT NULL)),
  CONSTRAINT inbox_extractions_det_free CHECK (kind = 'model' OR (tokens_in = 0 AND tokens_out = 0 AND cost_micro_usd = 0)),
  CONSTRAINT inbox_extractions_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_extractions_owner ON public.inbox_extractions (owner_id);
CREATE INDEX inbox_extractions_import_owner ON public.inbox_extractions (import_id, owner_id);

-- ── Proposed actions ────────────────────────────────────────────────────────

-- What the device should do with an import, written by the worker under the
-- extraction version it came from (ordinal numbers the actions of one
-- extraction, so a rerun rewrites the same slots). kind: CONTRACT §8's Actions
-- v1 and PLAN.md §7's later kinds. payload carries the server-allocated
-- new_ids; match the hints and reasons; question one focused question. The
-- device claims an action (claim_device until claim_until) and acknowledges
-- it; version is the optimistic-concurrency counter of inbox_decide (S1-06).
CREATE TABLE public.inbox_actions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  import_id uuid NOT NULL,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  extraction_version integer NOT NULL,
  ordinal smallint NOT NULL DEFAULT 0 CONSTRAINT inbox_actions_ordinal_range CHECK (ordinal BETWEEN 0 AND 19),
  kind text NOT NULL CONSTRAINT inbox_actions_kind_values
    CHECK (kind IN ('trip.add_plans', 'receipt.create', 'recipe.create', 'list.add_link',
                    'expense.create', 'bill.draft_split', 'list.add_items', 'place.save', 'reminder.suggest')),
  payload jsonb NOT NULL CONSTRAINT inbox_actions_payload_shape
    CHECK (jsonb_typeof(payload) = 'object' AND octet_length(payload::text) <= 65536),
  match jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_actions_match_shape
    CHECK (jsonb_typeof(match) = 'object' AND octet_length(match::text) <= 16384),
  question jsonb CONSTRAINT inbox_actions_question_shape
    CHECK (jsonb_typeof(question) = 'object' AND octet_length(question::text) <= 8192),
  policy text NOT NULL DEFAULT 'review' CONSTRAINT inbox_actions_policy_values CHECK (policy IN ('auto', 'review')),
  state text NOT NULL DEFAULT 'proposed' CONSTRAINT inbox_actions_state_values
    CHECK (state IN ('proposed', 'approved', 'applying', 'applied', 'dismissed', 'undone', 'superseded')),
  claim_device uuid,
  claim_until timestamptz,
  applied_ids jsonb CONSTRAINT inbox_actions_applied_ids_shape
    CHECK (jsonb_typeof(applied_ids) IN ('array', 'object') AND octet_length(applied_ids::text) <= 16384),
  version integer NOT NULL DEFAULT 1 CONSTRAINT inbox_actions_version_range CHECK (version BETWEEN 1 AND 1000000),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_actions_slot UNIQUE (import_id, extraction_version, ordinal),
  CONSTRAINT inbox_actions_claim CHECK ((claim_device IS NULL) = (claim_until IS NULL)),
  CONSTRAINT inbox_actions_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE,
  CONSTRAINT inbox_actions_extraction FOREIGN KEY (import_id, extraction_version)
    REFERENCES public.inbox_extractions (import_id, version) ON DELETE CASCADE
);
CREATE INDEX inbox_actions_owner_state ON public.inbox_actions (owner_id, state);
CREATE INDEX inbox_actions_import_owner ON public.inbox_actions (import_id, owner_id);
CREATE TRIGGER inbox_actions_updated_at BEFORE UPDATE ON public.inbox_actions
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Audit events ────────────────────────────────────────────────────────────

-- Append-only history. event is a dotted code ('capture_key.registered');
-- detail is redacted (ids, codes and counts: never a text body, file name,
-- URL path or model reply). import_id is null for account-level events.
CREATE TABLE public.inbox_events (
  id bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  import_id uuid,
  actor text NOT NULL CONSTRAINT inbox_events_actor_values CHECK (actor IN ('system', 'user', 'device', 'operator')),
  event text NOT NULL CONSTRAINT inbox_events_event_format
    CHECK (char_length(event) <= 64 AND event ~ '^[a-z][a-z0-9_]*(\.[a-z][a-z0-9_]*){0,3}$'),
  detail jsonb NOT NULL DEFAULT '{}'::jsonb CONSTRAINT inbox_events_detail_shape
    CHECK (jsonb_typeof(detail) = 'object' AND octet_length(detail::text) <= 4096),
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_events_import FOREIGN KEY (import_id, owner_id)
    REFERENCES public.inbox_imports (id, owner_id) ON DELETE CASCADE
);
CREATE INDEX inbox_events_owner ON public.inbox_events (owner_id, created_at);
CREATE INDEX inbox_events_import ON public.inbox_events (import_id, owner_id) WHERE import_id IS NOT NULL;

-- ── Settings ────────────────────────────────────────────────────────────────

-- One row per account, created by the first settings or consent call; an
-- account without a row has the defaults below (inbox_settings_json). Consent
-- is given while consent_at is set, consent_revoked_at is null and
-- consent_version is the ops row's consent_policy_version. retention_days is
-- how long originals are kept after an import is resolved (D7: 0, 30 or 90).
CREATE TABLE public.inbox_settings (
  owner_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  smart_filing boolean NOT NULL DEFAULT false,
  consent_version integer CONSTRAINT inbox_settings_consent_version_range CHECK (consent_version >= 1),
  consent_at timestamptz,
  consent_revoked_at timestamptz,
  default_lane text NOT NULL DEFAULT 'instant' CONSTRAINT inbox_settings_default_lane_values CHECK (default_lane IN ('instant', 'overnight')),
  auto_file boolean NOT NULL DEFAULT false,
  digest boolean NOT NULL DEFAULT false,
  urgent_alerts boolean NOT NULL DEFAULT true,
  retention_days integer NOT NULL DEFAULT 30 CONSTRAINT inbox_settings_retention_days_values CHECK (retention_days IN (0, 30, 90)),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT inbox_settings_consent CHECK ((consent_version IS NULL) = (consent_at IS NULL))
);
CREATE TRIGGER inbox_settings_updated_at BEFORE UPDATE ON public.inbox_settings
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Capture keys ────────────────────────────────────────────────────────────

-- A per-device, submit-only credential for the share extension, shortcuts and
-- background sends (PLAN.md §0 decision 6): X-ClearList-Capture:
-- <id>.<secret>, the secret 32 random bytes in hex. Only the secret's SHA-256
-- is stored, and clients can't read even that (column grants below). A key
-- works until it is revoked or expires (a year after it is made); the app
-- registers a new one on its next open after a 401.
CREATE TABLE public.inbox_capture_keys (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  owner_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  key_hash text NOT NULL CONSTRAINT inbox_capture_keys_key_hash_format CHECK (key_hash ~ '^[0-9a-f]{64}$'),
  platform text NOT NULL CONSTRAINT inbox_capture_keys_platform_values CHECK (platform IN ('ios', 'android')),
  device_id uuid NOT NULL,
  label text CONSTRAINT inbox_capture_keys_label_text
    CHECK (char_length(label) BETWEEN 1 AND 60 AND label !~ '[\u0001-\u001f\u007f-\u009f]'
           AND label !~ '[؜​‎‏‪-‮⁠-⁤⁦-⁯﻿]'),
  created_at timestamptz NOT NULL DEFAULT now(),
  expires_at timestamptz NOT NULL DEFAULT now() + interval '365 days',
  last_used_at timestamptz,
  revoked_at timestamptz,
  CONSTRAINT inbox_capture_keys_key_hash UNIQUE (key_hash)
);
CREATE INDEX inbox_capture_keys_owner ON public.inbox_capture_keys (owner_id, device_id);
ALTER TABLE public.inbox_imports ADD CONSTRAINT inbox_imports_capture_key
  FOREIGN KEY (capture_key_id) REFERENCES public.inbox_capture_keys (id) ON DELETE SET NULL;

-- ── Operator tables: flags, beta users, ops ─────────────────────────────────

-- Each flag is 'off' (the default), 'beta' (only clearlist_inbox_beta_users)
-- or 'on'. A missing key is off. The operator changes them with SQL; nothing
-- in the apps writes them. 'ingest' gates the whole inbox, 'ai' every model
-- call, 'auto_file' automatic filing (PLAN.md §8), 'channel:<channel>' each
-- capture channel and 'domain:<domain>' each domain.
CREATE TABLE public.clearlist_inbox_flags (
  key text PRIMARY KEY CONSTRAINT clearlist_inbox_flags_key_format
    CHECK (char_length(key) <= 64 AND key ~ '^[a-z][a-z0-9_]*(:[a-z][a-z0-9_]*)?$'),
  state text NOT NULL DEFAULT 'off' CONSTRAINT clearlist_inbox_flags_state_values CHECK (state IN ('off', 'beta', 'on')),
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.clearlist_inbox_flags (key) VALUES
  ('ingest'), ('ai'), ('auto_file'),
  ('channel:ios_share'), ('channel:ios_app'), ('channel:ios_shortcut'), ('channel:ios_safari'),
  ('channel:android_share'), ('channel:android_app'), ('channel:test_synthetic'),
  ('domain:booking'), ('domain:receipt'), ('domain:recipe'), ('domain:link'),
  ('domain:expense'), ('domain:shopping_list'), ('domain:places'), ('domain:invoices'), ('domain:budget');
CREATE TRIGGER clearlist_inbox_flags_updated_at BEFORE UPDATE ON public.clearlist_inbox_flags
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- The accounts a 'beta' flag admits.
CREATE TABLE public.clearlist_inbox_beta_users (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  added_at timestamptz NOT NULL DEFAULT now()
);

-- One row (id is always true): the operator's controls (PLAN.md §5).
-- - consent_policy_version: the data policy consent is given under; raising it
--   asks everyone again.
-- - usd_per_gbp: the rate the pence caps are converted with (D4; 1.25 is the
--   plan's illustration until the owner sets it).
-- - global_daily_cap_pence, global_monthly_cap_pence: product-wide AI spend.
--   0 means nothing may be spent: AI stays off until the owner sets them (B6).
-- - breaker_open: the circuit breaker; while open no model call starts
--   (deterministic work goes on). breaker_reason is a short code.
-- - model_classify, model_extract, model_escalate: the model id per role
--   (null: no escalation). Never hard-coded in a function (D5, §0 decision 10).
-- - items_per_hour, items_per_day, failed_tasks_per_day: the per-account
--   limits of CONTRACT §5. quota_hold_days: how long a quota_held import
--   waits (D8).
CREATE TABLE public.clearlist_inbox_ops (
  id boolean PRIMARY KEY DEFAULT true CONSTRAINT clearlist_inbox_ops_one_row CHECK (id),
  consent_policy_version integer NOT NULL DEFAULT 1 CONSTRAINT clearlist_inbox_ops_consent_policy_version_range CHECK (consent_policy_version >= 1),
  usd_per_gbp numeric(6, 4) NOT NULL DEFAULT 1.25 CONSTRAINT clearlist_inbox_ops_usd_per_gbp_range CHECK (usd_per_gbp > 0 AND usd_per_gbp < 10),
  global_daily_cap_pence integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_inbox_ops_global_daily_cap_range CHECK (global_daily_cap_pence >= 0),
  global_monthly_cap_pence integer NOT NULL DEFAULT 0 CONSTRAINT clearlist_inbox_ops_global_monthly_cap_range CHECK (global_monthly_cap_pence >= 0),
  breaker_open boolean NOT NULL DEFAULT false,
  breaker_reason text CONSTRAINT clearlist_inbox_ops_breaker_reason_code CHECK (breaker_reason ~ '^[a-z][a-z0-9_]{0,39}$'),
  breaker_changed_at timestamptz,
  model_classify text NOT NULL DEFAULT 'claude-sonnet-5-5' CONSTRAINT clearlist_inbox_ops_model_classify_format CHECK (model_classify ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  model_extract text NOT NULL DEFAULT 'claude-sonnet-5-5' CONSTRAINT clearlist_inbox_ops_model_extract_format CHECK (model_extract ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  model_escalate text CONSTRAINT clearlist_inbox_ops_model_escalate_format CHECK (model_escalate ~ '^[a-z0-9][a-z0-9.-]{0,63}$'),
  items_per_hour integer NOT NULL DEFAULT 60 CONSTRAINT clearlist_inbox_ops_items_per_hour_range CHECK (items_per_hour >= 0),
  items_per_day integer NOT NULL DEFAULT 300 CONSTRAINT clearlist_inbox_ops_items_per_day_range CHECK (items_per_day >= 0),
  failed_tasks_per_day integer NOT NULL DEFAULT 20 CONSTRAINT clearlist_inbox_ops_failed_tasks_per_day_range CHECK (failed_tasks_per_day >= 0),
  quota_hold_days integer NOT NULL DEFAULT 45 CONSTRAINT clearlist_inbox_ops_quota_hold_days_range CHECK (quota_hold_days BETWEEN 1 AND 366),
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.clearlist_inbox_ops DEFAULT VALUES;
CREATE TRIGGER clearlist_inbox_ops_updated_at BEFORE UPDATE ON public.clearlist_inbox_ops
  FOR EACH ROW EXECUTE FUNCTION public.set_updated_at();

-- ── Rows keep their owner ───────────────────────────────────────────────────

-- Not even the service role may move a row to another account or another
-- import: an attachment's object path, an action's ids and an event's
-- history belong to the owner they were written for. (The same-owner foreign
-- keys alone would let a row and its import move together.)
CREATE FUNCTION public.inbox_keep_owner()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.owner_id IS DISTINCT FROM OLD.owner_id THEN
    RAISE EXCEPTION 'An inbox row keeps its owner' USING ERRCODE = '23514', HINT = 'owner_fixed';
  END IF;
  RETURN NEW;
END;
$$;
CREATE FUNCTION public.inbox_keep_import()
RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF NEW.owner_id IS DISTINCT FROM OLD.owner_id OR NEW.import_id IS DISTINCT FROM OLD.import_id THEN
    RAISE EXCEPTION 'An inbox row keeps its owner and import' USING ERRCODE = '23514', HINT = 'owner_fixed';
  END IF;
  RETURN NEW;
END;
$$;
-- Firing a trigger checks no EXECUTE; nobody calls these directly.
REVOKE ALL ON FUNCTION public.inbox_keep_owner(), public.inbox_keep_import() FROM PUBLIC, anon, authenticated, service_role;
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_imports', 'inbox_settings', 'inbox_capture_keys'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OF owner_id ON public.%I FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_owner()',
      tab || '_keep_owner', tab);
  END LOOP;
  FOREACH tab IN ARRAY ARRAY['inbox_attachments', 'inbox_extractions', 'inbox_actions', 'inbox_events'] LOOP
    EXECUTE format('CREATE TRIGGER %I BEFORE UPDATE OF owner_id, import_id ON public.%I FOR EACH ROW EXECUTE FUNCTION public.inbox_keep_import()',
      tab || '_keep_owner', tab);
  END LOOP;
END $$;

-- ── Row-level security and grants ───────────────────────────────────────────

-- Supabase's default privileges grant every new table to anon and
-- authenticated: take them all back, then grant exactly what PLAN.md §2 says.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['inbox_imports', 'inbox_attachments', 'inbox_extractions', 'inbox_actions', 'inbox_events',
    'inbox_settings', 'inbox_capture_keys', 'clearlist_inbox_flags', 'clearlist_inbox_beta_users', 'clearlist_inbox_ops'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
  -- The owner reads their own rows; there is no client write policy.
  FOREACH tab IN ARRAY ARRAY['inbox_imports', 'inbox_attachments', 'inbox_extractions', 'inbox_actions', 'inbox_events',
    'inbox_settings', 'inbox_capture_keys'] LOOP
    EXECUTE format('CREATE POLICY "%s: owner read" ON public.%I FOR SELECT TO authenticated USING (owner_id = (SELECT auth.uid()))', tab, tab);
  END LOOP;
  FOREACH tab IN ARRAY ARRAY['inbox_imports', 'inbox_attachments', 'inbox_extractions', 'inbox_actions', 'inbox_events', 'inbox_settings'] LOOP
    EXECUTE format('GRANT SELECT ON TABLE public.%I TO authenticated', tab);
  END LOOP;
END $$;
-- A capture key's owner sees every column but the hash (name the columns:
-- "select=*" is refused).
GRANT SELECT (id, owner_id, platform, device_id, label, created_at, expires_at, last_used_at, revoked_at)
  ON TABLE public.inbox_capture_keys TO authenticated;
REVOKE ALL ON SEQUENCE public.inbox_events_id_seq FROM PUBLIC, anon, authenticated;
GRANT USAGE, SELECT ON SEQUENCE public.inbox_events_id_seq TO service_role;

-- ── Private storage ─────────────────────────────────────────────────────────

-- PLAN.md §4: originals only, written by the inbox-ingest function (service
-- role) after the magic bytes match the declared type, read back only as a
-- 60-second signed URL from inbox-api. Bucket limits match CONTRACT §5-§6.
INSERT INTO storage.buckets (id, name, public, file_size_limit, allowed_mime_types)
VALUES ('inbox-private', 'inbox-private', false, 10000000,
        ARRAY['application/pdf', 'image/jpeg', 'image/png', 'image/heic', 'image/heif', 'text/plain'])
ON CONFLICT (id) DO UPDATE SET public = false, file_size_limit = EXCLUDED.file_size_limit,
  allowed_mime_types = EXCLUDED.allowed_mime_types;

-- No client policy grants anything in the bucket, and this restrictive one
-- makes sure none ever can: whatever permissive policy storage.objects gains
-- later (an owner policy for another bucket, say), anon and authenticated
-- can't select, insert, update or delete an inbox-private object, their own
-- included. The service role bypasses RLS.
CREATE POLICY "inbox-private: no client access" ON storage.objects AS RESTRICTIVE FOR ALL TO anon, authenticated
  USING (bucket_id <> 'inbox-private') WITH CHECK (bucket_id <> 'inbox-private');

-- ── Helpers (service role only) ─────────────────────────────────────────────

-- Whether flag p_key is open for p_user: 'on', or 'beta' and they're listed.
-- False for a null user or an unknown key.
CREATE FUNCTION public.inbox_flag_on(p_key text, p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT p_user IS NOT NULL AND COALESCE((
    SELECT f.state = 'on'
           OR (f.state = 'beta' AND EXISTS (SELECT 1 FROM public.clearlist_inbox_beta_users b WHERE b.user_id = p_user))
    FROM public.clearlist_inbox_flags f WHERE f.key = p_key), false);
$$;
REVOKE ALL ON FUNCTION public.inbox_flag_on(text, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_flag_on(text, uuid) TO service_role;

-- Whether p_user's account is active and has consented to AI processing
-- under the current policy version. The worker checks it before every model
-- call (PLAN.md §8 "No consent": consent_held, deterministic work only).
CREATE FUNCTION public.inbox_consent_ok(p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT p_user IS NOT NULL AND public.clearlist_user_active(p_user) AND EXISTS (
    SELECT 1 FROM public.inbox_settings s JOIN public.clearlist_inbox_ops o ON o.id
    WHERE s.owner_id = p_user AND s.consent_at IS NOT NULL AND s.consent_revoked_at IS NULL
      AND s.consent_version = o.consent_policy_version);
$$;
REVOKE ALL ON FUNCTION public.inbox_consent_ok(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_consent_ok(uuid) TO service_role;

-- Appends an audit event; its id. The checks on inbox_events apply.
CREATE FUNCTION public.inbox_record_event(p_owner uuid, p_import uuid, p_actor text, p_event text, p_detail jsonb DEFAULT '{}'::jsonb)
RETURNS bigint
LANGUAGE sql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
  INSERT INTO public.inbox_events (owner_id, import_id, actor, event, detail)
  VALUES (p_owner, p_import, p_actor, p_event, COALESCE(p_detail, '{}'::jsonb))
  RETURNING id;
$$;
REVOKE ALL ON FUNCTION public.inbox_record_event(uuid, uuid, text, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_record_event(uuid, uuid, text, text, jsonb) TO service_role;

-- p_user's settings as the apps read them: the row, or the table's defaults
-- when there is none; their consent state; and the three flags the app shows
-- or hides things by.
CREATE FUNCTION public.inbox_settings_json(p_user uuid)
RETURNS json
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT json_build_object(
    'smart_filing', COALESCE(s.smart_filing, false),
    'default_lane', COALESCE(s.default_lane, 'instant'),
    'auto_file', COALESCE(s.auto_file, false),
    'digest', COALESCE(s.digest, false),
    'urgent_alerts', COALESCE(s.urgent_alerts, true),
    'retention_days', COALESCE(s.retention_days, 30),
    'consent', json_build_object(
      'given', public.inbox_consent_ok(p_user),
      'version', s.consent_version,
      'at', s.consent_at,
      'revoked_at', s.consent_revoked_at,
      'current_version', o.consent_policy_version),
    'flags', json_build_object(
      'ingest', public.inbox_flag_on('ingest', p_user),
      'ai', public.inbox_flag_on('ai', p_user),
      'auto_file', public.inbox_flag_on('auto_file', p_user)))
  FROM public.clearlist_inbox_ops o LEFT JOIN public.inbox_settings s ON s.owner_id = p_user
  WHERE o.id;
$$;
REVOKE ALL ON FUNCTION public.inbox_settings_json(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_settings_json(uuid) TO service_role;

-- ── Settings and consent (authenticated clients) ───────────────────────────
--
-- Refusals raise with HINT = the error code: 'account_unavailable' (42501:
-- no session, or the account's deletion has started), 'invalid_request'
-- (22023), 'consent_version' (P0001, DETAIL = {"current_version": n}).

-- The caller's settings (inbox_settings_json).
CREATE FUNCTION public.inbox_get_settings()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  RETURN public.inbox_settings_json(v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_get_settings() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_get_settings() TO authenticated;

-- Changes the caller's settings. p_settings is a JSON object holding any of
-- smart_filing, auto_file, digest, urgent_alerts (booleans), default_lane
-- ('instant' or 'overnight') and retention_days (0, 30 or 90); keys left out
-- keep their value. Anything else is refused whole. Consent has its own RPCs.
CREATE FUNCTION public.inbox_set_settings(p_settings jsonb)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_keys text[];
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_settings IS NULL OR jsonb_typeof(p_settings) <> 'object' THEN
    RAISE EXCEPTION 'Invalid inbox settings' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(array_agg(k ORDER BY k), '{}') INTO v_keys FROM jsonb_object_keys(p_settings) k;
  IF NOT v_keys <@ ARRAY['smart_filing', 'default_lane', 'auto_file', 'digest', 'urgent_alerts', 'retention_days']
     OR EXISTS (SELECT 1 FROM unnest(ARRAY['smart_filing', 'auto_file', 'digest', 'urgent_alerts']) b
                WHERE p_settings ? b AND jsonb_typeof(p_settings -> b) <> 'boolean')
     OR (p_settings ? 'default_lane' AND (jsonb_typeof(p_settings -> 'default_lane') <> 'string'
         OR p_settings ->> 'default_lane' NOT IN ('instant', 'overnight')))
     OR (p_settings ? 'retention_days' AND (jsonb_typeof(p_settings -> 'retention_days') <> 'number'
         OR p_settings ->> 'retention_days' NOT IN ('0', '30', '90'))) THEN
    RAISE EXCEPTION 'Invalid inbox settings' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF cardinality(v_keys) = 0 THEN
    RETURN public.inbox_settings_json(v_uid);
  END IF;
  INSERT INTO public.inbox_settings (owner_id) VALUES (v_uid) ON CONFLICT (owner_id) DO NOTHING;
  UPDATE public.inbox_settings s SET
    smart_filing = COALESCE((p_settings ->> 'smart_filing')::boolean, s.smart_filing),
    default_lane = COALESCE(p_settings ->> 'default_lane', s.default_lane),
    auto_file = COALESCE((p_settings ->> 'auto_file')::boolean, s.auto_file),
    digest = COALESCE((p_settings ->> 'digest')::boolean, s.digest),
    urgent_alerts = COALESCE((p_settings ->> 'urgent_alerts')::boolean, s.urgent_alerts),
    retention_days = COALESCE((p_settings ->> 'retention_days')::integer, s.retention_days)
  WHERE s.owner_id = v_uid;
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'settings.updated', jsonb_build_object('keys', to_jsonb(v_keys)));
  RETURN public.inbox_settings_json(v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_set_settings(jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_set_settings(jsonb) TO authenticated;

-- The one-time AI and privacy consent (brief §1), given under the policy
-- version the app showed: any other version is refused with the current one,
-- so the app can show the new text. Giving it again while it holds changes
-- nothing.
CREATE FUNCTION public.inbox_grant_consent(p_version integer)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_current integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  SELECT o.consent_policy_version INTO v_current FROM public.clearlist_inbox_ops o WHERE o.id;
  IF p_version IS NULL OR p_version IS DISTINCT FROM v_current THEN
    RAISE EXCEPTION 'Inbox consent needs the current policy' USING ERRCODE = 'P0001', HINT = 'consent_version',
      DETAIL = json_build_object('current_version', v_current)::text;
  END IF;
  IF NOT public.inbox_consent_ok(v_uid) THEN
    INSERT INTO public.inbox_settings AS s (owner_id, consent_version, consent_at) VALUES (v_uid, p_version, now())
    ON CONFLICT (owner_id) DO UPDATE SET consent_version = EXCLUDED.consent_version, consent_at = EXCLUDED.consent_at,
      consent_revoked_at = NULL;
    PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'consent.granted', jsonb_build_object('version', p_version));
  END IF;
  RETURN public.inbox_settings_json(v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_grant_consent(integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_grant_consent(integer) TO authenticated;

-- Withdraws consent: no new model call starts for the caller's imports.
-- consent_at stays as the record of when it was given.
CREATE FUNCTION public.inbox_revoke_consent()
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  UPDATE public.inbox_settings s SET consent_revoked_at = now()
  WHERE s.owner_id = v_uid AND s.consent_at IS NOT NULL AND s.consent_revoked_at IS NULL;
  IF FOUND THEN
    PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'consent.revoked', '{}'::jsonb);
  END IF;
  RETURN public.inbox_settings_json(v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_revoke_consent() FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_revoke_consent() TO authenticated;

-- ── Capture keys ────────────────────────────────────────────────────────────

-- Makes a capture key for the caller's device and returns it, the only time
-- the secret is ever seen: {key_id, secret, token: "<key_id>.<secret>",
-- expires_at}. The device's earlier keys stop working; an account keeps at
-- most 10 live keys (the least recently used beyond that are revoked) and may
-- make 20 a day ('rate_limited', P0001). The label is a plain device name.
CREATE FUNCTION public.inbox_register_capture_key(p_platform text, p_device_id uuid, p_label text DEFAULT NULL)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_secret text;
  v_key uuid;
  v_expires timestamptz;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_platform IS NULL OR p_platform NOT IN ('ios', 'android') OR p_device_id IS NULL
     OR (p_label IS NOT NULL AND (char_length(p_label) NOT BETWEEN 1 AND 60 OR p_label ~ '[\u0001-\u001f\u007f-\u009f]'
         OR p_label ~ '[؜​‎‏‪-‮⁠-⁤⁦-⁯﻿]')) THEN
    RAISE EXCEPTION 'Invalid capture key request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  -- One account's registrations run one at a time, so the limits hold.
  PERFORM pg_advisory_xact_lock(hashtextextended('inbox-capture-key:' || v_uid::text, 0));
  IF (SELECT count(*) FROM public.inbox_capture_keys k
      WHERE k.owner_id = v_uid AND k.created_at > now() - interval '1 day') >= 20 THEN
    RAISE EXCEPTION 'Too many capture keys today' USING ERRCODE = 'P0001', HINT = 'rate_limited';
  END IF;
  UPDATE public.inbox_capture_keys k SET revoked_at = now()
  WHERE k.owner_id = v_uid AND k.device_id = p_device_id AND k.revoked_at IS NULL;
  v_secret := encode(extensions.gen_random_bytes(32), 'hex');
  INSERT INTO public.inbox_capture_keys (owner_id, key_hash, platform, device_id, label)
  VALUES (v_uid, encode(extensions.digest(v_secret, 'sha256'), 'hex'), p_platform, p_device_id, p_label)
  RETURNING id, expires_at INTO v_key, v_expires;
  UPDATE public.inbox_capture_keys k SET revoked_at = now()
  WHERE k.id IN (SELECT l.id FROM public.inbox_capture_keys l
                 WHERE l.owner_id = v_uid AND l.revoked_at IS NULL AND l.expires_at > now()
                 ORDER BY COALESCE(l.last_used_at, l.created_at) DESC, l.created_at DESC, l.id OFFSET 10);
  PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'capture_key.registered',
    jsonb_build_object('key_id', v_key, 'platform', p_platform));
  RETURN json_build_object('key_id', v_key, 'secret', v_secret, 'token', v_key::text || '.' || v_secret, 'expires_at', v_expires);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_register_capture_key(text, uuid, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_register_capture_key(text, uuid, text) TO authenticated;

-- Revokes one of the caller's capture keys: {key_id, revoked_at}. Revoking it
-- again keeps the first time. Another account's key, or no key, is
-- 'not_found' (P0002), the same either way.
CREATE FUNCTION public.inbox_revoke_capture_key(p_key uuid)
RETURNS json
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_revoked timestamptz;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  SELECT k.revoked_at INTO v_revoked FROM public.inbox_capture_keys k
  WHERE k.id = p_key AND k.owner_id = v_uid FOR UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Capture key not found' USING ERRCODE = 'P0002', HINT = 'not_found';
  END IF;
  IF v_revoked IS NULL THEN
    UPDATE public.inbox_capture_keys k SET revoked_at = now() WHERE k.id = p_key RETURNING k.revoked_at INTO v_revoked;
    PERFORM public.inbox_record_event(v_uid, NULL, 'user', 'capture_key.revoked', jsonb_build_object('key_id', p_key));
  END IF;
  RETURN json_build_object('key_id', p_key, 'revoked_at', v_revoked);
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_revoke_capture_key(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.inbox_revoke_capture_key(uuid) TO authenticated;

-- The ingest function's check of an X-ClearList-Capture header value: one row
-- (the key's owner, id, platform and device) for a live key of an active
-- account whose secret hashes to the stored hash, and no row for anything
-- else (malformed, unknown, wrong secret, revoked, expired, or an account
-- whose deletion has started), so every refusal looks the same. Stamps
-- last_used_at at most once a minute.
CREATE FUNCTION public.inbox_resolve_capture_key(p_token text)
RETURNS TABLE (owner_id uuid, key_id uuid, platform text, device_id uuid)
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_token text := lower(p_token);
  v_key public.inbox_capture_keys%ROWTYPE;
BEGIN
  IF v_token IS NULL OR v_token !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}\.[0-9a-f]{64}$' THEN
    RETURN;
  END IF;
  SELECT * INTO v_key FROM public.inbox_capture_keys k WHERE k.id = split_part(v_token, '.', 1)::uuid;
  IF NOT FOUND OR v_key.revoked_at IS NOT NULL OR v_key.expires_at <= now()
     OR v_key.key_hash <> encode(extensions.digest(split_part(v_token, '.', 2), 'sha256'), 'hex')
     OR NOT public.clearlist_user_active(v_key.owner_id) THEN
    RETURN;
  END IF;
  UPDATE public.inbox_capture_keys k SET last_used_at = now()
  WHERE k.id = v_key.id AND (k.last_used_at IS NULL OR k.last_used_at < now() - interval '1 minute');
  owner_id := v_key.owner_id;
  key_id := v_key.id;
  platform := v_key.platform;
  device_id := v_key.device_id;
  RETURN NEXT;
END;
$$;
REVOKE ALL ON FUNCTION public.inbox_resolve_capture_key(text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.inbox_resolve_capture_key(text) TO service_role;

-- ── Account deletion ────────────────────────────────────────────────────────

-- Every inbox table cascades from auth.users (above). The originals are
-- written by the service role, so their objects have no owner: the deletion
-- listing also takes everything under the user's prefix in inbox-private
-- (delete-account removes them through the Storage API before the Auth
-- delete). Otherwise unchanged from 20260926182918.
CREATE OR REPLACE FUNCTION public.clearlist_deletion_storage(p_user uuid)
RETURNS TABLE(bucket_id text, name text)
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = ''
AS $$
  SELECT o.bucket_id, o.name FROM storage.objects o
  WHERE (o.owner_id = p_user::text OR o.owner = p_user
         OR (o.bucket_id = 'inbox-private' AND starts_with(o.name, p_user::text || '/')))
    AND EXISTS (SELECT 1 FROM public.clearlist_account_deletions d
      WHERE d.user_id = p_user AND d.phase = 'apple_revoked')
  ORDER BY o.bucket_id, o.name LIMIT 500;
$$;
REVOKE ALL ON FUNCTION public.clearlist_deletion_storage(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_deletion_storage(uuid) TO service_role;
