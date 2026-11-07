package com.mwbm.clearlist.testing.networkguard.fixtures

import java.net.InetAddress

// Run only by NetworkGuardTest (the build excludes this package): each has one test that reaches for a real server
// and, like code that takes a refusal for being offline, carries on, and one that doesn't.

class SwallowsRefusalJupiterFixture {
    @org.junit.jupiter.api.Test
    fun reachesForTheServer() {
        runCatching { InetAddress.getByName(HOST) }
    }

    @org.junit.jupiter.api.Test
    fun staysOffline() {
        InetAddress.getByName("localhost")
    }
}

class SwallowsRefusalJUnit4Fixture {
    @org.junit.Test
    fun reachesForTheServer() {
        runCatching { InetAddress.getByName(HOST) }
    }

    @org.junit.Test
    fun staysOffline() {
        InetAddress.getByName("localhost")
    }
}

const val HOST = "clearlist-production.supabase.co"
