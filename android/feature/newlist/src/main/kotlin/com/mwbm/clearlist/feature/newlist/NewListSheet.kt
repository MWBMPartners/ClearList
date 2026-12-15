package com.mwbm.clearlist.feature.newlist

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.data.PlaceSearch
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.MinTouch
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.ListColourSwatches
import com.mwbm.clearlist.core.designsystem.component.ListKindPicker
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.RangeCalendar
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.listKindTag
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.DateRangePick
import com.mwbm.clearlist.core.featureslogic.TripText
import com.mwbm.clearlist.core.featureslogic.TripTime
import com.mwbm.clearlist.core.model.ClearList
import com.mwbm.clearlist.core.model.Place
import com.mwbm.clearlist.feature.listdetail.PlaceSearchPage
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId

/** The name field (iOS `new-list-name`). */
public const val NEW_LIST_NAME_TAG: String = "new-list-name"

/** The create button (iOS `create-list`). */
public const val CREATE_LIST_TAG: String = "create-list"

/** A kind in the picker (iOS `kind-{id}`). */
public fun kindTag(kind: ListKind): String = listKindTag(kind)

/** New List's heights (iOS `.presentationDetents([.fraction(0.68), .large])`): it opens at 0.68, a keyboard raises it. */
public val NewListDetents: List<SheetDetent> = listOf(SheetDetent.Fraction(0.68f), SheetDetent.Large)

/** What the sheet's controls do. */
public class NewListActions(
    public val onCancel: () -> Unit = {},
    public val typeName: (String) -> Unit = {},
    public val pickKind: (ListKind) -> Unit = {},
    public val pickColor: (String) -> Unit = {},
    public val chooseTemplate: (ClearList) -> Unit = {},
    public val typeBudget: (String) -> Unit = {},
    public val useSuggestedBudget: () -> Unit = {},
    public val create: () -> Unit = {},
    /** A new trip's Where and When (F2 §1.1): a place for the row at an index, else a new one (F5 §1). */
    public val pickTripPlace: (Place, Int?) -> Unit = { _, _ -> },
    public val removeTripPlace: (Int) -> Unit = {},
    public val pickTripDays: (DateRangePick) -> Unit = {},
    /** F7 §1: a place's own days, and back to the suggested ones. */
    public val pinTripDays: (Int, Pair<String, String>) -> Unit = { _, _ -> },
    public val unpinTripDays: (Int) -> Unit = {},
    public val placeQuery: (String) -> Unit = {},
    public val resolvePlace: suspend (PlaceSearch.Suggestion) -> Place? = { null },
)

/**
 * The New List sheet over Home (iOS `NewListSheet`), as presentation [presentation] of [viewModel] (a new id each
 * time it opens). Create makes the list, hands it to [onOpenList] to push, and slides the sheet away; Cancel, a drag
 * down, the dim or Back just slide it away. [onDismiss] runs once it has gone.
 */
@Composable
public fun NewListSheet(
    viewModel: NewListViewModel,
    presentation: String,
    onOpenList: (ClearList) -> Unit,
    onDismiss: () -> Unit,
) {
    // A fresh form for each opening; the sheet is still below the window while it's read.
    LaunchedEffect(viewModel, presentation) { viewModel.present(presentation) }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val sheetState = rememberClearlistSheetState(NewListDetents)
    val scope = rememberCoroutineScope()
    val open by rememberUpdatedState(onOpenList)
    val dismissed by rememberUpdatedState(onDismiss)
    val actions =
        remember(viewModel, sheetState) {
            val close: () -> Unit = {
                scope.launch {
                    sheetState.hide()
                    dismissed()
                }
            }
            NewListActions(
                onCancel = close,
                typeName = viewModel::typeName,
                pickKind = viewModel::pickKind,
                pickColor = viewModel::pickColor,
                chooseTemplate = viewModel::chooseTemplate,
                typeBudget = viewModel::typeBudget,
                useSuggestedBudget = viewModel::useSuggestedBudget,
                pickTripPlace = viewModel::pickTripPlace,
                removeTripPlace = viewModel::removeTripPlace,
                pickTripDays = viewModel::pickTripDays,
                pinTripDays = viewModel::pinTripDays,
                unpinTripDays = viewModel::unpinTripDays,
                placeQuery = viewModel::placeQuery,
                resolvePlace = viewModel::resolvePlace,
                create = {
                    scope.launch {
                        // iOS dismisses and opens the list together: the list is pushed under the sheet as it goes.
                        val list = viewModel.create() ?: return@launch
                        open(list)
                        sheetState.hide()
                        dismissed()
                    }
                },
            )
        }
    NewListSheet(state, actions, onDismiss = { dismissed() }, sheetState = sheetState)
}

/** The New List sheet showing [state], at [sheetState]'s detent; [onDismiss] runs once a drag, the dim or Back has slid it away. */
@Composable
public fun NewListSheet(
    state: NewListState,
    actions: NewListActions,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sheetState: ClearlistSheetState = rememberClearlistSheetState(NewListDetents),
    focusesName: Boolean = true,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, modifier = modifier, state = sheetState, containerColor = sheetBackground()) {
        NewListContent(state, actions, focusesName)
    }
}

/**
 * The sheet's content (ViewsNewListSheet.swift:71-121): Cancel and the title, then the form in a scroll view
 * (templates, the name row, Type, Colour, Budget; 20 in from the sides, 28 apart), then a divider and the create
 * button, above the keyboard. A new trip's Where and When sit under the name (F2 §1.1); Where opens Find a Place in the
 * sheet, as iOS pushes it.
 */
@Composable
internal fun NewListContent(
    state: NewListState,
    actions: NewListActions,
    focusesName: Boolean = true,
) {
    val title = stringResource(R.string.new_list_title)
    val inPlace = LocalSheetsInPlace.current
    // Clear of the navigation bar, and of the keyboard while it shows.
    val insets =
        if (inPlace != null) {
            Modifier.padding(bottom = inPlace.bottomInset)
        } else {
            Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        }
    val tint = ClearlistTheme.tokens.listBaseColor(state.form.colorHex)
    var searching by rememberSaveable { mutableStateOf(false) }
    // The place row Find a Place changes; null adds a place (F5 §1, iOS `tripPlaceIndex`).
    var placeIndex by rememberSaveable { mutableStateOf<Int?>(null) }
    // Here, not in the rows, so it outlives Find a Place: a place picked while no days are set opens it (F5 §1).
    var showCalendar by rememberSaveable { mutableStateOf(false) }
    // The name takes the keyboard as the sheet opens, not again when Find a Place hands the form back (F2 §1.1): the keyboard
    // would cover the When row's calendar (iOS `appeared`).
    var nameFocused by rememberSaveable { mutableStateOf(false) }
    BackHandler(enabled = searching) { searching = false }
    if (searching) {
        // Find a Place starts on the place being changed, else (the first place) the typed name, else empty (iOS `tripPlaceQuery`).
        val changing = placeIndex?.let { state.trip.places.getOrNull(it) }
        Box(Modifier.fillMaxSize().then(insets)) {
            PlaceSearchPage(
                state.placeSearch,
                initialQuery = changing?.name ?: if (state.trip.places.isEmpty()) state.form.trimmedName else "",
                onQuery = actions.placeQuery,
                onResolve = actions.resolvePlace,
                onPicked = { picked ->
                    actions.pickTripPlace(picked, placeIndex)
                    placeIndex = null
                    if (state.trip.range.saved == null) showCalendar = true
                    searching = false
                },
                onBack = { searching = false },
                backLabel = title,
            )
        }
        return
    }
    Column(Modifier.fillMaxSize().then(insets).semantics { paneTitle = title }) {
        NavigationBar(title, actions.onCancel)
        Column(
            Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(start = SIDE_PADDING, end = SIDE_PADDING, top = 28.dp, bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(28.dp),
        ) {
            if (state.templates.isNotEmpty()) TemplateSection(state, actions.chooseTemplate)
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                NameRow(state, tint, actions.typeName, actions.create, focusesName && !nameFocused) { nameFocused = true }
                if (state.makesTrip) {
                    TripRows(
                        state,
                        tint,
                        showCalendar,
                        { showCalendar = it },
                        { index ->
                            placeIndex = index
                            searching = true
                        },
                        actions.removeTripPlace,
                        actions.pickTripDays,
                        actions.pinTripDays,
                        actions.unpinTripDays,
                    )
                }
            }
            Section(stringResource(R.string.new_list_type)) { ListKindPicker(state.form.kind, tint, actions.pickKind) }
            Section(stringResource(R.string.new_list_colour)) { ListColourSwatches(state.form.colorHex, actions.pickColor) }
            // A trip shows no budget anywhere (its spending is its bills), so it isn't asked for (iOS `if !makesTrip`).
            if (!state.makesTrip) BudgetSection(state, tint, actions.typeBudget, actions.useSuggestedBudget)
        }
        Box(Modifier.fillMaxWidth().height(Dp.Hairline).background(separator()))
        CreateButton(state, tint, actions.create)
    }
}

/** Cancel (secondary) and "New List" in the sheet's inline navigation bar: 44 tall, 16 below the sheet's top. */
@Composable
private fun NavigationBar(
    title: String,
    onCancel: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp).height(BAR_BUTTON_HEIGHT)) {
        // iOS 26 draws Cancel as a glass capsule: white with a soft shadow in light mode, a lifted grey with a faint
        // rim in dark (measured from docs/ios-reference/components/newlist-*).
        val shape = StyleMetrics.Capsule
        val fill = if (tokens.darkMode) Color(0xFF252527) else Color.White
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 16.dp)
                .height(BAR_BUTTON_HEIGHT)
                .then(
                    if (tokens.darkMode) {
                        Modifier.border(1.dp, Color.White.copy(alpha = 0.1f), shape)
                    } else {
                        Modifier.dropShadow(
                            shape,
                            Shadow(radius = 10.dp, color = Color.Black.copy(alpha = 0.08f), offset = DpOffset(0.dp, 2.dp)),
                        )
                    },
                ).clip(shape)
                .background(fill, shape)
                .clickable(role = Role.Button, onClick = onCancel)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            BasicText(stringResource(R.string.new_list_cancel), style = text(17f, tokens.colors.textSecondary), maxLines = 1)
        }
        BasicText(
            title,
            Modifier.align(Alignment.Center).semantics { heading() },
            style = text(17f, label(), FontWeight.SemiBold),
            maxLines = 1,
        )
    }
}

/** A section's label (iOS `sheetSectionLabel`): 13 semibold, upper case, tracked 0.5, secondary; its content 12 below. */
@Composable
private fun Section(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        SectionLabel(title)
        content()
    }
}

@Composable
private fun SectionLabel(title: String) {
    BasicText(
        title.uppercase(LocalLocale.current.platformLocale),
        style = text(13f, ClearlistTheme.colors.textSecondary, FontWeight.SemiBold).copy(letterSpacing = 0.5.sp),
        maxLines = 1,
    )
}

/**
 * "Start from a Template" (ViewsNewListSheet.swift:154-191): a chip per template with its emoji, name and item
 * count, filled with the template's colour while chosen; tapping the chosen one again deselects it.
 */
@Composable
private fun TemplateSection(
    state: NewListState,
    onChoose: (ClearList) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    Section(stringResource(R.string.new_list_templates)) {
        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 2.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (template in state.templates) {
                val selected = state.chosenTemplate?.list?.key == template.list.key
                val fill by animateColorAsState(
                    if (selected) tokens.listBaseColor(template.list.accentColorHex) else tokens.colors.field,
                    tween(150, easing = ClearlistEasing.EaseInOut),
                    label = "template chip",
                )
                val onFill = tokens.listColors(template.list.accentColorHex).onBase
                val content = if (selected) onFill else tokens.colors.text
                val shape = RoundedCornerShape(12.dp)
                Row(
                    Modifier
                        .clip(shape)
                        .background(fill, shape)
                        .clickable(role = Role.Button) { onChoose(template.list) }
                        .semantics { this.selected = selected }
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(template.list.emoji, style = text(17f, content))
                    Column {
                        BasicText(
                            template.list.name,
                            style = text(13f, content, FontWeight.SemiBold),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        BasicText(
                            pluralStringResource(R.plurals.new_list_template_items, template.itemCount, template.itemCount),
                            style = text(11f, if (selected) onFill.copy(alpha = 0.85f) else tokens.colors.textSecondary),
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

/**
 * The list's icon tile and the name field (ViewsNewListSheet.swift:125-150): a 60 × 60 tile in the list's colour
 * with its kind's icon (hidden from TalkBack), and the field, focused as the sheet opens. The keyboard's Go creates
 * the list, as Create does ([onGo], F3 §4), judged on the field's own text, which can be ahead of the form (as iOS
 * reads its live text); on a Trip it's Done and only closes the keyboard, as Where and When are below.
 */
@Composable
private fun NameRow(
    state: NewListState,
    tint: Color,
    onType: (String) -> Unit,
    onGo: () -> Unit,
    focusesName: Boolean,
    onFocused: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val tile by animateColorAsState(tint, tween(150, easing = ClearlistEasing.EaseInOut), label = "name tile")
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    if (focusesName) {
        LaunchedEffect(Unit) {
            focus.requestFocus()
            onFocused()
        }
    }
    val name = rememberFieldText(state.form.name)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(60.dp)
                .background(tile, RoundedCornerShape(14.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) { Symbol(state.form.symbol, 26f, tokens.listColors(state.form.colorHex).onBase, scales = false) }
        val style = text(18f, colors.text, FontWeight.Medium)
        BasicTextField(
            value = name.text,
            onValueChange = {
                name.typed(it)
                onType(it)
            },
            singleLine = true,
            textStyle = style,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions =
                KeyboardOptions(
                    capitalization = KeyboardCapitalization.Sentences,
                    imeAction = if (state.makesTrip) ImeAction.Done else ImeAction.Go,
                ),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }, onGo = { if (name.text.isNotBlank()) onGo() }),
            modifier =
                Modifier
                    .padding(start = 10.dp)
                    .weight(1f)
                    .heightIn(min = 60.dp)
                    .focusRequester(focus)
                    .testTag(NEW_LIST_NAME_TAG),
            decorationBox = { field ->
                Box(
                    Modifier
                        .heightIn(min = 60.dp)
                        .background(colors.field, RoundedCornerShape(12.dp))
                        .padding(start = 14.dp, end = 16.dp, top = 18.dp, bottom = 18.dp),
                    contentAlignment = Alignment.CenterStart,
                ) {
                    if (name.text.isEmpty()) {
                        BasicText(
                            stringResource(R.string.new_list_name_prompt),
                            style = style.copy(color = tokens.system.placeholder),
                            maxLines = 1,
                        )
                    }
                    field()
                }
            },
        )
    }
}

/**
 * "Budget (optional)" (ViewsNewListSheet.swift:252-303): the currency's symbol in a washed circle, the amount field
 * (a decimal keyboard), the "✨ Suggested: £75" pill while the field is empty and recent receipts suggest one, and the
 * helper line.
 */
@Composable
private fun BudgetSection(
    state: NewListState,
    tint: Color,
    onType: (String) -> Unit,
    onUseSuggestion: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val focusManager = LocalFocusManager.current
    val locale = LocalLocale.current.platformLocale
    val budget = rememberFieldText(state.form.budgetText)
    Section(stringResource(R.string.new_list_budget)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(28.dp).background(tint.copy(alpha = 0.1f), CircleShape), contentAlignment = Alignment.Center) {
                BasicText(
                    CurrencyFormat.symbol(state.currencyCode, locale),
                    style = text(17f, colors.textSecondary, FontWeight.Medium),
                    maxLines = 1,
                )
            }
            val style = text(16f, colors.text)
            BasicTextField(
                value = budget.text,
                onValueChange = {
                    budget.typed(it)
                    onType(it)
                },
                singleLine = true,
                textStyle = style,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                modifier = Modifier.weight(1f),
                decorationBox = { field ->
                    Box(
                        Modifier
                            .background(colors.field, RoundedCornerShape(10.dp))
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (budget.text.isEmpty()) {
                            BasicText(
                                stringResource(R.string.new_list_budget_prompt),
                                style = style.copy(color = tokens.system.placeholder),
                                maxLines = 1,
                            )
                        }
                        field()
                    }
                },
            )
        }
        AnimatedVisibility(
            visible = state.showsSuggestedBudget,
            enter = fadeIn(ClearlistMotion.iosSpring(0.3, 1.0)) + scaleIn(ClearlistMotion.iosSpring(0.3, 1.0), initialScale = 0.9f),
            exit = fadeOut(ClearlistMotion.iosSpring(0.2, 1.0)) + scaleOut(ClearlistMotion.iosSpring(0.2, 1.0), targetScale = 0.9f),
        ) {
            val amount = state.suggestedBudget?.let { CurrencyFormat.asCurrencyWhole(it, state.currencyCode, locale) }.orEmpty()
            Row(
                Modifier
                    .clip(StyleMetrics.Capsule)
                    .background(tint.copy(alpha = 0.1f), StyleMetrics.Capsule)
                    .clickable(role = Role.Button, onClick = onUseSuggestion)
                    .padding(horizontal = 10.dp, vertical = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("sparkles", 11f, tint)
                BasicText(
                    stringResource(R.string.new_list_suggested_budget, amount),
                    style = text(12f, tint, FontWeight.Medium),
                    maxLines = 1,
                )
            }
        }
        BasicText(stringResource(R.string.new_list_budget_help), style = text(12f, colors.textSecondary))
    }
}

/**
 * "Create List" with a plus ("Create Trip" when it makes a trip), or "Create with n Items" from a template
 * (ViewsNewListSheet.swift:605-622), in the list's colour; until the name has more than spaces, [AccentButton]'s
 * disabled grey, and it does nothing.
 */
@Composable
private fun CreateButton(
    state: NewListState,
    tint: Color,
    onCreate: () -> Unit,
) {
    val canCreate = state.form.canCreate
    val template = state.chosenTemplate
    val text =
        if (template == null) {
            stringResource(if (state.makesTrip) R.string.new_list_create_trip else R.string.new_list_create)
        } else {
            pluralStringResource(R.plurals.new_list_create_with_items, template.itemCount, template.itemCount)
        }
    AccentButton(
        text = text,
        onClick = onCreate,
        modifier =
            Modifier
                .padding(PaddingValues(start = SIDE_PADDING, end = SIDE_PADDING, top = 14.dp, bottom = 32.dp))
                .testTag(CREATE_LIST_TAG),
        color = tint,
        symbol = if (template == null) "plus" else "plus.square.on.square",
        enabled = canCreate,
    )
}

/**
 * A field's text, held by the sheet so typing never waits for the form to come back from the view model: a field fed
 * from the view model's flow lost and reordered keys typed faster than the flow's round trip (on the emulator "Sam's
 * wedding" came out "Sam's wedingd"). The form's text arrives later through [formHas], which drops echoes of what was
 * typed and takes anything else, which the form set itself (a template's name and budget, the suggested budget).
 */
@Stable
private class FieldText(
    initial: String,
) {
    var text: String by mutableStateOf(initial)
        private set

    /** The form text last seen, so each one is looked at once. */
    var seen: String = initial

    /** Typed, not yet seen back from the form. */
    private val sent = ArrayDeque<String>()

    fun typed(value: String) {
        text = value
        sent.addLast(value)
    }

    fun formHas(value: String) {
        val echo = sent.indexOf(value)
        when {
            value == text -> sent.clear()
            echo >= 0 -> repeat(echo + 1) { sent.removeFirst() }
            else -> {
                text = value
                sent.clear()
            }
        }
    }
}

/** [FieldText] for the form's [formText], told of each new value as the composition applies. */
@Composable
private fun rememberFieldText(formText: String): FieldText {
    val field = remember { FieldText(formText) }
    SideEffect {
        if (formText != field.seen) {
            field.seen = formText
            field.formHas(formText)
        }
    }
    return field
}

/**
 * A new trip's places and days (F2 §1.1, F5 §1; iOS `tripRows`): "Add a place" opens Find a Place (`new-trip-place`); each
 * picked place has a row (tap to change it) and a remove button, the first with F2's tags (`new-trip-place`,
 * `new-trip-place-remove`), the second and later counting from 2; "Add another place" (`new-trip-place-add`) adds one. With
 * two or more places, each shows its share of the days and a note says each becomes a stop (`new-trip-places-note`). "Add
 * dates" shows the range calendar (`new-trip-dates`): local days on the phone's calendar, which Create stores at noon in the
 * place's zone, as Trip Details does.
 */
@Composable
private fun TripRows(
    state: NewListState,
    tint: Color,
    showCalendar: Boolean,
    onShowCalendar: (Boolean) -> Unit,
    onFindPlace: (Int?) -> Unit,
    onRemovePlace: (Int) -> Unit,
    onDays: (DateRangePick) -> Unit,
    onPin: (Int, Pair<String, String>) -> Unit,
    onUnpin: (Int) -> Unit,
) {
    val colors = ClearlistTheme.colors
    // On the list's colour, and the list's colour as text (iOS `onAccentColor`, `accentInk`).
    val listColors = ClearlistTheme.tokens.listColors(state.form.colorHex)
    // F7 §1: the place row whose days' calendar is open, and its pick so far (iOS `tripShareRow`, `tripShareDraft`).
    var shareRow by rememberSaveable { mutableStateOf<Int?>(null) }
    var draftFirst by rememberSaveable { mutableStateOf<String?>(null) }
    var draftLast by rememberSaveable { mutableStateOf<String?>(null) }
    var draftProposed by rememberSaveable { mutableStateOf(false) }
    val pins = state.trip.activePins
    val today = TripTime.localDate(Instant.now(), ZoneId.systemDefault())
    val locale = LocalLocale.current.platformLocale
    val places = state.trip.places
    val shares = state.trip.shares
    val days = state.trip.range.saved
    val findHint = stringResource(R.string.new_trip_place_hint)
    val changeHint = stringResource(R.string.new_trip_change_place_hint)
    val addHint = stringResource(R.string.new_trip_add_another_place_hint)
    val calendarHint = stringResource(if (showCalendar) R.string.new_trip_dates_hide else R.string.new_trip_dates_show)
    val removeLabel = stringResource(R.string.new_trip_remove_place)
    val findAlpha = if (state.canFindPlace) 1f else DISABLED_ALPHA
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(colors.field)) {
            if (places.isEmpty()) {
                TripRow(
                    "mappin.and.ellipse",
                    stringResource(R.string.new_trip_add_place),
                    false,
                    tint,
                    Modifier
                        .alpha(findAlpha)
                        .clickable(enabled = state.canFindPlace, role = Role.Button, onClickLabel = findHint) { onFindPlace(null) }
                        .testTag("new-trip-place"),
                )
            }
            places.forEachIndexed { index, place ->
                if (index > 0) TripRowDivider()
                val suffix = if (index == 0) "" else "-${index + 1}"
                val share = shares.getOrNull(index)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        TripRow(
                            "mappin.and.ellipse",
                            place.name,
                            true,
                            tint,
                            Modifier
                                .alpha(findAlpha)
                                .clickable(enabled = state.canFindPlace, role = Role.Button, onClickLabel = changeHint) {
                                    onFindPlace(index)
                                }.testTag("new-trip-place$suffix"),
                        )
                        if (share != null) {
                            TripShareChip(
                                TripText.dayRange(share.first, share.second, locale),
                                pinned = index in pins,
                                open = shareRow == index,
                                tint = tint,
                                ink = listColors.ink,
                                modifier =
                                    // Its 48 dp target drawn where the 44 dp one was: 2 higher, and no room kept below it.
                                    Modifier
                                        .padding(start = 50.dp)
                                        .offset(y = (-10).dp)
                                        .testTag("new-trip-place-days$suffix"),
                            ) {
                                if (shareRow == index) {
                                    shareRow = null
                                } else {
                                    // A draft, as Add Stop's: one tap on a later day than its first moves its last day.
                                    draftFirst = share.first
                                    draftLast = share.second
                                    draftProposed = true
                                    onShowCalendar(false)
                                    shareRow = index
                                }
                            }
                        }
                    }
                    Box(
                        Modifier
                            .size(MinTouch)
                            .clickable(role = Role.Button) {
                                onRemovePlace(index)
                                shareRow = null
                            }.semantics { contentDescription = removeLabel }
                            .testTag("new-trip-place-remove$suffix"),
                        contentAlignment = Alignment.Center,
                    ) { Symbol("xmark.circle.fill", 17f, colors.textSecondary) }
                    Box(Modifier.width(4.dp))
                }
                if (shareRow == index) {
                    RangeCalendar(
                        DateRangePick(draftFirst, draftLast, draftProposed),
                        { pick ->
                            draftFirst = pick.first
                            draftLast = pick.last
                            draftProposed = pick.proposed
                            // A whole range the user tapped is that place's own (F7 §1).
                            val picked = pick.saved
                            if (!pick.proposed && pick.last != null && picked != null) {
                                onPin(index, picked)
                                shareRow = null
                            }
                        },
                        today,
                        Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                        accent = tint,
                        onAccent = listColors.onBase,
                    )
                    if (index in pins) {
                        BasicText(
                            stringResource(R.string.new_trip_days_reset),
                            Modifier
                                .padding(start = 14.dp, end = 14.dp, bottom = 10.dp)
                                .clickable(role = Role.Button) {
                                    onUnpin(index)
                                    shareRow = null
                                }.testTag("new-trip-place-days-reset$suffix"),
                            style = text(13f, tint),
                        )
                    }
                }
            }
            if (places.isNotEmpty() && state.trip.canAddPlace) {
                TripRowDivider()
                TripRow(
                    "plus.circle",
                    stringResource(R.string.new_trip_add_another_place),
                    false,
                    tint,
                    Modifier
                        .alpha(findAlpha)
                        .clickable(enabled = state.canFindPlace, role = Role.Button, onClickLabel = addHint) { onFindPlace(null) }
                        .testTag("new-trip-place-add"),
                )
            }
            TripRowDivider()
            TripRow(
                "calendar",
                days?.let { TripText.dayRange(it.first, it.second, locale) } ?: stringResource(R.string.new_trip_add_dates),
                days != null,
                tint,
                Modifier
                    .clickable(role = Role.Button, onClickLabel = calendarHint) {
                        onShowCalendar(!showCalendar)
                        shareRow = null
                    }.testTag("new-trip-dates"),
                chevron = if (showCalendar) "chevron.up" else "chevron.down",
            )
            if (showCalendar) {
                RangeCalendar(
                    state.trip.range,
                    onDays,
                    today,
                    Modifier.padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    accent = tint,
                    onAccent = listColors.onBase,
                )
            }
        }
        if (places.size >= 2) {
            BasicText(
                stringResource(R.string.new_trip_places_note),
                Modifier.padding(horizontal = 4.dp).testTag("new-trip-places-note"),
                style = text(13f, colors.textSecondary),
            )
            if (shares.isNotEmpty() && pins.size < places.size) {
                BasicText(
                    stringResource(R.string.new_trip_days_note),
                    Modifier.padding(horizontal = 4.dp).testTag("new-trip-days-note"),
                    style = text(13f, colors.textSecondary),
                )
            }
        }
    }
}

/**
 * F7 §1 (iOS `tripShareChip`): a place's days under its name, grey in a dashed capsule while they are a suggestion, tinted
 * once the user has set them, the words then in the list's [ink]; a tap opens their calendar. TalkBack says "Suggested",
 * not grey alone.
 */
@Composable
private fun TripShareChip(
    days: String,
    pinned: Boolean,
    open: Boolean,
    tint: Color,
    ink: Color,
    modifier: Modifier,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    val hint = stringResource(if (open) R.string.new_trip_dates_hide else R.string.new_trip_days_hint)
    val suggested = stringResource(R.string.new_trip_days_suggested)
    val color = if (pinned) ink else colors.textSecondary
    val dashed = colors.textSecondary.copy(alpha = 0.5f)
    Box(
        modifier
            .heightIn(min = MinTouch)
            .clickable(role = Role.Button, onClickLabel = hint, onClick = onClick)
            .semantics(mergeDescendants = true) { if (!pinned) stateDescription = suggested },
        contentAlignment = Alignment.CenterStart,
    ) {
        Row(
            Modifier
                .clip(CircleShape)
                .then(if (pinned) Modifier.background(tint.copy(alpha = 0.12f)) else Modifier)
                .drawBehind {
                    if (!pinned) {
                        val stroke = 1.dp.toPx()
                        drawRoundRect(
                            dashed,
                            topLeft = Offset(stroke / 2, stroke / 2),
                            size = Size(size.width - stroke, size.height - stroke),
                            cornerRadius = CornerRadius(size.height / 2),
                            style = Stroke(stroke, pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 2.dp.toPx()))),
                        )
                    }
                }.padding(horizontal = 10.dp, vertical = 5.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BasicText(days, style = text(13f, color))
            Box(Modifier.clearAndSetSemantics {}) { Symbol(if (open) "chevron.up" else "chevron.down", 10f, color) }
        }
    }
}

/** The rows' divider, in from the symbol (iOS `Divider().padding(.leading, 50)`). */
@Composable
private fun TripRowDivider() {
    Box(
        Modifier
            .padding(start = 50.dp)
            .fillMaxWidth()
            .height(Dp.Hairline)
            .background(separator()),
    )
}

/** One of [TripRows]: the symbol in the list's colour, the value (secondary until set), and the calendar's chevron. */
@Composable
private fun TripRow(
    symbol: String,
    value: String,
    isSet: Boolean,
    tint: Color,
    modifier: Modifier,
    chevron: String? = null,
) {
    val colors = ClearlistTheme.colors
    Row(
        modifier.fillMaxWidth().heightIn(min = 52.dp).padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.width(24.dp).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
            Symbol(symbol, 17f, tint)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(value, style = text(16f, if (isSet) colors.text else colors.textSecondary))
        }
        chevron?.let { Box(Modifier.clearAndSetSemantics {}) { Symbol(it, 13f, colors.textTertiary) } }
    }
}

private const val DISABLED_ALPHA = 0.5f

/** `Font.app(size:weight:)` in [color]. */
@Composable
@ReadOnlyComposable
private fun text(
    size: Float,
    color: Color,
    weight: FontWeight = FontWeight.Normal,
): TextStyle = AppFont.app(size, weight).copy(color = color)

/** UIKit's `label` (SwiftUI `.primary` in system chrome): black, or white in dark mode. */
@Composable
@ReadOnlyComposable
private fun label(): Color = if (ClearlistTheme.tokens.darkMode) Color.White else Color.Black

/** UIKit's (elevated) `systemBackground`, which iOS 26 fills a sheet with in every style: measured from docs/ios-reference/components/newlist-*. */
@Composable
@ReadOnlyComposable
internal fun sheetBackground(): Color = if (ClearlistTheme.tokens.darkMode) Color(0xFF1C1C1E) else Color.White

/** UIKit's `separator` (SwiftUI `Divider`): 60,60,67 at 29% in light mode, 84,84,88 at 60% in dark. */
@Composable
@ReadOnlyComposable
private fun separator(): Color = if (ClearlistTheme.tokens.darkMode) Color(0x99545458) else Color(0x4A3C3C43)

private val SIDE_PADDING = 20.dp
private val BAR_BUTTON_HEIGHT = 44.dp
