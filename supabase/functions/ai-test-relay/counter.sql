-- The relay's counter: calls and cost, in a schema of its own. Not a migration: run by hand before the relay is deployed and
-- removed by counter-drop.sql after it (README.md). relay-build.mjs fills in the three values in <angle brackets>. It reads
-- and changes nothing of ClearList's.
--
-- The one row is locked by each take's UPDATE, so requests at the same moment queue for it and the last one that fits is the
-- last one that passes. Both functions need the relay's own secret; the table keeps only its hash.
BEGIN;
CREATE SCHEMA ai_test_relay;
REVOKE ALL ON SCHEMA ai_test_relay FROM PUBLIC;
CREATE TABLE ai_test_relay.counter (
  one boolean PRIMARY KEY DEFAULT true CHECK (one),
  secret_sha256 text NOT NULL CHECK (secret_sha256 ~ '^[0-9a-f]{64}$'),
  until timestamptz NOT NULL,
  max_calls integer NOT NULL, max_micro_usd bigint NOT NULL,
  calls integer NOT NULL DEFAULT 0, micro_usd bigint NOT NULL DEFAULT 0
);
CREATE TABLE ai_test_relay.holds (id uuid PRIMARY KEY DEFAULT gen_random_uuid(), micro_usd bigint NOT NULL);
ALTER TABLE ai_test_relay.counter ENABLE ROW LEVEL SECURITY;
ALTER TABLE ai_test_relay.holds ENABLE ROW LEVEL SECURITY;
INSERT INTO ai_test_relay.counter (secret_sha256, until, max_calls, max_micro_usd) VALUES ('<secret_sha256>', '<until>', <max_calls>, 2500000);

CREATE FUNCTION public.ai_test_relay_take(p_secret text, p_micro_usd bigint) RETURNS uuid
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_id uuid;
BEGIN
  UPDATE ai_test_relay.counter c SET calls = c.calls + 1, micro_usd = c.micro_usd + p_micro_usd
  WHERE c.secret_sha256 = encode(sha256(convert_to(p_secret, 'UTF8')), 'hex') AND now() < c.until
    AND p_micro_usd > 0 AND c.calls < c.max_calls AND c.micro_usd + p_micro_usd <= c.max_micro_usd;
  IF NOT FOUND THEN RETURN NULL; END IF;
  INSERT INTO ai_test_relay.holds (micro_usd) VALUES (p_micro_usd) RETURNING id INTO v_id;
  RETURN v_id;
END;
$$;

-- What the call really cost replaces what was held for it, once.
CREATE FUNCTION public.ai_test_relay_settle(p_secret text, p_hold uuid, p_micro_usd bigint) RETURNS void
LANGUAGE plpgsql VOLATILE SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_held bigint;
BEGIN
  IF p_micro_usd IS NULL OR p_micro_usd < 0
     OR NOT EXISTS (SELECT 1 FROM ai_test_relay.counter c WHERE c.secret_sha256 = encode(sha256(convert_to(p_secret, 'UTF8')), 'hex')) THEN
    RETURN;
  END IF;
  DELETE FROM ai_test_relay.holds h WHERE h.id = p_hold RETURNING h.micro_usd INTO v_held;
  IF FOUND THEN UPDATE ai_test_relay.counter c SET micro_usd = c.micro_usd - v_held + p_micro_usd; END IF;
END;
$$;

REVOKE ALL ON FUNCTION public.ai_test_relay_take(text, bigint), public.ai_test_relay_settle(text, uuid, bigint) FROM PUBLIC, anon, authenticated, service_role;
GRANT EXECUTE ON FUNCTION public.ai_test_relay_take(text, bigint), public.ai_test_relay_settle(text, uuid, bigint) TO anon;
COMMIT;
NOTIFY pgrst, 'reload schema';
