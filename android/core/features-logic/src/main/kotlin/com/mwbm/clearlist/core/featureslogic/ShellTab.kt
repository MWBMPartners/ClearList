package com.mwbm.clearlist.core.featureslogic

// The app's tabs and the ClearList V2 switch (iOS `UtilitiesShellTab.swift`; docs/groups/DESIGN.md D48). Home, Lists and Folders
// are everyone's tabs; Analytics opens as Insights.

/** A primary tab (iOS `ShellTab`). [LISTS] is the Lists screen, whose routes are older than V2's Home ([HOME]). */
public enum class ShellTab {
    LISTS,
    ANALYTICS,
    HOME,
    GROUPS,
    ;

    public companion object {
        /** The tabs in the bar. Analytics isn't one: a request for it opens Insights. */
        public val BAR: List<ShellTab> = listOf(HOME, LISTS, GROUPS)
    }
}

/** The screen the app opens on (BRIEF §2.1). Lists until the person chooses Home. */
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

/** The V2 switch, for what V2 adds (D48): on this device, off by default. Anything that costs money or needs permission also has a server gate. */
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
        /** There is no Analytics tab: the request opens Insights over the current tab. */
        val opensInsights: Boolean = false,
    )

    public fun landing(
        wanted: ShellTab,
        current: ShellTab,
    ): Landing = if (wanted in ShellTab.BAR) Landing(wanted) else Landing(current, opensInsights = true)

    /**
     * The tab at launch. A waiting request (a widget, a notification, a link) is handled by the Lists tab, so it wins over the
     * start screen.
     */
    public fun initial(
        start: StartScreen,
        hasOpenRequest: Boolean,
    ): ShellTab = if (hasOpenRequest) ShellTab.LISTS else start.tab
}
