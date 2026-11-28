package com.mwbm.clearlist.shell

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.mwbm.clearlist.core.data.GrocerySplitRequest
import dagger.hilt.android.lifecycle.HiltViewModel
import java.util.UUID
import javax.inject.Inject

/**
 * The grocery split sheet Receipt details asked for (holiday plan M9.9, docs/plans/designs/M9d-grocery-splits-optout-price.md §1.7.3),
 * kept over a configuration change (a rotation, a fold, a change of Dark Mode or text size), as iOS's sheet stays up: the request holds
 * the list and the receipt as values, which saved state can't, and the sheet's own view models outlive the change, so the editor keeps
 * its choices. It belongs to the account generation that asked for it: another account's shell never shows it. A process the system
 * ends closes it (the receipt stays saved; Split This Receipt splits it again).
 */
@HiltViewModel
class GrocerySplitShowing
    @Inject
    constructor() : ViewModel() {
        private var showing: Pair<UUID, GrocerySplitRequest>? by mutableStateOf(null)

        /** The sheet to show under the account [generation], if it asked for one. */
        fun request(generation: UUID): GrocerySplitRequest? = showing?.takeIf { it.first == generation }?.second

        fun show(
            generation: UUID,
            request: GrocerySplitRequest,
        ) {
            showing = generation to request
        }

        /** The sheet closed, by Done, Cancel or OK. */
        fun closed() {
            showing = null
        }
    }
