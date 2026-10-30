package com.mwbm.clearlist.feature.auth

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.mwbm.clearlist.core.data.SignInState
import com.mwbm.clearlist.core.designsystem.ClearlistTheme
import com.mwbm.clearlist.core.designsystem.StyleMetrics
import com.mwbm.clearlist.core.designsystem.component.ClearlistBottomSheet
import com.mwbm.clearlist.core.designsystem.component.LocalSheetsInPlace
import com.mwbm.clearlist.core.designsystem.component.SheetDetent
import com.mwbm.clearlist.core.designsystem.component.rememberClearlistSheetState
import com.mwbm.clearlist.core.designsystem.icon.SymbolIcon
import com.mwbm.clearlist.core.designsystem.type.AppFont
import com.mwbm.clearlist.core.designsystem.type.AppTextStyle
import com.mwbm.clearlist.core.designsystem.type.FontDesign
import com.mwbm.clearlist.core.network.ScanBalance
import kotlinx.coroutines.launch
import java.util.UUID

/** What the sign-in content's buttons do. [continueWithoutSigningIn] is the app gate's only: the sheet has Cancel. */
public class SignInActions(
    public val signInWithGoogle: () -> Unit = {},
    public val signInWithApple: () -> Unit = {},
    public val continueWithoutSigningIn: (() -> Unit)? = null,
)

/**
 * The screen the app opens on when nobody is signed in and local-only use wasn't chosen (iOS `AuthView(isAppGate:
 * true)`, ViewsAuthView.swift:91-170): the app mark, the feature rows, Sign in with Google and Sign in with Apple, and
 * "Continue without signing in". A sign-in that succeeds changes the account, and the app shell then shows the tabs.
 */
@Composable
public fun SignInScreen(
    viewModel: SignInViewModel,
    onContinueWithoutSigningIn: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SignInScreen(state, rememberSignInActions(viewModel, returnToListId = null, onContinueWithoutSigningIn), modifier)
}

/** The sign-in screen showing [state]. */
@Composable
public fun SignInScreen(
    state: SignInState,
    actions: SignInActions,
    modifier: Modifier = Modifier,
) {
    Box(modifier.fillMaxSize().background(ClearlistTheme.colors.canvas)) {
        SignInContent(state, actions, Modifier.safeDrawingPadding())
    }
}

/**
 * Sign-in as a sheet with Cancel (iOS `AuthView()` presented from Settings ▸ Account and the share sheet's "Sign In"),
 * at the large detent iOS's `.sheet` gives it. [returnToListId] opens that list once signed in (the share sheet's;
 * iOS `returnToListID`). Signing in rebuilds the app for the new account, which takes the sheet with it; Cancel (off
 * while signing in), a drag, the dim or Back slide it away first. [onDismiss] runs once it has gone.
 */
@Composable
public fun SignInSheet(
    viewModel: SignInViewModel,
    onDismiss: () -> Unit,
    returnToListId: UUID? = null,
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    SignInSheet(state, rememberSignInActions(viewModel, returnToListId, continueWithoutSigningIn = null), onDismiss)
}

/** The sign-in sheet showing [state]. */
@Composable
public fun SignInSheet(
    state: SignInState,
    actions: SignInActions,
    onDismiss: () -> Unit,
) {
    val sheetState = rememberClearlistSheetState(listOf(SheetDetent.Large))
    val scope = rememberCoroutineScope()
    val dismissed by rememberUpdatedState(onDismiss)
    val cancel: () -> Unit = {
        scope.launch {
            sheetState.hide()
            dismissed()
        }
    }
    ClearlistBottomSheet(onDismissRequest = { dismissed() }, state = sheetState) {
        val inPlace = LocalSheetsInPlace.current
        val insets =
            if (inPlace !=
                null
            ) {
                Modifier.padding(bottom = inPlace.bottomInset)
            } else {
                Modifier.windowInsetsPadding(WindowInsets.navigationBars)
            }
        Column(Modifier.fillMaxSize().then(insets)) {
            CancelBar(enabled = !state.isSigningIn, onCancel = cancel)
            SignInContent(state, actions, Modifier.weight(1f))
        }
    }
}

/**
 * The buttons wired to [viewModel]: Google asks Credential Manager, Apple opens Supabase's page in a Custom Tab, and
 * coming back to the app without the browser's callback ends that attempt quietly (iOS ignores a cancelled sign-in).
 */
@Composable
internal fun rememberSignInActions(
    viewModel: SignInViewModel,
    returnToListId: UUID?,
    continueWithoutSigningIn: (() -> Unit)?,
): SignInActions {
    val context = LocalContext.current
    val launchers = LocalSignInLaunchers.current
    val scope = rememberCoroutineScope()
    val darkMode by rememberUpdatedState(ClearlistTheme.tokens.darkMode)
    // The Activity's resumes, not a sheet dialog's (whose lifecycle doesn't follow the browser covering the app).
    val owner = (context.activity() as? LifecycleOwner) ?: LocalLifecycleOwner.current
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME, owner) { viewModel.resumed() }
    return remember(viewModel, returnToListId, continueWithoutSigningIn, launchers, context) {
        SignInActions(
            signInWithGoogle = {
                viewModel.beginGoogle(returnToListId)?.let { request ->
                    scope.launch { viewModel.finishGoogle(launchers.google(context, request)) }
                }
            },
            signInWithApple = {
                viewModel.beginApple(returnToListId)?.let { page ->
                    if (!launchers.browser(context, page, darkMode)) viewModel.browserUnavailable()
                }
            },
            continueWithoutSigningIn = continueWithoutSigningIn,
        )
    }
}

/**
 * The content (ViewsAuthView.swift:91-170): centred in the space it's given and scrolling when that's too short, at
 * most 440 wide, 28 in from the sides and 32 from the top and foot; the header, feature rows and buttons 32 apart.
 */
@Composable
internal fun SignInContent(
    state: SignInState,
    actions: SignInActions,
    modifier: Modifier = Modifier,
) {
    val title = stringResource(R.string.auth_title)
    BoxWithConstraints(modifier.fillMaxSize().semantics { paneTitle = title }) {
        val viewport = maxHeight
        Box(
            Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = viewport),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                Modifier.widthIn(max = 440.dp).padding(horizontal = 28.dp, vertical = 32.dp),
                verticalArrangement = Arrangement.spacedBy(32.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Header(title)
                Features()
                Buttons(state, actions)
            }
        }
    }
}

/** The app mark (100 square, corners 26, `cart.fill` 46 semibold on the accent fill), "Clearlist" and the subtitle, 14 apart. */
@Composable
private fun Header(title: String) {
    val colors = ClearlistTheme.colors
    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Box(Modifier.size(100.dp).background(colors.accentFill, RoundedCornerShape(26.dp)), contentAlignment = Alignment.Center) {
            // A fixed frame, as iOS's 46 pt glyph doesn't follow Dynamic Type; decorative (accessibilityHidden).
            SymbolIcon("cart.fill", contentDescription = null, tint = colors.onAccentFill, size = (46 * SYMBOL_BOX).dp)
        }
        BasicText(
            title,
            Modifier.semantics { heading() },
            style = AppFont.app(AppTextStyle.LARGE_TITLE, FontWeight.Bold, FontDesign.ROUNDED).copy(color = colors.text),
        )
        BasicText(
            stringResource(R.string.auth_subtitle),
            style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = colors.textSecondary, textAlign = TextAlign.Center),
        )
    }
}

/** The four feature rows, 18 apart (ViewsAuthView.swift:115-120). */
@Composable
private fun Features() {
    Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
        val scans = ScanBalance.DEFAULT_PER_MONTH
        FeatureRow("wand.and.sparkles", pluralStringResource(R.plurals.auth_feature_receipts, scans, scans))
        FeatureRow("arrow.triangle.2.circlepath", stringResource(R.string.auth_feature_sync))
        FeatureRow("chart.bar.fill", stringResource(R.string.auth_feature_analytics))
        FeatureRow("person.2.fill", stringResource(R.string.auth_feature_share))
    }
}

/** An icon (body, medium, in the brand colour, centred in 28) and its text (subheadline), 12 apart, tops aligned. */
@Composable
private fun FeatureRow(
    symbol: String,
    text: String,
) {
    val tokens = ClearlistTheme.tokens
    // The body text style's size, which the glyph follows as iOS's follows Dynamic Type.
    val iconSize = with(LocalDensity.current) { (BODY_POINTS * SYMBOL_BOX).sp.toDp() }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Box(Modifier.width(28.dp), contentAlignment = Alignment.TopCenter) {
            SymbolIcon(symbol, contentDescription = null, tint = tokens.brand, size = iconSize)
        }
        BasicText(
            text,
            Modifier.weight(1f).padding(top = 1.dp),
            style = AppFont.app(AppTextStyle.SUBHEADLINE).copy(color = tokens.colors.text),
        )
    }
}

/**
 * Sign in with Google and Sign in with Apple (52 tall, corners 12), or "Signing in…" while the provider's answer is
 * exchanged; the error in red; on the gate, "Continue without signing in" (44 at least). 12 apart.
 */
@Composable
private fun Buttons(
    state: SignInState,
    actions: SignInActions,
) {
    val tokens = ClearlistTheme.tokens
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (state.isSigningIn) {
            SigningIn()
        } else {
            GoogleProviderButton(stringResource(R.string.auth_sign_in_with_google), actions.signInWithGoogle)
            AppleButton(actions.signInWithApple)
        }
        state.errorMessage?.let { message ->
            BasicText(
                message,
                Modifier.fillMaxWidth(),
                style = AppFont.app(AppTextStyle.CALLOUT).copy(color = tokens.system.red, textAlign = TextAlign.Center),
            )
        }
        actions.continueWithoutSigningIn?.let { onContinue ->
            Box(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .clickable(role = Role.Button, onClick = onContinue),
                contentAlignment = Alignment.Center,
            ) {
                BasicText(
                    stringResource(R.string.auth_continue_without_signing_in),
                    style =
                        AppFont
                            .app(AppTextStyle.SUBHEADLINE, FontWeight.Medium)
                            .copy(color = tokens.colors.textSecondary, textAlign = TextAlign.Center),
                )
            }
        }
    }
}

/** iOS's `ProgressView("Signing in…")`: the spinner over its label, in the buttons' place (52 at least). */
@Composable
private fun SigningIn() {
    val colors = ClearlistTheme.colors
    Column(
        Modifier.fillMaxWidth().heightIn(min = BUTTON_HEIGHT),
        verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(Modifier.size(20.dp), color = colors.textSecondary, strokeWidth = 2.dp)
        BasicText(stringResource(R.string.auth_signing_in), style = AppFont.app(AppTextStyle.BODY).copy(color = colors.textSecondary))
    }
}

/**
 * Google's button as its branding guidelines draw it: white with a grey rim and dark text in light mode, near-black
 * with a lighter rim in dark, Google's own "G" (cropped from its sign-in assets) and Roboto Medium. [label] is one of
 * the texts the guidelines give ("Sign in with Google" here, "Continue with Google" for Delete Account); [height] is
 * the gate's 52 unless a screen draws its provider button otherwise (Delete Account's is 50, as iOS's).
 */
@Composable
public fun GoogleProviderButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = BUTTON_HEIGHT,
) {
    val dark = ClearlistTheme.tokens.darkMode
    val shape = RoundedCornerShape(BUTTON_RADIUS)
    ProviderButton(
        label = label,
        onClick = onClick,
        outer = modifier,
        height = height,
        modifier =
            Modifier
                .background(
                    if (dark) GOOGLE_DARK_FILL else Color.White,
                    shape,
                ).border(1.dp, if (dark) GOOGLE_DARK_RIM else GOOGLE_LIGHT_RIM, shape),
        textColor = if (dark) GOOGLE_DARK_TEXT else GOOGLE_LIGHT_TEXT,
        logoGap = GOOGLE_LOGO_GAP,
    ) {
        Image(
            painterResource(if (dark) R.drawable.ic_google_g_dark else R.drawable.ic_google_g_light),
            contentDescription = null,
            modifier = Modifier.size(GOOGLE_LOGO),
        )
    }
}

/** Sign in with Apple's button as iOS draws it on the gate: black in light mode, white in dark, with Apple's logo. */
@Composable
private fun AppleButton(onClick: () -> Unit) {
    val dark = ClearlistTheme.tokens.darkMode
    val fill = if (dark) Color.White else Color.Black
    val ink = if (dark) Color.Black else Color.White
    ProviderButton(
        label = stringResource(R.string.auth_sign_in_with_apple),
        onClick = onClick,
        modifier = Modifier.background(fill, RoundedCornerShape(BUTTON_RADIUS)),
        textColor = ink,
        logoGap = APPLE_LOGO_GAP,
    ) {
        Image(
            painterResource(R.drawable.ic_apple_logo),
            contentDescription = null,
            modifier = Modifier.height(APPLE_LOGO_HEIGHT).width(APPLE_LOGO_HEIGHT * APPLE_LOGO_ASPECT),
            colorFilter = ColorFilter.tint(ink),
        )
    }
}

/** A full-width provider button: its logo and label centred together, the whole of it one button for TalkBack. */
@Composable
private fun ProviderButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    textColor: Color,
    logoGap: Dp,
    outer: Modifier = Modifier,
    height: Dp = BUTTON_HEIGHT,
    logo: @Composable () -> Unit,
) {
    val shape = RoundedCornerShape(BUTTON_RADIUS)
    Row(
        outer
            .fillMaxWidth()
            .height(height)
            .clip(shape)
            .then(modifier)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(logoGap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        logo()
        BasicText(
            label,
            style = TextStyle(fontFamily = FontFamily.Default, fontWeight = FontWeight.Medium, fontSize = LABEL_SIZE, color = textColor),
            maxLines = 1,
        )
    }
}

/** Cancel in the sheet's toolbar (iOS `ToolbarItem(placement: .cancellationAction)`): iOS 26's glass capsule, as New List's. */
@Composable
private fun CancelBar(
    enabled: Boolean,
    onCancel: () -> Unit,
) {
    val tokens = ClearlistTheme.tokens
    val shape = StyleMetrics.Capsule
    val fill = if (tokens.darkMode) Color(0xFF252527) else Color.White
    Box(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 10.dp).height(CANCEL_HEIGHT)) {
        Box(
            Modifier
                .align(Alignment.CenterStart)
                .padding(start = 16.dp)
                .height(CANCEL_HEIGHT)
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
                .clickable(enabled = enabled, role = Role.Button, onClick = onCancel)
                .padding(horizontal = 16.dp),
            contentAlignment = Alignment.Center,
        ) {
            val color = if (enabled) tokens.colors.textSecondary else tokens.colors.textTertiary
            BasicText(stringResource(R.string.auth_cancel), style = AppFont.app(17f).copy(color = color), maxLines = 1)
        }
    }
}

/** A Material Symbol's box per point of SF Symbol size (the design system's). */
private const val SYMBOL_BOX = 1.25f

/** SwiftUI's `.body` size, which the feature rows' icons take. */
private const val BODY_POINTS = 17f

private val BUTTON_HEIGHT: Dp = 52.dp
private val BUTTON_RADIUS: Dp = 12.dp
private val CANCEL_HEIGHT: Dp = 44.dp

/**
 * Measured on iOS's gate (docs/ios-reference/components/signin-*): Apple's logo 14 tall and 8 from its label, whose
 * capitals are 14 tall (a 19.5 pt label). Google's "G" takes half the button's height less a little, and 12 to its
 * label, as Google's guidelines space it.
 */
private val LABEL_SIZE = 19.5.sp
private val APPLE_LOGO_HEIGHT: Dp = 14.dp
private val APPLE_LOGO_GAP: Dp = 8.dp
private val GOOGLE_LOGO: Dp = 22.dp
private val GOOGLE_LOGO_GAP: Dp = 12.dp

/** The glyph's width over its height (ic_apple_logo: 15 × 19). */
private const val APPLE_LOGO_ASPECT = 15f / 19f

/** Google's sign-in button colours (its 2024 branding guidelines' light and dark themes). */
private val GOOGLE_LIGHT_RIM = Color(0xFF747775)
private val GOOGLE_LIGHT_TEXT = Color(0xFF1F1F1F)
private val GOOGLE_DARK_FILL = Color(0xFF131314)
private val GOOGLE_DARK_RIM = Color(0xFF8E918F)
private val GOOGLE_DARK_TEXT = Color(0xFFE3E3E3)
