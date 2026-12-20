// A test-only INBOX_REF_KEY (SECURITY_REVIEW_P1.md P1-L14). Every test file that reaches reconciliation imports this
// first, so its reference hashes are HMACs under a known key, as inbox-worker's are under the real secret.
import { configureRefKey } from "../functions/_shared/inbox/reconcile.ts";

export const TEST_REF_KEY = "test-only-inbox-ref-key-0123456789abcdef";
configureRefKey(TEST_REF_KEY);
