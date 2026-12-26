package com.mwbm.clearlist.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.BySelector
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

/** The app under test (`:app`'s applicationId). */
internal const val PACKAGE_NAME: String = "ltd.mwbmpartners.clearlist"

/** The starter list every first launch makes (iOS `StarterGroceryList`; `AppLaunch`'s "Groceries"). */
private const val STARTER_LIST = "Groceries"

/** What the journeys add to it. */
private const val ITEM = "Milk"

/** How long a screen may take to appear on the emulator before the journey gives up. */
private const val WAIT_MS = 10_000L

/**
 * From a cold start to Home: on a fresh install the sign-in gate shows first, and "Continue Without Signing In" (iOS
 * ViewsAuthView.swift:153-155) opens the Lists tab, where the first launch has seeded Groceries. Signed out, so no
 * request reaches the backend. testTags are resource ids in the app (`testTagsAsResourceId`), as iOS's
 * accessibility identifiers are (inventory §6): a list row is `list-<name>`.
 */
internal fun MacrobenchmarkScope.reachHome() {
    val device = device
    val starter = By.res("list-$STARTER_LIST")
    val gate = By.text("Continue Without Signing In")
    device.wait(Until.hasObject(By.pkg(PACKAGE_NAME).depth(0)), WAIT_MS)
    if (!device.hasObject(starter) && device.wait(Until.hasObject(gate), WAIT_MS)) {
        device.findObject(gate).click()
    }
    check(device.wait(Until.hasObject(starter), WAIT_MS)) { "Home didn't show $STARTER_LIST" }
}

/**
 * Opens Groceries, adds an item the first time (an empty list never runs the rows' code), scrolls, and comes back to
 * Home. Back is the page's own: the system's only puts the keyboard away when it is up.
 */
internal fun MacrobenchmarkScope.openStarterList() {
    val device = device
    tap(By.res("list-$STARTER_LIST"))
    // The list's screen: its title, then its rows and chips (whatever the style draws).
    device.wait(Until.hasObject(By.text(STARTER_LIST)), WAIT_MS)
    if (!device.wait(Until.hasObject(By.res("item-toggle-$ITEM")), 1_000L)) {
        tap(By.res("add-item"))
        device.executeShellCommand("input text $ITEM")
        device.pressEnter()
        check(device.wait(Until.hasObject(By.res("item-toggle-$ITEM")), WAIT_MS)) { "$ITEM wasn't added" }
    }
    device.findObject(By.scrollable(true))?.let { list ->
        list.setGestureMargin(device.displayWidth / 10)
        list.scroll(Direction.DOWN, 1f)
        list.scroll(Direction.UP, 1f)
    }
    tap(By.desc("Back"))
    device.wait(Until.hasObject(By.res("list-$STARTER_LIST")), WAIT_MS)
}

/** Switches ClearList V2 on, at the foot of Settings, where the build offers it (`-Pclearlist.v2Offered=true`); it stays on. */
internal fun MacrobenchmarkScope.turnOnV2() {
    if (device.hasObject(By.res("recipes-button"))) return
    tap(By.desc("Settings"))
    device.wait(Until.hasObject(By.text("Done")), WAIT_MS)
    val switch = By.res("v2-shell")
    repeat(20) {
        if (!device.hasObject(switch)) {
            device.swipe(device.displayWidth / 2, device.displayHeight * 4 / 5, device.displayWidth / 2, device.displayHeight / 4, 10)
            device.waitForIdle()
        }
    }
    tap(switch)
    tap(By.text("Done"))
    check(device.wait(Until.hasObject(By.res("recipes-button")), WAIT_MS)) { "V2 didn't come on" }
}

/** The pages people open most: an item's details, Recipes, Receipts, Folders, Home and New List. */
internal fun MacrobenchmarkScope.visitPages() {
    fun visit(
        open: BySelector,
        shows: BySelector,
        close: BySelector,
    ) {
        tap(open)
        check(device.wait(Until.hasObject(shows), WAIT_MS)) { "Nothing opened: $shows" }
        device.waitForIdle()
        tap(close)
        device.waitForIdle()
    }
    tap(By.res("list-$STARTER_LIST"))
    visit(By.desc("$ITEM, details"), By.text("Item Details"), By.text("Done"))
    tap(By.desc("Back"))
    visit(By.res("recipes-button"), By.res("recipe-library"), By.desc("Back"))
    visit(By.res("receipts-button"), By.res("receipts-list"), By.desc("Back"))
    visit(By.text("Folders"), By.res("groups-home"), By.text("Home"))
    visit(By.res("home-settings"), By.text("Done"), By.text("Done"))
    tap(By.text("Lists"))
    visit(By.res("new-list"), By.res("new-list-name"), By.text("Cancel"))
}

private fun MacrobenchmarkScope.tap(what: BySelector) {
    checkNotNull(device.wait(Until.findObject(what), WAIT_MS)) { "Nothing to tap: $what" }.click()
}
