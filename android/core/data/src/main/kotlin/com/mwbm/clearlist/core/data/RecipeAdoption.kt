package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.data.inbox.RecipeStore

/**
 * ClearList V2's library is every recipe on the device, on no list, so no list takes one with it
 * (docs/clearlist-v2/ARCHITECTURE.md A6; iOS `RecipeLibrary.adopt`): at launch, on coming to the foreground and before a
 * list is deleted. With V2 off nothing moves, and V1's rule that a list takes its recipes stays. Another account's recipes
 * stay on their list.
 */
public class RecipeAdoption(
    private val v2: V2Switch,
    private val recipes: RecipeStore,
    /** The current account's scope. */
    private val account: () -> String,
) {
    public suspend fun run() {
        if (v2.isOn) recipes.adopt(account())
    }
}
