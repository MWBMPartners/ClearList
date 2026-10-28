package com.mwbm.clearlist.feature.newlist

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.ScrollState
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.catalog.ListKind
import com.mwbm.clearlist.core.common.CurrencyFormat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.Rgb
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AccentButton
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.model.AccentColors
import com.mwbm.clearlist.core.model.ClearList
import kotlinx.coroutines.launch

/** The name field (iOS `new-list-name`). */
public const val NEW_LIST_NAME_TAG: String = "new-list-name"

/** The create button (iOS `create-list`). */
public const val CREATE_LIST_TAG: String = "create-list"

/** A kind in the picker (iOS `kind-{id}`). */
public fun kindTag(kind: ListKind): String = "kind-${kind.id}"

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
 * button, above the keyboard.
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
    val tint = ClearlistTheme.tokens.listColors(state.form.colorHex).base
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
            NameRow(state, tint, actions.typeName, focusesName)
            Section(stringResource(R.string.new_list_type)) { KindPicker(state.form.kind, tint, actions.pickKind) }
            Section(stringResource(R.string.new_list_colour)) { ColourSwatches(state.form.colorHex, actions.pickColor) }
            BudgetSection(state, tint, actions.typeBudget, actions.useSuggestedBudget)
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
 * "Start from a template" (ViewsNewListSheet.swift:154-191): a chip per template with its emoji, name and item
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
                    if (selected) tokens.listColors(template.list.accentColorHex).base else tokens.colors.field,
                    tween(150, easing = ClearlistEasing.EaseInOut),
                    label = "template chip",
                )
                val content = if (selected) tokens.onListColor else tokens.colors.text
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
                            style = text(11f, if (selected) tokens.onListColor.copy(alpha = 0.85f) else tokens.colors.textSecondary),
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
 * with its kind's icon (hidden from TalkBack), and the field, focused as the sheet opens.
 */
@Composable
private fun NameRow(
    state: NewListState,
    tint: Color,
    onType: (String) -> Unit,
    focusesName: Boolean,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val tile by animateColorAsState(tint, tween(150, easing = ClearlistEasing.EaseInOut), label = "name tile")
    val focus = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    if (focusesName) LaunchedEffect(Unit) { focus.requestFocus() }
    val name = rememberFieldText(state.form.name)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(60.dp)
                .background(tile, RoundedCornerShape(14.dp))
                .clearAndSetSemantics {},
            contentAlignment = Alignment.Center,
        ) { Symbol(state.form.symbol, 26f, tokens.onListColor, scales = false) }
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
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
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
 * The kinds (iOS `ListKindPicker`, ViewsComponentsListKinds.swift:193-240): two rows of 78 swiped sideways, filled
 * column by column, each kind 74 wide, 8 apart: a 42 × 42 tile (the tint, or a 12% wash of it) with its icon, and its
 * name, which is what TalkBack reads. The selected kind scrolls to the middle (0.25 s) as the sheet opens and whenever
 * it changes.
 */
@Composable
private fun KindPicker(
    selected: ListKind?,
    tint: Color,
    onPick: (ListKind) -> Unit,
) {
    val scroll = rememberScrollState()
    val density = LocalDensity.current
    LaunchedEffect(selected?.id, scroll.viewportSize) {
        val index = ListKind.all.indexOf(selected).takeIf { it >= 0 } ?: return@LaunchedEffect
        if (scroll.viewportSize == 0) return@LaunchedEffect
        val column = index / KIND_ROWS
        val center = with(density) { (2.dp + KIND_PITCH * column + KIND_WIDTH / 2).toPx() }
        val target = (center - scroll.viewportSize / 2f).toInt().coerceIn(0, scroll.maxValue)
        scroll.animateScrollTo(target, tween(250, easing = ClearlistEasing.EaseInOut))
    }
    KindColumns(scroll, selected, tint, onPick)
}

@Composable
private fun KindColumns(
    scroll: ScrollState,
    selected: ListKind?,
    tint: Color,
    onPick: (ListKind) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(scroll)
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(KIND_SPACING),
    ) {
        for (column in ListKind.all.chunked(KIND_ROWS)) {
            Column(verticalArrangement = Arrangement.spacedBy(KIND_SPACING)) {
                for (kind in column) KindButton(kind, kind == selected, tint, onPick)
            }
        }
    }
}

@Composable
private fun KindButton(
    kind: ListKind,
    selected: Boolean,
    tint: Color,
    onPick: (ListKind) -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val fill by animateColorAsState(
        if (selected) tint else tint.copy(alpha = 0.12f),
        tween(150, easing = ClearlistEasing.EaseInOut),
        label = "kind tile",
    )
    val icon by animateColorAsState(
        if (selected) tokens.onListColor else tint,
        tween(150, easing = ClearlistEasing.EaseInOut),
        label = "kind icon",
    )
    Column(
        Modifier
            .width(KIND_WIDTH)
            .height(KIND_ROW_HEIGHT)
            .clickable(role = Role.Button) { onPick(kind) }
            .semantics { this.selected = selected }
            .testTag(kindTag(kind)),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(Modifier.size(42.dp).background(fill, RoundedCornerShape(12.dp)), contentAlignment = Alignment.Center) {
            Symbol(kind.symbol, 20f, icon, scales = false)
        }
        BasicText(
            kind.name,
            style =
                text(
                    11f,
                    if (selected) tokens.colors.text else tokens.colors.textSecondary,
                    if (selected) FontWeight.SemiBold else FontWeight.Medium,
                ).copy(textAlign = TextAlign.Center),
            maxLines = 1,
            overflow = TextOverflow.Clip,
        )
    }
}

/**
 * The ten colours (ViewsNewListSheet.swift:234-248, 332-357): 34 circles 12 apart, swiped sideways; the chosen one
 * ringed in the text colour at 70% and ticked in white. TalkBack reads each colour's name.
 */
@Composable
private fun ColourSwatches(
    selectedHex: String,
    onPick: (String) -> Unit,
) {
    val primary = label()
    Row(
        Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 2.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        for (preset in AccentColors.presets) {
            val selected = preset.hex == selectedHex
            val ring by animateFloatAsState(if (selected) 1f else 0f, tween(150, easing = ClearlistEasing.EaseInOut), label = "swatch")
            Box(
                Modifier
                    .size(34.dp)
                    .clip(CircleShape)
                    .background(Rgb.fromHex(preset.hex).toColor(), CircleShape)
                    .clickable(role = Role.Button) { onPick(preset.hex) }
                    .semantics {
                        this.selected = selected
                        contentDescription = preset.label
                    },
                contentAlignment = Alignment.Center,
            ) {
                if (ring > 0f) {
                    Box(
                        Modifier
                            .alpha(ring)
                            .padding(3.dp)
                            .fillMaxSize()
                            .border(2.5.dp, primary.copy(alpha = 0.7f), CircleShape),
                    )
                    Symbol("checkmark", 11f, Color.White, Modifier.alpha(ring), scales = false)
                }
            }
        }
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
        BasicText(stringResource(R.string.new_list_budget_help), style = text(12f, colors.textTertiary))
    }
}

/**
 * "Create List" with a plus, or "Create with n Items" from a template (ViewsNewListSheet.swift:307-320), in the
 * list's colour; until the name has more than spaces, systemFill at half opacity, and it does nothing.
 */
@Composable
private fun CreateButton(
    state: NewListState,
    tint: Color,
    onCreate: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val canCreate = state.form.canCreate
    val opacity by animateFloatAsState(if (canCreate) 1f else 0.5f, tween(150, easing = ClearlistEasing.EaseInOut), label = "create")
    val template = state.chosenTemplate
    val text =
        if (template == null) {
            stringResource(R.string.new_list_create)
        } else {
            pluralStringResource(R.plurals.new_list_create_with_items, template.itemCount, template.itemCount)
        }
    AccentButton(
        text = text,
        onClick = onCreate,
        modifier =
            Modifier
                .padding(PaddingValues(start = SIDE_PADDING, end = SIDE_PADDING, top = 14.dp, bottom = 32.dp))
                .alpha(opacity)
                .testTag(CREATE_LIST_TAG),
        color = tint,
        symbol = if (template == null) "plus" else "plus.square.on.square",
        enabled = canCreate,
        disabledColor = tokens.system.fill,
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

/** An SF Symbol at [pointSize] in [tint], drawn as the design system draws them (a box 1.25 × the point size). */
@Composable
private fun Symbol(
    symbol: String,
    pointSize: Float,
    tint: Color,
    modifier: Modifier = Modifier,
    scales: Boolean = true,
) {
    val box = pointSize * SYMBOL_BOX
    val size: Dp = if (scales) with(LocalDensity.current) { box.sp.toDp() } else box.dp
    SymbolIcon(symbol, contentDescription = null, tint = tint, modifier = modifier, size = size)
}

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

private const val SYMBOL_BOX = 1.25f
private const val KIND_ROWS = 2
private val SIDE_PADDING = 20.dp
private val BAR_BUTTON_HEIGHT = 44.dp
private val KIND_WIDTH = 74.dp
private val KIND_ROW_HEIGHT = 78.dp
private val KIND_SPACING = 8.dp
private val KIND_PITCH = KIND_WIDTH + KIND_SPACING
