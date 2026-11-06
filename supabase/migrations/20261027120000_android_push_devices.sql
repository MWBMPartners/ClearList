-- Android push (owner request, 27 October 2026: an Android app sharing lists
-- with iPhones). Devices now say which push service reaches them: 'apns'
-- (iPhone, Apple's hex device tokens) or 'fcm' (Android, Firebase Cloud
-- Messaging registration tokens). FCM tokens are case-sensitive and use
-- [A-Za-z0-9_:-], so they are kept exactly as given; APNs tokens are still
-- lowercased. list-notify sends each batch device through its own service.
--
-- Needs 20261018120000_shared_list_push. Non-destructive: existing rows become
-- 'apns'; the iPhone app's two-argument register call keeps working through
-- the new p_platform default.

ALTER TABLE public.clearlist_push_devices
  ADD COLUMN platform text NOT NULL DEFAULT 'apns' CHECK (platform IN ('apns', 'fcm'));
ALTER TABLE public.clearlist_push_devices DROP CONSTRAINT clearlist_push_devices_token_check;
ALTER TABLE public.clearlist_push_devices ADD CONSTRAINT clearlist_push_devices_token_check CHECK (
  (platform = 'apns' AND token ~ '^[0-9a-f]{64,200}$')
  OR (platform = 'fcm' AND token ~ '^[A-Za-z0-9_:-]{32,}$' AND length(token) <= 1024));

-- Same name and first two arguments, so PostgREST resolves the iPhone app's
-- { p_token, p_environment } call here; Android adds p_platform: 'fcm'.
DROP FUNCTION public.clearlist_register_push_device(text, text);
CREATE FUNCTION public.clearlist_register_push_device(p_token text, p_environment text, p_platform text DEFAULT 'apns')
RETURNS void
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_token text := CASE WHEN p_platform = 'apns' THEN lower(p_token) ELSE p_token END;
BEGIN
  IF auth.uid() IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED' USING ERRCODE = '42501';
  END IF;
  IF NOT public.clearlist_account_active() THEN
    RAISE EXCEPTION 'Account unavailable' USING ERRCODE = '42501';
  END IF;
  IF v_token IS NULL OR p_environment IS NULL OR p_environment NOT IN ('production', 'sandbox')
     OR p_platform IS NULL OR NOT (
       (p_platform = 'apns' AND v_token ~ '^[0-9a-f]{64,200}$')
       OR (p_platform = 'fcm' AND v_token ~ '^[A-Za-z0-9_:-]{32,}$' AND length(v_token) <= 1024)) THEN
    RAISE EXCEPTION 'Invalid push device' USING ERRCODE = '22023';
  END IF;
  INSERT INTO public.clearlist_push_devices (token, user_id, environment, platform)
  VALUES (v_token, auth.uid(), p_environment, p_platform)
  ON CONFLICT (token) DO UPDATE
    SET user_id = EXCLUDED.user_id, environment = EXCLUDED.environment, platform = EXCLUDED.platform, updated_at = now();
  -- At most 20 devices per account: the least recently seen go.
  DELETE FROM public.clearlist_push_devices WHERE token IN (
    SELECT d.token FROM public.clearlist_push_devices d WHERE d.user_id = auth.uid()
    ORDER BY d.updated_at DESC OFFSET 20);
END;
$$;

-- Sign-out: an FCM token matches exactly, an APNs token in any case.
CREATE OR REPLACE FUNCTION public.clearlist_unregister_push_device(p_token text)
RETURNS void
LANGUAGE sql SECURITY DEFINER SET search_path = '' AS $$
  DELETE FROM public.clearlist_push_devices
  WHERE user_id = auth.uid()
    AND ((platform = 'apns' AND token = lower(p_token)) OR (platform = 'fcm' AND token = p_token));
$$;

REVOKE ALL ON FUNCTION public.clearlist_register_push_device(text, text, text) FROM PUBLIC, anon, service_role;
GRANT EXECUTE ON FUNCTION public.clearlist_register_push_device(text, text, text) TO authenticated;

-- As in 20261018120000, with each batch device's platform.
CREATE OR REPLACE FUNCTION public.clearlist_prepare_list_notification(p_list uuid, p_actor uuid, p_kind text,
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
      SELECT d.token, d.environment, d.platform FROM public.clearlist_push_devices d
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
      'devices', COALESCE((SELECT json_agg(json_build_object('token', a.token, 'environment', a.environment, 'platform', a.platform))
                           FROM audience a), '[]'::json)))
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
      'devices', COALESCE((SELECT json_agg(json_build_object('token', d.token, 'environment', d.environment, 'platform', d.platform))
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
