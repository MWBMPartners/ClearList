package com.mwbm.clearlist.feature.bills

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.glass
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import kotlinx.coroutines.launch

/** iOS has these as accessibility identifiers; Android's testTags are identical (docs/plans/designs/M7-bills.md §5.8). */
internal object BillTags {
    // Claim screen (ViewsBillClaimView.swift)
    const val DONE = "bill-done"
    const val CLOSED = "bill-closed"
    const val COMPLIANCE = "bill-compliance"
    const val PROGRESS = "bill-progress"
    const val YOUR_TOTAL = "bill-your-total"
    const val OWE = "bill-owe"
    const val PUT_IN = "bill-put-in"
    const val UNCLAIMED = "bill-unclaimed"
    const val TOAST = "bill-toast"
    const val MENU = "bill-menu"
    const val EDIT = "bill-edit"
    const val SPLIT_REST = "bill-split-rest"
    const val PEOPLE = "bill-people"
    const val SHARE_SUMMARY = "bill-share-summary"
    const val CLOSE = "bill-close"
    const val REOPEN = "bill-reopen"
    const val DELETE = "bill-delete"
    const val EDIT_LINE_NAME = "bill-edit-line-name"
    const val EDIT_LINE_QUANTITY = "bill-edit-line-quantity"
    const val EDIT_LINE_PRICE = "bill-edit-line-price"

    fun claimingFor(name: String) = "bill-claiming-for-$name"

    fun line(name: String) = "bill-line-$name"

    /** The None capsule of a line (ViewsBillClaimView.swift `bill-had-none-\(line.name)`). */
    fun hadNone(name: String) = "bill-had-none-$name"

    fun breakdown(component: String) = "bill-breakdown-$component"

    // Editor (ViewsBillEditorView.swift)
    const val CANCEL = "bill-cancel"
    const val SAVE = "bill-save"
    const val MERCHANT = "bill-merchant"
    const val DATE = "bill-date"
    const val DATE_REMOVE = "bill-date-remove"
    const val CURRENCY = "bill-currency"
    const val ADD_LINE = "bill-add-line"
    const val TOO_MANY_LINES = "bill-too-many-lines"
    const val LINES_TOTAL = "bill-lines-total"
    const val TOTAL = "bill-total"
    const val TOTAL_MISMATCH = "bill-total-mismatch"
    const val DISCOUNT_TOO_BIG = "bill-discount-too-big"
    const val TOO_LARGE = "bill-too-large"
    const val ADD_GUEST = "bill-add-guest"
    const val MODE = "bill-mode"
    const val PAYER = "bill-payer"

    fun lineName(index: Int) = "bill-line-name-$index"

    fun lineQuantity(index: Int) = "bill-line-quantity-$index"

    fun lineStepper(index: Int) = "bill-line-stepper-$index"

    fun lineTotal(index: Int) = "bill-line-total-$index"

    fun extra(id: String) = "bill-$id"

    fun split(id: String) = "bill-split-$id"

    fun person(name: String) = "bill-person-$name"

    fun suggest(name: String) = "bill-suggest-$name"

    // Totals, Share Among
    const val SHARE_CONFIRM = "bill-share-confirm"
    const val CASH_OVER = "bill-cash-over"
    const val PEOPLE_UNCLAIMED = "bill-people-unclaimed"

    fun shareAmong(name: String) = "bill-share-among-$name"

    fun personTotal(name: String) = "bill-people-$name"

    // Bills list (ViewsBillsListView.swift)
    const val BILLS_DONE = "bills-done"
    const val BILLS_EMPTY = "bills-empty"
    const val BILLS_SCAN = "bills-scan"
    const val BILLS_ADD = "bills-add"

    fun row(title: String) = "bill-row-$title"
}

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
internal fun billText(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** `Font.app(_:weight:)`: a SwiftUI text style at the size the current style sets it, in [color]. */
@Composable
@ReadOnlyComposable
internal fun billText(
    style: AppTextStyle,
    color: Color,
    weight: FontWeight? = null,
): TextStyle = AppFont.app(style, weight).copy(color = color)

/** An SF Symbol at [pointSize] (Material glyphs fill about four fifths of their box, so the box is 1.25 ×). */
@Composable
internal fun BillSymbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    contentDescription: String? = null,
) {
    SymbolIcon(symbol, contentDescription, tint, modifier, with(LocalDensity.current) { (pointSize * 1.25f).sp.toDp() })
}

/** The foot of a sheet, clear of the navigation bar (or, drawn in place, the home indicator it stands in for). */
@Composable
internal fun NavigationBarClearance(modifier: Modifier = Modifier) {
    val inPlace = LocalSheetsInPlace.current
    Box(
        modifier.then(
            if (inPlace != null) Modifier.height(inPlace.bottomInset) else Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars),
        ),
    )
}

/** A sheet's bar: 66 tall, its title and buttons 37 below the top, as the Form sheets measured. */
internal val BAR_HEIGHT = 66.dp
internal val BAR_CENTRE = 37.dp

/** A bar button's text: the style's text colour, semibold when it confirms. */
@Composable
@ReadOnlyComposable
internal fun barButtonText(semibold: Boolean = false): TextStyle =
    billText(17f, ClearlistTheme.colors.text, if (semibold) FontWeight.SemiBold else FontWeight.Normal)

/** A round glass button for a bar (iOS 26's toolbar glass): [symbol] in the text colour, 44 × 44. */
@Composable
internal fun BarIconButton(
    symbol: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = CircleShape
    Box(
        modifier
            .size(44.dp)
            .glass(shape)
            .clip(shape)
            .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClickLabel = null, onClick = onClick)
            .semantics { contentDescription = description },
        contentAlignment = Alignment.Center,
    ) { BillSymbol(symbol, 17f, ClearlistTheme.colors.text) }
}

/**
 * A sheet over the screen that opened it (iOS `.sheet`), [detents] high: [content] gets a `close` that slides it away and then
 * calls [onDismiss]; a drag, the dim or Back close it too.
 */
@Composable
internal fun BillSheet(
    onDismiss: () -> Unit,
    detents: List<SheetDetent> = listOf(SheetDetent.Large),
    initialDetent: SheetDetent = detents.first(),
    dismissible: Boolean = true,
    content: @Composable ColumnScope.(close: () -> Unit) -> Unit,
) {
    val sheet = rememberClearlistSheetState(detents, initialDetent, dismissible = dismissible)
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    var closed by remember { mutableStateOf(false) }
    val close: () -> Unit = {
        if (!closed) {
            closed = true
            scope.launch {
                sheet.hide()
                dismissed()
            }
        }
    }
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, detents.size > 1, ClearlistTheme.colors.canvas) {
        Column(Modifier.fillMaxSize()) { content(close) }
    }
}

/** The small "Guest" mark beside a guest's name (iOS `GuestBadge`, ViewsBillShareAmongSheet.swift:88-100). */
@Composable
internal fun GuestBadge(modifier: Modifier = Modifier) {
    val colors = ClearlistTheme.colors
    BasicText(
        stringResource(R.string.bill_guest),
        modifier.background(colors.field, CircleShape).padding(horizontal = 6.dp, vertical = 2.dp),
        style = billText(AppTextStyle.CAPTION, colors.textSecondary),
    )
}

/** A one-line text field in a form row: [placeholder] while empty, [style] for the text. */
@Composable
internal fun BillTextField(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    style: TextStyle = billText(AppTextStyle.BODY, ClearlistTheme.colors.text),
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    textAlign: TextAlign = TextAlign.Start,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
) {
    val colors = ClearlistTheme.colors
    BasicTextField(
        value,
        onValueChange,
        modifier,
        textStyle = style.copy(textAlign = textAlign),
        singleLine = true,
        keyboardOptions = keyboardOptions,
        keyboardActions = keyboardActions,
        cursorBrush = SolidColor(colors.accent),
        decorationBox = { inner ->
            Box(contentAlignment = if (textAlign == TextAlign.End) Alignment.CenterEnd else Alignment.CenterStart) {
                if (value.isEmpty()) BasicText(placeholder, style = style.copy(color = formTertiaryLabel(), textAlign = textAlign))
                inner()
            }
        },
    )
}
