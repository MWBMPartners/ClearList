-- Shared free text is visible to every list member, so bound it server-side.
-- The app has no smaller limits (receipt item names are validated at 500;
-- display names at 60), so these are generous. NOT VALID: existing rows are
-- not rescanned, but every new or updated row is checked.
ALTER TABLE public.list_items
  ADD CONSTRAINT list_items_name_length CHECK (char_length(name) <= 1000) NOT VALID,
  ADD CONSTRAINT list_items_notes_length CHECK (char_length(notes) <= 10000) NOT VALID;
ALTER TABLE public.grocery_lists
  ADD CONSTRAINT grocery_lists_name_length CHECK (char_length(name) <= 1000) NOT VALID;
ALTER TABLE public.list_activity
  ADD CONSTRAINT list_activity_user_name_length CHECK (char_length(user_name) <= 200) NOT VALID,
  ADD CONSTRAINT list_activity_item_name_length CHECK (char_length(item_name) <= 1000) NOT VALID;
ALTER TABLE public.list_shares
  ADD CONSTRAINT list_shares_display_name_length CHECK (char_length(display_name) <= 200) NOT VALID;
-- accept_invite copies profile names into list_shares; keep the source within
-- the same bound so a long owner profile name cannot break joining.
ALTER TABLE public.clearlist_profiles
  ADD CONSTRAINT clearlist_profiles_display_name_length CHECK (char_length(display_name) <= 200) NOT VALID;

-- list_activity.user_name was client-supplied, so a member could post feed
-- entries under someone else's name. End-user inserts now take the author's
-- own profile name (what set_display_name maintains); service-role writes
-- (no JWT subject) keep their explicit value.
CREATE FUNCTION public.list_activity_author_name() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NOT NULL THEN
    NEW.user_name := COALESCE(
      (SELECT left(NULLIF(trim(p.display_name), ''), 60)
       FROM public.clearlist_profiles p WHERE p.id = NEW.user_id),
      'Someone');
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.list_activity_author_name() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_activity_author_name BEFORE INSERT ON public.list_activity
  FOR EACH ROW EXECUTE FUNCTION public.list_activity_author_name();
