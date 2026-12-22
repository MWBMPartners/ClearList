-- Projects (ClearList V2 phase 2; docs/clearlist-v2/ARCHITECTURE.md A5; contract android/docs/API_CONTRACT.md §14).
--
-- NOT APPLIED to any database. Needs 20261219100000_list_groups and 20261220100000_live_activities. It must be live
-- before an app build that sends the project_* columns (PGRST204 otherwise). Pre-check: no row has layout = 'project'.
--
-- A project is a grocery_lists row with layout = 'project'. Its items are its tasks, so assignees, due dates, ticks,
-- approval, the history, bills and merging work as on any list. In a group it inherits the group's members through
-- group_id; on its own it is shared like a list. Its date is event_at and its place the list's: older apps already sync
-- both. parent_list_id is never used: both released apps file any row with a parent as a trip stop.
--
-- What a list lacks, and this adds:
-- - project_type, and a budget in minor units with its currency. grocery_lists.budget can't serve: it has no currency
--   (each phone reads it in its own), and an older app would rewrite the number under a currency it doesn't know.
-- - project_links: what a project points to (a list, a trip or a recipe) and as what. A link grants no access. Someone
--   who can't open the target is told that a private item is linked: never its name, its id or what kind it is.
--   So clients never read the table; clearlist_project_links answers per reader.
--
-- A link is made or removed, never edited: another role is another link. Adding the same one twice is one row, so two
-- people can't conflict. Realtime: the table is not published, because its rows would carry private targets' ids and a
-- DELETE can't be filtered or checked. Instead a link made or removed touches the project's row in the same transaction,
-- as a list joining a group does (20261219100000), so every channel that already carries the project hears it.
--
-- Older apps show a project as an ordinary list and never send these columns, so their full-row writes keep them. An
-- owner on one can still use "Make This a Trip" (or file a personal project in a trip): that is their own list to
-- reshape, and the type, the budget and the links stay in place for when it is made a project again.
--
-- Step A. Non-destructive and re-runnable: three nullable columns, one table, three RPCs, two triggers, one function
-- body replaced and one edited in place (same signatures, security and grants). No row changes.

-- ── The project's own fields ────────────────────────────────────────────────

ALTER TABLE public.grocery_lists
  ADD COLUMN IF NOT EXISTS project_type text
    CONSTRAINT grocery_lists_project_type_check CHECK (project_type IN ('general', 'trip', 'dinner_party', 'meal_plan')),
  ADD COLUMN IF NOT EXISTS project_budget_minor bigint
    CONSTRAINT grocery_lists_project_budget_range CHECK (project_budget_minor BETWEEN 1 AND 1000000000),
  ADD COLUMN IF NOT EXISTS project_budget_currency text
    CONSTRAINT grocery_lists_project_budget_currency_format CHECK (project_budget_currency ~ '^[A-Z]{3}$');
ALTER TABLE public.grocery_lists DROP CONSTRAINT IF EXISTS grocery_lists_project_budget_pair;
ALTER TABLE public.grocery_lists ADD CONSTRAINT grocery_lists_project_budget_pair CHECK (
  (project_budget_minor IS NULL) = (project_budget_currency IS NULL));
-- The columns are ordinary list metadata: owners and editors write them, viewers read them (as budget and event_at).

-- ── Links ───────────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS public.project_links (
  id uuid PRIMARY KEY DEFAULT gen_random_uuid(),
  project_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  role text NOT NULL CONSTRAINT project_links_role_check
    CHECK (role IN ('menu', 'shopping', 'preparation', 'responsibilities', 'expenses', 'itinerary', 'other')),
  -- One of the two. A trip is a list; what it is now is read from the list's layout, so it isn't stored here.
  target_list_id uuid REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  target_recipe_id uuid REFERENCES public.recipes(id) ON DELETE CASCADE,
  created_by uuid REFERENCES auth.users(id) ON DELETE SET NULL,
  created_at timestamptz NOT NULL DEFAULT now(),
  CONSTRAINT project_links_one_target CHECK ((target_list_id IS NULL) <> (target_recipe_id IS NULL)),
  CONSTRAINT project_links_not_itself CHECK (target_list_id IS DISTINCT FROM project_id)
);
-- One link per project, target and role; they also serve a project's links.
CREATE UNIQUE INDEX IF NOT EXISTS project_links_list ON public.project_links (project_id, target_list_id, role) WHERE target_list_id IS NOT NULL;
CREATE UNIQUE INDEX IF NOT EXISTS project_links_recipe ON public.project_links (project_id, target_recipe_id, role) WHERE target_recipe_id IS NOT NULL;
-- The foreign keys' clean-ups, and the export (created_by).
CREATE INDEX IF NOT EXISTS project_links_target_list ON public.project_links (target_list_id) WHERE target_list_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS project_links_target_recipe ON public.project_links (target_recipe_id) WHERE target_recipe_id IS NOT NULL;
CREATE INDEX IF NOT EXISTS project_links_created_by ON public.project_links (created_by) WHERE created_by IS NOT NULL;

-- No client access: the RPCs below are the only way in.
ALTER TABLE public.project_links ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.project_links FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.project_links TO service_role;
DROP POLICY IF EXISTS "clearlist: active account" ON public.project_links;
CREATE POLICY "clearlist: active account" ON public.project_links AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- A link made or removed (by hand, or because its target was deleted for good) touches the live project's row. Whoever did
-- it is stamped on it only if they have a role on the project. Otherwise nobody is: a server path, or someone else
-- deleting their own public recipe that the project linked, whose id the project's members must not be given. The touch
-- names no column a grocery_lists trigger watches: no loop.
CREATE OR REPLACE FUNCTION public.project_links_touch() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_project uuid := CASE TG_OP WHEN 'DELETE' THEN OLD.project_id ELSE NEW.project_id END;
  v_outsider boolean := auth.uid() IS NOT NULL AND public.clearlist_list_role(v_project, auth.uid()) IS NULL;
BEGIN
  -- clearlist_stamp_modified writes auth.uid() on every update, so an outsider's is taken off after it (below).
  IF v_outsider THEN PERFORM set_config('clearlist.unstamped', v_project::text, true); END IF;
  UPDATE public.grocery_lists l SET updated_at = now(), last_modified_by = auth.uid()
  WHERE l.id = v_project AND l.deleted_at IS NULL;
  IF v_outsider THEN PERFORM set_config('clearlist.unstamped', '', true); END IF;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.project_links_touch() FROM PUBLIC, anon, authenticated;
DROP TRIGGER IF EXISTS project_links_touch ON public.project_links;
CREATE TRIGGER project_links_touch AFTER INSERT OR DELETE ON public.project_links
  FOR EACH ROW EXECUTE FUNCTION public.project_links_touch();

CREATE OR REPLACE FUNCTION public.grocery_lists_unstamp() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  NEW.last_modified_by := NULL;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_unstamp() FROM PUBLIC, anon, authenticated;
-- Triggers fire in name order: this one after trg_grocery_lists_stamp.
DROP TRIGGER IF EXISTS trg_grocery_lists_unstamp ON public.grocery_lists;
CREATE TRIGGER trg_grocery_lists_unstamp BEFORE UPDATE ON public.grocery_lists
  FOR EACH ROW WHEN (current_setting('clearlist.unstamped', true) = NEW.id::text) EXECUTE FUNCTION public.grocery_lists_unstamp();

-- ── RPCs ────────────────────────────────────────────────────────────────────

-- Common refusals: 42501 account_unavailable (no session, or an account being deleted); 22023 invalid_request;
-- 42501 forbidden (not on the live project, or no such project: the same answer for any id); 42501 read_only (a viewer,
-- for a write). Roles are the effective ones (clearlist_list_role: the higher of the project's and its group's), read at
-- each call, so a write queued before someone was removed is refused when it arrives.

-- The links of p_project as the caller sees them: {"projectId", "canEdit", "links": [{"id", "role", "state", "kind",
-- "targetId", "name", "emoji", "archived"}]}, oldest first. state is
--   open     the caller can open the target: every key is set (kind is list, trip or recipe);
--   gone     the caller could open it, and it has been deleted: kind and targetId only;
--   private  anything else: the other keys are null.
CREATE OR REPLACE FUNCTION public.clearlist_project_links(p_project uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_role := public.clearlist_list_role(p_project, v_uid);
  IF v_role IS NULL OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  RETURN json_build_object('projectId', p_project, 'canEdit', v_role IN ('owner', 'editor'), 'links', COALESCE((
    SELECT json_agg(json_build_object('id', k.id, 'role', k.role,
        'state', CASE WHEN NOT t.mine THEN 'private' WHEN t.gone THEN 'gone' ELSE 'open' END,
        'kind', CASE WHEN t.mine THEN t.kind END,
        'targetId', CASE WHEN t.mine THEN COALESCE(k.target_list_id, k.target_recipe_id) END,
        'name', CASE WHEN t.mine AND NOT t.gone THEN t.name END,
        'emoji', CASE WHEN t.mine AND NOT t.gone THEN t.emoji END,
        'archived', CASE WHEN t.mine AND NOT t.gone THEN t.archived END) ORDER BY k.created_at, k.id)
    FROM public.project_links k
    CROSS JOIN LATERAL (
      SELECT public.clearlist_list_role(l.id, v_uid) IS NOT NULL AS mine, l.deleted_at IS NOT NULL AS gone,
             CASE WHEN l.layout IS NOT DISTINCT FROM 'itinerary' THEN 'trip' ELSE 'list' END AS kind,
             l.name, l.emoji, l.is_archived AND l.parent_list_id IS NULL AS archived -- a stop is stored archived ("In a trip")
      FROM public.grocery_lists l WHERE l.id = k.target_list_id
      UNION ALL
      -- As "recipes: read": the author, or anyone while it is public and live.
      SELECT r.author_id = v_uid OR (r.is_public AND r.deleted_at IS NULL), r.deleted_at IS NOT NULL, 'recipe', r.title, r.emoji, false
      FROM public.recipes r WHERE r.id = k.target_recipe_id) t
    WHERE k.project_id = p_project), '[]'::json));
END;
$$;

-- Links p_list (a list, a trip or a stop) or p_recipe to p_project as p_role. The caller edits the project and can open
-- the target, both checked here. Returns {"projectId", "linkId", "added"}; added is false when the link was there.
-- Further refusals: 23514 not_a_project; 42501 target_unavailable (deleted, not the caller's to open, or no such id: one
-- answer); 23514 not_linkable (a group, or a project); 23514 too_many (50 links).
CREATE OR REPLACE FUNCTION public.clearlist_project_add_link(p_project uuid, p_role text, p_list uuid DEFAULT NULL, p_recipe uuid DEFAULT NULL) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_role text;
  v_layout text;
  v_target text;
  v_id uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR (p_list IS NULL) = (p_recipe IS NULL) OR p_role IS NULL
     OR p_role NOT IN ('menu', 'shopping', 'preparation', 'responsibilities', 'expenses', 'itinerary', 'other') THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_list_role(p_project, v_uid) IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  -- The target before the project, as deleting a target for good does (its row, its links, then the project's touch), so
  -- the two can't wait for each other. Whether the caller may link it is checked below.
  IF p_list IS NOT NULL THEN
    PERFORM 1 FROM public.grocery_lists l WHERE l.id = p_list FOR KEY SHARE;
  ELSE
    PERFORM 1 FROM public.recipes r WHERE r.id = p_recipe FOR KEY SHARE;
  END IF;
  -- Adds to one project queue here (the lock the touch takes anyway), so the count and the duplicate check hold. The
  -- role is read again under it.
  SELECT l.layout INTO v_layout FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL FOR NO KEY UPDATE;
  IF NOT FOUND THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  v_role := public.clearlist_list_role(p_project, v_uid);
  IF v_role IS NULL THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_role NOT IN ('owner', 'editor') THEN
    RAISE EXCEPTION 'You can only view this list' USING ERRCODE = '42501', HINT = 'read_only';
  END IF;
  IF v_layout IS DISTINCT FROM 'project' THEN
    RAISE EXCEPTION 'clearlist_project: not a project' USING ERRCODE = '23514', HINT = 'not_a_project';
  END IF;

  IF p_list IS NOT NULL THEN
    SELECT COALESCE(l.layout, '') INTO v_target FROM public.grocery_lists l
    WHERE l.id = p_list AND l.deleted_at IS NULL AND public.clearlist_list_role(l.id, v_uid) IS NOT NULL;
  ELSE
    SELECT '' INTO v_target FROM public.recipes r
    WHERE r.id = p_recipe AND r.deleted_at IS NULL AND (r.author_id = v_uid OR r.is_public);
  END IF;
  IF v_target IS NULL THEN
    RAISE EXCEPTION 'You can''t link that' USING ERRCODE = '42501', HINT = 'target_unavailable';
  END IF;
  IF v_target IN ('group', 'project') THEN
    RAISE EXCEPTION 'clearlist_project: a project links to lists, trips and recipes' USING ERRCODE = '23514', HINT = 'not_linkable';
  END IF;

  SELECT k.id INTO v_id FROM public.project_links k
  WHERE k.project_id = p_project AND k.role = p_role AND (k.target_list_id = p_list OR k.target_recipe_id = p_recipe);
  IF FOUND THEN
    RETURN json_build_object('projectId', p_project, 'linkId', v_id, 'added', false);
  END IF;
  IF (SELECT count(*) FROM public.project_links k WHERE k.project_id = p_project) >= 50 THEN
    RAISE EXCEPTION 'clearlist_project: a project holds at most 50 links' USING ERRCODE = '23514', HINT = 'too_many';
  END IF;
  INSERT INTO public.project_links (project_id, role, target_list_id, target_recipe_id, created_by)
  VALUES (p_project, p_role, p_list, p_recipe, v_uid) RETURNING id INTO v_id;
  RETURN json_build_object('projectId', p_project, 'linkId', v_id, 'added', true);
END;
$$;

-- Removes a link. Editing the project is enough: someone else's private link must not be stuck there, and removing it
-- changes nothing for its target. It works after the project stopped being one. Returns {"projectId", "linkId",
-- "removed"}; removed is false when the project has no such link (removed meanwhile, or never its own).
CREATE OR REPLACE FUNCTION public.clearlist_project_remove_link(p_project uuid, p_link uuid) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_role text;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR p_link IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_role := public.clearlist_list_role(p_project, v_uid);
  IF v_role IS NULL OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  IF v_role NOT IN ('owner', 'editor') THEN
    RAISE EXCEPTION 'You can only view this list' USING ERRCODE = '42501', HINT = 'read_only';
  END IF;
  DELETE FROM public.project_links k WHERE k.id = p_link AND k.project_id = p_project;
  RETURN json_build_object('projectId', p_project, 'linkId', p_link, 'removed', FOUND);
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_project_links(uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_project_add_link(uuid, text, uuid, uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_project_remove_link(uuid, uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_project_links(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_project_add_link(uuid, text, uuid, uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_project_remove_link(uuid, uuid) TO authenticated;

-- ── A list keeps its admins when it becomes a project ───────────────────────

-- As in 20261219100000, except that a plain list made a project, or a project made a plain list, keeps its delegated
-- admins: neither has trip AI, which is why a change of layout drops them. Found by testing 'project' against that
-- file: turning a shared list into a project silently removed its admins.
CREATE OR REPLACE FUNCTION public.grocery_lists_release_trip_admins() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF NEW.parent_list_id IS NULL AND NEW.group_id IS NOT DISTINCT FROM OLD.group_id
     AND (NEW.layout IS NOT DISTINCT FROM OLD.layout
          OR (COALESCE(OLD.layout, 'project') = 'project' AND COALESCE(NEW.layout, 'project') = 'project'))
     AND (NEW.user_id = OLD.user_id
          OR current_setting('clearlist.owner_transfer', true) IS NOT DISTINCT FROM NEW.id::text) THEN
    RETURN NULL;
  END IF;
  DELETE FROM public.trip_admins a WHERE a.trip_id = NEW.id;
  DELETE FROM public.trip_ai_consents c WHERE c.trip_id = NEW.id AND c.mode = 'shared';
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.grocery_lists_release_trip_admins() FROM PUBLIC, anon, authenticated;

-- ── The account export ──────────────────────────────────────────────────────

-- One more section, project_links, the last one, so a cursor stays valid: the links the caller made, and those on projects
-- they own. A link someone else made comes without who made it and what it points to (it may be private to them). The
-- project columns come with lists. The function is edited where it stands, not written out again, so a section another
-- migration adds is kept whichever runs first; a missing anchor stops the migration.
--
-- Account deletion needs no step here: a project is handed over like any list (clearlist_handover_shared_items), the
-- links to lists and recipes that go with the account go too, and created_by becomes null.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_account_export(text, integer)'::regprocedure);
  v_anchor text := $a$    ['tick_reviews', 'public.clearlist_tick_reviews x', 'x.id::text', 'to_jsonb(x)', 'x.ticker_id = $1 OR x.reviewer_id = $1']];$a$;
BEGIN
  IF v_def LIKE '%public.project_links x%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_account_export has changed: add the project_links section by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, rtrim(v_anchor, '];') || $a$],
    ['project_links', 'public.project_links x', 'x.id::text',
     'to_jsonb(x) - CASE WHEN x.created_by = $1 THEN ''{}''::text[] ELSE ARRAY[''created_by'', ''target_list_id'', ''target_recipe_id''] END',
     'x.created_by = $1 OR x.project_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.user_id = $1)']];$a$);
END $$;
