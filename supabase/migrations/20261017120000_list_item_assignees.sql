-- Who's getting what (owner request, 17 October 2026). Any shared item can be
-- given to one person: a member of the list (assignee_id, named from their
-- profile) or someone without the app (assignee_name only, e.g. a child).
-- As in shared task apps, anyone who can edit the list can claim, assign or
-- unassign; the activity feed records who did.
--
-- Non-destructive: two nullable columns on list_items, one on list_activity,
-- a wider activity action check, two triggers. Older apps never send the new
-- columns and ignore the new feed actions.

ALTER TABLE public.list_items
  ADD COLUMN assignee_id uuid,
  ADD COLUMN assignee_name text CONSTRAINT list_items_assignee_name_length CHECK (char_length(assignee_name) <= 200);

-- An assignee with an account must be on the list; their name comes from
-- their profile, so a client can't label someone else. An id that isn't a
-- member is dropped (the name stays) rather than rejected, so a stale push
-- can't be refused forever. SECURITY DEFINER: members can't read each
-- other's profiles directly.
CREATE FUNCTION public.list_items_assignee() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_name text;
BEGIN
  IF TG_OP = 'UPDATE' AND NEW.assignee_id IS NOT DISTINCT FROM OLD.assignee_id
     AND NEW.assignee_name IS NOT DISTINCT FROM OLD.assignee_name THEN
    RETURN NEW;
  END IF;
  NEW.assignee_name := left(NULLIF(trim(NEW.assignee_name), ''), 200);
  IF NEW.assignee_id IS NOT NULL THEN
    IF EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = NEW.list_id AND s.user_id = NEW.assignee_id)
       OR EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = NEW.list_id AND l.user_id = NEW.assignee_id) THEN
      SELECT left(NULLIF(trim(p.display_name), ''), 200) INTO v_name
      FROM public.clearlist_profiles p WHERE p.id = NEW.assignee_id;
      NEW.assignee_name := COALESCE(v_name, NEW.assignee_name, 'Member');
    ELSE
      NEW.assignee_id := NULL;
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_assignee() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_assignee BEFORE INSERT OR UPDATE OF assignee_id, assignee_name ON public.list_items
  FOR EACH ROW EXECUTE FUNCTION public.list_items_assignee();

-- Leaving a list (or being removed, or deleting the account) hands that
-- person's items back to everyone. The update bumps updated_at, so every
-- member's next pull sees them unclaimed. Skipped while the list itself is
-- being deleted: its items go with it.
CREATE FUNCTION public.list_shares_release_assignments() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    UPDATE public.list_items SET assignee_id = NULL, assignee_name = NULL
    WHERE list_id = OLD.list_id AND assignee_id = OLD.user_id;
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_assignments() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_assignments AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_assignments();

-- Feed entries: "claimed 🍕 Pizza", "gave 🍕 Pizza to Sam", "unassigned 🍕 Pizza".
ALTER TABLE public.list_activity
  ADD COLUMN target_name text CONSTRAINT list_activity_target_name_length CHECK (char_length(target_name) <= 200);
ALTER TABLE public.list_activity DROP CONSTRAINT list_activity_action_check;
ALTER TABLE public.list_activity ADD CONSTRAINT list_activity_action_check CHECK (action = ANY (ARRAY[
  'added', 'checked', 'unchecked', 'deleted', 'joined', 'left', 'claimed', 'assigned', 'unassigned']));
