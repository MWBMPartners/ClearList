package com.mwbm.clearlist.feature.share

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.ShareImports
import com.mwbm.clearlist.core.data.ShareResult
import com.mwbm.clearlist.core.featureslogic.ShareForm
import com.mwbm.clearlist.core.featureslogic.ShareImport
import com.mwbm.clearlist.core.featureslogic.SharedContent
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

/** The share sheet's state: the form once the lists are read, and what it says after Add. */
public data class ShareState(
    val form: ShareForm? = null,
    /** "Couldn’t Save Changes" with this message. */
    val error: ShareError? = null,
    /** The items went to another list than the one chosen ("Added to {list}"). */
    val redirected: Redirected? = null,
    /** Added, or the packing list made: the sheet closes. */
    val finished: Boolean = false,
) {
    public data class Redirected(
        val listName: String,
        val count: Int,
    )
}

/** Why Add couldn't save (iOS `AppGroupInboxError`). */
public enum class ShareError {
    /** Another account signed in since the sheet opened. */
    ACCOUNT_CHANGED,
}

/**
 * The share sheet (iOS ClearlistShare's `ShareView`): opens on what was shared ([start], iOS `setupInitialState`), keeps
 * the form as it's edited, and adds the items or makes the packing list through [ShareImports] (iOS queues them for
 * the app, which applies them as it runs; Android adds them at once). A list that went meanwhile sends the items to
 * the primary list and says so; one that left the account refreshes the lists offered.
 */
@HiltViewModel
public class ShareViewModel
    @Inject
    constructor(
        private val imports: ShareImports,
        private val clock: Clock,
    ) : ViewModel() {
        private val mutable = MutableStateFlow(ShareState())
        public val state: StateFlow<ShareState> = mutable.asStateFlow()
        private var started = false

        /** The time zone the dates are read in. */
        internal var zone: ZoneId = ZoneId.systemDefault()

        /** Once per share: starting again would detect travel again and undo "Switch to Item Import". */
        public fun start(content: SharedContent) {
            if (started) return
            started = true
            viewModelScope.launch {
                val destinations = imports.destinations()
                val form = ShareImport.start(content, destinations.lists, destinations.groceryId, clock.instant(), zone)
                mutable.update { it.copy(form = form) }
            }
        }

        private fun edit(change: (ShareForm) -> ShareForm) {
            mutable.update { state -> state.copy(form = state.form?.let(change)) }
        }

        public fun toggle(key: Long): Unit = edit { it.toggle(key) }

        public fun rename(
            key: Long,
            name: String,
        ): Unit = edit { it.rename(key, name) }

        public fun addItem(): Unit = edit { it.addItem() }

        public fun chooseList(id: String): Unit = edit { it.chooseList(id) }

        public fun setRecipe(name: String): Unit = edit { it.copy(recipeName = name) }

        public fun setDestination(destination: String): Unit = edit { it.copy(destination = destination) }

        public fun setTripType(raw: String): Unit = edit { it.copy(tripTypeRaw = raw) }

        public fun switchToItemImport(): Unit = edit { it.switchToItemImport() }

        /** A day picked for the start, its time of day kept (iOS's date-only picker changes only the day). */
        public fun setStart(day: LocalDate): Unit = edit { it.copy(startDate = onDay(it.startDate, day)) }

        public fun setEnd(day: LocalDate): Unit = edit { it.copy(endDate = onDay(it.endDate, day)) }

        private fun onDay(
            date: Instant,
            day: LocalDate,
        ): Instant = date.atZone(zone).with(day).toInstant()

        public fun dismissError() {
            mutable.update { it.copy(error = null) }
        }

        /** The redirect's notice was read: the sheet closes. */
        public fun dismissRedirect() {
            mutable.update { it.copy(redirected = null, finished = true) }
        }

        /** "Add" (iOS `addItems`): the ticked rows to the chosen list, from the recipe when one is named. */
        public fun add() {
            val form = state.value.form?.takeIf { it.canAdd } ?: return
            val list = form.selectedList ?: return
            mutable.update { it.copy(form = form.copy(isAdding = true)) }
            viewModelScope.launch {
                val result = imports.addItems(list.id, list.accountScope, form.selectedItemNames, form.recipeName.ifEmpty { null })
                when (result) {
                    is ShareResult.Added -> mutable.update { it.copy(finished = true) }
                    is ShareResult.Redirected ->
                        mutable.update { it.copy(redirected = ShareState.Redirected(result.list.name, result.items.size)) }
                    ShareResult.AccountChanged ->
                        mutable.update { it.copy(form = it.form?.copy(isAdding = false), error = ShareError.ACCOUNT_CHANGED) }
                    ShareResult.NoList -> {
                        // Every list went meanwhile: the sheet shows what's left to add to ("No lists found…").
                        val destinations = imports.destinations()
                        edit {
                            it.copy(
                                lists = destinations.lists,
                                selectedListId = ShareImport.defaultDestination(destinations.lists, destinations.groceryId),
                                isAdding = false,
                            )
                        }
                    }
                }
            }
        }

        /** "Create Packing List" (iOS `createTravelImport`). */
        public fun createPackingList() {
            val form = state.value.form?.takeIf { it.canCreatePackingList } ?: return
            mutable.update { it.copy(form = form.copy(isAdding = true)) }
            viewModelScope.launch {
                imports.createPackingList(form.travelImport(zone))
                mutable.update { it.copy(finished = true) }
            }
        }
    }
