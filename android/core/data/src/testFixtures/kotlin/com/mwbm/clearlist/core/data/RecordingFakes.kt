package com.mwbm.clearlist.core.data

import com.mwbm.clearlist.core.model.ListAlertKind
import com.mwbm.clearlist.core.model.PushPlatform
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.sync.ListAlertsHost
import com.mwbm.clearlist.core.sync.NotifyReply
import kotlinx.coroutines.CompletableDeferred
import java.util.UUID

/** A UUID with [n] as its last digits (`00000000-0000-4000-8000-000000000007` for 7), so a test's ids read as numbers. */
public fun testId(n: Int): UUID = UUID.fromString("00000000-0000-4000-8000-%012d".format(n))

/**
 * A realtime socket that takes every frame, keeps its text in [sent] and tells [onSend] about it, and answers none.
 * A test that wants the frames parsed, or the joins picked out, does that in [onSend].
 */
public open class RecordingRealtimeSocket(
    public val sent: MutableList<String> = mutableListOf(),
    public var onSend: (String) -> Unit = {},
) : RealtimeSocket {
    override fun send(text: String): Boolean {
        sent += text
        onSend(text)
        return true
    }

    override fun close(code: Int) = Unit
}

/**
 * The host `list-notify` and the push registration go through, as a test scripts it: signed in as [scope], nothing
 * unsent, every call answered `200 {}`, and nothing recorded unless the test sets [onNotify], [onRegister] or
 * [onUnregister]. [reply] answers a notify after [hold], when set, is completed.
 */
public open class RecordingListAlertsHost(
    public var authenticated: () -> Boolean = { true },
    public var scope: () -> String = { "6f1c2b9e-0a4d-4c55-9b1e-2f3a4b5c6d7e" },
    public var unsent: (UUID) -> Boolean = { false },
    public var onNotify: (UUID, ListAlertKind, List<UUID>) -> Unit = { _, _, _ -> },
    public var onRegister: (String, String, PushPlatform) -> Unit = { _, _, _ -> },
    public var onUnregister: (String) -> Unit = {},
) : ListAlertsHost {
    public var reply: () -> NotifyReply = { NotifyReply(200, "{}") }

    /** The end-to-end push key each registration carried (null: none). */
    public val registeredKeys: MutableList<String?> = mutableListOf()

    /** Holds the reply back until completed. */
    public var hold: CompletableDeferred<Unit>? = null

    override val isAuthenticated: Boolean get() = authenticated()
    override val accountScope: String get() = scope()

    override suspend fun notifyList(
        listId: UUID,
        kind: ListAlertKind,
        itemIds: List<UUID>,
    ): NotifyReply {
        onNotify(listId, kind, itemIds)
        hold?.await()
        return reply()
    }

    override suspend fun registerPushDevice(
        token: String,
        environment: String,
        platform: PushPlatform,
        key: String?,
    ) {
        registeredKeys += key
        onRegister(token, environment, platform)
    }

    override suspend fun unregisterPushDevice(token: String) = onUnregister(token)

    override fun hasUnsentItems(listId: UUID): Boolean = unsent(listId)
}
