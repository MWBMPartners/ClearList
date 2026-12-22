package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.ItemFacts
import com.mwbm.clearlist.core.featureslogic.currencyOffers
import java.util.Locale

/**
 * What the general reading leaves open about [part]: the two readings of an ambiguous date, or the currency of a price.
 * One tap takes one; nothing acts on either before that. iOS `DetailRow.suggestions`.
 */
@Composable
public fun ReadingOffers(
    facts: ItemFacts,
    part: String,
    own: String,
    locale: Locale,
    accent: Color?,
    onReading: (other: Boolean) -> Unit,
    onCurrency: (ItemFacts.Value.Money) -> Unit,
    modifier: Modifier = Modifier,
) {
    val date = facts.dates.firstOrNull { "dates:${it.id}" == part }
    val field = facts.fields.firstOrNull { "fields:${it.id}" == part }
    val first = date?.date ?: (field?.value as? ItemFacts.Value.Date)?.date
    val second = date?.let { ItemFacts.other(it) } ?: field?.let { ItemFacts.other(it) }
    if (first != null && second != null) {
        Offer(stringResource(R.string.details_which_date), modifier) {
            listOf(first, second).forEachIndexed { index, reading ->
                PillChip(
                    detailDate(reading, locale),
                    { onReading(index == 1) },
                    Modifier.heightIn(min = MinTouch).testTag("detail-reading-$index"),
                    accent = accent,
                )
            }
        }
    }
    val prices = field?.let { currencyOffers(it, own) }.orEmpty()
    if (field != null && prices.isNotEmpty()) {
        Offer(stringResource(R.string.details_which_currency), modifier) {
            for (price in prices) {
                val words = detailValue(field.label, price, locale)
                PillChip(
                    price.currency,
                    { onCurrency(price) },
                    Modifier
                        .heightIn(min = MinTouch)
                        .widthIn(min = MinTouch)
                        .testTag("detail-currency-${price.currency}")
                        .semantics { contentDescription = words },
                    accent = accent,
                )
            }
        }
    }
}

@Composable
private fun Offer(
    question: String,
    modifier: Modifier,
    chips: @Composable () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Symbol("sparkles", 11f, colors.textSecondary)
            BasicText(question, style = AppFont.app(12f).copy(color = colors.textSecondary))
        }
        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { chips() }
    }
}
