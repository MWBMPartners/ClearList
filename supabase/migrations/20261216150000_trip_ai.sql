-- AI trip itineraries, version one (docs/plans/designs/2026-12-16-ai-trip-itineraries.md;
-- contract in android/docs/API_CONTRACT.md §2.14 and §3.28).
--
-- NEVER APPLIED; REWRITTEN IN PLACE. This file has not been pushed to any
-- database. It replaces the unfinished draft of commit dd4cfaf7 (a lock
-- trigger on every plan and list write, an unsafe ownership transfer, no
-- tests) and B0's placeholder. Until the feature ships, each AI trips backend
-- batch rewrites it wholesale under the same version; from then on it is
-- frozen like every other migration.
--
-- Part 1 (batch B1a): trip admins and the AI planning switch.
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
--    this trip".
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
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501';
  END IF;
  IF p_trip IS NULL OR p_member IS NULL OR p_enabled IS NULL THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023';
  END IF;
  IF public.clearlist_bill_list_role(p_trip, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this trip' USING ERRCODE = '42501';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l
  WHERE l.id = p_trip AND l.layout = 'itinerary' AND l.parent_list_id IS NULL AND l.deleted_at IS NULL;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Invalid trip AI request' USING ERRCODE = '22023';
  END IF;
  IF NOT public.clearlist_trip_ai_manager(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501';
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('trip-admins:' || p_trip::text, 0));
  PERFORM 1 FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_trip_ai_manager(p_trip, v_uid) THEN
    RAISE EXCEPTION 'Only trip admins can do this' USING ERRCODE = '42501';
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
