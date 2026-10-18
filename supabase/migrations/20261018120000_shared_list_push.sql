-- Push notifications for shared lists (owner request, 18 October 2026):
-- "Mum gave you Hoover and Bins", "James collected 5 items" / "…everything's
-- done", "James is at the shop", and "James on Cake: the gluten-free one".
-- Batching happens on the actor's device (it reports after a pause or when
-- the list is finished); the server decides what actually happened from the
-- list itself, so a client can't invent counts, and rate-limits each person,
-- list and kind. A member can mute one list.
--
-- Needs the step A helpers clearlist_user_active / clearlist_account_active.
-- Non-destructive: three new tables (no client access) and new functions.

-- ── Tables ──────────────────────────────────────────────────────────────────

-- APNs device tokens. A token belongs to whichever account registered it
-- last (a phone that switches account moves with it).
CREATE TABLE public.clearlist_push_devices (
  token text PRIMARY KEY CHECK (token ~ '^[0-9a-f]{64,200}$'),
  user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  environment text NOT NULL CHECK (environment IN ('production', 'sandbox')),
  updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX clearlist_push_devices_user ON public.clearlist_push_devices (user_id);

-- Missing row = both on.
CREATE TABLE public.clearlist_notification_prefs (
  user_id uuid PRIMARY KEY REFERENCES auth.users(id) ON DELETE CASCADE,
  items_given boolean NOT NULL DEFAULT true,
  items_collected boolean NOT NULL DEFAULT true,
  updated_at timestamptz NOT NULL DEFAULT now()
);

-- When each person last notified each list, per kind: the rate limit, and
-- where the next "collected" count starts.
CREATE TABLE public.clearlist_list_notifications (
  list_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
  actor_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
  kind text NOT NULL CHECK (kind IN ('collected', 'given', 'shopping', 'noted')),
  sent_at timestamptz NOT NULL DEFAULT now(),
  PRIMARY KEY (list_id, actor_id, kind)
);

DO $$ DECLARE tab text; BEGIN
  FOREACH tab IN ARRAY ARRAY['clearlist_push_devices', 'clearlist_notification_prefs', 'clearlist_list_notifications'] LOOP
    EXECUTE format('ALTER TABLE public.%I ENABLE ROW LEVEL SECURITY', tab);
    EXECUTE format('REVOKE ALL ON TABLE public.%I FROM PUBLIC, anon, authenticated', tab);
    EXECUTE format('GRANT SELECT, INSERT, UPDATE, DELETE ON TABLE public.%I TO service_role', tab);
    EXECUTE format('CREATE POLICY "clearlist: active account" ON public.%I AS RESTRICTIVE FOR ALL TO authenticated USING ((SELECT public.clearlist_account_active())) WITH CHECK ((SELECT public.clearlist_account_active()))', tab);
  END LOOP;
END $$;

-- Per member: no alerts from this list at all.
ALTER TABLE public.list_shares ADD COLUMN alerts_muted boolean NOT NULL DEFAULT false;

-- ── Devices and preferences (authenticated: the caller's own) ───────────────

CREATE FUNCTION public.clearlist_register_push_device(p_token text, p_environment text)
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_token IS NULL OR lower(p_token) !~ '^[0-9a-f]{64,200}$' OR p_environment IS NULL
     OR p_environment NOT IN ('production', 'sandbox') THEN
    RAISE EXCEPTION 'Invalid push device' USING ERRCODE = '22023';
  END IF;
  INSERT INTO public.clearlist_push_devices (token, user_id, environment)
  VALUES (lower(p_token), auth.uid(), p_environment)
  ON CONFLICT (token) DO UPDATE
    SET user_id = EXCLUDED.user_id, environment = EXCLUDED.environment, updated_at = now();
  -- At most 20 devices per account: the least recently seen go.
  DELETE FROM public.clearlist_push_devices WHERE token IN (
    SELECT d.token FROM public.clearlist_push_devices d WHERE d.user_id = auth.uid()
    ORDER BY d.updated_at DESC OFFSET 20);
END;
$$;

-- Sign-out: this device stops receiving the account's notifications.
CREATE FUNCTION public.clearlist_unregister_push_device(p_token text)
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_push_devices WHERE token = lower(p_token) AND user_id = auth.uid();
$$;

CREATE FUNCTION public.clearlist_notification_prefs()
RETURNS json
LANGUAGE plpgsql STABLE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_prefs record;
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  SELECT items_given, items_collected INTO v_prefs FROM public.clearlist_notification_prefs WHERE user_id = auth.uid();
  RETURN json_build_object('itemsGiven', COALESCE(v_prefs.items_given, true),
                           'itemsCollected', COALESCE(v_prefs.items_collected, true));
END;
$$;

CREATE FUNCTION public.clearlist_set_notification_prefs(p_items_given boolean, p_items_collected boolean)
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_items_given IS NULL OR p_items_collected IS NULL THEN
    RAISE EXCEPTION 'Invalid notification preferences' USING ERRCODE = '22023';
  END IF;
  INSERT INTO public.clearlist_notification_prefs (user_id, items_given, items_collected)
  VALUES (auth.uid(), p_items_given, p_items_collected)
  ON CONFLICT (user_id) DO UPDATE
    SET items_given = EXCLUDED.items_given, items_collected = EXCLUDED.items_collected, updated_at = now();
  RETURN json_build_object('itemsGiven', p_items_given, 'itemsCollected', p_items_collected);
END;
$$;

CREATE FUNCTION public.clearlist_set_list_muted(p_list uuid, p_muted boolean)
RETURNS boolean
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF p_list IS NULL OR p_muted IS NULL THEN
    RAISE EXCEPTION 'Invalid mute' USING ERRCODE = '22023';
  END IF;
  UPDATE public.list_shares SET alerts_muted = p_muted WHERE list_id = p_list AND user_id = auth.uid();
  RETURN FOUND;
END;
$$;

REVOKE ALL ON FUNCTION public.clearlist_register_push_device(text, text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_unregister_push_device(text) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_notification_prefs() FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_set_notification_prefs(boolean, boolean) FROM PUBLIC, anon, service_role;
REVOKE ALL ON FUNCTION public.clearlist_set_list_muted(uuid, boolean) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_register_push_device(text, text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_unregister_push_device(text) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_notification_prefs() TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_set_notification_prefs(boolean, boolean) TO authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_set_list_muted(uuid, boolean) TO authenticated;

-- ── Batches (service role: list-notify) ─────────────────────────────────────

-- What `p_actor` has to tell `p_list` about, and who hears it (never anyone
-- who muted the list, or a deleting account):
--   collected: the items they ticked since their last batch (server clock, and
--   last_modified_by proves who ticked them), to every other member who wants
--   shopping updates; all_done when nothing is left unticked.
--   shopping: "they're at the shop", to the same people, at most every 10 minutes.
--   given / noted: the listed items they gave to another member, or wrote a
--   note on that's someone else's, one batch per person who wants their items' news.
-- Records the batch before returning it, so a retry can't send it twice.
-- status: send | nothing | wait (retry_after seconds) | forbidden.
CREATE FUNCTION public.clearlist_prepare_list_notification(p_list uuid, p_actor uuid, p_kind text,
  p_items uuid[] DEFAULT '{}')
RETURNS json
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_list record;
  v_gap interval := CASE p_kind WHEN 'collected' THEN interval '60 seconds'
                                WHEN 'shopping' THEN interval '10 minutes' ELSE interval '30 seconds' END;
  v_last timestamptz;
  v_actor text;
  v_batches json;
BEGIN
  IF p_list IS NULL OR p_actor IS NULL OR p_kind IS NULL OR p_kind NOT IN ('collected', 'given', 'shopping', 'noted')
     OR p_items IS NULL OR cardinality(p_items) > 500 THEN
    RAISE EXCEPTION 'Invalid list notification' USING ERRCODE = '22023';
  END IF;
  SELECT l.id, l.name, l.emoji, l.list_type, l.user_id INTO v_list
  FROM public.grocery_lists l WHERE l.id = p_list AND l.deleted_at IS NULL;
  IF NOT FOUND OR NOT public.clearlist_user_active(p_actor) OR NOT (v_list.user_id = p_actor OR EXISTS (
      SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = p_actor AND s.role IN ('owner', 'editor'))) THEN
    RETURN json_build_object('status', 'forbidden');
  END IF;

  PERFORM pg_advisory_xact_lock(hashtextextended('list-notify:' || p_list || ':' || p_actor || ':' || p_kind, 0));
  SELECT n.sent_at INTO v_last FROM public.clearlist_list_notifications n
  WHERE n.list_id = p_list AND n.actor_id = p_actor AND n.kind = p_kind;
  IF v_last > now() - v_gap THEN
    RETURN json_build_object('status', 'wait',
      'retry_after', greatest(1, ceil(extract(epoch FROM v_last + v_gap - now())))::int);
  END IF;

  IF p_kind IN ('collected', 'shopping') THEN
    WITH ticked AS (
      SELECT li.name, li.updated_at FROM public.list_items li
      WHERE p_kind = 'collected' AND li.list_id = p_list AND li.deleted_at IS NULL AND li.is_checked
        AND li.last_modified_by = p_actor
        AND li.updated_at > COALESCE(v_last, now() - interval '12 hours')
    ), audience AS (
      SELECT d.token, d.environment FROM public.clearlist_push_devices d
      WHERE d.user_id <> p_actor
        AND (d.user_id = v_list.user_id OR d.user_id IN (SELECT s.user_id FROM public.list_shares s WHERE s.list_id = p_list))
        AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = d.user_id AND s.alerts_muted)
        AND public.clearlist_user_active(d.user_id)
        AND COALESCE((SELECT p.items_collected FROM public.clearlist_notification_prefs p WHERE p.user_id = d.user_id), true)
    )
    SELECT CASE WHEN p_kind = 'collected' AND count(*) = 0 THEN NULL ELSE json_build_array(json_build_object(
      'count', count(*),
      'names', COALESCE((array_agg(t.name ORDER BY t.updated_at))[1:3], '{}'),
      'note', NULL,
      'all_done', p_kind = 'collected' AND NOT EXISTS (SELECT 1 FROM public.list_items li
                              WHERE li.list_id = p_list AND li.deleted_at IS NULL AND NOT li.is_checked),
      'devices', COALESCE((SELECT json_agg(json_build_object('token', a.token, 'environment', a.environment)) FROM audience a), '[]'::json)))
    END INTO v_batches FROM ticked t;
  ELSE
    WITH theirs AS (
      SELECT li.assignee_id, li.name, li.notes, li.updated_at FROM public.list_items li
      WHERE li.list_id = p_list AND li.id = ANY(p_items) AND li.deleted_at IS NULL AND NOT li.is_checked
        AND li.assignee_id IS NOT NULL AND li.assignee_id <> p_actor AND li.last_modified_by = p_actor
        AND (p_kind = 'given' OR NULLIF(trim(li.notes), '') IS NOT NULL)
    ), per_person AS (
      SELECT t.assignee_id, count(*) AS n, (array_agg(t.name ORDER BY t.updated_at))[1:3] AS names,
        (array_agg(left(trim(t.notes), 120) ORDER BY t.updated_at))[1] AS note
      FROM theirs t GROUP BY t.assignee_id
    )
    SELECT json_agg(json_build_object(
      'count', pp.n, 'names', pp.names, 'all_done', false,
      'note', CASE WHEN p_kind = 'noted' THEN pp.note END,
      'devices', COALESCE((SELECT json_agg(json_build_object('token', d.token, 'environment', d.environment))
                           FROM public.clearlist_push_devices d WHERE d.user_id = pp.assignee_id), '[]'::json)))
    INTO v_batches FROM per_person pp
    WHERE public.clearlist_user_active(pp.assignee_id)
      AND NOT EXISTS (SELECT 1 FROM public.list_shares s WHERE s.list_id = p_list AND s.user_id = pp.assignee_id AND s.alerts_muted)
      AND COALESCE((SELECT p.items_given FROM public.clearlist_notification_prefs p WHERE p.user_id = pp.assignee_id), true);
  END IF;

  IF v_batches IS NULL THEN
    RETURN json_build_object('status', 'nothing');
  END IF;
  INSERT INTO public.clearlist_list_notifications (list_id, actor_id, kind) VALUES (p_list, p_actor, p_kind)
  ON CONFLICT (list_id, actor_id, kind) DO UPDATE SET sent_at = now();
  SELECT left(NULLIF(trim(p.display_name), ''), 60) INTO v_actor FROM public.clearlist_profiles p WHERE p.id = p_actor;
  RETURN json_build_object('status', 'send', 'actor', COALESCE(v_actor, 'Someone'),
    'list', json_build_object('name', v_list.name, 'emoji', v_list.emoji, 'type', v_list.list_type),
    'batches', v_batches);
END;
$$;

-- APNs said these tokens are gone.
CREATE FUNCTION public.clearlist_forget_push_devices(p_tokens text[])
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_push_devices WHERE token = ANY(p_tokens);
$$;

REVOKE ALL ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) FROM PUBLIC, anon, authenticated;
REVOKE ALL ON FUNCTION public.clearlist_forget_push_devices(text[]) FROM PUBLIC, anon, authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_prepare_list_notification(uuid, uuid, text, uuid[]) TO service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_forget_push_devices(text[]) TO service_role;
