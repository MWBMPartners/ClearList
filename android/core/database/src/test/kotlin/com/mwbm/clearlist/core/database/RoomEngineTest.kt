package com.mwbm.clearlist.core.database

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mwbm.clearlist.core.data.FakeBackend
import com.mwbm.clearlist.core.data.SharedListSyncEngine
import com.mwbm.clearlist.core.database.Fixtures.ACCOUNT_A
import com.mwbm.clearlist.core.network.AuthClient
import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.InMemorySessionStore
import com.mwbm.clearlist.core.network.SupabaseConfig
import com.mwbm.clearlist.core.network.SupabaseSession
import com.mwbm.clearlist.core.sync.InMemoryPreferenceStore
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import org.junit.After

/** The pieces of a signed-in app over Room, for the tests that run the real sync engine against its scripted server. */
@OptIn(ExperimentalCoroutinesApi::class)
abstract class RoomEngineTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    protected val backend = FakeBackend()
    private val opened = mutableListOf<ClearlistDatabase>()

    @After
    fun closeDatabases() {
        opened.forEach { it.close() }
    }

    /** A fresh in-memory database on the test's dispatcher, closed after the test. */
    protected fun TestScope.openRoom(): ClearlistDatabase =
        inMemoryClearlistDatabase(context, StandardTestDispatcher(testScheduler))
            .also { opened += it }

    /** Signed in as account A. */
    protected fun TestScope.signedIn(): AuthClient =
        AuthClient(
            SupabaseConfig("https://example.invalid", "anon"),
            HttpTransport { _, _ -> HttpResponse(500, "") },
            InMemorySessionStore(SupabaseSession("jwt", "r", 4_102_444_800, ACCOUNT_A.uppercase())),
            backgroundScope,
        )

    protected fun TestScope.engine(
        auth: AuthClient,
        db: ClearlistDatabase,
    ): SharedListSyncEngine = SharedListSyncEngine(auth, backend, RoomSharedListStore(db), InMemoryPreferenceStore(), backgroundScope)

    /** [engine] configured offline, then back online. */
    protected suspend fun TestScope.configureOffline(engine: SharedListSyncEngine) {
        backend.offline = true
        engine.configure()
        runCurrent()
        backend.offline = false
    }
}
