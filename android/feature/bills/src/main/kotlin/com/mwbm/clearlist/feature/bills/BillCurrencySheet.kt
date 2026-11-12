package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.featureslogic.CurrencyCatalog

/**
 * The bill's Currency (iOS pushes the existing `CurrencyPickerView`, ViewsBillEditorView.swift:175-180): the common currencies,
 * then every other by name, searchable by name or code, the chosen one ticked. Choosing one saves it and closes.
 */
@Composable
internal fun BillCurrencySheet(
    selection: String,
    onDismiss: () -> Unit,
    onSelect: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val locale = LocalLocale.current.platformLocale
    val catalog = remember(locale) { CurrencyCatalog.entries(locale) }
    var query by rememberSaveable { mutableStateOf("") }
    val searching = query.isNotBlank()
    val results = remember(query, catalog) { if (searching) CurrencyCatalog.matching(query, catalog.all) else emptyList() }
    BillSheet(onDismiss, listOf(SheetDetent.Large)) { close ->
        SheetBar(
            stringResource(R.string.bill_currency),
            BAR_HEIGHT,
            BAR_CENTRE,
            leading = { SheetButton(stringResource(R.string.bill_cancel), barButtonText(), onClick = close) },
        )
        BillTextField(
            query,
            { query = it },
            stringResource(R.string.bill_currency_search),
            Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp).testTag("currency-search"),
        )
        LazyColumn(Modifier.weight(1f)) {
            if (searching) {
                if (results.isEmpty()) {
                    item(key = "none") {
                        BasicText(
                            stringResource(R.string.bill_currency_no_results, query),
                            Modifier.fillMaxWidth().padding(24.dp),
                            style = billText(AppTextStyle.BODY, colors.textSecondary),
                        )
                    }
                }
                items(results, key = { it.code }) { entry -> CurrencyRow(entry, selection, onSelect, close) }
            } else {
                items(catalog.common, key = { it.code }) { entry -> CurrencyRow(entry, selection, onSelect, close) }
                item(key = "footer") {
                    BasicText(
                        stringResource(R.string.bill_currency_footer),
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                        style = billText(AppTextStyle.FOOTNOTE, colors.textSecondary),
                    )
                }
                item(key = "all") {
                    BasicText(
                        stringResource(R.string.bill_currency_all),
                        Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 8.dp),
                        style = billText(AppTextStyle.SUBHEADLINE, colors.textSecondary, FontWeight.SemiBold),
                    )
                }
                items(catalog.others, key = { it.code }) { entry -> CurrencyRow(entry, selection, onSelect, close) }
            }
        }
        NavigationBarClearance()
    }
}

@Composable
private fun CurrencyRow(
    entry: CurrencyCatalog.Entry,
    selection: String,
    onSelect: (String) -> Unit,
    close: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) {
                onSelect(entry.code)
                close()
            }.padding(horizontal = 24.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(entry.name, Modifier.weight(1f), style = billText(AppTextStyle.BODY, colors.text))
        BasicText(entry.code, style = billText(AppTextStyle.BODY, colors.textSecondary))
        Spacer(Modifier.width(8.dp))
        if (entry.code == selection) BillSymbol("checkmark", 17f, colors.accent) else Spacer(Modifier.width(21.dp))
    }
}
