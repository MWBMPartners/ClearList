plugins {
    id("clearlist.kotlin.library")
}

// What the phone and the watch say to each other over the Wear OS Data Layer (iOS `WatchConnectivityService` and the
// Watch's `WatchConnectivityManager`): the lists snapshot, the queued ticks and their answers, and the watch's ordered
// queue. The phone app (`:app`) and the watch app (`:wear`) both build on it, so it stays small: `:core:common` only.
dependencies {
    api(project(":core:common"))
    implementation(libs.kotlinx.serialization.json)
    testImplementation(libs.kotlinx.coroutines.test)
    implementation(libs.kotlinx.coroutines.core)
}
