package org.nodescope.android

import java.util.concurrent.TimeUnit.SECONDS
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.WebSocketListener
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Test
import org.nodescope.android.core.network.nodeScopeUserAgent

class NodeScopeHttpTest {
    private val expectedAgent = listOf("NodeScope-Android/${BuildConfig.VERSION_NAME}")

    @Test fun sendsOneVersionedUserAgentAndReplacesExistingValues() {
        MockWebServer().use { server ->
            val client = OkHttpClient.Builder().nodeScopeUserAgent().build()
            server.enqueue(MockResponse())
            server.enqueue(MockResponse())

            val request = Request.Builder().url(server.url("/")).build()
            client.newCall(request).execute().close()
            client.newCall(request.newBuilder()
                .addHeader("user-agent", "old-client")
                .addHeader("User-Agent", "other-client")
                .build()).execute().close()

            repeat(2) {
                val received = checkNotNull(server.takeRequest(5, SECONDS))
                assertEquals(expectedAgent, received.headers.values("User-Agent"))
            }
        }
    }

    @Test fun derivedClientSendsTheSameUserAgentOnWebSocketUpgrade() {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(400))
            val client = OkHttpClient.Builder().nodeScopeUserAgent().build().newBuilder().build()
            val request = Request.Builder().url(server.url("/live")).build()
            val socket = client.newWebSocket(request, object : WebSocketListener() {})
            try {
                val received = checkNotNull(server.takeRequest(5, SECONDS))
                assertEquals("websocket", received.getHeader("Upgrade"))
                assertEquals(expectedAgent, received.headers.values("User-Agent"))
            } finally {
                socket.cancel()
            }
        }
    }
}
