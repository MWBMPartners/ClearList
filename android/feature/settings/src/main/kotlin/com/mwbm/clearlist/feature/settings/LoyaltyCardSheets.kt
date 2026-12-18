package com.mwbm.clearlist.feature.settings

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Contrast
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.featureslogic.BarLayout
import com.mwbm.clearlist.core.featureslogic.LoyaltyBarcode
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardForm
import com.mwbm.clearlist.core.featureslogic.LoyaltyCardPoints
import com.mwbm.clearlist.core.featureslogic.PointValue
import com.mwbm.clearlist.core.model.LoyaltyCard
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.roundToInt

// Add Loyalty Card and a card's detail (iOS `AddLoyaltyCardSheet` and `LoyaltyCardDetailView`,
// ViewsLoyaltyCardsView.swift:166-554), each a sheet over Settings, measured against docs/ios-reference/loyalty/.

/**
 * Add Loyalty Card (:168-323), a large sheet over Loyalty Cards: Cancel, the title and Save (off until there's a card
 * name and a store name), then iOS's Form: Choose a Template (the five UK cards, then 📋 Custom, the chosen one ticked),
 * Card Details (Card Name, Store Name, Card Number on the number pad) and Points System (Points Name, "Points per £1"
 * and "Point Value (pence)" on the decimal pad, in the app's currency). The sheet keeps its fields, as iOS's `@State`
 * does; [onSave] stores the card, and the sheet slides away once it has. [initialForm] and [scroll] open it as
 * screenshots need it.
 */
@Composable
internal fun AddLoyaltyCardSheet(
    currencyCode: String,
    onSave: (LoyaltyCardForm) -> Boolean,
    onDismiss: () -> Unit,
    initialForm: LoyaltyCardForm = LoyaltyCardForm(),
    scroll: ScrollState = rememberScrollState(),
) {
    var form by rememberSaveable(stateSaver = LoyaltyCardFormSaver) { mutableStateOf(initialForm) }
    val sheetState = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val close: () -> Unit = {
        scope.launch {
            sheetState.hide()
            dismissed()
        }
    }
    val title = stringResource(R.string.loyalty_add_title)
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState, containerColor = ClearlistTheme.colors.canvas) {
        Column(Modifier.fillMaxSize().imePadding().semantics { paneTitle = title }) {
            SheetBar(
                title,
                BAR_HEIGHT,
                BAR_CENTRE,
                leading = { SheetButton(stringResource(R.string.settings_cancel), sheetButtonText(), onClick = close) },
                trailing = {
                    SheetButton(
                        stringResource(R.string.settings_save),
                        sheetButtonText(),
                        enabled = form.canSave,
                    ) { if (onSave(form)) close() }
                },
            )
            Column(Modifier.weight(1f).verticalScroll(scroll)) {
                FormSections(
                    listOf(
                        templatesSection(form) { form = it },
                        detailsSection(form) { form = it },
                        pointsSection(form, currencyCode) { form = it },
                    ),
                )
                Spacer(Modifier.height(footInset() + 32.dp))
            }
        }
    }
}

/** Choose a Template (:190-234): each UK card, then Custom, which clears the template's name, store and points. */
@Composable
private fun templatesSection(
    form: LoyaltyCardForm,
    onChange: (LoyaltyCardForm) -> Unit,
): FormSection {
    val templates: List<@Composable (RowPosition) -> Unit> =
        LoyaltyCard.ukTemplates.map { template ->
            { position ->
                TemplateRow(position, template.emoji, template.cardName, form.isChosen(template)) { onChange(form.applying(template)) }
            }
        }
    val custom: @Composable (RowPosition) -> Unit = { position ->
        TemplateRow(position, stringResource(R.string.loyalty_custom_emoji), stringResource(R.string.loyalty_custom), form.isCustomChosen) {
            onChange(form.custom())
        }
    }
    return FormSection(stringResource(R.string.loyalty_choose_template), templates + custom)
}

/** A template's button: its emoji at 24, its name at 15 medium, and the accent's `checkmark.circle.fill` once chosen. */
@Composable
private fun TemplateRow(
    position: RowPosition,
    emoji: String,
    name: String,
    chosen: Boolean,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    FormRow(position, Modifier.clickable(role = Role.Button, onClick = onClick).semantics(mergeDescendants = true) { selected = chosen }) {
        BasicText(emoji, style = appText(24f, tokens.colors.text), maxLines = 1)
        Spacer(Modifier.width(12.dp))
        BasicText(name, Modifier.weight(1f), style = appText(15f, tokens.colors.text, FontWeight.Medium))
        if (chosen) Symbol("checkmark.circle.fill", 17f, tokens.brand)
    }
}

/** Card Details (:236-243). */
@Composable
private fun detailsSection(
    form: LoyaltyCardForm,
    onChange: (LoyaltyCardForm) -> Unit,
): FormSection {
    val cardName = stringResource(R.string.loyalty_card_name)
    val storeName = stringResource(R.string.loyalty_store_name)
    val number = stringResource(R.string.loyalty_card_number)
    return FormSection(
        stringResource(R.string.loyalty_card_details),
        listOf(
            { position ->
                FormRow(position) { FormTextField(form.cardName, { onChange(form.copy(cardName = it)) }, cardName, Modifier.weight(1f)) }
            },
            { position ->
                FormRow(position) { FormTextField(form.storeName, { onChange(form.copy(storeName = it)) }, storeName, Modifier.weight(1f)) }
            },
            { position ->
                FormRow(position) {
                    FormTextField(
                        form.cardNumber,
                        { onChange(form.copy(cardNumber = it)) },
                        number,
                        Modifier.weight(1f),
                        keyboardType = KeyboardType.Number,
                    )
                }
            },
        ),
    )
}

/** Points System (:245-269): the points' name, then the two rates, their labels secondary and their fields 80 wide at the trailing edge. */
@Composable
private fun pointsSection(
    form: LoyaltyCardForm,
    currencyCode: String,
    onChange: (LoyaltyCardForm) -> Unit,
): FormSection {
    val locale = LocalLocale.current.platformLocale
    val pointsName = stringResource(R.string.loyalty_points_name)
    val perUnit = stringResource(R.string.loyalty_points_per, CurrencyFormat.asCurrencyWhole(1.0, currencyCode, locale))
    val value = stringResource(R.string.loyalty_point_value, PointValue.unit(currencyCode))
    return FormSection(
        stringResource(R.string.loyalty_points_system),
        listOf(
            { position ->
                FormRow(
                    position,
                ) { FormTextField(form.pointsName, { onChange(form.copy(pointsName = it)) }, pointsName, Modifier.weight(1f)) }
            },
            { position -> RateRow(position, perUnit, form.pointsPerPound) { onChange(form.copy(pointsPerPound = it)) } },
            { position -> RateRow(position, value, form.pointValue) { onChange(form.copy(pointValue = it)) } },
        ),
    )
}

@Composable
private fun RateRow(
    position: RowPosition,
    label: String,
    text: String,
    onChange: (String) -> Unit,
) {
    FormRow(position) {
        BasicText(label, Modifier.weight(1f), style = formBody(formSecondaryText()))
        // At least 80, wider as the text grows (iOS `.frame(minWidth: 80)`), so a large font isn't cut.
        FormTextField(
            text,
            onChange,
            stringResource(R.string.loyalty_rate_placeholder),
            Modifier.widthIn(min = RATE_FIELD_WIDTH).width(IntrinsicSize.Max),
            label = label,
            keyboardType = KeyboardType.Decimal,
            textAlign = TextAlign.End,
        )
    }
}

/** What a configuration change keeps of the sheet: every field, and the chosen template by its place in the list. */
private val LoyaltyCardFormSaver: Saver<LoyaltyCardForm, Any> =
    listSaver(
        save = { form ->
            listOf(
                form.cardName,
                form.storeName,
                form.cardNumber,
                form.emoji,
                form.accentHex,
                form.pointsName,
                form.pointsPerPound,
                form.pointValue,
                form.barcodeFormat,
                form.selectedTemplate?.let(LoyaltyCard.ukTemplates::indexOf) ?: -1,
            )
        },
        restore = { saved ->
            LoyaltyCardForm(
                cardName = saved[0] as String,
                storeName = saved[1] as String,
                cardNumber = saved[2] as String,
                emoji = saved[3] as String,
                accentHex = saved[4] as String,
                pointsName = saved[5] as String,
                pointsPerPound = saved[6] as String,
                pointValue = saved[7] as String,
                barcodeFormat = saved[8] as String,
                selectedTemplate = LoyaltyCard.ukTemplates.getOrNull(saved[9] as Int),
            )
        },
    )

/**
 * A card's detail (:327-444), a large sheet over Loyalty Cards on the sheet's own background with Done: the card in its
 * colour, rounded 20 (its emoji at 64, name and store in white, and with a number its barcode, 80 high, over the number
 * in monospaced type), then its points on the style's field colour, rounded 14: "1.0" per £1 spent and "0.5p" per
 * point. The two sit a third of the way down, as iOS's spacers put them. The barcode is made once per number and
 * format; TalkBack skips it (iOS draws it as a decorative image) and reads the number.
 */
@Composable
internal fun LoyaltyCardDetailSheet(
    card: LoyaltyCard,
    currencyCode: String,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState, containerColor = systemSheetBackground()) {
        Column(Modifier.fillMaxSize()) {
            SheetBar(
                "",
                BAR_HEIGHT,
                BAR_CENTRE,
                trailing = {
                    SheetButton(stringResource(R.string.settings_done), sheetButtonText()) {
                        scope.launch {
                            sheetState.hide()
                            dismissed()
                        }
                    }
                },
            )
            Column(
                Modifier.weight(1f).fillMaxWidth().padding(top = PLAIN_VIEW_TOP, bottom = footInset()),
                verticalArrangement = Arrangement.spacedBy(DETAIL_SPACING),
            ) {
                Spacer(Modifier.weight(1f))
                CardFace(card)
                PointsInfo(card, currencyCode)
                Spacer(Modifier.weight(1f))
                Spacer(Modifier.weight(1f))
            }
        }
    }
}

/** The card itself (:353-399), its text white or black, whichever reads on the card's colour. */
@Composable
private fun CardFace(card: LoyaltyCard) {
    val text = ClearlistTheme.colors.text
    val fill = Rgb.fromHex(card.accentColorHex).toColor()
    val ink = Contrast.textOn(fill)
    Column(
        Modifier
            .padding(horizontal = DETAIL_INSET)
            .fillMaxWidth()
            .background(fill, RoundedCornerShape(FACE_RADIUS))
            .padding(horizontal = 24.dp, vertical = 32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        BasicText(card.emoji, style = appText(64f, text), maxLines = 1)
        BasicText(card.cardName, style = appText(24f, ink, FontWeight.Bold).copy(textAlign = TextAlign.Center))
        BasicText(card.storeName, style = appText(16f, ink.copy(alpha = 0.8f)).copy(textAlign = TextAlign.Center))
        card.cardNumber?.let { number ->
            val barcode = remember(number, card.barcodeFormat) { LoyaltyBarcode.make(number, card.barcodeFormat) }
            Column(
                Modifier.padding(top = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                barcode?.let { LoyaltyBarcodeView(it, Modifier.padding(horizontal = 20.dp).fillMaxWidth().height(BARCODE_HEIGHT)) }
                BasicText(number, style = appText(18f, ink, FontWeight.Medium, FontDesign.MONOSPACED))
            }
        }
    }
}

/** The points (:401-425). */
@Composable
private fun PointsInfo(
    card: LoyaltyCard,
    currencyCode: String,
) {
    val colors = ClearlistTheme.colors
    val unit = CurrencyFormat.asCurrencyWhole(1.0, currencyCode, LocalLocale.current.platformLocale)
    Column(
        Modifier
            .padding(horizontal = DETAIL_INSET)
            .fillMaxWidth()
            .background(colors.field, RoundedCornerShape(POINTS_RADIUS))
            .padding(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BasicText(card.pointsName, style = appText(15f, colors.text, FontWeight.SemiBold))
        Row(horizontalArrangement = Arrangement.spacedBy(20.dp)) {
            val locale = LocalLocale.current.platformLocale
            PointsFigure(LoyaltyCardPoints.perUnit(card, locale), stringResource(R.string.loyalty_per_spent, unit))
            PointsFigure(LoyaltyCardPoints.value(card, currencyCode), stringResource(R.string.loyalty_per_point))
        }
    }
}

@Composable
private fun PointsFigure(
    value: String,
    caption: String,
) {
    val colors = ClearlistTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        BasicText(value, style = appText(20f, colors.text, FontWeight.Bold))
        BasicText(caption, style = appText(12f, colors.textSecondary))
    }
}

/**
 * A card's barcode, black on white (iOS `EAN13BarcodeView` and Core Image's pictures): EAN-13 bars in whole-point
 * module widths, centred with nine modules of quiet zone each side ([BarLayout]), filling the space on white; a
 * Code 128 or QR code as Core Image draws it (its quiet zone included, [LoyaltyBarcode.Matrix.imageWidth]) scaled to
 * fit the space and centred, each module's edges on whole pixels as an unsmoothed image's are.
 */
@Composable
internal fun LoyaltyBarcodeView(
    barcode: LoyaltyBarcode,
    modifier: Modifier = Modifier,
) {
    when (barcode) {
        is LoyaltyBarcode.Ean13Bars ->
            Canvas(modifier.background(Color.White)) {
                val layout = BarLayout.of(barcode.modules.size, floor(size.width / density).toInt())
                barcode.modules.forEachIndexed { index, isBar ->
                    if (isBar) {
                        val left = (layout.originX + index * layout.moduleWidth).dp.toPx()
                        drawRect(Color.Black, Offset(left, 0f), Size(layout.moduleWidth.dp.toPx(), size.height))
                    }
                }
            }
        is LoyaltyBarcode.Matrix ->
            Canvas(modifier) {
                val scale = min(size.width / barcode.imageWidth, size.height / barcode.imageHeight)
                val left = (size.width - barcode.imageWidth * scale) / 2
                val top = (size.height - barcode.imageHeight * scale) / 2

                fun edgeX(column: Int) = (left + column * scale).roundToInt().toFloat()

                fun edgeY(row: Int) = (top + row * scale).roundToInt().toFloat()
                drawRect(
                    Color.White,
                    Offset(edgeX(0), edgeY(0)),
                    Size(edgeX(barcode.imageWidth) - edgeX(0), edgeY(barcode.imageHeight) - edgeY(0)),
                )
                // A Code 128's rows are all alike: each bar is drawn once, from the top of the bars to their foot.
                val rows = if (barcode.isBars) listOf(barcode.quietZone) else (0 until barcode.imageHeight).toList()
                for (y in rows) {
                    val from = edgeY(y)
                    val to = if (barcode.isBars) edgeY(barcode.imageHeight - barcode.quietZone) else edgeY(y + 1)
                    for (x in 0 until barcode.imageWidth) {
                        if (barcode.isDark(x, y)) drawRect(Color.Black, Offset(edgeX(x), from), Size(edgeX(x + 1) - edgeX(x), to - from))
                    }
                }
            }
    }
}

private val RATE_FIELD_WIDTH = 80.dp

private val DETAIL_SPACING = 24.dp
private val DETAIL_INSET = 24.dp
private val FACE_RADIUS = 20.dp
private val POINTS_RADIUS = 14.dp
private val BARCODE_HEIGHT = 80.dp
