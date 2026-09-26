


SET statement_timeout = 0;
SET lock_timeout = 0;
SET idle_in_transaction_session_timeout = 0;
SET client_encoding = 'UTF8';
SET standard_conforming_strings = on;
SELECT pg_catalog.set_config('search_path', '', false);
SET check_function_bodies = false;
SET xmloption = content;
SET client_min_messages = warning;
SET row_security = off;


CREATE SCHEMA IF NOT EXISTS "public";


ALTER SCHEMA "public" OWNER TO "pg_database_owner";


COMMENT ON SCHEMA "public" IS 'standard public schema';



CREATE OR REPLACE FUNCTION "public"."accept_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid           uuid := auth.uid();
  v_hash          text;
  v_invite        share_invites%ROWTYPE;
  v_list          grocery_lists%ROWTYPE;
  v_display_name  text;
  v_existing_role text;
  v_updated       uuid;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to join a shared list');
  END IF;

  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  v_hash := encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  SELECT * INTO v_invite
  FROM share_invites
  WHERE token_hash = v_hash
  FOR UPDATE;

  IF NOT FOUND THEN
    SELECT * INTO v_invite
    FROM share_invites
    WHERE token = trim(p_token)
    FOR UPDATE;
  END IF;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;

  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;

  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  SELECT * INTO v_list
  FROM grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  IF v_list.user_id = v_uid THEN
    v_existing_role := 'owner';
  ELSE
    SELECT role INTO v_existing_role
    FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
  END IF;

  IF v_existing_role IS NOT NULL THEN
    RETURN json_build_object(
      'success', true, 'already_member', true, 'role', v_existing_role,
      'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
      'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
      'budget', v_list.budget, 'owner_id', v_list.user_id
    );
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_display_name
  FROM clearlist_profiles WHERE id = v_uid;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  SELECT v_list.id, v_list.user_id, 'owner',
         COALESCE((SELECT NULLIF(trim(display_name), '')
                     FROM clearlist_profiles WHERE id = v_list.user_id), 'Owner')
  ON CONFLICT (list_id, user_id) DO NOTHING;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (v_invite.list_id, v_uid, v_invite.role, COALESCE(v_display_name, 'Collaborator'))
  ON CONFLICT (list_id, user_id) DO NOTHING;

  UPDATE share_invites
  SET use_count = use_count + 1,
      used_by = CASE WHEN use_count + 1 >= max_uses THEN v_uid ELSE used_by END,
      used_at = CASE WHEN use_count + 1 >= max_uses THEN now() ELSE used_at END
  WHERE id = v_invite.id
    AND use_count < max_uses
    AND revoked_at IS NULL
    AND expires_at > now()
  RETURNING id INTO v_updated;

  IF v_updated IS NULL THEN
    DELETE FROM list_shares
    WHERE list_id = v_invite.list_id AND user_id = v_uid;
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  INSERT INTO list_activity (list_id, user_id, user_name, action)
  VALUES (v_invite.list_id, v_uid, COALESCE(v_display_name, 'Someone'), 'joined');

  RETURN json_build_object(
    'success', true, 'already_member', false, 'role', v_invite.role,
    'list_id', v_list.id, 'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'list_type', v_list.list_type, 'accent_color_hex', v_list.accent_color_hex,
    'budget', v_list.budget, 'owner_id', v_list.user_id
  );
END;
$$;


ALTER FUNCTION "public"."accept_invite"("p_token" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."check_scan_rate_limit"("p_user_id" "uuid" DEFAULT NULL::"uuid", "p_device_token" "text" DEFAULT NULL::"text", "p_daily_limit" integer DEFAULT 20) RETURNS boolean
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
    scan_count integer;
    window_start timestamptz := now() - interval '24 hours';
BEGIN
    IF p_user_id IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE user_id = p_user_id AND created_at > window_start AND success = true;
    ELSIF p_device_token IS NOT NULL THEN
        SELECT COUNT(*) INTO scan_count FROM receipt_scan_log
        WHERE device_token = p_device_token AND created_at > window_start AND success = true;
    ELSE
        RETURN false;
    END IF;
    RETURN scan_count < p_daily_limit;
END;
$$;


ALTER FUNCTION "public"."check_scan_rate_limit"("p_user_id" "uuid", "p_device_token" "text", "p_daily_limit" integer) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."clearlist_stamp_modified"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  IF TG_OP = 'UPDATE' THEN
    NEW.user_id = OLD.user_id;
    IF TG_TABLE_NAME = 'list_items' THEN
      NEW.version = COALESCE(OLD.version, 0) + 1;
    END IF;
  END IF;

  IF auth.uid() IS NOT NULL THEN
    NEW.last_modified_by = auth.uid();
  END IF;

  IF TG_TABLE_NAME = 'list_items' THEN
    NEW.last_modified_at = now();
  END IF;

  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."clearlist_stamp_modified"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."create_updated_at_trigger"("tbl" "text") RETURNS "void"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  EXECUTE format(
    'CREATE TRIGGER trg_%I_updated_at
     BEFORE UPDATE ON %I
     FOR EACH ROW EXECUTE FUNCTION set_updated_at()',
    tbl, tbl
  );
END;
$$;


ALTER FUNCTION "public"."create_updated_at_trigger"("tbl" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."grocery_lists_guard_owner_columns"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  -- Service role and SECURITY DEFINER maintenance run without a JWT subject.
  IF (SELECT auth.uid()) IS NULL OR OLD.user_id = (SELECT auth.uid()) THEN
    RETURN NEW;
  END IF;

  NEW.is_archived := OLD.is_archived;
  NEW.is_pinned   := OLD.is_pinned;
  NEW.deleted_at  := OLD.deleted_at;
  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."grocery_lists_guard_owner_columns"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."handle_new_user"() RETURNS "trigger"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  INSERT INTO clearlist_profiles (id, email)
  VALUES (NEW.id, NEW.email)
  ON CONFLICT (id) DO UPDATE
    SET email = COALESCE(clearlist_profiles.email, EXCLUDED.email);
  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."handle_new_user"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user AND role = ANY (p_roles)
  );
$$;


ALTER FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT EXISTS (SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id AND collaborator_id = p_user AND accepted_at IS NOT NULL
      AND role IN ('owner', 'editor'));
$$;


ALTER FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."increment_recipe_import_count"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  UPDATE recipes SET import_count = import_count + 1 WHERE id = NEW.recipe_id;
  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."increment_recipe_import_count"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT EXISTS (
    SELECT 1 FROM list_shares
    WHERE list_id = p_list_id AND user_id = p_user
  );
$$;


ALTER FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT EXISTS (
    SELECT 1 FROM grocery_lists
    WHERE id = p_list_id AND user_id = p_user
  );
$$;


ALTER FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") RETURNS boolean
    LANGUAGE "sql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
  SELECT EXISTS (SELECT 1 FROM shared_lists
    WHERE list_id = p_list_id AND collaborator_id = p_user AND accepted_at IS NOT NULL);
$$;


ALTER FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."preview_invite"("p_token" "text") RETURNS json
    LANGUAGE "plpgsql" STABLE SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_hash    text;
  v_invite  share_invites%ROWTYPE;
  v_list    grocery_lists%ROWTYPE;
  v_inviter text;
  v_count   integer;
BEGIN
  IF p_token IS NULL OR length(trim(p_token)) = 0 THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;

  v_hash := encode(extensions.digest(trim(p_token), 'sha256'), 'hex');

  SELECT * INTO v_invite FROM share_invites WHERE token_hash = v_hash;
  IF NOT FOUND THEN
    SELECT * INTO v_invite FROM share_invites WHERE token = trim(p_token);
  END IF;

  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This invite link is not valid');
  END IF;
  IF v_invite.expires_at <= now() THEN
    RETURN json_build_object('error', 'This invite has expired');
  END IF;
  IF v_invite.revoked_at IS NOT NULL THEN
    RETURN json_build_object('error', 'This invite has been revoked');
  END IF;
  IF v_invite.use_count >= v_invite.max_uses THEN
    RETURN json_build_object('error', 'This invite has already been used');
  END IF;

  SELECT * INTO v_list FROM grocery_lists
  WHERE id = v_invite.list_id AND deleted_at IS NULL;
  IF NOT FOUND THEN
    RETURN json_build_object('error', 'This list no longer exists');
  END IF;

  SELECT NULLIF(trim(display_name), '') INTO v_inviter
  FROM clearlist_profiles WHERE id = v_invite.invited_by;

  SELECT count(*)::integer INTO v_count
  FROM list_items WHERE list_id = v_list.id AND deleted_at IS NULL;

  RETURN json_build_object(
    'list_name', v_list.name, 'list_emoji', v_list.emoji,
    'role', v_invite.role,
    'inviter_name', COALESCE(v_inviter, 'A ClearList user'),
    'item_count', v_count
  );
END;
$$;


ALTER FUNCTION "public"."preview_invite"("p_token" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."reserve_receipt_scan"("p_user" "uuid", "p_limit" integer) RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_used integer;
  v_id   uuid;
BEGIN
  PERFORM pg_advisory_xact_lock(hashtextextended('receipt-scan:' || p_user::text, 0));

  SELECT count(*)::integer INTO v_used
  FROM clearlist_api_usage
  WHERE user_id  = p_user
    AND endpoint = 'parse-receipt'
    AND success
    AND called_at >= now() - interval '24 hours';

  IF v_used >= p_limit THEN
    RETURN json_build_object('allowed', false, 'used', v_used);
  END IF;

  INSERT INTO clearlist_api_usage (user_id, endpoint, success, error_code)
  VALUES (p_user, 'parse-receipt', true, 'PENDING')
  RETURNING id INTO v_id;

  RETURN json_build_object('allowed', true, 'used', v_used + 1, 'reservation_id', v_id);
END;
$$;


ALTER FUNCTION "public"."reserve_receipt_scan"("p_user" "uuid", "p_limit" integer) OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."set_display_name"("p_name" "text") RETURNS "void"
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid  uuid := auth.uid();
  v_name text := NULLIF(trim(p_name), '');
BEGIN
  IF v_uid IS NULL THEN
    RAISE EXCEPTION 'NOT_AUTHENTICATED';
  END IF;
  IF v_name IS NULL OR length(v_name) > 60 THEN
    RAISE EXCEPTION 'INVALID_NAME';
  END IF;

  UPDATE clearlist_profiles SET display_name = v_name WHERE id = v_uid;
  UPDATE list_shares        SET display_name = v_name WHERE user_id = v_uid;
END;
$$;


ALTER FUNCTION "public"."set_display_name"("p_name" "text") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."set_updated_at"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  NEW.updated_at = now();
  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."set_updated_at"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."share_invites_before_write"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  IF NEW.max_uses IS NULL OR NEW.max_uses < 1 THEN
    NEW.max_uses := 1;
  END IF;
  IF NEW.use_count IS NULL OR NEW.use_count < 0 THEN
    NEW.use_count := 0;
  END IF;

  IF NEW.token IS NOT NULL AND length(trim(NEW.token)) > 0 THEN
    NEW.token_hash := encode(extensions.digest(trim(NEW.token), 'sha256'), 'hex');
  ELSIF TG_OP = 'INSERT' THEN
    RAISE EXCEPTION 'Invite token is required';
  END IF;

  NEW.token := NULL;
  RETURN NEW;
END;
$$;


ALTER FUNCTION "public"."share_invites_before_write"() OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."share_list"("p_list_id" "uuid") RETURNS json
    LANGUAGE "plpgsql" SECURITY DEFINER
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
DECLARE
  v_uid   uuid := auth.uid();
  v_owner uuid;
  v_found boolean;
BEGIN
  IF v_uid IS NULL THEN
    RETURN json_build_object('error', 'Sign in to share a list');
  END IF;

  SELECT user_id INTO v_owner
    FROM grocery_lists
   WHERE id = p_list_id AND deleted_at IS NULL;
  v_found := FOUND;

  IF NOT v_found THEN
    INSERT INTO grocery_lists (id, user_id, name)
    VALUES (p_list_id, v_uid, 'Shared list')
    ON CONFLICT (id) DO NOTHING;
    v_owner := v_uid;

  ELSIF v_owner <> v_uid THEN
    RETURN json_build_object(
      'error',
      'This list is linked to a different account. Sign in with the account that created it to share it.'
    );
  END IF;

  INSERT INTO list_shares (list_id, user_id, role, display_name)
  VALUES (
    p_list_id, v_uid, 'owner',
    (SELECT NULLIF(trim(display_name), '') FROM clearlist_profiles WHERE id = v_uid)
  )
  ON CONFLICT (list_id, user_id) DO UPDATE SET role = 'owner';

  RETURN json_build_object(
    'success', true,
    'role', 'owner',
    'list_id', p_list_id,
    'owner_id', v_uid
  );
END;
$$;


ALTER FUNCTION "public"."share_list"("p_list_id" "uuid") OWNER TO "postgres";


CREATE OR REPLACE FUNCTION "public"."sync_recipe_save_count"() RETURNS "trigger"
    LANGUAGE "plpgsql"
    SET "search_path" TO 'public', 'pg_temp'
    AS $$
BEGIN
  IF TG_OP = 'INSERT' THEN
    UPDATE recipes SET save_count = save_count + 1 WHERE id = NEW.recipe_id;
  ELSIF TG_OP = 'DELETE' THEN
    UPDATE recipes SET save_count = GREATEST(0, save_count - 1) WHERE id = OLD.recipe_id;
  END IF;
  RETURN NULL;
END;
$$;


ALTER FUNCTION "public"."sync_recipe_save_count"() OWNER TO "postgres";

SET default_tablespace = '';

SET default_table_access_method = "heap";


CREATE TABLE IF NOT EXISTS "public"."budget_history" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "list_id" "uuid" NOT NULL,
    "week_start" "date" NOT NULL,
    "budget_amount" numeric(10,2) NOT NULL,
    "spent_amount" numeric(10,2) NOT NULL,
    "delta" numeric(10,2) GENERATED ALWAYS AS (("budget_amount" - "spent_amount")) STORED,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."budget_history" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."clearlist_api_usage" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "endpoint" "text" DEFAULT 'parse-receipt'::"text" NOT NULL,
    "model" "text",
    "input_tokens" integer,
    "output_tokens" integer,
    "latency_ms" integer,
    "success" boolean DEFAULT true NOT NULL,
    "error_code" "text",
    "called_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."clearlist_api_usage" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."clearlist_profiles" (
    "id" "uuid" NOT NULL,
    "display_name" "text",
    "avatar_url" "text",
    "default_list_type" "text" DEFAULT 'grocery'::"text" NOT NULL,
    "currency" "text" DEFAULT 'GBP'::"text" NOT NULL,
    "locale" "text" DEFAULT 'en_GB'::"text" NOT NULL,
    "has_completed_onboarding" boolean DEFAULT false NOT NULL,
    "receipt_ai_enabled" boolean DEFAULT true NOT NULL,
    "tier" "text" DEFAULT 'free'::"text" NOT NULL,
    "tier_expires_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "notify_store_arrival" boolean DEFAULT true,
    "notify_budget_alerts" boolean DEFAULT true,
    "notify_restock" boolean DEFAULT true,
    "budget_alert_threshold" integer DEFAULT 90,
    "notify_collab_invites" boolean DEFAULT true,
    "notify_collab_activity" boolean DEFAULT true,
    "notify_collab_presence" boolean DEFAULT false,
    "email" "text"
);


ALTER TABLE "public"."clearlist_profiles" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."frequently_bought_together" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "item_a" "text" NOT NULL,
    "item_b" "text" NOT NULL,
    "co_occurrence_count" integer DEFAULT 1 NOT NULL,
    "last_seen_at" "date",
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    CONSTRAINT "frequently_bought_together_check" CHECK (("item_a" < "item_b"))
);


ALTER TABLE "public"."frequently_bought_together" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."grocery_lists" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "name" "text" NOT NULL,
    "emoji" "text" DEFAULT '📝'::"text" NOT NULL,
    "list_type" "text" DEFAULT 'general'::"text" NOT NULL,
    "accent_color_hex" "text" DEFAULT '#007AFF'::"text" NOT NULL,
    "is_pinned" boolean DEFAULT false NOT NULL,
    "is_archived" boolean DEFAULT false NOT NULL,
    "is_permanent" boolean DEFAULT false NOT NULL,
    "archive_reason" "text",
    "completed_at" timestamp with time zone,
    "budget" numeric(10,2),
    "budget_carryover" numeric(10,2),
    "weekly_budget_reset_date" "date",
    "cloudkit_record_id" "text",
    "store_name" "text",
    "deleted_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "last_modified_by" "uuid"
);


ALTER TABLE "public"."grocery_lists" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."household_members" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "name" "text" NOT NULL,
    "emoji" "text" DEFAULT '🧑'::"text" NOT NULL,
    "color_hex" "text" DEFAULT '#2DD4BF'::"text" NOT NULL,
    "is_current_user" boolean DEFAULT false NOT NULL,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."household_members" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."purchase_history" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "store_name" "text" DEFAULT 'Unknown Store'::"text" NOT NULL,
    "receipt_date" "date" DEFAULT CURRENT_DATE NOT NULL,
    "subtotal" numeric(10,2),
    "tax" numeric(10,2),
    "total" numeric(10,2),
    "payment_method" "text",
    "loyalty_card" "text",
    "linked_list_id" "uuid",
    "image_storage_path" "text",
    "cloudkit_record_id" "text",
    "deleted_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."purchase_history" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."purchase_items" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "receipt_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "raw_name" "text" NOT NULL,
    "normalized_name" "text" NOT NULL,
    "variant_label" "text",
    "emoji" "text",
    "category" "text" DEFAULT 'other'::"text" NOT NULL,
    "quantity" integer DEFAULT 1 NOT NULL,
    "unit_price" numeric(10,2) DEFAULT 0 NOT NULL,
    "total_price" numeric(10,2) DEFAULT 0 NOT NULL,
    "confidence" double precision DEFAULT 0.9 NOT NULL,
    "needs_review" boolean DEFAULT false NOT NULL,
    "is_verified" boolean DEFAULT false NOT NULL,
    "cloudkit_record_id" "text",
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."purchase_items" OWNER TO "postgres";


CREATE OR REPLACE VIEW "public"."item_purchase_frequency" WITH ("security_invoker"='true') AS
 SELECT "ph"."user_id",
    "pi"."normalized_name",
    "count"(*) AS "purchase_count",
    "min"("ph"."receipt_date") AS "first_purchased",
    "max"("ph"."receipt_date") AS "last_purchased",
        CASE
            WHEN ("count"(*) >= 2) THEN ((EXTRACT(epoch FROM ("max"(("ph"."receipt_date")::timestamp with time zone) - "min"(("ph"."receipt_date")::timestamp with time zone))) / (("count"(*) - 1))::numeric) / (86400)::numeric)
            ELSE NULL::numeric
        END AS "avg_days_between"
   FROM ("public"."purchase_items" "pi"
     JOIN "public"."purchase_history" "ph" ON (("pi"."receipt_id" = "ph"."id")))
  WHERE ("ph"."deleted_at" IS NULL)
  GROUP BY "ph"."user_id", "pi"."normalized_name";


ALTER VIEW "public"."item_purchase_frequency" OWNER TO "postgres";


CREATE OR REPLACE VIEW "public"."item_store_prices" WITH ("security_invoker"='true') AS
 SELECT "pi"."normalized_name",
    "ph"."store_name",
    "avg"("pi"."unit_price") AS "avg_price",
    "min"("pi"."unit_price") AS "min_price",
    "max"("pi"."unit_price") AS "max_price",
    "count"(*) AS "purchase_count",
    "max"("ph"."receipt_date") AS "last_purchased"
   FROM ("public"."purchase_items" "pi"
     JOIN "public"."purchase_history" "ph" ON (("pi"."receipt_id" = "ph"."id")))
  WHERE ("ph"."deleted_at" IS NULL)
  GROUP BY "pi"."normalized_name", "ph"."store_name"
 HAVING ("count"(*) >= 1);


ALTER VIEW "public"."item_store_prices" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."item_variants" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid" NOT NULL,
    "normalized_name" "text" NOT NULL,
    "raw_name" "text" NOT NULL,
    "variant_label" "text",
    "store_name" "text",
    "last_price" numeric(10,2),
    "last_seen_at" "date",
    "occurrence_count" integer DEFAULT 1 NOT NULL,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."item_variants" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."list_activity" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "user_name" "text" NOT NULL,
    "action" "text" NOT NULL,
    "item_name" "text",
    "item_emoji" "text",
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    CONSTRAINT "list_activity_action_check" CHECK (("action" = ANY (ARRAY['added'::"text", 'checked'::"text", 'unchecked'::"text", 'deleted'::"text", 'joined'::"text", 'left'::"text"])))
);


ALTER TABLE "public"."list_activity" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."list_items" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "name" "text" NOT NULL,
    "emoji" "text",
    "quantity" numeric(8,2) DEFAULT 1 NOT NULL,
    "unit" "text" DEFAULT 'each'::"text" NOT NULL,
    "category" "text" DEFAULT 'other'::"text" NOT NULL,
    "sort_order" integer DEFAULT 0 NOT NULL,
    "is_checked" boolean DEFAULT false NOT NULL,
    "checked_at" timestamp with time zone,
    "checked_by" "text",
    "source" "text" DEFAULT 'manual'::"text" NOT NULL,
    "recipe_source" "text",
    "added_by" "text",
    "estimated_price" numeric(10,2),
    "notes" "text",
    "price" numeric(10,2),
    "cloudkit_record_id" "text",
    "deleted_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "version" integer DEFAULT 1 NOT NULL,
    "last_modified_by" "uuid",
    "last_modified_at" timestamp with time zone DEFAULT "now"()
);


ALTER TABLE "public"."list_items" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."list_shares" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "role" "text" DEFAULT 'editor'::"text" NOT NULL,
    "display_name" "text",
    "joined_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    CONSTRAINT "list_shares_role_check" CHECK (("role" = ANY (ARRAY['owner'::"text", 'editor'::"text", 'viewer'::"text"])))
);

ALTER TABLE ONLY "public"."list_shares" REPLICA IDENTITY FULL;


ALTER TABLE "public"."list_shares" OWNER TO "postgres";


CREATE OR REPLACE VIEW "public"."monthly_item_prices" WITH ("security_invoker"='true') AS
 SELECT "pi"."normalized_name",
    "date_trunc"('month'::"text", ("ph"."receipt_date")::timestamp with time zone) AS "month",
    "avg"("pi"."unit_price") AS "avg_price",
    "count"(*) AS "data_points"
   FROM ("public"."purchase_items" "pi"
     JOIN "public"."purchase_history" "ph" ON (("pi"."receipt_id" = "ph"."id")))
  WHERE ("ph"."deleted_at" IS NULL)
  GROUP BY "pi"."normalized_name", ("date_trunc"('month'::"text", ("ph"."receipt_date")::timestamp with time zone));


ALTER VIEW "public"."monthly_item_prices" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."receipt_scan_log" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "user_id" "uuid",
    "device_token" "text",
    "scan_method" "text" DEFAULT 'claude'::"text" NOT NULL,
    "success" boolean DEFAULT true NOT NULL,
    "error_code" "text",
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."receipt_scan_log" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."recipe_imports" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "recipe_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "list_id" "uuid",
    "imported_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."recipe_imports" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."recipe_ingredients" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "recipe_id" "uuid" NOT NULL,
    "name" "text" NOT NULL,
    "normalized_name" "text" NOT NULL,
    "emoji" "text",
    "quantity" numeric(8,2),
    "unit" "text",
    "grocery_category" "text" DEFAULT 'other'::"text" NOT NULL,
    "is_optional" boolean DEFAULT false NOT NULL,
    "substitution_note" "text",
    "sort_order" integer DEFAULT 0 NOT NULL,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."recipe_ingredients" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."recipe_saves" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "recipe_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "saved_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."recipe_saves" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."recipes" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "author_id" "uuid" NOT NULL,
    "title" "text" NOT NULL,
    "description" "text",
    "emoji" "text" DEFAULT '🍳'::"text",
    "cuisine" "text",
    "meal_type" "text",
    "servings" integer DEFAULT 2 NOT NULL,
    "prep_time_minutes" integer,
    "cook_time_minutes" integer,
    "difficulty" "text" DEFAULT 'medium'::"text",
    "share_code" "text" DEFAULT "upper"("substring"(("gen_random_uuid"())::"text", 1, 8)) NOT NULL,
    "is_public" boolean DEFAULT false NOT NULL,
    "save_count" integer DEFAULT 0 NOT NULL,
    "import_count" integer DEFAULT 0 NOT NULL,
    "source_url" "text",
    "estimated_calories" integer,
    "tags" "text"[],
    "deleted_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."recipes" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."share_invites" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "invited_by" "uuid" NOT NULL,
    "token" "text" DEFAULT "encode"("extensions"."gen_random_bytes"(8), 'hex'::"text"),
    "role" "text" DEFAULT 'editor'::"text" NOT NULL,
    "expires_at" timestamp with time zone DEFAULT ("now"() + '48:00:00'::interval) NOT NULL,
    "used_by" "uuid",
    "used_at" timestamp with time zone,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "token_hash" "text" NOT NULL,
    "revoked_at" timestamp with time zone,
    "use_count" integer DEFAULT 0 NOT NULL,
    "max_uses" integer DEFAULT 1 NOT NULL,
    CONSTRAINT "share_invites_max_uses_check" CHECK (("max_uses" >= 1)),
    CONSTRAINT "share_invites_role_check" CHECK (("role" = ANY (ARRAY['editor'::"text", 'viewer'::"text"]))),
    CONSTRAINT "share_invites_use_count_check" CHECK (("use_count" >= 0))
);


ALTER TABLE "public"."share_invites" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."shared_item_comments" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "item_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "display_name" "text",
    "comment" "text" NOT NULL,
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."shared_item_comments" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."shared_list_activity" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "action" "text" NOT NULL,
    "item_name" "text",
    "item_id" "text",
    "metadata" "jsonb",
    "created_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."shared_list_activity" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."shared_list_presence" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "display_name" "text",
    "status" "text" DEFAULT 'viewing'::"text" NOT NULL,
    "last_seen_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."shared_list_presence" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."shared_list_spending" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "user_id" "uuid" NOT NULL,
    "display_name" "text",
    "amount" double precision DEFAULT 0 NOT NULL,
    "updated_at" timestamp with time zone DEFAULT "now"() NOT NULL
);


ALTER TABLE "public"."shared_list_spending" OWNER TO "postgres";


CREATE TABLE IF NOT EXISTS "public"."shared_lists" (
    "id" "uuid" DEFAULT "gen_random_uuid"() NOT NULL,
    "list_id" "uuid" NOT NULL,
    "owner_id" "uuid" NOT NULL,
    "collaborator_id" "uuid" NOT NULL,
    "role" "text" DEFAULT 'editor'::"text" NOT NULL,
    "invited_at" timestamp with time zone DEFAULT "now"() NOT NULL,
    "accepted_at" timestamp with time zone,
    "expires_at" timestamp with time zone,
    "declined_at" timestamp with time zone,
    "invite_message" "text",
    "last_resent_at" timestamp with time zone
);


ALTER TABLE "public"."shared_lists" OWNER TO "postgres";


CREATE OR REPLACE VIEW "public"."user_spending_summary" WITH ("security_invoker"='true') AS
 SELECT "user_id",
    "count"(*) AS "receipt_count",
    "sum"("total") AS "total_spent",
    "avg"("total") AS "avg_per_trip",
    "min"("receipt_date") AS "first_receipt_date",
    "max"("receipt_date") AS "last_receipt_date",
    "date_trunc"('month'::"text", ("receipt_date")::timestamp with time zone) AS "month"
   FROM "public"."purchase_history" "ph"
  WHERE ("deleted_at" IS NULL)
  GROUP BY "user_id", ("date_trunc"('month'::"text", ("receipt_date")::timestamp with time zone));


ALTER VIEW "public"."user_spending_summary" OWNER TO "postgres";


CREATE OR REPLACE VIEW "public"."user_top_items" WITH ("security_invoker"='true') AS
 SELECT "pi"."user_id",
    "pi"."normalized_name",
    "max"("pi"."emoji") AS "emoji",
    "count"(*) AS "purchase_count",
    "sum"("pi"."total_price") AS "total_spent",
    "avg"("pi"."unit_price") AS "avg_unit_price",
    "min"("pi"."unit_price") AS "min_price",
    "max"("pi"."unit_price") AS "max_price",
    "max"("ph"."receipt_date") AS "last_purchased"
   FROM ("public"."purchase_items" "pi"
     JOIN "public"."purchase_history" "ph" ON (("ph"."id" = "pi"."receipt_id")))
  WHERE ("ph"."deleted_at" IS NULL)
  GROUP BY "pi"."user_id", "pi"."normalized_name";


ALTER VIEW "public"."user_top_items" OWNER TO "postgres";


ALTER TABLE ONLY "public"."budget_history"
    ADD CONSTRAINT "budget_history_list_id_week_start_key" UNIQUE ("list_id", "week_start");



ALTER TABLE ONLY "public"."budget_history"
    ADD CONSTRAINT "budget_history_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."clearlist_api_usage"
    ADD CONSTRAINT "clearlist_api_usage_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."clearlist_profiles"
    ADD CONSTRAINT "clearlist_profiles_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."frequently_bought_together"
    ADD CONSTRAINT "frequently_bought_together_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."frequently_bought_together"
    ADD CONSTRAINT "frequently_bought_together_user_id_item_a_item_b_key" UNIQUE ("user_id", "item_a", "item_b");



ALTER TABLE ONLY "public"."grocery_lists"
    ADD CONSTRAINT "grocery_lists_cloudkit_record_id_key" UNIQUE ("cloudkit_record_id");



ALTER TABLE ONLY "public"."grocery_lists"
    ADD CONSTRAINT "grocery_lists_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."household_members"
    ADD CONSTRAINT "household_members_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."household_members"
    ADD CONSTRAINT "household_members_user_id_name_key" UNIQUE ("user_id", "name");



ALTER TABLE ONLY "public"."item_variants"
    ADD CONSTRAINT "item_variants_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."item_variants"
    ADD CONSTRAINT "item_variants_user_id_normalized_name_raw_name_key" UNIQUE ("user_id", "normalized_name", "raw_name");



ALTER TABLE ONLY "public"."list_activity"
    ADD CONSTRAINT "list_activity_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."list_items"
    ADD CONSTRAINT "list_items_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."list_shares"
    ADD CONSTRAINT "list_shares_list_id_user_id_key" UNIQUE ("list_id", "user_id");



ALTER TABLE ONLY "public"."list_shares"
    ADD CONSTRAINT "list_shares_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."purchase_history"
    ADD CONSTRAINT "purchase_history_cloudkit_record_id_key" UNIQUE ("cloudkit_record_id");



ALTER TABLE ONLY "public"."purchase_history"
    ADD CONSTRAINT "purchase_history_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."purchase_items"
    ADD CONSTRAINT "purchase_items_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."receipt_scan_log"
    ADD CONSTRAINT "receipt_scan_log_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."recipe_imports"
    ADD CONSTRAINT "recipe_imports_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."recipe_ingredients"
    ADD CONSTRAINT "recipe_ingredients_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."recipe_saves"
    ADD CONSTRAINT "recipe_saves_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."recipe_saves"
    ADD CONSTRAINT "recipe_saves_recipe_id_user_id_key" UNIQUE ("recipe_id", "user_id");



ALTER TABLE ONLY "public"."recipes"
    ADD CONSTRAINT "recipes_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."recipes"
    ADD CONSTRAINT "recipes_share_code_key" UNIQUE ("share_code");



ALTER TABLE ONLY "public"."share_invites"
    ADD CONSTRAINT "share_invites_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."share_invites"
    ADD CONSTRAINT "share_invites_token_key" UNIQUE ("token");



ALTER TABLE ONLY "public"."shared_item_comments"
    ADD CONSTRAINT "shared_item_comments_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."shared_list_activity"
    ADD CONSTRAINT "shared_list_activity_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."shared_list_presence"
    ADD CONSTRAINT "shared_list_presence_list_id_user_id_key" UNIQUE ("list_id", "user_id");



ALTER TABLE ONLY "public"."shared_list_presence"
    ADD CONSTRAINT "shared_list_presence_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."shared_list_spending"
    ADD CONSTRAINT "shared_list_spending_list_id_user_id_key" UNIQUE ("list_id", "user_id");



ALTER TABLE ONLY "public"."shared_list_spending"
    ADD CONSTRAINT "shared_list_spending_pkey" PRIMARY KEY ("id");



ALTER TABLE ONLY "public"."shared_lists"
    ADD CONSTRAINT "shared_lists_list_id_collaborator_id_key" UNIQUE ("list_id", "collaborator_id");



ALTER TABLE ONLY "public"."shared_lists"
    ADD CONSTRAINT "shared_lists_pkey" PRIMARY KEY ("id");



CREATE INDEX "idx_budget_history_user_id" ON "public"."budget_history" USING "btree" ("user_id");



CREATE INDEX "idx_clearlist_api_usage_user_id" ON "public"."clearlist_api_usage" USING "btree" ("user_id");



CREATE INDEX "idx_grocery_lists_user_id" ON "public"."grocery_lists" USING "btree" ("user_id");



CREATE INDEX "idx_list_activity_list_created" ON "public"."list_activity" USING "btree" ("list_id", "created_at" DESC);



CREATE INDEX "idx_list_activity_list_id" ON "public"."list_activity" USING "btree" ("list_id");



CREATE INDEX "idx_list_activity_user_id" ON "public"."list_activity" USING "btree" ("user_id");



CREATE INDEX "idx_list_items_list_id" ON "public"."list_items" USING "btree" ("list_id");



CREATE INDEX "idx_list_items_list_updated" ON "public"."list_items" USING "btree" ("list_id", "updated_at");



CREATE INDEX "idx_list_items_user_id" ON "public"."list_items" USING "btree" ("user_id");



CREATE INDEX "idx_list_shares_list" ON "public"."list_shares" USING "btree" ("list_id");



CREATE INDEX "idx_list_shares_user_id" ON "public"."list_shares" USING "btree" ("user_id");



CREATE INDEX "idx_profiles_email" ON "public"."clearlist_profiles" USING "btree" ("email") WHERE ("email" IS NOT NULL);



CREATE INDEX "idx_purchase_history_linked_list_id" ON "public"."purchase_history" USING "btree" ("linked_list_id");



CREATE INDEX "idx_purchase_history_user_id" ON "public"."purchase_history" USING "btree" ("user_id");



CREATE INDEX "idx_purchase_items_receipt_id" ON "public"."purchase_items" USING "btree" ("receipt_id");



CREATE INDEX "idx_purchase_items_user_id" ON "public"."purchase_items" USING "btree" ("user_id");



CREATE INDEX "idx_receipt_scan_log_user_id" ON "public"."receipt_scan_log" USING "btree" ("user_id");



CREATE INDEX "idx_recipe_imports_list_id" ON "public"."recipe_imports" USING "btree" ("list_id");



CREATE INDEX "idx_recipe_imports_recipe_id" ON "public"."recipe_imports" USING "btree" ("recipe_id");



CREATE INDEX "idx_recipe_imports_user_id" ON "public"."recipe_imports" USING "btree" ("user_id");



CREATE INDEX "idx_recipe_ingredients_recipe_id" ON "public"."recipe_ingredients" USING "btree" ("recipe_id");



CREATE INDEX "idx_recipe_saves_user_id" ON "public"."recipe_saves" USING "btree" ("user_id");



CREATE INDEX "idx_recipes_author_id" ON "public"."recipes" USING "btree" ("author_id");



CREATE INDEX "idx_share_invites_invited_by" ON "public"."share_invites" USING "btree" ("invited_by");



CREATE INDEX "idx_share_invites_list_id" ON "public"."share_invites" USING "btree" ("list_id");



CREATE INDEX "idx_share_invites_used_by" ON "public"."share_invites" USING "btree" ("used_by");



CREATE INDEX "idx_shared_item_comments_list_id" ON "public"."shared_item_comments" USING "btree" ("list_id");



CREATE INDEX "idx_shared_item_comments_user_id" ON "public"."shared_item_comments" USING "btree" ("user_id");



CREATE INDEX "idx_shared_list_activity_list_id" ON "public"."shared_list_activity" USING "btree" ("list_id");



CREATE INDEX "idx_shared_list_activity_user_id" ON "public"."shared_list_activity" USING "btree" ("user_id");



CREATE INDEX "idx_shared_list_presence_user_id" ON "public"."shared_list_presence" USING "btree" ("user_id");



CREATE INDEX "idx_shared_list_spending_user_id" ON "public"."shared_list_spending" USING "btree" ("user_id");



CREATE INDEX "idx_shared_lists_collaborator_id" ON "public"."shared_lists" USING "btree" ("collaborator_id");



CREATE INDEX "idx_shared_lists_owner_id" ON "public"."shared_lists" USING "btree" ("owner_id");



CREATE UNIQUE INDEX "share_invites_token_hash_key" ON "public"."share_invites" USING "btree" ("token_hash");



CREATE OR REPLACE TRIGGER "grocery_lists_guard_owner_columns" BEFORE UPDATE ON "public"."grocery_lists" FOR EACH ROW EXECUTE FUNCTION "public"."grocery_lists_guard_owner_columns"();



CREATE OR REPLACE TRIGGER "share_invites_before_write" BEFORE INSERT OR UPDATE OF "token", "max_uses", "use_count" ON "public"."share_invites" FOR EACH ROW EXECUTE FUNCTION "public"."share_invites_before_write"();



CREATE OR REPLACE TRIGGER "trg_clearlist_profiles_updated_at" BEFORE UPDATE ON "public"."clearlist_profiles" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_frequently_bought_together_updated_at" BEFORE UPDATE ON "public"."frequently_bought_together" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_grocery_lists_stamp" BEFORE INSERT OR UPDATE ON "public"."grocery_lists" FOR EACH ROW EXECUTE FUNCTION "public"."clearlist_stamp_modified"();



CREATE OR REPLACE TRIGGER "trg_grocery_lists_updated_at" BEFORE UPDATE ON "public"."grocery_lists" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_item_variants_updated_at" BEFORE UPDATE ON "public"."item_variants" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_list_items_stamp" BEFORE INSERT OR UPDATE ON "public"."list_items" FOR EACH ROW EXECUTE FUNCTION "public"."clearlist_stamp_modified"();



CREATE OR REPLACE TRIGGER "trg_list_items_updated_at" BEFORE UPDATE ON "public"."list_items" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_purchase_history_updated_at" BEFORE UPDATE ON "public"."purchase_history" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_purchase_items_updated_at" BEFORE UPDATE ON "public"."purchase_items" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



CREATE OR REPLACE TRIGGER "trg_recipe_imports_increment" AFTER INSERT ON "public"."recipe_imports" FOR EACH ROW EXECUTE FUNCTION "public"."increment_recipe_import_count"();



CREATE OR REPLACE TRIGGER "trg_recipe_saves_sync_count" AFTER INSERT OR DELETE ON "public"."recipe_saves" FOR EACH ROW EXECUTE FUNCTION "public"."sync_recipe_save_count"();



CREATE OR REPLACE TRIGGER "trg_recipes_updated_at" BEFORE UPDATE ON "public"."recipes" FOR EACH ROW EXECUTE FUNCTION "public"."set_updated_at"();



ALTER TABLE ONLY "public"."budget_history"
    ADD CONSTRAINT "budget_history_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."budget_history"
    ADD CONSTRAINT "budget_history_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."clearlist_api_usage"
    ADD CONSTRAINT "clearlist_api_usage_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."clearlist_profiles"
    ADD CONSTRAINT "clearlist_profiles_id_fkey" FOREIGN KEY ("id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."frequently_bought_together"
    ADD CONSTRAINT "frequently_bought_together_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."grocery_lists"
    ADD CONSTRAINT "grocery_lists_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."household_members"
    ADD CONSTRAINT "household_members_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."item_variants"
    ADD CONSTRAINT "item_variants_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."list_activity"
    ADD CONSTRAINT "list_activity_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."list_activity"
    ADD CONSTRAINT "list_activity_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id");



ALTER TABLE ONLY "public"."list_items"
    ADD CONSTRAINT "list_items_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."list_items"
    ADD CONSTRAINT "list_items_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."list_shares"
    ADD CONSTRAINT "list_shares_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."list_shares"
    ADD CONSTRAINT "list_shares_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."purchase_history"
    ADD CONSTRAINT "purchase_history_linked_list_id_fkey" FOREIGN KEY ("linked_list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."purchase_history"
    ADD CONSTRAINT "purchase_history_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."purchase_items"
    ADD CONSTRAINT "purchase_items_receipt_id_fkey" FOREIGN KEY ("receipt_id") REFERENCES "public"."purchase_history"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."purchase_items"
    ADD CONSTRAINT "purchase_items_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."receipt_scan_log"
    ADD CONSTRAINT "receipt_scan_log_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."recipe_imports"
    ADD CONSTRAINT "recipe_imports_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE SET NULL;



ALTER TABLE ONLY "public"."recipe_imports"
    ADD CONSTRAINT "recipe_imports_recipe_id_fkey" FOREIGN KEY ("recipe_id") REFERENCES "public"."recipes"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."recipe_imports"
    ADD CONSTRAINT "recipe_imports_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."recipe_ingredients"
    ADD CONSTRAINT "recipe_ingredients_recipe_id_fkey" FOREIGN KEY ("recipe_id") REFERENCES "public"."recipes"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."recipe_saves"
    ADD CONSTRAINT "recipe_saves_recipe_id_fkey" FOREIGN KEY ("recipe_id") REFERENCES "public"."recipes"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."recipe_saves"
    ADD CONSTRAINT "recipe_saves_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."recipes"
    ADD CONSTRAINT "recipes_author_id_fkey" FOREIGN KEY ("author_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."share_invites"
    ADD CONSTRAINT "share_invites_invited_by_fkey" FOREIGN KEY ("invited_by") REFERENCES "auth"."users"("id");



ALTER TABLE ONLY "public"."share_invites"
    ADD CONSTRAINT "share_invites_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."share_invites"
    ADD CONSTRAINT "share_invites_used_by_fkey" FOREIGN KEY ("used_by") REFERENCES "auth"."users"("id");



ALTER TABLE ONLY "public"."shared_item_comments"
    ADD CONSTRAINT "shared_item_comments_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_item_comments"
    ADD CONSTRAINT "shared_item_comments_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_activity"
    ADD CONSTRAINT "shared_list_activity_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_activity"
    ADD CONSTRAINT "shared_list_activity_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_presence"
    ADD CONSTRAINT "shared_list_presence_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_presence"
    ADD CONSTRAINT "shared_list_presence_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_spending"
    ADD CONSTRAINT "shared_list_spending_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_list_spending"
    ADD CONSTRAINT "shared_list_spending_user_id_fkey" FOREIGN KEY ("user_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_lists"
    ADD CONSTRAINT "shared_lists_collaborator_id_fkey" FOREIGN KEY ("collaborator_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_lists"
    ADD CONSTRAINT "shared_lists_list_id_fkey" FOREIGN KEY ("list_id") REFERENCES "public"."grocery_lists"("id") ON DELETE CASCADE;



ALTER TABLE ONLY "public"."shared_lists"
    ADD CONSTRAINT "shared_lists_owner_id_fkey" FOREIGN KEY ("owner_id") REFERENCES "auth"."users"("id") ON DELETE CASCADE;



CREATE POLICY "api_usage: owner read" ON "public"."clearlist_api_usage" FOR SELECT USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "api_usage: service_role insert" ON "public"."clearlist_api_usage" FOR INSERT WITH CHECK ((( SELECT "auth"."role"() AS "role") = 'service_role'::"text"));



CREATE POLICY "api_usage: service_role update" ON "public"."clearlist_api_usage" FOR UPDATE TO "service_role" USING (true) WITH CHECK (true);



ALTER TABLE "public"."budget_history" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "budget_history: owner read/write" ON "public"."budget_history" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."clearlist_api_usage" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."clearlist_profiles" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "fbt: owner read/write" ON "public"."frequently_bought_together" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."frequently_bought_together" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."grocery_lists" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "grocery_lists: owner delete" ON "public"."grocery_lists" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "grocery_lists: owner insert" ON "public"."grocery_lists" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "grocery_lists: read" ON "public"."grocery_lists" FOR SELECT USING ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) OR "public"."is_list_member"("id", ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "grocery_lists: update" ON "public"."grocery_lists" FOR UPDATE USING ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"]))) WITH CHECK ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"])));



CREATE POLICY "household: own delete" ON "public"."household_members" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "household: own insert" ON "public"."household_members" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "household: own update" ON "public"."household_members" FOR UPDATE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "household: read" ON "public"."household_members" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "user_id") OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."owner_id" = "household_members"."user_id") AND ("sl"."collaborator_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL)))) OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."collaborator_id" = "household_members"."user_id") AND ("sl"."owner_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL))))));



ALTER TABLE "public"."household_members" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "item_comments: read shared" ON "public"."shared_item_comments" FOR SELECT USING (((EXISTS ( SELECT 1
   FROM "public"."grocery_lists" "gl"
  WHERE (("gl"."id" = "shared_item_comments"."list_id") AND ("gl"."user_id" = ( SELECT "auth"."uid"() AS "uid"))))) OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."list_id" = "shared_item_comments"."list_id") AND ("sl"."collaborator_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL))))));



CREATE POLICY "item_comments: user delete own" ON "public"."shared_item_comments" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "item_comments: user insert" ON "public"."shared_item_comments" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."item_variants" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "item_variants: owner read/write" ON "public"."item_variants" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."list_activity" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "list_activity: member insert" ON "public"."list_activity" FOR INSERT WITH CHECK ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."is_list_member"("list_id", ( SELECT "auth"."uid"() AS "uid")))));



CREATE POLICY "list_activity: member read" ON "public"."list_activity" FOR SELECT USING (("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."is_list_member"("list_id", ( SELECT "auth"."uid"() AS "uid"))));



ALTER TABLE "public"."list_items" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "list_items: delete" ON "public"."list_items" FOR DELETE USING (("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"])));



CREATE POLICY "list_items: insert" ON "public"."list_items" FOR INSERT WITH CHECK ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"]))));



CREATE POLICY "list_items: read" ON "public"."list_items" FOR SELECT USING (("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."is_list_member"("list_id", ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "list_items: update" ON "public"."list_items" FOR UPDATE USING (("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"]))) WITH CHECK (("public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text", 'editor'::"text"])));



ALTER TABLE "public"."list_shares" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "list_shares: leave or owner remove" ON "public"."list_shares" FOR DELETE USING ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) OR "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"])));



CREATE POLICY "list_shares: member read" ON "public"."list_shares" FOR SELECT USING ("public"."is_list_member"("list_id", ( SELECT "auth"."uid"() AS "uid")));



CREATE POLICY "list_shares: owner bootstrap" ON "public"."list_shares" FOR INSERT WITH CHECK ((("user_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("role" = 'owner'::"text") AND "public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "list_shares: owner update" ON "public"."list_shares" FOR UPDATE USING ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"])) WITH CHECK ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"]));



CREATE POLICY "presence: own delete" ON "public"."shared_list_presence" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "presence: own insert" ON "public"."shared_list_presence" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "presence: own update" ON "public"."shared_list_presence" FOR UPDATE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "presence: read" ON "public"."shared_list_presence" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "user_id") OR (EXISTS ( SELECT 1
   FROM "public"."grocery_lists" "gl"
  WHERE (("gl"."id" = "shared_list_presence"."list_id") AND ("gl"."user_id" = ( SELECT "auth"."uid"() AS "uid"))))) OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."list_id" = "shared_list_presence"."list_id") AND ("sl"."collaborator_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL))))));



CREATE POLICY "profiles: owner delete" ON "public"."clearlist_profiles" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "id"));



CREATE POLICY "profiles: owner insert" ON "public"."clearlist_profiles" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "id"));



CREATE POLICY "profiles: owner update" ON "public"."clearlist_profiles" FOR UPDATE USING ((( SELECT "auth"."uid"() AS "uid") = "id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "id"));



CREATE POLICY "profiles: read" ON "public"."clearlist_profiles" FOR SELECT USING ((( SELECT "auth"."uid"() AS "uid") IS NOT NULL));



ALTER TABLE "public"."purchase_history" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "purchase_history: owner read/write" ON "public"."purchase_history" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."purchase_items" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "purchase_items: owner read/write" ON "public"."purchase_items" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."receipt_scan_log" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."recipe_imports" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "recipe_imports: owner read/write" ON "public"."recipe_imports" USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."recipe_ingredients" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "recipe_ingredients: author delete" ON "public"."recipe_ingredients" FOR DELETE USING ((EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_ingredients"."recipe_id") AND ("r"."author_id" = ( SELECT "auth"."uid"() AS "uid"))))));



CREATE POLICY "recipe_ingredients: author insert" ON "public"."recipe_ingredients" FOR INSERT WITH CHECK ((EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_ingredients"."recipe_id") AND ("r"."author_id" = ( SELECT "auth"."uid"() AS "uid"))))));



CREATE POLICY "recipe_ingredients: author update" ON "public"."recipe_ingredients" FOR UPDATE USING ((EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_ingredients"."recipe_id") AND ("r"."author_id" = ( SELECT "auth"."uid"() AS "uid"))))));



CREATE POLICY "recipe_ingredients: read" ON "public"."recipe_ingredients" FOR SELECT USING (((EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_ingredients"."recipe_id") AND ("r"."author_id" = ( SELECT "auth"."uid"() AS "uid"))))) OR (EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_ingredients"."recipe_id") AND ("r"."is_public" = true) AND ("r"."deleted_at" IS NULL))))));



ALTER TABLE "public"."recipe_saves" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "recipe_saves: own delete" ON "public"."recipe_saves" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "recipe_saves: own insert" ON "public"."recipe_saves" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "recipe_saves: read" ON "public"."recipe_saves" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "user_id") OR (EXISTS ( SELECT 1
   FROM "public"."recipes" "r"
  WHERE (("r"."id" = "recipe_saves"."recipe_id") AND ("r"."is_public" = true))))));



ALTER TABLE "public"."recipes" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "recipes: author delete" ON "public"."recipes" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "author_id"));



CREATE POLICY "recipes: author insert" ON "public"."recipes" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "author_id"));



CREATE POLICY "recipes: author update" ON "public"."recipes" FOR UPDATE USING ((( SELECT "auth"."uid"() AS "uid") = "author_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "author_id"));



CREATE POLICY "recipes: read" ON "public"."recipes" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "author_id") OR (("is_public" = true) AND ("deleted_at" IS NULL))));



CREATE POLICY "scan_log: owner read" ON "public"."receipt_scan_log" FOR SELECT USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "scan_log: service_role insert" ON "public"."receipt_scan_log" FOR INSERT WITH CHECK ((( SELECT "auth"."role"() AS "role") = 'service_role'::"text"));



ALTER TABLE "public"."share_invites" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "share_invites: owner create" ON "public"."share_invites" FOR INSERT WITH CHECK ((("invited_by" = ( SELECT "auth"."uid"() AS "uid")) AND "public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"])));



CREATE POLICY "share_invites: owner read" ON "public"."share_invites" FOR SELECT USING ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"]));



CREATE POLICY "share_invites: owner revoke" ON "public"."share_invites" FOR DELETE USING ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"]));



CREATE POLICY "share_invites: owner update" ON "public"."share_invites" FOR UPDATE USING ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"])) WITH CHECK ("public"."has_list_role"("list_id", ( SELECT "auth"."uid"() AS "uid"), ARRAY['owner'::"text"]));



CREATE POLICY "shared_activity: read shared" ON "public"."shared_list_activity" FOR SELECT USING (((EXISTS ( SELECT 1
   FROM "public"."grocery_lists" "gl"
  WHERE (("gl"."id" = "shared_list_activity"."list_id") AND ("gl"."user_id" = ( SELECT "auth"."uid"() AS "uid"))))) OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."list_id" = "shared_list_activity"."list_id") AND ("sl"."collaborator_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL))))));



CREATE POLICY "shared_activity: user insert" ON "public"."shared_list_activity" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



ALTER TABLE "public"."shared_item_comments" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."shared_list_activity" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."shared_list_presence" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."shared_list_spending" ENABLE ROW LEVEL SECURITY;


ALTER TABLE "public"."shared_lists" ENABLE ROW LEVEL SECURITY;


CREATE POLICY "shared_lists: owner insert" ON "public"."shared_lists" FOR INSERT WITH CHECK ((("owner_id" = ( SELECT "auth"."uid"() AS "uid")) AND "public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "shared_lists: owner or self delete" ON "public"."shared_lists" FOR DELETE USING ((("owner_id" = ( SELECT "auth"."uid"() AS "uid")) OR ("collaborator_id" = ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "shared_lists: owner update" ON "public"."shared_lists" FOR UPDATE USING (("owner_id" = ( SELECT "auth"."uid"() AS "uid"))) WITH CHECK ((("owner_id" = ( SELECT "auth"."uid"() AS "uid")) AND "public"."is_list_owner"("list_id", ( SELECT "auth"."uid"() AS "uid"))));



CREATE POLICY "shared_lists: read" ON "public"."shared_lists" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "owner_id") OR (( SELECT "auth"."uid"() AS "uid") = "collaborator_id")));



CREATE POLICY "spending: own delete" ON "public"."shared_list_spending" FOR DELETE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "spending: own insert" ON "public"."shared_list_spending" FOR INSERT WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "spending: own update" ON "public"."shared_list_spending" FOR UPDATE USING ((( SELECT "auth"."uid"() AS "uid") = "user_id")) WITH CHECK ((( SELECT "auth"."uid"() AS "uid") = "user_id"));



CREATE POLICY "spending: read" ON "public"."shared_list_spending" FOR SELECT USING (((( SELECT "auth"."uid"() AS "uid") = "user_id") OR (EXISTS ( SELECT 1
   FROM "public"."grocery_lists" "gl"
  WHERE (("gl"."id" = "shared_list_spending"."list_id") AND ("gl"."user_id" = ( SELECT "auth"."uid"() AS "uid"))))) OR (EXISTS ( SELECT 1
   FROM "public"."shared_lists" "sl"
  WHERE (("sl"."list_id" = "shared_list_spending"."list_id") AND ("sl"."collaborator_id" = ( SELECT "auth"."uid"() AS "uid")) AND ("sl"."accepted_at" IS NOT NULL))))));



GRANT USAGE ON SCHEMA "public" TO "postgres";
GRANT USAGE ON SCHEMA "public" TO "anon";
GRANT USAGE ON SCHEMA "public" TO "authenticated";
GRANT USAGE ON SCHEMA "public" TO "service_role";



REVOKE ALL ON FUNCTION "public"."accept_invite"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."accept_invite"("p_token" "text") TO "authenticated";
GRANT ALL ON FUNCTION "public"."accept_invite"("p_token" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."check_scan_rate_limit"("p_user_id" "uuid", "p_device_token" "text", "p_daily_limit" integer) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."check_scan_rate_limit"("p_user_id" "uuid", "p_device_token" "text", "p_daily_limit" integer) TO "service_role";



GRANT ALL ON FUNCTION "public"."clearlist_stamp_modified"() TO "anon";
GRANT ALL ON FUNCTION "public"."clearlist_stamp_modified"() TO "authenticated";
GRANT ALL ON FUNCTION "public"."clearlist_stamp_modified"() TO "service_role";



GRANT ALL ON FUNCTION "public"."create_updated_at_trigger"("tbl" "text") TO "anon";
GRANT ALL ON FUNCTION "public"."create_updated_at_trigger"("tbl" "text") TO "authenticated";
GRANT ALL ON FUNCTION "public"."create_updated_at_trigger"("tbl" "text") TO "service_role";



REVOKE ALL ON FUNCTION "public"."grocery_lists_guard_owner_columns"() FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."grocery_lists_guard_owner_columns"() TO "anon";
GRANT ALL ON FUNCTION "public"."grocery_lists_guard_owner_columns"() TO "authenticated";
GRANT ALL ON FUNCTION "public"."grocery_lists_guard_owner_columns"() TO "service_role";



REVOKE ALL ON FUNCTION "public"."handle_new_user"() FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."handle_new_user"() TO "service_role";



REVOKE ALL ON FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) TO "authenticated";
GRANT ALL ON FUNCTION "public"."has_list_role"("p_list_id" "uuid", "p_user" "uuid", "p_roles" "text"[]) TO "service_role";



REVOKE ALL ON FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") TO "anon";
GRANT ALL ON FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") TO "authenticated";
GRANT ALL ON FUNCTION "public"."has_shared_write"("p_list_id" "uuid", "p_user" "uuid") TO "service_role";



GRANT ALL ON FUNCTION "public"."increment_recipe_import_count"() TO "anon";
GRANT ALL ON FUNCTION "public"."increment_recipe_import_count"() TO "authenticated";
GRANT ALL ON FUNCTION "public"."increment_recipe_import_count"() TO "service_role";



REVOKE ALL ON FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") TO "authenticated";
GRANT ALL ON FUNCTION "public"."is_list_member"("p_list_id" "uuid", "p_user" "uuid") TO "service_role";



REVOKE ALL ON FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") TO "authenticated";
GRANT ALL ON FUNCTION "public"."is_list_owner"("p_list_id" "uuid", "p_user" "uuid") TO "service_role";



REVOKE ALL ON FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") TO "anon";
GRANT ALL ON FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") TO "authenticated";
GRANT ALL ON FUNCTION "public"."is_shared_collaborator"("p_list_id" "uuid", "p_user" "uuid") TO "service_role";



REVOKE ALL ON FUNCTION "public"."preview_invite"("p_token" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."preview_invite"("p_token" "text") TO "authenticated";
GRANT ALL ON FUNCTION "public"."preview_invite"("p_token" "text") TO "service_role";
GRANT ALL ON FUNCTION "public"."preview_invite"("p_token" "text") TO "anon";



REVOKE ALL ON FUNCTION "public"."reserve_receipt_scan"("p_user" "uuid", "p_limit" integer) FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."reserve_receipt_scan"("p_user" "uuid", "p_limit" integer) TO "service_role";



REVOKE ALL ON FUNCTION "public"."set_display_name"("p_name" "text") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."set_display_name"("p_name" "text") TO "authenticated";
GRANT ALL ON FUNCTION "public"."set_display_name"("p_name" "text") TO "service_role";



GRANT ALL ON FUNCTION "public"."set_updated_at"() TO "anon";
GRANT ALL ON FUNCTION "public"."set_updated_at"() TO "authenticated";
GRANT ALL ON FUNCTION "public"."set_updated_at"() TO "service_role";



REVOKE ALL ON FUNCTION "public"."share_invites_before_write"() FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."share_invites_before_write"() TO "service_role";



REVOKE ALL ON FUNCTION "public"."share_list"("p_list_id" "uuid") FROM PUBLIC;
GRANT ALL ON FUNCTION "public"."share_list"("p_list_id" "uuid") TO "authenticated";
GRANT ALL ON FUNCTION "public"."share_list"("p_list_id" "uuid") TO "service_role";



GRANT ALL ON FUNCTION "public"."sync_recipe_save_count"() TO "anon";
GRANT ALL ON FUNCTION "public"."sync_recipe_save_count"() TO "authenticated";
GRANT ALL ON FUNCTION "public"."sync_recipe_save_count"() TO "service_role";



GRANT ALL ON TABLE "public"."budget_history" TO "anon";
GRANT ALL ON TABLE "public"."budget_history" TO "authenticated";
GRANT ALL ON TABLE "public"."budget_history" TO "service_role";



GRANT ALL ON TABLE "public"."clearlist_api_usage" TO "anon";
GRANT ALL ON TABLE "public"."clearlist_api_usage" TO "authenticated";
GRANT ALL ON TABLE "public"."clearlist_api_usage" TO "service_role";



GRANT ALL ON TABLE "public"."clearlist_profiles" TO "anon";
GRANT ALL ON TABLE "public"."clearlist_profiles" TO "authenticated";
GRANT ALL ON TABLE "public"."clearlist_profiles" TO "service_role";



GRANT ALL ON TABLE "public"."frequently_bought_together" TO "anon";
GRANT ALL ON TABLE "public"."frequently_bought_together" TO "authenticated";
GRANT ALL ON TABLE "public"."frequently_bought_together" TO "service_role";



GRANT ALL ON TABLE "public"."grocery_lists" TO "anon";
GRANT ALL ON TABLE "public"."grocery_lists" TO "authenticated";
GRANT ALL ON TABLE "public"."grocery_lists" TO "service_role";



GRANT ALL ON TABLE "public"."household_members" TO "anon";
GRANT ALL ON TABLE "public"."household_members" TO "authenticated";
GRANT ALL ON TABLE "public"."household_members" TO "service_role";



GRANT ALL ON TABLE "public"."purchase_history" TO "anon";
GRANT ALL ON TABLE "public"."purchase_history" TO "authenticated";
GRANT ALL ON TABLE "public"."purchase_history" TO "service_role";



GRANT ALL ON TABLE "public"."purchase_items" TO "anon";
GRANT ALL ON TABLE "public"."purchase_items" TO "authenticated";
GRANT ALL ON TABLE "public"."purchase_items" TO "service_role";



GRANT ALL ON TABLE "public"."item_purchase_frequency" TO "anon";
GRANT ALL ON TABLE "public"."item_purchase_frequency" TO "authenticated";
GRANT ALL ON TABLE "public"."item_purchase_frequency" TO "service_role";



GRANT ALL ON TABLE "public"."item_store_prices" TO "anon";
GRANT ALL ON TABLE "public"."item_store_prices" TO "authenticated";
GRANT ALL ON TABLE "public"."item_store_prices" TO "service_role";



GRANT ALL ON TABLE "public"."item_variants" TO "anon";
GRANT ALL ON TABLE "public"."item_variants" TO "authenticated";
GRANT ALL ON TABLE "public"."item_variants" TO "service_role";



GRANT ALL ON TABLE "public"."list_activity" TO "anon";
GRANT ALL ON TABLE "public"."list_activity" TO "authenticated";
GRANT ALL ON TABLE "public"."list_activity" TO "service_role";



GRANT ALL ON TABLE "public"."list_items" TO "anon";
GRANT ALL ON TABLE "public"."list_items" TO "authenticated";
GRANT ALL ON TABLE "public"."list_items" TO "service_role";



GRANT ALL ON TABLE "public"."list_shares" TO "anon";
GRANT ALL ON TABLE "public"."list_shares" TO "authenticated";
GRANT ALL ON TABLE "public"."list_shares" TO "service_role";



GRANT ALL ON TABLE "public"."monthly_item_prices" TO "anon";
GRANT ALL ON TABLE "public"."monthly_item_prices" TO "authenticated";
GRANT ALL ON TABLE "public"."monthly_item_prices" TO "service_role";



GRANT ALL ON TABLE "public"."receipt_scan_log" TO "anon";
GRANT ALL ON TABLE "public"."receipt_scan_log" TO "authenticated";
GRANT ALL ON TABLE "public"."receipt_scan_log" TO "service_role";



GRANT ALL ON TABLE "public"."recipe_imports" TO "anon";
GRANT ALL ON TABLE "public"."recipe_imports" TO "authenticated";
GRANT ALL ON TABLE "public"."recipe_imports" TO "service_role";



GRANT ALL ON TABLE "public"."recipe_ingredients" TO "anon";
GRANT ALL ON TABLE "public"."recipe_ingredients" TO "authenticated";
GRANT ALL ON TABLE "public"."recipe_ingredients" TO "service_role";



GRANT ALL ON TABLE "public"."recipe_saves" TO "anon";
GRANT ALL ON TABLE "public"."recipe_saves" TO "authenticated";
GRANT ALL ON TABLE "public"."recipe_saves" TO "service_role";



GRANT ALL ON TABLE "public"."recipes" TO "anon";
GRANT ALL ON TABLE "public"."recipes" TO "authenticated";
GRANT ALL ON TABLE "public"."recipes" TO "service_role";



GRANT ALL ON TABLE "public"."share_invites" TO "anon";
GRANT ALL ON TABLE "public"."share_invites" TO "authenticated";
GRANT ALL ON TABLE "public"."share_invites" TO "service_role";



GRANT ALL ON TABLE "public"."shared_item_comments" TO "anon";
GRANT ALL ON TABLE "public"."shared_item_comments" TO "authenticated";
GRANT ALL ON TABLE "public"."shared_item_comments" TO "service_role";



GRANT ALL ON TABLE "public"."shared_list_activity" TO "anon";
GRANT ALL ON TABLE "public"."shared_list_activity" TO "authenticated";
GRANT ALL ON TABLE "public"."shared_list_activity" TO "service_role";



GRANT ALL ON TABLE "public"."shared_list_presence" TO "anon";
GRANT ALL ON TABLE "public"."shared_list_presence" TO "authenticated";
GRANT ALL ON TABLE "public"."shared_list_presence" TO "service_role";



GRANT ALL ON TABLE "public"."shared_list_spending" TO "anon";
GRANT ALL ON TABLE "public"."shared_list_spending" TO "authenticated";
GRANT ALL ON TABLE "public"."shared_list_spending" TO "service_role";



GRANT ALL ON TABLE "public"."shared_lists" TO "anon";
GRANT ALL ON TABLE "public"."shared_lists" TO "authenticated";
GRANT ALL ON TABLE "public"."shared_lists" TO "service_role";



GRANT ALL ON TABLE "public"."user_spending_summary" TO "anon";
GRANT ALL ON TABLE "public"."user_spending_summary" TO "authenticated";
GRANT ALL ON TABLE "public"."user_spending_summary" TO "service_role";



GRANT ALL ON TABLE "public"."user_top_items" TO "anon";
GRANT ALL ON TABLE "public"."user_top_items" TO "authenticated";
GRANT ALL ON TABLE "public"."user_top_items" TO "service_role";



ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON SEQUENCES TO "postgres";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON SEQUENCES TO "anon";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON SEQUENCES TO "authenticated";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON SEQUENCES TO "service_role";






ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON FUNCTIONS TO "postgres";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON FUNCTIONS TO "anon";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON FUNCTIONS TO "authenticated";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON FUNCTIONS TO "service_role";






ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON TABLES TO "postgres";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON TABLES TO "anon";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON TABLES TO "authenticated";
ALTER DEFAULT PRIVILEGES FOR ROLE "postgres" IN SCHEMA "public" GRANT ALL ON TABLES TO "service_role";







