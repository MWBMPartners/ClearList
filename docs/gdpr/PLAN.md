# GDPR sweep: plan

Branch `claude/gdpr-sweep`, cut from `claude/smart-inbox` (`c716e23a`). The owner asked on 18 Dec 2026:

> Do a GDPR sweep: create tests with fake user accounts, personal info, receipts etc. and see how much of it is sufficiently sanitised. It needs to be 100% without removing important information. Repeat until it's GDPR safe but all of the functionality I want still works perfectly.

This is engineering verification against UK GDPR's principles (minimisation, purpose limitation, storage limitation, security, data subject rights). It is not legal advice; legal questions stay in `docs/universal-inbox/PRIVACY_REVIEW.md` §7 and §8.

## Done means

1. **Nothing leaks.** For every surface below, every fake person's identifiers (`supabase/tests/gdpr/personas.mjs`) are absent from what crosses our boundary, on the whole fake corpus. The scanner is `supabase/tests/gdpr/scan.mjs`.
2. **Nothing important is lost.** On the same corpus, the fields each feature needs still arrive. A receipt still gives its merchant, date, items and total; a booking its dates, places, times and reference; an invoice its payee and payment details. So the app still works for the person.
3. **Erasure is complete.** A fake account with data in every table leaves no canary behind after account deletion, other than what another person legitimately keeps. The inbox "Delete Smart Inbox Data" and retention purges work the same way. The export holds everything the person is owed.
4. Every finding is fixed, or recorded with a reason and an owner question, in `FINDINGS.md`. The full regressions stay green: backend, Deno check, Android check, web, and iOS build-for-testing plus Release.

## Method

**Canaries.** Six fake people, each with values of every kind:
- names (accented, hyphenated, Irish, Vietnamese);
- e-mails, phones in several countries and printed forms;
- home addresses and postcodes, dates of birth, passport and national numbers, an NHS number;
- cards, IBANs, sort codes and accounts;
- booking references, ticket and loyalty numbers;
- number plates, IP addresses;
- Article 9 phrases (health, religion).

The scanner finds each value however it is spaced, cased or punctuated, and errs towards reporting.

**Ratchet.** Each surface test keeps an explicit `KNOWN_LEAKS` and `KNOWN_LOSSES` list. A new leak or loss fails the test, and so does a listed one that has been fixed but is still listed. The sweep ends when every list is empty, or each remaining entry is an accepted, documented exception.

**Minimise without losing (decision G-D1).** Where a feature needs an identifier in its output, it is not simply blanked. Before a model call it is replaced by a typed placeholder, such as `⟦EMAIL_1⟧`, `⟦PHONE_1⟧`, `⟦NAME_1⟧` or `⟦REF_1⟧`. The map is kept in memory for that request only. Placeholders in the model's reply are restored before anything is stored. The provider never sees the value, and the person still gets it. Values no feature needs, such as card numbers, are masked for good: last four digits at most.

## Surfaces

| # | Surface | Where |
| --- | --- | --- |
| S-AI | Requests to the AI provider | inbox classify, extract, route-change, overnight batch (`_shared/inbox/prompts.ts`, `model.ts`); parse-receipt (receipt, bill, booking, mode scans: OCR text and image); trip-ai (`sanitize.ts`) |
| S-3P | Requests to other third parties | Apple Maps (`places/maps.ts`), WeatherKit (`weather/`), link fetches (`link-preview`, `_shared/safe-fetch`), APNs (`_shared/push.ts`), FCM (`_shared/fcm.ts`) |
| S-LOG | Logs | every `console.*` in the Edge functions, under the canary corpus; client logs (iOS `Logger`/`print`, Android `Log`) |
| S-DB | Storage and rights | account deletion, inbox delete-my-data, retention purge, export (inbox and account), what other members keep after someone leaves |
| S-DEV | On the device | what the apps send before any server code runs: images to parse-receipt and inbox, sidecar text, share-extension payloads; device logs |
| S-WEB | Website | third-party requests (fonts, analytics), invite tokens in URLs, the referrer policy |

## Working rules

The standing rules from the Smart Inbox run apply:
- **Branches.** Each agent works in its own worktree on a `local/gdpr-*` branch cut from `claude/gdpr-sweep`. The lead merges with `--no-ff`.
- **Migrations and deploys.** New migrations only; never edit one that is live. No deploys.
- **Tests and builds.** Never skip or weaken a test. Never run `./gradlew --stop`. iOS is compile-only, because the simulator is blocked (B1). Take the locks in `scratchpad/loop/{gradle,ios-build}.lock`.
- **Model calls.** No real model calls; recorded replies only.
- **Secrets.** No secrets in git.
