# D-004 · The Android package name is ltd.mwbmpartners.clearlist

**Date:** 2026-12-25

**Question:** Can the Android package name match the domain, as the usual naming convention does?

**Answer:** Yes: `ltd.mwbmpartners.clearlist`, for the phone and watch apps, changed before anything was uploaded.

**Rules out:** `com.mwbm.clearlist` as the store identity; changing it after the first upload. The Kotlin code packages stay as they are. This does not change the Apple bundle ID.

**Where:** `android/app/build.gradle.kts`, `android/wear/build.gradle.kts`, `web/public/release.mjs` (issue #41)
