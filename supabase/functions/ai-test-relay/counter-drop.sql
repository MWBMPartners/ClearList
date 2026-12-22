-- Takes away everything counter.sql made, and nothing else.
BEGIN;
DROP FUNCTION IF EXISTS public.ai_test_relay_take(text, bigint);
DROP FUNCTION IF EXISTS public.ai_test_relay_settle(text, uuid, bigint);
DROP TABLE IF EXISTS ai_test_relay.holds;
DROP TABLE IF EXISTS ai_test_relay.counter;
DROP SCHEMA IF EXISTS ai_test_relay;
COMMIT;
NOTIFY pgrst, 'reload schema';
