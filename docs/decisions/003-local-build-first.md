# D-003 · Android builds are made on the Mac, with GitHub as the fallback

**Date:** 2026-12-25

**Question:** Where are Android releases built?

**Answer:** On the development Mac first; GitHub Actions is the fallback, using the same script. GitHub billing has been fixed.

**Rules out:** GitHub-only builds; a second build path that differs from the local one.

**Where:** `android/scripts/play-testing.sh`, `.github/workflows/android-play.yml` (issue #41)
