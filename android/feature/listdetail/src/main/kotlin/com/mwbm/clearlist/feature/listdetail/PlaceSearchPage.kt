package com.mwbm.clearlist.feature.listdetail

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.WarningText
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.formTextStyle
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.model.Place
import kotlinx.coroutines.launch

/**
 * Find a Place (iOS `PlaceSearchView`, ViewsPlaceSearchView.swift:12-103), the Event sheet's place picker: a search field
 * (`place-search-field`, "Search for a place") over the suggestions, each a row (`place-result-<id>`) with its title
 * and subtitle. [initialQuery] is the place's text so far, searched once on opening (a typed place is how it gets
 * upgraded); an empty one opens with the field focused (F2 §4.2). Tapping a suggestion [onResolve]s it; the place found
 * comes back through [onPicked]. While one resolves the rows are off and a progress ring shows (`place-search-progress`);
 * "Place search isn't available right now." and "No places found" stand in for the rows (`place-search-error`,
 * `place-search-empty`).
 */
@Composable
public fun PlaceSearchPage(
    state: PlaceSearch.State,
    initialQuery: String,
    onQuery: (String) -> Unit,
    onResolve: suspend (PlaceSearch.Suggestion) -> Place?,
    onPicked: (Place) -> Unit,
    onBack: () -> Unit,
    backLabel: String? = null,
) {
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.place_search_title)
    val scope = rememberCoroutineScope()
    var text by rememberSaveable { mutableStateOf(initialQuery) }
    var started by rememberSaveable { mutableStateOf(false) }
    // Opening searches the text so far, once (iOS `started`).
    LaunchedEffect(Unit) {
        if (!started) {
            started = true
            onQuery(text)
        }
    }
    Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        SheetBar(
            title,
            height = FORM_BAR_HEIGHT,
            centre = FORM_BAR_CENTRE,
            leading = {
                SheetButton(
                    backLabel ?: stringResource(R.string.event_title),
                    appText(17f, colors.text, FontWeight.SemiBold),
                    onClick = onBack,
                )
            },
            trailing = {
                if (state.isResolving) {
                    CircularProgressIndicator(
                        Modifier.size(24.dp).testTag("place-search-progress"),
                        color = colors.accent,
                        strokeWidth = 2.dp,
                    )
                }
            },
        )
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
            val prompt = stringResource(R.string.place_search_prompt)
            val focus = LocalFocusManager.current
            // An empty search is focused on open, for typing at once (design §5); one with a query shows its results with
            // the keyboard down, so the first result is one tap (F2 §4.2; iOS `searchFocused`).
            val requester = remember { FocusRequester() }
            LaunchedEffect(Unit) { if (initialQuery.isEmpty()) requester.requestFocus() }
            FormRow(FormRowPosition.ONLY) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (text.isEmpty()) BasicText(prompt, style = formBody(formTertiaryLabel()), maxLines = 1)
                    BasicTextField(
                        text,
                        {
                            text = it
                            onQuery(it)
                        },
                        Modifier
                            .fillMaxWidth()
                            .focusRequester(requester)
                            .testTag("place-search-field")
                            .semantics { contentDescription = prompt },
                        textStyle = formBody(colors.text),
                        singleLine = true,
                        cursorBrush = SolidColor(colors.accent),
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { focus.clearFocus() }),
                    )
                }
            }
            Spacer(Modifier.height(SECTION_GAP))
            val error = stringResource(R.string.place_search_failed)
            when {
                state.failed -> MessageRow(stringResource(R.string.place_search_unavailable), formSecondaryText(), "place-search-error")
                state.showsNoResults -> MessageRow(stringResource(R.string.place_search_empty), formSecondaryText(), "place-search-empty")
            }
            if (state.suggestions.isNotEmpty()) {
                Column(Modifier.alpha(if (state.isResolving) DISABLED_RESULTS_ALPHA else 1f)) {
                    state.suggestions.forEachIndexed { index, suggestion ->
                        FormRow(
                            FormRowPosition.of(index, state.suggestions.size),
                            Modifier
                                .testTag("place-result-${suggestion.id}")
                                .semantics(mergeDescendants = true) {}
                                .clickableUnless(state.isResolving) {
                                    scope.launch { onResolve(suggestion)?.let(onPicked) }
                                },
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                BasicText(suggestion.title, style = formBody(colors.text))
                                if (suggestion.subtitle.isNotEmpty()) {
                                    BasicText(suggestion.subtitle, style = formTextStyle(AppTextStyle.FOOTNOTE, formSecondaryText()))
                                }
                            }
                        }
                    }
                }
                if (state.resolveFailed) {
                    BasicText(
                        error,
                        Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 8.dp).testTag("place-search-error"),
                        style = formBody(WarningText.color()),
                    )
                }
            } else if (state.resolveFailed) {
                MessageRow(error, WarningText.color(), "place-search-error")
            }
        }
    }
}

@Composable
private fun MessageRow(
    text: String,
    color: androidx.compose.ui.graphics.Color,
    tag: String,
) {
    FormRow(FormRowPosition.ONLY, Modifier.testTag(tag)) { BasicText(text, style = formBody(color)) }
}

private val SECTION_GAP = 16.dp
private const val DISABLED_RESULTS_ALPHA = 0.5f
