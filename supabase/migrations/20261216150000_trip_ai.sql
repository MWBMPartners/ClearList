-- AI trip itineraries, version one (docs/plans/designs/2026-12-16-ai-trip-itineraries.md;
-- contract in android/docs/API_CONTRACT.md §2.14-§2.16 and §3.22-§3.28).
--
-- NEVER APPLIED; REWRITTEN IN PLACE. This file has not been pushed to any
-- database. It replaces the unfinished draft of commit dd4cfaf7 (a lock
-- trigger on every plan and list write, an unsafe ownership transfer, no
-- tests) and B0's placeholder. Until the feature ships, each AI trips backend
-- batch rewrites it wholesale under the same version; from then on it is
-- frozen like every other migration.
--
-- Part 1 (batch B1a): trip admins and the AI planning switch.
-- Part 2 (batch B1b): drafts, polls and votes, consents and runs, and the
-- member RPCs (state, vote, poll, discard, restore, revoke consent).
-- Part 3 (batch B2a): the trip snapshot and its hash, consent sessions,
-- quotas, the run lifecycle (begin, checkpoint, publish, fail, cancel), the
-- Apple 'trip-ai' service and retention.
-- Part 4 (batch B2b): accepting and editing drafts under the trip lock; and
-- (batch B5b) the drafts the Edge function reads to check their travel first.
-- The F1 security review's fixes are marked "F1 review" where they are: the
-- daily cap counting refunded attempts (M1), every id a caller isn't on as
-- their own local trip and consents kept per mode (L1), consent before a
-- decision's Apple calls (L2), consent and draft retention (L5), rights read
-- again under the decision's locks (L6, L7), plain draft names (L8) and a
-- published row's day within its own stop (I3).
--
-- A trip keeps one owner and its owner / editor / viewer memberships. A
-- delegated trip admin is a grant on the trip's root (trip_admins) held by a
-- member whose role is editor; the owner is always an admin without one.
-- Admins get the AI planning powers of the design's §2 (generate, decide,
-- run polls, appoint and remove other delegated admins) and nothing else:
-- tree shaping, sharing and the owner's other powers stay the owner's.
-- Older apps never read the grants: to them an admin is an editor.
--
-- No stale authority: a grant goes when its holder leaves or is removed,
-- when Stop Sharing deletes the memberships, when their role stops being
-- editor, when the account is deleted, and when the root stops being a trip
-- root or changes owner (the clean-ups below). Rejoining or being made
-- editor again never brings it back: only clearlist_set_trip_admin writes
-- grants. The clean-ups fire only on those membership and trip-shape
-- changes, never on ordinary plan or list writes.
--
-- clearlist_trip_ai_settings is the server's switch for AI generation:
-- 'off' (the default), 'beta' (only the accounts in
-- clearlist_trip_ai_beta_users) or 'on'. It gates new generations only;
-- reading drafts, voting and decisions keep working while it is off.
--
-- Step A. Non-destructive: new tables (no client access), internal helpers,
-- clean-up trigger functions, the member RPCs, the Edge function's service
-- functions, a wider list_activity action check whose two new actions only
-- the server may write, and clearlist_reserve_apple_call replaced in place
-- with one more service. No existing row, policy or grant changes. The only
-- writes to existing tables are an accepted draft's new plan (part 4), as
-- the admin who accepted it.

-- ── The AI planning switch ──────────────────────────────────────────────────

-- One row (id is always true). The operator changes it with SQL; nothing in
-- the apps writes it.
CREATE TABLE public.clearlist_trip_ai_settings (
  id boolean PRIMARY KEY DEFAULT true CONSTRAINT clearlist_trip_ai_settings_one_row CHECK (id),
  generation text NOT NULL DEFAULT 'off'
    CONSTRAINT clearlist_trip_ai_settings_generation_values CHECK (generation IN ('off', 'beta', 'on')),
  -- The data-policy version consent is given under (design §4).
  policy_version integer NOT NULL DEFAULT 1
    CONSTRAINT clearlist_trip_ai_settings_policy_version_range CHECK (policy_version >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
INSERT INTO public.clearlist_trip_ai_settings DEFAULT VALUES;

-- The accounts that may generate while the switch is 'beta'.
CREATE TABLE public.clearlist_trip_ai_beta_users (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  added_at timestamptz NOT NULL DEFAULT now()
);

-- ── Trip admins ─────────────────────────────────────────────────────────────

-- One row per delegated admin of a trip's root. granted_by is who appointed
-- them (kept, as null, when that account is deleted). Written only by
-- clearlist_set_trip_admin; deleted by it and by the clean-ups below.
CREATE TABLE public.trip_admins (
  trip_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  granted_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  granted_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (trip_id, user_id)
);
-- Account deletion: the cascade (user_id) and the SET NULL (granted_by).
-- The primary key serves a trip's admins.
CREATE INDEX trip_admins_user ON public.trip_admins (user_id);
CREATE INDEX trip_admins_granted_by ON public.trip_admins (granted_by) WHERE granted_by IS NOT NULL;

-- ── Row-level security and grants ───────────────────────────────────────────

-- RLS on with no permissive policy (only the restrictive active-account one
-- every public table carries) and no client privilege: anon and
-- authenticated can neither read nor write these tables. Definer code reads
-- them; the service role keeps plain DML for the operator and later batches.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_trip_ai_settings', 'clearlist_trip_ai_beta_users', 'trip_admins'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- ── Helpers (internal: service role only) ───────────────────────────────────

-- Whether p_user may start a new AI generation: the switch is 'on', or
-- 'beta' and they're listed. False for a null user or a missing row.
CREATE FUNCTION public.clearlist_trip_ai_generation_allowed(p_user uuid)
RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT p_user IS NOT NULL AND COALESCE((
    SELECT s.generation = 'on'
           OR (s.generation = 'beta'
               AND EXISTS (SELECT 1 FROM public.clearlist_trip_ai_beta_users b WHERE b.user_id = p_user))
    FROM public.clearlist_trip_ai_settings s WHERE s.id), false);
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_generation_allowed(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_generation_allowed(uuid) TO service_role;

-- Whether p_user manages AI planning on p_trip: p_trip is a live trip root
-- (an itinerary list with no parent, not deleted), p_user's account is
-- active, and they own it or hold a grant while their role on it is editor.
-- A grant held by a viewer counts for nothing (the clean-ups delete it
-- anyway). plpgsql, so the body binds clearlist_user_active when it runs.
CREATE FUNCTION public.clearlist_trip_ai_manager(p_trip uuid, p_user uuid)
RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN p_trip IS NOT NULL AND p_user IS NOT NULL
    AND public.clearlist_user_active(p_user)
    AND EXISTS (
      SELECT 1 FROM public.grocery_lists l
      WHERE l.id = p_trip AND l.layout = 'itinerary' AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
        AND (l.user_id = p_user
             OR EXISTS (SELECT 1 FROM public.trip_admins a
                        JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
                        WHERE a.trip_id = l.id AND a.user_id = p_user AND s.role = 'editor')));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_manager(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_manager(uuid, uuid) TO service_role;

-- ── Clean-ups: no stale authority ───────────────────────────────────────────

-- Leaving, being removed, Stop Sharing (which deletes every membership) and
-- an account deletion (list_shares cascades from auth.users) take the grant.
-- Memberships exist only on roots, so OLD.list_id is the trip.
CREATE FUNCTION public.list_shares_release_trip_admin() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = OLD.list_id AND a.user_id = OLD.user_id;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_trip_admin() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_trip_admin AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_trip_admin();

-- A membership that stops being an editor's (the owner downgrades them to
-- viewer, or writes any other role) takes the grant, so making them an
-- editor again later doesn't make them an admin again. A membership row
-- moved to another person or list (only the owner can write those columns)
-- takes it too. WHEN compares the stored rows, so re-sending the same
-- editor role fires nothing. An editor's demotion or a moved row also takes
-- their "Always allow" for the shared trip: it was only usable while they
-- managed it, and must not come back with a later promotion (F1 review L5;
-- design §4). The function is defined before trip_ai_consents exists;
-- plpgsql reads the table when the trigger runs.
CREATE FUNCTION public.list_shares_demote_trip_admin() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = OLD.list_id AND a.user_id = OLD.user_id;
  IF OLD.role = 'editor' OR NEW.user_id IS DISTINCT FROM OLD.user_id OR NEW.list_id IS DISTINCT FROM OLD.list_id THEN
    DELETE FROM public.trip_ai_consents c WHERE c.trip_id = OLD.list_id AND c.user_id = OLD.user_id AND c.mode = 'shared';
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_demote_trip_admin() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_demote_trip_admin AFTER UPDATE OF role, user_id, list_id ON public.list_shares
  FOR EACH ROW WHEN (NEW.role IS DISTINCT FROM 'editor' OR NEW.user_id IS DISTINCT FROM OLD.user_id
                     OR NEW.list_id IS DISTINCT FROM OLD.list_id)
  EXECUTE FUNCTION public.list_shares_demote_trip_admin();

-- A trip root that stops being one (moved under another trip, or its layout
-- changed) or whose owner changes drops every grant on it, and every
-- "Always allow" for it as a shared trip (F1 review L5). WHEN reads the
-- stored rows, so only an actual change to a trip root fires it: M5's guard
-- keeps a non-owner's shape, and full-row writes of other lists or of an
-- unchanged trip fire nothing. Deleting the trip (deleted_at) keeps the
-- grants with the memberships, for a restore; clearlist_trip_ai_manager
-- ignores a deleted trip.
CREATE FUNCTION public.grocery_lists_release_trip_admins() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = NEW.id;
  DELETE FROM public.trip_ai_consents c WHERE c.trip_id = NEW.id AND c.mode = 'shared';
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_release_trip_admins() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER grocery_lists_release_trip_admins AFTER UPDATE OF parent_list_id, user_id, layout ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.parent_list_id IS NULL AND OLD.layout = 'itinerary'
                     AND (NEW.parent_list_id IS NOT NULL OR NEW.layout IS DISTINCT FROM 'itinerary'
                          OR NEW.user_id IS DISTINCT FROM OLD.user_id))
  EXECUTE FUNCTION public.grocery_lists_release_trip_admins();

-- ── Feed actions ────────────────────────────────────────────────────────────

-- "Olive made Eddie a trip admin" (admin_added) and "Olive removed Eddie as
-- a trip admin" (admin_removed): target_name is the member. Older apps drop
-- actions they don't know (iOS ServicesSharedListSyncEngine.swift:2171,
-- Android Collaboration.kt:93).
ALTER TABLE public.list_activity DROP CONSTRAINT list_activity_action_check;
ALTER TABLE public.list_activity ADD CONSTRAINT list_activity_action_check CHECK (action = ANY (ARRAY[
  'added', 'checked', 'unchecked', 'deleted', 'joined', 'left', 'claimed', 'assigned', 'unassigned',
  'admin_added', 'admin_removed']));

-- Only the server records admin changes. Any member, a viewer included, may
-- post to the feed, so without this a member could post "Vera made Sam a
-- trip admin". clearlist_set_trip_admin inserts as the function's owner;
-- an insert by a client role is refused. SECURITY INVOKER, so current_user
-- is whoever runs the INSERT; WHEN keeps every other feed insert from
-- calling it.
CREATE FUNCTION public.list_activity_admin_actions() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF current_user IN ('anon', 'authenticated') THEN
    RAISE EXCEPTION 'Only the server records admin changes' USING ERRCODE = '42501';
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_activity_admin_actions() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity
  FOR EACH ROW WHEN (NEW.action IN ('admin_added', 'admin_removed'))
  EXECUTE FUNCTION public.list_activity_admin_actions();

-- ── Appointing and removing admins ──────────────────────────────────────────

-- The caller makes p_member a trip admin of p_trip (p_enabled true) or
-- removes them (false; an admin may remove themselves). Returns
-- {"tripId", "adminIds" (the effective delegated admins, sorted),
-- "memberRole" (p_member's role afterwards)}.
--
-- Checks, in this order:
-- 1. A signed-in caller whose account is active: else 42501 "Not a member of
--    this trip" (hint account_unavailable; the other 42501s carry forbidden,
--    the 22023s invalid_request).
-- 2. No null argument: else 22023 "Invalid trip AI request".
-- 3. The caller is a member of p_trip (any role, through the trip's root;
--    NULL also for a list that doesn't exist or is deleted): else 42501 "Not
--    a member of this trip", so nobody off the trip can probe its ids.
-- 4. p_trip is a live trip root: else 22023 "Invalid trip AI request" (a
--    stop, a sub-stop or a list that isn't a trip).
-- 5. The caller is the owner or an admin: else 42501 "Only trip admins can
--    do this". Nothing is locked before this.
-- 6. Under the locks, the caller's rights again (5), then p_member: not the
--    owner (23514 "clearlist_trip_ai: …", hint owner) and a current member
--    whose account is active (hint not_member).
--
-- Concurrency: changes to one trip's admins queue on an advisory lock; then
-- the caller's and the member's membership rows are locked in id order and
-- the caller's rights are read again. A concurrent leave, removal or
-- downgrade of either one either waits for this call (and its clean-up runs
-- after it) or has committed before (and this call sees it).
--
-- Enabling a viewer makes them an editor in the same transaction (the
-- design's §2); removing admin leaves the role alone (both by design: a
-- delegated admin can raise a viewer to editor, an owner decision in
-- ROLLOUT), and takes the member's "Always allow" for the trip. One activity row is
-- written only when the grant changed, authored by the caller (named from
-- their profile, as list_activity_author_name names end users) with the
-- member's name (their membership's display name, else their profile's) as
-- target_name.
CREATE FUNCTION public.clearlist_set_trip_admin(p_trip uuid, p_member uuid, p_enabled boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_owner uuid;
  v_member record;
  v_changed boolean;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_trip IS NULL OR p_member IS NULL OR p_enabled IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_bill_list_role(p_trip, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l
  WHERE l.id = p_trip AND l.layout = 'itinerary' AND l.parent_list_id IS NULL AND l.deleted_at IS NULL;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_trip_ai_manager(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('trip-admins:' || p_trip::text, 0));
  PERFORM 1 FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_trip_ai_manager(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  SELECT s.role, s.display_name INTO v_member FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id = p_member;
  IF p_member = v_owner OR v_member.role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the owner is always a trip admin' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_member.role IS NULL OR NOT public.clearlist_user_active(p_member) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: not a member of this trip' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;

  IF p_enabled THEN
    IF v_member.role = 'viewer' THEN
      UPDATE public.list_shares s SET role = 'editor' WHERE s.list_id = p_trip AND s.user_id = p_member;
    END IF;
    INSERT INTO public.trip_admins (trip_id, user_id, granted_by) VALUES (p_trip, p_member, v_uid)
    ON CONFLICT (trip_id, user_id) DO NOTHING;
    v_changed := FOUND;
  ELSE
    DELETE FROM public.trip_admins a WHERE a.trip_id = p_trip AND a.user_id = p_member;
    v_changed := FOUND;
    -- Their "Always allow" was only usable while they managed the trip (F1 review L5).
    DELETE FROM public.trip_ai_consents c WHERE c.trip_id = p_trip AND c.user_id = p_member AND c.mode = 'shared';
  END IF;

  IF v_changed THEN
    INSERT INTO public.list_activity (list_id, user_id, user_name, action, target_name)
    VALUES (p_trip, v_uid,
      COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = v_uid), 'Someone'),
      CASE WHEN p_enabled THEN 'admin_added' ELSE 'admin_removed' END,
      COALESCE(left(NULLIF(trim(v_member.display_name), ''), 200),
               (SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_member),
               'Someone'));
  END IF;

  RETURN json_build_object(
    'tripId', p_trip,
    'adminIds', COALESCE((
      SELECT json_agg(a.user_id ORDER BY a.user_id) FROM public.trip_admins a
      JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
      WHERE a.trip_id = p_trip AND s.role = 'editor' AND public.clearlist_user_active(a.user_id)), '[]'::json),
    'memberRole', (SELECT s.role FROM public.list_shares s WHERE s.list_id = p_trip AND s.user_id = p_member));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_set_trip_admin(uuid, uuid, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_set_trip_admin(uuid, uuid, boolean) TO authenticated;

-- ═══ Part 2 (B1b): drafts, polls and votes, consents and runs ═══════════════
--
-- AI drafts live in their own tables, never in list_items: older apps see
-- only plans an admin accepted (B2b), and no draft reaches a widget, the
-- Watch, a reminder or a calendar export. Every member of a shared trip reads
-- every draft and its poll tallies; only the owner and admins decide. A trip
-- with no memberships (or not on the server at all) is "local": its drafts
-- are private to the account that asked for them, keyed by that account and
-- the trip id, so nobody can claim another account's trip id. So is any id
-- the caller isn't on (F1 review L1): another account's trip, shared or not,
-- answers exactly as an id that doesn't exist, the caller's own local trip,
-- and nothing done under it ever reaches that trip. None of the
-- four tables is readable by clients: the apps go through the RPCs below,
-- which return one state shape (API_CONTRACT §3.22). Nothing here is
-- published for realtime; the apps poll.

-- ── Consent ("Always allow" for one trip) ───────────────────────────────────

-- One row per account, trip and mode, for "Always allow for this trip";
-- "Allow once" lives on the run. Revoking keeps the row with revoked_at, so a
-- later grant is a new decision. No foreign key on trip_id: local trips
-- aren't on the server. The mode keeps an account's local trip of an id and
-- the shared trip of that id apart (F1 review L1): consent given for one never
-- counts for the other, so a trip that becomes shared, or that its holder
-- joins, asks again. A member leaving a shared trip, or no longer managing
-- it, loses it (triggers below).
CREATE TABLE public.trip_ai_consents (
  trip_id uuid NOT NULL,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  mode text NOT NULL CONSTRAINT trip_ai_consents_mode_values CHECK (mode IN ('shared', 'local')),
  policy_version integer NOT NULL CONSTRAINT trip_ai_consents_policy_version_range CHECK (policy_version >= 1),
  granted_at timestamptz NOT NULL DEFAULT now(),
  revoked_at timestamptz,
  PRIMARY KEY (trip_id, user_id, mode)
);
CREATE INDEX trip_ai_consents_user ON public.trip_ai_consents (user_id);

-- ── Runs ────────────────────────────────────────────────────────────────────

-- One planning session of one account on one trip: consent ('once' or
-- 'always'), then the questionnaire (status 'questions', scope), then at
-- most two generation attempts ('generating' with a stage, then 'ready' or
-- 'failed'), or 'cancelled' / 'expired'. updated_at is the generation's
-- heartbeat. The preferences are the requester's own: no member ever reads
-- them. One live generation per shared trip, and per account on a local trip.
CREATE TABLE public.trip_ai_runs (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  trip_id uuid NOT NULL,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  mode text NOT NULL CONSTRAINT trip_ai_runs_mode_values CHECK (mode IN ('shared', 'local')),
  consent text NOT NULL CONSTRAINT trip_ai_runs_consent_values CHECK (consent IN ('once', 'always')),
  policy_version integer NOT NULL CONSTRAINT trip_ai_runs_policy_version_range CHECK (policy_version >= 1),
  consent_expires_at timestamptz NOT NULL,
  status text NOT NULL DEFAULT 'questions'
    CONSTRAINT trip_ai_runs_status_values CHECK (status IN ('questions', 'generating', 'ready', 'failed', 'cancelled', 'expired')),
  stage text CONSTRAINT trip_ai_runs_stage_values CHECK (stage IN ('model', 'places', 'schedule', 'publish')),
  scope jsonb CONSTRAINT trip_ai_runs_scope_object CHECK (scope IS NULL OR jsonb_typeof(scope) = 'object'),
  preferences jsonb CONSTRAINT trip_ai_runs_preferences_object CHECK (preferences IS NULL OR jsonb_typeof(preferences) = 'object'),
  replace_ids uuid[] CONSTRAINT trip_ai_runs_replace_ids_count CHECK (cardinality(replace_ids) <= 50),
  snapshot_hash text CONSTRAINT trip_ai_runs_snapshot_hash_format CHECK (snapshot_hash ~ '^[0-9a-f]{64}$'),
  attempts smallint NOT NULL DEFAULT 0 CONSTRAINT trip_ai_runs_attempts_range CHECK (attempts BETWEEN 0 AND 2),
  error_code text CONSTRAINT trip_ai_runs_error_code_format CHECK (error_code ~ '^[a-z_]{1,40}$'),
  usage_id uuid,
  model text CONSTRAINT trip_ai_runs_model_length CHECK (char_length(model) <= 100),
  input_tokens integer CONSTRAINT trip_ai_runs_input_tokens_range CHECK (input_tokens >= 0),
  output_tokens integer CONSTRAINT trip_ai_runs_output_tokens_range CHECK (output_tokens >= 0),
  apple_calls integer CONSTRAINT trip_ai_runs_apple_calls_range CHECK (apple_calls >= 0),
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  finished_at timestamptz
);
CREATE INDEX trip_ai_runs_trip ON public.trip_ai_runs (trip_id, created_at DESC);
CREATE INDEX trip_ai_runs_user ON public.trip_ai_runs (user_id, created_at DESC);
-- One live generation per shared trip, whoever started it; on a local trip,
-- per account (another account's runs on the same id are its own).
CREATE UNIQUE INDEX trip_ai_runs_one_live_shared ON public.trip_ai_runs (trip_id)
  WHERE status = 'generating' AND mode = 'shared';
CREATE UNIQUE INDEX trip_ai_runs_one_live_local ON public.trip_ai_runs (trip_id, user_id)
  WHERE status = 'generating' AND mode = 'local';

-- ── Drafts ──────────────────────────────────────────────────────────────────

-- One AI suggestion: typed columns with the bounds list_items has for the
-- same fields (no free JSON from the Edge function). A timed draft has both
-- times, a local day in its zone and at most 8 hours; an untimed one is an
-- Idea. revision counts material edits; votes belong to one revision. A
-- shared draft belongs to the trip; a local one also to its owner_user_id.
-- Text is plain: no control characters, and no bidi or invisible format
-- character (the ones the Edge function's cleaning removes; the zero-width
-- joiners emoji and some scripts need are kept), so an edited name can't
-- spoof its own reading order (F1 review L8).
CREATE TABLE public.trip_ai_suggestions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  trip_id uuid NOT NULL,
  run_id uuid REFERENCES public.trip_ai_runs(id) ON DELETE SET NULL,
  mode text NOT NULL CONSTRAINT trip_ai_suggestions_mode_values CHECK (mode IN ('shared', 'local')),
  owner_user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE,
  list_id uuid NOT NULL,
  name text NOT NULL CONSTRAINT trip_ai_suggestions_name_text
    CHECK (char_length(name) BETWEEN 1 AND 200 AND name !~ '[\u0001-\u001f\u007f-\u009f]'
           AND name !~ '[\u061c\u200b\u200e\u200f\u202a-\u202e\u2060-\u2064\u2066-\u206f\ufeff]'),
  reason text NOT NULL CONSTRAINT trip_ai_suggestions_reason_text
    CHECK (char_length(reason) <= 500 AND reason !~ '[\u0001-\u001f\u007f-\u009f]'
           AND reason !~ '[\u061c\u200b\u200e\u200f\u202a-\u202e\u2060-\u2064\u2066-\u206f\ufeff]'),
  category text NOT NULL CONSTRAINT trip_ai_suggestions_category_values
    CHECK (category IN ('food', 'culture', 'history', 'nature', 'shopping', 'nightlife', 'relaxation')),
  day_date date CONSTRAINT trip_ai_suggestions_day_date_range CHECK (day_date BETWEEN DATE '1970-01-01' AND DATE '9999-12-31'),
  start_at timestamptz CONSTRAINT trip_ai_suggestions_start_at_finite CHECK (isfinite(start_at)),
  end_at timestamptz CONSTRAINT trip_ai_suggestions_end_at_finite CHECK (isfinite(end_at)),
  zone text NOT NULL CONSTRAINT trip_ai_suggestions_zone_format
    CHECK (char_length(zone) <= 64 AND zone ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  place_name text CONSTRAINT trip_ai_suggestions_place_name_length CHECK (char_length(place_name) BETWEEN 1 AND 200),
  place_address text CONSTRAINT trip_ai_suggestions_place_address_length CHECK (char_length(place_address) BETWEEN 1 AND 500),
  place_lat double precision CONSTRAINT trip_ai_suggestions_place_lat_range CHECK (place_lat BETWEEN -90 AND 90),
  place_lng double precision CONSTRAINT trip_ai_suggestions_place_lng_range CHECK (place_lng BETWEEN -180 AND 180),
  place_maps_id text CONSTRAINT trip_ai_suggestions_place_maps_id_format CHECK (place_maps_id ~ '^[!-~]{1,200}$'),
  place_tz text CONSTRAINT trip_ai_suggestions_place_tz_format
    CHECK (char_length(place_tz) <= 64 AND place_tz ~ '^[A-Za-z][A-Za-z0-9_+-]*(/[A-Za-z0-9_+-]+){0,2}$'),
  travel_minutes integer CONSTRAINT trip_ai_suggestions_travel_minutes_range CHECK (travel_minutes BETWEEN 0 AND 600),
  travel_mode text NOT NULL CONSTRAINT trip_ai_suggestions_travel_mode_values CHECK (travel_mode IN ('walk', 'drive', 'transit')),
  transport text NOT NULL CONSTRAINT trip_ai_suggestions_transport_values CHECK (transport IN ('walk', 'car', 'taxi', 'transit')),
  route_source text CONSTRAINT trip_ai_suggestions_route_source_values CHECK (route_source = 'apple'),
  route_checked_at timestamptz CONSTRAINT trip_ai_suggestions_route_checked_at_finite CHECK (isfinite(route_checked_at)),
  validation text NOT NULL DEFAULT 'current'
    CONSTRAINT trip_ai_suggestions_validation_values CHECK (validation IN ('current', 'needs_checking', 'stale')),
  revision integer NOT NULL DEFAULT 1 CONSTRAINT trip_ai_suggestions_revision_range CHECK (revision BETWEEN 1 AND 1000),
  status text NOT NULL DEFAULT 'suggested'
    CONSTRAINT trip_ai_suggestions_status_values CHECK (status IN ('suggested', 'accepted', 'discarded', 'superseded')),
  poll_open boolean NOT NULL DEFAULT false,
  poll_revised_at timestamptz,
  accepted_item_id uuid,
  decided_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  decided_at timestamptz,
  created_at timestamptz NOT NULL DEFAULT now(),
  updated_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT trip_ai_suggestions_local_owner CHECK ((mode = 'local') = (owner_user_id IS NOT NULL)),
  CONSTRAINT trip_ai_suggestions_place_complete CHECK (
    (place_name IS NULL) = (place_lat IS NULL)
    AND (place_lat IS NULL) = (place_lng IS NULL)
    AND (place_name IS NOT NULL OR (place_address IS NULL AND place_maps_id IS NULL AND place_tz IS NULL))),
  CONSTRAINT trip_ai_suggestions_times CHECK (
    (start_at IS NULL) = (end_at IS NULL)
    AND (start_at IS NULL OR (end_at > start_at AND end_at <= start_at + interval '8 hours' AND day_date IS NOT NULL))),
  CONSTRAINT trip_ai_suggestions_poll_open CHECK (NOT poll_open OR (mode = 'shared' AND status = 'suggested')),
  CONSTRAINT trip_ai_suggestions_accepted_item CHECK ((accepted_item_id IS NOT NULL) = (status = 'accepted'))
);
CREATE INDEX trip_ai_suggestions_trip ON public.trip_ai_suggestions (trip_id, status);
CREATE INDEX trip_ai_suggestions_run ON public.trip_ai_suggestions (run_id);
CREATE INDEX trip_ai_suggestions_owner ON public.trip_ai_suggestions (owner_user_id) WHERE owner_user_id IS NOT NULL;
CREATE INDEX trip_ai_suggestions_decided_by ON public.trip_ai_suggestions (decided_by) WHERE decided_by IS NOT NULL;

-- ── Votes ───────────────────────────────────────────────────────────────────

-- A member's opinion of one draft: one row per (draft, member), holding the
-- revision it was cast on. A vote on an older revision counts as no vote.
CREATE TABLE public.trip_ai_votes (
  suggestion_id uuid NOT NULL REFERENCES public.trip_ai_suggestions(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  revision integer NOT NULL CONSTRAINT trip_ai_votes_revision_range CHECK (revision BETWEEN 1 AND 1000),
  value text NOT NULL CONSTRAINT trip_ai_votes_value_values CHECK (value IN ('yes', 'no')),
  updated_at timestamptz NOT NULL DEFAULT clock_timestamp(),
  PRIMARY KEY (suggestion_id, user_id)
);
CREATE INDEX trip_ai_votes_user ON public.trip_ai_votes (user_id);

-- As the part 1 tables: RLS on, only the restrictive active-account policy,
-- no client privilege, plain DML for the service role. No realtime.
DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['trip_ai_consents', 'trip_ai_runs', 'trip_ai_suggestions', 'trip_ai_votes'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated, service_role', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated '
      'USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- ── Clean-up: leaving a trip ────────────────────────────────────────────────

-- Leaving, being removed or Stop Sharing takes the member's votes on the
-- trip's drafts and their "Always allow" for it. Their runs stop at the next
-- checkpoint (part 3). Account deletion cascades.
CREATE FUNCTION public.list_shares_release_trip_ai() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_ai_votes v
  USING public.trip_ai_suggestions s
  WHERE v.suggestion_id = s.id AND s.trip_id = OLD.list_id AND s.mode = 'shared' AND v.user_id = OLD.user_id;
  DELETE FROM public.trip_ai_consents c WHERE c.trip_id = OLD.list_id AND c.user_id = OLD.user_id;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_trip_ai() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_trip_ai AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_trip_ai();

-- ── Helpers (internal) ──────────────────────────────────────────────────────

-- Whole-second UTC: what every reply and request carries (API_CONTRACT §0.3).
CREATE FUNCTION public.clearlist_utc_z(p timestamptz) RETURNS text
LANGUAGE sql IMMUTABLE STRICT SET search_path = '' AS $$
  SELECT to_char(p AT TIME ZONE 'UTC', 'YYYY-MM-DD"T"HH24:MI:SS"Z"');
$$;
REVOKE ALL ON FUNCTION public.clearlist_utc_z(timestamptz) FROM PUBLIC, anon, authenticated;

-- How AI planning treats p_trip: 'shared' for a live trip root with at least
-- one membership; 'local' for a live trip root with none, or an id that
-- isn't a list on the server (a trip kept on the device); 'invalid' for any
-- other list (a stop, a list that isn't a trip, a deleted list). What it means
-- for a given account is clearlist_trip_ai_access's answer.
CREATE FUNCTION public.clearlist_trip_ai_mode(p_trip uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE
    WHEN l.id IS NULL THEN 'local'
    WHEN l.layout = 'itinerary' AND l.parent_list_id IS NULL AND l.deleted_at IS NULL THEN
      CASE WHEN EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id) THEN 'shared' ELSE 'local' END
    ELSE 'invalid' END
  FROM (SELECT p_trip AS id) x LEFT JOIN public.grocery_lists l ON l.id = x.id;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_mode(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_mode(uuid) TO service_role;

-- p_user's access to p_trip: 'shared' or 'local', or the contract's refusal
-- (API_CONTRACT §3.22). The hint is the Edge function's error code. An id
-- the caller isn't on (owner or member of its live tree) is the caller's own
-- local trip of that id, whatever it is on the server: another account's
-- trip, shared or not, its stop, a list, a deleted list, or nothing at all.
-- One answer for all, so ids can't be probed, and everything a local trip
-- holds is keyed by the caller (F1 review L1). A member naming a stop or a
-- list that isn't a trip gets "Invalid". On a local trip the caller manages
-- their own drafts. p_manage asks for the owner or an admin.
CREATE FUNCTION public.clearlist_trip_ai_access(p_user uuid, p_trip uuid, p_manage boolean)
RETURNS text
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text;
BEGIN
  IF p_user IS NULL OR NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_trip IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_bill_list_role(p_trip, p_user) IS NULL THEN
    RETURN 'local';
  END IF;
  v_mode := public.clearlist_trip_ai_mode(p_trip);
  IF v_mode = 'local' THEN
    RETURN 'local';
  END IF;
  IF v_mode = 'invalid' THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF p_manage AND NOT public.clearlist_trip_ai_manager(p_trip, p_user) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  RETURN 'shared';
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_access(uuid, uuid, boolean) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_access(uuid, uuid, boolean) TO service_role;

-- The people a shared trip's tallies count: its owner and every member, with
-- an active account.
CREATE FUNCTION public.clearlist_trip_ai_members(p_trip uuid) RETURNS SETOF uuid
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN QUERY
    SELECT m.u FROM (
      SELECT l.user_id AS u FROM public.grocery_lists l WHERE l.id = p_trip
      UNION SELECT s.user_id FROM public.list_shares s WHERE s.list_id = p_trip) m
    WHERE public.clearlist_user_active(m.u);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_members(uuid) FROM PUBLIC, anon, authenticated;

-- When p_user's "Always allow" for p_trip in p_mode was granted, while it
-- holds: unrevoked, under the current data-policy version, and granted (or
-- granted again) in the last 12 months (CONSENT_MONTHS, flagged for the
-- owner: "Always" lapses after a year unless renewed, and the daily clean-up
-- deletes it; F1 review L5); else null. The one reading of a consent row:
-- the state, a run's checkpoints and a decision's Apple calls all go
-- through it.
CREATE FUNCTION public.clearlist_trip_ai_always(p_user uuid, p_trip uuid, p_mode text) RETURNS timestamptz
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT c.granted_at FROM public.trip_ai_consents c
  WHERE c.trip_id = p_trip AND c.user_id = p_user AND c.mode = p_mode AND c.revoked_at IS NULL
    AND c.policy_version = COALESCE((SELECT s.policy_version FROM public.clearlist_trip_ai_settings s WHERE s.id), 1)
    AND c.granted_at > now() - interval '12 months';
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_always(uuid, uuid, text) FROM PUBLIC, anon, authenticated;

-- One draft as the contract's Suggestion object, for p_user: tallies count
-- the current members' votes on the current revision; myVote is p_user's.
CREATE FUNCTION public.clearlist_trip_ai_suggestion_json(p_suggestion uuid, p_user uuid) RETURNS json
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT json_build_object(
    'id', s.id, 'revision', s.revision, 'listId', s.list_id, 'name', s.name, 'category', s.category,
    'dayDate', to_char(s.day_date, 'YYYY-MM-DD'), 'startAt', public.clearlist_utc_z(s.start_at),
    'endAt', public.clearlist_utc_z(s.end_at), 'zone', s.zone,
    'place', CASE WHEN s.place_name IS NULL THEN NULL ELSE json_build_object('name', s.place_name,
      'address', s.place_address, 'lat', s.place_lat, 'lng', s.place_lng, 'tz', s.place_tz, 'mapsId', s.place_maps_id) END,
    'reason', s.reason, 'travelMinutes', s.travel_minutes, 'travelMode', s.travel_mode, 'transport', s.transport,
    'routeSource', s.route_source, 'routeCheckedAt', public.clearlist_utc_z(s.route_checked_at),
    'validation', s.validation, 'status', s.status, 'pollOpen', s.poll_open,
    'pollRevisedAt', public.clearlist_utc_z(s.poll_revised_at),
    'interested', COALESCE(t.yes, 0), 'notInterested', COALESCE(t.no, 0), 'myVote', t.mine,
    'acceptedItemId', s.accepted_item_id, 'decidedBy', s.decided_by, 'decidedAt', public.clearlist_utc_z(s.decided_at),
    'createdAt', public.clearlist_utc_z(s.created_at))
  FROM public.trip_ai_suggestions s
  LEFT JOIN LATERAL (
    SELECT count(*) FILTER (WHERE v.value = 'yes' AND v.counted)::integer AS yes,
           count(*) FILTER (WHERE v.value = 'no' AND v.counted)::integer AS no,
           max(v.value) FILTER (WHERE v.user_id = p_user) AS mine
    FROM (SELECT v.value, v.user_id,
                 v.user_id IN (SELECT public.clearlist_trip_ai_members(s.trip_id)) AS counted
          FROM public.trip_ai_votes v WHERE v.suggestion_id = s.id AND v.revision = s.revision) v
  ) t ON true
  WHERE s.id = p_suggestion;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_suggestion_json(uuid, uuid) FROM PUBLIC, anon, authenticated;

-- A run as the contract's Run object, for p_user. A generating run whose
-- heartbeat is older than 240 seconds (HEARTBEAT_STALE_SECONDS) reads as
-- failed / interrupted, and a questionnaire past its consent as expired,
-- before any clean-up writes it. Only the requester sees the consent expiry.
CREATE FUNCTION public.clearlist_trip_ai_run_json(p_run uuid, p_user uuid) RETURNS json
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT json_build_object(
    'id', r.id, 'status', x.status, 'stage', CASE WHEN x.status = 'generating' THEN r.stage END,
    'mine', r.user_id = p_user, 'requestedBy', r.user_id, 'scope', r.scope,
    'error', x.error,
    'consentExpiresAt', CASE WHEN r.user_id = p_user THEN public.clearlist_utc_z(r.consent_expires_at) END,
    'createdAt', public.clearlist_utc_z(r.created_at), 'updatedAt', public.clearlist_utc_z(r.updated_at))
  FROM public.trip_ai_runs r
  CROSS JOIN LATERAL (SELECT
    CASE WHEN r.status = 'generating' AND r.updated_at < now() - interval '240 seconds' THEN 'failed'
         WHEN r.status = 'questions' AND r.consent_expires_at <= now() THEN 'expired'
         ELSE r.status END AS status,
    CASE WHEN r.status = 'generating' AND r.updated_at < now() - interval '240 seconds' THEN 'interrupted'
         WHEN r.status IN ('generating', 'questions') THEN NULL
         ELSE r.error_code END AS error) x
  WHERE r.id = p_run;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_run_json(uuid, uuid) FROM PUBLIC, anon, authenticated;

-- ── State ───────────────────────────────────────────────────────────────────

-- The trip's AI state for p_user (API_CONTRACT §3.22, the state object):
-- the switch, the caller's rights and consent, the live run (the trip's
-- generating run whoever started it, else the caller's latest run of the
-- last hour) and the drafts (suggested; discarded in the last 24 hours, for
-- undo; accepted in the last 90 days; never superseded; at most 200). A
-- shared trip shows its shared drafts whose stop is still a live node of the
-- tree; a local trip only p_user's own. Service role: the Edge function's
-- replies. Refusals as clearlist_trip_ai_access.
CREATE FUNCTION public.clearlist_trip_ai_state_for(p_user uuid, p_trip uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_user, p_trip, false);
  v_owner uuid;
  v_run uuid;
  v_granted timestamptz := public.clearlist_trip_ai_always(p_user, p_trip, v_mode);
  v_policy integer := COALESCE((SELECT s.policy_version FROM public.clearlist_trip_ai_settings s WHERE s.id), 1);
BEGIN
  IF v_mode = 'shared' THEN
    SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = p_trip;
    SELECT r.id INTO v_run FROM public.trip_ai_runs r
    WHERE r.trip_id = p_trip AND r.mode = 'shared' AND r.status = 'generating' AND r.updated_at >= now() - interval '240 seconds';
  ELSE
    v_owner := p_user;
    SELECT r.id INTO v_run FROM public.trip_ai_runs r
    WHERE r.trip_id = p_trip AND r.mode = 'local' AND r.user_id = p_user
      AND r.status = 'generating' AND r.updated_at >= now() - interval '240 seconds';
  END IF;
  IF v_run IS NULL THEN
    SELECT r.id INTO v_run FROM public.trip_ai_runs r
    WHERE r.trip_id = p_trip AND r.mode = v_mode AND r.user_id = p_user AND r.created_at >= now() - interval '1 hour'
    ORDER BY r.created_at DESC, r.id DESC LIMIT 1;
  END IF;

  RETURN json_build_object(
    'tripId', p_trip,
    'mode', v_mode,
    'available', public.clearlist_trip_ai_generation_allowed(p_user),
    'policyVersion', v_policy,
    'isOwner', v_owner = p_user,
    'canManage', v_mode = 'local' OR public.clearlist_trip_ai_manager(p_trip, p_user),
    'ownerId', v_owner,
    'adminIds', CASE WHEN v_mode = 'local' THEN '[]'::json ELSE COALESCE((
      SELECT json_agg(a.user_id ORDER BY a.user_id) FROM public.trip_admins a
      JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
      WHERE a.trip_id = p_trip AND s.role = 'editor' AND public.clearlist_user_active(a.user_id)), '[]'::json) END,
    'memberCount', CASE WHEN v_mode = 'local' THEN 1 ELSE (SELECT count(*)::integer FROM public.clearlist_trip_ai_members(p_trip)) END,
    'consent', json_build_object('always', v_granted IS NOT NULL, 'grantedAt', public.clearlist_utc_z(v_granted)),
    'run', CASE WHEN v_run IS NULL THEN NULL ELSE public.clearlist_trip_ai_run_json(v_run, p_user) END,
    'suggestions', COALESCE((
      SELECT json_agg(public.clearlist_trip_ai_suggestion_json(d.id, p_user) ORDER BY d.day_date NULLS LAST, d.start_at NULLS LAST, d.created_at, d.id)
      FROM (
        SELECT s.id, s.day_date, s.start_at, s.created_at FROM public.trip_ai_suggestions s
        WHERE s.trip_id = p_trip AND s.mode = v_mode
          AND (v_mode = 'shared' OR s.owner_user_id = p_user)
          AND (s.status = 'suggested'
               OR (s.status = 'discarded' AND s.decided_at >= now() - interval '24 hours')
               OR (s.status = 'accepted' AND s.decided_at >= now() - interval '90 days'))
          AND (v_mode = 'local' OR EXISTS (
            SELECT 1 FROM public.grocery_lists l
            WHERE l.id = s.list_id AND (l.id = p_trip OR l.root_list_id = p_trip) AND l.deleted_at IS NULL))
        ORDER BY s.day_date NULLS LAST, s.start_at NULLS LAST, s.created_at, s.id
        LIMIT 200) d), '[]'::json),
    'serverTime', public.clearlist_utc_z(now()));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_state_for(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_state_for(uuid, uuid) TO service_role;

-- §3.22: the caller's state. Any member of a shared trip, viewers included;
-- on a local trip, the caller's own. The apps' availability probe sends the
-- zero uuid (a local trip with nothing in it).
CREATE FUNCTION public.clearlist_trip_ai_state(p_trip uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN public.clearlist_trip_ai_state_for(auth.uid(), p_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_state(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_state(uuid) TO authenticated;

-- ── Votes and polls ─────────────────────────────────────────────────────────

-- The caller's draft p_suggestion, checked as the contract says: an unknown
-- id or someone else's local draft is "Not a member" (one answer); a shared
-- draft needs the caller on its still-shared trip (and an admin with
-- p_manage): access answering 'local' means they aren't. Returns the draft's
-- trip and mode. Nothing is locked: callers lock afterwards.
CREATE FUNCTION public.clearlist_trip_ai_draft_access(p_user uuid, p_suggestion uuid, p_manage boolean)
RETURNS TABLE (trip_id uuid, mode text)
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_s record;
BEGIN
  IF p_user IS NULL OR NOT public.clearlist_user_active(p_user) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  SELECT s.trip_id, s.mode, s.owner_user_id INTO v_s FROM public.trip_ai_suggestions s WHERE s.id = p_suggestion;
  IF NOT FOUND OR (v_s.mode = 'local' AND v_s.owner_user_id IS DISTINCT FROM p_user)
     OR (v_s.mode = 'shared' AND public.clearlist_trip_ai_mode(v_s.trip_id) <> 'shared') THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_s.mode = 'shared' AND public.clearlist_trip_ai_access(p_user, v_s.trip_id, p_manage) <> 'shared' THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  RETURN QUERY SELECT v_s.trip_id, v_s.mode;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_draft_access(uuid, uuid, boolean) FROM PUBLIC, anon, authenticated;

-- §3.23: the caller's vote ('yes' or 'no'; null takes it back) on the
-- current revision of a shared draft whose poll is open. Any member, viewers
-- included. Locks the draft FOR SHARE, so a decision or an edit waits for it
-- and a vote waits for them. Returns the draft.
CREATE FUNCTION public.clearlist_trip_ai_vote(p_suggestion uuid, p_revision integer, p_value text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_access record;
  v_s record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_suggestion IS NULL OR p_revision IS NULL OR (p_value IS NOT NULL AND p_value NOT IN ('yes', 'no')) THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_access FROM public.clearlist_trip_ai_draft_access(v_uid, p_suggestion, false);
  IF v_access.mode = 'local' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a private suggestion has no poll' USING ERRCODE = '23514', HINT = 'local_draft';
  END IF;
  SELECT s.status, s.revision, s.poll_open INTO v_s FROM public.trip_ai_suggestions s WHERE s.id = p_suggestion FOR SHARE;
  IF v_s.status <> 'suggested' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion was already decided' USING ERRCODE = '23514', HINT = 'not_suggested';
  END IF;
  IF v_s.revision <> p_revision THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion has changed' USING ERRCODE = '23514', HINT = 'revision_changed';
  END IF;
  IF NOT v_s.poll_open THEN
    RAISE EXCEPTION 'clearlist_trip_ai: voting is closed' USING ERRCODE = '23514', HINT = 'poll_closed';
  END IF;
  IF p_value IS NULL THEN
    DELETE FROM public.trip_ai_votes v WHERE v.suggestion_id = p_suggestion AND v.user_id = v_uid;
  ELSE
    INSERT INTO public.trip_ai_votes AS v (suggestion_id, user_id, revision, value, updated_at)
    VALUES (p_suggestion, v_uid, p_revision, p_value, clock_timestamp())
    ON CONFLICT (suggestion_id, user_id)
    DO UPDATE SET revision = EXCLUDED.revision, value = EXCLUDED.value, updated_at = clock_timestamp();
  END IF;
  RETURN public.clearlist_trip_ai_suggestion_json(p_suggestion, v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_vote(uuid, integer, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_vote(uuid, integer, text) TO authenticated;

-- §3.24: the owner or an admin opens or closes the poll of a suggested
-- shared draft (idempotent). Closing keeps the votes; deciding closes it.
CREATE FUNCTION public.clearlist_trip_ai_poll(p_suggestion uuid, p_revision integer, p_open boolean) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_access record;
  v_s record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_suggestion IS NULL OR p_revision IS NULL OR p_open IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_access FROM public.clearlist_trip_ai_draft_access(v_uid, p_suggestion, true);
  IF v_access.mode = 'local' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a private suggestion has no poll' USING ERRCODE = '23514', HINT = 'local_draft';
  END IF;
  SELECT s.status, s.revision INTO v_s FROM public.trip_ai_suggestions s WHERE s.id = p_suggestion FOR UPDATE;
  IF v_s.status <> 'suggested' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion was already decided' USING ERRCODE = '23514', HINT = 'not_suggested';
  END IF;
  IF v_s.revision <> p_revision THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion has changed' USING ERRCODE = '23514', HINT = 'revision_changed';
  END IF;
  UPDATE public.trip_ai_suggestions s SET poll_open = p_open, updated_at = now()
  WHERE s.id = p_suggestion AND s.poll_open IS DISTINCT FROM p_open;
  RETURN public.clearlist_trip_ai_suggestion_json(p_suggestion, v_uid);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_poll(uuid, integer, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_poll(uuid, integer, boolean) TO authenticated;

-- ── Discard and restore ─────────────────────────────────────────────────────

-- §3.25: the owner or an admin discards 1-50 drafts of one trip, all or
-- nothing, each at the revision they saw. Idempotent: a draft already
-- discarded at that revision is left as it is. Polls close; votes stay for
-- an undo. Suggested drafts of the same stop and day that were 'current'
-- become 'stale' (their travel was planned around the discarded one). The
-- drafts are locked FOR UPDATE in id order. Returns the state.
CREATE FUNCTION public.clearlist_trip_ai_discard(p_items jsonb) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_ids uuid[];
  v_trip uuid;
  v_mode text;
  v_access record;
  v_row record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_items IS NULL OR jsonb_typeof(p_items) <> 'array' OR jsonb_array_length(p_items) NOT BETWEEN 1 AND 50
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_items) e(v)
                WHERE jsonb_typeof(e.v) <> 'object'
                   OR (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(e.v) k) <> ARRAY['revision', 'suggestionId']
                   OR jsonb_typeof(e.v->'suggestionId') <> 'string'
                   OR e.v->>'suggestionId' !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                   OR jsonb_typeof(e.v->'revision') <> 'number' OR e.v->>'revision' !~ '^[0-9]{1,4}$') THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT array_agg(DISTINCT (e.v->>'suggestionId')::uuid) INTO v_ids FROM jsonb_array_elements(p_items) e(v);
  IF cardinality(v_ids) <> jsonb_array_length(p_items) THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  -- Every draft the caller may decide, before anything is locked; then one trip.
  FOR v_row IN SELECT u.id FROM unnest(v_ids) u(id) ORDER BY u.id LOOP
    SELECT * INTO v_access FROM public.clearlist_trip_ai_draft_access(v_uid, v_row.id, true);
    IF v_trip IS NULL THEN
      v_trip := v_access.trip_id; v_mode := v_access.mode;
    ELSIF v_access.trip_id <> v_trip OR v_access.mode <> v_mode THEN
      RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
    END IF;
  END LOOP;

  PERFORM 1 FROM public.trip_ai_suggestions s WHERE s.id = ANY(v_ids) ORDER BY s.id FOR UPDATE;
  FOR v_row IN
    SELECT s.id, s.status, s.revision, (e.v->>'revision')::integer AS seen
    FROM jsonb_array_elements(p_items) e(v) JOIN public.trip_ai_suggestions s ON s.id = (e.v->>'suggestionId')::uuid
    ORDER BY s.id
  LOOP
    IF v_row.revision <> v_row.seen THEN
      RAISE EXCEPTION 'clearlist_trip_ai: the suggestion has changed' USING ERRCODE = '23514', HINT = 'revision_changed';
    END IF;
    IF v_row.status NOT IN ('suggested', 'discarded') THEN
      RAISE EXCEPTION 'clearlist_trip_ai: the suggestion was already decided' USING ERRCODE = '23514', HINT = 'not_suggested';
    END IF;
  END LOOP;

  UPDATE public.trip_ai_suggestions s SET validation = 'stale', updated_at = now()
  WHERE s.trip_id = v_trip AND s.mode = v_mode AND (v_mode = 'shared' OR s.owner_user_id = v_uid)
    AND s.status = 'suggested' AND s.validation = 'current' AND NOT (s.id = ANY(v_ids))
    AND EXISTS (SELECT 1 FROM public.trip_ai_suggestions d
                WHERE d.id = ANY(v_ids) AND d.status = 'suggested' AND d.list_id = s.list_id AND d.day_date = s.day_date);
  UPDATE public.trip_ai_suggestions s
  SET status = 'discarded', poll_open = false, decided_by = v_uid, decided_at = now(), updated_at = now()
  WHERE s.id = ANY(v_ids) AND s.status = 'suggested';
  RETURN public.clearlist_trip_ai_state_for(v_uid, v_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_discard(jsonb) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_discard(jsonb) TO authenticated;

-- §3.26: undo discard. The owner or an admin restores a draft discarded in
-- the last 24 hours, at the same revision, so its votes count again; it
-- comes back 'stale' (the trip may have changed meanwhile) with its poll
-- closed. Restoring a draft that is already suggested at that revision
-- changes nothing (a retried undo). Returns the state.
CREATE FUNCTION public.clearlist_trip_ai_restore(p_suggestion uuid, p_revision integer) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_access record;
  v_s record;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_suggestion IS NULL OR p_revision IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_access FROM public.clearlist_trip_ai_draft_access(v_uid, p_suggestion, true);
  SELECT s.status, s.revision, s.decided_at INTO v_s FROM public.trip_ai_suggestions s WHERE s.id = p_suggestion FOR UPDATE;
  IF v_s.revision <> p_revision THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion has changed' USING ERRCODE = '23514', HINT = 'revision_changed';
  END IF;
  IF v_s.status = 'discarded' AND v_s.decided_at >= now() - interval '24 hours' THEN
    UPDATE public.trip_ai_suggestions s
    SET status = 'suggested', validation = 'stale', poll_open = false, decided_by = NULL, decided_at = NULL, updated_at = now()
    WHERE s.id = p_suggestion;
  ELSIF v_s.status <> 'suggested' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion can''t be restored' USING ERRCODE = '23514', HINT = 'not_restorable';
  END IF;
  RETURN public.clearlist_trip_ai_state_for(v_uid, v_access.trip_id);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_restore(uuid, integer) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_restore(uuid, integer) TO authenticated;

-- ── Revoking consent ────────────────────────────────────────────────────────

-- §3.27: any signed-in account withdraws its own consent for p_trip: its
-- "Always allow" is revoked (in either mode), and its sessions on the trip end (consent
-- expired; a questionnaire or a generation still running is cancelled with
-- error consent_revoked and stops at its next checkpoint). It touches only
-- the caller's rows, so it needs no membership: someone who left can still
-- revoke. {"revoked": true} when anything was still in force.
CREATE FUNCTION public.clearlist_trip_ai_revoke_consent(p_trip uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_consent boolean;
  v_run record;
  v_runs integer;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_trip IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.trip_ai_consents c SET revoked_at = now()
  WHERE c.trip_id = p_trip AND c.user_id = v_uid AND c.revoked_at IS NULL;
  v_consent := FOUND;
  -- Live sessions end as cancelled (a generation's charge is refunded, part 3);
  -- every other session of the caller on the trip can't be resumed.
  FOR v_run IN SELECT r.id FROM public.trip_ai_runs r
    WHERE r.trip_id = p_trip AND r.user_id = v_uid AND r.status IN ('questions', 'generating') ORDER BY r.id FOR UPDATE
  LOOP
    PERFORM public.clearlist_trip_ai_end_run(v_run.id, 'cancelled', 'consent_revoked', NULL);
  END LOOP;
  UPDATE public.trip_ai_runs r SET consent_expires_at = now(), updated_at = now()
  WHERE r.trip_id = p_trip AND r.user_id = v_uid AND (r.consent_expires_at > now() OR r.finished_at >= now());
  GET DIAGNOSTICS v_runs = ROW_COUNT;
  RETURN json_build_object('revoked', v_consent OR v_runs > 0);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_revoke_consent(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_revoke_consent(uuid) TO authenticated;

-- ═══ Part 3 (B2a): snapshots, sessions, quotas and the run lifecycle ═══════
--
-- What the trip-ai Edge function calls to run a generation safely. Every
-- function here is service-only: the Edge function passes the account it
-- authenticated as p_actor, and each function checks that account's rights
-- again itself (design §8: enforce permissions inside service operations).
-- Refusals raise with HINT = the Edge function's error code and, where the
-- contract has extras, DETAIL = a JSON object (API_CONTRACT §2.16).
--
-- Constants, all flagged for the owner (plan §2.6):
--   consent sessions: 20 per account an hour; "Allow once" lasts 30 minutes
--     (a generation started inside it may finish: begin extends it by 5).
--   generations, counted in clearlist_api_usage under endpoint
--     'trip-ai-generation' (no content; the Apple calls have their own
--     endpoint 'trip-ai'): 5 per account in a rolling 24 hours and 20 per UTC
--     calendar month, successful or running; 8 per trip in a rolling 24
--     hours, anyone's; 10 failed attempts (refunded or dead) per account in a
--     rolling 24 hours; 200 attempts for everyone per UTC day (the spend cap:
--     kept, refunded or dead alike, since each may have paid for a model
--     call). A failed run is refunded to its requester's allowance only.
--   a run: 2 attempts; 1-10 stops and 1-7 days; at most 16 drafts published
--     at once and 120 suggested drafts per trip; a heartbeat older than 240
--     seconds is dead.
--   the model: the Edge function's constant is claude-sonnet-5-5 (decided 16
--     December 2026, the receipts' model, about half Opus's price); usage rows
--     record whichever model ran.
--   Apple: the 'trip-ai' service, 60 calls a minute, 120 an hour, 240 a day per
--     account, spending the shared Maps budget.
--   retention (daily job cleanup-trip-ai, 03:45 UTC): runs 30 days after they
--     end; discarded and superseded drafts 30 days; local drafts 30 days;
--     accepted drafts 90 days; a shared trip's drafts 30 days after their
--     last change once the trip isn't shared any more; revoked consents 30
--     days; any "Always allow" 12 months after it was given, unless given
--     again (it stops counting then too).

-- ── The trip snapshot ───────────────────────────────────────────────────────

-- What a generation may know about a shared trip (design §4), and what the
-- apps build for a local trip with the same rules (API_CONTRACT §3.30's
-- localSnapshot; canonical vectors in ios/ClearlistTests/TripAISnapshotVectors.json):
--   nodes: the live root, its live stops and their live sub-stops, by id:
--     id, parentId, name (its first 200 code points), zone (the node's own
--     place zone, else its parent's, else the root's, else null; a zone
--     counts only when the place is complete and the server knows the name
--     as a time zone), startDate and endDate (the local dates of event_at
--     and of event_end_at, else event_at, in that zone; null without a zone
--     or a start), place (name, address, lat, lng, tz: the validated zone).
--   plans: the live plans of those lists that aren't crossed out (a ticked
--     plan counts), by id: id, listId, name, dayDate, startAt, endAt
--     (whole-second UTC), durationMinutes, place (as above), travelMode
--     (walk, drive or transit, else null) and booked (whether a booking
--     reference exists, never its text).
-- No notes, costs, links, assignees, attribution, members or other lists.
CREATE FUNCTION public.clearlist_trip_ai_snapshot(p_trip uuid) RETURNS jsonb
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  WITH lists AS (
    SELECT l.id, l.parent_list_id, l.name, l.event_at, l.event_end_at, l.place_name, l.place_address, l.place_lat,
           l.place_lng, l.place_tz
    FROM public.grocery_lists l
    WHERE (l.id = p_trip OR l.root_list_id = p_trip) AND l.deleted_at IS NULL
  ), nodes AS (
    SELECT n.* FROM lists n WHERE n.id = p_trip AND n.parent_list_id IS NULL
    UNION ALL
    SELECT n.* FROM lists n WHERE n.parent_list_id = p_trip AND EXISTS (SELECT 1 FROM lists r WHERE r.id = p_trip)
    UNION ALL
    SELECT n.* FROM lists n JOIN lists s ON s.id = n.parent_list_id
    WHERE s.parent_list_id = p_trip AND EXISTS (SELECT 1 FROM lists r WHERE r.id = p_trip)
  ), plans AS (
    SELECT i.id, i.list_id, i.name, i.day_date, i.start_at, i.end_at, i.duration_minutes, i.place_name, i.place_address,
           i.place_lat, i.place_lng, i.place_tz, i.travel_mode_to_next, i.booking_ref
    FROM public.list_items i
    WHERE i.list_id IN (SELECT n.id FROM nodes n) AND i.deleted_at IS NULL AND (i.crossed_out_at IS NULL OR i.is_checked)
  ), known AS (
    SELECT z.name FROM pg_catalog.pg_timezone_names z
    WHERE z.name IN (SELECT n.place_tz FROM nodes n UNION SELECT p.place_tz FROM plans p)
  ), own AS (
    SELECT n.*, CASE WHEN n.place_name IS NOT NULL THEN (SELECT k.name FROM known k WHERE k.name = n.place_tz) END AS tz
    FROM nodes n
  ), zoned AS (
    SELECT o.*, COALESCE(o.tz, p.tz, r.tz) AS zone
    FROM own o LEFT JOIN own p ON p.id = o.parent_list_id LEFT JOIN own r ON r.id = p_trip
  )
  SELECT jsonb_build_object(
    'nodes', COALESCE((SELECT jsonb_agg(jsonb_build_object(
      'id', z.id, 'parentId', z.parent_list_id, 'name', left(z.name, 200), 'zone', z.zone,
      'startDate', CASE WHEN z.zone IS NOT NULL AND z.event_at IS NOT NULL
                        THEN to_char(z.event_at AT TIME ZONE z.zone, 'YYYY-MM-DD') END,
      'endDate', CASE WHEN z.zone IS NOT NULL AND z.event_at IS NOT NULL
                      THEN to_char(COALESCE(z.event_end_at, z.event_at) AT TIME ZONE z.zone, 'YYYY-MM-DD') END,
      'place', CASE WHEN z.place_name IS NULL THEN NULL ELSE jsonb_build_object('name', z.place_name,
        'address', z.place_address, 'lat', z.place_lat, 'lng', z.place_lng, 'tz', z.tz) END)
      ORDER BY z.id) FROM zoned z), '[]'::jsonb),
    'plans', COALESCE((SELECT jsonb_agg(jsonb_build_object(
      'id', p.id, 'listId', p.list_id, 'name', left(p.name, 1000), 'dayDate', to_char(p.day_date, 'YYYY-MM-DD'),
      'startAt', public.clearlist_utc_z(p.start_at), 'endAt', public.clearlist_utc_z(p.end_at),
      'durationMinutes', p.duration_minutes,
      'place', CASE WHEN p.place_name IS NULL THEN NULL ELSE jsonb_build_object('name', p.place_name,
        'address', p.place_address, 'lat', p.place_lat, 'lng', p.place_lng,
        'tz', (SELECT k.name FROM known k WHERE k.name = p.place_tz)) END,
      'travelMode', CASE WHEN p.travel_mode_to_next IN ('walk', 'drive', 'transit') THEN p.travel_mode_to_next END,
      'booked', p.booking_ref IS NOT NULL)
      ORDER BY p.id) FROM plans p), '[]'::jsonb));
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_snapshot(uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_snapshot(uuid) TO service_role;

-- SHA-256 of a snapshot's canonical text (jsonb orders keys), lowercase hex:
-- what a run, a publication and a decision compare.
CREATE FUNCTION public.clearlist_trip_ai_hash(p jsonb) RETURNS text
LANGUAGE sql IMMUTABLE STRICT SET search_path = '' AS $$
  SELECT encode(extensions.digest(convert_to(p::text, 'UTF8'), 'sha256'), 'hex');
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_hash(jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_hash(jsonb) TO service_role;

-- A planning stage's view of p_trip for p_actor, who must manage it: the
-- mode, the snapshot (a shared trip's from the server; a local trip's is
-- p_local, the Edge function's validated upload, required there and refused
-- for a shared trip), its hash, the nodes without days (no zone or no
-- start: the trip_incomplete ones, sorted), and whether p_actor's consent
-- holds now (clearlist_trip_ai_consent_live: a decision asks Apple only then).
CREATE FUNCTION public.clearlist_trip_ai_prepare(p_actor uuid, p_trip uuid, p_local jsonb) RETURNS jsonb
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_snapshot jsonb;
BEGIN
  IF v_mode = 'shared' THEN
    IF p_local IS NOT NULL THEN
      RAISE EXCEPTION 'clearlist_trip_ai: a shared trip is read from the server' USING ERRCODE = '22023', HINT = 'snapshot_not_allowed';
    END IF;
    v_snapshot := public.clearlist_trip_ai_snapshot(p_trip);
  ELSE
    IF p_local IS NULL OR jsonb_typeof(p_local) <> 'object' OR jsonb_typeof(p_local->'nodes') <> 'array'
       OR jsonb_typeof(p_local->'plans') <> 'array' THEN
      RAISE EXCEPTION 'clearlist_trip_ai: a local trip needs its snapshot' USING ERRCODE = '22023', HINT = 'snapshot_required';
    END IF;
    v_snapshot := p_local;
  END IF;
  RETURN jsonb_build_object('mode', v_mode, 'snapshot', v_snapshot, 'hash', public.clearlist_trip_ai_hash(v_snapshot),
    'incomplete', COALESCE((SELECT jsonb_agg(n->>'id' ORDER BY n->>'id') FROM jsonb_array_elements(v_snapshot->'nodes') n
                            WHERE n->>'startDate' IS NULL OR n->>'zone' IS NULL), '[]'::jsonb),
    'consent', public.clearlist_trip_ai_consent_live(p_actor, p_trip, v_mode));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_prepare(uuid, uuid, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_prepare(uuid, uuid, jsonb) TO service_role;

-- ── Runs: shared pieces ─────────────────────────────────────────────────────

-- Whether p is a real calendar day written YYYY-MM-DD (no exception for 2027-02-30).
CREATE FUNCTION public.clearlist_trip_ai_is_day(p text) RETURNS boolean
LANGUAGE plpgsql IMMUTABLE SET search_path = '' AS $$
BEGIN
  RETURN p ~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}$' AND to_char(p::date, 'YYYY-MM-DD') = p;
EXCEPTION WHEN OTHERS THEN
  RETURN false;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_is_day(text) FROM PUBLIC, anon, authenticated;

-- Whether a run's consent still holds: its session hasn't expired, it was
-- given under the current data-policy version, and an "always" session's
-- consent still holds (clearlist_trip_ai_always).
CREATE FUNCTION public.clearlist_trip_ai_consent_ok(p_run uuid) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT COALESCE((
    SELECT r.consent_expires_at > now()
       AND r.policy_version = COALESCE((SELECT s.policy_version FROM public.clearlist_trip_ai_settings s WHERE s.id), 1)
       AND (r.consent = 'once' OR public.clearlist_trip_ai_always(r.user_id, r.trip_id, r.mode) IS NOT NULL)
    FROM public.trip_ai_runs r WHERE r.id = p_run), false);
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_consent_ok(uuid) FROM PUBLIC, anon, authenticated;

-- Whether p_user's consent to p_trip's data leaving the server (in mode
-- p_mode) holds now: their "Always allow" (clearlist_trip_ai_always), or an
-- "Allow once" session of theirs on the trip whose consent hasn't ended,
-- under the current data-policy version. A decision (accept, edit) asks
-- Apple about the trip's places only then; otherwise its travel is
-- unverified and the admin confirms it (F1 review L2; design §4: consent
-- blocks every external planning call until it is given).
CREATE FUNCTION public.clearlist_trip_ai_consent_live(p_user uuid, p_trip uuid, p_mode text) RETURNS boolean
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT public.clearlist_trip_ai_always(p_user, p_trip, p_mode) IS NOT NULL
      OR EXISTS (SELECT 1 FROM public.trip_ai_runs r
                 WHERE r.trip_id = p_trip AND r.user_id = p_user AND r.mode = p_mode AND r.consent = 'once'
                   AND r.consent_expires_at > now()
                   AND r.policy_version = COALESCE((SELECT s.policy_version FROM public.clearlist_trip_ai_settings s WHERE s.id), 1));
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_consent_live(uuid, uuid, text) FROM PUBLIC, anon, authenticated;

-- A whole number from a JSON value, or null (usage figures).
CREATE FUNCTION public.clearlist_trip_ai_count(p jsonb) RETURNS integer
LANGUAGE sql IMMUTABLE SET search_path = '' AS $$
  SELECT CASE WHEN jsonb_typeof(p) = 'number' AND p::text ~ '^[0-9]{1,9}$' THEN p::text::integer END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_count(jsonb) FROM PUBLIC, anon, authenticated;

-- Ends a live run (questions or generating) as p_status with error p_code,
-- recording p_usage ({model, inputTokens, outputTokens, latencyMs,
-- appleCalls}, nothing else), and settles its usage row: kept for 'ready',
-- refunded (success false, the code) otherwise. Does nothing to a run that
-- has already ended, so every caller may retry it.
CREATE FUNCTION public.clearlist_trip_ai_end_run(p_run uuid, p_status text, p_code text, p_usage jsonb) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_usage uuid;
  v_ready boolean := p_status = 'ready';
BEGIN
  IF p_status NOT IN ('ready', 'failed', 'cancelled', 'expired')
     OR (p_usage IS NOT NULL AND (jsonb_typeof(p_usage) <> 'object' OR EXISTS (
       SELECT 1 FROM jsonb_object_keys(p_usage) k WHERE k NOT IN ('model', 'inputTokens', 'outputTokens', 'latencyMs', 'appleCalls'))))
     OR (p_usage ? 'model' AND (jsonb_typeof(p_usage->'model') <> 'string' OR p_usage->>'model' !~ '^[a-z0-9.-]{1,100}$')) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: invalid run outcome' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  UPDATE public.trip_ai_runs r SET
    status = p_status, error_code = CASE WHEN v_ready THEN NULL ELSE p_code END,
    stage = CASE WHEN v_ready THEN r.stage END, finished_at = now(), updated_at = now(),
    model = COALESCE(p_usage->>'model', r.model),
    input_tokens = COALESCE(public.clearlist_trip_ai_count(p_usage->'inputTokens'), r.input_tokens),
    output_tokens = COALESCE(public.clearlist_trip_ai_count(p_usage->'outputTokens'), r.output_tokens),
    apple_calls = COALESCE(public.clearlist_trip_ai_count(p_usage->'appleCalls'), r.apple_calls)
  WHERE r.id = p_run AND r.status IN ('questions', 'generating')
  RETURNING CASE WHEN r.attempts > 0 THEN r.usage_id END INTO v_usage;
  IF NOT FOUND THEN
    RETURN false;
  END IF;
  UPDATE public.clearlist_api_usage a SET
    success = v_ready, error_code = CASE WHEN v_ready THEN NULL ELSE left(COALESCE(p_code, p_status), 40) END,
    model = left(p_usage->>'model', 100),
    input_tokens = public.clearlist_trip_ai_count(p_usage->'inputTokens'),
    output_tokens = public.clearlist_trip_ai_count(p_usage->'outputTokens'),
    latency_ms = public.clearlist_trip_ai_count(p_usage->'latencyMs')
  WHERE a.id = v_usage AND a.endpoint = 'trip-ai-generation' AND a.error_code = 'PENDING';
  RETURN true;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_end_run(uuid, text, text, jsonb) FROM PUBLIC, anon, authenticated;

-- Frees p_trip of generations whose heartbeat stopped (failed, interrupted,
-- refunded): on a shared trip anyone's, on a local trip p_user's.
CREATE FUNCTION public.clearlist_trip_ai_free_stale(p_trip uuid, p_mode text, p_user uuid) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_run record;
BEGIN
  FOR v_run IN SELECT r.id FROM public.trip_ai_runs r
    WHERE r.trip_id = p_trip AND r.mode = p_mode AND (p_mode = 'shared' OR r.user_id = p_user)
      AND r.status = 'generating' AND r.updated_at < now() - interval '240 seconds'
    ORDER BY r.id FOR UPDATE
  LOOP
    PERFORM public.clearlist_trip_ai_end_run(v_run.id, 'failed', 'interrupted', NULL);
  END LOOP;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_free_stale(uuid, text, uuid) FROM PUBLIC, anon, authenticated;

-- p_actor's run p_run on p_trip (whose mode is p_mode), locked FOR UPDATE: a
-- run that doesn't exist or belongs to another trip or mode is run_not_found;
-- someone else's run is consent_required (it isn't the caller's session).
CREATE FUNCTION public.clearlist_trip_ai_own_run(p_actor uuid, p_trip uuid, p_mode text, p_run uuid)
RETURNS SETOF public.trip_ai_runs
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_run public.trip_ai_runs;
BEGIN
  SELECT * INTO v_run FROM public.trip_ai_runs r WHERE r.id = p_run FOR UPDATE;
  IF NOT FOUND OR v_run.trip_id <> p_trip OR v_run.mode <> p_mode THEN
    RAISE EXCEPTION 'clearlist_trip_ai: no such run' USING ERRCODE = '22023', HINT = 'run_not_found';
  END IF;
  IF v_run.user_id <> p_actor THEN
    RAISE EXCEPTION 'clearlist_trip_ai: not your planning session' USING ERRCODE = '42501', HINT = 'consent_required';
  END IF;
  RETURN NEXT v_run;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_own_run(uuid, uuid, text, uuid) FROM PUBLIC, anon, authenticated;

-- ── Consent sessions ────────────────────────────────────────────────────────

-- The Edge op 'consent': p_actor (owner or admin; a local trip's own
-- account), with generation allowed for them, starts a planning session on
-- p_trip: a run in 'questions' whose consent lasts 30 minutes. 'always' also
-- stores "Always allow" for this account and trip under the current policy
-- version (granted again, revoked_at cleared). Their earlier questionnaires
-- on the trip expire. While a generation is live on the trip (anyone's on a
-- shared trip) it is run_active: the state shows that run instead. At most
-- 20 sessions per account an hour (rate_limited, DETAIL {"retryAfter":
-- seconds}). Returns the state, whose run is the new questionnaire. The
-- consent row is the trip's in this mode (an account's local trip of an id
-- and the shared trip of that id never share one).
CREATE FUNCTION public.clearlist_trip_ai_open_run(p_actor uuid, p_trip uuid, p_consent text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_policy integer := COALESCE((SELECT s.policy_version FROM public.clearlist_trip_ai_settings s WHERE s.id), 1);
  v_oldest timestamptz;
BEGIN
  IF p_consent IS NULL OR p_consent NOT IN ('once', 'always') THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_trip_ai_generation_allowed(p_actor) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: generation is off' USING ERRCODE = 'P0001', HINT = 'generation_unavailable';
  END IF;
  -- Another admin's live generation: they see it instead of starting a second (design §3.5).
  IF EXISTS (SELECT 1 FROM public.trip_ai_runs r WHERE r.trip_id = p_trip AND r.mode = v_mode AND r.status = 'generating'
             AND r.updated_at >= now() - interval '240 seconds' AND (v_mode = 'shared' OR r.user_id = p_actor)) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a generation is running on this trip' USING ERRCODE = 'P0001', HINT = 'run_active';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('trip-ai-session:' || p_actor::text, 0));
  SELECT r.created_at INTO v_oldest FROM public.trip_ai_runs r
  WHERE r.user_id = p_actor AND r.created_at > now() - interval '1 hour'
  ORDER BY r.created_at DESC OFFSET 19 LIMIT 1;
  IF FOUND THEN
    RAISE EXCEPTION 'clearlist_trip_ai: too many planning sessions' USING ERRCODE = 'P0001', HINT = 'rate_limited',
      DETAIL = json_build_object('retryAfter', greatest(1, ceil(extract(epoch FROM v_oldest + interval '1 hour' - now())))::int)::text;
  END IF;
  UPDATE public.trip_ai_runs r SET status = 'expired', finished_at = now(), updated_at = now()
  WHERE r.trip_id = p_trip AND r.user_id = p_actor AND r.status = 'questions';
  INSERT INTO public.trip_ai_runs (trip_id, user_id, mode, consent, policy_version, consent_expires_at)
  VALUES (p_trip, p_actor, v_mode, p_consent, v_policy, now() + interval '30 minutes');
  IF p_consent = 'always' THEN
    INSERT INTO public.trip_ai_consents AS c (trip_id, user_id, mode, policy_version, granted_at, revoked_at)
    VALUES (p_trip, p_actor, v_mode, v_policy, now(), NULL)
    ON CONFLICT (trip_id, user_id, mode) DO UPDATE SET policy_version = EXCLUDED.policy_version, granted_at = now(), revoked_at = NULL;
  END IF;
  RETURN public.clearlist_trip_ai_state_for(p_actor, p_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_open_run(uuid, uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_open_run(uuid, uuid, text) TO service_role;

-- The Edge op 'questions': stores the scope of p_actor's questionnaire run.
-- p_scope is exactly {"listIds": 1-10 distinct lowercase stop ids, "days":
-- 1-7 distinct YYYY-MM-DD}; every stop must be a node of the trip's snapshot
-- (the server's, or p_local for a local trip) with days, and every day within
-- the chosen stops' days. Refusals: scope_invalid (DETAIL {"reason": shape,
-- unknown_stop or day_outside}), trip_incomplete (DETAIL {"listIds": the
-- chosen stops without days}), consent_required (consent over, or not the
-- questionnaire any more), run_active (it is generating). Returns the state.
CREATE FUNCTION public.clearlist_trip_ai_set_scope(p_actor uuid, p_trip uuid, p_run uuid, p_scope jsonb, p_local jsonb)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_prep jsonb := public.clearlist_trip_ai_prepare(p_actor, p_trip, p_local);
  v_run public.trip_ai_runs;
  v_lists text[];
  v_days text[];
  v_missing jsonb;
BEGIN
  IF NOT public.clearlist_trip_ai_generation_allowed(p_actor) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: generation is off' USING ERRCODE = 'P0001', HINT = 'generation_unavailable';
  END IF;
  SELECT * INTO v_run FROM public.clearlist_trip_ai_own_run(p_actor, p_trip, v_prep->>'mode', p_run);
  IF v_run.status = 'generating' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the run is generating' USING ERRCODE = 'P0001', HINT = 'run_active';
  END IF;
  IF v_run.status <> 'questions' OR NOT public.clearlist_trip_ai_consent_ok(p_run) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: consent is needed again' USING ERRCODE = '42501', HINT = 'consent_required';
  END IF;
  IF p_scope IS NULL OR jsonb_typeof(p_scope) <> 'object'
     OR (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(p_scope) k) <> ARRAY['days', 'listIds']
     OR jsonb_typeof(p_scope->'listIds') <> 'array' OR jsonb_typeof(p_scope->'days') <> 'array'
     OR jsonb_array_length(p_scope->'listIds') NOT BETWEEN 1 AND 10 OR jsonb_array_length(p_scope->'days') NOT BETWEEN 1 AND 7
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_scope->'listIds') e
                WHERE jsonb_typeof(e) <> 'string' OR e #>> '{}' !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$')
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_scope->'days') e
                WHERE jsonb_typeof(e) <> 'string' OR NOT public.clearlist_trip_ai_is_day(e #>> '{}')) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: invalid scope' USING ERRCODE = '22023', HINT = 'scope_invalid', DETAIL = '{"reason":"shape"}';
  END IF;
  SELECT array_agg(DISTINCT e ORDER BY e) INTO v_lists FROM jsonb_array_elements_text(p_scope->'listIds') e;
  SELECT array_agg(DISTINCT e ORDER BY e) INTO v_days FROM jsonb_array_elements_text(p_scope->'days') e;
  IF cardinality(v_lists) <> jsonb_array_length(p_scope->'listIds') OR cardinality(v_days) <> jsonb_array_length(p_scope->'days') THEN
    RAISE EXCEPTION 'clearlist_trip_ai: invalid scope' USING ERRCODE = '22023', HINT = 'scope_invalid', DETAIL = '{"reason":"shape"}';
  END IF;
  IF EXISTS (SELECT 1 FROM unnest(v_lists) l WHERE NOT EXISTS (
       SELECT 1 FROM jsonb_array_elements(v_prep->'snapshot'->'nodes') n WHERE n->>'id' = l)) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a stop is not in the trip' USING ERRCODE = '22023', HINT = 'scope_invalid',
      DETAIL = '{"reason":"unknown_stop"}';
  END IF;
  SELECT jsonb_agg(l ORDER BY l) INTO v_missing FROM unnest(v_lists) l WHERE l IN (SELECT jsonb_array_elements_text(v_prep->'incomplete'));
  IF v_missing IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_trip_ai: stops need dates and a place' USING ERRCODE = '22023', HINT = 'trip_incomplete',
      DETAIL = jsonb_build_object('listIds', v_missing)::text;
  END IF;
  IF EXISTS (SELECT 1 FROM unnest(v_days) d WHERE NOT EXISTS (
       SELECT 1 FROM jsonb_array_elements(v_prep->'snapshot'->'nodes') n
       WHERE n->>'id' = ANY(v_lists) AND d BETWEEN n->>'startDate' AND n->>'endDate')) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a day is outside the chosen stops' USING ERRCODE = '22023', HINT = 'scope_invalid',
      DETAIL = '{"reason":"day_outside"}';
  END IF;
  UPDATE public.trip_ai_runs r SET scope = jsonb_build_object('listIds', to_jsonb(v_lists), 'days', to_jsonb(v_days)), updated_at = now()
  WHERE r.id = p_run;
  RETURN public.clearlist_trip_ai_state_for(p_actor, p_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_set_scope(uuid, uuid, uuid, jsonb, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_set_scope(uuid, uuid, uuid, jsonb, jsonb) TO service_role;

-- ── Starting a generation: quotas ───────────────────────────────────────────

-- The Edge op 'generate': starts (or restarts) p_actor's run as a
-- generation. Returns {"allowed", "reason", "retry_after", "run"}:
--   allowed true: charged and 'generating' (attempts + 1); the Edge function
--     starts the background work. A once session is extended to cover it.
--   reason 'running' (already generating: same run, no new charge), 'ready'
--     (done), 'run_active' (another live run on the trip), 'consent_required'
--     (the session is over: cancelled, expired, consent gone, or both
--     attempts used), 'generation_unavailable' (the switch), 'rate_limited'
--     or 'budget_exhausted' (with retry_after in seconds).
-- Quotas, in clearlist_api_usage rows of endpoint 'trip-ai-generation' (one
-- per attempt: PENDING while it runs, kept when it publishes, refunded when
-- it fails; a PENDING row older than 15 minutes is dead): per account 5 in a
-- rolling 24 hours and 20 in the UTC month (kept or running), 10 failed in a
-- rolling 24 hours (refunded or dead); per trip 8 in a rolling 24 hours (kept
-- or running); for everyone 200 attempts per UTC day, whatever became of
-- them (each may have paid for a model call; a refund never reopens it). Raises
-- for access (as clearlist_trip_ai_access), run_not_found / consent_required
-- (not the caller's run), and invalid_request (no scope yet, bad arguments).
-- Begins queue on one lock, so no quota can be passed by sending requests
-- together; generations whose heartbeat stopped are freed first.
CREATE FUNCTION public.clearlist_trip_ai_begin(p_actor uuid, p_trip uuid, p_run uuid, p_preferences jsonb, p_replace uuid[],
  p_snapshot_hash text)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_user_day CONSTANT integer := 5;
  c_user_month CONSTANT integer := 20;
  c_trip_day CONSTANT integer := 8;
  c_failed_day CONSTANT integer := 10;
  c_global_day CONSTANT integer := 200;
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_run public.trip_ai_runs;
  v_month timestamptz := date_trunc('month', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC';
  v_midnight timestamptz := date_trunc('day', now() AT TIME ZONE 'UTC') AT TIME ZONE 'UTC';
  v_at timestamptz;
  v_usage uuid;
  v_n integer;
BEGIN
  IF p_preferences IS NULL OR jsonb_typeof(p_preferences) <> 'object' OR cardinality(p_replace) > 50
     OR p_snapshot_hash IS NULL OR p_snapshot_hash !~ '^[0-9a-f]{64}$' THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM pg_advisory_xact_lock(hashtextextended('trip-ai-begin', 0));
  SELECT * INTO v_run FROM public.clearlist_trip_ai_own_run(p_actor, p_trip, v_mode, p_run);
  PERFORM public.clearlist_trip_ai_free_stale(p_trip, v_mode, p_actor);
  SELECT * INTO v_run FROM public.trip_ai_runs r WHERE r.id = p_run;

  IF v_run.status = 'generating' THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'running', 'retry_after', NULL, 'run', public.clearlist_trip_ai_run_json(p_run, p_actor));
  ELSIF v_run.status = 'ready' THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'ready', 'retry_after', NULL, 'run', public.clearlist_trip_ai_run_json(p_run, p_actor));
  ELSIF v_run.status NOT IN ('questions', 'failed') OR v_run.attempts >= 2 OR NOT public.clearlist_trip_ai_consent_ok(p_run) THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'consent_required', 'retry_after', NULL, 'run', public.clearlist_trip_ai_run_json(p_run, p_actor));
  END IF;
  IF v_run.scope IS NULL THEN
    RAISE EXCEPTION 'clearlist_trip_ai: choose what to plan first' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT public.clearlist_trip_ai_generation_allowed(p_actor) THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'generation_unavailable', 'retry_after', NULL, 'run', NULL);
  END IF;
  IF EXISTS (SELECT 1 FROM public.trip_ai_runs r WHERE r.trip_id = p_trip AND r.mode = v_mode AND r.status = 'generating'
             AND (v_mode = 'shared' OR r.user_id = p_actor)) THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'run_active', 'retry_after', NULL, 'run', NULL);
  END IF;

  -- Per account: a rolling day, the UTC month, refunded attempts.
  SELECT a.called_at INTO v_at FROM public.clearlist_api_usage a
  WHERE a.user_id = p_actor AND a.endpoint = 'trip-ai-generation' AND a.called_at > now() - interval '24 hours'
    AND a.success AND NOT (COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < now() - interval '15 minutes')
  ORDER BY a.called_at DESC OFFSET c_user_day - 1 LIMIT 1;
  IF FOUND THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_at + interval '24 hours' - now())))::int, 'run', NULL);
  END IF;
  SELECT count(*) INTO v_n FROM public.clearlist_api_usage a
  WHERE a.user_id = p_actor AND a.endpoint = 'trip-ai-generation' AND a.called_at >= v_month
    AND a.success AND NOT (COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < now() - interval '15 minutes');
  IF v_n >= c_user_month THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_month + interval '1 month' - now())))::int, 'run', NULL);
  END IF;
  -- Failed attempts: refunded ones, and dead reservations (a generation that never settled may well have paid for
  -- its model call; it is refunded from the allowance above, not from this cap).
  SELECT a.called_at INTO v_at FROM public.clearlist_api_usage a
  WHERE a.user_id = p_actor AND a.endpoint = 'trip-ai-generation' AND a.called_at > now() - interval '24 hours'
    AND (NOT a.success OR (COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < now() - interval '15 minutes'))
  ORDER BY a.called_at DESC OFFSET c_failed_day - 1 LIMIT 1;
  IF FOUND THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_at + interval '24 hours' - now())))::int, 'run', NULL);
  END IF;
  -- Per trip: anyone's generations on it (a local trip: the account's).
  SELECT a.called_at INTO v_at FROM public.clearlist_api_usage a JOIN public.trip_ai_runs r ON r.usage_id = a.id
  WHERE r.trip_id = p_trip AND r.mode = v_mode AND (v_mode = 'shared' OR r.user_id = p_actor)
    AND a.called_at > now() - interval '24 hours'
    AND a.success AND NOT (COALESCE(a.error_code, '') = 'PENDING' AND a.called_at < now() - interval '15 minutes')
  ORDER BY a.called_at DESC OFFSET c_trip_day - 1 LIMIT 1;
  IF FOUND THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_at + interval '24 hours' - now())))::int, 'run', NULL);
  END IF;
  -- Everyone: the day's spend cap bounds paid model calls, so it counts every attempt started today, kept,
  -- refunded, running or dead: a refund gives the requester's allowance back, never the day's money (F1 review M1).
  SELECT count(*) INTO v_n FROM public.clearlist_api_usage a
  WHERE a.endpoint = 'trip-ai-generation' AND a.called_at >= v_midnight;
  IF v_n >= c_global_day THEN
    RETURN jsonb_build_object('allowed', false, 'reason', 'budget_exhausted',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_midnight + interval '1 day' - now())))::int, 'run', NULL);
  END IF;

  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_actor, 'trip-ai-generation', true, 'PENDING') RETURNING id INTO v_usage;
  UPDATE public.trip_ai_runs r SET
    status = 'generating', stage = NULL, error_code = NULL, finished_at = NULL,
    preferences = p_preferences, replace_ids = COALESCE(p_replace, '{}'), snapshot_hash = p_snapshot_hash,
    attempts = r.attempts + 1, usage_id = v_usage, updated_at = now(),
    consent_expires_at = CASE WHEN r.consent = 'always' THEN now() + interval '30 minutes'
                              ELSE greatest(r.consent_expires_at, now() + interval '5 minutes') END
  WHERE r.id = p_run;
  RETURN jsonb_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL, 'run', public.clearlist_trip_ai_run_json(p_run, p_actor));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_begin(uuid, uuid, uuid, jsonb, uuid[], text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_begin(uuid, uuid, uuid, jsonb, uuid[], text) TO service_role;

-- ── During a generation ─────────────────────────────────────────────────────

-- Before each stage (model, places, schedule, publish): the run must still
-- be generating with a live heartbeat, its requester active and still
-- managing the trip (a shared trip: still shared, owner or admin with the
-- editor role), and its consent still holding. Then the heartbeat and stage
-- are written. Otherwise the run is ended here (refunded) and the answer
-- says why: {"ok": false, "code": cancelled | consent_revoked | forbidden |
-- interrupted | run_not_found | <the run's error>}. {"ok": true} to go on.
CREATE FUNCTION public.clearlist_trip_ai_checkpoint(p_run uuid, p_stage text) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_run public.trip_ai_runs;
  v_code text;
BEGIN
  IF p_stage IS NULL OR p_stage NOT IN ('model', 'places', 'schedule', 'publish') THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT * INTO v_run FROM public.trip_ai_runs r WHERE r.id = p_run FOR UPDATE;
  IF NOT FOUND THEN
    RETURN jsonb_build_object('ok', false, 'code', 'run_not_found');
  END IF;
  IF v_run.status <> 'generating' THEN
    RETURN jsonb_build_object('ok', false, 'code', COALESCE(v_run.error_code, CASE v_run.status WHEN 'cancelled' THEN 'cancelled' ELSE 'interrupted' END));
  END IF;
  v_code := CASE
    WHEN v_run.updated_at < now() - interval '240 seconds' THEN 'interrupted'
    WHEN NOT public.clearlist_user_active(v_run.user_id) THEN 'forbidden'
    WHEN v_run.mode = 'shared' AND (public.clearlist_trip_ai_mode(v_run.trip_id) <> 'shared'
                                    OR NOT public.clearlist_trip_ai_manager(v_run.trip_id, v_run.user_id)) THEN 'forbidden'
    WHEN NOT public.clearlist_trip_ai_consent_ok(p_run) THEN 'consent_revoked'
  END;
  IF v_code IS NOT NULL THEN
    PERFORM public.clearlist_trip_ai_end_run(p_run, 'failed', v_code, NULL);
    RETURN jsonb_build_object('ok', false, 'code', v_code);
  END IF;
  UPDATE public.trip_ai_runs r SET stage = p_stage, updated_at = now() WHERE r.id = p_run;
  RETURN jsonb_build_object('ok', true, 'code', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_checkpoint(uuid, text) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_checkpoint(uuid, text) TO service_role;

-- Publishes a run's drafts, all or nothing. First the 'publish' checkpoint
-- (its answer is returned if it fails). On a shared trip p_snapshot_hash
-- must still be the trip's: otherwise {"ok": false, "code": "trip_changed"}
-- and nothing changes (the run stays generating, so the Edge function can
-- reschedule once). p_rows: 0-16 objects, each with exactly the keys listId,
-- name, category, zone, reason, travelMode, transport, validation (required)
-- and dayDate, startAt, endAt, place {name, address, lat, lng, tz, mapsId},
-- travelMinutes, routeSource, routeCheckedAt (optional, may be null). A row
-- must be on a stop and day of the run's scope; on a shared trip its stop
-- must be in the trip, its zone the stop's and its day one of the stop's own
-- days (F1 review I3); a timed row's start falls on
-- its day in its zone; every table CHECK holds; the trip may hold at most 120
-- suggested drafts afterwards. Any failure raises (invalid_rows, or too_many
-- with hint too_many) and publishes nothing. Then the run's replace_ids that
-- are still suggested drafts of this trip become 'superseded' (polls
-- closed), the run is 'ready' and its usage kept with p_usage.
-- {"ok": true, "suggestionIds": [...]}.
CREATE FUNCTION public.clearlist_trip_ai_publish(p_run uuid, p_snapshot_hash text, p_rows jsonb, p_usage jsonb) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_max_rows CONSTANT integer := 16;
  c_max_live CONSTANT integer := 120;
  v_check jsonb := public.clearlist_trip_ai_checkpoint(p_run, 'publish');
  v_run public.trip_ai_runs;
  v_snapshot jsonb;
  v_row jsonb;
  v_node jsonb;
  v_place jsonb;
  v_ids uuid[] := '{}';
  v_id uuid;
BEGIN
  IF NOT (v_check->>'ok')::boolean THEN
    RETURN v_check;
  END IF;
  SELECT * INTO v_run FROM public.trip_ai_runs r WHERE r.id = p_run;
  IF v_run.mode = 'shared' THEN
    v_snapshot := public.clearlist_trip_ai_snapshot(v_run.trip_id);
    IF p_snapshot_hash IS DISTINCT FROM public.clearlist_trip_ai_hash(v_snapshot) THEN
      RETURN jsonb_build_object('ok', false, 'code', 'trip_changed');
    END IF;
  END IF;
  IF p_rows IS NULL OR jsonb_typeof(p_rows) <> 'array' OR jsonb_array_length(p_rows) > c_max_rows THEN
    RAISE EXCEPTION 'clearlist_trip_ai: invalid drafts' USING ERRCODE = '22023', HINT = 'invalid_rows';
  END IF;
  BEGIN
    FOR v_row IN SELECT e FROM jsonb_array_elements(p_rows) e LOOP
      IF jsonb_typeof(v_row) <> 'object'
         OR EXISTS (SELECT 1 FROM jsonb_object_keys(v_row) k WHERE k NOT IN ('listId', 'name', 'category', 'zone', 'reason',
              'travelMode', 'transport', 'validation', 'dayDate', 'startAt', 'endAt', 'place', 'travelMinutes', 'routeSource', 'routeCheckedAt'))
         OR NOT (v_row ?& ARRAY['listId', 'name', 'category', 'zone', 'reason', 'travelMode', 'transport', 'validation'])
         OR NOT COALESCE(v_run.scope->'listIds' ? (v_row->>'listId'), false)
         OR (jsonb_typeof(v_row->'dayDate') = 'string' AND NOT COALESCE(v_run.scope->'days' ? (v_row->>'dayDate'), false))
         OR jsonb_typeof(v_row->'dayDate') NOT IN ('string', 'null')
         OR (jsonb_typeof(v_row->'dayDate') = 'string' AND NOT public.clearlist_trip_ai_is_day(v_row->>'dayDate'))
         OR EXISTS (SELECT 1 FROM unnest(ARRAY['startAt', 'endAt', 'routeCheckedAt']) k
                    WHERE jsonb_typeof(v_row->k) NOT IN ('string', 'null')
                       OR (v_row->>k) !~ '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$')
         OR jsonb_typeof(v_row->'zone') <> 'string'
         OR NOT EXISTS (SELECT 1 FROM pg_catalog.pg_timezone_names z WHERE z.name = v_row->>'zone') THEN
        RAISE EXCEPTION 'invalid row';
      END IF;
      IF v_run.mode = 'shared' THEN
        v_node := NULL;
        SELECT n INTO v_node FROM jsonb_array_elements(v_snapshot->'nodes') n WHERE n->>'id' = v_row->>'listId';
        IF v_node IS NULL OR v_node->>'zone' IS DISTINCT FROM v_row->>'zone'
           OR (jsonb_typeof(v_row->'dayDate') = 'string'
               AND NOT COALESCE(v_row->>'dayDate' BETWEEN v_node->>'startDate' AND v_node->>'endDate', false)) THEN
          RAISE EXCEPTION 'invalid row';
        END IF;
      END IF;
      IF jsonb_typeof(v_row->'startAt') = 'string'
         AND to_char((v_row->>'startAt')::timestamptz AT TIME ZONE (v_row->>'zone'), 'YYYY-MM-DD') IS DISTINCT FROM v_row->>'dayDate' THEN
        RAISE EXCEPTION 'invalid row';
      END IF;
      v_place := CASE WHEN jsonb_typeof(v_row->'place') = 'object' THEN v_row->'place' END;
      IF jsonb_typeof(v_row->'place') NOT IN ('object', 'null') OR (v_place IS NOT NULL AND EXISTS (
           SELECT 1 FROM jsonb_object_keys(v_place) k WHERE k NOT IN ('name', 'address', 'lat', 'lng', 'tz', 'mapsId'))) THEN
        RAISE EXCEPTION 'invalid row';
      END IF;
      INSERT INTO public.trip_ai_suggestions (trip_id, run_id, mode, owner_user_id, list_id, name, reason, category,
        day_date, start_at, end_at, zone, place_name, place_address, place_lat, place_lng, place_maps_id, place_tz,
        travel_minutes, travel_mode, transport, route_source, route_checked_at, validation)
      VALUES (v_run.trip_id, v_run.id, v_run.mode, CASE WHEN v_run.mode = 'local' THEN v_run.user_id END,
        (v_row->>'listId')::uuid, v_row->>'name', v_row->>'reason', v_row->>'category',
        (v_row->>'dayDate')::date, (v_row->>'startAt')::timestamptz, (v_row->>'endAt')::timestamptz, v_row->>'zone',
        v_place->>'name', v_place->>'address', (v_place->>'lat')::double precision, (v_place->>'lng')::double precision,
        v_place->>'mapsId', v_place->>'tz',
        (v_row->>'travelMinutes')::integer, v_row->>'travelMode', v_row->>'transport', v_row->>'routeSource',
        (v_row->>'routeCheckedAt')::timestamptz, v_row->>'validation')
      RETURNING id INTO v_id;
      v_ids := v_ids || v_id;
    END LOOP;
  EXCEPTION WHEN OTHERS THEN
    RAISE EXCEPTION 'clearlist_trip_ai: invalid drafts' USING ERRCODE = '22023', HINT = 'invalid_rows';
  END;
  UPDATE public.trip_ai_suggestions s SET status = 'superseded', poll_open = false, updated_at = now()
  WHERE s.id = ANY(v_run.replace_ids) AND s.trip_id = v_run.trip_id AND s.mode = v_run.mode
    AND (v_run.mode = 'shared' OR s.owner_user_id = v_run.user_id) AND s.status = 'suggested';
  IF (SELECT count(*) FROM public.trip_ai_suggestions s
      WHERE s.trip_id = v_run.trip_id AND s.mode = v_run.mode AND (v_run.mode = 'shared' OR s.owner_user_id = v_run.user_id)
        AND s.status = 'suggested') > c_max_live THEN
    RAISE EXCEPTION 'clearlist_trip_ai: too many suggestions on this trip' USING ERRCODE = '23514', HINT = 'too_many';
  END IF;
  PERFORM public.clearlist_trip_ai_end_run(p_run, 'ready', NULL, p_usage);
  RETURN jsonb_build_object('ok', true, 'code', NULL, 'suggestionIds', to_jsonb(v_ids));
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_publish(uuid, text, jsonb, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_publish(uuid, text, jsonb, jsonb) TO service_role;

-- Ends a generation that can't finish: p_code is one of the run error codes
-- (API_CONTRACT §3.30; too_many when publish found the trip full of
-- suggested drafts); 'cancelled' ends it cancelled, any other failed. Its
-- charge is refunded and p_usage recorded. A run that has already ended is
-- left as it is (true when this call ended it).
CREATE FUNCTION public.clearlist_trip_ai_fail(p_run uuid, p_code text, p_usage jsonb) RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_run IS NULL OR p_code IS NULL OR p_code NOT IN ('provider_unavailable', 'provider_timeout', 'provider_refused',
       'provider_truncated', 'invalid_provider_response', 'no_candidates', 'trip_changed', 'cancelled', 'consent_revoked',
       'forbidden', 'interrupted', 'deadline', 'too_many') THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF NOT EXISTS (SELECT 1 FROM public.trip_ai_runs r WHERE r.id = p_run AND r.status = 'generating' FOR UPDATE) THEN
    RETURN false;
  END IF;
  RETURN public.clearlist_trip_ai_end_run(p_run, CASE WHEN p_code = 'cancelled' THEN 'cancelled' ELSE 'failed' END, p_code, p_usage);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_fail(uuid, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_fail(uuid, text, jsonb) TO service_role;

-- The Edge op 'cancel': any owner or admin of a shared trip cancels its run
-- p_run (another admin's included); on a local trip, its own account. A
-- questionnaire or generation becomes 'cancelled' (a generation is
-- refunded and stops at its next checkpoint); an ended run is left as it
-- is. Returns the state.
CREATE FUNCTION public.clearlist_trip_ai_cancel(p_actor uuid, p_trip uuid, p_run uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_run record;
BEGIN
  SELECT r.trip_id, r.mode, r.user_id INTO v_run FROM public.trip_ai_runs r WHERE r.id = p_run FOR UPDATE;
  IF NOT FOUND OR v_run.trip_id <> p_trip OR v_run.mode <> v_mode OR (v_mode = 'local' AND v_run.user_id <> p_actor) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: no such run' USING ERRCODE = '22023', HINT = 'run_not_found';
  END IF;
  PERFORM public.clearlist_trip_ai_end_run(p_run, 'cancelled', 'cancelled', NULL);
  RETURN public.clearlist_trip_ai_state_for(p_actor, p_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_cancel(uuid, uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_cancel(uuid, uuid, uuid) TO service_role;

-- ── Apple calls: the trip-ai service ────────────────────────────────────────

-- As 20261107140100 (same signature, security, search_path, grants and
-- replies), with one more service: 'trip-ai', the itinerary planner's place
-- searches and route matrices, 60 a minute, 120 an hour and 240 a day per
-- account, spending the shared Maps budget. Its own limits keep a
-- generation from using up the account's places and eta limits (the user's
-- own place search). Every other service is unchanged.
CREATE OR REPLACE FUNCTION public.clearlist_reserve_apple_call(p_user uuid, p_service text, p_cost integer DEFAULT 1)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  -- The budgets: change them here.
  c_maps_daily_budget CONSTANT integer := 20000;
  c_weatherkit_daily_budget CONSTANT integer := 12900;
  c_max_cost CONSTANT integer := 12;
  v_minute_limit integer := CASE p_service WHEN 'places' THEN 30 WHEN 'eta' THEN 20 WHEN 'weather' THEN 20 WHEN 'weather-history' THEN 12 WHEN 'trip-ai' THEN 60 END;
  v_hour_limit integer := CASE p_service WHEN 'places' THEN 240 WHEN 'eta' THEN 120 WHEN 'weather' THEN 120 WHEN 'weather-history' THEN 36 WHEN 'trip-ai' THEN 120 END;
  v_day_limit integer := CASE p_service WHEN 'places' THEN 1000 WHEN 'eta' THEN 600 WHEN 'weather' THEN 600 WHEN 'weather-history' THEN 60 WHEN 'trip-ai' THEN 240 END;
  v_product text := CASE WHEN p_service IN ('places', 'eta', 'trip-ai') THEN 'maps' WHEN p_service IN ('weather', 'weather-history') THEN 'weatherkit' END;
  v_units integer := greatest(p_cost, 1);
  v_minute integer;
  v_hour integer;
  v_day integer;
  v_until timestamptz;
  v_today date := (now() AT TIME ZONE 'UTC')::date;
  v_spent integer;
BEGIN
  IF p_user IS NULL OR v_product IS NULL OR p_cost IS NULL OR p_cost < 0 OR p_cost > c_max_cost THEN
    RAISE EXCEPTION 'Invalid Apple service reservation' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_user_active(p_user) THEN
    RETURN json_build_object('allowed', false, 'reason', 'account_unavailable', 'retry_after', NULL);
  END IF;
  -- Concurrent requests for one account and service queue here, so no limit
  -- can be passed by sending them together.
  PERFORM pg_advisory_xact_lock(hashtextextended('apple:' || p_service || ':' || p_user::text, 0));
  SELECT count(*) FILTER (WHERE a.called_at > now() - interval '1 minute'),
         count(*) FILTER (WHERE a.called_at > now() - interval '1 hour'),
         count(*)
    INTO v_minute, v_hour, v_day
  FROM public.clearlist_api_usage a
  WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours';
  IF v_minute + v_units > v_minute_limit OR v_hour + v_units > v_hour_limit OR v_day + v_units > v_day_limit THEN
    -- A full window frees enough when its (count + units - limit)-th oldest row
    -- ages out (units never exceed a limit, so that row exists); greatest
    -- ignores the NULLs of windows that aren't full.
    v_until := greatest(
      CASE WHEN v_minute + v_units > v_minute_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '1 minute'
        ORDER BY a.called_at OFFSET v_minute + v_units - v_minute_limit - 1 LIMIT 1) + interval '1 minute' END,
      CASE WHEN v_hour + v_units > v_hour_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '1 hour'
        ORDER BY a.called_at OFFSET v_hour + v_units - v_hour_limit - 1 LIMIT 1) + interval '1 hour' END,
      CASE WHEN v_day + v_units > v_day_limit THEN (
        SELECT a.called_at FROM public.clearlist_api_usage a
        WHERE a.user_id = p_user AND a.endpoint = p_service AND a.called_at > now() - interval '24 hours'
        ORDER BY a.called_at OFFSET v_day + v_units - v_day_limit - 1 LIMIT 1) + interval '24 hours' END);
    RETURN json_build_object('allowed', false, 'reason', 'rate_limited',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_until - now())))::int);
  END IF;
  IF p_cost > 0 THEN
    -- Takes the product's row for today, or creates it; the WHERE leaves a
    -- spent budget untouched, and then nothing is returned.
    INSERT INTO public.clearlist_apple_budget AS b (product, day, calls) VALUES (v_product, v_today, p_cost)
    ON CONFLICT (product, day) DO UPDATE SET calls = b.calls + EXCLUDED.calls
      WHERE b.calls + EXCLUDED.calls <= CASE v_product WHEN 'maps' THEN c_maps_daily_budget ELSE c_weatherkit_daily_budget END
    RETURNING b.calls INTO v_spent;
    IF v_spent IS NULL THEN
      RETURN json_build_object('allowed', false, 'reason', 'budget_exhausted',
        'retry_after', greatest(1, ceil(extract(epoch FROM ((v_today + 1)::timestamp AT TIME ZONE 'UTC') - now())))::int);
    END IF;
    DELETE FROM public.clearlist_apple_budget WHERE day < v_today - 60;
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success)
  SELECT p_user, p_service, true FROM generate_series(1, v_units);
  RETURN json_build_object('allowed', true, 'reason', NULL, 'retry_after', NULL);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_reserve_apple_call(uuid, text, integer) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_reserve_apple_call(uuid, text, integer) TO service_role;

-- ── Retention ───────────────────────────────────────────────────────────────

-- The daily clean-up: questionnaires past their consent expire; generations
-- whose heartbeat stopped fail as interrupted (refunded); runs that ended
-- more than 30 days ago go (their drafts keep run_id null); discarded and
-- superseded drafts 30 days after they were set aside; local drafts 30 days
-- after they were made; accepted drafts 90 days after the decision; shared
-- drafts and runs of a trip that no longer exists; shared drafts of a trip
-- that isn't shared any more (Stop Sharing, deleted, or no longer a trip
-- root: nobody can see them) 30 days after their last change; revoked
-- consents after 30 days, and any consent 12 months after it was given (F1
-- review L5; the constants are flagged for the owner). Votes go with their
-- drafts. Returns what it removed, by kind.
CREATE FUNCTION public.clearlist_trip_ai_cleanup() RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_run record;
  v_expired integer;
  v_interrupted integer := 0;
  v_runs integer;
  v_drafts integer;
  v_consents integer;
BEGIN
  UPDATE public.trip_ai_runs r SET status = 'expired', finished_at = now(), updated_at = now()
  WHERE r.status = 'questions' AND r.consent_expires_at <= now();
  GET DIAGNOSTICS v_expired = ROW_COUNT;
  FOR v_run IN SELECT r.id FROM public.trip_ai_runs r
    WHERE r.status = 'generating' AND r.updated_at < now() - interval '240 seconds' ORDER BY r.id FOR UPDATE
  LOOP
    PERFORM public.clearlist_trip_ai_end_run(v_run.id, 'failed', 'interrupted', NULL);
    v_interrupted := v_interrupted + 1;
  END LOOP;
  DELETE FROM public.trip_ai_suggestions s
  WHERE (s.status IN ('discarded', 'superseded') AND COALESCE(s.decided_at, s.updated_at) < now() - interval '30 days')
     OR (s.mode = 'local' AND s.created_at < now() - interval '30 days')
     OR (s.status = 'accepted' AND s.decided_at < now() - interval '90 days')
     OR (s.mode = 'shared' AND NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = s.trip_id))
     OR (s.mode = 'shared' AND s.updated_at < now() - interval '30 days' AND public.clearlist_trip_ai_mode(s.trip_id) <> 'shared');
  GET DIAGNOSTICS v_drafts = ROW_COUNT;
  DELETE FROM public.trip_ai_runs r
  WHERE (r.status NOT IN ('questions', 'generating') AND COALESCE(r.finished_at, r.updated_at) < now() - interval '30 days')
     OR (r.mode = 'shared' AND r.status <> 'generating' AND NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = r.trip_id));
  GET DIAGNOSTICS v_runs = ROW_COUNT;
  DELETE FROM public.trip_ai_consents c WHERE c.revoked_at < now() - interval '30 days' OR c.granted_at <= now() - interval '12 months';
  GET DIAGNOSTICS v_consents = ROW_COUNT;
  RETURN jsonb_build_object('expired', v_expired, 'interrupted', v_interrupted, 'runs', v_runs, 'drafts', v_drafts,
    'consents', v_consents);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_cleanup() FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_cleanup() TO service_role;

-- Daily at 03:45 UTC, after the usage purge (03:00) and the cron history
-- clean-up (03:30) of 20261128180000. Idempotent as that file: the extension
-- statement does nothing once pg_cron is installed, and an existing job of
-- this name is unscheduled first.
create extension if not exists pg_cron;
SELECT cron.unschedule(jobid) FROM cron.job WHERE jobname = 'cleanup-trip-ai';
SELECT cron.schedule('cleanup-trip-ai', '45 3 * * *', $$SELECT public.clearlist_trip_ai_cleanup()$$);

-- ═══ Part 4 (B2b): accepting and editing drafts under the trip lock ═════════
--
-- The Edge ops 'accept' (one draft, a day's drafts or any selection) and
-- 'edit'. The Edge function checks a decision against a snapshot (prepare)
-- and the travel around it, then commits it here with that snapshot's hash.
-- Here, under the trip lock, the decision is checked again: each draft
-- (still this trip's, at the revision the admin saw, still suggested), the
-- hard rules (a live stop, its days and zone, no overlap with a plan or with
-- an earlier draft of the same batch) and last the hash, so a trip that
-- changed since the Edge function looked answers trip_changed. All or
-- nothing: any refusal writes nothing. Existing plans are never moved or
-- changed; an accepted draft becomes one new ordinary plan, written as the
-- admin who accepted it. Refusals as part 3: HINT = the Edge code, DETAIL =
-- its extras ({"conflicts": [{"suggestionId", "reason"}]}).

-- The trip lock: the trip's lists (root, stops, sub-stops, deleted ones
-- too), then its plans (deleted ones too), each FOR UPDATE in id order; then
-- the trip's snapshot, read after the locks. Held to the end of the
-- transaction, it makes every plan update wait, restoring a deleted plan
-- included (an undo, or an old app sending a stale row: F1 review L6), and
-- every plan insert into the trip and every stop added under it too (their
-- foreign keys take KEY SHARE on the locked list rows), so the snapshot
-- can't change before the decision commits. Ordinary writes never take it:
-- only accept and edit do.
CREATE FUNCTION public.clearlist_trip_ai_lock_trip(p_trip uuid) RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_trip OR l.root_list_id = p_trip ORDER BY l.id FOR UPDATE;
  PERFORM 1 FROM public.list_items i
  WHERE i.list_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.id = p_trip OR l.root_list_id = p_trip)
  ORDER BY i.id FOR UPDATE;
  RETURN public.clearlist_trip_ai_snapshot(p_trip);
END;
$$;

-- The deciding account's standing on a shared trip, for the rest of the
-- decision (F1 review L6): their membership and their admin grant are locked
-- FOR SHARE, so a downgrade, a removal, leaving or losing admin waits for the
-- decision, or has committed before and is seen. Taken before the trip lock,
-- as clearlist_set_trip_admin and membership writes take memberships before
-- anything that touches the trip's lists, so no lock cycle forms. The
-- caller then reads the account's rights again (clearlist_trip_ai_recheck).
CREATE FUNCTION public.clearlist_trip_ai_lock_actor(p_trip uuid, p_actor uuid) RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  PERFORM 1 FROM public.list_shares s WHERE s.list_id = p_trip AND s.user_id = p_actor FOR SHARE;
  PERFORM 1 FROM public.trip_admins a WHERE a.trip_id = p_trip AND a.user_id = p_actor FOR SHARE;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_lock_actor(uuid, uuid) FROM PUBLIC, anon, authenticated;

-- p_actor's rights on p_trip read again under the decision's locks: still
-- the owner or an admin, of a trip still in mode p_mode (the refusals of
-- clearlist_trip_ai_access; a member who left reads as someone not on the
-- trip, "Not a member of this trip").
CREATE FUNCTION public.clearlist_trip_ai_recheck(p_actor uuid, p_trip uuid, p_mode text) RETURNS void
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF public.clearlist_trip_ai_access(p_actor, p_trip, true) IS DISTINCT FROM p_mode THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_recheck(uuid, uuid, text) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_lock_trip(uuid) FROM PUBLIC, anon, authenticated;

-- The hard rules a draft must meet to be accepted, or after an edit, against
-- a trip snapshot (the server's for a shared trip, the upload for a local
-- one). Returns the conflict reason, or null:
--   stop_gone: its stop is no node of the snapshot (deleted, or moved out).
--   outside_stop: it has a day, but its stop has no zone (one the server
--     knows) or no days, or the day isn't one of them; or it is timed and
--     doesn't start and end inside that local day in the stop's zone.
--   overlap: it is timed and overlaps a plan of the trip, or one of p_taken
--     (the drafts of the same batch already passed). A plan's busy time runs
--     from its start to its end, else its start plus its duration, else an
--     hour; a plan of 12 hours or more is a stay (the day's base, a hotel),
--     not a blocker; a plan without a start blocks nothing.
-- The travel between plans is the Edge function's check, not this one.
CREATE FUNCTION public.clearlist_trip_ai_conflict(p_snapshot jsonb, p_list uuid, p_day date, p_start timestamptz,
  p_end timestamptz, p_taken tstzrange[])
RETURNS text
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_node jsonb;
  v_zone text;
  v_slot tstzrange;
BEGIN
  SELECT n INTO v_node FROM jsonb_array_elements(p_snapshot->'nodes') n WHERE n->>'id' = p_list::text;
  IF v_node IS NULL THEN
    RETURN 'stop_gone';
  END IF;
  IF p_day IS NULL THEN
    RETURN NULL;
  END IF;
  v_zone := (SELECT z.name FROM pg_catalog.pg_timezone_names z WHERE z.name = v_node->>'zone');
  IF v_zone IS NULL OR v_node->>'startDate' IS NULL OR v_node->>'endDate' IS NULL
     OR p_day NOT BETWEEN (v_node->>'startDate')::date AND (v_node->>'endDate')::date THEN
    RETURN 'outside_stop';
  END IF;
  IF p_start IS NULL THEN
    RETURN NULL;
  END IF;
  IF (p_start AT TIME ZONE v_zone)::date <> p_day OR (p_end AT TIME ZONE v_zone) > (p_day + 1)::timestamp THEN
    RETURN 'outside_stop';
  END IF;
  v_slot := tstzrange(p_start, p_end);
  IF EXISTS (SELECT 1 FROM unnest(p_taken) t WHERE t && v_slot)
     OR EXISTS (
       SELECT 1 FROM jsonb_array_elements(p_snapshot->'plans') p
       CROSS JOIN LATERAL (SELECT (p->>'startAt')::timestamptz AS s) a
       CROSS JOIN LATERAL (SELECT COALESCE((p->>'endAt')::timestamptz,
                                           a.s + make_interval(mins => (p->>'durationMinutes')::integer),
                                           a.s + interval '1 hour') AS e) b
       WHERE p->>'startAt' IS NOT NULL AND b.e - a.s < interval '12 hours'
         AND tstzrange(a.s, greatest(a.s, b.e)) && v_slot) THEN
    RETURN 'overlap';
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_conflict(jsonb, uuid, date, timestamptz, timestamptz, tstzrange[])
  FROM PUBLIC, anon, authenticated;

-- The snapshot p_actor's decision on p_trip (mode p_mode) is checked
-- against: a shared trip's own, read under the trip lock (an upload is
-- snapshot_not_allowed); a local trip's upload p_local, which the Edge
-- function validated (required: snapshot_required).
CREATE FUNCTION public.clearlist_trip_ai_decision_snapshot(p_mode text, p_trip uuid, p_local jsonb) RETURNS jsonb
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF p_mode = 'shared' THEN
    IF p_local IS NOT NULL THEN
      RAISE EXCEPTION 'clearlist_trip_ai: a shared trip is read from the server' USING ERRCODE = '22023', HINT = 'snapshot_not_allowed';
    END IF;
    RETURN public.clearlist_trip_ai_lock_trip(p_trip);
  END IF;
  IF p_local IS NULL OR jsonb_typeof(p_local) <> 'object' OR jsonb_typeof(p_local->'nodes') <> 'array'
     OR jsonb_typeof(p_local->'plans') <> 'array' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a local trip needs its snapshot' USING ERRCODE = '22023', HINT = 'snapshot_required';
  END IF;
  RETURN p_local;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_decision_snapshot(text, uuid, jsonb) FROM PUBLIC, anon, authenticated;

-- Whether every draft of p_ids is one p_actor may decide on p_trip (mode
-- p_mode): a draft of that trip and mode, and on a local trip their own.
-- Anything else (an unknown id, another trip's draft, someone else's local
-- draft) is "Not a member of this trip", one answer for all, before any
-- draft is locked.
CREATE FUNCTION public.clearlist_trip_ai_own_drafts(p_actor uuid, p_trip uuid, p_mode text, p_ids uuid[]) RETURNS void
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF (SELECT count(*) FROM public.trip_ai_suggestions s
      WHERE s.id = ANY(p_ids) AND s.trip_id = p_trip AND s.mode = p_mode
        AND (p_mode = 'shared' OR s.owner_user_id = p_actor)) <> cardinality(p_ids) THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_own_drafts(uuid, uuid, text, uuid[]) FROM PUBLIC, anon, authenticated;

-- The Edge op 'accept': p_actor (owner or admin; a local trip's own
-- account) accepts p_items, 1-24 objects {"suggestionId", "revision"} (no
-- repeated id), all or nothing. Order of the answers:
--   1. Access (as clearlist_trip_ai_access), the arguments (invalid_request;
--      p_snapshot_hash is required), the upload (as prepare).
--   2. On a shared trip, p_actor's membership and grant (lock_actor), then the
--      trip lock and the snapshot, then p_actor's rights read again under
--      them (recheck: a demotion or removal that committed meanwhile refuses
--      the call; F1 review L6); then every draft must be p_actor's to decide
--      on this trip (else 42501 forbidden), and is locked FOR UPDATE in id
--      order.
--   3. Each draft, in the request's order: at another revision
--      (revision_changed); already accepted at this revision (kept: its item
--      id is answered again, nothing is written); discarded or superseded
--      (not_suggested); then the hard rules (clearlist_trip_ai_conflict:
--      stop_gone, outside_stop, overlap with a plan or with an earlier draft
--      of the batch that passed). Any of these: conflict, DETAIL
--      {"conflicts": [{"suggestionId", "reason"}]} in the request's order,
--      and nothing changes.
--   4. Nothing left to accept: the answer (a retried accept, or a second
--      admin accepting the same drafts) writes nothing.
--   5. p_snapshot_hash must be the hash of the snapshot just read (a local
--      trip: of its upload): else trip_changed, and nothing changes.
--   6. A shared trip: one new plan per draft in the draft's stop (id
--      gen_random_uuid(), user_id and last_modified_by p_actor, added_by
--      their profile name, the draft's name, day, times, place and travel
--      mode as travel_mode_to_next, quantity 1, unit 'each', category
--      'other', source 'manual', sort_order after the stop's other live
--      plans of that day); no other plan is touched (no reflow). A local
--      trip: a fresh item id per draft for the app to insert. Each draft
--      becomes 'accepted' with that id, decided_by, decided_at and its poll
--      closed (its votes kept).
-- Returns {"state": the state, "acceptedItemIds": {"<suggestionId>": "<itemId>"}}.
CREATE FUNCTION public.clearlist_trip_ai_accept(p_actor uuid, p_trip uuid, p_items jsonb, p_snapshot_hash text, p_local jsonb)
RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  c_max_items CONSTANT integer := 24;
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_snapshot jsonb;
  v_ids uuid[];
  v_row record;
  v_reason text;
  v_conflicts jsonb := '[]';
  v_taken tstzrange[] := '{}';
  v_todo uuid[] := '{}';
  v_accepted jsonb := '{}';
  v_item uuid;
  v_name text;
BEGIN
  IF p_items IS NULL OR jsonb_typeof(p_items) <> 'array' OR jsonb_array_length(p_items) NOT BETWEEN 1 AND c_max_items
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(p_items) e(v)
                WHERE jsonb_typeof(e.v) <> 'object'
                   OR (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(e.v) k) <> ARRAY['revision', 'suggestionId']
                   OR jsonb_typeof(e.v->'suggestionId') <> 'string'
                   OR e.v->>'suggestionId' !~ '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$'
                   OR jsonb_typeof(e.v->'revision') <> 'number' OR e.v->>'revision' !~ '^[0-9]{1,4}$')
     OR p_snapshot_hash IS NULL OR p_snapshot_hash !~ '^[0-9a-f]{64}$' THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT array_agg(DISTINCT (e.v->>'suggestionId')::uuid) INTO v_ids FROM jsonb_array_elements(p_items) e(v);
  IF cardinality(v_ids) <> jsonb_array_length(p_items) THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF v_mode = 'shared' THEN
    PERFORM public.clearlist_trip_ai_lock_actor(p_trip, p_actor);
  END IF;
  v_snapshot := public.clearlist_trip_ai_decision_snapshot(v_mode, p_trip, p_local);
  PERFORM public.clearlist_trip_ai_recheck(p_actor, p_trip, v_mode);
  PERFORM public.clearlist_trip_ai_own_drafts(p_actor, p_trip, v_mode, v_ids);
  PERFORM 1 FROM public.trip_ai_suggestions s WHERE s.id = ANY(v_ids) ORDER BY s.id FOR UPDATE;

  FOR v_row IN
    SELECT s.id, s.status, s.revision, s.list_id, s.day_date, s.start_at, s.end_at, s.accepted_item_id,
           (e.v->>'revision')::integer AS seen
    FROM jsonb_array_elements(p_items) WITH ORDINALITY e(v, n)
    JOIN public.trip_ai_suggestions s ON s.id = (e.v->>'suggestionId')::uuid
    ORDER BY e.n
  LOOP
    v_reason := CASE
      WHEN v_row.revision <> v_row.seen THEN 'revision_changed'
      WHEN v_row.status = 'accepted' THEN NULL
      WHEN v_row.status <> 'suggested' THEN 'not_suggested'
      ELSE public.clearlist_trip_ai_conflict(v_snapshot, v_row.list_id, v_row.day_date, v_row.start_at, v_row.end_at, v_taken) END;
    IF v_reason IS NOT NULL THEN
      v_conflicts := v_conflicts || jsonb_build_array(jsonb_build_object('suggestionId', v_row.id, 'reason', v_reason));
    ELSIF v_row.status = 'accepted' THEN
      v_accepted := v_accepted || jsonb_build_object(v_row.id::text, v_row.accepted_item_id);
    ELSE
      v_todo := v_todo || v_row.id;
      IF v_row.start_at IS NOT NULL THEN
        v_taken := v_taken || tstzrange(v_row.start_at, v_row.end_at);
      END IF;
    END IF;
  END LOOP;
  IF jsonb_array_length(v_conflicts) > 0 THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestions can''t be accepted as they are' USING ERRCODE = 'P0001', HINT = 'conflict',
      DETAIL = jsonb_build_object('conflicts', v_conflicts)::text;
  END IF;
  IF cardinality(v_todo) = 0 THEN
    RETURN jsonb_build_object('state', public.clearlist_trip_ai_state_for(p_actor, p_trip)::jsonb, 'acceptedItemIds', v_accepted);
  END IF;
  IF p_snapshot_hash <> public.clearlist_trip_ai_hash(v_snapshot) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the trip changed' USING ERRCODE = 'P0001', HINT = 'trip_changed';
  END IF;

  v_name := (SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_actor);
  FOR v_row IN
    SELECT s.* FROM unnest(v_todo) WITH ORDINALITY t(id, n) JOIN public.trip_ai_suggestions s ON s.id = t.id ORDER BY t.n
  LOOP
    v_item := gen_random_uuid();
    IF v_mode = 'shared' THEN
      INSERT INTO public.list_items (id, list_id, user_id, name, quantity, unit, category, source, added_by, last_modified_by,
        sort_order, day_date, start_at, end_at, place_name, place_address, place_lat, place_lng, place_maps_id, place_tz,
        travel_mode_to_next)
      VALUES (v_item, v_row.list_id, p_actor, v_row.name, 1, 'each', 'other', 'manual', v_name, p_actor,
        COALESCE((SELECT max(i.sort_order) + 1 FROM public.list_items i
                  WHERE i.list_id = v_row.list_id AND i.day_date IS NOT DISTINCT FROM v_row.day_date AND i.deleted_at IS NULL), 0),
        v_row.day_date, v_row.start_at, v_row.end_at, v_row.place_name, v_row.place_address, v_row.place_lat, v_row.place_lng,
        v_row.place_maps_id, v_row.place_tz, v_row.travel_mode);
    END IF;
    UPDATE public.trip_ai_suggestions s
    SET status = 'accepted', accepted_item_id = v_item, decided_by = p_actor, decided_at = now(), poll_open = false, updated_at = now()
    WHERE s.id = v_row.id;
    v_accepted := v_accepted || jsonb_build_object(v_row.id::text, v_item);
  END LOOP;
  RETURN jsonb_build_object('state', public.clearlist_trip_ai_state_for(p_actor, p_trip)::jsonb, 'acceptedItemIds', v_accepted);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_accept(uuid, uuid, jsonb, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_accept(uuid, uuid, jsonb, text, jsonb) TO service_role;

-- The Edge op 'edit': p_actor (owner or admin; a local trip's own account)
-- changes the suggested draft p_suggestion, seen at p_revision. p_changes is
-- a non-empty object of only: name (1-200 characters, plain text), listId (a
-- stop of the trip), travelMode (walk, drive or transit), and the time group
-- dayDate, startAt, endAt, sent together or not at all (YYYY-MM-DD and
-- whole-second UTC Z, or null: all three null make it an Idea, a day alone
-- a day's Idea); anything else is invalid_request. p_checks is the Edge
-- function's check of the new placement: null, or exactly {"validation":
-- "current" | "needs_checking", "travelMinutes": 0-600 | null,
-- "routeSource": "apple" | null, "routeCheckedAt": Z | null}.
-- A material change (stop, day, times or mode actually different) is
-- checked like an accepted draft (clearlist_trip_ai_conflict against the
-- locked snapshot, conflict DETAIL {"conflicts": [one]}; then the hash,
-- trip_changed), and starts a new revision: votes on the old one stop
-- counting, the poll closes (pollRevisedAt now if it was open), the zone
-- becomes the stop's, the transport follows the mode (walk, transit; drive
-- keeps car or taxi, else car), and validation and the route come from
-- p_checks (without them: needs_checking, no route). A name-only change
-- keeps the revision, the poll and the votes, and needs no trip lock or hash.
-- Another revision is revision_changed, a decided draft not_suggested (both
-- as conflicts). Returns the state.
-- Locks, in accept's order: on a shared trip p_actor's standing
-- (lock_actor); the trip lock when p_changes names the stop, the day, the
-- times or the mode (whether they differ is only known from the locked
-- draft); then the draft FOR UPDATE. p_actor's rights are read again under
-- them (F1 review L6), and the new draft is built from the locked row, so a
-- name another admin changed meanwhile is never written back (L7).
CREATE FUNCTION public.clearlist_trip_ai_edit(p_actor uuid, p_trip uuid, p_suggestion uuid, p_revision integer, p_changes jsonb,
  p_checks jsonb, p_snapshot_hash text, p_local jsonb)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
  v_uuid CONSTANT text := '^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$';
  v_instant CONSTANT text := '^[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}Z$';
  v_times boolean := p_changes ?| ARRAY['dayDate', 'startAt', 'endAt'];
  v_placement boolean := p_changes ?| ARRAY['listId', 'travelMode', 'dayDate', 'startAt', 'endAt'];
  v_material boolean;
  v_snapshot jsonb;
  v_old public.trip_ai_suggestions;
  v_new public.trip_ai_suggestions;
  v_reason text;
BEGIN
  IF p_suggestion IS NULL OR p_revision IS NULL OR p_changes IS NULL OR jsonb_typeof(p_changes) <> 'object'
     OR p_changes = '{}'::jsonb
     OR EXISTS (SELECT 1 FROM jsonb_object_keys(p_changes) k WHERE k NOT IN ('name', 'listId', 'travelMode', 'dayDate', 'startAt', 'endAt'))
     OR (v_times AND NOT p_changes ?& ARRAY['dayDate', 'startAt', 'endAt'])
     OR (p_changes ? 'name' AND jsonb_typeof(p_changes->'name') <> 'string')
     OR (p_changes ? 'listId' AND (jsonb_typeof(p_changes->'listId') <> 'string' OR p_changes->>'listId' !~ v_uuid))
     OR (p_changes ? 'travelMode' AND (jsonb_typeof(p_changes->'travelMode') <> 'string'
                                       OR p_changes->>'travelMode' NOT IN ('walk', 'drive', 'transit')))
     OR (v_times AND (jsonb_typeof(p_changes->'dayDate') NOT IN ('string', 'null')
                      OR (jsonb_typeof(p_changes->'dayDate') = 'string' AND NOT public.clearlist_trip_ai_is_day(p_changes->>'dayDate'))
                      OR EXISTS (SELECT 1 FROM unnest(ARRAY['startAt', 'endAt']) k
                                 WHERE jsonb_typeof(p_changes->k) NOT IN ('string', 'null')
                                    OR (jsonb_typeof(p_changes->k) = 'string' AND p_changes->>k !~ v_instant))))
     OR (p_checks IS NOT NULL AND (jsonb_typeof(p_checks) <> 'object'
       OR (SELECT array_agg(k ORDER BY k) FROM jsonb_object_keys(p_checks) k) <> ARRAY['routeCheckedAt', 'routeSource', 'travelMinutes', 'validation']
       OR jsonb_typeof(p_checks->'validation') <> 'string' OR p_checks->>'validation' NOT IN ('current', 'needs_checking')
       OR jsonb_typeof(p_checks->'travelMinutes') NOT IN ('number', 'null') OR p_checks->>'travelMinutes' !~ '^[0-9]{1,3}$'
       OR jsonb_typeof(p_checks->'routeSource') NOT IN ('string', 'null') OR p_checks->>'routeSource' <> 'apple'
       OR jsonb_typeof(p_checks->'routeCheckedAt') NOT IN ('string', 'null') OR p_checks->>'routeCheckedAt' !~ v_instant))
     OR p_snapshot_hash IS NULL OR p_snapshot_hash !~ '^[0-9a-f]{64}$' THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM public.clearlist_trip_ai_own_drafts(p_actor, p_trip, v_mode, ARRAY[p_suggestion]);

  IF v_mode = 'shared' THEN
    PERFORM public.clearlist_trip_ai_lock_actor(p_trip, p_actor);
  END IF;
  IF v_placement THEN
    v_snapshot := public.clearlist_trip_ai_decision_snapshot(v_mode, p_trip, p_local);
  ELSIF v_mode = 'shared' AND p_local IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_trip_ai: a shared trip is read from the server' USING ERRCODE = '22023', HINT = 'snapshot_not_allowed';
  END IF;
  PERFORM public.clearlist_trip_ai_recheck(p_actor, p_trip, v_mode);
  SELECT * INTO v_old FROM public.trip_ai_suggestions s WHERE s.id = p_suggestion FOR UPDATE;
  v_new := v_old;
  IF p_changes ? 'name' THEN
    v_new.name := p_changes->>'name';
  END IF;
  IF p_changes ? 'listId' THEN
    v_new.list_id := (p_changes->>'listId')::uuid;
  END IF;
  IF p_changes ? 'travelMode' THEN
    v_new.travel_mode := p_changes->>'travelMode';
    v_new.transport := CASE v_new.travel_mode WHEN 'walk' THEN 'walk' WHEN 'transit' THEN 'transit'
                         ELSE CASE WHEN v_old.transport IN ('car', 'taxi') THEN v_old.transport ELSE 'car' END END;
  END IF;
  IF v_times THEN
    v_new.day_date := (p_changes->>'dayDate')::date;
    v_new.start_at := (p_changes->>'startAt')::timestamptz;
    v_new.end_at := (p_changes->>'endAt')::timestamptz;
  END IF;
  -- The draft's own rules (its table CHECKs), before any placement check.
  IF char_length(v_new.name) NOT BETWEEN 1 AND 200 OR v_new.name ~ '[\u0001-\u001f\u007f-\u009f]'
     OR v_new.name ~ '[\u061c\u200b\u200e\u200f\u202a-\u202e\u2060-\u2064\u2066-\u206f\ufeff]'
     OR (v_new.start_at IS NULL) <> (v_new.end_at IS NULL)
     OR (v_new.start_at IS NOT NULL AND (v_new.day_date IS NULL OR v_new.end_at <= v_new.start_at
                                         OR v_new.end_at > v_new.start_at + interval '8 hours')) THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_material := (v_new.list_id, v_new.day_date, v_new.start_at, v_new.end_at, v_new.travel_mode)
                IS DISTINCT FROM (v_old.list_id, v_old.day_date, v_old.start_at, v_old.end_at, v_old.travel_mode);

  -- A material change is checked against the trip under its lock, as an accept is.
  v_reason := CASE WHEN v_old.revision <> p_revision THEN 'revision_changed' WHEN v_old.status <> 'suggested' THEN 'not_suggested' END;
  IF v_reason IS NULL AND v_material THEN
    v_reason := public.clearlist_trip_ai_conflict(v_snapshot, v_new.list_id, v_new.day_date, v_new.start_at, v_new.end_at, '{}');
  END IF;
  IF v_reason IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the suggestion can''t be changed like that' USING ERRCODE = 'P0001', HINT = 'conflict',
      DETAIL = jsonb_build_object('conflicts', jsonb_build_array(jsonb_build_object('suggestionId', p_suggestion, 'reason', v_reason)))::text;
  END IF;
  IF v_material AND p_snapshot_hash <> public.clearlist_trip_ai_hash(v_snapshot) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the trip changed' USING ERRCODE = 'P0001', HINT = 'trip_changed';
  END IF;

  BEGIN
    UPDATE public.trip_ai_suggestions s SET
      name = v_new.name,
      list_id = v_new.list_id,
      day_date = v_new.day_date, start_at = v_new.start_at, end_at = v_new.end_at,
      travel_mode = v_new.travel_mode, transport = v_new.transport,
      zone = CASE WHEN v_material THEN COALESCE((SELECT n->>'zone' FROM jsonb_array_elements(v_snapshot->'nodes') n
                                                 WHERE n->>'id' = v_new.list_id::text), s.zone) ELSE s.zone END,
      revision = s.revision + CASE WHEN v_material THEN 1 ELSE 0 END,
      poll_open = s.poll_open AND NOT v_material,
      poll_revised_at = CASE WHEN v_material AND s.poll_open THEN now() ELSE s.poll_revised_at END,
      validation = CASE WHEN v_material THEN COALESCE(p_checks->>'validation', 'needs_checking') ELSE s.validation END,
      travel_minutes = CASE WHEN v_material THEN (p_checks->>'travelMinutes')::integer ELSE s.travel_minutes END,
      route_source = CASE WHEN v_material THEN p_checks->>'routeSource' ELSE s.route_source END,
      route_checked_at = CASE WHEN v_material THEN (p_checks->>'routeCheckedAt')::timestamptz ELSE s.route_checked_at END,
      updated_at = now()
    WHERE s.id = p_suggestion;
  EXCEPTION WHEN check_violation OR invalid_datetime_format OR datetime_field_overflow THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END;
  RETURN public.clearlist_trip_ai_state_for(p_actor, p_trip);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_edit(uuid, uuid, uuid, integer, jsonb, jsonb, text, jsonb) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_edit(uuid, uuid, uuid, integer, jsonb, jsonb, text, jsonb) TO service_role;

-- The drafts p_ids (1-24 distinct ids) of p_trip, as the Edge function reads
-- them before an accept or an edit to check the travel around each one
-- (batch B5b; the decision itself is checked again above, under the lock).
-- p_actor must manage the trip (as clearlist_trip_ai_access) and every id
-- must be theirs to decide (clearlist_trip_ai_own_drafts: else 42501
-- forbidden for the whole call, one answer for every kind of id). A JSON
-- array in p_ids' order of {"id", "revision", "status", "listId", "dayDate",
-- "startAt", "endAt", "place": {"name", "address", "lat", "lng", "tz",
-- "mapsId"} | null, "travelMode", "transport"}: a draft whose stop is gone
-- is included (accept answers stop_gone for it).
CREATE FUNCTION public.clearlist_trip_ai_drafts(p_actor uuid, p_trip uuid, p_ids uuid[]) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_mode text := public.clearlist_trip_ai_access(p_actor, p_trip, true);
BEGIN
  IF p_ids IS NULL OR cardinality(p_ids) NOT BETWEEN 1 AND 24 OR array_position(p_ids, NULL) IS NOT NULL
     OR (SELECT count(DISTINCT x) FROM unnest(p_ids) x) <> cardinality(p_ids) THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  PERFORM public.clearlist_trip_ai_own_drafts(p_actor, p_trip, v_mode, p_ids);
  RETURN (
    SELECT json_agg(json_build_object(
      'id', s.id, 'revision', s.revision, 'status', s.status, 'listId', s.list_id,
      'dayDate', to_char(s.day_date, 'YYYY-MM-DD'), 'startAt', public.clearlist_utc_z(s.start_at),
      'endAt', public.clearlist_utc_z(s.end_at),
      'place', CASE WHEN s.place_name IS NULL THEN NULL ELSE json_build_object('name', s.place_name,
        'address', s.place_address, 'lat', s.place_lat, 'lng', s.place_lng, 'tz', s.place_tz, 'mapsId', s.place_maps_id) END,
      'travelMode', s.travel_mode, 'transport', s.transport) ORDER BY t.n)
    FROM unnest(p_ids) WITH ORDINALITY t(id, n) JOIN public.trip_ai_suggestions s ON s.id = t.id);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_drafts(uuid, uuid, uuid[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_drafts(uuid, uuid, uuid[]) TO service_role;
