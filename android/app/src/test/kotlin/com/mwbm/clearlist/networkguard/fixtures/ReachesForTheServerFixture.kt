package com.mwbm.clearlist.networkguard.fixtures

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * Run only by NetworkGuardRobolectricTest (the build leaves this package out): one Robolectric test that reaches for
 * the production project and, like code that takes the refusal for being offline, carries on; one that doesn't.
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class ReachesForTheServerFixture {
    @Test
    fun reachesForTheServer() {
        runCatching { OkHttpClient().newCall(Request("https://$HOST/rest/v1/".toHttpUrl())).execute() }
    }

    @Test
    fun staysOffline() {
        assertNotNull(ApplicationProvider.getApplicationContext<Application>())
    }

    companion object {
        const val HOST = "awflqeelefizohkgcopn.supabase.co"
    }
}
