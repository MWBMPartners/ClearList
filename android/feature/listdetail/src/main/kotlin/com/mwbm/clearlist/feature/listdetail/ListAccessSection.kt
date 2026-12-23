package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.inbox.InboxStore
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.data.inbox.ListAboutState
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.ListLockRow
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.model.ClearList
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.mwbm.clearlist.core.designsystem.R as DesignR

// In a list's own settings (ClearList V2 A13; iOS `ListAccessSections`, ViewsListAbout.swift): its lock while the switch is
// on, and what has been learned of what it is for.

@HiltViewModel
internal class ListAccessViewModel
    @Inject
    constructor(
        private val reader: ListAboutReader,
        private val store: InboxStore,
    ) : ViewModel() {
        val state = reader.state

        fun words(list: ClearList): List<String> =
            store
                .filing()
                .about
                ?.words(list.id.toString(), list.name)
                .orEmpty()

        fun refresh() {
            reader.launch { refresh() }
        }

        fun setPrivate(
            id: String,
            locked: Boolean,
        ) {
            reader.launch { setPrivate(id, locked) }
        }

        fun removeWords(id: String) {
            store.filing().changeAbout { it.removeAll(id) }
            reader.launch { run() }
        }
    }

/** The switch is on and this list isn't private. */
@Composable
internal fun isSeenByAi(list: ClearList): Boolean {
    val state by hiltViewModel<ListAccessViewModel>().state.collectAsStateWithLifecycle()
    return state.lists
        .firstOrNull { it.id == list.id.toString() }
        ?.lock
        ?.isLeftOut == false
}

@Composable
internal fun ListAccessSection(list: ClearList) {
    val viewModel = hiltViewModel<ListAccessViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    val id = list.id.toString()
    var words by remember(id) { mutableStateOf(emptyList<String>()) }
    LaunchedEffect(id, state) { words = viewModel.words(list) }
    LaunchedEffect(id) { viewModel.refresh() }
    ListAccessContent(id, state, words, viewModel::setPrivate) {
        viewModel.removeWords(id)
        words = emptyList()
    }
}

@Composable
internal fun ListAccessContent(
    id: String,
    state: ListAboutState,
    words: List<String>,
    set: (String, Boolean) -> Unit,
    remove: () -> Unit,
) {
    val sections = mutableListOf<FormSection>()
    state.lists.firstOrNull { it.id == id }?.let { list ->
        val title = stringResource(DesignR.string.list_private)
        sections +=
            FormSection(
                null,
                listOf { position ->
                    ListLockRow(
                        position,
                        list.name,
                        title,
                        list.lock,
                        list.automatic,
                        { on -> set(id, on) },
                        Modifier.testTag("list-private"),
                    )
                },
                footer = stringResource(DesignR.string.list_private_footer),
            )
    }
    if (words.isNotEmpty()) {
        val removeTitle = stringResource(R.string.list_about_remove)
        sections +=
            FormSection(
                stringResource(R.string.list_about_title),
                listOf { position ->
                    FormRow(position, vertical = 12.dp) {
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            BasicText(
                                words.joinToString(", "),
                                Modifier.semantics(mergeDescendants = true) {}.testTag("list-about-words"),
                                style = appText(15f, ClearlistTheme.colors.text),
                            )
                            PillChip(removeTitle, remove, Modifier.heightIn(min = MinTouch).testTag("list-about-remove"))
                        }
                    }
                },
            )
    }
    Column { FormSections(sections) }
}
