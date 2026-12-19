package local.skylight.bridge

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.serialization.json.Json

internal class BridgeHttp(
    port: Int,
    token: String,
    private val health: () -> BridgeHealth,
    private val send: (Side, String) -> SkylightReply
) : Closeable {
    class Failure(val status: Int, val code: String) : Exception()

    private val authorization = "Bearer $token".toByteArray(Charsets.US_ASCII)
    private val listener = ServerSocket()
    private val clients = mutableSetOf<Socket>()
    private val workers = ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(4))
    private var closed = false

    val port: Int get() = listener.localPort

    init {
        try {
            listener.reuseAddress = true
            listener.bind(InetSocketAddress(port), 8)
            Thread(::accept, "skylight-listener").start()
        } catch (failure: IOException) {
            close()
            throw failure
        }
    }

    private fun accept() {
        try {
            while (!listener.isClosed) {
                val socket = listener.accept()
                synchronized(clients) {
                    if (closed) {
                        socket.close()
                        return
                    }
                    clients += socket
                    try {
                        workers.execute { handle(socket) }
                    } catch (_: RejectedExecutionException) {
                        clients -= socket
                        socket.close()
                    }
                }
            }
        } catch (_: IOException) {
            close()
        }
    }

    private fun handle(socket: Socket) {
        try {
            socket.use {
                socket.soTimeout = INPUT_TIMEOUT_MS
                val headers = readHeaders(socket.getInputStream()).split("\r\n")
                val request = headers.first().split(' ')
                if (request.size != 3 || request[2] !in HTTP_VERSIONS) {
                    reply(socket, 400, "invalid_request")
                    return
                }
                val credential = headers.drop(1).firstOrNull {
                    it.substringBefore(':').equals("Authorization", ignoreCase = true)
                }?.substringAfter(':')?.trim().orEmpty()
                if (!MessageDigest.isEqual(
                        authorization,
                        credential.toByteArray(Charsets.US_ASCII)
                    )
                ) {
                    reply(socket, 401, "unauthorized")
                    return
                }
                if (request[1] == "/health") {
                    if (request[0] == "GET") {
                        respond(socket, 200, Json.encodeToString(health()))
                    } else {
                        reply(socket, 405, "method_not_allowed")
                    }
                    return
                }
                val route = ROUTE.matchEntire(request[1])
                if (route == null) {
                    reply(socket, 404, "unknown_endpoint")
                    return
                }
                val side = if (route.groupValues[1] == "left") Side.LEFT else Side.RIGHT
                val action = route.groupValues[2]
                val method = if (action == "status") "GET" else "POST"
                if (request[0] != method) {
                    reply(socket, 405, "method_not_allowed")
                    return
                }
                val position = route.groups[3]?.value
                try {
                    val response = send(side, position?.let { "pos $it" } ?: action)
                    respond(socket, 200, Json.encodeToString(response) + "\n")
                } catch (failure: Failure) {
                    reply(socket, failure.status, failure.code)
                }
            }
        } catch (_: IOException) {
            // A closed or timed-out client has no response channel.
        } finally {
            synchronized(clients) { clients -= socket }
        }
    }

    override fun close() {
        synchronized(clients) {
            if (closed) return
            closed = true
            closeQuietly(listener)
            clients.forEach(::closeQuietly)
            clients.clear()
            workers.shutdownNow()
        }
    }

    private fun closeQuietly(connection: Closeable) {
        try {
            connection.close()
        } catch (_: IOException) {
            // The connection is already being discarded.
        }
    }

    private fun readHeaders(stream: InputStream): String {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(INPUT_TIMEOUT_MS.toLong())
        val bytes = ByteArrayOutputStream(128)
        var previous = 0
        while (bytes.size() < 4096 && System.nanoTime() < deadline) {
            val value = stream.read()
            if (value < 0) break
            bytes.write(value)
            previous = (previous shl 8) or value
            if (previous == 0x0d0a0d0a) return bytes.toString(Charsets.US_ASCII.name())
        }
        throw IOException("Incomplete request")
    }

    private fun reply(socket: Socket, status: Int, code: String) {
        respond(socket, status, Json.encodeToString(BridgeError(code)) + "\n")
    }

    private fun respond(socket: Socket, status: Int, json: String) {
        val reason = when (status) {
            200 -> "OK"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            504 -> "Gateway Timeout"
            else -> "Error"
        }
        val body = json.toByteArray(Charsets.UTF_8)
        val header = "HTTP/1.1 $status $reason\r\nContent-Type: application/json\r\n" +
            "Content-Length: ${body.size}\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    companion object {
        private const val INPUT_TIMEOUT_MS = 2500
        private val HTTP_VERSIONS = setOf("HTTP/1.0", "HTTP/1.1")
        private val ROUTE =
            Regex("^/(left|right)/(status|open|stop|close|position/(100|[1-9]?[0-9]))$")
    }
}
