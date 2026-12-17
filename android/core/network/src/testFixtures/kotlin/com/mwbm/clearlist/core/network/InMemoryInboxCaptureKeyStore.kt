package com.mwbm.clearlist.core.network

import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore

/** [InboxCaptureKeyStore] in memory, for tests. */
public class InMemoryInboxCaptureKeyStore(
    vararg initial: Pair<String, InboxCaptureKey>,
) : InboxCaptureKeyStore {
    private val keys = HashMap<String, InboxCaptureKey>(initial.toMap())

    @Synchronized
    override fun load(scope: String): InboxCaptureKey? = keys[scope]

    @Synchronized
    override fun save(
        key: InboxCaptureKey,
        scope: String,
    ) {
        keys[scope] = key
    }

    @Synchronized
    override fun delete(scope: String): Boolean {
        keys.remove(scope)
        return true
    }
}
