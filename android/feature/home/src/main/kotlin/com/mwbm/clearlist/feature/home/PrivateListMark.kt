package com.mwbm.clearlist.feature.home

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.inbox.ListAboutReader
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.Symbol
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import com.mwbm.clearlist.core.designsystem.R as DesignR

// A small lock beside a private list's name, only while the AI may see the lists (A13; iOS `PrivateListMark`).

/** The ids of the lists shown as private; none while the switch is off. */
internal val LocalPrivateLists = compositionLocalOf { emptySet<String>() }

@HiltViewModel
internal class PrivateListsViewModel
    @Inject
    constructor(
        private val reader: ListAboutReader,
    ) : ViewModel() {
        val state = reader.state

        fun refresh() {
            reader.launch { refresh() }
        }
    }

@Composable
internal fun privateListIds(): Set<String> {
    val viewModel = hiltViewModel<PrivateListsViewModel>()
    val state by viewModel.state.collectAsStateWithLifecycle()
    LaunchedEffect(viewModel) { viewModel.refresh() }
    return state.privateIds
}

@Composable
internal fun PrivateListMark(id: String) {
    if (id !in LocalPrivateLists.current) return
    val mark = stringResource(DesignR.string.list_private_mark)
    Symbol(
        "lock.fill",
        12f,
        ClearlistTheme.colors.textSecondary,
        Modifier.testTag("list-private-mark").semantics {
            contentDescription =
                mark
        },
    )
}
