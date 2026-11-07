package com.mwbm.clearlist.di

import com.mwbm.clearlist.core.network.HttpResponse
import com.mwbm.clearlist.core.network.HttpTransport
import com.mwbm.clearlist.core.network.RealtimeSocket
import com.mwbm.clearlist.core.network.RealtimeSocketFactory
import dagger.Module
import dagger.Provides
import dagger.hilt.components.SingletonComponent
import dagger.hilt.testing.TestInstallIn
import okhttp3.Request
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import javax.inject.Singleton
import kotlin.time.Duration

/*
 * No test reaches a real server (`:testing:network-guard` fails one that tries): in every Hilt test the graph's server
 * is a [TestServer], offline until the test scripts it, and its realtime socket a [FakeRealtimeSockets].
 */

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [HttpTransportModule::class])
object TestServerModule {
    @Provides
    @Singleton
    fun testServer(): TestServer = TestServer()

    @Provides
    fun httpTransport(server: TestServer): HttpTransport = server
}

/**
 * Every REST, auth and function call the graph makes: refused as offline, as with no network (each remembered by method
 * and URL), until a test hands [script] a server of its own (answers by path, or the real client against a
 * MockWebServer).
 */
class TestServer : HttpTransport {
    val refused: MutableList<String> = CopyOnWriteArrayList()

    @Volatile private var scripted: HttpTransport? = null

    /** Answers every request from now on with [server]. */
    fun script(server: HttpTransport) {
        scripted = server
    }

    override suspend fun send(
        request: Request,
        timeout: Duration,
    ): HttpResponse {
        scripted?.let { return it.send(request, timeout) }
        refused += "${request.method} ${request.url}"
        throw IOException("Offline: no test reaches a real server")
    }
}

@Module
@TestInstallIn(components = [SingletonComponent::class], replaces = [RealtimeSocketsModule::class])
object FakeRealtimeSocketsModule {
    @Provides
    @Singleton
    fun fakeSockets(): FakeRealtimeSockets = FakeRealtimeSockets()

    @Provides
    fun realtimeSockets(sockets: FakeRealtimeSockets): RealtimeSocketFactory = sockets
}

/** The realtime client's sockets open onto nothing: each URL and every frame sent is kept, and nothing ever answers. */
class FakeRealtimeSockets : RealtimeSocketFactory {
    val opened: MutableList<String> = CopyOnWriteArrayList()
    val sent: MutableList<String> = CopyOnWriteArrayList()

    override fun open(
        url: String,
        onMessage: (String) -> Unit,
        onFailure: () -> Unit,
    ): RealtimeSocket {
        opened += url
        return object : RealtimeSocket {
            override fun send(text: String): Boolean = sent.add(text)

            override fun close(code: Int) = Unit
        }
    }
}
