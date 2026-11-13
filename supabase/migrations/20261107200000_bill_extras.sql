-- Bill extras (holiday plan M9.9 and M9.10, 12 November 2026).
--
-- M9.9, grocery splits: a grocery receipt scanned on a shared list can become
-- a bill whose lines are the receipt's and whose claims start from who each
-- matched item is for. receipt_id is the scanner's own receipt record's id
-- (receipts stay on their devices; nothing else of them comes here), so a
-- receipt is split at most once per list while that bill is live. It's set on
-- insert and never changes.
--
-- M9.10, "I didn't have any": a person says they had none of a line, so Split
-- the Rest Evenly leaves them out of it. The mark is the pair's claim row with
-- no parts and had_none set: the same key, policies, realtime and upsert as a
-- claim. People mark their own places; a bill's managers mark guests' and
-- former members' places, never another member's. A claim always wins: any
-- parts clear the mark, so an older app that claims the line (or runs Split
-- the Rest Evenly) simply overrides it.
--
-- Step A. Non-destructive: two columns with defaults, a partial unique index,
-- two triggers. Older apps never send the columns and pull claims with
-- parts > 0 only, so they never see a mark.

ALTER TABLE public.bills ADD COLUMN receipt_id uuid;
-- One live split per receipt and list. A deleted bill frees the receipt; a
-- closed one still counts. A second insert with another id is a 23505.
CREATE UNIQUE INDEX bills_one_per_receipt ON public.bills (list_id, receipt_id)
  WHERE receipt_id IS NOT NULL AND deleted_at IS NULL;

-- The insert's receipt_id stays, whoever writes the row.
CREATE FUNCTION public.bills_receipt_fixed() RETURNS trigger
LANGUAGE plpgsql SET search_path = '' AS $$
BEGIN
  NEW.receipt_id := OLD.receipt_id;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.bills_receipt_fixed() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER bills_receipt_fixed BEFORE UPDATE OF receipt_id ON public.bills
  FOR EACH ROW EXECUTE FUNCTION public.bills_receipt_fixed();

ALTER TABLE public.bill_claims
  ADD COLUMN had_none boolean NOT NULL DEFAULT false,
  ADD CONSTRAINT bill_claims_had_none_no_parts CHECK (NOT had_none OR parts = 0);

-- Runs after bill_claims_guard (a table's triggers fire in name order), so
-- the guard's refusals (not on the list, a closed or deleted bill, someone
-- else's place for a non-manager) come first and tell a stranger nothing more.
-- Only a mark being set is judged: an older manager app's {parts: 0} upsert
-- onto a member's marked row leaves the column out and keeps the mark.
CREATE FUNCTION public.bill_claims_had_none() RETURNS trigger
LANGUAGE plpgsql SECURITY DEFINER SET search_path = '' AS $$
DECLARE
  v_user uuid;
BEGIN
  IF NEW.parts > 0 THEN
    NEW.had_none := false;
    RETURN NEW;
  END IF;
  IF NEW.had_none AND auth.uid() IS NOT NULL AND (TG_OP = 'INSERT' OR NOT OLD.had_none) THEN
    SELECT p.user_id INTO v_user FROM public.bill_participants p WHERE p.id = NEW.participant_id;
    IF v_user IS NOT NULL AND v_user <> auth.uid() THEN
      RAISE EXCEPTION 'Only they can say they had none' USING ERRCODE = '42501';
    END IF;
  END IF;
  RETURN NEW;
END;
$$;
REVOKE ALL ON FUNCTION public.bill_claims_had_none() FROM PUBLIC, anon, authenticated;
CREATE TRIGGER bill_claims_had_none BEFORE INSERT OR UPDATE ON public.bill_claims
  FOR EACH ROW EXECUTE FUNCTION public.bill_claims_had_none();
