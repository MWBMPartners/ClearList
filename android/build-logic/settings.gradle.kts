dependencyResolutionManagement {
    repositories {
        gradlePluginPortal()
        // AGP comes from Google Maven; only :android-convention asks for it.
        google {
            content {
                includeGroupByRegex("com\\.android.*")
                includeGroupByRegex("com\\.google.*")
                includeGroupByRegex("androidx.*")
            }
        }
        mavenCentral()
    }
    versionCatalogs {
        create("libs") { from(files("../gradle/libs.versions.toml")) }
    }
}

rootProject.name = "build-logic"
include(":convention")
// Separate from :convention so a build without an Android SDK never downloads AGP:
// Gradle builds this project only when a module applies one of its plugins.
include(":android-convention")
