-- A shared list somebody else renames is locked again (docs/clearlist-v2/AI_LISTS.md, A13; contract: android/docs/API_CONTRACT.md
-- §20.3). Opening a shared list to the AI was said of the list under the name it had. When another person gives it a new one, every
-- 'open' but their own goes back to nothing said, so the list is held as shared until each person opens it again.
--
-- NOT APPLIED to any database. A merged migration is never edited; a fix goes in a later one.
-- Needs 20270108100000_ai_lists.
--
-- Additive: one trigger, its function and one index. No client or wire changes: a phone reads its locks from lists_status, as before.
-- A lock is only ever taken back to the safe side, a 'private' one is never touched, and a rename is never refused.

CREATE FUNCTION public.clearlist_ai_list_renamed()
RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  -- Without a signed-in person (the service role) it counts as somebody else. As with any list that isn't open any more, it leaves
  -- the menu in the same step.
  WITH shut AS (
    DELETE FROM public.clearlist_ai_list_locks k WHERE k.list_id = NEW.id AND k.state = 'open' AND k.user_id IS DISTINCT FROM auth.uid()
    RETURNING k.user_id
  )
  DELETE FROM public.clearlist_ai_list_menu m USING shut s WHERE m.user_id = s.user_id AND m.list_id = NEW.id;
  RETURN NULL;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_ai_list_renamed() FROM PUBLIC, anon, authenticated, service_role;

CREATE INDEX clearlist_ai_list_locks_open ON public.clearlist_ai_list_locks (list_id) WHERE state = 'open';
CREATE TRIGGER grocery_lists_ai_renamed AFTER UPDATE OF name ON public.grocery_lists
  FOR EACH ROW WHEN (OLD.name IS DISTINCT FROM NEW.name) EXECUTE FUNCTION public.clearlist_ai_list_renamed();
