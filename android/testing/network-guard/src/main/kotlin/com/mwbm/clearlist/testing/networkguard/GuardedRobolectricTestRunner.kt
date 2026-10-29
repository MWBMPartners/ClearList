package com.mwbm.clearlist.testing.networkguard

import org.junit.runner.Description
import org.junit.runner.Runner
import org.junit.runner.manipulation.Filter
import org.junit.runner.manipulation.Filterable
import org.junit.runner.manipulation.Sortable
import org.junit.runner.manipulation.Sorter
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.junit.runner.notification.RunNotifier

/**
 * Robolectric with [NetworkGuard]: `AndroidJUnit4` runs tests with the runner the `android.junit.runner` property
 * names, which every Android module's unit tests set to this one (the convention plugin). It runs Robolectric's
 * runner and fails each test during which an attempt to reach the network was recorded. Robolectric is found by name,
 * so this module needs no Android dependency.
 */
public class GuardedRobolectricTestRunner(
    testClass: Class<*>,
) : NetworkGuardedRunner(
        Class
            .forName("org.robolectric.RobolectricTestRunner")
            .getConstructor(Class::class.java)
            .newInstance(testClass) as Runner,
    )

/** Runs [delegate] and fails each of its tests that tried to reach the network ([NetworkGuard]). */
public open class NetworkGuardedRunner(
    private val delegate: Runner,
) : Runner(),
    Filterable,
    Sortable {
    init {
        NetworkGuard.ensureInstalled()
    }

    override fun getDescription(): Description = delegate.description

    override fun run(notifier: RunNotifier) {
        val guard =
            object : RunListener() {
                private var mark = 0L

                override fun testStarted(description: Description) {
                    mark = NetworkGuard.mark()
                }

                // Before the other listeners hear the test finished, so it's reported as failed.
                override fun testFinished(description: Description) {
                    NetworkGuard.attemptsSince(mark)?.let { notifier.fireTestFailure(Failure(description, NetworkGuard.failure(it))) }
                }
            }
        notifier.addFirstListener(guard)
        try {
            delegate.run(notifier)
        } finally {
            notifier.removeListener(guard)
        }
    }

    override fun filter(filter: Filter) {
        filter.apply(delegate)
    }

    override fun sort(sorter: Sorter) {
        sorter.apply(delegate)
    }
}
