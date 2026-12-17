package com.mwbm.clearlist.core.datastore

import com.mwbm.clearlist.core.network.inbox.InboxCaptureKey
import com.mwbm.clearlist.core.network.inbox.InboxCaptureKeyStore
import java.io.IOException

/**
 * The Smart Inbox capture key of each account scope, sealed with the Android Keystore key like the other secrets (iOS
 * `InboxKeychain`: one generic-password item per account scope, `AfterFirstUnlockThisDeviceOnly`). The `keyID.secret` is kept
 * under the account name `inbox.captureKey.<scope>` in the no-backup secrets file, so it is never restored onto another device.
 * Without a working Keystore nothing is stored. The secret is never logged.
 */
public class EncryptedInboxCaptureKeyStore(
    private val secrets: EncryptedSecretStore,
) : InboxCaptureKeyStore {
    override fun load(scope: String): InboxCaptureKey? = secrets.get(account(scope))?.let(InboxCaptureKey::parse)

    override fun save(
        key: InboxCaptureKey,
        scope: String,
    ) {
        secrets.set(account(scope), key.headerValue)
    }

    override fun delete(scope: String): Boolean =
        try {
            secrets.set(account(scope), null)
            true
        } catch (_: IOException) {
            false
        }

    public companion object {
        public const val ACCOUNT_PREFIX: String = "inbox.captureKey."

        public fun account(scope: String): String = ACCOUNT_PREFIX + scope
    }
}
