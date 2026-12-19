package local.skylight.bridge

import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.concurrent.CopyOnWriteArrayList
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeHttpTest {
    @Test
    fun routesAuthorizedCommandsAndPreservesDeviceErrors() {
        val calls = CopyOnWriteArrayList<Pair<Side, String>>()
        BridgeHttp(0, "test-token", health = { """{"healthy":true}""" }) { side, command ->
            calls.add(side to command)
            if (side == Side.RIGHT && command == "status") {
                throw BridgeHttp.Failure(503, "board_unavailable")
            }
            "{\"position\":37}\n"
        }.use { server ->
            val client = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).build()
            fun request(
                path: String,
                method: String,
                authorized: Boolean = true
            ): HttpResponse<String> {
                val request = HttpRequest.newBuilder(
                    URI.create("http://127.0.0.1:${server.port}$path")
                )
                    .method(method, HttpRequest.BodyPublishers.noBody())
                if (authorized) request.header("Authorization", "Bearer test-token")
                return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
            }

            assertEquals(401, request("/left/status", "GET", authorized = false).statusCode())
            assertEquals(401, request("/health", "GET", authorized = false).statusCode())
            assertEquals(405, request("/health", "POST").statusCode())
            val health = request("/health", "GET")
            assertEquals(200, health.statusCode())
            assertEquals("""{"healthy":true}""", health.body())
            assertEquals(405, request("/left/open", "GET").statusCode())
            assertEquals(404, request("/right/position/101", "POST").statusCode())
            assertEquals(404, request("/left/pair", "POST").statusCode())
            assertTrue(calls.isEmpty())

            val left = request("/left/status", "GET")
            assertEquals(200, left.statusCode())
            assertTrue(left.body().contains("\"position\":37"))
            val right = request("/right/status", "GET")
            assertEquals(503, right.statusCode())
            assertTrue(right.body().contains("board_unavailable"))
            assertEquals(200, request("/right/position/100", "POST").statusCode())
            assertEquals(200, request("/left/close", "POST").statusCode())
            assertEquals(
                listOf(
                    Side.LEFT to "status",
                    Side.RIGHT to "status",
                    Side.RIGHT to "pos 100",
                    Side.LEFT to "close"
                ),
                calls
            )
        }
    }
}
