package com.mwbm.clearlist.feature.inbox

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.ListAccessNotice
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.R as DesignR

/**
 * The one suggestion to let the AI see the lists (A13; iOS `ListAccessOfferSection`, ViewsListAbout.swift), marked as a
 * suggestion in words. One tap opens the notice, whose Continue is the agreement; dismissed, it never comes back.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun InboxListOffer(
    accept: () -> Unit,
    dismiss: () -> Unit,
) {
    var asks by rememberSaveable { mutableStateOf(false) }
    val offer = stringResource(R.string.lists_offer)
    val acceptTitle = stringResource(R.string.lists_offer_accept)
    val dismissTitle = stringResource(R.string.lists_offer_dismiss)
    Column {
        FormSections(
            listOf(
                FormSection(
                    stringResource(R.string.lists_offer_suggested),
                    listOf { position ->
                        FormRow(position, vertical = 12.dp) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                BasicText(offer, Modifier.testTag("lists-about-offer"), style = appText(15f, ClearlistTheme.colors.text))
                                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PillChip(
                                        acceptTitle,
                                        { asks = true },
                                        Modifier.heightIn(min = MinTouch).testTag("lists-about-offer-accept"),
                                    )
                                    PillChip(dismissTitle, dismiss, Modifier.heightIn(min = MinTouch).testTag("lists-about-offer-dismiss"))
                                }
                            }
                        }
                    },
                    headerSymbol = "sparkles",
                ),
            ),
        )
    }
    if (asks) {
        ListAccessNotice({ asks = false }) {
            asks = false
            accept()
        }
    }
}

/** Agreed here and not yet Done: the way back to the Private Lists page (iOS `ListReviewRow`). */
@Composable
internal fun InboxListReview(open: () -> Unit) {
    val title = stringResource(DesignR.string.lists_review_heading)
    Column {
        FormSections(
            listOf(
                FormSection(
                    null,
                    listOf { position ->
                        FormRow(position, vertical = 12.dp) {
                            PillChip(title, open, Modifier.heightIn(min = MinTouch).testTag("lists-review-row"))
                        }
                    },
                ),
            ),
        )
    }
}
