-- Shared AI drafts deliberately live outside list_items: old clients see only accepted plans.
CREATE TABLE public.trip_admins (
 trip_id uuid NOT NULL REFERENCES public.grocery_lists(id) ON DELETE CASCADE,
 user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
 PRIMARY KEY(trip_id,user_id)
);
CREATE TABLE public.trip_ai_runs (
 id uuid PRIMARY KEY DEFAULT gen_random_uuid(), trip_id uuid NOT NULL,
 user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
 status text NOT NULL DEFAULT 'questions', always_allow boolean NOT NULL DEFAULT false,
 consent_until timestamptz NOT NULL DEFAULT now()+interval '30 minutes',
 scope jsonb NOT NULL DEFAULT '{"listIds":[],"days":[]}', snapshot jsonb,
 error text, created_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX trip_ai_runs_trip ON public.trip_ai_runs(trip_id,created_at DESC);
CREATE TABLE public.trip_ai_suggestions (
 id uuid PRIMARY KEY, trip_id uuid NOT NULL, run_id uuid NOT NULL REFERENCES public.trip_ai_runs(id) ON DELETE CASCADE,
 revision integer NOT NULL DEFAULT 1, status text NOT NULL DEFAULT 'suggested', poll_open boolean NOT NULL DEFAULT false,
 data jsonb NOT NULL, accepted_item_id uuid, snapshot_hash text NOT NULL,
 CONSTRAINT trip_ai_status CHECK(status IN ('suggested','accepted','discarded','superseded'))
);
CREATE INDEX trip_ai_suggestions_trip ON public.trip_ai_suggestions(trip_id);
CREATE TABLE public.trip_ai_votes (
 suggestion_id uuid NOT NULL REFERENCES public.trip_ai_suggestions(id) ON DELETE CASCADE,
 user_id uuid NOT NULL REFERENCES auth.users(id) ON DELETE CASCADE,
 revision integer NOT NULL, value text CHECK(value IN ('yes','no')), PRIMARY KEY(suggestion_id,user_id)
);
ALTER TABLE public.trip_admins ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.trip_ai_runs ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.trip_ai_suggestions ENABLE ROW LEVEL SECURITY;
ALTER TABLE public.trip_ai_votes ENABLE ROW LEVEL SECURITY;
REVOKE ALL ON public.trip_admins,public.trip_ai_runs,public.trip_ai_suggestions,public.trip_ai_votes FROM PUBLIC,anon,authenticated;
GRANT ALL ON public.trip_admins,public.trip_ai_runs,public.trip_ai_suggestions,public.trip_ai_votes TO service_role;

CREATE FUNCTION public.clearlist_trip_ai_lock() RETURNS trigger LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
DECLARE t uuid;
BEGIN
 IF TG_TABLE_NAME='list_items' THEN
  SELECT coalesce(root_list_id,id) INTO t FROM grocery_lists WHERE id=CASE WHEN TG_OP='DELETE' THEN OLD.list_id ELSE NEW.list_id END;
 ELSE t:=CASE WHEN TG_OP='DELETE' THEN coalesce(OLD.root_list_id,OLD.id) ELSE coalesce(NEW.root_list_id,NEW.id) END;
 END IF;
 IF t IS NOT NULL THEN PERFORM pg_advisory_xact_lock(hashtextextended(t::text,716)); END IF;
 IF TG_OP='DELETE' THEN RETURN OLD; END IF; RETURN NEW;
END $$;
CREATE TRIGGER aa_trip_ai_lock BEFORE INSERT OR UPDATE OR DELETE ON public.list_items FOR EACH ROW EXECUTE FUNCTION public.clearlist_trip_ai_lock();
CREATE TRIGGER aa_trip_ai_lock BEFORE INSERT OR UPDATE OR DELETE ON public.grocery_lists FOR EACH ROW EXECUTE FUNCTION public.clearlist_trip_ai_lock();

CREATE FUNCTION public.clearlist_trip_ai_snapshot(p_trip uuid) RETURNS jsonb LANGUAGE sql STABLE SECURITY DEFINER SET search_path=public,pg_temp AS $$
 SELECT jsonb_build_object('nodes',coalesce((SELECT jsonb_agg(jsonb_build_object(
 'id',id,'parentId',parent_list_id,'name',name,
 'startDate',(event_at AT TIME ZONE coalesce(place_tz,'UTC'))::date,
 'endDate',(coalesce(event_end_at,event_at) AT TIME ZONE coalesce(place_tz,'UTC'))::date,
 'zone',coalesce(place_tz,'UTC'),'place',CASE WHEN place_lat IS NULL THEN NULL ELSE jsonb_build_object('name',place_name,'address',place_address,'lat',place_lat,'lng',place_lng,'tz',coalesce(place_tz,'UTC')) END) ORDER BY id)
 FROM grocery_lists WHERE (id=p_trip OR root_list_id=p_trip) AND deleted_at IS NULL),'[]'),
 'plans',coalesce((SELECT jsonb_agg(jsonb_build_object('id',i.id,'listId',i.list_id,'name',i.name,'dayDate',i.day_date,
 'startAt',i.start_at,'endAt',coalesce(i.end_at,i.start_at+make_interval(mins=>i.duration_minutes)),
 'durationMinutes',i.duration_minutes,'travelMode',coalesce(i.travel_mode_to_next,'walk'),
 'place',CASE WHEN i.place_lat IS NULL THEN NULL ELSE jsonb_build_object('name',i.place_name,'address',i.place_address,'lat',i.place_lat,'lng',i.place_lng,'tz',coalesce(i.place_tz,'UTC')) END) ORDER BY i.id)
 FROM list_items i JOIN grocery_lists l ON l.id=i.list_id WHERE (l.id=p_trip OR l.root_list_id=p_trip) AND l.deleted_at IS NULL AND i.deleted_at IS NULL AND NOT coalesce(i.is_checked,false)),'[]'));
$$;

-- Only the authenticated Edge adapter can supply p_actor. No client RPC grants.
CREATE FUNCTION public.clearlist_trip_ai(p_actor uuid,p_trip uuid,p_body jsonb) RETURNS jsonb
LANGUAGE plpgsql SECURITY DEFINER SET search_path=public,pg_temp AS $$
DECLARE op text:=p_body->>'op'; own uuid; shared boolean; manager boolean; snapshot jsonb; r trip_ai_runs; s trip_ai_suggestions;
 member uuid; item jsonb; target uuid; payload jsonb; h text; members jsonb; result jsonb; mode text;
BEGIN
 IF NOT clearlist_user_active(p_actor) THEN RAISE EXCEPTION 'account_unavailable' USING ERRCODE='42501'; END IF;
 PERFORM pg_advisory_xact_lock(hashtextextended(p_trip::text,716));
 SELECT user_id INTO own FROM grocery_lists WHERE id=p_trip AND layout='itinerary' AND parent_list_id IS NULL AND deleted_at IS NULL;
 shared:=own IS NOT NULL;
 IF EXISTS(SELECT 1 FROM grocery_lists WHERE id=p_trip) AND NOT shared THEN RAISE EXCEPTION 'invalid_trip'; END IF;
 IF shared THEN
  IF clearlist_bill_list_role(p_trip,p_actor) IS NULL THEN RAISE EXCEPTION 'forbidden' USING ERRCODE='42501'; END IF;
  snapshot:=clearlist_trip_ai_snapshot(p_trip);
 ELSE
  SELECT user_id INTO own FROM trip_ai_runs WHERE trip_id=p_trip ORDER BY created_at LIMIT 1;
  IF own IS NOT NULL AND own<>p_actor THEN RAISE EXCEPTION 'forbidden' USING ERRCODE='42501'; END IF;
  own:=p_actor; snapshot:=p_body->'localSnapshot';
  IF snapshot IS NULL THEN SELECT x.snapshot INTO snapshot FROM trip_ai_runs x WHERE x.trip_id=p_trip AND x.user_id=p_actor ORDER BY created_at DESC LIMIT 1; END IF;
  IF snapshot IS NULL THEN RAISE EXCEPTION 'snapshot_required'; END IF;
 END IF;
 manager:=own=p_actor OR EXISTS(SELECT 1 FROM trip_admins a JOIN list_shares m ON m.list_id=a.trip_id AND m.user_id=a.user_id AND m.role='editor' WHERE a.trip_id=p_trip AND a.user_id=p_actor);
 IF op NOT IN ('state','vote') AND NOT manager THEN RAISE EXCEPTION 'forbidden' USING ERRCODE='42501'; END IF;
 h:=md5(snapshot::text);
 IF op='consent' THEN
  mode:=p_body->>'mode';
  IF mode='revoke' THEN UPDATE trip_ai_runs SET always_allow=false,consent_until=now(),status=CASE WHEN status IN ('questions','generating') THEN 'cancelled' ELSE status END WHERE trip_id=p_trip AND user_id=p_actor;
  ELSE
   IF mode NOT IN ('once','always') THEN RAISE EXCEPTION 'invalid_request'; END IF;
   INSERT INTO trip_ai_runs(trip_id,user_id,always_allow,snapshot) VALUES(p_trip,p_actor,mode='always',CASE WHEN shared THEN NULL ELSE snapshot END) RETURNING * INTO r;
  END IF;
 ELSIF op IN ('questions','begin','publish','fail','cancel') THEN
  SELECT * INTO r FROM trip_ai_runs WHERE id=(p_body->>'runId')::uuid AND trip_id=p_trip AND user_id=p_actor FOR UPDATE;
  IF r.id IS NULL THEN RAISE EXCEPTION 'run_not_found'; END IF;
  IF op='cancel' THEN UPDATE trip_ai_runs SET status='cancelled' WHERE id=r.id AND status IN ('questions','generating');
  ELSIF op='fail' THEN UPDATE trip_ai_runs SET status='failed',error='Generation could not finish. Please try again.' WHERE id=r.id AND status='generating';
  ELSE
   IF r.consent_until<=now() OR r.status='cancelled' THEN RAISE EXCEPTION 'consent_required' USING ERRCODE='42501'; END IF;
   IF op='questions' THEN UPDATE trip_ai_runs SET scope=p_body->'scope' WHERE id=r.id;
   ELSIF op='begin' THEN
    IF r.status='ready' THEN RETURN jsonb_build_object('alreadyReady',true); END IF;
    IF r.status='generating' THEN RAISE EXCEPTION 'generation_in_progress'; END IF;
    IF EXISTS(SELECT 1 FROM trip_ai_runs WHERE trip_id=p_trip AND status='generating' AND created_at>now()-interval '5 minutes') THEN RAISE EXCEPTION 'generation_in_progress'; END IF;
    IF (SELECT count(*) FROM trip_ai_runs WHERE user_id=p_actor AND created_at>now()-interval '1 day')>10 THEN RAISE EXCEPTION 'rate_limited'; END IF;
    UPDATE trip_ai_runs SET status='generating',snapshot=CASE WHEN shared THEN NULL ELSE snapshot END,error=NULL WHERE id=r.id;
   ELSIF op='publish' THEN
    IF r.status<>'generating' OR p_body->>'snapshotHash'<>h THEN RAISE EXCEPTION 'trip_changed'; END IF;
    FOR item IN SELECT value FROM jsonb_array_elements(p_body->'suggestions') LOOP
     INSERT INTO trip_ai_suggestions(id,trip_id,run_id,data,snapshot_hash) VALUES((item->>'id')::uuid,p_trip,r.id,item,h);
    END LOOP;
    UPDATE trip_ai_suggestions SET status='superseded',poll_open=false WHERE trip_id=p_trip AND status='suggested' AND id IN (SELECT value::text::uuid FROM jsonb_array_elements_text(coalesce(p_body->'replaceIds','[]')));
    UPDATE trip_ai_runs SET status='ready' WHERE id=r.id;
   END IF;
  END IF;
 ELSIF op='admin' THEN
  member:=(p_body->>'memberId')::uuid;
  IF NOT shared OR member=own OR NOT clearlist_user_active(member) OR clearlist_bill_list_role(p_trip,member) IS NULL THEN RAISE EXCEPTION 'invalid_member'; END IF;
  IF (p_body->>'enabled')::boolean THEN
   UPDATE list_shares SET role='editor' WHERE list_id=p_trip AND user_id=member;
   INSERT INTO trip_admins VALUES(p_trip,member) ON CONFLICT DO NOTHING;
  ELSE DELETE FROM trip_admins WHERE trip_id=p_trip AND user_id=member; END IF;
 ELSIF op='transfer' THEN
  member:=(p_body->>'memberId')::uuid;
  IF NOT shared OR own<>p_actor OR member=own OR NOT clearlist_user_active(member) OR clearlist_bill_list_role(p_trip,member) IS NULL THEN RAISE EXCEPTION 'forbidden' USING ERRCODE='42501'; END IF;
  -- Service caller has no auth.uid(); ownership guards permit maintenance only here.
  UPDATE grocery_lists SET user_id=member WHERE id=p_trip OR root_list_id=p_trip;
  UPDATE list_items SET user_id=member WHERE user_id=own AND list_id IN(SELECT id FROM grocery_lists WHERE id=p_trip OR root_list_id=p_trip);
  UPDATE list_shares SET role=CASE WHEN user_id=member THEN 'owner' WHEN user_id=own THEN 'editor' ELSE role END WHERE list_id=p_trip;
  INSERT INTO trip_admins VALUES(p_trip,own) ON CONFLICT DO NOTHING;
  DELETE FROM trip_admins WHERE trip_id=p_trip AND user_id=member;
  own:=member;
 ELSIF op IN ('decide','decideMany','edit','poll','vote') THEN
  FOR item IN SELECT value FROM jsonb_array_elements(CASE WHEN op='decideMany' THEN p_body->'items' ELSE jsonb_build_array(p_body) END) LOOP
   SELECT * INTO s FROM trip_ai_suggestions WHERE id=(item->>'suggestionId')::uuid AND trip_id=p_trip FOR UPDATE;
   IF s.id IS NULL OR s.revision<>(item->>'revision')::integer THEN RAISE EXCEPTION 'suggestion_changed'; END IF;
   IF op='vote' THEN
    IF s.status<>'suggested' OR NOT s.poll_open THEN RAISE EXCEPTION 'poll_closed'; END IF;
    INSERT INTO trip_ai_votes VALUES(s.id,p_actor,s.revision,p_body->>'value') ON CONFLICT(suggestion_id,user_id) DO UPDATE SET revision=excluded.revision,value=excluded.value;
   ELSIF op='poll' THEN
    IF s.status<>'suggested' THEN RAISE EXCEPTION 'suggestion_changed'; END IF;
    UPDATE trip_ai_suggestions SET poll_open=(p_body->>'open')::boolean WHERE id=s.id;
   ELSIF op='edit' THEN
    IF s.status<>'suggested' OR p_body->>'snapshotHash' IS DISTINCT FROM h THEN RAISE EXCEPTION 'trip_changed'; END IF;
    UPDATE trip_ai_suggestions SET data=p_body->'validatedSuggestion',revision=revision+1,poll_open=false,snapshot_hash=h WHERE id=s.id;
   ELSE
    mode:=p_body->>'action';
    IF mode='accept' AND s.status='accepted' THEN CONTINUE; END IF;
    IF mode='accept' THEN
     IF s.status<>'suggested' OR p_body->>'snapshotHash' IS DISTINCT FROM h THEN RAISE EXCEPTION 'trip_changed'; END IF;
     payload:=s.data; target:=(payload->>'listId')::uuid;
     IF shared AND NOT EXISTS(SELECT 1 FROM grocery_lists WHERE id=target AND (id=p_trip OR root_list_id=p_trip) AND deleted_at IS NULL) THEN RAISE EXCEPTION 'invalid_stop'; END IF;
     IF (payload->>'startAt') IS NOT NULL AND EXISTS(SELECT 1 FROM jsonb_array_elements(snapshot->'plans') p WHERE (p->>'startAt')::timestamptz < (payload->>'endAt')::timestamptz AND coalesce((p->>'endAt')::timestamptz,(p->>'startAt')::timestamptz+interval '1 hour') > (payload->>'startAt')::timestamptz) THEN RAISE EXCEPTION 'time_conflict'; END IF;
     IF shared THEN
      INSERT INTO list_items(id,list_id,user_id,name,start_at,end_at,day_date,place_name,place_address,place_lat,place_lng,place_tz,travel_mode_to_next)
      VALUES(s.id,target,own,payload->>'name',(payload->>'startAt')::timestamptz,(payload->>'endAt')::timestamptz,(payload->>'dayDate')::date,payload#>>'{place,name}',payload#>>'{place,address}',(payload#>>'{place,lat}')::float8,(payload#>>'{place,lng}')::float8,payload#>>'{place,tz}',payload->>'travelMode');
     END IF;
     UPDATE trip_ai_suggestions SET status='accepted',accepted_item_id=s.id,poll_open=false WHERE id=s.id;
    ELSIF mode='discard' THEN
     IF s.status<>'suggested' THEN RAISE EXCEPTION 'suggestion_changed'; END IF;
     UPDATE trip_ai_suggestions SET status='discarded',poll_open=false WHERE id=s.id;
    ELSIF mode='restore' THEN
     IF s.status<>'discarded' THEN RAISE EXCEPTION 'suggestion_changed'; END IF;
     UPDATE trip_ai_suggestions SET status='suggested',revision=revision+1 WHERE id=s.id;
    ELSE RAISE EXCEPTION 'invalid_action'; END IF;
   END IF;
  END LOOP;
 ELSIF op<>'state' THEN RAISE EXCEPTION 'invalid_operation'; END IF;
 SELECT * INTO r FROM trip_ai_runs WHERE trip_id=p_trip AND user_id=p_actor ORDER BY created_at DESC LIMIT 1;
 SELECT coalesce(jsonb_agg(jsonb_build_object('id',user_id,'name',coalesce(display_name,'Member'),'role',role)),'[]') INTO members FROM list_shares WHERE list_id=p_trip;
 IF members='[]'::jsonb THEN members:=jsonb_build_array(jsonb_build_object('id',own,'name','You','role','owner')); END IF;
 result:=jsonb_build_object('tripId',p_trip,'ownerId',own,'canManage',manager,'adminIds',coalesce((SELECT jsonb_agg(user_id) FROM trip_admins WHERE trip_id=p_trip),'[]'),
 'alwaysAllow',coalesce(r.always_allow,false),'members',members,'run',CASE WHEN r.id IS NULL THEN NULL ELSE jsonb_build_object('id',r.id,'status',r.status,'error',r.error,'scope',r.scope) END,
 'snapshot',snapshot,'snapshotHash',h,
 'suggestions',coalesce((SELECT jsonb_agg(sg.data||jsonb_build_object('id',sg.id,'revision',sg.revision,'status',sg.status,'pollOpen',sg.poll_open,'acceptedItemId',sg.accepted_item_id,
 'interested',(SELECT count(*) FROM trip_ai_votes v WHERE v.suggestion_id=sg.id AND v.revision=sg.revision AND v.value='yes' AND (NOT shared OR clearlist_bill_list_role(p_trip,v.user_id) IS NOT NULL)),
 'notInterested',(SELECT count(*) FROM trip_ai_votes v WHERE v.suggestion_id=sg.id AND v.revision=sg.revision AND v.value='no' AND (NOT shared OR clearlist_bill_list_role(p_trip,v.user_id) IS NOT NULL)),
 'myVote',(SELECT value FROM trip_ai_votes v WHERE v.suggestion_id=sg.id AND v.user_id=p_actor AND v.revision=sg.revision))) FROM trip_ai_suggestions sg WHERE sg.trip_id=p_trip),'[]'));
 RETURN result;
END $$;
REVOKE ALL ON FUNCTION public.clearlist_trip_ai(uuid,uuid,jsonb),public.clearlist_trip_ai_snapshot(uuid),public.clearlist_trip_ai_lock() FROM PUBLIC,anon,authenticated;
GRANT EXECUTE ON FUNCTION public.clearlist_trip_ai(uuid,uuid,jsonb) TO service_role;
