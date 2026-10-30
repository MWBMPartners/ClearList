package com.mwbm.clearlist.feature.settings

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.mwbm.clearlist.core.data.HouseholdStore
import com.mwbm.clearlist.core.featureslogic.HouseholdMemberForm
import com.mwbm.clearlist.core.model.HouseholdMember
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Clock
import java.util.UUID
import javax.inject.Inject

/** What Settings ▸ Household shows (iOS `HouseholdView`, ViewsHouseholdView.swift): the members, oldest first, once read. */
@Immutable
public data class HouseholdState(
    val members: List<HouseholdMember> = emptyList(),
    /** False until the members have been read, so the empty state doesn't flash up before them. */
    val loaded: Boolean = false,
)

/**
 * Settings ▸ Household's view model, for as long as the page shows: as it opens the household gets exactly one "You"
 * (iOS's `.task { ensureSingleCurrentUser }`), the members follow the store (iOS's `@Query`), and Add and Delete finish
 * even if Settings closes as they're made. The Add Member sheet keeps its own choices, as iOS's `@State` does. The same
 * members are who a list's items can go to and whom receipts are credited to.
 */
@HiltViewModel
public class HouseholdViewModel
    @Inject
    constructor(
        private val store: HouseholdStore,
        /** When a member is added (iOS `HouseholdMember(…, createdAt: .now)`). */
        private val clock: Clock,
    ) : ViewModel() {
        private val mutableState = MutableStateFlow(HouseholdState())
        public val state: StateFlow<HouseholdState> = mutableState.asStateFlow()

        init {
            viewModelScope.launch {
                // The members are shown once the repair has run, so the empty state doesn't flash up before "You".
                withContext(NonCancellable) { store.ensureSingleCurrentUser() }
                store.members().collect { members -> mutableState.update { it.copy(members = members, loaded = true) } }
            }
        }

        /** Add Member ▸ Add (iOS `saveMember`): false, and nothing added, without a name (iOS's Add is off then). */
        public fun add(form: HouseholdMemberForm): Boolean {
            if (!form.canAdd) return false
            val member = form.member(createdAt = clock.instant())
            viewModelScope.launch { withContext(NonCancellable) { store.add(member) } }
            return true
        }

        /** A row's Delete, once confirmed: whoever still has [id] goes, never the user. */
        public fun delete(id: UUID) {
            viewModelScope.launch { withContext(NonCancellable) { store.delete(id) } }
        }
    }
