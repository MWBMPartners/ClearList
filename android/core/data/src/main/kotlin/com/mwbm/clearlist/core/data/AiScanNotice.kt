package com.mwbm.clearlist.core.data

/**
 * Whether the account has been through the one-time notice before an AI scan of a receipt or bill (iOS `AIScanNotice`,
 * ServicesAIScanNotice.swift; GDPR sweep DEV-01). It is remembered per account, so a second account on this phone sees
 * it too. The wording is in the receipts module's strings (OWNER REVIEW there and in the Swift).
 */
public interface AiScanNoticeStore {
    /** Whether the account [scope] has continued past the notice. */
    public fun isAccepted(scope: String): Boolean

    /** Remembers that the account [scope] has. */
    public fun accept(scope: String)
}

public object AiScanNotice {
    /**
     * Whether to show the notice before this scan: the scan goes through our server (signed in, [accountScope] set)
     * and this account hasn't continued past it. A signed-out scan with the person's own key goes straight to
     * Anthropic under their own account (iOS `needed(accountID:)`).
     */
    public fun needed(
        accountScope: String?,
        store: AiScanNoticeStore,
    ): Boolean = accountScope != null && !store.isAccepted(accountScope.lowercase())

    /** Records the answer "Continue" for [accountScope] (lower-cased, as iOS does). */
    public fun accept(
        accountScope: String,
        store: AiScanNoticeStore,
    ) {
        store.accept(accountScope.lowercase())
    }
}
