-- What a person's own lists are for (docs/clearlist-v2/ARCHITECTURE.md A12, "Reading the lists themselves"; contract:
-- android/docs/API_CONTRACT.md §17.9). An optional setting, off until the person turns it on: Haiku reads a list's name and up
-- to 12 of its item names once and says, in a few general words, what the list is for. The words live on the phone.
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20261224100000_ai_gateway_ledger, 20261227100000_assistant_records and 20261219100100_item_rules_history.
--
-- Additive: no table and no column. The ledger and the consent record learn a third feature, 'lists', beside 'inbox' and
-- 'assistant'. Nothing new can spend anything when this is applied: it needs the flag 'purpose:lists' (absent, so off), limits
-- above 0 (all 0 here) and each person's own consent. No list, item or word is stored: only the ledger's counts and costs, and
-- when the person agreed. Those rows already go with the account and are already in its export (ai_tasks, ai_spend,
-- ai_consents).

ALTER TABLE public.clearlist_ai_tasks DROP CONSTRAINT clearlist_ai_tasks_feature_values;
ALTER TABLE public.clearlist_ai_tasks ADD CONSTRAINT clearlist_ai_tasks_feature_values CHECK (feature IN ('inbox', 'assistant', 'lists'));
ALTER TABLE public.clearlist_ai_spend DROP CONSTRAINT clearlist_ai_spend_feature_values;
ALTER TABLE public.clearlist_ai_spend ADD CONSTRAINT clearlist_ai_spend_feature_values CHECK (feature IN ('inbox', 'assistant', 'lists'));
ALTER TABLE public.clearlist_ai_feature_limits DROP CONSTRAINT clearlist_ai_feature_limits_feature_values;
ALTER TABLE public.clearlist_ai_feature_limits ADD CONSTRAINT clearlist_ai_feature_limits_feature_values CHECK (feature IN ('assistant', 'lists'));
ALTER TABLE public.clearlist_ai_consents DROP CONSTRAINT clearlist_ai_consents_feature_values;
ALTER TABLE public.clearlist_ai_consents ADD CONSTRAINT clearlist_ai_consents_feature_values CHECK (feature IN ('assistant', 'lists'));
INSERT INTO public.clearlist_ai_feature_limits (feature) VALUES ('lists');

-- clearlist_ai_reserve sends a known feature other than the inbox to clearlist_ai_reserve_feature. Edited where it stands, so a
-- change another migration made to it is kept. A missing anchor stops the migration.
DO $$
DECLARE
  v_def text := pg_get_functiondef('public.clearlist_ai_reserve(uuid, text, text, text)'::regprocedure);
  v_anchor text := $a$IF p_feature = 'assistant' THEN$a$;
BEGIN
  IF (length(v_def) - length(replace(v_def, v_anchor, ''))) <> length(v_anchor) THEN
    RAISE EXCEPTION 'clearlist_ai_reserve has changed: add the lists feature by hand';
  END IF;
  EXECUTE replace(v_def, v_anchor, $a$IF p_feature IN ('assistant', 'lists') THEN$a$);
END $$;

-- For the signed-in person (SECURITY INVOKER: row-level security decides what they see), what may be read of each of
-- p_lists, at most 20, in that order. Null for one that isn't theirs, was deleted, or that they archived, or that the server has never had
-- (it is only on their phone). {personal: true} for their own that nobody else can reach: the row here is a backup the phone may
-- be ahead of, so the phone's words are used. For a shared one {personal: false, name, type, items, unknown}: its name and the
-- names of the newest 12 items they added themselves. An item whose author was changed when somebody left (added_by
-- is empty) can't be told, so it is left out and `unknown` is true.
CREATE FUNCTION public.clearlist_lists_to_read(p_lists uuid[])
RETURNS jsonb
LANGUAGE plpgsql STABLE SET search_path = '' AS $$
DECLARE
  v_out jsonb;
BEGIN
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501', HINT = 'account_unavailable';
  END IF;
  IF p_lists IS NULL OR cardinality(p_lists) > 20 THEN
    RAISE EXCEPTION 'Invalid request' USING ERRCODE = '22023', HINT = 'invalid_request';
  END IF;
  SELECT COALESCE(jsonb_agg(CASE
    WHEN g.id IS NULL THEN NULL
    WHEN public.clearlist_list_personal(g.id) THEN jsonb_build_object('personal', true)
    ELSE jsonb_build_object('personal', false, 'name', g.name, 'type', g.list_type,
      'items', (SELECT COALESCE(jsonb_agg(i.name ORDER BY i.created_at DESC, i.id), '[]') FROM (
        SELECT x.id, x.name, x.created_at FROM public.list_items x
        WHERE x.list_id = g.id AND x.deleted_at IS NULL AND x.purged_at IS NULL AND x.user_id = (SELECT auth.uid()) AND x.added_by IS NOT NULL
        ORDER BY x.created_at DESC, x.id LIMIT 12) i),
      'unknown', EXISTS (SELECT 1 FROM public.list_items x WHERE x.list_id = g.id AND x.deleted_at IS NULL AND x.purged_at IS NULL AND x.added_by IS NULL))
    END ORDER BY a.n), '[]') INTO v_out
  FROM unnest(p_lists) WITH ORDINALITY AS a(id, n)
  LEFT JOIN public.grocery_lists g ON g.id = a.id AND g.deleted_at IS NULL AND NOT (g.is_archived AND g.user_id = (SELECT auth.uid()))
    AND public.clearlist_tree_role(g.id) IS NOT NULL;
  RETURN v_out;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_lists_to_read(uuid[]) FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_lists_to_read(uuid[]) TO authenticated;
