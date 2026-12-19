package com.mwbm.clearlist.wear.standalone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.mwbm.clearlist.wear.R
import com.mwbm.clearlist.wear.ui.LocalWatchLook
import kotlinx.coroutines.launch

/** What the standalone screens need of the account (docs/widgets/DESIGN.md W42), supplied by the app and faked by tests. */
class StandaloneUi(
    val signedIn: Boolean,
    /** Signs in with Google; true when it worked. */
    val onSignIn: suspend () -> Boolean,
    val onSignOut: () -> Unit,
    val redeem: suspend (String) -> JoinReply,
)

/** The watch's own sign-in: Google, through Credential Manager (API_CONTRACT §1.7). */
@Composable
fun WearSignInScreen(onSignIn: suspend () -> Boolean) {
    val look = LocalWatchLook.current
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(
            state = scroll,
            contentPadding = padding,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.standalone_sign_in_title), style = MaterialTheme.typography.titleMedium)
                }
            }
            item {
                Text(
                    stringResource(R.string.standalone_sign_in_body),
                    Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                    color = look.secondary,
                    textAlign = TextAlign.Center,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            if (failed) {
                item {
                    Text(
                        stringResource(R.string.standalone_sign_in_failed),
                        Modifier.fillMaxWidth().testTag("sign-in-error"),
                        color = look.secondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        busy = true
                        failed = false
                        scope.launch {
                            failed = !runCatching { onSignIn() }.getOrDefault(false)
                            busy = false
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier.fillMaxWidth().testTag("sign-in"),
                    shape = look.shape(),
                    colors = look.buttonColors(),
                    label = { Text(stringResource(if (busy) R.string.standalone_signing_in else R.string.standalone_sign_in)) },
                )
            }
        }
    }
}

/** Settings at the foot of Home: Join with a Code, and Sign Out (§8.6). */
@Composable
fun WearSettingsScreen(
    onJoin: () -> Unit,
    onSignOut: () -> Unit,
) {
    val look = LocalWatchLook.current
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(
            state = scroll,
            contentPadding = padding,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.standalone_settings), style = MaterialTheme.typography.titleMedium)
                }
            }
            item {
                FilledTonalButton(
                    onClick = onJoin,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("settings-join"),
                    transformation = SurfaceTransformation(spec),
                    shape = look.shape(),
                    colors = look.buttonColors(),
                    label = { Text(stringResource(R.string.standalone_join_title)) },
                )
            }
            item {
                FilledTonalButton(
                    onClick = onSignOut,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("settings-sign-out"),
                    transformation = SurfaceTransformation(spec),
                    shape = look.shape(),
                    colors = look.buttonColors(),
                    label = { Text(stringResource(R.string.standalone_sign_out)) },
                )
            }
        }
    }
}
