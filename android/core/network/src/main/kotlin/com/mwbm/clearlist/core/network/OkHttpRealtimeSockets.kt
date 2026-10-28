package com.mwbm.clearlist.core.network

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener

/** [RealtimeSocketFactory] over OkHttp's WebSocket. The client runs its own heartbeat, so OkHttp's pings stay off. */
public class OkHttpRealtimeSockets(
    private val client: OkHttpClient = OkHttpClient(),
) : RealtimeSocketFactory {
    override fun open(
        url: String,
        onMessage: (String) -> Unit,
        onFailure: () -> Unit,
    ): RealtimeSocket {
        val listener =
            object : WebSocketListener() {
                override fun onMessage(
                    webSocket: WebSocket,
                    text: String,
                ) {
                    onMessage(text)
                }

                override fun onFailure(
                    webSocket: WebSocket,
                    t: Throwable,
                    response: Response?,
                ) {
                    onFailure()
                }

                // A server-initiated close arrives here first; onClosed follows only after our reply.
                override fun onClosing(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    webSocket.close(1000, null)
                    onFailure()
                }

                override fun onClosed(
                    webSocket: WebSocket,
                    code: Int,
                    reason: String,
                ) {
                    onFailure()
                }
            }
        val socket = client.newWebSocket(Request.Builder().url(url).build(), listener)
        return object : RealtimeSocket {
            override fun send(text: String): Boolean = socket.send(text)

            override fun close(code: Int) {
                // 1006 can't be sent on the wire; an abnormal drop is closed as "going away".
                if (!socket.close(if (code == 1006) 1001 else code, null)) socket.cancel()
            }
        }
    }
}
