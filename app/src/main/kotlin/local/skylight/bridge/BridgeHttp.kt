package local.skylight.bridge

import java.io.ByteArrayOutputStream
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import javax.net.ServerSocketFactory
import javax.net.ssl.SSLServerSocket
import kotlinx.serialization.json.Json

internal class BridgeHttp(
    port: Int,
    private val token: () -> String,
    private val trustedClient: () -> InetAddress?,
    private val health: () -> BridgeHealth,
    socketFactory: ServerSocketFactory = ServerSocketFactory.getDefault(),
    private val sendPrinterStatus: (
        PrinterLightStatus
    ) -> Unit = { throw Failure(503, "board_unavailable") },
    private val send: (BoardSlot, String) -> SkylightReply
) : Closeable {
    class Failure(val status: Int, val code: String) : Exception()

    private val listener = socketFactory.createServerSocket()
    private val clients = mutableSetOf<Socket>()
    private val workers = ThreadPoolExecutor(4, 4, 0, TimeUnit.SECONDS, ArrayBlockingQueue(4))
    private var closed = false

    val port: Int get() = listener.localPort

    init {
        try {
            if (listener is SSLServerSocket) {
                listener.enabledProtocols = listener.supportedProtocols
                    .filter { it == "TLSv1.2" || it == "TLSv1.3" }.toTypedArray()
            }
            listener.reuseAddress = true
            listener.bind(InetSocketAddress(port), 8)
            Thread(::accept, "skylight-listener").start()
        } catch (failure: Exception) {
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
                val headers = readHeaders(
                    socket.getInputStream()
                ).splitToSequence("\r\n").iterator()
                val allowedPeer = trustedClient()
                if (allowedPeer != null && socket.inetAddress != allowedPeer) {
                    reply(socket, 403, "forbidden")
                    return
                }
                val request = headers.next().split(' ', limit = 4)
                if (request.size != 3 || request[2] !in HTTP_VERSIONS) {
                    reply(socket, 400, "invalid_request")
                    return
                }
                val credential = headers.asSequence().firstOrNull {
                    it.substringBefore(':').equals("Authorization", ignoreCase = true)
                }?.substringAfter(':')?.trim().orEmpty()
                if (!MessageDigest.isEqual(
                        "Bearer ${token()}".toByteArray(Charsets.US_ASCII),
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
                val path = request[1]
                if (path.startsWith(PRINTER_STATUS_PATH)) {
                    handlePrinterStatus(socket, request[0], path.removePrefix(PRINTER_STATUS_PATH))
                    return
                }
                val route = ROUTE.matchEntire(path)
                if (route == null) {
                    reply(socket, 404, "unknown_endpoint")
                    return
                }
                val (sideName, action, position) = route.destructured
                val side = if (sideName == "left") BoardSlot.LEFT else BoardSlot.RIGHT
                val method = if (action == "status") "GET" else "POST"
                if (request[0] != method) {
                    reply(socket, 405, "method_not_allowed")
                    return
                }
                val command = if (position.isEmpty()) action else "pos $position"
                try {
                    val response = send(side, command)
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

    private fun handlePrinterStatus(socket: Socket, method: String, route: String) {
        val status = PrinterLightStatus.entries.find { it.route == route }
        if (status == null) {
            reply(socket, 404, "unknown_endpoint")
        } else if (method != "POST") {
            reply(socket, 405, "method_not_allowed")
        } else {
            try {
                sendPrinterStatus(status)
                respond(socket, 204, "")
            } catch (failure: Failure) {
                reply(socket, failure.status, failure.code)
            }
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
            204 -> "No Content"
            400 -> "Bad Request"
            401 -> "Unauthorized"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            502 -> "Bad Gateway"
            503 -> "Service Unavailable"
            504 -> "Gateway Timeout"
            else -> "Error"
        }
        val body = json.toByteArray(Charsets.UTF_8)
        val contentHeaders = if (status == 204) {
            ""
        } else {
            "Content-Type: application/json\r\nContent-Length: ${body.size}\r\n"
        }
        val header = "HTTP/1.1 $status $reason\r\n$contentHeaders" +
            "Cache-Control: no-store\r\nConnection: close\r\n\r\n"
        socket.getOutputStream().apply {
            write(header.toByteArray(Charsets.US_ASCII))
            write(body)
            flush()
        }
    }

    companion object {
        private const val INPUT_TIMEOUT_MS = 2500
        private const val PRINTER_STATUS_PATH = "/printer/status/"
        private val HTTP_VERSIONS = setOf("HTTP/1.0", "HTTP/1.1")
        private val ROUTE =
            Regex("^/(left|right)/(status|open|stop|close|position/(100|[1-9]?[0-9]))$")
    }
}
