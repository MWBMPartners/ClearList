# D-002 · The V2 server changes come before testers use V2

**Date:** 2026-12-25

**Question:** Should the V2 database changes be applied before testers switch V2 on?

**Answer:** Yes: prepare them. Applying them to the live server needs a separate go-ahead showing what will run.

**Rules out:** Offering V2 in testing builds before the server has the changes (`offerV2=false` until then).

**Where:** `android/version.properties`, `android/docs/PLAY_TESTING.md` section 4 (issue #42)
