-- Smart Inbox: Haiku reads every item (the owner, 22 December 2026).
-- Sonnet 5.5 for everything becomes Haiku 5.5 to classify and extract, with no second reading. To have Sonnet 5.6 read
-- again what Haiku isn't sure about, set model_escalate = 'claude-sonnet-5-6' (supabase/ROLLOUT.md, "Haiku").
--
-- Deploy inbox-worker from the same release BEFORE applying this: the worker live today reads an unsure item no second
-- time either, but it hasn't been tested with Haiku as its only model.
--
-- Only a row still at its shipped values changes: models the owner has set by hand stay. No limit, cap or price changes.

ALTER TABLE public.clearlist_inbox_ops
  ALTER COLUMN model_classify SET DEFAULT 'claude-haiku-5-5',
  ALTER COLUMN model_extract SET DEFAULT 'claude-haiku-5-5';

UPDATE public.clearlist_inbox_ops SET model_classify = 'claude-haiku-5-5', model_extract = 'claude-haiku-5-5'
WHERE model_classify = 'claude-sonnet-5-5' AND model_extract = 'claude-sonnet-5-5' AND model_escalate IS NULL;
