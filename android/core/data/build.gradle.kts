plugins {
    id("clearlist.kotlin.library")
    alias(libs.plugins.kotlin.serialization)
    // The in-memory store and scripted backend, shared with `:core:database`'s tests of the engine over Room.
    `java-test-fixtures`
}

dependencies {
    api(project(":core:sync"))
    api(project(":core:network"))
    testImplementation(libs.kotlinx.coroutines.test)
    // IosSettingsSourcesTest names the keys other modules own by their own constants.
    testImplementation(project(":core:features-logic"))
}

// IosSettingsSourcesTest reads the iOS app's Swift files (this repository's ios/), so a key iOS adds fails it here.
val iosSources = rootProject.layout.projectDirectory.dir("../ios/Clearlist")
tasks.withType<Test>().configureEach {
    inputs
        .files(fileTree(iosSources) { include("*.swift") })
        .withPropertyName("iosSources")
        .withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("clearlist.iosSources", iosSources.asFile.absolutePath)
}
