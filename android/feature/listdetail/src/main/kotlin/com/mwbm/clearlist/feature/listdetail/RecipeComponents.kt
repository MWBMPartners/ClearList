package com.mwbm.clearlist.feature.listdetail

import android.text.format.DateFormat
import androidx.compose.foundation.layout.Spacer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Dp
import com.mwbm.clearlist.core.designsystem.component.PageScreen
import com.mwbm.clearlist.core.designsystem.component.bodySize
import com.mwbm.clearlist.core.designsystem.component.pageColors
import com.mwbm.clearlist.core.designsystem.component.rowHeight
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.ContextMenu
import com.mwbm.clearlist.core.designsystem.component.MenuEntry
import com.mwbm.clearlist.core.designsystem.component.SheetBar
import com.mwbm.clearlist.core.designsystem.component.SheetButton
import com.mwbm.clearlist.core.designsystem.component.StyleIconButton
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.appText
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.component.styledCard
import com.mwbm.clearlist.core.featureslogic.MealWeek
import java.time.format.DateTimeFormatter

/*
 * What the recipe and meal plan screens (ClearList V2 Phase 6) draw with: a page with a bar and a list of cards, rows that are
 * buttons, ticks and fields. Every target is at least 48 high, and words wrap rather than being cut.
 */

/** A page: Back, a title and [actions] over a list no wider than 720. */
@Composable
internal fun RecipeScaffold(
    title: String,
    tag: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    state: LazyListState = rememberLazyListState(),
    actions: @Composable RowScope.() -> Unit = {},
    content: LazyListScope.() -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier
            .fillMaxSize()
            .background(colors.canvas)
            .imePadding()
            .testTag(tag),
    ) {
        Row(
            Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            StyleIconButton("chevron.left", stringResource(R.string.list_back), onBack, Modifier.testTag("$tag-back"))
            BasicText(title, Modifier.weight(1f).semantics { heading() }, style = appText(17f, colors.text, FontWeight.SemiBold))
            actions()
        }
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            LazyColumn(
                Modifier.widthIn(max = 720.dp).fillMaxSize().navigationBarsPadding(),
                state = state,
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
    }
}

/** What a page says instead of its content. */
@Composable
internal fun RecipeNotice(
    title: String,
    body: String,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Column(
        modifier.fillMaxWidth().padding(vertical = 24.dp, horizontal = 8.dp).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        BasicText(title, style = appText(20f, colors.text, FontWeight.Bold).copy(textAlign = TextAlign.Center))
        BasicText(body, style = appText(15f, colors.textSecondary).copy(textAlign = TextAlign.Center))
    }
}

@Composable
internal fun RecipeCard(
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier
            .fillMaxWidth()
            .styledCard()
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterVertically),
        content = content,
    )
}

/** A card that does one thing: an icon and its words. */
@Composable
internal fun RecipeAction(
    text: String,
    symbol: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    val color = if (enabled) colors.accent else colors.textTertiary
    Row(
        modifier
            .fillMaxWidth()
            .styledCard()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (!enabled) disabled() }
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Symbol(symbol, 17f, color)
        BasicText(text, Modifier.weight(1f), style = appText(16f, color))
    }
}

/** A plain text button, for a row of its own. */
@Composable
internal fun RecipeLink(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    bold: Boolean = false,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    Box(
        modifier
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (!enabled) disabled() }
            .heightIn(min = 48.dp)
            .widthIn(min = 48.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        BasicText(
            text,
            style = appText(16f, if (enabled) colors.accent else colors.textTertiary, if (bold) FontWeight.SemiBold else FontWeight.Normal),
        )
    }
}

/** A card with a title and a line under it that opens something, with [trailing] beside it. */
@Composable
internal fun RecipeRow(
    title: String,
    detail: String?,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    symbol: String? = null,
    trailing: @Composable RowScope.() -> Unit = {},
) {
    val colors = ClearlistTheme.colors
    Row(Modifier.fillMaxWidth().styledCard(), verticalAlignment = Alignment.CenterVertically) {
        Row(
            modifier
                .weight(1f)
                .clickable(role = Role.Button, onClick = onClick)
                .semantics(mergeDescendants = true) {}
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            symbol?.let { Symbol(it, 17f, colors.accent) }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                BasicText(title, style = appText(16f, colors.text))
                if (!detail.isNullOrEmpty()) BasicText(detail, style = appText(12f, colors.textSecondary))
            }
        }
        trailing()
    }
}

/**
 * A row that is ticked or not, with a circle and a mark so it isn't told by colour alone. [radio] for one of several;
 * otherwise a checkbox. [onToggle] null: it only says something.
 */
@Composable
internal fun RecipeTick(
    title: String,
    detail: String?,
    ticked: Boolean,
    onToggle: (() -> Unit)?,
    modifier: Modifier = Modifier,
    radio: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    val press =
        when {
            onToggle == null -> Modifier
            radio -> Modifier.selectable(ticked, role = Role.RadioButton, onClick = onToggle)
            else -> Modifier.toggleable(ticked, role = Role.Checkbox, onValueChange = { onToggle() })
        }
    Row(
        Modifier
            .fillMaxWidth()
            .styledCard()
            .then(press)
            .then(modifier)
            .semantics(mergeDescendants = true) {}
            .heightIn(min = 48.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        if (onToggle !=
            null
        ) {
            Symbol(if (ticked) "checkmark.circle.fill" else "circle", 20f, if (ticked) colors.accent else colors.textTertiary)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            BasicText(title, style = appText(16f, colors.text))
            if (!detail.isNullOrEmpty()) BasicText(detail, style = appText(12f, colors.textSecondary))
        }
    }
}

/** A field with its name over it, so the name stays once something is typed and wraps at large text. */
@Composable
internal fun RecipeField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    placeholder: String? = null,
    lines: Int = 1,
    keyboard: KeyboardType = KeyboardType.Text,
    spoken: String = label,
) {
    val colors = ClearlistTheme.colors
    Column(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BasicText(label, Modifier.clearAndSetSemantics {}, style = appText(13f, colors.textSecondary))
        Box(Modifier.fillMaxWidth().heightIn(min = 32.dp), contentAlignment = Alignment.CenterStart) {
            if (value.isEmpty() && placeholder != null) {
                BasicText(placeholder, Modifier.clearAndSetSemantics {}, style = appText(16f, colors.textTertiary))
            }
            BasicTextField(
                value = value,
                onValueChange = onChange,
                singleLine = lines == 1 && keyboard != KeyboardType.Text,
                minLines = lines,
                textStyle = appText(16f, colors.text),
                cursorBrush = SolidColor(colors.accent),
                keyboardOptions =
                    KeyboardOptions(
                        capitalization =
                            if (keyboard == KeyboardType.Uri) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                        keyboardType = keyboard,
                        autoCorrectEnabled = keyboard != KeyboardType.Uri,
                    ),
                modifier = Modifier.fillMaxWidth().testTag(tag).semantics { contentDescription = spoken },
            )
        }
    }
}

/** A value with 48-wide less and more buttons either side. */
@Composable
internal fun RecipeStepper(
    title: String,
    onLess: (() -> Unit)?,
    onMore: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val colors = ClearlistTheme.colors
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        BasicText(title, Modifier.weight(1f), style = appText(17f, colors.text))
        StyleIconButton(
            "minus",
            stringResource(R.string.recipe_fewer),
            { onLess?.invoke() },
            Modifier.testTag("servings-less").semantics {
                if (onLess ==
                    null
                ) {
                    disabled()
                }
            },
        )
        StyleIconButton(
            "plus",
            stringResource(R.string.recipe_more_servings),
            { onMore?.invoke() },
            Modifier.testTag("servings-more").semantics {
                if (onMore ==
                    null
                ) {
                    disabled()
                }
            },
        )
    }
}

/** A choice from a few, shown as its current value; tapping opens the list. */
@Composable
internal fun <T> RecipeChoice(
    title: String,
    selected: T,
    options: List<Pair<T, String>>,
    onPick: (T) -> Unit,
    tag: String,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
) {
    val colors = ClearlistTheme.colors
    var open by remember { mutableStateOf(false) }
    val value = options.firstOrNull { it.first == selected }?.second.orEmpty()
    Box(modifier.fillMaxWidth()) {
        Column(
            Modifier
                .fillMaxWidth()
                .clickable(enabled = enabled, role = Role.DropdownList) { open = true }
                .semantics(mergeDescendants = true) { if (!enabled) disabled() }
                .testTag(tag)
                .heightIn(min = 48.dp),
            verticalArrangement = Arrangement.Center,
        ) {
            BasicText(title, style = appText(13f, colors.textSecondary))
            BasicText(value, style = appText(16f, if (enabled) colors.accent else colors.text))
        }
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries = options.map { (option, name) -> MenuEntry(name, null, checked = option == selected) { onPick(option) } },
        )
    }
}

/** "Monday 22 December". */
@Composable
internal fun mealDayTitle(day: String): String = dayText(day, "EEEEdMMMM")

/** [day] ("2026-12-26") in the locale's order for [skeleton]; the text itself when it isn't a day. */
@Composable
internal fun dayText(
    day: String,
    skeleton: String,
): String {
    val locale = LocalLocale.current.platformLocale
    val date = MealWeek.date(day) ?: return day
    return DateTimeFormatter.ofPattern(DateFormat.getBestDateTimePattern(locale, skeleton), locale).format(date)
}

@Composable
internal fun recipeSecondary() = appText(14f, ClearlistTheme.colors.textSecondary)

internal fun Modifier.semanticsLabel(label: String): Modifier = semantics(mergeDescendants = true) { contentDescription = label }

/** The button at a sheet's end: its word, its test tag and whether it can be pressed. */
internal data class SheetConfirm(
    val text: String,
    val tag: String,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

/**
 * A full sheet with Cancel, a title and perhaps [confirm] over a scrolling column of cards. [keepsOpen] (iOS
 * `interactiveDismissDisabled`): only Cancel, Back or [confirm] closes it, so a swipe can't lose what was typed.
 */
@Composable
internal fun RecipeSheet(
    title: String,
    cancelTag: String,
    onDismiss: () -> Unit,
    tag: String,
    confirm: SheetConfirm? = null,
    keepsOpen: Boolean = false,
    bottom: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, state = rememberClearlistSheetState(dismissible = !keepsOpen)) {
        BackHandler(enabled = keepsOpen, onBack = onDismiss)
        RecipeSheetContent(title, cancelTag, onDismiss, tag, confirm, bottom, content)
    }
}

/** What [RecipeSheet] draws. */
@Composable
internal fun RecipeSheetContent(
    title: String,
    cancelTag: String,
    onDismiss: () -> Unit,
    tag: String,
    confirm: SheetConfirm? = null,
    bottom: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(Modifier.fillMaxSize().imePadding().testTag(tag)) {
        SheetBar(
            title,
            height = 56.dp,
            leading = {
                SheetButton(
                    stringResource(R.string.recipe_cancel),
                    appText(17f, colors.text, FontWeight.SemiBold),
                    Modifier.testTag(cancelTag),
                    onClick = onDismiss,
                )
            },
            trailing =
                confirm?.let {
                    {
                        SheetButton(
                            it.text,
                            appText(17f, if (it.enabled) colors.text else colors.textTertiary, FontWeight.SemiBold),
                            Modifier.testTag(it.tag),
                            enabled = it.enabled,
                            onClick = it.onClick,
                        )
                    }
                },
        )
        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            Column(
                Modifier
                    .widthIn(max = 720.dp)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                content = content,
            )
        }
        bottom?.invoke()
    }
}

/** A value that opens something to change it (a day's picker). */
@Composable
internal fun RecipeChoiceRow(
    title: String,
    value: String,
    tag: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column(
        Modifier
            .fillMaxWidth()
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .semantics(mergeDescendants = true) { if (!enabled) disabled() }
            .testTag(tag)
            .heightIn(min = 48.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        BasicText(title, style = appText(13f, colors.textSecondary))
        BasicText(value, style = appText(16f, if (enabled) colors.accent else colors.text))
    }
}

/** Back and [actions] over a page, whose title is its own (iOS `toolbar(removing: .title)`). */
@Composable
internal fun RecipeBar(
    tag: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        StyleIconButton("chevron.left", stringResource(R.string.list_back), onBack, Modifier.testTag("$tag-back"))
        Spacer(Modifier.weight(1f))
        actions()
    }
}

/**
 * A sheet drawn as a page: Cancel, a title and perhaps [confirm] over its sections, and [foot] staying in reach (iOS
 * `PageScroll` with `pageFoot`). [keepsOpen]: only Cancel, Back or [confirm] closes it.
 */
@Composable
internal fun RecipePageSheet(
    title: String,
    cancelTag: String,
    onDismiss: () -> Unit,
    tag: String,
    confirm: SheetConfirm? = null,
    keepsOpen: Boolean = false,
    foot: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    ClearlistBottomSheet(onDismissRequest = onDismiss, state = rememberClearlistSheetState(dismissible = !keepsOpen)) {
        BackHandler(enabled = keepsOpen, onBack = onDismiss)
        RecipePageSheetContent(title, cancelTag, onDismiss, tag, confirm, foot, content)
    }
}

/** What [RecipePageSheet] draws. */
@Composable
internal fun RecipePageSheetContent(
    title: String,
    cancelTag: String,
    onDismiss: () -> Unit,
    tag: String,
    confirm: SheetConfirm? = null,
    foot: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = ClearlistTheme.colors
    PageScreen(
        Modifier.imePadding(),
        tag,
        bar = {
            SheetBar(
                title,
                height = 56.dp,
                leading = {
                    SheetButton(
                        stringResource(R.string.recipe_cancel),
                        appText(17f, colors.text, FontWeight.SemiBold),
                        Modifier.testTag(cancelTag),
                        onClick = onDismiss,
                    )
                },
                trailing =
                    confirm?.let {
                        {
                            SheetButton(
                                it.text,
                                appText(17f, if (it.enabled) colors.text else colors.textTertiary, FontWeight.SemiBold),
                                Modifier.testTag(it.tag),
                                enabled = it.enabled,
                                onClick = it.onClick,
                            )
                        }
                    },
            )
        },
        foot = foot,
        content = content,
    )
}

/** A field with no box of its own, on a page's card: [label] names it, [placeholder] shows while it is empty. */
@Composable
internal fun RecipeInput(
    value: String,
    onChange: (String) -> Unit,
    label: String,
    tag: String,
    modifier: Modifier = Modifier,
    placeholder: String = label,
    style: TextStyle = appText(ClearlistTheme.tokens.bodySize, ClearlistTheme.colors.text),
    keyboard: KeyboardType = KeyboardType.Text,
    height: Dp = ClearlistTheme.tokens.rowHeight,
    top: Boolean = false,
) {
    val colors = ClearlistTheme.colors
    Box(
        modifier.heightIn(min = height).padding(vertical = 8.dp),
        contentAlignment = if (top) Alignment.TopStart else Alignment.CenterStart,
    ) {
        if (value.isEmpty()) {
            BasicText(placeholder, Modifier.fillMaxWidth().clearAndSetSemantics {}, style = style.copy(color = colors.textTertiary))
        }
        BasicTextField(
            value = value,
            onValueChange = onChange,
            textStyle = style,
            cursorBrush = SolidColor(colors.accent),
            keyboardOptions =
                KeyboardOptions(
                    capitalization =
                        if (keyboard == KeyboardType.Uri) KeyboardCapitalization.None else KeyboardCapitalization.Sentences,
                    keyboardType = keyboard,
                    autoCorrectEnabled = keyboard != KeyboardType.Uri,
                ),
            modifier =
                Modifier
                    .fillMaxWidth()
                    .then(if (top) Modifier.heightIn(min = height - 16.dp) else Modifier)
                    .testTag(tag)
                    .semantics { contentDescription = label },
        )
    }
}

/** A value shown where it is set, its choices in a menu (iOS `Picker` on a page). */
@Composable
internal fun <T> RecipePicker(
    label: String,
    selected: T,
    options: List<Pair<T, String>>,
    onPick: (T) -> Unit,
    tag: String,
) {
    val color = pageColors().accent
    var open by remember { mutableStateOf(false) }
    val value = options.firstOrNull { it.first == selected }?.second.orEmpty()
    Box {
        Row(
            Modifier
                .testTag(tag)
                .heightIn(min = 44.dp)
                .clickable(role = Role.DropdownList) { open = true }
                .semantics(mergeDescendants = true) { contentDescription = "$label, $value" },
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            BasicText(value, style = appText(ClearlistTheme.tokens.bodySize, color))
            Symbol("chevron.up.chevron.down", 12f, color)
        }
        ContextMenu(
            open,
            onDismiss = { open = false },
            entries = options.map { (option, name) -> MenuEntry(name, null, checked = option == selected) { onPick(option) } },
        )
    }
}
