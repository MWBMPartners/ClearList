package com.mwbm.clearlist.testing.networkguard

import org.junit.jupiter.api.extension.AfterEachCallback
import org.junit.jupiter.api.extension.BeforeEachCallback
import org.junit.jupiter.api.extension.ExtensionContext

/**
 * Fails a JUnit 5 test that tried to reach the network ([NetworkGuard]), even when the code under test took the
 * refusal for being offline. Registered for every JVM module's tests by auto-detection (the convention plugin turns
 * `junit.jupiter.extensions.autodetection.enabled` on).
 */
public class NetworkGuardExtension :
    BeforeEachCallback,
    AfterEachCallback {
    override fun beforeEach(context: ExtensionContext) {
        context.getStore(NAMESPACE).put(MARK, NetworkGuard.mark())
    }

    override fun afterEach(context: ExtensionContext) {
        val mark = context.getStore(NAMESPACE).get(MARK, Long::class.javaObjectType) ?: return
        NetworkGuard.attemptsSince(mark)?.let { throw NetworkGuard.failure(it) }
    }

    private companion object {
        val NAMESPACE: ExtensionContext.Namespace = ExtensionContext.Namespace.create(NetworkGuardExtension::class.java)
        const val MARK = "mark"
    }
}
