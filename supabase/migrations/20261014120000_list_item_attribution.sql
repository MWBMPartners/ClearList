-- Shared lists show "Added 2 min ago by Sam" under each item, from
-- list_items.added_by. The app sends the adder's name, but like
-- list_activity.user_name (20260927100200) a client-supplied name could be
-- anyone's: end-user inserts now take the inserting user's own profile name
-- (what set_display_name maintains), falling back to the sent value only when
-- that profile has none, and end users can never change it afterwards.
-- Service-role writes (no JWT subject) keep their explicit value.
CREATE FUNCTION public.list_items_added_by() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NOT NULL THEN
    IF TG_OP = 'UPDATE' THEN
      NEW.added_by := OLD.added_by;
    ELSE
      NEW.added_by := left(COALESCE(
        (SELECT NULLIF(trim(p.display_name), '')
         FROM public.clearlist_profiles p WHERE p.id = auth.uid()),
        NULLIF(trim(NEW.added_by), '')), 200);
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_items_added_by() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_items_added_by BEFORE INSERT OR UPDATE ON public.list_items
  FOR EACH ROW EXECUTE FUNCTION public.list_items_added_by();

-- Live items written before this attribute to the profile of the user who
-- inserted them. The UPDATE bumps updated_at, so delta pulls deliver the
-- names. Rows outside the text bounds of 20260927100200 are skipped: its
-- NOT VALID checks would reject the whole statement.
UPDATE public.list_items li
SET added_by = left(trim(p.display_name), 200)
FROM public.clearlist_profiles p
WHERE li.added_by IS NULL AND li.deleted_at IS NULL AND p.id = li.user_id
  AND NULLIF(trim(p.display_name), '') IS NOT NULL
  AND char_length(li.name) <= 1000 AND COALESCE(char_length(li.notes), 0) <= 10000;
