-- Collaboration extras (owner request, 18 October 2026): due dates on items,
-- and event details and "who's coming" on a list.
--
-- Step A (uses its account guards). Non-destructive: nullable columns, one
-- new table, new functions and policies. Older apps never send the new
-- columns and never read the new tables.

-- ── Due dates and event details (synced like the other columns) ─────────────

ALTER TABLE public.list_items ADD COLUMN due_at timestamptz;
ALTER TABLE public.grocery_lists
  ADD COLUMN event_at timestamptz,
  ADD COLUMN event_place text CONSTRAINT grocery_lists_event_place_length CHECK (char_length(event_place) <= 200);

-- ── Who's coming ────────────────────────────────────────────────────────────

CREATE TABLE public.list_rsvps (
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  status text NOT NULL CHECK (status IN ('going', 'maybe', 'not_going')),
  updated_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (list_id, user_id)
);

DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['list_rsvps'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
    -- Every member (and the owner) reads the list's rows.
    EXECUTE format('CREATE POLICY "%s: member read" ON public.%I FOR SELECT TO authenticated USING (public.is_list_owner(list_id, (SELECT auth.uid())) OR public.is_list_member(list_id, (SELECT auth.uid())))', tab, tab);
  END LOOP;
END $$;

-- RSVPs change only through clearlist_set_rsvp (below).
GRANT SELECT ON TABLE public.list_rsvps TO authenticated;

CREATE FUNCTION public.clearlist_set_rsvp(p_list uuid, p_status text)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_list IS NULL OR (p_status IS NOT NULL AND p_status NOT IN ('going', 'maybe', 'not_going')) THEN
    RAISE EXCEPTION 'Invalid reply' USING ERRCODE = '22023';
  END IF;
  IF NOT (public.is_list_owner(p_list, auth.uid()) OR public.is_list_member(p_list, auth.uid())) THEN
    RAISE EXCEPTION 'Not a member of this list' USING ERRCODE = '42501';
  END IF;
  IF p_status IS NULL THEN
    DELETE FROM public.list_rsvps WHERE list_id = p_list AND user_id = auth.uid();
  ELSE
    INSERT INTO public.list_rsvps (list_id, user_id, status) VALUES (p_list, auth.uid(), p_status)
    ON CONFLICT (list_id, user_id) DO UPDATE SET status = EXCLUDED.status, updated_at = now();
  END IF;
END;
$$;
REVOKE ALL ON FUNCTION public.clearlist_set_rsvp(uuid, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_set_rsvp(uuid, text) TO authenticated;

-- Leaving a list takes the leaver's reply with them.
CREATE FUNCTION public.list_shares_release_extras() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF EXISTS (SELECT 1 FROM public.grocery_lists l WHERE l.id = OLD.list_id) THEN
    DELETE FROM public.list_rsvps WHERE list_id = OLD.list_id AND user_id = OLD.user_id;
  END IF;
  RETURN OLD;
END;
$$;
REVOKE ALL ON FUNCTION public.list_shares_release_extras() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER list_shares_release_extras AFTER DELETE ON public.list_shares
  FOR EACH ROW EXECUTE FUNCTION public.list_shares_release_extras();
