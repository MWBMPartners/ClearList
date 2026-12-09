package com.mwbm.clearlist.feature.listdetail

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.mwbm.clearlist.core.catalog.ItemCatalog
import com.mwbm.clearlist.core.designsystem.ClearlistStyle
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.AddItemBar
import com.mwbm.clearlist.core.designsystem.component.MessageToast
import com.mwbm.clearlist.core.designsystem.component.PillChip
import com.mwbm.clearlist.core.designsystem.component.QuickAddChipsRow
import com.mwbm.clearlist.core.designsystem.component.Symbol
import com.mwbm.clearlist.core.designsystem.component.ToastVisibility
import com.mwbm.clearlist.core.designsystem.component.UndoToast
import com.mwbm.clearlist.core.designsystem.component.glassPill
import com.mwbm.clearlist.core.designsystem.motion.ClearlistEasing
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import com.mwbm.clearlist.core.featureslogic.AddPanel
import com.mwbm.clearlist.core.featureslogic.AmountDefault
import com.mwbm.clearlist.core.featureslogic.BoughtTogether
import com.mwbm.clearlist.core.featureslogic.ListDetailContent
import com.mwbm.clearlist.core.model.AisleCategory
import com.mwbm.clearlist.core.model.ListItem

/** The add bar's text and focus, which the screen owns (iOS `AddItemPanel`'s `text` and `@FocusState`). */
internal class AddBarInput(
    val text: String,
    val focused: Boolean,
    val focusRequester: FocusRequester,
    /** Every change of the text, typed or not, so the panel follows it. */
    val onTextChange: (String) -> Unit,
    val onFocusChange: (Boolean) -> Unit,
    /** An add from the panel: the screen clears the text and keeps the keyboard up when it's added. */
    val onAdd: (name: String, category: AisleCategory?, amount: AmountDefault?) -> Unit,
    /** The add bar's submit: the typed text, with any amount typed with the name (F3 §1). */
    val onSubmit: () -> Unit,
    val onAddReceiptVariant: (String) -> Unit,
    val onAddBoughtTogether: (BoughtTogether.Suggestion) -> Unit,
    val onMore: () -> Unit,
    /** The mic: dictation, once the microphone is allowed (the screen asks first). */
    val onMicTap: () -> Unit = {},
)

/**
 * The foot of the screen (iOS `bottomBar`, ViewsListDetailView.swift:1440-1530, with `AddItemPanel`, 2147-2218):
 * Start Shopping on a grocery list with something to get (once shopping mode exists, M10); the Quick Add chips
 * while the bar isn't focused; while it is, autocomplete, the usual amount and receipt names; frequently bought
 * together until the next item is typed; "Added N items" after dictation; the deleted item's Undo; the add bar, or
 * for a view-only copy "View only — ask the owner for edit access"; and the mic tip the first five times a list opens.
 */
@Composable
internal fun BottomBar(
    content: ListDetailContent,
    pendingDelete: ListItem?,
    toast: ListToast?,
    linkToast: ListItem?,
    panel: AddPanelState,
    input: AddBarInput,
    actions: ListDetailActions,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val list = content.list
    val accent = listAccent(list)
    Column(
        Modifier
            .fillMaxWidth()
            .background(rowsBackground(list))
            .windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime)),
    ) {
        val startShopping = actions.onStartShopping?.takeIf { content.offersStartShopping }
        if (startShopping != null) StartShopping(content, startShopping)
        if (content.isReadOnly) {
            ToastMessage(toast)
            HorizontalDivider(color = colors.separator, thickness = 0.5.dp)
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 14.dp)
                    .semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Symbol("eye", 13f, colors.textSecondary)
                BasicText(stringResource(R.string.viewer_footer), style = appText(13f, colors.textSecondary, FontWeight.Medium))
            }
            // iOS shows the tip under the viewer's footer too (it sits outside the add bar's `if`).
            MicTip(panel.showsMicTip)
            return@Column
        }
        // The chips give way to the typing strips while the bar is focused (spring 0.38, 0.78).
        PanelVisibility(!input.focused, ClearlistMotion.iosSpring(0.38, 0.78)) {
            QuickAddChipsRow(panel.chips, panel.tappedChips, accent, onTap = actions.quickAdd, onMoreTap = input.onMore)
        }
        val strips = tween<IntSize>(STRIP_MILLIS, easing = ClearlistEasing.EaseInOut)
        PanelVisibility(input.focused && panel.suggestions.isNotEmpty(), strips) {
            SuggestionStrip(Latest(panel.suggestions)) { input.onAdd(it.name, it.category, null) }
        }
        val usual = panel.quantitySuggestion?.takeIf { panel.smartSuggestions && input.focused }
        PanelVisibility(usual != null, strips) {
            QuantitySuggestionBar(Latest(usual) ?: return@PanelVisibility, accent) { amount -> input.onAdd(input.text, null, amount) }
        }
        PanelVisibility(input.focused && panel.receiptVariants.isNotEmpty(), strips) {
            ReceiptVariantStrip(Latest(panel.receiptVariants), accent, input.onAddReceiptVariant)
        }
        // The toasts, just above the add bar.
        val offer = panel.boughtTogether?.takeIf { input.text.isEmpty() }
        PanelVisibility(offer != null, strips) {
            BoughtTogetherStrip(Latest(offer) ?: return@PanelVisibility, accent, input.onAddBoughtTogether, actions.dismissBoughtTogether)
        }
        ToastVisibility(panel.voiceAdded != null) {
            val added = Latest(panel.voiceAdded) ?: return@ToastVisibility
            VoiceAddedBanner(added.count)
        }
        ToastVisibility(pendingDelete != null) {
            val item = Latest(pendingDelete) ?: return@ToastVisibility
            UndoToast(item.name, onUndo = actions.undoDelete, modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
        }
        ToastVisibility(linkToast != null) {
            val item = Latest(linkToast) ?: return@ToastVisibility
            LinkNamedToast(
                onRename = { actions.onRenameItem?.invoke(item) },
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
            )
        }
        ToastMessage(toast)
        AddItemBar(
            input.text,
            input.onTextChange,
            onSubmit = input.onSubmit,
            listColorHex = list.accentColorHex,
            liveEmoji = panel.liveEmoji,
            isRecording = panel.isRecording,
            isBusy = panel.addingLink,
            onMicTap = input.onMicTap,
            onCameraTap = actions.onScanText ?: {},
            onBarcodeTap = actions.onScanBarcode ?: {},
            focusRequester = input.focusRequester,
            onFocusChange = input.onFocusChange,
        )
        MicTip(panel.showsMicTip && !input.focused)
    }
}

/** The last non-null [value], so a strip keeps its content while it slides away. */
@Composable
private fun <T> Latest(value: T): T {
    var last by remember { mutableStateOf(value) }
    if (value != null && (value !is Collection<*> || value.isNotEmpty())) last = value
    return last
}

/** A strip of the panel coming and going: iOS's `.move(edge: .bottom).combined(with: .opacity)` in a stack. */
@Composable
private fun PanelVisibility(
    visible: Boolean,
    spec: FiniteAnimationSpec<IntSize>,
    content: @Composable () -> Unit,
) {
    AnimatedVisibility(
        visible,
        enter = expandVertically(spec, expandFrom = Alignment.Top) + fadeIn(),
        exit = shrinkVertically(spec, shrinkTowards = Alignment.Top) + fadeOut(),
    ) { content() }
}

/** "Start Shopping" (`cart`, 15 semibold): the list's colour, Tint's ink, Ledger's text. */
@Composable
private fun StartShopping(
    content: ListDetailContent,
    onClick: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val listColors = tokens.listColors(content.list.accentColorHex)
    val color =
        when (tokens.style) {
            ClearlistStyle.TINT -> listColors.ink
            ClearlistStyle.LEDGER -> tokens.colors.text
            else -> listColors.base
        }
    Row(
        Modifier
            .fillMaxWidth()
            // Android's 48 dp to touch; iOS's is its text and 10 above and below (M14a).
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("cart", 15f, color)
        BasicText(stringResource(R.string.start_shopping), style = appText(15f, color, FontWeight.SemiBold))
    }
}

/** Autocomplete (iOS `SuggestionStrip`, ViewsListDetailView.swift:3111-3137): catalog names as pills. */
@Composable
private fun SuggestionStrip(
    suggestions: List<ItemCatalog.Suggestion>,
    onSelect: (ItemCatalog.Suggestion) -> Unit,
) {
    LazyRow(
        Modifier.fillMaxWidth(),
        contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        items(suggestions) { suggestion -> PillChip(suggestion.name, onClick = { onSelect(suggestion) }) }
    }
}

/**
 * "You usually buy 2 kg — tap to use" (iOS `QuantitySuggestionBar`, ViewsListDetailView.swift:3311-3336), in the
 * list's colour: tapping adds the typed item with that amount.
 */
@Composable
private fun QuantitySuggestionBar(
    amount: AmountDefault,
    accent: Color,
    onTap: (AmountDefault) -> Unit,
) {
    val locale = LocalConfiguration.current.locales[0]
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onTap(amount) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Symbol("clock.arrow.circlepath", 11f, accent)
        BasicText(stringResource(R.string.quantity_suggestion, AddPanel.quantityText(amount, locale)), style = appText(13f, accent))
    }
}

/**
 * "From receipts:" (iOS `ReceiptVariantStrip`, ViewsListDetailView.swift:3147-3186): below a hairline, the receipt
 * names containing the text, in the list's colour on pills; tapping one adds it.
 */
@Composable
private fun ReceiptVariantStrip(
    variants: List<String>,
    accent: Color,
    onSelect: (String) -> Unit,
) {
    val colors = ClearlistTheme.colors
    Column {
        HorizontalDivider(color = colors.separator, thickness = HAIRLINE)
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item {
                Row(
                    Modifier.padding(end = 2.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Symbol("clock.arrow.circlepath", 11f, colors.textSecondary)
                    BasicText(
                        stringResource(R.string.receipt_variants_title),
                        style = appText(12f, colors.textSecondary, FontWeight.Medium),
                    )
                }
            }
            items(variants) { variant ->
                BasicText(
                    variant,
                    Modifier
                        .clip(ClearlistTheme.metrics.chip.shape)
                        .glassPill(accent)
                        .clickable(role = Role.Button) { onSelect(variant) }
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    style = appText(13f, accent, FontWeight.Medium),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * "Often with Pasta:" (iOS `FrequentlyBoughtStrip`, ViewsListDetailView.swift:3195-3250): below a hairline, items
 * often on the same receipts as the one just added, in the list's colour on its 8% wash, and ✕.
 */
@Composable
private fun BoughtTogetherStrip(
    offer: AddPanel.BoughtTogetherOffer,
    accent: Color,
    onSelect: (BoughtTogether.Suggestion) -> Unit,
    onDismiss: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    val dismiss = stringResource(R.string.bought_together_dismiss)
    Column {
        HorizontalDivider(color = colors.separator, thickness = HAIRLINE)
        LazyRow(
            Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Symbol("cart.badge.plus", 11f, colors.textSecondary)
                    BasicText(
                        stringResource(R.string.bought_together_title, offer.sourceName),
                        style = appText(12f, colors.textSecondary, FontWeight.Medium),
                        maxLines = 1,
                    )
                }
            }
            items(offer.items, key = { it.normalizedName }) { item ->
                BasicText(
                    item.name,
                    Modifier
                        .clip(StyleMetrics.Capsule)
                        .background(accent.copy(alpha = 0.08f), StyleMetrics.Capsule)
                        .clickable(role = Role.Button) { onSelect(item) }
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    style = appText(13f, accent, FontWeight.Medium),
                    maxLines = 1,
                )
            }
            item {
                Box(
                    Modifier
                        .size(22.dp)
                        .clip(CircleShape)
                        .background(tokens.system.fill, CircleShape)
                        .clickable(interactionSource = null, indication = ripple(), role = Role.Button, onClick = onDismiss)
                        .semantics { contentDescription = dismiss },
                    contentAlignment = Alignment.Center,
                ) { Symbol("xmark", 11f, colors.textTertiary, scales = false) }
            }
        }
    }
}

/** How long the typing strips take to come and go (iOS `.easeInOut(duration: 0.18)`). */
private const val STRIP_MILLIS = 180

/** UIKit's `Divider`: one pixel at 3×. */
private val HAIRLINE = (1f / 3f).dp

/**
 * The toast just above the add bar, or the viewer's footer (iOS `templateToast`, :1233-1243): "Saved {name} as a
 * template", Mute Alerts' answer, Take Turns' or the chores cheer, each with iOS's tick.
 */
@Composable
private fun ToastMessage(toast: ListToast?) {
    ToastVisibility(toast != null) {
        val shown = Latest(toast) ?: return@ToastVisibility
        val message =
            when (shown.kind) {
                ListToast.Kind.TEMPLATE_SAVED -> stringResource(R.string.template_saved, shown.listName.orEmpty())
                ListToast.Kind.ALERTS_MUTED -> stringResource(R.string.alerts_muted)
                ListToast.Kind.ALERTS_ON -> stringResource(R.string.alerts_on)
                ListToast.Kind.ALERTS_FAILED -> stringResource(R.string.alerts_failed)
                ListToast.Kind.TOOK_TURNS -> stringResource(R.string.took_turns)
                ListToast.Kind.CHORES_DONE_MINE -> stringResource(R.string.chores_done_mine)
                ListToast.Kind.CHORES_DONE -> stringResource(R.string.chores_done, shown.personName.orEmpty())
            }
        MessageToast(message, Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp))
    }
}

/**
 * "Named from the link" with a Rename button, in the undo toast's style (iOS `LinkNamedToast`, ViewsListDetailView.swift:3280-3304;
 * `link-toast` and `link-toast-rename`). The text is announced as the toast arrives (a polite live region).
 */
@Composable
private fun LinkNamedToast(
    onRename: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val tokens = ClearlistTheme.tokens
    val colors = tokens.colors
    Row(
        modifier
            .padding(bottom = 4.dp)
            .fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(10.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("link-toast"),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BasicText(
            stringResource(R.string.link_toast),
            Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            style = appText(14f, colors.textSecondary),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(16.dp))
        BasicText(
            stringResource(R.string.link_toast_rename),
            Modifier
                .testTag("link-toast-rename")
                .clickable(interactionSource = null, indication = ripple(bounded = false), role = Role.Button, onClick = onRename),
            style = appText(14f, tokens.system.blue, FontWeight.SemiBold),
        )
    }
}
