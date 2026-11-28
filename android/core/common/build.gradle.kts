plugins {
    id("clearlist.kotlin.library")
}

dependencies {
    // ServerBounds.place bounds the Place value type (holiday plan M4, docs/plans/designs/M4-places-weather.md §1.5).
    api(project(":core:model"))
}
