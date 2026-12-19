package com.mwbm.clearlist.wear.standalone

import com.mwbm.clearlist.core.wear.PhoneListsContext
import com.mwbm.clearlist.core.wear.WatchMessage
import com.mwbm.clearlist.core.wear.WatchPayload
import com.mwbm.clearlist.core.wear.WatchSession
import com.mwbm.clearlist.core.wear.WatchSnapshotJson
import com.mwbm.clearlist.wear.WatchPhone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.IOException
import java.time.Instant

/**
 * The server in the phone's place (docs/widgets/DESIGN.md §8.6, W42): the watch's session and outbox stay as they are, and this is the
 * [WatchPhone] they talk to. A queued tick, add or review is made against the server in order; the server's answer comes back as the
 * receipt the phone would have sent, and the lists are pulled again after it, so the server's reply wins. A pull stands in for
 * the phone's lists, and for `requestSync`. Reachable means signed in with a network; out of reach, the outbox waits.
 */
class StandaloneWatchPhone(
    private val auth: WearAuth,
    private val client: WearStandaloneClient,
    private val online: () -> Boolean,
    private val scope: CoroutineScope,
    private val clock: () -> Instant = Instant::now,
    private val retryAfterMillis: Long = RETRY_MILLIS,
) : WatchPhone {
    private val writes = Mutex()
    private var session: WatchSession? = null

    /** What the screens show of the account: set when a pull fails because the session ended. */
    var onSignedOut: () -> Unit = {}

    /** The session this phone answers to; set once, as the graph is made. */
    fun attach(session: WatchSession) {
        this.session = session
    }

    override suspend fun isAvailable(): Boolean = true

    override suspend fun lastLists(): PhoneListsContext? = null

    override suspend fun isReachable(): Boolean = auth.isSignedIn && online()

    override suspend fun send(message: WatchMessage): Boolean {
        if (!isReachable()) return false
        scope.launch { handle(message) }
        return true
    }

    /** Pulls the lists and gives them to the session as the phone's (launch, foreground, and every 15 minutes while the app lives). */
    suspend fun refresh() {
        val target = session ?: return
        val pulled =
            try {
                client.pull()
            } catch (e: CancellationException) {
                throw e
            } catch (_: WearAuthError.SignedOut) {
                onSignedOut()
                return
            } catch (_: Exception) {
                return
            }
        val (_, bytes) = WatchPayload.fitting(pulled.lists, pulled.groceryListId) ?: return
        target.receive(
            PhoneListsContext(
                pulled.accountScope,
                bytes,
                pulled.groceryListId,
                WatchMessage.seconds(clock()),
                version = 2,
                style = target.state.value.style.raw,
            ),
        )
        // Only now is there an account to queue for: the lists name it, and the session's outbox sends what waits.
        target.flushOutbox()
    }

    private suspend fun handle(message: WatchMessage) {
        val target = session ?: return
        writes.withLock {
            try {
                when (message) {
                    WatchMessage.RequestSync -> {
                        // A request for lists is a pull, and nothing more (its flush must not ask again).
                        refresh()
                        return@withLock
                    }
                    is WatchMessage.Toggle -> {
                        val reply =
                            client.tick(
                                message.toggle.listId,
                                message.toggle.itemId,
                                message.toggle.targetChecked,
                                message.toggle.requestedAt,
                            )
                        if (reply == TickReply.REFUSED) {
                            // The rules said no: it leaves the queue, with the reason, and the pull puts the row back.
                            target.receive(WatchMessage.Receipt(false, message.operationId, message.accountScope, CANT_TICK))
                        }
                        target.receive(WatchMessage.Receipt(true, message.operationId, message.accountScope))
                    }
                    is WatchMessage.Add -> {
                        client.add(
                            message.listId,
                            message.text,
                            target.state.value
                                .list(message.listId)
                                ?.items
                                ?.size ?: 0,
                        )
                        target.receive(WatchMessage.Receipt(true, message.operationId, message.accountScope))
                    }
                    is WatchMessage.Review -> {
                        client.review(message.listId, message.itemIds, message.action)
                        target.receive(WatchMessage.Receipt(true, message.operationId, message.accountScope))
                    }
                    is WatchMessage.Receipt -> Unit
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: WearRefused) {
                target.receive(WatchMessage.Receipt(false, message.operationId(), message.accountScope(), e.message))
                // Tick refusals stay queued in the session; a definite refusal is dropped as the phone would acknowledge it.
                if (message is WatchMessage.Toggle) target.receive(WatchMessage.Receipt(true, message.operationId, message.accountScope))
            } catch (_: WearAuthError.SignedOut) {
                onSignedOut()
                return
            } catch (_: IOException) {
                // No answer: it waits in the outbox, and goes again soon.
                scope.launch {
                    delay(retryAfterMillis)
                    target.reachabilityChanged(true)
                }
                return
            }
        }
        refresh()
    }

    private fun WatchMessage.operationId() =
        when (this) {
            is WatchMessage.Toggle -> operationId
            is WatchMessage.Add -> operationId
            is WatchMessage.Review -> operationId
            else -> null
        }

    private fun WatchMessage.accountScope() =
        when (this) {
            is WatchMessage.Toggle -> accountScope
            is WatchMessage.Add -> accountScope
            is WatchMessage.Review -> accountScope
            else -> null
        }

    companion object {
        /** A tick the rules refused (OWNER REVIEW). */
        const val CANT_TICK = "You can't tick that item."

        const val RETRY_MILLIS: Long = 30_000

        /** The pull that keeps lists fresh while the app lives: 15 minutes. */
        const val REFRESH_MILLIS: Long = 15 * 60_000
    }
}

/** What a [WatchSnapshotJson] version of a pull weighs (for the tests). */
internal fun StandalonePull.encodedSize(): Int = WatchSnapshotJson.encode(lists).size
