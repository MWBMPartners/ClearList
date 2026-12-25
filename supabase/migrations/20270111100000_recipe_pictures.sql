-- Reading a recipe from its pictures (docs/clearlist-v2/ARCHITECTURE.md A6; contract: android/docs/API_CONTRACT.md §21). The
-- recipe page sends up to 6 pictures of one recipe, and Haiku copies it into the editor for the person to check. The pictures
-- and the answer are held for the request alone.
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20270107100000_list_about.
--
-- Additive: no table and no column. The ledger and the consent record learn a fourth feature, 'recipes'. Nothing new can spend
-- anything when this is applied: it needs the flag 'purpose:recipes' (absent, so off), limits above 0 (all 0 here) and each
-- person's own consent. Only counts, costs and when the person agreed are kept: those rows already go with the account and are
-- already in its export (ai_tasks, ai_spend, ai_consents).

ALTER TABLE public.clearlist_ai_tasks DROP CONSTRAINT clearlist_ai_tasks_feature_values,
  ADD CONSTRAINT clearlist_ai_tasks_feature_values CHECK (feature IN ('inbox', 'assistant', 'lists', 'recipes'));
ALTER TABLE public.clearlist_ai_spend DROP CONSTRAINT clearlist_ai_spend_feature_values,
  ADD CONSTRAINT clearlist_ai_spend_feature_values CHECK (feature IN ('inbox', 'assistant', 'lists', 'recipes'));
ALTER TABLE public.clearlist_ai_feature_limits DROP CONSTRAINT clearlist_ai_feature_limits_feature_values,
  ADD CONSTRAINT clearlist_ai_feature_limits_feature_values CHECK (feature IN ('assistant', 'lists', 'recipes'));
ALTER TABLE public.clearlist_ai_consents DROP CONSTRAINT clearlist_ai_consents_feature_values,
  ADD CONSTRAINT clearlist_ai_consents_feature_values CHECK (feature IN ('assistant', 'lists', 'recipes'));
INSERT INTO public.clearlist_ai_feature_limits (feature) VALUES ('recipes');

-- clearlist_ai_reserve sends a known feature other than the inbox to clearlist_ai_reserve_feature. Edited where it stands, so a
-- change another migration made to it is kept. A missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_ai_reserve(uuid, text, text, text)'::regprocedure);
  v_anchor text := $a$IF p_feature IN ('assistant', 'lists') THEN$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_ai_reserve has changed: add the recipes feature by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, $a$IF p_feature IN ('assistant', 'lists', 'recipes') THEN$a$);
END $$;
