package com.mwbm.clearlist.feature.settings

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.glass
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog

/** The Currency picker's search field, for tests (iOS gives it none). */
internal const val CURRENCY_SEARCH_TAG: String = "currency-search"

/**
 * Settings ▸ Currency (iOS `CurrencyPickerView`, ViewsCurrencyPickerView.swift:53-112), pushed inside the Settings
 * sheet: the common currencies with the footer "Changes how amounts are shown. Amounts aren't converted.", then "All
 * Currencies" by name, each with its code and the chosen one ticked; iOS 26's search field floats at the foot. While a
 * search is under way (the field focused or holding text) the bar goes, as iOS 26 hides it, and a close button beside
 * the field (or Back) ends it; it shows every match in one list, or "No Results for …". Choosing one saves it and comes
 * back.
 */
@Composable
internal fun CurrencyPicker(
    selection: String,
    query: String,
    onQueryChange: (String) -> Unit,
    onSelect: (String) -> Unit,
    onBack: () -> Unit,
    listState: LazyListState = rememberLazyListState(),
) {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    val catalog = remember(locale) { CurrencyCatalog.entries(locale) }
    val searching = query.isNotBlank()
    val results = remember(catalog, query) { if (searching) CurrencyCatalog.matching(query, catalog.all) else emptyList() }
    val title = stringResource(R.string.currency_title)
    var focused by remember { mutableStateOf(false) }
    val active = focused || query.isNotEmpty()
    val focusManager = LocalFocusManager.current
    val cancel = {
        onQueryChange("")
        focusManager.clearFocus()
    }
    BackHandler(enabled = active) { cancel() }
    Box(Modifier.fillMaxSize().semantics { paneTitle = title }) {
        Column(Modifier.fillMaxSize()) {
            if (!active) {
                SheetBar(
                    title,
                    BAR_HEIGHT,
                    BAR_CENTRE,
                    leading = { SheetBackButton(stringResource(R.string.currency_back), onBack) },
                )
            }
            LazyColumn(
                Modifier.weight(1f),
                state = listState,
                contentPadding = PaddingValues(bottom = footInset() + SEARCH_HEIGHT + 32.dp),
            ) {
                item(key = "top") { Spacer(Modifier.height(if (active) SEARCHING_LIST_TOP else LIST_TOP)) }
                if (searching) {
                    itemsIndexed(results, key = { _, entry -> "result-${entry.code}" }) { index, entry ->
                        CurrencyRow(RowPosition.of(index, results.size), entry, entry.code == selection, onSelect)
                    }
                } else {
                    itemsIndexed(catalog.common, key = { _, entry -> "common-${entry.code}" }) { index, entry ->
                        CurrencyRow(RowPosition.of(index, catalog.common.size), entry, entry.code == selection, onSelect)
                    }
                    item(key = "footer") {
                        BasicText(
                            stringResource(R.string.currency_footer),
                            Modifier.fillMaxWidth().padding(start = 32.dp, end = 32.dp, top = 12.dp),
                            style = formBody(colors.text),
                        )
                    }
                    item(key = "all") {
                        BasicText(
                            stringResource(R.string.currency_all),
                            Modifier
                                .fillMaxWidth()
                                .padding(start = 32.dp, end = 32.dp, top = 16.5.dp, bottom = 9.dp)
                                .semantics { heading() },
                            style = formBody(colors.text),
                        )
                    }
                    itemsIndexed(catalog.others, key = { _, entry -> "other-${entry.code}" }) { index, entry ->
                        CurrencyRow(RowPosition.of(index, catalog.others.size), entry, entry.code == selection, onSelect)
                    }
                }
            }
        }
        if (searching && results.isEmpty()) NoResults(query, Modifier.align(Alignment.Center))
        SearchField(query, onQueryChange, active, onFocusChange = { focused = it }, onCancel = cancel)
    }
}

/** A currency's row: its name, then its code in the secondary colour and the tick (in the brand colour) when chosen. */
@Composable
private fun CurrencyRow(
    position: RowPosition,
    entry: CurrencyCatalog.Entry,
    isSelected: Boolean,
    onSelect: (String) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val label = stringResource(R.string.currency_row_label, entry.name, entry.code)
    FormRow(
        position,
        Modifier
            .clickable(role = Role.Button) { onSelect(entry.code) }
            .clearAndSetSemantics {
                contentDescription = label
                selected = isSelected
                role = Role.Button
            },
    ) {
        BasicText(entry.name, Modifier.weight(1f), style = formBody(colors.text))
        Spacer(Modifier.width(8.dp))
        BasicText(entry.code, style = formBody(formSecondaryText()), maxLines = 1)
        Spacer(Modifier.width(8.dp))
        Box(Modifier.alpha(if (isSelected) 1f else 0f)) { Symbol("checkmark", 17f, tokens.brand) }
    }
}

/**
 * iOS 26's search field at the foot of a pushed list: a glass capsule 28 in from the sides with the magnifying glass
 * and "Search currencies", its foot 29 above the screen's (over the home indicator's band, as iOS floats it), and
 * above the keyboard while typing. While [active] it widens to 16 from the sides with the close button (`xmark` on a
 * glass circle) beside it, and the clear button inside it once something is typed.
 */
@Composable
private fun BoxScope.SearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    active: Boolean,
    onFocusChange: (Boolean) -> Unit,
    onCancel: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val inset = if (active) 16.dp else 28.dp
    Row(
        Modifier
            .align(Alignment.BottomCenter)
            .imePadding()
            .padding(start = inset, end = inset, bottom = (footInset() - 5.dp).coerceAtLeast(8.dp))
            .fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            Modifier
                .weight(1f)
                .height(SEARCH_HEIGHT)
                .glass(StyleMetrics.Capsule)
                .padding(start = 18.dp, end = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Symbol("magnifyingglass", 17f, colors.text)
            Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                val placeholder = stringResource(R.string.currency_search)
                if (query.isEmpty()) BasicText(placeholder, style = formBody(colors.textSecondary))
                BasicTextField(
                    query,
                    onQueryChange,
                    Modifier
                        .fillMaxWidth()
                        .tagged(CURRENCY_SEARCH_TAG)
                        .onFocusChanged { onFocusChange(it.isFocused) }
                        .semantics { contentDescription = placeholder },
                    textStyle = formBody(colors.text),
                    singleLine = true,
                    cursorBrush = SolidColor(colors.accent),
                    keyboardOptions =
                        KeyboardOptions(
                            capitalization = KeyboardCapitalization.None,
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Search,
                        ),
                )
            }
            if (query.isNotEmpty()) {
                Symbol(
                    "xmark.circle.fill",
                    17f,
                    colors.text,
                    Modifier.clickable(role = Role.Button) { onQueryChange("") },
                    contentDescription = stringResource(R.string.currency_clear),
                )
            }
        }
        if (active) {
            val close = stringResource(R.string.currency_close_search)
            Box(
                Modifier
                    .size(SEARCH_HEIGHT)
                    .glass(StyleMetrics.Capsule)
                    .clip(StyleMetrics.Capsule)
                    .clickable(role = Role.Button, onClick = onCancel)
                    .semantics { contentDescription = close },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark", 19f, colors.text) }
        }
    }
}

/** iOS `ContentUnavailableView.search(text:)`: the magnifying glass, "No Results for “…”" and what to try. */
@Composable
private fun NoResults(
    query: String,
    modifier: Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(modifier.padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Symbol("magnifyingglass", 44f, formSecondaryText())
        Spacer(Modifier.height(12.dp))
        BasicText(
            stringResource(R.string.currency_no_results, query.trim()),
            style = appText(22f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center),
        )
        Spacer(Modifier.height(6.dp))
        BasicText(
            stringResource(R.string.currency_no_results_hint),
            style = appText(15f, formSecondaryText()).copy(textAlign = TextAlign.Center),
        )
    }
}

/** Room below the content for the navigation bar (or, drawn in place, the inset standing in for it). */
@Composable
internal fun footInset(): Dp =
    LocalSheetsInPlace.current?.bottomInset ?: WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

private val LIST_TOP = 38.dp

/** While searching the bar has gone: the first match 52 below the sheet's top (currency-search-*). */
private val SEARCHING_LIST_TOP = 52.dp
private val SEARCH_HEIGHT = 48.dp
