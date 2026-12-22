package com.mwbm.clearlist.core.featureslogic

// The app's tabs and the ClearList V2 switch (iOS `UtilitiesShellTab.swift`; docs/clearlist-v2/ARCHITECTURE.md A1, A2). V1 shows
// Lists and Analytics; V2 shows Home, Lists and Groups, and opens Analytics as Insights.

/** A primary tab (iOS `ShellTab`). [LISTS] is the Lists screen, whose routes are older than V2's Home ([HOME]). */
public enum class ShellTab {
    LISTS,
    ANALYTICS,
    HOME,
    GROUPS,
    ;

    public companion object {
        public val V1: List<ShellTab> = listOf(LISTS, ANALYTICS)
        public val V2: List<ShellTab> = listOf(HOME, LISTS, GROUPS)

        public fun shown(v2: Boolean): List<ShellTab> = if (v2) V2 else V1
    }
}

/** The screen V2 opens on (BRIEF §2.1). Lists until the person chooses Home. */
public enum class StartScreen(
    public val raw: String,
) {
    LISTS("lists"),
    HOME("home"),
    ;

    public val tab: ShellTab get() = if (this == HOME) ShellTab.HOME else ShellTab.LISTS

    public companion object {
        public const val KEY: String = "clearlist.v2.startScreen"

        public fun fromRaw(raw: String): StartScreen? = entries.firstOrNull { it.raw == raw }
    }
}

/** The V2 switches: on this device, off by default. Anything that costs money or needs permission also has a server gate. */
public object V2Flags {
    public const val SHELL_KEY: String = "clearlist.v2.shell"

    /** Whether V2 is on: stored, in a build that offers it (release builds don't until the owner approves it). */
    public fun isShellOn(
        stored: Boolean,
        offered: Boolean,
    ): Boolean = offered && stored
}

/** Where a request for a tab lands (iOS `ShellRouting`). */
public object ShellRouting {
    public data class Landing(
        val tab: ShellTab,
        /** V2 has no Analytics tab: the request opens Insights over the current tab. */
        val opensInsights: Boolean = false,
    )

    public fun landing(
        wanted: ShellTab,
        current: ShellTab,
        v2: Boolean,
    ): Landing =
        when {
            wanted in ShellTab.shown(v2) -> Landing(wanted)
            wanted == ShellTab.ANALYTICS -> Landing(current, opensInsights = true)
            // V1 asked for a V2 tab (the switch was just turned off).
            else -> Landing(ShellTab.LISTS)
        }

    /**
     * The tab at launch. A waiting request (a widget, a notification, a link) is handled by the Lists tab, so it wins over the
     * start screen.
     */
    public fun initial(
        v2: Boolean,
        start: StartScreen,
        hasOpenRequest: Boolean,
    ): ShellTab = if (v2 && !hasOpenRequest) start.tab else ShellTab.LISTS
}
