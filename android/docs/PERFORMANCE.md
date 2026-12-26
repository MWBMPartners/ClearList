# Performance: release build, R8, baseline profile, start-up

What M14c set up, what it measured, and what is left for a device. Commands run from `android/`, with JDK 21 and the SDK as in README.md.

## 1. The release build

`./gradlew :app:assembleRelease` builds a minified, shrunk, obfuscated app without any keystore:

| | Before M14c | After |
|---|---|---|
| R8 | off | `isMinifyEnabled = true`, `isShrinkResources = true`, `proguard-android-optimize.txt` + `app/proguard-rules.pro` |
| APK (`app/build/outputs/apk/release/`, unsigned) | 88.1 MB | 71.6 MB (71.9 MB with M13d's code and the app's profile, debug-signed) |
| `classes.dex` | (unshrunk, several dex files) | 8.9 MB, one dex; with the start-up profile, 3.4 MB of start-up classes first and 6.3 MB in `classes2.dex` (§3) |
| Checks | lint vital | lint vital + `verifyReleaseR8Keeps` (§2.1) |
| Baseline profile | the libraries' own (Compose and others ship theirs) | + the app's, generated on the emulator (§3): `assets/dexopt/baseline.prof`, 16 KB |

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
- `BaselineProfileGenerator`: two journeys, signed out, so nothing reaches the backend. The first is the start-up: a cold start, "Continue Without Signing In" on a fresh install, the starter Groceries, opening it, adding Milk the first time, scrolling, back. The second (since 26 December 2026) switches ClearList V2 on in Settings and opens an item's details, Recipes, Receipts, Folders, Home, Settings and New List; it isn't in the start-up profile.
- The Smart Inbox shows only to someone signed in, so no journey reaches it: `app/src/main/baseline-prof.txt` names its package by hand.
- `StartupBenchmarks`: cold start to Home and opening Groceries, each without compilation and with the profile.

The app applies the consumer side (`dexLayoutOptimization` puts the start-up profile's classes first in the dex) and ships `androidx.profileinstaller` 1.4.1, which installs the profile on phones that don't get it from Play. Nothing is generated during a build (`automaticGenerationDuringBuild = false`): the profile is generated on a device and committed, and every release build after that ships it. The plugin adds two build types to `:app`, `nonMinifiedRelease` (for generating) and `benchmarkRelease` (for measuring; minified, so `verifyBenchmarkReleaseR8Keeps` runs for it too), both signed with the debug key; `check` doesn't build or run them.

**To generate** (the main checkout, with the emulator running and only it attached):

```sh
adb uninstall ltd.mwbmpartners.clearlist   # a fresh install, so the journey starts at the sign-in gate (this deletes the emulator's app data)
./gradlew :app:generateBaselineProfile -Pclearlist.v2Offered=true   # without it Settings has no V2 switch and the second journey stops
```

It builds `:app`'s `nonMinifiedRelease` and `:baselineprofile`'s test APK, installs both, runs `BaselineProfileGenerator` and writes `app/src/release/generated/baselineProfiles/baseline-prof.txt` and `startup-prof.txt`. Check both are non-empty and mention `com/mwbm/clearlist`, then commit them. (Skipping the uninstall works too: the journey also starts from a signed-out Home that has Groceries; a signed-in account or a renamed Groceries makes it fail with "Home didn't show Groceries".) Then:

```sh
./gradlew :app:assembleRelease          # now with the app's profile: the APK's assets/dexopt/baseline.prof grows
./gradlew :baselineprofile:connectedBenchmarkReleaseAndroidTest \
  -Pandroid.testInstrumentationRunnerArguments.androidx.benchmark.suppressErrors=EMULATOR
```

The second measures cold start and opening a list with and without the profile (on an emulator only the comparison means anything; the results are in the test output and `baselineprofile/build/outputs/connected_android_test_additional_output/`). Don't run a bare `./gradlew connectedCheck` with a device attached: it would run `:baselineprofile`'s journeys too, which replace the installed app. Generating also runs `StartupBenchmarks` once and reports its four tests as failed: they are assumption failures (`MacrobenchmarkRule` skips itself while a profile is collected), and the build passes.

**Generated again (2026-12-26)**, for V2: the first profile was older than Folders, the inbox and the item rows, and had no rule for any of them. Same device, from a fresh install; the run took 11.5 minutes. `baseline-prof.txt` has 46,107 rules, 16,026 of them the app's; `startup-prof.txt`, the first journey's, 40,447. Measured on the emulator against the October profile, the same app otherwise, three rounds each in turn with nothing else running: a cold start took a median of 712 ms against 762 (24 starts each; two rounds of three were quicker, one was level), and the slowest 1% of frames while touring the tabs and Recipes 73 ms against 77 (9 tours each; graphics there are software, so frames say little). It adds 4 KB to the app.

**Generated (2026-10-31, iteration 112)** on `ClearList_Pixel_9_API_37` (API 37, arm64, software rendering) from a fresh install, `--max-workers=3`. The journey ran as written: UI Automator found "Continue Without Signing In", `list-Groceries` and the way back, and the run took 3.5 minutes. `baseline-prof.txt` has 31,925 rules, 6,339 of them the app's (`com/mwbm/clearlist`), most in `:core:data`, `:feature:listdetail`, `:feature:home`, `:core:features-logic`, Hilt's graph (`di/`), Room's DAOs and the shell. `startup-prof.txt` is the same file, as the whole journey counts as start-up (`includeInStartupProfile = true`), so opening a list's classes sit in the first dex too. On a fresh install the starter Groceries is empty, so the journey (and `StartupBenchmarks`' list opening) opens an empty list: the rows' code isn't in the profile (§6).

### 3.1 Measured on the emulator (indicative only)

An emulator's numbers aren't a phone's: the CPU is shared with the Mac, the GPU is software (SwiftShader/lavapipe), and the Mac's load average was 25 to 40 throughout, from other builds. Only the comparison between modes might mean something, and here even that is lost in the noise. Measure on a real phone before deciding anything (the same Gradle command, without `suppressErrors`).

`StartupBenchmarks` (`benchmarkRelease`, 10 iterations each, run one after another as the class orders them):

| | Without compilation | With the baseline profile |
|---|---|---|
| Cold start to Home, `timeToInitialDisplayMs` | min 1,057 · median 2,533 · max 4,249 | min 1,599 · median 3,753 · max 5,098 |
| Opening Groceries, `frameDurationCpuMs` P50 / P90 / P99 | 99.8 / 178.7 / 310.4 | 114.2 / 257.6 / 402.1 |
| Opening Groceries, `frameOverrunMs` P50 / P90 / P99 | 120.7 / 220.8 / 339.4 | 140.7 / 313.4 / 480.6 |
| Frames drawn, median | 21.5 | 17 |

The profiled runs came first (00:34–00:38) and the uncompiled ones last (00:39–00:43), while the Mac's load fell, so the profile looks slower than no compilation. To take the drift out, the same release APK was started cold 8 times in each mode, alternating (`am start -W`'s TotalTime; a mode switch is `cmd package compile -f -m verify`, or `--reset`, ProfileInstaller's `INSTALL_PROFILE` broadcast and `-m speed-profile`, as Macrobenchmark does): without compilation min 1,724 · median 2,942 · max 4,061 ms; with the profile min 1,893 · median 2,498 · max 3,272 ms. The profile's runs are steadier and their median 15% lower, but the spread of each mode covers the other's. Nothing here says the profile hurts, and nothing proves how much it helps.

## 4. Start-up

The path from tap to first frame, as M14c read it:

1. `ClearlistApp.onCreate` → Hilt injects `RestoreAtLaunch`, `DueReminders`, `ListReminders`, `WidgetUpdates`, `LauncherShortcuts`. Making them makes `AuthClient` (which restores the session from the sealed secrets: a DataStore read and an AES-GCM decryption in the Android Keystore), the preference store (sync state: the device file and one per account), the settings (two files) and the Room database object (not opened: Room opens on its first query, off the main thread). Then the notification channels (binder calls) and the four `follow` collectors, which suspend at once.
2. `MainActivity.onCreate` → the shell's view model reads the style and Light & Dark from the settings for the first frame's theme; Compose draws the gate or Home.
3. `AppStartup` (iOS's `.task`) runs after, off the first frame: the engine, the starter list, maintenance, the personal backup, invites, push.

**What M14c changed.** The three stores were each read with `runBlocking` on the main thread, one after another, as Hilt made them. `StorageOpening` now starts all three reads on the storage threads the moment the first is needed, and the two files of the settings and the preference store's files are read at once too: the main thread waits for the slowest read, not the sum, and the Keystore decryption overlaps the DataStore reads. `StorageOpeningTest` pins it (the three reads run together, off the caller's thread; each store is read once; a failed secrets warm-up holds nothing up; a failed read fails where it's asked for, as before).

**Traced on the emulator (iteration 112).** One cold start of the debug-signed release, profile compiled (`speed-profile`), recorded with `atrace` (am, wm, gfx, view, dalvik, res, aidl, binder_driver, sched) and read with a script that follows the main thread's slices, its scheduling states, who woke it and the binder calls it made. The launch (system_server's `launching:` slice) took 3.18 s; tracing itself slows it (TotalTime 3.94 s).
- 0.33 s before the process exists, then 0.56 s to `bindApplication` (the zygote's fork, `attachApplication` waiting on system_server 142 ms).
- `bindApplication`, 635 ms: the framework's own work is about 300 ms (font map 55, configuration 65, the dex and its app image 44, graphics 28 ms); androidx.startup 54 ms (WorkManager 14, ProfileInstaller 18 ms, 15 of them a service lookup); then `ClearlistApp.onCreate`, about 100 ms and nearly all of it running (Hilt's graph): it waited 5 ms for the stores (woken by a storage thread) and 7.5 ms for `createNotificationChannels`.
- `activityStart`, 457 ms, mostly waiting on system_server (`createBaseActivityResources` 95 ms, settings-provider reads and service lookups); `MainActivity.onCreate` 65 ms.
- `activityResume`, 344 ms, 300 of them waiting for the RenderThread to start (software GL); the first frame 587 ms (Compose's first composition 57 ms, measure 74 ms, then software drawing).

On the emulator, then, the app's own start-up is about a tenth of the launch. A cold start after `am force-stop` (as here and in Macrobenchmark) also gets `BOOT_COMPLETED`, which Android 15+ sends an app leaving the stopped state; the two boot receivers (reminders, geofences) took under 1 ms of the main thread.

**With a secret stored** (a personal Anthropic key saved in Settings ▸ Receipt AI; a signed-in session is the same case, needing D4): the warm-up did its work on a storage thread as designed, the Keystore's key lookup (78 ms, keystore2's first call since boot), `createOperation`, `updateAad`, `update` and `finish`, 150 ms in all; but the main thread blocked 157 ms in `ClearlistApp.onCreate` until it finished. `AuthClient` reads its session in its constructor (`store.loadState()`), as Hilt makes it, and that read joins the warm-up's. The key read back after the cold start (Settings ▸ Receipt AI showed it Active), so the release build's Keystore path works. With no secret the file is empty, no Keystore call is made, and the wait is the 5 ms above.

**What remains on the main thread.**
- Waiting for the stores at the first injection, which in practice is waiting for the secrets' Keystore decryption whenever there is a session or a key: 157 ms on the loaded emulator. A phone does it in its TEE, so measure there. Taking it off means `AuthClient` not reading the session as it's made: the account state read asynchronously, with the gate or Home shown once it's known (a splash held by `setKeepOnScreenCondition`). iOS reads the Keychain synchronously at launch, so this would go further than iOS; decide after measuring on a phone (**owner decision** if it's large).
- `RestoredInstall`'s marker check (a few `File.exists`, and one `createNewFile` on the first launch only), which must come before any store opens.
- Creating the notification channels (7.5 ms in the trace; Android needs them before the first notification).

**To trace on the emulator:** `adb shell am start -W -S ltd.mwbmpartners.clearlist/com.mwbm.clearlist.MainActivity` (TotalTime) on a release build, or `adb shell atrace --async_start -b 65536 -a ltd.mwbmpartners.clearlist am wm gfx view dalvik res aidl binder_driver sched`, a cold start, then `atrace --async_stop` with the same arguments into a file (Perfetto's UI opens it, or Android Studio's System Trace); `StartupBenchmarks` writes a Perfetto trace for every iteration beside its results.

## 5. Release smoke run (emulator)

After §1's debug-signed install: launch cold; Continue Without Signing In; open Groceries, add, tick and delete an item (Undo); New List; Settings (each section, Credits ▸ Open-Source Libraries, About ▸ Privacy Policy); Analytics and Receipts; the barcode scanner and the receipt scanner's camera; place the widget and tap a row; a launcher shortcut; share text to "Add to ClearList". Then `adb logcat -d | grep -E 'ClassNotFound|NoSuchMethod|NoSuchField|SerializationException|Unable to instantiate|FATAL'` and the crash buffer (`adb logcat -b crash -d`) should find nothing.

**Run (2026-10-31, iteration 112)** on `ClearList_Pixel_9_API_37`, the release built with the app's profile, R8 and `verifyReleaseR8Keeps` (39,870 input classes; 42 `@Serializable` classes, the Room database, the widget's worker and Glance callback, 61 classes the manifest names, 13 protobuf messages, all kept), installed fresh:
- the sign-in gate, Continue Without Signing In, Home with Groceries;
- Groceries: Milk and Bread typed, Pumpkin from a chip, Milk ticked into Collected, Bread swiped away and back with Undo (4 s window); New List "Weekend party" created and opened;
- Settings, every section to the foot (Account, Appearance, Shopping, Features, Receipt AI, AI & Automation, Travel, Lists, Data, About); Credits ▸ Open-Source Libraries listed every library (the licence report decodes) and one opened its licence; About ▸ Privacy Policy opened Chrome on clearl1st.mwbm.io/privacy; a personal Anthropic key saved, and read back after a cold start (above);
- Analytics (Overview, Spending, Categories, Stores) and Receipts; the barcode scanner after the camera prompt, with CameraX's preview; Scan Receipt ▸ Scan Paper Receipt, a photo taken, Retake, Cancel (no receipt was read, so nothing went to a server);
- the widget placed from the picker (2 × 2, Groceries' ring), resized to the list, a row ticked from the home screen (Glance's callback), its header opening Groceries;
- the static Start Shopping shortcut from the launcher, the three dynamic ones and a pinned copy (M13c, STATUS iteration 113);
- text shared from the system share sheet to Clearlist ("Pears, Lemons"), both added to Groceries.

The grep and the crash buffer were empty across the run, and again for a second fresh install kept whole in logcat (first launch, Continue without signing in, an item added, a link from Chrome). The app's only warnings were Android's `Bundle` type warnings when Chrome opened a link (the push-tap check read every extra as text; iteration 113) and CameraX's about the emulator's camera. No R8 keep gap found, so `verifyReleaseR8Keeps` needed nothing new.

## 6. Left for later

- Measure on a real phone: `StartupBenchmarks` without `suppressErrors`, and the main thread's wait for the secrets' Keystore decryption with a session stored (§4); the emulator's numbers decide nothing.
- Generate the profile again after a change to what opens first, or a new page people open often, preferably on a phone.
- (Done, simplification B1) `io.ktor:ktor-client-*` was declared by `:core:network` but no code used it (the client is OkHttp itself); it is removed, and Credits' library list no longer shows it.
