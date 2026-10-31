# Performance: release build, R8, baseline profile, start-up

What M14c set up, what it measured, and what is left for a device. Commands run from `android/`, with JDK 21 and the SDK as in README.md.

## 1. The release build

`./gradlew :app:assembleRelease` builds a minified, shrunk, obfuscated app without any keystore:

| | Before M14c | After |
|---|---|---|
| R8 | off | `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-android-optimize.txt` + `app/proguard-rules.pro` |
| APK (`app/build/outputs/apk/release/`, unsigned) | 88.1 MB | 71.6 MB |
| `classes.dex` | (unshrunk, several dex files) | 8.9 MB, one dex |
| Checks | lint vital | lint vital + `verifyReleaseR8Keeps` (§2.1) |
| Baseline profile | the libraries' own (Compose and others ship theirs) | + the app's, once generated on a device (§3) |

What's left in the APK is mostly native code for four ABIs (61 MB: ML Kit's on-device text recognition, `libmlkit_google_ocr_pipeline.so`, 11 MB per ABI, and its barcode reader, `libbarhopper_v3.so`, 5 MB), then resources and the bundled fonts. Play delivers an app bundle split by ABI and density, so a phone downloads one ABI's libraries: `./gradlew :app:bundleRelease` and Play Console's size report give the real download size once signing exists (M14e).

**Signing.** Release signing is the owner's step (D7, M14e: Play App Signing with an upload key, never in git). Until then the release APK is `app-release-unsigned.apk`, which can't be installed. For a smoke run on the emulator or a phone, a local-only fallback signs it with this machine's debug key:

```sh
./gradlew :app:assembleRelease -Pclearlist.debugSignedRelease=true
adb install -r app/build/outputs/apk/release/app-release.apk
```

Never upload such a build (Play refuses debug-signed apps anyway). The baseline-profile plugin's own build types (`nonMinifiedRelease`, `benchmarkRelease`) are always debug-signed: they exist only to run on a device.

## 2. R8 and keep rules

R8 reads each library's own rules from its AAR or jar (Room, Hilt, kotlinx.serialization, Navigation, WorkManager, Glance, DataStore, Tink, CameraX, ML Kit, Firebase, OkHttp, Coil, …); the merged set is `app/build/outputs/mapping/release/configuration.txt`. `app/proguard-rules.pro` adds the app's own, each where the app or a library reaches app code by name:

| Rule | Why |
|---|---|
| `-keepattributes SourceFile,LineNumberTable` | Play's crash reports read through `mapping.txt` (uploaded with the bundle); line numbers stay mappable. |
| kotlinx.serialization (`-if @Serializable class com.mwbm.clearlist.** …`) | `serializer()` found by reflection: Navigation's type-safe routes look a route's serializer up from its class. The library's rules do the same; these pin it for the app's classes. |
| Room 3 `-keep class * extends androidx.room3.RoomDatabase { void <init>(); }` | `RoomDatabase` finds `ClearlistDatabase_Impl` by name (room3-runtime's own rule, repeated). |
| WorkManager workers (`com.mwbm.clearlist.** extends ListenableWorker`) | WorkManager stores a worker's class name in its database, which outlives an update: the widget's periodic refresh must keep its name across releases. |
| Glance (`ActionCallback` implementers, the `GlanceAppWidget`) | A placed widget's tap names its callback class; Glance records the widget's class by name. |

No rule for Tink: it is used only through `AndroidKeystore` (an AES-GCM key in the Android Keystore, `KeystoreSecretKey`), so no keyset is serialised or parsed, and Tink's own rules (its `-dontwarn`s among them) cover the rest. None for DataStore and Glance's protocol buffers either: their libraries keep the messages' fields, and §2.1 checks they did. CameraX and ML Kit need nothing of the app's: their registrars are found through the manifest, which §2.1 checks too.

### 2.1 `verifyReleaseR8Keeps`: the check

`./gradlew :app:assembleRelease` (and `bundleRelease`) runs `:app:verifyReleaseR8Keeps` after R8 (build-logic's `R8KeepCheckPlugin`, `VerifyR8KeepsTask`, `R8KeepCheck`). It reads R8's input (every class of the release app, the app's and its libraries', with ASM), what R8 wrote beside its mapping (`mapping.txt`, `seeds.txt` and `usage.txt`: R8's `-printmapping`, `-printseeds` and `-printusage`, which AGP turns on), and the merged manifest, and fails the build when:
- a `@Serializable` class of the app survives without its `Companion` field, `INSTANCE`, or `serializer()` under their own names;
- `ClearlistDatabase_Impl` is renamed or loses the constructor Room calls;
- a worker or a Glance `ActionCallback` is renamed or loses the constructor WorkManager or Glance calls;
- a class the manifest names (a component, or a `meta-data` name: Firebase's and ML Kit's registrars, androidx.startup's initializers) is renamed or removed;
- a protocol-buffers-lite message (DataStore's preferences file, Glance's state) loses or renames a field, which protobuf-lite reads by name.

Its report is `app/build/reports/r8/release/keeps.txt`; for M14c's build it read 38,764 input classes and checked 42 `@Serializable` classes, the Room database, the widget's worker, its Glance callback, 59 classes the manifest names and 13 protobuf messages. `R8KeepCheckTest` (build-logic, run by `check`) shows each failure it catches. R8 leaves a member it neither renamed nor retyped out of `mapping.txt`, so the check takes a member missing there as kept unless `usage.txt` (`-printusage`) lists it as removed. What it can't see: code reached by a name built at run time from data. The app has none (no `Class.forName`, no `ServiceLoader`, no `::class.simpleName` in shipped code, checked in M14c); a smoke run of the release build on a device (§5) covers the rest.

## 3. Baseline profile

`:baselineprofile` (`com.android.test` on `:app`, the `androidx.baselineprofile` plugin 1.5.0, Macrobenchmark and UI Automator) has two classes:
- `BaselineProfileGenerator`: a cold start, "Continue without signing in" on a fresh install, Home with the starter Groceries, opening it, scrolling, back. Signed out, so nothing reaches the backend.
- `StartupBenchmarks`: cold start to Home and opening Groceries, each without compilation and with the profile.

The app applies the consumer side (`dexLayoutOptimization` puts the start-up profile's classes first in the dex) and ships `androidx.profileinstaller` 1.4.1, which installs the profile on phones that don't get it from Play. Nothing is generated during a build (`automaticGenerationDuringBuild = false`): the profile is generated on a device and committed, and every release build after that ships it. The plugin adds two build types to `:app`, `nonMinifiedRelease` (for generating) and `benchmarkRelease` (for measuring; minified, so `verifyBenchmarkReleaseR8Keeps` runs for it too), both signed with the debug key; `check` doesn't build or run them.

**To generate** (the main checkout, with the emulator running and only it attached):

```sh
adb uninstall com.mwbm.clearlist   # a fresh install, so the journey starts at the sign-in gate (this deletes the emulator's app data)
./gradlew :app:generateBaselineProfile
```

It builds `:app`'s `nonMinifiedRelease` and `:baselineprofile`'s test APK, installs both, runs `BaselineProfileGenerator` and writes `app/src/release/generated/baselineProfiles/baseline-prof.txt` and `startup-prof.txt`. Check both are non-empty and mention `com/mwbm/clearlist`, then commit them. (Skipping the uninstall works too: the journey also starts from a signed-out Home that has Groceries; a signed-in account or a renamed Groceries makes it fail with "Home didn't show Groceries".) Then:

```sh
./gradlew :app:assembleRelease          # now with the app's profile: the APK's assets/dexopt/baseline.prof grows
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
```

The second measures cold start and opening a list with and without the profile (on an emulator only the comparison means anything; the results are in the test output and `baselineprofile/build/outputs/connected_android_test_additional_output/`). Don't run a bare `./gradlew connectedCheck` with a device attached: it would run `:baselineprofile`'s journeys too, which replace the installed app.

## 4. Start-up

The path from tap to first frame, as M14c read it:

1. `ClearlistApp.onCreate` → Hilt injects `RestoreAtLaunch`, `DueReminders`, `ListReminders`, `WidgetUpdates`, `LauncherShortcuts`. Making them makes `AuthClient` (which restores the session from the sealed secrets: a DataStore read and an AES-GCM decryption in the Android Keystore), the preference store (sync state: the device file and one per account), the settings (two files) and the Room database object (not opened: Room opens on its first query, off the main thread). Then the notification channels (binder calls) and the four `follow` collectors, which suspend at once.
2. `MainActivity.onCreate` → the shell's view model reads the style and Light & Dark from the settings for the first frame's theme; Compose draws the gate or Home.
3. `AppStartup` (iOS's `.task`) runs after, off the first frame: the engine, the starter list, maintenance, the personal backup, invites, push.

**What M14c changed.** The three stores were each read with `runBlocking` on the main thread, one after another, as Hilt made them. `StorageOpening` now starts all three reads on the storage threads the moment the first is needed, and the two files of the settings and the preference store's files are read at once too: the main thread waits for the slowest read, not the sum, and the Keystore decryption overlaps the DataStore reads. `StorageOpeningTest` pins it (the three reads run together, off the caller's thread; each store is read once; a failed secrets warm-up holds nothing up; a failed read fails where it's asked for, as before).

**What remains on the main thread.**
- Waiting for the stores at the first injection (the slowest of a few kilobytes' reads). Taking it off entirely would mean a first frame without the person's style (a splash held by `setKeepOnScreenCondition` until the settings are read) or settings read asynchronously everywhere; iOS reads UserDefaults synchronously at launch too. Measure with a trace (below) before deciding.
- `RestoredInstall`'s marker check (a few `File.exists` and one `createNewFile`), which must come before any store opens.
- Creating the notification channels (binder calls; Android needs them before the first notification).

**To trace on the emulator:** `adb shell am start -W -S com.mwbm.clearlist/.MainActivity` (TotalTime) on a release build, or Android Studio's System Trace of a cold start, looking for `runBlocking` under `Hilt_ClearlistApp.onCreate`; `StartupBenchmarks` gives the same with and without the profile.

## 5. Release smoke run (emulator)

After §1's debug-signed install: launch cold; Continue without signing in; open Groceries, add, tick and delete an item (Undo); New List; Settings (each section, Credits ▸ Open-Source Libraries, About ▸ Privacy Policy); Analytics and Receipts; the barcode scanner and the receipt scanner's camera; place the widget and tap a row; a launcher shortcut; share text to "Add to Clearlist". Then `adb logcat -d | grep -E 'ClassNotFound|NoSuchMethod|NoSuchField|SerializationException|Unable to instantiate|AndroidRuntime'` should find nothing.

## 6. Left for later

- `io.ktor:ktor-client-*` is declared by `:core:network` but no code uses it (the client is OkHttp itself); R8 removes it from the release app, but it still costs build time and appears in Credits' library list. Removing the dependency is a one-line change with Credits' notices re-checked.
