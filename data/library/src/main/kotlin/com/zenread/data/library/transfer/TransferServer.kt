package com.zenread.data.library.transfer

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class TransferStatus {
    RECEIVING, IMPORTING, IMPORTED, DUPLICATE, UNSUPPORTED, TOO_LARGE,

    /** Not enough free storage on the phone for the file. */
    NO_SPACE,

    /** The connection dropped or stalled before the whole file arrived. */
    INTERRUPTED,

    /** The importer could not read the book; see [TransferItem.message]. */
    FAILED,
    ;

    val finished: Boolean get() = this != RECEIVING && this != IMPORTING

    /** Value of `status` in the upload's JSON response. */
    val wireName: String get() = name.lowercase()
}

/** One file sent from the page, as the phone lists it. Updated in place by [id]. */
data class TransferItem(
    val id: Long,
    val name: String,
    val size: Long,
    val received: Long,
    val status: TransferStatus,
    /** Why it failed; never contains file contents. */
    val message: String? = null,
)

/** Final outcome of handing a received file to the importer. */
data class UploadResult(val status: TransferStatus, val message: String? = null)

/**
 * A fully received upload in its own temporary directory. The [UploadHandler] owns it from
 * then on and must call [discard] when done with the file, even when the import fails.
 */
class ReceivedFile(val name: String, val file: File) {
    fun discard() {
        file.parentFile?.deleteRecursively()
    }
}

fun interface UploadHandler {
    suspend fun import(received: ReceivedFile): UploadResult
}

/**
 * The Wi-Fi transfer web server: a deliberately small HTTP/1.1 server on a plain [ServerSocket].
 *
 * - `GET /<token>/` serves [page]; `GET /<token>` redirects there.
 * - `PUT /<token>/upload` with the raw file as the body and its name, percent-encoded, in the
 *   `X-File-Name` header. The body is streamed to a temporary file (never held in memory),
 *   then handed to [handler]; the response is JSON `{"name","status","message"}`.
 * - Everything else is 404. Requests without the right [token] are answered only after
 *   [wrongTokenDelayMs], so with at most [maxConnections] connections guessing stays slow.
 *
 * Every response closes the connection. The server listens on [bindAddress] only.
 */
class TransferServer(
    private val bindAddress: InetAddress,
    private val token: String,
    private val page: ByteArray,
    private val tempDir: File,
    private val handler: UploadHandler,
    /** Bytes the app may still write to storage (on Android, what the system can free up counts too). */
    private val freeBytes: () -> Long,
    private val onItem: (TransferItem) -> Unit = {},
    private val maxFileBytes: Long = TransferRules.MAX_FILE_BYTES,
    private val maxConnections: Int = 8,
    private val headDeadlineMs: Long = 20_000,
    private val readTimeoutMs: Int = 60_000,
    private val wrongTokenDelayMs: Long = 200,
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val clients = ConcurrentHashMap.newKeySet<Socket>()
    private val connections = AtomicInteger()
    private val uploads = AtomicInteger()
    private val ids = AtomicLong()
    private var serverSocket: ServerSocket? = null

    /** Port the server listens on, once [start] returned. */
    var port: Int = -1
        private set

    /** Uploads being received or imported right now. */
    val activeUploads: Int get() = uploads.get()

    private val hostLiteral: String
        get() = bindAddress.hostAddress.let { if (bindAddress is Inet6Address) "[$it]" else it }

    /** `http://<address>:<port>/<token>/`, the address to type on the computer. */
    val url: String get() = "http://$hostLiteral:$port/$token/"

    /**
     * Binds to the first free port of [ports] (0 picks any free port) and starts accepting.
     * @throws IOException if none can be bound.
     */
    fun start(ports: List<Int> = DEFAULT_PORTS) {
        check(serverSocket == null) { "Already started" }
        var last: IOException? = null
        for (candidate in ports) {
            val socket = ServerSocket()
            try {
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(bindAddress, candidate), BACKLOG)
                serverSocket = socket
                port = socket.localPort
                break
            } catch (e: IOException) {
                socket.close()
                last = e
            }
        }
        val server = serverSocket ?: throw last ?: IOException("No port to bind")
        tempDir.mkdirs()
        scope.launch { acceptLoop(server) }
    }

    /** Stops listening and drops every open connection. Uploads in progress fail. */
    fun stop() {
        runCatching { serverSocket?.close() }
        clients.forEach { runCatching { it.close() } }
        scope.cancel()
    }

    private suspend fun acceptLoop(server: ServerSocket) {
        while (scope.isActive) {
            val socket = try {
                server.accept()
            } catch (_: IOException) {
                break // closed by stop()
            }
            scope.launch { serve(socket) }
        }
    }

    private suspend fun serve(socket: Socket) {
        clients += socket
        val busy = connections.incrementAndGet() > maxConnections
        try {
            socket.soTimeout = readTimeoutMs
            val input = BufferedInputStream(socket.getInputStream())
            val output = BufferedOutputStream(socket.getOutputStream())
            if (busy) {
                HttpResponses.text(output, 503, "Busy")
                return
            }
            // A slow client cannot hold a connection slot forever while sending the head.
            val watchdog = scope.launch {
                delay(headDeadlineMs)
                runCatching { socket.close() }
            }
            val request = try {
                HttpRequestParser.parse(input)
            } catch (e: HttpException) {
                HttpResponses.text(output, e.status, e.message.orEmpty())
                return
            } finally {
                watchdog.cancel()
            }
            route(request, input, output)
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            // Timeouts, resets and closed sockets: nothing to answer.
        } catch (_: RuntimeException) {
            // Never let one bad request take the server down.
        } finally {
            connections.decrementAndGet()
            clients -= socket
            runCatching { socket.close() }
        }
    }

    private suspend fun route(request: HttpRequest, input: InputStream, output: OutputStream) {
        val host = "$hostLiteral:$port"
        // DNS rebinding: a page on another site that resolves its own name to this address
        // still sends its own Host header.
        if (request.header("host") != host) {
            HttpResponses.text(output, 421, "Wrong host")
            return
        }
        // Cross-site requests from other pages in the same browser.
        request.header("origin")?.let { origin ->
            if (origin != "http://$host") {
                HttpResponses.text(output, 403, "Forbidden")
                return
            }
        }
        if (request.path == "/") {
            HttpResponses.text(output, 404, NOT_FOUND_HINT)
            return
        }
        val (candidate, rest) = TransferRules.splitPath(request.path) ?: ("" to "")
        if (!TransferRules.tokenMatches(token, candidate)) {
            delay(wrongTokenDelayMs)
            HttpResponses.text(output, 404, NOT_FOUND_HINT)
            return
        }
        val get = request.method == "GET" || request.method == "HEAD"
        when {
            rest == "" && get ->
                HttpResponses.write(output, 301, "text/plain", ByteArray(0), mapOf("Location" to "/$token/"))
            rest == "/" && get ->
                HttpResponses.write(output, 200, "text/html; charset=utf-8", page, headOnly = request.method == "HEAD")
            rest == "/upload" && request.method == "PUT" -> upload(request, input, output)
            rest == "" || rest == "/" || rest == "/upload" -> HttpResponses.text(output, 405, "Method not allowed")
            else -> HttpResponses.text(output, 404, "Not found")
        }
    }

    private suspend fun upload(request: HttpRequest, input: InputStream, output: OutputStream) {
        if (request.header("transfer-encoding") != null) {
            HttpResponses.text(output, 501, "Chunked uploads are not supported")
            return
        }
        val name = request.header("x-file-name")?.let(::decodeComponent)?.let(TransferRules::sanitizeFileName)
        if (name == null) {
            HttpResponses.text(output, 400, "Missing X-File-Name")
            return
        }
        val length = when (val declared = request.contentLength) {
            null -> {
                HttpResponses.text(output, 411, "Length required")
                return
            }
            -1L -> {
                HttpResponses.text(output, 400, "Bad Content-Length")
                return
            }
            else -> declared
        }

        val id = ids.incrementAndGet()
        val expectContinue = request.header("expect")?.equals("100-continue", ignoreCase = true) == true
        fun reject(httpStatus: Int, result: UploadResult) {
            onItem(TransferItem(id, name, length, 0, result.status, result.message))
            // Closing with unread body bytes makes TCP reset the connection, and the browser may
            // then report a network error instead of this answer. Small bodies are read away first.
            if (!expectContinue && length <= DRAIN_LIMIT) {
                runCatching { copyExactly(input, DiscardOutputStream, length) }
            }
            HttpResponses.json(output, httpStatus, resultJson(name, result))
        }
        when {
            !TransferRules.isSupported(name) -> return reject(415, UploadResult(TransferStatus.UNSUPPORTED))
            length > maxFileBytes -> return reject(413, UploadResult(TransferStatus.TOO_LARGE))
            length == 0L -> return reject(400, UploadResult(TransferStatus.FAILED, "Empty file"))
            // Room for the upload plus the copy the importer makes.
            freeBytes() < length * 2 + SPACE_RESERVE ->
                return reject(507, UploadResult(TransferStatus.NO_SPACE))
        }

        if (expectContinue) {
            output.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.ISO_8859_1))
            output.flush()
        }

        uploads.incrementAndGet()
        try {
            onItem(TransferItem(id, name, length, 0, TransferStatus.RECEIVING))
            val dir = File(tempDir, "u-" + UUID.randomUUID()).apply { mkdirs() }
            val file = File(dir, name)
            try {
                file.outputStream().use { out -> receive(input, out, length) { received ->
                    onItem(TransferItem(id, name, length, received, TransferStatus.RECEIVING))
                } }
            } catch (_: IOException) {
                dir.deleteRecursively()
                onItem(TransferItem(id, name, length, 0, TransferStatus.INTERRUPTED))
                return
            } catch (e: Throwable) {
                dir.deleteRecursively()
                throw e
            }

            onItem(TransferItem(id, name, length, length, TransferStatus.IMPORTING))
            val result = try {
                handler.import(ReceivedFile(name, file))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                UploadResult(TransferStatus.FAILED, e.message ?: e.javaClass.simpleName)
            }
            onItem(TransferItem(id, name, length, length, result.status, result.message))
            HttpResponses.json(output, 200, resultJson(name, result))
        } finally {
            uploads.decrementAndGet()
        }
    }

    /** Streams the body to [out], reporting progress at most every [PROGRESS_INTERVAL_MS]. */
    private fun receive(input: InputStream, out: OutputStream, length: Long, progress: (Long) -> Unit) {
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        var reported = System.nanoTime()
        while (done < length) {
            val chunk = minOf(length - done, PROGRESS_CHUNK)
            copyExactly(input, out, chunk, buffer)
            done += chunk
            val now = System.nanoTime()
            if (now - reported > PROGRESS_INTERVAL_MS * 1_000_000) {
                reported = now
                progress(done)
            }
        }
        if (done != length) throw EOFException()
    }

    private fun resultJson(name: String, result: UploadResult): String = buildString {
        append("{\"name\":").append(jsonString(name))
        append(",\"status\":").append(jsonString(result.status.wireName))
        result.message?.let { append(",\"message\":").append(jsonString(it)) }
        append('}')
    }

    private object DiscardOutputStream : OutputStream() {
        override fun write(b: Int) = Unit
        override fun write(b: ByteArray, off: Int, len: Int) = Unit
    }

    companion object {
        /** 8123 first, so the address is usually the same; any free port as a last resort. */
        val DEFAULT_PORTS = (8123..8130).toList() + 0
        private const val BACKLOG = 16
        private const val SPACE_RESERVE = 50L * 1024 * 1024
        private const val PROGRESS_CHUNK = 256L * 1024
        private const val DRAIN_LIMIT = 4L * 1024 * 1024
        private const val PROGRESS_INTERVAL_MS = 300L
        private const val NOT_FOUND_HINT =
            "Not found. Open the full address shown on the phone.\n未找到页面，请输入手机上显示的完整地址。\n"
    }
}
