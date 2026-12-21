package local.skylight.bridge

import java.net.InetAddress
import java.net.Socket
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.time.Duration
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BridgeHttpTest {
    private val bridgeHealth = BridgeHealth(true, 42, mapOf("left" to SlotHealth(true, true)), null)
    private val skylight = SkylightReply("velux_status", "skylight", "status", 37, true)
    private val client = HttpClient.newBuilder()
        .version(HttpClient.Version.HTTP_1_1)
        .connectTimeout(Duration.ofSeconds(5))
        .build()

    @Test
    fun routesAuthorizedCommandsAndPreservesDeviceErrors() {
        val calls = CopyOnWriteArrayList<Pair<BoardSlot, String>>()
        BridgeHttp(0, { "test-token" }, { null }, health = { bridgeHealth }) { side, command ->
            calls.add(side to command)
            when (side to command) {
                BoardSlot.RIGHT to "status" -> throw BridgeHttp.Failure(503, "board_unavailable")
                BoardSlot.LEFT to "open" -> throw BridgeHttp.Failure(504, "board_response_timeout")
            }
            skylight
        }.use { server ->
            val port = server.port
            assertEquals(401, request(port, "/left/status", "GET", null).statusCode())
            assertEquals(401, request(port, "/health", "GET", null).statusCode())
            assertEquals(401, request(port, "/right/open", "POST", "Bearer wrong").statusCode())
            assertEquals(405, request(port, "/health", "POST").statusCode())
            val health = request(port, "/health", "GET")
            assertEquals(200, health.statusCode())
            val expectedHealth = """
                {
                    "healthy": true,
                    "uptime_seconds": 42,
                    "slots": {"left": {"assigned": true, "connected": true}},
                    "last_usb_error": null
                }
            """.trimIndent()
            assertEquals(
                Json.parseToJsonElement(expectedHealth),
                Json.parseToJsonElement(health.body())
            )
            assertEquals(405, request(port, "/left/open", "GET").statusCode())
            assertEquals(404, request(port, "/right/position/101", "POST").statusCode())
            assertEquals(404, request(port, "/left/pair", "POST").statusCode())
            assertTrue(calls.isEmpty())

            val left = request(port, "/left/status", "GET")
            assertEquals(200, left.statusCode())
            assertEquals(skylight, Json.decodeFromString<SkylightReply>(left.body()))
            val right = request(port, "/right/status", "GET")
            assertEquals(503, right.statusCode())
            assertEquals(
                BridgeError("board_unavailable"),
                Json.decodeFromString<BridgeError>(right.body())
            )
            val timeout = request(port, "/left/open", "POST")
            assertEquals(504, timeout.statusCode())
            assertEquals(
                BridgeError("board_response_timeout"),
                Json.decodeFromString<BridgeError>(timeout.body())
            )
            assertEquals(200, request(port, "/right/position/100", "POST").statusCode())
            assertEquals(200, request(port, "/left/position/0", "POST").statusCode())
            assertEquals(200, request(port, "/left/stop", "POST").statusCode())
            assertEquals(200, request(port, "/left/close", "POST").statusCode())
            assertEquals(
                listOf(
                    BoardSlot.LEFT to "status",
                    BoardSlot.RIGHT to "status",
                    BoardSlot.LEFT to "open",
                    BoardSlot.RIGHT to "pos 100",
                    BoardSlot.LEFT to "pos 0",
                    BoardSlot.LEFT to "stop",
                    BoardSlot.LEFT to "close"
                ),
                calls
            )
        }
    }

    @Test
    fun sendsOnlyAuthorizedPrinterStatusesToThePrinterBoard() {
        val states = CopyOnWriteArrayList<String>()
        BridgeHttp(
            0,
            { "test-token" },
            { null },
            health = { bridgeHealth },
            sendPrinterStatus = { status ->
                if (status ==
                    PrinterLightStatus.UNKNOWN
                ) {
                    throw BridgeHttp.Failure(504, "board_response_timeout")
                }
                states += status.command
            }
        ) { _, _ ->
            error("Printer status must not use the skylight command handler")
        }.use { server ->
            val port = server.port
            assertEquals(401, request(port, "/printer/status/idle", "POST", null).statusCode())
            assertEquals(405, request(port, "/printer/status/active", "GET").statusCode())
            assertEquals(404, request(port, "/printer/status/running", "POST").statusCode())
            assertEquals(404, request(port, "/printer/open", "POST").statusCode())
            assertTrue(states.isEmpty())

            for (state in listOf("idle", "active", "paused", "finished", "error")) {
                val response = request(port, "/printer/status/$state", "POST")
                assertEquals(204, response.statusCode())
                assertEquals("", response.body())
            }
            assertEquals(listOf("I", "A", "P", "F", "E"), states)
            assertEquals("U", PrinterLightStatus.UNKNOWN.command)
            val timeout = request(port, "/printer/status/unknown", "POST")
            assertEquals(504, timeout.statusCode())
            assertEquals(
                BridgeError("board_response_timeout"),
                Json.decodeFromString<BridgeError>(timeout.body())
            )
        }
    }

    @Test
    fun keepsHealthResponsiveWhileABoardIsBusyAndInterruptsTheCommandOnClose() {
        val commandStarted = CountDownLatch(1)
        val commandInterrupted = CountDownLatch(1)
        val boardReply = CountDownLatch(1)

        BridgeHttp(0, { "test-token" }, { null }, health = { bridgeHealth }) { _, _ ->
            commandStarted.countDown()
            try {
                boardReply.await(15, TimeUnit.SECONDS)
            } catch (_: InterruptedException) {
                commandInterrupted.countDown()
            }
            skylight
        }.use { server ->
            Socket("127.0.0.1", server.port).use { client ->
                client.soTimeout = 5_000
                client.getOutputStream().write(
                    (
                        "POST /left/open HTTP/1.1\r\n" +
                            "Host: localhost\r\nAuthorization: Bearer test-token\r\n\r\n"
                        )
                        .toByteArray(Charsets.US_ASCII)
                )
                assertTrue(
                    "The worker should reach the board",
                    commandStarted.await(5, TimeUnit.SECONDS)
                )
                assertEquals(200, request(server.port, "/health", "GET").statusCode())

                server.close()

                assertTrue(
                    "Closing the bridge should interrupt the board call",
                    commandInterrupted.await(5, TimeUnit.SECONDS)
                )
                assertEquals(-1, client.getInputStream().read())
            }
        }
    }

    @Test
    fun restrictsCommandsToTheSocketPeerAndAppliesAccessChangesDuringRuntime() {
        val allowedPeer = AtomicReference<InetAddress?>()
        val token = AtomicReference("test-token")
        val calls = CopyOnWriteArrayList<String>()
        BridgeHttp(0, token::get, allowedPeer::get, health = { bridgeHealth }) { _, command ->
            calls += command
            skylight
        }.use { server ->
            val port = server.port
            val otherPeer = InetAddress.getByAddress(byteArrayOf(127, 0, 0, 2))
            allowedPeer.set(otherPeer)
            assertEquals(
                403,
                request(port, "/left/open", "POST", forwardedFor = "127.0.0.2").statusCode()
            )
            assertEquals(403, request(port, "/health", "GET").statusCode())
            assertTrue(calls.isEmpty())

            allowedPeer.set(InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)))
            assertEquals(401, request(port, "/left/open", "POST", null).statusCode())
            assertEquals(200, request(port, "/left/open", "POST").statusCode())

            token.set("rotated-token")
            assertEquals(401, request(port, "/right/close", "POST").statusCode())
            assertEquals(
                200,
                request(port, "/right/close", "POST", "Bearer rotated-token").statusCode()
            )
            assertEquals(listOf("open", "close"), calls)

            allowedPeer.set(null)
            assertEquals(200, request(port, "/health", "GET", "Bearer rotated-token").statusCode())
        }
    }

    private fun request(
        port: Int,
        path: String,
        method: String,
        authorization: String? = "Bearer test-token",
        forwardedFor: String? = null
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:$port$path"))
            .timeout(Duration.ofSeconds(5))
            .method(method, HttpRequest.BodyPublishers.noBody())
        if (authorization != null) request.header("Authorization", authorization)
        if (forwardedFor != null) request.header("X-Forwarded-For", forwardedFor)
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString())
    }
}
