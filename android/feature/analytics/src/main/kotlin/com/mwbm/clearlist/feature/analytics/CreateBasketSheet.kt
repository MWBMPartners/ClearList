package com.mwbm.clearlist.feature.analytics

import androidx.activity.compose.LocalActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.FormRow
import com.mwbm.clearlist.core.designsystem.component.FormRowPosition
import com.mwbm.clearlist.core.designsystem.component.FormSection
import com.mwbm.clearlist.core.designsystem.component.FormSections
import com.mwbm.clearlist.core.designsystem.component.LocalSheetWindow
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.formBody
import com.mwbm.clearlist.core.designsystem.component.formSecondaryText
import com.mwbm.clearlist.core.designsystem.component.formTertiaryLabel
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.featureslogic.AnalyticsText
import com.mwbm.clearlist.core.featureslogic.SelectedBasketItem
import com.mwbm.clearlist.core.featureslogic.TrackedBasket
import kotlinx.coroutines.launch
import java.util.UUID

/**
 * Create Basket (iOS `CreateBasketSheet` in a sheet, from the Basket Tracker's + and its empty state's button): its
 * view model lives as long as this showing does. Save stores the basket and closes it; Cancel, a drag or Back close it
 * with nothing stored. [onDismiss] runs once it has slid away.
 */
@Composable
public fun CreateBasketSheet(onDismiss: () -> Unit) {
    val showing = rememberSaveable { UUID.randomUUID().toString() }
    val parent = checkNotNull(LocalViewModelStoreOwner.current) { "Create Basket needs a ViewModelStoreOwner" }
    val stores = remember(parent) { SheetStores.of(parent) }
    val owner = remember(stores, showing, parent) { stores.owner(showing, parent) }
    val viewModel = hiltViewModel<CreateBasketViewModel>(owner, key = "create-basket")
    val activity = LocalActivity.current
    DisposableEffect(stores, showing) { onDispose { if (activity?.isChangingConfigurations != true) stores.clear(showing) } }
    val state by viewModel.state.collectAsStateWithLifecycle()
    val actions =
        remember(viewModel) {
            CreateBasketActions(
                setName = viewModel::setName,
                setEmoji = viewModel::setEmoji,
                setSearchText = viewModel::setSearchText,
                pick = viewModel::pick,
                remove = viewModel::remove,
                useWeeklyEssentials = viewModel::useWeeklyEssentials,
                save = viewModel::save,
            )
        }
    CreateBasketSheet(state, actions, onDismiss = {
        stores.clear(showing)
        onDismiss()
    })
}

/** What the sheet's controls do. [save] answers whether it stored anything (Save is off otherwise). */
@Immutable
internal class CreateBasketActions(
    val setName: (String) -> Unit = {},
    val setEmoji: (String) -> Unit = {},
    val setSearchText: (String) -> Unit = {},
    val pick: (Pair<String, String>) -> Unit = {},
    val remove: (UUID) -> Unit = {},
    val useWeeklyEssentials: () -> Unit = {},
    val save: () -> Boolean = { false },
)

/**
 * The sheet for [state] (iOS's `NavigationStack` at the large detent, no grabber): Cancel, "Create Basket" and Save
 * (off until there's a name and a product), then iOS 26's Form on the style's canvas: **Basket Info** (the name, and
 * the emoji in a field at the trailing edge), **Items (n)** (the receipt search, up to eight products it finds with
 * their ⊕, the picked products as chips with ✕) and, until a product is picked, **Quick Start**'s Weekly Essentials.
 */
@Composable
internal fun CreateBasketSheet(
    state: CreateBasketState,
    actions: CreateBasketActions,
    onDismiss: () -> Unit,
) {
    val sheet = rememberClearlistSheetState(listOf(SheetDetent.Large))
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
    val colors = ClearlistTheme.colors
    val title = stringResource(R.string.basket_create)
    val form = state.form
    LocalSheetWindow.current.Show(sheet, { if (!closed) dismissed() }, showsGrabber = false, containerColor = colors.canvas) {
        // However it closes, the keyboard goes with it.
        val keyboard = LocalSoftwareKeyboardController.current
        DisposableEffect(Unit) { onDispose { keyboard?.hide() } }
        Column(Modifier.fillMaxSize().semantics { paneTitle = title }) {
            FormSheetBar(
                title,
                leading = { FormBarButton(stringResource(R.string.cancel), FontWeight.Normal, BasketTags.CANCEL, onClick = close) },
                trailing = {
                    FormBarButton(stringResource(R.string.basket_save), FontWeight.SemiBold, BasketTags.SAVE, enabled = form.canSave) {
                        if (actions.save()) close()
                    }
                },
            )
            Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).imePadding()) {
                FormSections(createBasketSections(state, actions))
                Spacer(Modifier.height(32.dp))
                val inPlace = LocalSheetsInPlace.current
                if (inPlace != null) {
                    Spacer(Modifier.height(inPlace.bottomInset))
                } else {
                    Spacer(Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars))
                }
            }
        }
    }
}

@Composable
private fun createBasketSections(
    state: CreateBasketState,
    actions: CreateBasketActions,
): List<FormSection> {
    val form = state.form
    return buildList {
        add(
            FormSection(
                stringResource(R.string.basket_info),
                listOf(
                    { position ->
                        TextRow(
                            position,
                            form.name,
                            stringResource(R.string.basket_name),
                            BasketTags.NAME_FIELD,
                            actions.setName,
                            words = true,
                        )
                    },
                    { position -> EmojiRow(position, form.emoji, actions.setEmoji) },
                ),
            ),
        )
        add(
            FormSection(
                stringResource(R.string.basket_items_section, form.selectedItems.size),
                buildList {
                    add { position ->
                        TextRow(
                            position,
                            form.searchText,
                            stringResource(R.string.basket_search),
                            BasketTags.SEARCH_FIELD,
                            actions.setSearchText,
                        )
                    }
                    for (match in state.matches) add { position -> MatchRow(position, match) { actions.pick(match) } }
                    if (form.selectedItems.isNotEmpty()) add { position -> ChipsRow(position, form.selectedItems, actions.remove) }
                },
            ),
        )
        if (form.showsQuickStart) {
            add(
                FormSection(
                    stringResource(R.string.basket_quick_start),
                    listOf { position -> TemplateRow(position, actions.useWeeklyEssentials) },
                ),
            )
        }
    }
}

/** A `TextField` row: what's typed, or its prompt in the tertiary label colour while empty. */
@Composable
private fun TextRow(
    position: FormRowPosition,
    text: String,
    prompt: String,
    tag: String,
    onChange: (String) -> Unit,
    words: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val focus = LocalFocusManager.current
    FormRow(position) {
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
            if (text.isEmpty()) BasicText(prompt, style = formBody(formTertiaryLabel()), maxLines = 1)
            BasicTextField(
                text,
                onChange,
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = prompt }
                    .testTag(tag),
                textStyle = formBody(colors.text),
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions =
                    KeyboardOptions(
                        capitalization = if (words) KeyboardCapitalization.Words else KeyboardCapitalization.None,
                        imeAction = ImeAction.Done,
                    ),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
        }
    }
}

/**
 * "Emoji" in the secondary colour, then a 44-wide field at the trailing edge holding the emoji (🛒 at first, its
 * prompt too), aligned to its end, as iOS's `TextField("🛒").multilineTextAlignment(.trailing).frame(width: 44)`.
 */
@Composable
private fun EmojiRow(
    position: FormRowPosition,
    emoji: String,
    onChange: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    val label = stringResource(R.string.basket_emoji)
    val focus = LocalFocusManager.current
    FormRow(position) {
        BasicText(label, Modifier.weight(1f), style = formBody(formSecondaryText()))
        Box(Modifier.width(44.dp), contentAlignment = Alignment.CenterEnd) {
            val style = formBody(colors.text).copy(textAlign = TextAlign.End)
            if (emoji.isEmpty()) {
                BasicText(
                    TrackedBasket.DEFAULT_EMOJI,
                    Modifier.fillMaxWidth(),
                    style = style.copy(color = formTertiaryLabel()),
                )
            }
            BasicTextField(
                emoji,
                onChange,
                Modifier
                    .fillMaxWidth()
                    .semantics { contentDescription = label }
                    .testTag(BasketTags.EMOJI_FIELD),
                textStyle = style,
                singleLine = true,
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }),
            )
        }
    }
}

/** A product the search found (`Button`): its emoji, its name capitalised, and ⊕ in the brand colour. */
@Composable
private fun MatchRow(
    position: FormRowPosition,
    match: Pair<String, String>,
    onPick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val (key, emoji) = match
    FormRow(
        position,
        Modifier
            .clickable(role = Role.Button, onClick = onPick)
            .semantics(mergeDescendants = true) {}
            .testTag(BasketTags.match(key)),
    ) {
        Row(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            BasicText(emoji, style = formBody(tokens.colors.text))
            BasicText(AnalyticsText.capitalized(key), style = formBody(tokens.colors.text), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Symbol("plus.circle.fill", formBody(tokens.colors.text).fontSize.value, tokens.brand)
    }
}

/**
 * The picked products (`FlowLayout(spacing: 8)`): each a field-grey capsule with its emoji, its name capitalised at 14
 * medium and a ✕ ("Remove {name}") whose 44-point target reaches past the chip, as iOS's `.padding(-15)` lets it.
 */
@Composable
private fun ChipsRow(
    position: FormRowPosition,
    items: List<SelectedBasketItem>,
    onRemove: (UUID) -> Unit,
) {
    val colors = ClearlistTheme.colors
    FormRow(position, vertical = 12.dp) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (item in items) {
                val name = AnalyticsText.capitalized(item.displayName)
                Row(
                    Modifier
                        .background(colors.field, StyleMetrics.Capsule)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                        .testTag(BasketTags.chip(name)),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    BasicText(item.emoji, style = formBody(colors.text))
                    BasicText(name, style = appText(14f, colors.text, FontWeight.Medium), maxLines = 1)
                    RemoveButton(stringResource(R.string.basket_remove, name)) { onRemove(item.id) }
                }
            }
        }
    }
}

/** A chip's ✕ at 14 in the secondary colour; its 44-point target laid out as the 14-point glyph, so the chip stays small. */
@Composable
private fun RemoveButton(
    label: String,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Layout(
        content = {
            Box(
                Modifier
                    .size(REMOVE_TARGET)
                    .clickable(
                        interactionSource = null,
                        indication = ripple(bounded = false, radius = 16.dp),
                        role = Role.Button,
                        onClick = onClick,
                    ).semantics { contentDescription = label },
                contentAlignment = Alignment.Center,
            ) { Symbol("xmark.circle.fill", 14f, colors.textSecondary) }
        },
    ) { measurables, constraints ->
        val target = measurables.single().measure(constraints.copy(minWidth = 0, minHeight = 0))
        val glyph = (REMOVE_GLYPH.toPx()).toInt()
        layout(glyph, glyph) { target.placeRelative((glyph - target.width) / 2, (glyph - target.height) / 2) }
    }
}

/** Quick Start's button: ✨ in the brand colour and `Use "Weekly Essentials" template` at 15 medium. */
@Composable
private fun TemplateRow(
    position: FormRowPosition,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    FormRow(position, Modifier.clickable(role = Role.Button, onClick = onClick).testTag(BasketTags.TEMPLATE)) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Symbol("sparkles", formBody(tokens.colors.text).fontSize.value, tokens.brand)
            BasicText(stringResource(R.string.basket_use_template), style = appText(15f, tokens.colors.text, FontWeight.Medium))
        }
    }
}

/**
 * A Form sheet's bar (iOS 26's inline title in a sheet's `NavigationStack`): 66 tall, the buttons on glass 16 in and
 * the title centred, all 37 below its top (Settings' measures).
 */
@Composable
private fun FormSheetBar(
    title: String,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Box(Modifier.fillMaxWidth().height(FORM_BAR_HEIGHT).padding(horizontal = 16.dp)) {
        Box(Modifier.align(Alignment.TopStart).padding(top = FORM_BAR_CENTRE - BAR_HEIGHT / 2)) { leading() }
        BasicText(
            title,
            Modifier
                .align(Alignment.TopCenter)
                .padding(top = FORM_BAR_CENTRE - 11.dp, start = 100.dp, end = 100.dp)
                .semantics { heading() },
            style = appText(17f, colors.text, FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Box(Modifier.align(Alignment.TopEnd).padding(top = FORM_BAR_CENTRE - BAR_HEIGHT / 2)) { trailing() }
    }
}

/**
 * A bar's text button on iOS 26's glass capsule. Off, it can't be pressed but looks the same, as iOS 26 draws a
 * disabled Save (docs/ios-reference/analytics/basket-create-*); TalkBack says it's off.
 */
@Composable
private fun FormBarButton(
    text: String,
    weight: FontWeight,
    tag: String,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    GlassButtons {
        Box(
            Modifier
                .height(BAR_HEIGHT)
                .clickable(enabled = enabled, interactionSource = null, indication = ripple(), role = Role.Button, onClick = onClick)
                .testTag(tag)
                .padding(horizontal = 15.dp),
            contentAlignment = Alignment.Center,
        ) { BasicText(text, style = AppFont.app(17f, weight).copy(color = ClearlistTheme.colors.text), maxLines = 1) }
    }
}

private val FORM_BAR_HEIGHT: Dp = 66.dp
private val FORM_BAR_CENTRE: Dp = 37.dp
private val REMOVE_TARGET: Dp = 44.dp
private val REMOVE_GLYPH: Dp = 17.5.dp
