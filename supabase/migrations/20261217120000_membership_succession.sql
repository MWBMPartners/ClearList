-- Membership authority, leaving, ownership transfer and succession (the
-- owner's rules of 17 December 2026; contract in android/docs/API_CONTRACT.md
-- §2.3, §2.5, §3.28 and §3.31-§3.35; client spec in the run notes,
-- loop-members-client-spec.md).
--
-- The owner of a shared list or trip (grocery_lists.user_id of the root, the
-- "senior admin", usually its creator) is its longest-serving admin. A
-- delegated trip admin (trip_admins, 20261216150000) is an admin too.
-- - Any admin changes a non-admin member's role (viewer or editor) and
--   removes non-admin members. A plain list has no delegated admins, so there
--   that is the owner, as before.
-- - Only the owner makes or removes admins (an admin may still step down),
--   changes an admin's role, removes an admin, and transfers ownership.
-- - Anyone may leave, the owner included, while someone is left to take
--   over. Making a viewer an admin makes them an editor for good.
-- - Ownership moves only through clearlist_hand_over: an explicit transfer
--   (the previous owner stays, as an editor and, on a trip, a delegated
--   admin), the owner leaving, or the owner's account being deleted. The
--   successor is the delegated admin with the earliest grant, else the member
--   who joined first; ties go to the lower user id.
--
-- A handover moves the whole tree (root, stops, sub-stops, deleted ones too)
-- to the new owner in one transaction, with the memberships, the admin grants
-- and the outstanding invites (revoked: only the new owner creates links
-- now). Everything else follows the stored owner by itself: every policy and
-- guard reads grocery_lists.user_id or list_shares.role (bills, settlements,
-- recurring bills, tree shaping, invites, RSVPs, push audiences). Items keep
-- their author (list_items.user_id, added_by); nothing else is rewritten.
--
-- Step A. Non-destructive: five client RPCs, internal helpers, two guards on
-- client writes of list_shares, a wider list_activity action check with two
-- server-only actions, and five function bodies replaced in place (same
-- signatures, security and grants): clearlist_stamp_modified,
-- grocery_lists_release_trip_admins, list_shares_demote_trip_admin,
-- clearlist_set_trip_admin and clearlist_handover_shared_items. No row,
-- policy or grant changes. Re-runnable: every object is created or replaced
-- by name.
--
-- Older apps keep working. They read the owner from list_shares.role (iOS
-- refreshMembers / importRemoteSharedLists, Android the same), so a new
-- owner's app becomes the owner at its next members refresh, and a previous
-- owner's becomes an editor. Their writes the stored owner no longer allows
-- are refused or dropped exactly as any editor's or ex-member's are. The two
-- new guards refuse only what no app sends: a client PATCH that makes or
-- unmakes an owner row or moves a membership, and a client DELETE of the
-- owner's own row while others remain (the old way for an owner to "leave",
-- which left a list nobody could manage).

-- ── Feed actions ────────────────────────────────────────────────────────────

-- "Olive made Ada the owner" (owner_changed: user_id is the previous owner,
-- target_name the new one) and "Ada is now the owner" (became_owner: user_id
-- and target_name are the new owner; written when the owner left or their
-- account was deleted). Older apps drop actions they don't know.
ALTER TABLE public.list_activity DROP CONSTRAINT IF EXISTS list_activity_action_check;
ALTER TABLE public.list_activity ADD CONSTRAINT list_activity_action_check CHECK (action = ANY (ARRAY[
  'added', 'checked', 'unchecked', 'deleted', 'joined', 'left', 'claimed', 'assigned', 'unassigned',
  'admin_added', 'admin_removed', 'owner_changed', 'became_owner']));

-- Only the server records ownership changes, as it records admin changes
-- (list_activity_admin_actions, 20261216150000, unchanged).
DROP TRIGGER IF EXISTS list_activity_admin_actions ON public.list_activity;
CREATE TRIGGER list_activity_admin_actions BEFORE INSERT ON public.list_activity
  FOR EACH ROW WHEN (NEW.action IN ('admin_added', 'admin_removed', 'owner_changed', 'became_owner'))
  EXECUTE FUNCTION public.list_activity_admin_actions();

-- ── The handover may write the owner ───────────────────────────────────────

-- As before (20260926182918): an end user's UPDATE keeps user_id. The one
-- exception is clearlist_hand_over, which runs as the function's owner (never
-- a client role) and names the tree it hands over in the transaction-local
-- setting clearlist.owner_transfer. A client can't set it, and a client's own
-- statement runs as anon or authenticated, so it is pinned whatever is set.
-- Nested IFs: list_items has no root_list_id, and PL/pgSQL prepares a
-- statement only when it first runs.
CREATE OR REPLACE FUNCTION public.clearlist_stamp_modified() RETURNS trigger
LANGUAGE plpgsql SET search_path TO 'public', 'pg_temp' AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    IF auth.uid() IS NOT NULL AND NEW.user_id IS DISTINCT FROM OLD.user_id THEN
      IF TG_TABLE_NAME = 'grocery_lists' THEN
        IF current_user IN ('anon', 'authenticated')
           OR current_setting('clearlist.owner_transfer', true) IS DISTINCT FROM COALESCE(OLD.root_list_id, OLD.id)::text THEN
          NEW.user_id = OLD.user_id;
        END IF;
      ELSE
        NEW.user_id = OLD.user_id;
      END IF;
    END IF;
    IF TG_TABLE_NAME = 'list_items' THEN
      NEW.version = COALESCE(OLD.version, 0) + 1;
    END IF;
  END IF;

  IF auth.uid() IS NOT NULL THEN
    NEW.last_modified_by = auth.uid();
  END IF;

  IF TG_TABLE_NAME = 'list_items' THEN
    NEW.last_modified_at = now();
  END IF;

  RETURN NEW;
END;
$$;

-- As in 20261216150000, except during a handover: it keeps the trip's other
-- delegated admins and everyone's "Always allow", and sorts the two owners'
-- grants itself. Any other owner change (the service role's SQL) still drops
-- them all.
CREATE OR REPLACE FUNCTION public.grocery_lists_release_trip_admins() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF NEW.parent_list_id IS NULL AND NEW.layout IS NOT DISTINCT FROM 'itinerary'
     AND current_setting('clearlist.owner_transfer', true) IS NOT DISTINCT FROM NEW.id::text THEN
    RETURN NULL;
  END IF;
  DELETE FROM public.trip_admins a WHERE a.trip_id = NEW.id;
  DELETE FROM public.trip_ai_consents c WHERE c.trip_id = NEW.id AND c.mode = 'shared';
  RETURN NULL;
END;
$$;

-- As in 20261216150000, plus: a member made the owner (a handover) loses the
-- grant they no longer need but keeps their "Always allow": they still manage
-- the trip.
CREATE OR REPLACE FUNCTION public.list_shares_demote_trip_admin() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  DELETE FROM public.trip_admins a WHERE a.trip_id = OLD.list_id AND a.user_id = OLD.user_id;
  IF NEW.role = 'owner' AND NEW.user_id = OLD.user_id AND NEW.list_id = OLD.list_id THEN
    RETURN NULL;
  END IF;
  IF OLD.role = 'editor' OR NEW.user_id IS DISTINCT FROM OLD.user_id OR NEW.list_id IS DISTINCT FROM OLD.list_id THEN
    DELETE FROM public.trip_ai_consents c WHERE c.trip_id = OLD.list_id AND c.user_id = OLD.user_id AND c.mode = 'shared';
  END IF;
  RETURN NULL;
END;
$$;

-- ── Guards on clients' own membership writes ────────────────────────────────

-- RLS still lets the owner PATCH any membership of the list (§5.12, older
-- apps). Only the role between editor and viewer may change that way: an owner
-- row is made or unmade only by a handover, and a membership never moves to
-- another person or list. SECURITY INVOKER: current_user is whoever runs the
-- UPDATE, so definer code (set_display_name, clearlist_set_trip_admin, the
-- handover) passes. Sorts after list_shares_tree_root, whose refusal a stop's
-- membership still gets first.
CREATE OR REPLACE FUNCTION public.list_shares_write_guard() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF current_user IN ('anon', 'authenticated') THEN
    IF NEW.list_id IS DISTINCT FROM OLD.list_id OR NEW.user_id IS DISTINCT FROM OLD.user_id THEN
      RAISE EXCEPTION 'A membership can''t move' USING ERRCODE = '42501', HINT = 'membership_fixed';
    END IF;
    IF (OLD.role = 'owner') IS DISTINCT FROM (NEW.role = 'owner') THEN
      RAISE EXCEPTION 'Only a transfer changes the owner' USING ERRCODE = '42501', HINT = 'owner_role';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_write_guard() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_shares_write_guard ON public.list_shares;
CREATE TRIGGER list_shares_write_guard BEFORE UPDATE OF role, list_id, user_id ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_write_guard();

-- A client can't leave a shared list with members and no owner membership.
-- Queued only for an owner row a client role deletes itself (WHEN is
-- evaluated as the row goes, with the DELETE's current_user: definer code,
-- the service role and the cascades of a hard delete or an account deletion
-- queue nothing), and checked at commit, so Stop Sharing (one DELETE of every
-- row) passes; a list or account deleted meanwhile is skipped too. What's
-- refused is an owner deleting their own row while others remain (no app
-- does; an older app's member could only do it after becoming the owner while
-- their own leave was in flight), which would leave a list nobody manages.
CREATE OR REPLACE FUNCTION public.list_shares_keep_owner() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_owner uuid;
BEGIN
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = OLD.list_id;
  IF FOUND AND EXISTS (SELECT 1 FROM auth.users u WHERE u.id = v_owner)
     AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = OLD.list_id)
     AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = OLD.list_id AND s.user_id = v_owner) THEN
    RAISE EXCEPTION 'The owner can''t leave this way' USING ERRCODE = '42501', HINT = 'owner_leave';
  END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_keep_owner() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS list_shares_keep_owner ON public.list_shares;
CREATE CONSTRAINT TRIGGER list_shares_keep_owner AFTER DELETE ON public.list_shares
  DEFERRABLE INITIALLY DEFERRED FOR EACH ROW WHEN (OLD.role = 'owner' AND current_user IN ('anon', 'authenticated'))
  EXECUTE FUNCTION public.list_shares_keep_owner();

-- ── Helpers (internal: service role only) ───────────────────────────────────

-- Every membership change of one list queues here, on the key
-- clearlist_set_trip_admin already takes (so the name says trip, for plain
-- lists too). With p_rows, the rows a handover writes are then locked in this
-- order: the invites, the memberships, the admin grants, the tree's lists
-- (deleted ones too), each in key order. Every other path that locks more than
-- one of them goes the same way: accept_invite (an invite, then the list FOR
-- SHARE), Stop Sharing (invites, then memberships), clearlist_set_trip_admin
-- (memberships), and the AI trip decisions (a membership and a grant, then the
-- lists and their plans).
CREATE OR REPLACE FUNCTION public.clearlist_members_lock(p_root uuid, p_rows boolean) RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended('trip-admins:' || p_root::text, 0));
  IF p_rows THEN
    PERFORM 1 FROM public.share_invites i WHERE i.list_id = p_root ORDER BY i.id FOR UPDATE;
    PERFORM 1 FROM public.list_shares s WHERE s.list_id = p_root ORDER BY s.id FOR UPDATE;
    PERFORM 1 FROM public.trip_admins a WHERE a.trip_id = p_root ORDER BY a.user_id FOR UPDATE;
    PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_root OR l.root_list_id = p_root ORDER BY l.id FOR UPDATE;
  END IF;
END;
$$;

-- Whether p_user is a delegated admin of p_root: a grant on a trip root held
-- while their role there is editor (clearlist_trip_ai_manager's rule, without
-- the owner, and without asking whether the account or the trip is live: an
-- admin is protected from other admins even then).
CREATE OR REPLACE FUNCTION public.clearlist_delegated_admin(p_root uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN EXISTS (
    SELECT 1 FROM public.trip_admins a
    JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
    JOIN public.grocery_lists l ON l.id = a.trip_id
    WHERE a.trip_id = p_root AND a.user_id = p_user AND s.role = 'editor'
      AND l.layout = 'itinerary' AND l.parent_list_id IS NULL AND l.user_id <> p_user);
END;
$$;

-- Whether p_user manages p_root's members: its owner, or a delegated admin
-- (clearlist_trip_ai_manager), with an active account, on a live root.
CREATE OR REPLACE FUNCTION public.clearlist_member_admin(p_root uuid, p_user uuid) RETURNS boolean
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  RETURN p_root IS NOT NULL AND p_user IS NOT NULL AND public.clearlist_user_active(p_user)
    AND EXISTS (SELECT 1 FROM public.grocery_lists l
                WHERE l.id = p_root AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
                  AND (l.user_id = p_user OR public.clearlist_trip_ai_manager(p_root, p_user)));
END;
$$;

-- Who takes over p_root if p_leaving (its owner) goes now: the delegated admin
-- with the earliest grant, else the member who joined first, among active
-- accounts other than the owner; ties go to the lower user id. NULL: nobody.
CREATE OR REPLACE FUNCTION public.clearlist_successor(p_root uuid, p_leaving uuid) RETURNS uuid
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_next uuid;
BEGIN
  SELECT a.user_id INTO v_next FROM public.trip_admins a
  JOIN public.list_shares s ON s.list_id = a.trip_id AND s.user_id = a.user_id
  JOIN public.grocery_lists l ON l.id = a.trip_id
  WHERE a.trip_id = p_root AND s.role = 'editor' AND l.layout = 'itinerary' AND l.parent_list_id IS NULL
    AND a.user_id <> l.user_id AND a.user_id IS DISTINCT FROM p_leaving AND public.clearlist_user_active(a.user_id)
  ORDER BY a.granted_at, a.user_id LIMIT 1;
  IF v_next IS NULL THEN
    SELECT s.user_id INTO v_next FROM public.list_shares s
    JOIN public.grocery_lists l ON l.id = s.list_id
    WHERE s.list_id = p_root AND s.user_id <> l.user_id AND s.user_id IS DISTINCT FROM p_leaving
      AND public.clearlist_user_active(s.user_id)
    ORDER BY s.joined_at, s.user_id LIMIT 1;
  END IF;
  RETURN v_next;
END;
$$;

-- One feed row on p_root by p_author (named from their profile, as
-- list_activity_author_name names end users), naming p_target when given
-- (their membership's name, else their profile's), at p_at: callers pass
-- clock_timestamp(), and a later time for a second row of the same call, so
-- the feed keeps the rows' order even where the clock's resolution is coarse.
CREATE OR REPLACE FUNCTION public.clearlist_members_feed(p_root uuid, p_author uuid, p_action text, p_target uuid, p_at timestamptz)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  INSERT INTO public.list_activity (list_id, user_id, user_name, action, target_name, created_at)
  VALUES (p_root, p_author,
    COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 60) FROM public.clearlist_profiles p WHERE p.id = p_author), 'Someone'),
    p_action,
    CASE WHEN p_target IS NOT NULL THEN COALESCE(
      (SELECT left(NULLIF(trim(s.display_name), ''), 200) FROM public.list_shares s WHERE s.list_id = p_root AND s.user_id = p_target),
      (SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = p_target),
      'Someone') END,
    p_at);
END;
$$;

-- The one way ownership moves. The caller holds clearlist_members_lock(p_root,
-- true) and has checked p_to is a current member. The whole tree goes to p_to
-- (the stamp trigger lets this one write through, and the admin clean-up
-- skips it); p_to's membership becomes the owner's, and any other owner row
-- (the previous owner's) an editor's; p_to's grant goes (the owner needs
-- none); with p_keep_previous, on a trip, the previous owner becomes a
-- delegated admin from now (an editor with a grant, granted_by the new
-- owner), and keeps a membership even if they had lost their row. Usable
-- invites are revoked: their links named the previous owner, who no longer
-- decides who joins. Returns the previous owner.
CREATE OR REPLACE FUNCTION public.clearlist_hand_over(p_root uuid, p_to uuid, p_keep_previous boolean) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_from uuid;
  v_trip boolean;
BEGIN
  SELECT l.user_id, l.layout IS NOT DISTINCT FROM 'itinerary' INTO v_from, v_trip
  FROM public.grocery_lists l WHERE l.id = p_root AND l.parent_list_id IS NULL;
  IF NOT FOUND OR p_to IS NULL OR v_from = p_to THEN
    RETURN v_from;
  END IF;
  PERFORM set_config('clearlist.owner_transfer', p_root::text, true);
  UPDATE public.grocery_lists l SET user_id = p_to WHERE l.id = p_root OR l.root_list_id = p_root;
  PERFORM set_config('clearlist.owner_transfer', '', true);

  UPDATE public.list_shares s SET role = 'owner' WHERE s.list_id = p_root AND s.user_id = p_to AND s.role <> 'owner';
  UPDATE public.list_shares s SET role = 'editor' WHERE s.list_id = p_root AND s.user_id <> p_to AND s.role = 'owner';
  DELETE FROM public.trip_admins a WHERE a.trip_id = p_root AND a.user_id = p_to;
  IF p_keep_previous THEN
    INSERT INTO public.list_shares (list_id, user_id, role, display_name)
    VALUES (p_root, v_from, 'editor',
            COALESCE((SELECT left(NULLIF(trim(p.display_name), ''), 200) FROM public.clearlist_profiles p WHERE p.id = v_from), 'Owner'))
    ON CONFLICT (list_id, user_id) DO NOTHING;
    IF v_trip THEN
      INSERT INTO public.trip_admins (trip_id, user_id, granted_by) VALUES (p_root, v_from, p_to)
      ON CONFLICT (trip_id, user_id) DO UPDATE SET granted_by = EXCLUDED.granted_by, granted_at = now();
    END IF;
  END IF;
  UPDATE public.share_invites i SET revoked_at = now()
  WHERE i.list_id = p_root AND i.revoked_at IS NULL AND i.use_count < i.max_uses AND i.expires_at > now();
  RETURN v_from;
END;
$$;

-- p_leaving, p_root's owner, goes and the successor takes over: the owner
-- leaving (clearlist_leave_list, with a "left" row first) or their account
-- being deleted (clearlist_handover_shared_items). Takes the locks itself;
-- does nothing and returns NULL when p_leaving no longer owns p_root or nobody
-- is left to take over; else the new owner, who gets a became_owner row.
CREATE OR REPLACE FUNCTION public.clearlist_succeed(p_root uuid, p_leaving uuid, p_left_entry boolean) RETURNS uuid
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_next uuid;
  v_at timestamptz;
BEGIN
  PERFORM public.clearlist_members_lock(p_root, false);
  IF NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_root AND l.parent_list_id IS NULL AND l.user_id = p_leaving) THEN
    RETURN NULL;
  END IF;
  PERFORM public.clearlist_members_lock(p_root, true);
  v_next := public.clearlist_successor(p_root, p_leaving);
  IF v_next IS NULL THEN
    RETURN NULL;
  END IF;
  PERFORM public.clearlist_hand_over(p_root, v_next, false);
  v_at := clock_timestamp();
  IF p_left_entry THEN
    PERFORM public.clearlist_members_feed(p_root, p_leaving, 'left', NULL, v_at);
  END IF;
  DELETE FROM public.list_shares s WHERE s.list_id = p_root AND s.user_id = p_leaving;
  PERFORM public.clearlist_members_feed(p_root, v_next, 'became_owner', v_next, v_at + interval '1 millisecond');
  RETURN v_next;
END;
$$;

-- The members reply of §3.31-§3.35, as p_user sees p_root.
CREATE OR REPLACE FUNCTION public.clearlist_members_json(p_root uuid, p_user uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_owner uuid;
  v_trip boolean;
BEGIN
  SELECT l.user_id, l.layout IS NOT DISTINCT FROM 'itinerary' INTO v_owner, v_trip
  FROM public.grocery_lists l WHERE l.id = p_root;
  RETURN json_build_object(
    'listId', p_root,
    'ownerId', v_owner,
    'isTrip', v_trip,
    'myRole', public.clearlist_list_role(p_root, p_user),
    'canManageMembers', public.clearlist_member_admin(p_root, p_user),
    'canManageAdmins', v_trip AND v_owner = p_user,
    'canTransfer', v_owner = p_user,
    'successorId', public.clearlist_successor(p_root, v_owner),
    'members', COALESCE((
      SELECT json_agg(json_build_object(
        'userId', s.user_id, 'role', s.role, 'displayName', s.display_name, 'joinedAt', public.clearlist_utc_z(s.joined_at),
        'isAdmin', v_trip AND s.user_id <> v_owner AND public.clearlist_user_active(s.user_id)
                   AND public.clearlist_delegated_admin(p_root, s.user_id))
        ORDER BY s.joined_at, s.user_id)
      FROM public.list_shares s WHERE s.list_id = p_root), '[]'::json));
END;
$$;

DO $$ DECLARE fn text; BEGIN
  FOREACH fn IN ARRAY ARRAY['clearlist_members_lock(uuid,boolean)', 'clearlist_delegated_admin(uuid,uuid)',
    'clearlist_member_admin(uuid,uuid)', 'clearlist_successor(uuid,uuid)', 'clearlist_members_feed(uuid,uuid,text,uuid,timestamp with time zone)',
    'clearlist_hand_over(uuid,uuid,boolean)', 'clearlist_succeed(uuid,uuid,boolean)', 'clearlist_members_json(uuid,uuid)'] LOOP
    EXECUTE format('REVOKE ALL ON FUNCTION public.%s FROM PUBLIC, anon, authenticated', fn);
    EXECUTE format('GRANT EXECUTE ON FUNCTION public.%s TO service_role', fn);
  END LOOP;
END $$;

-- ── Client RPCs ─────────────────────────────────────────────────────────────

-- Common to the five: SECURITY DEFINER, search_path '', EXECUTE for
-- authenticated only, no caller id among the arguments. p_list may be any
-- list of a tree; memberships are its root's, and replies name the root.
-- Refusals (PostgREST: 42501 → 403, 22023 and 23514 → 400):
-- - 42501 "Not a member of this list": no caller or an account being deleted
--   (hint account_unavailable); the caller isn't on the live list, or it
--   doesn't exist (hint forbidden; the same answer for any id).
-- - 22023 "Invalid membership request" (hint invalid_request): a null or
--   malformed argument.
-- - 42501 "Only admins can manage members" (hint not_admin).
-- - 42501 "Only the owner can do this" (hint owner_only).
-- - 23514 "clearlist_members: …" with hint owner, not_member, self,
--   sole_member or deleted.

-- The members state: any member, viewers included.
CREATE OR REPLACE FUNCTION public.clearlist_list_members(p_list uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

-- An admin sets a member's role to editor or viewer. Checks, in order: the
-- common ones; the caller is an admin (not_admin); then, after the list's
-- lock and both memberships (id order) are taken, the caller's rights again
-- (not_admin); p_member isn't the owner (23514 owner); p_member is a current
-- member with an active account (23514 not_member); an admin (a delegated
-- admin, the caller included) is changed only by the owner (owner_only). The
-- same role again changes nothing. A delegated admin made a viewer loses the
-- grant (list_shares_demote_trip_admin). Returns the members state.
CREATE OR REPLACE FUNCTION public.clearlist_set_member_role(p_list uuid, p_member uuid, p_role text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_owner uuid;
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_member IS NULL OR p_role IS NULL OR p_role NOT IN ('editor', 'viewer') THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;

  PERFORM public.clearlist_members_lock(v_root, false);
  PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT s.role INTO v_role FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  IF p_member = v_owner OR v_role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_members: the owner''s role doesn''t change' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_role IS NULL OR NOT public.clearlist_user_active(p_member) THEN
    RAISE EXCEPTION 'clearlist_members: not a member of this list' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  IF v_uid <> v_owner AND public.clearlist_delegated_admin(v_root, p_member) THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  IF v_role <> p_role THEN
    UPDATE public.list_shares s SET role = p_role WHERE s.list_id = v_root AND s.user_id = p_member;
  END IF;
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

-- An admin removes a member, as the owner's DELETE did (§5.12): every release
-- trigger runs, and no feed row is written. Checks as clearlist_set_member_role,
-- with: p_member is the caller (23514 self: leave instead); p_member isn't on
-- the list (no change, the state is returned: a retried removal succeeds); a
-- member whose account is being deleted can be removed.
CREATE OR REPLACE FUNCTION public.clearlist_remove_member(p_list uuid, p_member uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_owner uuid;
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_member IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;

  PERFORM public.clearlist_members_lock(v_root, false);
  PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id IN (v_uid, p_member) ORDER BY s.id FOR UPDATE;
  IF NOT public.clearlist_member_admin(v_root, v_uid) THEN
    RAISE EXCEPTION 'Only admins can manage members' USING ERRCODE = '42501', HINT = 'not_admin';
  END IF;
  IF p_member = v_uid THEN
    RAISE EXCEPTION 'clearlist_members: leave the list instead' USING ERRCODE = '23514', HINT = 'self';
  END IF;
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  SELECT s.role INTO v_role FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  IF p_member = v_owner OR v_role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_members: the owner can''t be removed' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_role IS NOT NULL THEN
    IF v_uid <> v_owner AND public.clearlist_delegated_admin(v_root, p_member) THEN
      RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
    END IF;
    DELETE FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_member;
  END IF;
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

-- The caller leaves. Any member: their "left" row, then their membership goes
-- (every release trigger runs: assignments, RSVPs, votes, admin grant, AI
-- votes and consent). The owner: the successor takes over first
-- (clearlist_succeed), then the owner's "left" row, their membership, and the
-- successor's became_owner row; refused while nobody else with an active
-- account is on it (23514 sole_member: delete the list or stop sharing
-- instead) or once the list is deleted (23514 deleted). Someone not on the
-- list, or an id that doesn't exist, gets {"left": false} (a retried leave
-- succeeds; nothing is revealed). Returns {"listId", "left", "newOwnerId"}.
-- The list's lock comes first, so the owner can't change under the call.
CREATE OR REPLACE FUNCTION public.clearlist_leave_list(p_list uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_list record;
  v_next uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL THEN
    RETURN json_build_object('listId', p_list, 'left', false, 'newOwnerId', NULL);
  END IF;
  PERFORM public.clearlist_members_lock(v_root, false);
  SELECT l.user_id, l.deleted_at INTO v_list FROM public.grocery_lists l WHERE l.id = v_root;

  IF v_list.user_id IS DISTINCT FROM v_uid THEN
    PERFORM 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = v_uid FOR UPDATE;
    IF NOT FOUND THEN
      RETURN json_build_object('listId', p_list, 'left', false, 'newOwnerId', NULL);
    END IF;
    PERFORM public.clearlist_members_feed(v_root, v_uid, 'left', NULL, clock_timestamp());
    DELETE FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = v_uid;
    RETURN json_build_object('listId', v_root, 'left', true, 'newOwnerId', NULL);
  END IF;

  IF v_list.deleted_at IS NOT NULL THEN
    RAISE EXCEPTION 'clearlist_members: the list was deleted' USING ERRCODE = '23514', HINT = 'deleted';
  END IF;
  v_next := public.clearlist_succeed(v_root, v_uid, true);
  IF v_next IS NULL THEN
    RAISE EXCEPTION 'clearlist_members: nobody else can take over' USING ERRCODE = '23514', HINT = 'sole_member';
  END IF;
  RETURN json_build_object('listId', v_root, 'left', true, 'newOwnerId', v_next);
END;
$$;

-- The owner hands the list (a trip: the whole tree) to another member: an
-- editor, a viewer or a delegated admin. They become the owner; the caller
-- stays, as an editor and, on a trip, a delegated admin. One owner_changed
-- row (by the caller, naming the new owner). Checks, in order: the common
-- ones; then, under the list's lock, p_new_owner already the owner (nothing
-- changes, the state is returned: a retried transfer succeeds); the caller
-- isn't the owner (owner_only); then, with every row of the handover locked,
-- p_new_owner isn't a current member with an active account (23514
-- not_member). Returns the members state.
CREATE OR REPLACE FUNCTION public.clearlist_transfer_ownership(p_list uuid, p_new_owner uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_root uuid;
  v_owner uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_list IS NULL OR p_new_owner IS NULL THEN
    RAISE EXCEPTION 'Invalid membership request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(l.root_list_id, l.id) INTO v_root FROM public.grocery_lists l WHERE l.id = p_list;
  IF v_root IS NULL OR public.clearlist_bill_list_role(v_root, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;

  PERFORM public.clearlist_members_lock(v_root, false);
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = v_root;
  IF p_new_owner = v_owner THEN
    RETURN public.clearlist_members_json(v_root, v_uid);
  END IF;
  IF v_uid <> v_owner THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
  END IF;
  PERFORM public.clearlist_members_lock(v_root, true);
  IF NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = v_root AND s.user_id = p_new_owner)
     OR NOT public.clearlist_user_active(p_new_owner) THEN
    RAISE EXCEPTION 'clearlist_members: not a member of this list' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  PERFORM public.clearlist_hand_over(v_root, p_new_owner, true);
  PERFORM public.clearlist_members_feed(v_root, v_uid, 'owner_changed', p_new_owner, clock_timestamp());
  RETURN public.clearlist_members_json(v_root, v_uid);
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_list_members(uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_set_member_role(uuid, uuid, text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_remove_member(uuid, uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_leave_list(uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_transfer_ownership(uuid, uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_list_members(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_set_member_role(uuid, uuid, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_remove_member(uuid, uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_leave_list(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_transfer_ownership(uuid, uuid) TO authenticated;

-- ── Trip admins: only the owner appoints and removes ────────────────────────

-- As in 20261216150000, with one more check after the member's (6 and 7): a
-- delegated admin may only step down (or "make" themselves, which changes
-- nothing); appointing or removing anyone else is the owner's: 42501 "Only
-- the owner can do this", hint owner_only. Nothing has been written by then.
CREATE OR REPLACE FUNCTION public.clearlist_set_trip_admin(p_trip uuid, p_member uuid, p_enabled boolean)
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
  -- Read again under the lock: a handover that committed meanwhile changed it.
  SELECT l.user_id INTO v_owner FROM public.grocery_lists l WHERE l.id = p_trip;

  SELECT s.role, s.display_name INTO v_member FROM public.list_shares s
  WHERE s.list_id = p_trip AND s.user_id = p_member;
  IF p_member = v_owner OR v_member.role = 'owner' THEN
    RAISE EXCEPTION 'clearlist_trip_ai: the owner is always a trip admin' USING ERRCODE = '23514', HINT = 'owner';
  END IF;
  IF v_member.role IS NULL OR NOT public.clearlist_user_active(p_member) THEN
    RAISE EXCEPTION 'clearlist_trip_ai: not a member of this trip' USING ERRCODE = '23514', HINT = 'not_member';
  END IF;
  IF v_uid <> v_owner AND p_member <> v_uid THEN
    RAISE EXCEPTION 'Only the owner can do this' USING ERRCODE = '42501', HINT = 'owner_only';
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

-- ── Account deletion: succession instead of losing the list ─────────────────

-- As in 20260926182918 (G-03: items the account added to other owners' lists
-- go to those owners), but first every live shared list or trip the account
-- owns, with anyone else on it, goes to its successor (clearlist_succeed; a
-- became_owner row, no "left" row: the account's own feed rows go with it).
-- Only when nobody with an active account is left does the list go with the
-- account, as before. Then the account's items in those lists are handed to
-- the new owner like any other. Before, an owner's deletion took every list
-- they shared, for every member. Retried calls find nothing left to hand
-- over. An error rolls the whole call back, and delete-account stops before
-- the Auth delete and is retried: a shared list is never lost to a failed
-- step.
CREATE OR REPLACE FUNCTION public.clearlist_handover_shared_items(p_user uuid) RETURNS integer
LANGUAGE plpgsql SECURITY DEFINER SET search_path TO '' AS $$
DECLARE
  v_count integer;
  v_root uuid;
BEGIN
  IF NOT EXISTS (SELECT 1 FROM public.clearlist_account_deletions
    WHERE user_id = p_user AND phase = 'apple_revoked') THEN
    RAISE EXCEPTION 'No authorized pending deletion' USING ERRCODE = '42501';
  END IF;
  FOR v_root IN
    SELECT l.id FROM public.grocery_lists l
    WHERE l.user_id = p_user AND l.parent_list_id IS NULL AND l.deleted_at IS NULL
      AND EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = l.id AND s.user_id <> p_user)
    ORDER BY l.id
  LOOP
    PERFORM public.clearlist_succeed(v_root, p_user, false);
  END LOOP;
  UPDATE public.list_items li SET user_id = gl.user_id
  FROM public.grocery_lists gl
  WHERE li.list_id = gl.id AND li.user_id = p_user AND gl.user_id <> p_user;
  GET DIAGNOSTICS v_count = ROW_COUNT;
  RETURN v_count;
END;
$$;
