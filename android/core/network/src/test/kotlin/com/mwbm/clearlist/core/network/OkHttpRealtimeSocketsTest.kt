package com.mwbm.clearlist.core.network

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The OkHttp socket against a real WebSocket server: text both ways, and a server close reported as a failure. */
class OkHttpRealtimeSocketsTest {
    @Test
    fun `frames travel both ways and a server close reads as a drop`() {
        val fromClient = LinkedBlockingQueue<String>()
        val serverSocket = LinkedBlockingQueue<WebSocket>()
        MockWebServer().use { server ->
            server.enqueue(
                MockResponse
                    .Builder()
                    .webSocketUpgrade(
                        object : WebSocketListener() {
                            override fun onOpen(
                                webSocket: WebSocket,
                                response: Response,
                            ) {
                                serverSocket += webSocket
                            }

                            override fun onMessage(
                                webSocket: WebSocket,
                                text: String,
                            ) {
                                fromClient += text
                            }
                        },
                    ).build(),
            )
            server.start()
            val received = LinkedBlockingQueue<String>()
            val dropped = CountDownLatch(1)
            val socket =
                OkHttpRealtimeSockets().open(
                    server.url("/realtime/v1/websocket").toString().replaceFirst("http", "ws"),
                    onMessage = { received += it },
                    onFailure = { dropped.countDown() },
                )
            assertTrue(socket.send("""{"event":"phx_join"}"""))
            assertEquals("""{"event":"phx_join"}""", fromClient.poll(5, TimeUnit.SECONDS))
            val peer = serverSocket.poll(5, TimeUnit.SECONDS)!!
            peer.send("""{"event":"phx_reply"}""")
            assertEquals("""{"event":"phx_reply"}""", received.poll(5, TimeUnit.SECONDS))
            peer.close(1000, "bye")
            assertTrue(dropped.await(5, TimeUnit.SECONDS))
            socket.close(1006)
        }
    }
}
