-- AI trip itineraries, version one (docs/plans/designs/2026-12-16-ai-trip-itineraries.md;
-- contract in android/docs/API_CONTRACT.md §2.14, §2.15 and §3.22-§3.28).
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
-- Step A. Non-destructive: three new tables (no client access), two
-- internal helpers, three clean-up trigger functions, one RPC, and a wider
-- list_activity action check whose two new actions only the server may
-- write. No existing row, policy or grant changes.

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
-- editor role fires nothing.
CREATE FUNCTION public.list_shares_demote_trip_admin() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = OLD.list_id AND a.user_id = OLD.user_id;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_demote_trip_admin() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_demote_trip_admin AFTER UPDATE OF role, user_id, list_id ON public.list_shares
  FOR EACH ROW WHEN (NEW.role IS DISTINCT FROM 'editor' OR NEW.user_id IS DISTINCT FROM OLD.user_id
                     OR NEW.list_id IS DISTINCT FROM OLD.list_id)
  EXECUTE FUNCTION public.list_shares_demote_trip_admin();

-- A trip root that stops being one (moved under another trip, or its layout
-- changed) or whose owner changes drops every grant on it. WHEN reads the
-- stored rows, so only an actual change to a trip root fires it: M5's guard
-- keeps a non-owner's shape, and full-row writes of other lists or of an
-- unchanged trip fire nothing. Deleting the trip (deleted_at) keeps the
-- grants with the memberships, for a restore; clearlist_trip_ai_manager
-- ignores a deleted trip.
CREATE FUNCTION public.grocery_lists_release_trip_admins() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = NEW.id;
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
-- design's §2); removing admin leaves the role alone. One activity row is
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
-- the trip id, so nobody can claim another account's trip id. None of the
-- four tables is readable by clients: the apps go through the RPCs below,
-- which return one state shape (API_CONTRACT §3.22). Nothing here is
-- published for realtime; the apps poll.

-- ── Consent ("Always allow" for one trip) ───────────────────────────────────

-- One row per account and trip, for "Always allow for this trip"; "Allow
-- once" lives on the run. Revoking keeps the row with revoked_at, so a later
-- grant is a new decision. No foreign key on trip_id: local trips aren't on
-- the server. A member leaving a shared trip loses it (trigger below).
CREATE TABLE public.trip_ai_consents (
  trip_id uuid NOT NULL,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  policy_version integer NOT NULL CONSTRAINT trip_ai_consents_policy_version_range CHECK (policy_version >= 1),
  granted_at timestamptz NOT NULL DEFAULT now(),
  revoked_at timestamptz,
  PRIMARY KEY (trip_id, user_id)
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
-- Text is plain: no control characters.
CREATE TABLE public.trip_ai_suggestions (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  trip_id uuid NOT NULL,
  run_id uuid REFERENCES public.trip_ai_runs(id) ON DELETE SET NULL,
  mode text NOT NULL CONSTRAINT trip_ai_suggestions_mode_values CHECK (mode IN ('shared', 'local')),
  owner_user_id uuid REFERENCES auth.users(id) ON DELETE CASCADE,
  list_id uuid NOT NULL,
  name text NOT NULL CONSTRAINT trip_ai_suggestions_name_text
    CHECK (char_length(name) BETWEEN 1 AND 200 AND name !~ '[\u0001-\u001f\u007f-\u009f]'),
  reason text NOT NULL CONSTRAINT trip_ai_suggestions_reason_text
    CHECK (char_length(reason) <= 500 AND reason !~ '[\u0001-\u001f\u007f-\u009f]'),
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
-- other list (a stop, a list that isn't a trip, a deleted list).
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
-- (API_CONTRACT §3.22). The hint is the Edge function's error code. Someone
-- off a shared trip, or off a stop or list they name, gets "Not a member"
-- whatever the id is, so ids can't be probed; a member naming a stop or a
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
  v_mode := public.clearlist_trip_ai_mode(p_trip);
  IF v_mode = 'local' THEN
    RETURN 'local';
  END IF;
  IF public.clearlist_bill_list_role(p_trip, p_user) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501', HINT = 'forbidden';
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
  v_granted timestamptz;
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
  SELECT c.granted_at INTO v_granted FROM public.trip_ai_consents c
  WHERE c.trip_id = p_trip AND c.user_id = p_user AND c.revoked_at IS NULL AND c.policy_version = v_policy;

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
-- draft needs the caller on its trip (and an admin with p_manage). Returns
-- the draft's trip and mode. Nothing is locked: callers lock afterwards.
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
  IF v_s.mode = 'shared' THEN
    PERFORM public.clearlist_trip_ai_access(p_user, v_s.trip_id, p_manage);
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
-- "Always allow" is revoked, and its sessions on the trip end (consent
-- expired; a questionnaire or a generation still running is cancelled with
-- error consent_revoked and stops at its next checkpoint). It touches only
-- the caller's rows, so it needs no membership: someone who left can still
-- revoke. {"revoked": true} when anything was still in force.
CREATE FUNCTION public.clearlist_trip_ai_revoke_consent(p_trip uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_consent boolean;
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
  UPDATE public.trip_ai_runs r
  SET status = CASE WHEN r.status IN ('questions', 'generating') THEN 'cancelled' ELSE r.status END,
      error_code = CASE WHEN r.status IN ('questions', 'generating') THEN 'consent_revoked' ELSE r.error_code END,
      finished_at = CASE WHEN r.status IN ('questions', 'generating') THEN now() ELSE r.finished_at END,
      consent_expires_at = now(), updated_at = now()
  WHERE r.trip_id = p_trip AND r.user_id = v_uid AND (r.consent_expires_at > now() OR r.status IN ('questions', 'generating'));
  GET DIAGNOSTICS v_runs = ROW_COUNT;
  RETURN json_build_object('revoked', v_consent OR v_runs > 0);
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai_revoke_consent(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai_revoke_consent(uuid) TO authenticated;
