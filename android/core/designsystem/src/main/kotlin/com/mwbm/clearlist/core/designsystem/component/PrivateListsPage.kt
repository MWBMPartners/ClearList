package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.featureslogic.ListLock
import com.mwbm.clearlist.core.featureslogic.ListLockReason

// Lists the AI may see (ClearList V2 A13; iOS ViewsListAbout.swift): the Private Lists page, in Settings and as the step after
// agreeing, wherever that was done.

/** One list on the page. [automatic]: why it is private by itself, whatever the person chose. */
public data class PrivateListRow(
    val id: String,
    val name: String,
    val lock: ListLock,
    val automatic: ListLockReason?,
)

private val BAR_HEIGHT = 66.dp
private val BAR_CENTRE = 37.dp

/**
 * Every list with its lock and why. [review]: the last step of turning the switch on, where no list is sent until Done;
 * closed any other way, it is asked again.
 */
@Composable
public fun PrivateListsSheet(
    lists: List<PrivateListRow>,
    set: (String, Boolean) -> Unit,
    review: Boolean,
    onDone: () -> Unit,
    onDismiss: () -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, containerColor = ClearlistTheme.colors.canvas) {
        PrivateListsContent(lists, set, review, onDone)
    }
}

@Composable
public fun PrivateListsContent(
    lists: List<PrivateListRow>,
    set: (String, Boolean) -> Unit,
    review: Boolean,
    onDone: () -> Unit,
) {
    val title = stringResource(R.string.lists_private_title)
    val heading = stringResource(R.string.lists_review_heading)
    val body = stringResource(R.string.lists_review_body)
    val rows: List<@Composable (FormRowPosition) -> Unit> =
        lists.map { list ->
            { position ->
                ListLockRow(
                    position,
                    list.name,
                    list.name,
                    list.lock,
                    list.automatic,
                    { on -> set(list.id, on) },
                    Modifier.testTag("lists-private-${list.id}"),
                )
            }
        }
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(title, BAR_HEIGHT, BAR_CENTRE, trailing = {
            SheetButton(
                stringResource(R.string.lists_review_done),
                appText(17f, ClearlistTheme.colors.text),
                onClick = onDone,
                modifier = Modifier.testTag("lists-private-done"),
            )
        })
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).testTag("lists-private-page")) {
            val explains =
                FormSection(
                    heading,
                    listOf { position ->
                        FormRow(position, vertical = 12.dp) {
                            BasicText(body, Modifier.testTag("lists-review-body"), style = appText(15f, ClearlistTheme.colors.text))
                        }
                    },
                )
            val locks = FormSection(null, rows, footer = stringResource(R.string.list_private_footer), rowKeys = lists.map { it.id })
            FormSections(listOfNotNull(explains.takeIf { review }, locks))
        }
    }
}
