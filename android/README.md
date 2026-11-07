# ClearList for Android

A native Android version (Kotlin, Jetpack Compose) of ClearList: shared shopping and household lists. It uses the same Supabase backend as the iOS app, so iPhone and Android users can share one list live. The iOS app and the backend are in this repository too, in [`../ios/`](../ios/) and [`../supabase/`](../supabase/).

- **Plan:** [PLAN.md](PLAN.md)
- **Progress:** [STATUS.md](STATUS.md)
- **Server contract:** [docs/API_CONTRACT.md](docs/API_CONTRACT.md)
- **Sync algorithm:** [docs/SYNC_SPEC.md](docs/SYNC_SPEC.md)
- **iOS feature inventory:** [docs/IOS_FEATURE_INVENTORY.md](docs/IOS_FEATURE_INVENTORY.md)
- **Contributor rules:** [CLAUDE.md](CLAUDE.md)

## Build

Requires JDK 21. Run these from `android/`.

```sh
./gradlew check                      # JVM modules: model, sync, network… (no Android SDK needed)
./gradlew :app:assembleDebug         # needs an Android SDK (local.properties sdk.dir or ANDROID_HOME)
./gradlew connectedDebugAndroidTest  # with a device or emulator: the JVM modules' tests on ART (:compat:device), Keystore tests
./gradlew recordRoborazziDebug -Proborazzi.test.verify=false   # re-record screenshots after a deliberate visual change
./gradlew :app:assembleRelease       # R8-minified and checked (verifyReleaseR8Keeps), unsigned until D7
./gradlew :app:assembleRelease -Pclearlist.debugSignedRelease=true   # local only: debug-signed, to install on a device
./gradlew :app:generateBaselineProfile   # with the emulator: regenerates the app's baseline profile (docs/PERFORMANCE.md)
```

With an SDK, `check` also compares every screenshot test with its image in `src/test/screenshots/` and fails on any difference, and runs Android lint over the JVM modules' sources at the app's minSdk (`:compat:lint`).

Android modules are included automatically when an SDK is found, or when `-Pclearlist.android=true` is passed.
