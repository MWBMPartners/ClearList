package com.mwbm.clearlist.core.network

import kotlin.test.Test
import kotlin.test.assertEquals

/** iOS `Cycle2CollabTests.hashIsLowercaseHexSHA256` (`AppleAuthorizationNonce.hash`): the known digests of "abc" and the empty text. */
class NonceHashPortTest {
    @Test
    fun `hash is lowercase hex SHA256`() {
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", Nonce.sha256("abc"))
        assertEquals("e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855", Nonce.sha256(""))
    }
}
