-- Structured recipes and planned meals (ClearList V2 phase 6; docs/clearlist-v2/ARCHITECTURE.md A6; contract
-- android/docs/API_CONTRACT.md §16).
--
-- NOT APPLIED to any database. Needs 20261223100000_projects. It must be live before an app build that sends
-- list_items.meal or meal_shopping (PGRST204 otherwise): no row carries either until a person plans a meal.
--
-- A week's plan is a project of type meal_plan (A5) and a planned meal is one of its items: name, tick, assignee and
-- history as for any item. What an item lacks, and this adds, is two values:
-- - meal: the day, the slot, the servings and which of the project's links is its recipe. A link id, never a recipe's
--   id: every member reads the item, and only the link's own reader rule may say what it points to.
-- - meal_shopping: on a shopping list's item, what the plan put there, so that a changed plan can tell its own
--   untouched line from one a person edited.
-- Both are JSON the apps write and read (text, so the bytes stay the ones the apps compare), each one value that
-- merges whole. Older apps never send them, so their full rows and PATCHes leave them as stored.
--
-- A recipe is the author's. It is on the server only once its author puts it on a shared project. Its structured
-- document is in recipe_documents, closed to clients: public.recipes is readable by anyone while a recipe is public,
-- and the document can hold dietary notes. Reading goes through clearlist_read_recipe:
-- - the author reads everything;
-- - the members of a live project read it once the author shares it there (project_links.recipe_share), for as long as
--   the link stands and both are on the project. Linking alone still shares nothing;
-- - a person's own dietary and allergen notes ("from": "person") are left out, and the reply says that some were,
--   unless the author shared them too. What the recipe's source states ("from": "source") is part of the recipe.
--
-- Step A. Non-destructive and re-runnable: three nullable columns, one table, four RPCs, one helper, one trigger
-- replaced, three functions edited where they stand. No row changes.

-- ── Meals on items ──────────────────────────────────────────────────────────

ALTER TABLE public.list_items
  ADD COLUMN IF NOT EXISTS meal text
    CONSTRAINT list_items_meal_size CHECK (char_length(meal) BETWEEN 1 AND 1000),
  ADD COLUMN IF NOT EXISTS meal_shopping text
    CONSTRAINT list_items_meal_shopping_size CHECK (char_length(meal_shopping) BETWEEN 1 AND 10000);

-- The 30-day scrub empties them too (clearlist_scrub_items, 20261219100100). Edited where it stands.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_scrub_items(uuid[])'::regprocedure);
  v_anchor text := 'link_price_key = NULL,';
BEGIN
  IF v_def LIKE '%meal_shopping = NULL%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_scrub_items has changed: add meal and meal_shopping by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, v_anchor || ' meal = NULL, meal_shopping = NULL,');
END $$;

-- ── The document ────────────────────────────────────────────────────────────

CREATE TABLE IF NOT EXISTS public.recipe_documents (
  recipe_id uuid PRIMARY KEY REFERENCES public.recipes(id) ON DELETE CASCADE,
  -- RecipeDocument's canonical JSON, byte for byte as the author's app wrote it.
  document text NOT NULL CONSTRAINT recipe_documents_size CHECK (octet_length(document) BETWEEN 2 AND 1000000),
  revision integer NOT NULL DEFAULT 1 CONSTRAINT recipe_documents_revision_positive CHECK (revision >= 1),
  updated_at timestamptz NOT NULL DEFAULT now()
);
-- No client access: the RPCs below are the only way in. Not published to realtime.
ALTER TABLE public.recipe_documents ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON TABLE public.recipe_documents FROM PUBLIC, anon, authenticated, service_role;
GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.recipe_documents TO service_role;
DROP POLICY IF EXISTS "clearlist: active account" ON public.recipe_documents;
CREATE POLICY "clearlist: active account" ON public.recipe_documents AS RESTRICTIVE FOR ALL TO authenticated
  USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()));

-- What the recipe's author lets this project's members read. Null: nothing (the link shows as private to them).
ALTER TABLE public.project_links
  ADD COLUMN IF NOT EXISTS recipe_share text
    CONSTRAINT project_links_recipe_share_check CHECK (recipe_share IS NULL OR (recipe_share IN ('recipe', 'with_dietary') AND target_recipe_id IS NOT NULL));

-- As in 20261223100000, plus a share given or taken back: members' links change then too.
DROP TRIGGER IF EXISTS project_links_touch ON public.project_links;
CREATE TRIGGER project_links_touch AFTER INSERT OR DELETE OR UPDATE OF recipe_share ON public.project_links
  FOR EACH ROW EXECUTE FUNCTION public.project_links_touch();

-- What p_user may read of p_recipe: 'author'; 'with_dietary' or 'recipe', shared with them through a live project that
-- both they and the author are on; 'recipe' while it is public; else null. Internal.
CREATE OR REPLACE FUNCTION public.clearlist_recipe_access(p_recipe uuid, p_user uuid) RETURNS text
LANGUAGE sql STABLE SECURITY DEFINER SET search_path = '' AS $$
  SELECT CASE
    WHEN r.author_id = p_user THEN 'author'
    WHEN r.deleted_at IS NULL THEN COALESCE(
      (SELECT max(k.recipe_share) FROM public.project_links k
       JOIN public.grocery_lists l ON l.id = k.project_id AND l.deleted_at IS NULL
       WHERE k.target_recipe_id = r.id AND k.recipe_share IS NOT NULL
         AND public.clearlist_list_role(l.id, p_user) IS NOT NULL AND public.clearlist_list_role(l.id, r.author_id) IS NOT NULL),
      CASE WHEN r.is_public THEN 'recipe' END) END
  FROM public.recipes r WHERE r.id = p_recipe AND p_user IS NOT NULL;
$$;
REVOKE ALL ON FUNCTION public.clearlist_recipe_access(uuid, uuid) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_recipe_access(uuid, uuid) TO service_role;

-- clearlist_project_links answers 'open' for a recipe shared with the reader. The rest of it, and its reply's shape, are
-- as in 20261223100000. clearlist_project_add_link is unchanged: only the author can link a recipe that isn't public, so
-- being shown one is no way to pass it on.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_project_links(uuid)'::regprocedure);
  v_anchor text := 'SELECT r.author_id = v_uid OR (r.is_public AND r.deleted_at IS NULL),';
BEGIN
  IF v_def LIKE '%clearlist_recipe_access%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_project_links has changed: use clearlist_recipe_access in it by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, 'SELECT public.clearlist_recipe_access(r.id, v_uid) IS NOT NULL,');
END $$;

-- ── RPCs ────────────────────────────────────────────────────────────────────

-- Common refusals: 42501 account_unavailable (no session, or an account being deleted); 22023 invalid_request; 42501
-- target_unavailable (deleted, not the caller's to open, or no such id: one answer). No message or log holds any of a
-- recipe's text.

-- Stores the caller's own recipe. p_revision is the revision this device last saw (0: none). Returns {"recipeId",
-- "status", "revision"}: status is
--   saved     stored, or already stored as these exact bytes (so a retry is safe);
--   conflict  another device saved since, or deleted it (revision 0): nothing is stored. Read it, then save again.
-- Further refusals: 42501 rate_limited (120 changes an hour); 23514 too_many (500 recipes, or 20 MB in all).
CREATE OR REPLACE FUNCTION public.clearlist_save_recipe(p_recipe uuid, p_document text, p_revision integer DEFAULT 0) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_doc jsonb;
  v_title text;
  v_author uuid;
  v_deleted timestamptz;
  v_stored public.recipe_documents%ROWTYPE;
  v_count integer;
  v_bytes bigint;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_recipe IS NULL OR p_document IS NULL OR p_revision IS NULL OR p_revision < 0 OR octet_length(p_document) > 1000000 THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  BEGIN
    v_doc := p_document::jsonb;
  EXCEPTION WHEN data_exception OR program_limit_exceeded THEN
    v_doc := NULL;
  END;
  -- Version 1 only: in a later one the dietary notes could be somewhere this function doesn't look.
  IF v_doc IS NULL OR jsonb_typeof(v_doc) <> 'object' OR v_doc->'version' IS DISTINCT FROM '1'::jsonb
     OR jsonb_typeof(v_doc->'title') IS DISTINCT FROM 'string'
     OR jsonb_typeof(v_doc->'ingredients') IS DISTINCT FROM 'array' OR jsonb_typeof(v_doc->'steps') IS DISTINCT FROM 'array'
     OR COALESCE(jsonb_typeof(v_doc->'dietary'), 'array') <> 'array' THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_title := btrim(v_doc->>'title');
  IF char_length(v_title) NOT BETWEEN 1 AND 300
     OR EXISTS (SELECT 1 FROM jsonb_array_elements(COALESCE(v_doc->'dietary', '[]'::jsonb)) d
                WHERE jsonb_typeof(d) <> 'object' OR jsonb_typeof(d->'text') IS DISTINCT FROM 'string'
                   OR COALESCE(d->>'from', '') NOT IN ('source', 'person')) THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;

  -- One account's saves queue here, so the revision, the limits and the insert hold.
  PERFORM pg_advisory_xact_lock(hashtextextended('recipe-save:' || v_uid::text, 0));
  SELECT r.author_id, r.deleted_at INTO v_author, v_deleted FROM public.recipes r WHERE r.id = p_recipe;
  IF FOUND AND (v_author <> v_uid OR v_deleted IS NOT NULL) THEN
    RAISE EXCEPTION 'You can''t open that recipe' USING ERRCODE = '42501', HINT = 'target_unavailable';
  END IF;
  SELECT * INTO v_stored FROM public.recipe_documents d WHERE d.recipe_id = p_recipe;
  IF v_stored.document = p_document THEN
    RETURN json_build_object('recipeId', p_recipe, 'status', 'saved', 'revision', v_stored.revision);
  END IF;
  IF COALESCE(v_stored.revision, 0) <> p_revision THEN
    RETURN json_build_object('recipeId', p_recipe, 'status', 'conflict', 'revision', COALESCE(v_stored.revision, 0));
  END IF;

  IF (SELECT count(*) FROM public.clearlist_api_usage a
      WHERE a.user_id = v_uid AND a.endpoint = 'recipe-save' AND a.called_at > now() - interval '1 hour') >= 120 THEN
    RAISE EXCEPTION 'rate_limited' USING ERRCODE = '42501', HINT = 'rate_limited';
  END IF;
  SELECT count(*), COALESCE(sum(octet_length(d.document)), 0) INTO v_count, v_bytes
  FROM public.recipe_documents d JOIN public.recipes r ON r.id = d.recipe_id
  WHERE r.author_id = v_uid AND d.recipe_id <> p_recipe;
  IF v_count >= 500 OR v_bytes + octet_length(p_document) > 20971520 THEN
    RAISE EXCEPTION 'clearlist_recipe: an account keeps at most 500 recipes and 20 MB' USING ERRCODE = '23514', HINT = 'too_many';
  END IF;
  INSERT INTO public.clearlist_api_usage (user_id, endpoint, success) VALUES (v_uid, 'recipe-save', true);
  -- The row project_links points to: its title is what a link shows. Never public.
  INSERT INTO public.recipes (id, author_id, title) VALUES (p_recipe, v_uid, v_title)
  ON CONFLICT (id) DO UPDATE SET title = EXCLUDED.title WHERE recipes.author_id = v_uid;
  -- Another account made this id since the check above (the lock is per account): nothing is stored.
  IF NOT FOUND THEN
    RAISE EXCEPTION 'You can''t open that recipe' USING ERRCODE = '42501', HINT = 'target_unavailable';
  END IF;
  INSERT INTO public.recipe_documents (recipe_id, document) VALUES (p_recipe, p_document)
  ON CONFLICT (recipe_id) DO UPDATE SET document = EXCLUDED.document, revision = recipe_documents.revision + 1, updated_at = now()
  RETURNING revision INTO v_stored.revision;
  RETURN json_build_object('recipeId', p_recipe, 'status', 'saved', 'revision', v_stored.revision);
END;
$$;

-- One recipe as the caller may read it: {"recipeId", "revision", "mine", "document", "dietaryWithheld"}. document is null,
-- and revision 0, for a recipe with no structured document. dietaryWithheld: the author has notes of their own that they
-- didn't share here. The app must say so and never read the recipe as having none.
CREATE OR REPLACE FUNCTION public.clearlist_read_recipe(p_recipe uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_access text;
  v_document text;
  v_revision integer;
  v_doc jsonb;
  v_withheld boolean := false;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_recipe IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  v_access := public.clearlist_recipe_access(p_recipe, v_uid);
  IF v_access IS NULL OR EXISTS (SELECT 1 FROM public.recipes r WHERE r.id = p_recipe AND r.deleted_at IS NOT NULL) THEN
    RAISE EXCEPTION 'You can''t open that recipe' USING ERRCODE = '42501', HINT = 'target_unavailable';
  END IF;
  SELECT d.document, d.revision INTO v_document, v_revision FROM public.recipe_documents d WHERE d.recipe_id = p_recipe;
  IF v_access = 'recipe' AND v_document IS NOT NULL THEN
    v_doc := v_document::jsonb;
    v_withheld := EXISTS (SELECT 1 FROM jsonb_array_elements(COALESCE(v_doc->'dietary', '[]'::jsonb)) d WHERE d->>'from' IS DISTINCT FROM 'source');
    IF v_withheld THEN
      v_document := jsonb_set(v_doc, '{dietary}', COALESCE((
        SELECT jsonb_agg(d.value ORDER BY d.ordinality) FROM jsonb_array_elements(v_doc->'dietary') WITH ORDINALITY d
        WHERE d.value->>'from' = 'source'), '[]'::jsonb))::text;
    END IF;
  END IF;
  RETURN json_build_object('recipeId', p_recipe, 'revision', COALESCE(v_revision, 0), 'mine', v_access = 'author',
    'document', v_document, 'dietaryWithheld', v_withheld);
END;
$$;

-- What the members of p_project may read of the caller's own recipe, linked there by p_link: 'none', 'recipe', or
-- 'with_dietary' (their own dietary notes too). It holds for every link of that recipe on that project. Returns
-- {"projectId", "linkId", "share"}. The author can take it back after leaving the project. Further refusals: 42501
-- forbidden (sharing without being on the live project; no such link; or someone else's recipe: one answer).
CREATE OR REPLACE FUNCTION public.clearlist_share_recipe(p_project uuid, p_link uuid, p_share text) RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
  v_recipe uuid;
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL OR p_link IS NULL OR p_share IS NULL OR p_share NOT IN ('none', 'recipe', 'with_dietary') THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT r.id INTO v_recipe FROM public.project_links k JOIN public.recipes r ON r.id = k.target_recipe_id
  WHERE k.id = p_link AND k.project_id = p_project AND r.author_id = v_uid AND r.deleted_at IS NULL;
  IF v_recipe IS NULL OR (p_share <> 'none' AND (public.clearlist_list_role(p_project, v_uid) IS NULL
      OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL))) THEN
    RAISE EXCEPTION 'You can''t share that recipe here' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  UPDATE public.project_links k SET recipe_share = NULLIF(p_share, 'none')
  WHERE k.project_id = p_project AND k.target_recipe_id = v_recipe AND k.recipe_share IS DISTINCT FROM NULLIF(p_share, 'none');
  RETURN json_build_object('projectId', p_project, 'linkId', p_link, 'share', p_share);
END;
$$;

-- The recipes linked to p_project that the caller can open, oldest link first: {"projectId", "recipes": [{"linkId",
-- "recipeId", "name", "revision", "mine", "share"}]}. share is set on the caller's own only. A meal names a linkId; one
-- that isn't here is private or gone, and the meal shows its item's own name. Further refusal: 42501 forbidden (not on the
-- live project, or no such project).
CREATE OR REPLACE FUNCTION public.clearlist_project_recipes(p_project uuid) RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_uid uuid := auth.uid();
BEGIN
  IF v_uid IS NULL OR NOT public.clearlist_user_active(v_uid) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_project IS NULL THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  IF public.clearlist_list_role(p_project, v_uid) IS NULL
     OR NOT EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = p_project AND l.deleted_at IS NULL) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501', HINT = 'forbidden';
  END IF;
  RETURN json_build_object('projectId', p_project, 'recipes', COALESCE((
    SELECT json_agg(json_build_object('linkId', k.id, 'recipeId', r.id, 'name', r.title, 'revision', COALESCE(d.revision, 0),
        'mine', r.author_id = v_uid, 'share', CASE WHEN r.author_id = v_uid THEN COALESCE(k.recipe_share, 'none') END)
        ORDER BY k.created_at, k.id)
    FROM public.project_links k JOIN public.recipes r ON r.id = k.target_recipe_id AND r.deleted_at IS NULL
    LEFT JOIN public.recipe_documents d ON d.recipe_id = r.id
    WHERE k.project_id = p_project AND public.clearlist_recipe_access(r.id, v_uid) IS NOT NULL), '[]'::json));
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_save_recipe(uuid, text, integer) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_read_recipe(uuid) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_share_recipe(uuid, uuid, text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_project_recipes(uuid) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_save_recipe(uuid, text, integer) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_read_recipe(uuid) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_share_recipe(uuid, uuid, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_project_recipes(uuid) TO authenticated;
-- Deleting: the author's own DELETE on public.recipes ("recipes: author delete") takes the document and the links with
-- it, and the links' trigger tells each project.

-- ── The account export ──────────────────────────────────────────────────────

-- One more section, recipe_documents (the caller's own, whole), after project_links; and someone else's link on the
-- caller's project comes without recipe_share, which is its author's choice. meal and meal_shopping come with items.
-- Account deletion needs no step here: a recipe goes with its author, and its document and links with it.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_account_export(text, integer)'::regprocedure);
  v_kept text := $a$ARRAY[''created_by'', ''target_list_id'', ''target_recipe_id'']$a$;
  v_anchor text := $a$     'x.created_by = $1 OR x.project_id IN (SELECT l.id FROM public.grocery_lists l WHERE l.user_id = $1)']$a$;
BEGIN
  IF v_def LIKE '%public.recipe_documents x%' THEN
    RETURN;
  END IF;
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor)
     OR (length(v_def) - length(replace(v_def, v_kept, ''))) <> length(v_kept) THEN
    RAISE EXCEPTION 'clearlist_account_export has changed: add the recipe_documents section by hand';
  END IF;
  v_def := replace(v_def, v_kept, $a$ARRAY[''created_by'', ''target_list_id'', ''target_recipe_id'', ''recipe_share'']$a$);
  EXECUTE replace(v_def, v_anchor, v_anchor || $a$,
    ['recipe_documents', 'public.recipe_documents x', 'x.recipe_id::text', 'to_jsonb(x)',
     'x.recipe_id IN (SELECT r.id FROM public.recipes r WHERE r.author_id = $1)']$a$);
END $$;
