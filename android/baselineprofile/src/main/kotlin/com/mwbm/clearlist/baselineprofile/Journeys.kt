package com.mwbm.clearlist.baselineprofile

import androidx.benchmark.macro.MacrobenchmarkScope
import androidx.test.uiautomator.By
import androidx.test.uiautomator.Direction
import androidx.test.uiautomator.Until

/** The app under test (`:app`'s applicationId). */
internal const val PACKAGE_NAME: String = "ltd.mwbmpartners.clearlist"

/** The starter list every first launch makes (iOS `StarterGroceryList`; `AppLaunch`'s "Groceries"). */
private const val STARTER_LIST = "Groceries"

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

/** Opens Groceries, scrolls its items and the add bar's chips into view, and comes back to Home. */
internal fun MacrobenchmarkScope.openStarterList() {
    val device = device
    device.findObject(By.res("list-$STARTER_LIST")).click()
    device.waitForIdle()
    // The list's screen: its title, then its rows and chips (whatever the style draws).
    device.wait(Until.hasObject(By.text(STARTER_LIST)), WAIT_MS)
    device.findObject(By.scrollable(true))?.let { list ->
        list.setGestureMargin(device.displayWidth / 10)
        list.scroll(Direction.DOWN, 1f)
        list.scroll(Direction.UP, 1f)
    }
    device.pressBack()
    device.wait(Until.hasObject(By.res("list-$STARTER_LIST")), WAIT_MS)
}
