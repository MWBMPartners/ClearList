# ClearList for Android

A native Android version (Kotlin, Jetpack Compose) of ClearList: shared shopping and household lists. It uses the same Supabase backend as the iOS app ([MWBMPartners/ClearList](https://github.com/MWBMPartners/ClearList)), so iPhone and Android users can share one list live.

- **Plan:** [PLAN.md](PLAN.md)
- **Progress:** [STATUS.md](STATUS.md)
- **Server contract:** [docs/API_CONTRACT.md](docs/API_CONTRACT.md)
- **Sync algorithm:** [docs/SYNC_SPEC.md](docs/SYNC_SPEC.md)
- **iOS feature inventory:** [docs/IOS_FEATURE_INVENTORY.md](docs/IOS_FEATURE_INVENTORY.md)
- **Contributor rules:** [CLAUDE.md](CLAUDE.md)

## Build

Requires JDK 21.

```sh
./gradlew check                      # JVM modules: model, sync, network… (no Android SDK needed)
./gradlew :app:assembleDebug         # needs an Android SDK (local.properties sdk.dir or ANDROID_HOME)
```

Android modules are included automatically when an SDK is found, or when `-Pclearlist.android=true` is passed.
