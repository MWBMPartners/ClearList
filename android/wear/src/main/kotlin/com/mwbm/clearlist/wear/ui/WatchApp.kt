package com.mwbm.clearlist.wear.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.navigation.NavHostController
import androidx.wear.compose.material3.AlertDialog
import androidx.wear.compose.material3.AlertDialogDefaults
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TimeText
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.mwbm.clearlist.core.wear.WatchItemSnapshot
import com.mwbm.clearlist.core.wear.WatchListSnapshot
import com.mwbm.clearlist.core.wear.WatchReviewAction
import com.mwbm.clearlist.core.wear.WatchState
import com.mwbm.clearlist.wear.R
import com.mwbm.clearlist.wear.standalone.JoinReply
import com.mwbm.clearlist.wear.standalone.StandaloneUi
import com.mwbm.clearlist.wear.standalone.WearJoinScreen
import com.mwbm.clearlist.wear.standalone.WearSettingsScreen
import com.mwbm.clearlist.wear.standalone.WearSignInScreen

/**
 * The watch app's screens (iOS `WatchHomeView`'s `NavigationStack`): Home, and a list pushed over it, which a swipe
 * dismisses; [openList] (the Tile's tap) pushes that list. "Couldn't Sync Changes" over either while there's an error.
 */
@Composable
fun WatchApp(
    state: WatchState,
    onToggle: (list: WatchListSnapshot, item: WatchItemSnapshot) -> Unit,
    onDismissError: () -> Unit,
    onReview: (list: WatchListSnapshot, itemIds: List<String>, action: WatchReviewAction) -> Unit = { _, _, _ -> },
    onAdd: (list: WatchListSnapshot, text: String) -> Unit = { _, _ -> },
    standalone: StandaloneUi? = null,
    onUseWithoutPhone: (() -> Unit)? = null,
    openList: String? = null,
    onListOpened: () -> Unit = {},
    navController: NavHostController = rememberSwipeDismissableNavController(),
    animate: Boolean = true,
    timeText: @Composable () -> Unit = { TimeText() },
) {
    // Read inside the destinations: the navigation graph is built once, so they mustn't keep the first state.
    val current by rememberUpdatedState(state)
    val toggle by rememberUpdatedState(onToggle)
    val review by rememberUpdatedState(onReview)
    val add by rememberUpdatedState(onAdd)
    WatchTheme(state.style) {
        AppScaffold(timeText = timeText) {
            // A standalone watch with no session asks for one before anything else (W42); the switch is off, so this is never so today.
            if (standalone != null && !standalone.signedIn) {
                WearSignInScreen(standalone.onSignIn)
                return@AppScaffold
            }
            SwipeDismissableNavHost(navController = navController, startDestination = HOME) {
                composable(HOME) {
                    WatchHomeScreen(
                        current,
                        onOpenList = { navController.navigate(listRoute(it)) },
                        onOpenApprovals = { navController.navigate(APPROVALS) },
                        onOpenChores = { navController.navigate(CHORES) },
                        onOpenSettings = standalone?.let { { navController.navigate(SETTINGS) } },
                        onUseWithoutPhone = onUseWithoutPhone,
                    )
                }
                composable(SETTINGS) {
                    WearSettingsScreen(onJoin = { navController.navigate(JOIN) }, onSignOut = { standalone?.onSignOut?.invoke() })
                }
                composable(JOIN) {
                    WearJoinScreen(
                        redeem = { code -> standalone?.redeem?.invoke(code) ?: JoinReply.Off },
                        onJoined = { id ->
                            navController.popBackStack(HOME, inclusive = false)
                            navController.navigate(listRoute(id))
                        },
                    )
                }
                composable(APPROVALS) {
                    WatchApprovalsScreen(current) { listed, action -> review(listed.list, listOf(listed.item.id), action) }
                }
                composable(CHORES) { WatchChoresScreen(current) { list, item -> toggle(list, item) } }
                composable("$SHOP/{$LIST_ID}") { entry ->
                    WatchShoppingScreen(
                        current,
                        entry.arguments?.getString(LIST_ID).orEmpty(),
                        { list, item -> toggle(list, item) },
                        animate,
                    )
                }
                composable("$LIST/{$LIST_ID}") { entry ->
                    WatchListDetailScreen(
                        current,
                        entry.arguments?.getString(LIST_ID).orEmpty(),
                        { list, item -> toggle(list, item) },
                        animate,
                        onShop = { navController.navigate("$SHOP/${android.net.Uri.encode(it.id)}") },
                        onAdd = { list, text -> add(list, text) },
                    )
                }
            }
            LaunchedEffect(openList) {
                val id = openList ?: return@LaunchedEffect
                navController.popBackStack(HOME, inclusive = false)
                navController.navigate(listRoute(id))
                onListOpened()
            }
            SyncErrorDialog(state.syncError, onDismissError)
        }
    }
}

/** "Couldn't Sync Changes", the reason, OK (iOS's `.alert` on Home). */
@Composable
fun SyncErrorDialog(
    message: String?,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        visible = message != null,
        onDismissRequest = onDismiss,
        // iOS's OK is a grey platter, not an accent button.
        edgeButton = {
            AlertDialogDefaults.EdgeButton(
                onClick = onDismiss,
                colors = ButtonDefaults.filledTonalButtonColors(containerColor = WatchColors.row, contentColor = Color.White),
            ) { Text(stringResource(R.string.watch_ok)) }
        },
        title = { Text(stringResource(R.string.watch_sync_error_title)) },
        text = { Text(message.orEmpty(), textAlign = TextAlign.Center) },
    )
}

private const val HOME = "home"
private const val LIST = "list"
private const val SHOP = "shop"
private const val APPROVALS = "approvals"
private const val SETTINGS = "settings"
private const val JOIN = "join"
private const val CHORES = "chores"
private const val LIST_ID = "id"

private fun listRoute(id: String) = "$LIST/${android.net.Uri.encode(id)}"
