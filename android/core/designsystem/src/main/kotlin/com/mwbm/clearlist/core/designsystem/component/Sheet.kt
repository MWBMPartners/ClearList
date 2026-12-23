package com.mwbm.clearlist.core.designsystem.component

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animate
import androidx.compose.foundation.MutatePriority
import androidx.compose.foundation.MutatorMutex
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.R
import com.mwbm.clearlist.core.designsystem.motion.ClearlistMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * A sheet's detents and where it is between them. Make one with [rememberClearlistSheetState]; move it with
 * [animateTo] and [hide].
 */
@Stable
public class ClearlistSheetState internal constructor(
    public val detents: List<SheetDetent>,
    initialDetent: SheetDetent,
    dismissible: Boolean,
    presented: Boolean,
) {
    init {
        require(detents.isNotEmpty()) { "a sheet needs a detent" }
        require(initialDetent in detents) { "$initialDetent isn't one of $detents" }
    }

    /**
     * Whether a drag, the dim, Back or TalkBack's Dismiss can close the sheet. It can change while the sheet shows, as
     * iOS's `interactiveDismissDisabled` follows what the sheet shows (the receipt scanner's review turns it off).
     */
    public var dismissible: Boolean by mutableStateOf(dismissible)
        internal set

    /** The detent the sheet rests at, or is heading for. */
    public var currentDetent: SheetDetent by mutableStateOf(initialDetent)
        private set

    /** The top edge, in pixels from the top of the window; NaN until the sheet is laid out. */
    internal var top: Float by mutableFloatStateOf(Float.NaN)
        private set

    internal var geometry: SheetGeometry? by mutableStateOf(null)
        private set

    /** False until the sheet has slid up once (a sheet made already shown, for a screenshot, starts true). */
    private var presented = presented

    /** True from [hide] until the sheet slides to a detent again. */
    private var hiding = false
    private val mutex = MutatorMutex()

    /** Where the sheet's top would rest now: [top], or its detent's place before the first frame. */
    internal fun topFor(geometry: SheetGeometry): Float =
        if (top.isNaN()) (if (presented) geometry.top(currentDetent) else geometry.height) else top

    internal fun attach(geometry: SheetGeometry) {
        val resized = this.geometry != null && this.geometry != geometry
        this.geometry = geometry
        when {
            top.isNaN() -> top = topFor(geometry)
            !resized || hiding -> Unit
            // Not shown yet: it waits below the window to slide up.
            !presented -> top = geometry.height
            // The detents moved: a resting sheet moves with them; a sliding one heads for their new place (animateTop).
            else -> top = geometry.top(currentDetent)
        }
    }

    /** Slides the sheet to [detent]. */
    public suspend fun animateTo(detent: SheetDetent) {
        require(detent in detents) { "$detent isn't one of $detents" }
        currentDetent = detent
        if (geometry == null) return
        presented = true
        hiding = false
        animateTop { it.top(detent) }
    }

    /** Slides the sheet below the window; the caller then stops showing it. */
    public suspend fun hide() {
        if (geometry == null) return
        hiding = true
        animateTop { it.height }
    }

    /**
     * Slides the sheet up to its detent once it has been laid out: the effect that shows a sheet can run before the
     * one that measures it, and a sheet shown with no geometry would stay below the window.
     */
    internal suspend fun show() {
        snapshotFlow { geometry }.first { it != null }
        animateTo(currentDetent)
    }

    /** Stops a settling sheet under the finger. */
    internal suspend fun stop() = mutex.mutate(MutatePriority.UserInput) {}

    /** Moves the sheet by [delta] pixels within its detents and the bottom of the window; returns what it used. */
    internal fun dragBy(delta: Float): Float {
        val geometry = geometry ?: return 0f
        if (top.isNaN()) return 0f
        val highest = detents.minOf { geometry.top(it) }
        val next = (top + delta).coerceIn(highest, geometry.height)
        val used = next - top
        top = next
        return used
    }

    /** Settles after a drag released at [velocity] (px/s, down positive); true when that dismisses the sheet. */
    internal suspend fun settle(velocity: Float): Boolean {
        val geometry = geometry ?: return false
        val target = geometry.settle(top, velocity, detents, dismissible)
        if (target == null) {
            hide()
            return true
        }
        animateTo(target)
        return false
    }

    /**
     * Slides the top from where it is to [target], read from the latest geometry on every frame: a dialog window learns
     * the status bar's inset a frame or two after it opens, while its sheet is already sliding up, and the slide must
     * end below the inset, not where it was first aimed (on the API 37 emulator large sheets came to rest under the
     * status bar, out of reach of a tap).
     */
    private suspend fun animateTop(target: (SheetGeometry) -> Float) =
        mutex.mutate {
            val start = top
            val distance = geometry?.let { abs(target(it) - start) } ?: 0f
            animate(0f, 1f, animationSpec = sheetSpring(distance)) { progress, _ ->
                geometry?.let { top = start + (target(it) - start) * progress }
            }
            geometry?.let { top = target(it) }
        }

    internal companion object {
        /**
         * Critically damped, half a second, over a slide's progress from 0 to 1, settling within 0.01 px of the
         * target as the same spring over pixels does. UIKit doesn't publish its sheet spring, so this is chosen, not
         * measured.
         */
        fun sheetSpring(distance: Float): SpringSpec<Float> =
            ClearlistMotion.iosSpring(0.5, 1.0, visibilityThreshold = Spring.DefaultDisplacementThreshold / distance.coerceAtLeast(1f))
    }
}

/**
 * A sheet's state, resting at [initialDetent]. [dismissible] false keeps it up (iOS `interactiveDismissDisabled`); a
 * change to it applies to the sheet as it is, which stays where it is.
 */
@Composable
public fun rememberClearlistSheetState(
    detents: List<SheetDetent> = listOf(SheetDetent.Large),
    initialDetent: SheetDetent = detents.first(),
    dismissible: Boolean = true,
): ClearlistSheetState {
    val state = remember(detents) { ClearlistSheetState(detents, initialDetent, dismissible, presented = false) }
    SideEffect { state.dismissible = dismissible }
    return state
}

/**
 * A sheet over the screen, as iOS 26 draws one (SwiftUI `.sheet` with `presentationDetents`): it slides up to its
 * detent over a dimmed window (black 20%, 50% in dark mode) and rests at [ClearlistSheetState.detents]; below
 * large it floats 8 dp in from the edges with 36 dp corners, at large it reaches them. Drag it (or scroll its
 * content past the top) to move between detents or, when dismissible, down and away; tapping the dim, Back or
 * TalkBack's Dismiss action closes it too. With several detents it shows iOS's grabber, "Sheet Grabber" to TalkBack,
 * which offers Expand and Collapse. A keyboard raises it to large, as on iOS. [onDismissRequest] runs once it has slid away.
 *
 * It's a full-screen dialog window, so it covers the tab bar as an iOS sheet does. Content draws on [containerColor]
 * (the style's canvas, as the app's `styledList` sheets do) and should pad itself for the keyboard (`imePadding`).
 */
@Composable
public fun ClearlistBottomSheet(
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    state: ClearlistSheetState = rememberClearlistSheetState(),
    showsGrabber: Boolean = state.detents.size > 1,
    containerColor: Color = ClearlistTheme.colors.canvas,
    content: @Composable BoxScope.() -> Unit,
) {
    val dismiss = rememberSheetClose(state::hide, onDismissRequest)
    LocalSheetsInPlace.current?.let { inPlace ->
        LaunchedEffect(Unit) { state.show() }
        val topInset = with(LocalDensity.current) { inPlace.topInset.toPx() }
        ClearlistSheetLayout(state, dismiss, modifier, showsGrabber, containerColor, topInset, content = content)
        return
    }
    Dialog(
        onDismissRequest = { if (state.dismissible) dismiss() },
        properties =
            DialogProperties(
                dismissOnBackPress = state.dismissible,
                dismissOnClickOutside = false,
                usePlatformDefaultWidth = false,
                decorFitsSystemWindows = false,
            ),
    ) {
        // The sheet draws its own dim and slides itself: no window dim or animation on top. Set as the first
        // composition is applied, before the window's first frame: set a frame later, the platform's 60% dim
        // flashed over the screen as each sheet opened.
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        // The status bar's icons over the sheet follow the theme, as the Activity's do: dark over a light screen's
        // dim, light in dark mode (the dialog window's own default drew light icons over a light sheet).
        val darkMode = ClearlistTheme.tokens.darkMode
        DisposableEffect(window, darkMode) {
            window?.let {
                it.setDimAmount(0f)
                it.setWindowAnimations(0)
                WindowCompat.getInsetsController(it, view).apply {
                    isAppearanceLightStatusBars = !darkMode
                    isAppearanceLightNavigationBars = !darkMode
                }
            }
            onDispose {}
        }
        val density = LocalDensity.current
        val topInset = WindowInsets.statusBars.getTop(density).toFloat()
        val keyboardHeight = WindowInsets.ime.getBottom(density)
        val keyboard = keyboardHeight > 0
        LaunchedEffect(Unit) { state.show() }
        LaunchedEffect(keyboard) {
            if (keyboard && SheetDetent.Large in state.detents) state.animateTo(SheetDetent.Large)
        }
        // A sheet that can't grow to large (the name prompt's `[.medium]`) rises above the keyboard instead, as iOS
        // moves it, keeping its height.
        val lift = if (SheetDetent.Large in state.detents) 0f else keyboardHeight.toFloat()
        // The dialog is a composition of its own: its testTags reach UI Automator as resource ids too, as the
        // Activity's do (inventory §6).
        Box(Modifier.semantics { testTagsAsResourceId = true }) {
            ClearlistSheetLayout(state, dismiss, modifier, showsGrabber, containerColor, topInset, lift = lift, content = content)
        }
    }
}

/**
 * A sheet's or cover's close button: slides it away with [hide], then calls [onDismiss] (its latest value). With [closing]
 * it does so once: it is set on the first tap, and later taps do nothing.
 */
@Composable
public fun rememberSheetClose(
    hide: suspend () -> Unit,
    onDismiss: () -> Unit,
    closing: MutableState<Boolean>? = null,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    return {
        if (closing?.value != true) {
            closing?.value = true
            scope.launch {
                hide()
                dismissed()
            }
        }
    }
}

/**
 * Draws [ClearlistBottomSheet]s in place, over the space their caller fills, instead of in a dialog window of their
 * own: for tests and screenshots, as Robolectric never lets a text field in a dialog window settle and draws no
 * system bars. [topInset] stands in for the status bar (the large detent stops below it) and [bottomInset] for the
 * navigation bar or home indicator, which a sheet's content keeps clear of. A Back press isn't handled in place.
 */
@Immutable
public data class SheetsInPlace(
    val topInset: Dp = 0.dp,
    val bottomInset: Dp = 0.dp,
)

/** Where [ClearlistBottomSheet]s draw: null (the app) in their own dialog window, else in place ([SheetsInPlace]). */
public val LocalSheetsInPlace: ProvidableCompositionLocal<SheetsInPlace?> = staticCompositionLocalOf { null }

/** A spacer at a sheet's foot, clear of the navigation bar ([SheetsInPlace.bottomInset] in place). */
@Composable
public fun SheetBottomSpacer(modifier: Modifier = Modifier) {
    val inPlace = LocalSheetsInPlace.current
    Spacer(
        modifier.then(
            if (inPlace != null) Modifier.height(inPlace.bottomInset) else Modifier.windowInsetsBottomHeight(WindowInsets.navigationBars),
        ),
    )
}

/** Padding that keeps a sheet's content clear of the navigation bar, and with [ime] of the keyboard while it shows. */
@Composable
public fun Modifier.sheetBottomInset(ime: Boolean = false): Modifier {
    val inPlace = LocalSheetsInPlace.current
    return when {
        inPlace != null -> padding(bottom = inPlace.bottomInset)
        ime -> windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        else -> windowInsetsPadding(WindowInsets.navigationBars)
    }
}

/**
 * The dim and the sheet at [state]'s place, filling the space it's given: what [ClearlistBottomSheet] shows in its
 * window, and what screenshots and Robolectric tests draw directly, in place or in a popup (Robolectric never lets a
 * text field in a dialog window settle). [topInset] is the status bar's height in pixels; [lift] raises the sheet by
 * that many pixels (a keyboard's height under a sheet with no large detent), never above [topInset].
 */
@Composable
public fun ClearlistSheetLayout(
    state: ClearlistSheetState,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    showsGrabber: Boolean = state.detents.size > 1,
    containerColor: Color = ClearlistTheme.colors.canvas,
    topInset: Float = 0f,
    lift: Float = 0f,
    content: @Composable BoxScope.() -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val scope = rememberCoroutineScope()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val geometry = remember(constraints.maxHeight, topInset) { SheetGeometry(constraints.maxHeight.toFloat(), topInset) }
        LaunchedEffect(geometry) { state.attach(geometry) }
        val tops = geometry.tops(state.detents)
        val lowest = tops.last().second
        val top = state.topFor(geometry)

        // The dim fades out as the sheet goes below its lowest detent.
        val shown = ((geometry.height - top) / (geometry.height - lowest)).coerceIn(0f, 1f)
        Box(
            Modifier
                .fillMaxSize()
                .background(Color.Black.copy(alpha = (if (tokens.darkMode) DIM_DARK else DIM_LIGHT) * shown))
                // A tap closes the sheet, but TalkBack never lands on the dim, as VoiceOver never does on iOS's: the
                // grabber's Dismiss and Back close it there (M14a).
                .clearAndSetSemantics {}
                .clickable(remember { MutableInteractionSource() }, indication = null, enabled = state.dismissible, onClick = onDismiss),
        )

        // How far the sheet is from floating (0) to reaching the edges (1): only between large and the detent below.
        val largeTop = geometry.top(SheetDetent.Large)
        val below = tops.firstOrNull { it.first != SheetDetent.Large }?.second
        val attached =
            when {
                SheetDetent.Large !in state.detents -> 0f
                below == null -> 1f
                else -> ((below - top) / (below - largeTop)).coerceIn(0f, 1f)
            }
        val inset = lerp(FLOATING_INSET, 0.dp, attached)
        val bottomRadius = lerp(SHEET_RADIUS, 0.dp, attached)
        val shape = RoundedCornerShape(SHEET_RADIUS, SHEET_RADIUS, bottomRadius, bottomRadius)
        val drag = rememberDraggableState { delta -> state.dragBy(delta) }
        val nestedScroll = remember(state) { SheetNestedScroll(state, scope, onDismiss) }
        val grabberLabel = stringResource(R.string.sheet_grabber)
        val expandLabel = stringResource(R.string.sheet_expand)
        val collapseLabel = stringResource(R.string.sheet_collapse)
        val dismissLabel = stringResource(R.string.sheet_dismiss)

        Box(
            modifier
                .layout { measurable, constraints ->
                    // Between detents the sheet grows with its top edge; below the lowest it keeps that height and
                    // slides down.
                    val insetPx = inset.roundToPx()
                    val height = (geometry.height - minOf(top, lowest)).roundToInt() - insetPx
                    val width = constraints.maxWidth - 2 * insetPx
                    val placeable = measurable.measure(Constraints.fixed(width.coerceAtLeast(0), height.coerceAtLeast(0)))
                    // Raised by [lift] (a keyboard under a sheet that can't grow), never above the status bar.
                    val shown = if (lift > 0f) maxOf(top - lift, topInset) else top
                    layout(constraints.maxWidth, constraints.maxHeight) { placeable.placeRelative(insetPx, shown.roundToInt()) }
                }.clip(shape)
                .background(containerColor, shape)
                .draggable(
                    drag,
                    Orientation.Vertical,
                    onDragStarted = { state.stop() },
                    onDragStopped = { velocity -> if (state.settle(velocity)) onDismiss() },
                ).nestedScroll(nestedScroll),
        ) {
            content()
            if (showsGrabber) {
                val sorted = tops.map { it.first }
                val index = sorted.indexOf(state.currentDetent)
                Box(
                    Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = GRABBER_TOP)
                        .size(GRABBER_WIDTH, GRABBER_HEIGHT)
                        .background(
                            if (tokens.darkMode) GRABBER_DARK else GRABBER_LIGHT,
                            RoundedCornerShape(GRABBER_HEIGHT / 2),
                        ).semantics {
                            // TalkBack focuses only what says something: without a label its actions were out of reach.
                            contentDescription = grabberLabel
                            customActions =
                                buildList {
                                    if (index > 0) {
                                        add(
                                            CustomAccessibilityAction(expandLabel) {
                                                true.also {
                                                    scope.launch {
                                                        state.animateTo(
                                                            sorted[
                                                                index -
                                                                    1,
                                                            ],
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (index in 0 until sorted.lastIndex) {
                                        add(
                                            CustomAccessibilityAction(collapseLabel) {
                                                true.also {
                                                    scope.launch {
                                                        state.animateTo(
                                                            sorted[
                                                                index +
                                                                    1,
                                                            ],
                                                        )
                                                    }
                                                }
                                            },
                                        )
                                    }
                                    if (state.dismissible) add(CustomAccessibilityAction(dismissLabel) { true.also { onDismiss() } })
                                }
                        },
                )
            }
        }
    }
}

/**
 * Lets a sheet's scrolling content move the sheet as iOS does: scrolling up raises it to its highest detent before
 * the content scrolls; pulling down past the content's top lowers it; a fling settles it.
 */
private class SheetNestedScroll(
    private val state: ClearlistSheetState,
    private val scope: CoroutineScope,
    private val onDismiss: () -> Unit,
) : NestedScrollConnection {
    override fun onPreScroll(
        available: Offset,
        source: NestedScrollSource,
    ): Offset = if (available.y < 0 && source == NestedScrollSource.UserInput) Offset(0f, state.dragBy(available.y)) else Offset.Zero

    override fun onPostScroll(
        consumed: Offset,
        available: Offset,
        source: NestedScrollSource,
    ): Offset = if (available.y > 0 && source == NestedScrollSource.UserInput) Offset(0f, state.dragBy(available.y)) else Offset.Zero

    override suspend fun onPreFling(available: Velocity): Velocity {
        val geometry = state.geometry ?: return Velocity.Zero
        val resting = state.detents.any { geometry.top(it) == state.top }
        if (resting || available.y >= 0) return Velocity.Zero
        if (state.settle(available.y)) scope.launch { onDismiss() }
        return available
    }

    override suspend fun onPostFling(
        consumed: Velocity,
        available: Velocity,
    ): Velocity {
        val geometry = state.geometry ?: return Velocity.Zero
        if (state.detents.any { geometry.top(it) == state.top }) return Velocity.Zero
        if (state.settle(available.y)) onDismiss()
        return available
    }
}

private const val DIM_LIGHT = 0.2f
private const val DIM_DARK = 0.5f

/** Measured on the iOS 26 simulators (docs/ios-reference/components/event-*.png). */
private val FLOATING_INSET: Dp = 8.dp
private val SHEET_RADIUS: Dp = 36.dp
private val GRABBER_TOP: Dp = 5.dp
private val GRABBER_WIDTH: Dp = 36.dp
private val GRABBER_HEIGHT: Dp = 5.dp
private val GRABBER_LIGHT = Color(0xFF3C3C43).copy(alpha = 0.32f)
private val GRABBER_DARK = Color(0xFFEBEBF5).copy(alpha = 0.33f)
