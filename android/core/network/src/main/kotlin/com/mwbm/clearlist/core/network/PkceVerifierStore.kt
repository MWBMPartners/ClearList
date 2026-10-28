package com.mwbm.clearlist.core.network

/**
 * The PKCE verifier of the browser sign-in under way ([Pkce], API_CONTRACT §1.7), kept on the device so the code the
 * browser returns can still be exchanged if Android stops the app while the browser is open. One at a time; null
 * when none is under way. The app backs it with encrypted storage, as it does the session.
 */
public interface PkceVerifierStore {
    public fun save(verifier: String?)

    public fun load(): String?

    public companion object {
        /** The secret store's account for it. */
        public const val KEY: String = "oauthCodeVerifier"
    }
}

public class InMemoryPkceVerifierStore(
    private var verifier: String? = null,
) : PkceVerifierStore {
    override fun save(verifier: String?) {
        this.verifier = verifier
    }

    override fun load(): String? = verifier
}
