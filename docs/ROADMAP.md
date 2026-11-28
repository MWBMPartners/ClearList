# Draft, not approved by Xavier (except Supporter monthly/annual prices, approved 28 Nov)

## Post-launch roadmap (in order)
1. Supporter subscription (StoreKit 2 and Play Billing, on-device entitlement), plus sending OCR text instead of the receipt photo for AI parsing.
2. UX tap cuts, one small PR right after the blockers. Tap cut 1: share opens the system sheet directly. Tap cut 2: receipt scan opens the camera directly. Then quick-add from Home in every style, live camera, and auto check-off with Undo.
3. Last price paid (estimatedPrice per unit; total = price x quantity).
4. Aisle editor: reorder only first, routes saved per store, manual order beats learned order.
5. On-device-only receipt toggle; spike on an on-device AI parser.
- "Where your data lives" ships alongside launch once Compliance approves the wording.

## Supporter plan (draft, not approved)
- Optional "help keep ClearList ad-free" subscription. No ads, no badge in v1, core features stay free.
- Perks: extra icons and themes plus higher AI limits (list and receipt scanning, grocery splitting). More recipe sharing and meal planning only once those ship.
- Free tier: 4 AI receipt scans a month, set by owner decision on 16 Oct 2026 (supabase/migrations/20261016120000_receipt_scan_allowance.sql). It is not part of the 28 Nov pricing approval. The remaining allowance is shown in the app. Monthly and annual.
- Optional proposed prompt after a check-off count, shown once and easy to dismiss. That count is not set in code yet.
- Pricing approved by Xavier 2026-11-28: £0.99/month, £8/year. Lifetime: undecided, not offered for now.
