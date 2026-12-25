# D-005 · Android test releases are automated, from the Mac first

**Date:** 2026-12-25

**Question:** Can building and sending to Google Play be automated, from this Mac (preferred) or GitHub?

**Answer:** Yes, do it now and make it a standing rule. Reading: `scripts/play-testing.sh release` does the whole
release to internal testing, on the Mac; GitHub stays the fallback.

**Rules out:** Uploading by hand in Play Console as the normal way. Releasing to anything wider than internal
testing without the owner: the script has no path to it.

**Where:** `android/scripts/play-testing.sh`, `CLAUDE.md`, `android/docs/PLAY_TESTING.md` (issue #41)
