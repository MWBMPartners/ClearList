package com.mwbm.clearlist.core.data.cooking

import com.mwbm.clearlist.core.featureslogic.CookingRequest
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The one way into cooking (iOS `.cookingCover($request)`): the recipe page, the plan page, the bar above the tabs and a
 * timer's alert all [open] it, and the app's shell draws it over whatever shows. V2 only: with it off the shell draws
 * nothing.
 */
public class CookingLauncher {
    private val shown = MutableStateFlow<CookingRequest?>(null)

    /** What cooking is open with; null when it is closed. */
    public val request: StateFlow<CookingRequest?> get() = shown.asStateFlow()

    public fun open(request: CookingRequest = CookingRequest()) {
        shown.value = request
    }

    public fun close() {
        shown.value = null
    }

    public companion object {
        /** The extra a timer's alert opens the app with (iOS `CookingEngine.openKey`). */
        public const val OPEN_KEY: String = "clearlist.cooking.open"
    }
}
