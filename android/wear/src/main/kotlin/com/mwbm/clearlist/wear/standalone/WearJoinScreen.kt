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
import androidx.compose.ui.text.font.FontFamily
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
import com.mwbm.clearlist.wear.ui.rememberWatchTextInput
import kotlinx.coroutines.launch

/** The 10 symbols of Crockford's alphabet the server reads (API_CONTRACT §3.44), as the watch normalises what was typed. */
object JoinCodes {
    private const val ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ"

    /** Upper case; whitespace and dashes dropped; O is 0, I and L are 1 (the server's normalisation). */
    fun normalise(typed: String): String =
        typed
            .uppercase()
            .filterNot { it.isWhitespace() || it == '-' }
            .replace('O', '0')
            .replace('I', '1')
            .replace('L', '1')

    /** Whether [typed] is exactly 10 symbols of the alphabet once normalised. */
    fun isWellFormed(typed: String): Boolean = normalise(typed).let { it.length == 10 && it.all { c -> c in ALPHABET } }

    /** `ABCDE-FGHJK`, as it is shown. */
    fun display(typed: String): String = normalise(typed).chunked(5).joinToString("-")
}

/** The words for a join's answer (OWNER REVIEW; none of them a promise). */
object JoinWords {
    fun of(
        reply: JoinReply,
        invalid: String,
        rateLimited: String,
        off: String,
    ): String? =
        when (reply) {
            is JoinReply.Joined -> null
            JoinReply.Invalid -> invalid
            JoinReply.RateLimited -> rateLimited
            JoinReply.Off -> off
            is JoinReply.Refused -> reply.message
        }
}

/**
 * "Join with a Code" (docs/widgets/DESIGN.md §8.6, W42): the 10 symbols typed or spoken through the system input, then
 * `clearlist_redeem_join_code`. On success the lists are pulled and the list opens ([onJoined]). `invalid_code` reads "That code didn't
 * work. Ask for a new one.", `rate_limited` "Too many tries. Wait an hour.", and a server whose switch is off says it isn't available
 * and keeps nothing.
 */
@Composable
fun WearJoinScreen(
    redeem: suspend (String) -> JoinReply,
    onJoined: (listId: String) -> Unit,
    initialCode: String = "",
) {
    val look = LocalWatchLook.current
    val scroll = rememberTransformingLazyColumnState()
    val spec = rememberTransformationSpec()
    val scope = rememberCoroutineScope()
    var typed by remember { mutableStateOf(initialCode) }
    var failure by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    val invalid = stringResource(R.string.standalone_join_invalid)
    val limited = stringResource(R.string.standalone_join_rate_limited)
    val off = stringResource(R.string.standalone_join_off)
    val failed = stringResource(R.string.standalone_join_failed)
    val ask =
        rememberWatchTextInput(stringResource(R.string.standalone_join_hint)) {
            typed = it
            failure = null
        }
    ScreenScaffold(scrollState = scroll) { padding ->
        TransformingLazyColumn(
            state = scroll,
            contentPadding = padding,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            item {
                ListHeader(Modifier.fillMaxWidth().transformedHeight(this, spec), transformation = SurfaceTransformation(spec)) {
                    Text(stringResource(R.string.standalone_join_title), style = MaterialTheme.typography.titleMedium)
                }
            }
            item {
                FilledTonalButton(
                    onClick = ask,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("join-code"),
                    transformation = SurfaceTransformation(spec),
                    shape = look.shape(),
                    colors = look.buttonColors(),
                    label = {
                        Text(
                            if (typed.isEmpty()) stringResource(R.string.standalone_join_hint) else JoinCodes.display(typed),
                            fontFamily = if (typed.isEmpty()) null else FontFamily.Monospace,
                        )
                    },
                )
            }
            failure?.let {
                item {
                    Text(
                        it,
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp).testTag("join-error"),
                        color = look.secondary,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            item {
                FilledTonalButton(
                    onClick = {
                        busy = true
                        scope.launch {
                            val reply = runCatching { redeem(typed) }.getOrNull()
                            busy = false
                            when (reply) {
                                null -> failure = failed
                                is JoinReply.Joined -> onJoined(reply.listId)
                                else -> failure = JoinWords.of(reply, invalid, limited, off)
                            }
                        }
                    },
                    enabled = JoinCodes.isWellFormed(typed) && !busy,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, spec).testTag("join-submit"),
                    transformation = SurfaceTransformation(spec),
                    shape = look.shape(),
                    colors = look.buttonColors(),
                    label = { Text(stringResource(R.string.standalone_join)) },
                )
            }
        }
    }
}
