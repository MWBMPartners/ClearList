// The SSRF-safe fetcher moved to _shared/safe-fetch/ (S1-09) so the Smart Inbox shares it. Kept here so the
// importers and tests of link-preview don't change.
export * from "../_shared/safe-fetch/fetch.ts";
