/*
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

@file:OptIn(ExperimentalForeignApi::class)

package com.metrolist.shared.remoteapi

import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.cinterop.ByteVar
import kotlinx.cinterop.CPointer
import kotlinx.cinterop.CPointerVar
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.alloc
import kotlinx.cinterop.allocArray
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.pointed
import kotlinx.cinterop.ptr
import kotlinx.cinterop.toKString
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.value
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Network.NW_PARAMETERS_DEFAULT_CONFIGURATION
import platform.Network.NW_PARAMETERS_DISABLE_PROTOCOL
import platform.Network.nw_connection_cancel
import platform.Network.nw_connection_copy_endpoint
import platform.Network.nw_connection_receive
import platform.Network.nw_connection_send
import platform.Network.nw_connection_set_queue
import platform.Network.nw_connection_start
import platform.Network.nw_connection_t
import platform.Network.nw_content_context_create
import platform.Network.nw_endpoint_copy_address_string
import platform.Network.nw_listener_cancel
import platform.Network.nw_listener_create_with_port
import platform.Network.nw_listener_get_port
import platform.Network.nw_listener_set_new_connection_handler
import platform.Network.nw_listener_set_queue
import platform.Network.nw_listener_set_state_changed_handler
import platform.Network.nw_listener_start
import platform.Network.nw_listener_state_failed
import platform.Network.nw_listener_state_ready
import platform.Network.nw_listener_t
import platform.Network.nw_parameters_create_secure_tcp
import platform.darwin.DISPATCH_TIME_NOW
import platform.darwin.dispatch_data_apply
import platform.darwin.dispatch_data_create
import platform.darwin.dispatch_data_get_size
import platform.darwin.dispatch_data_t
import platform.darwin.dispatch_queue_create
import platform.darwin.dispatch_semaphore_create
import platform.darwin.dispatch_semaphore_signal
import platform.darwin.dispatch_semaphore_wait
import platform.darwin.dispatch_time
import platform.darwin.freeifaddrs
import platform.darwin.getifaddrs
import platform.darwin.ifaddrs
import platform.posix.AF_INET
import platform.posix.IFF_LOOPBACK
import platform.posix.IFF_UP
import platform.posix.NI_MAXHOST
import platform.posix.NI_NUMERICHOST
import platform.posix.free
import platform.posix.getnameinfo
import platform.posix.memcpy
import platform.posix.sockaddr
import kotlin.concurrent.Volatile
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

actual val remoteApiSupported: Boolean = true

actual class RemoteApiServer {
    private val lock = SynchronizedObject()
    private var listener: nw_listener_t = null
    private var serverScope: CoroutineScope? = null
    private val connections = mutableListOf<nw_connection_t>()

    @Volatile
    private var generation = 0L

    @Suppress("UNUSED_PARAMETER")
    actual fun start(
        port: Int,
        allowNetwork: Boolean,
        onFailure: (Throwable) -> Unit,
        handler: suspend (ApiRequest) -> ApiResponse,
    ): Int {
        stop()
        val currentGeneration = synchronized(lock) { ++generation }
        val queue = dispatch_queue_create("com.metrolist.remoteapi.server", null)
        val readySignal = dispatch_semaphore_create(0L)
        var boundPort = 0
        var startupError: Throwable? = null
        var startupDone = false
        val scope =
            CoroutineScope(
                SupervisorJob() +
                    Dispatchers.Default +
                    CoroutineExceptionHandler { _, error ->
                        if (generation == currentGeneration) onFailure(error)
                    },
            )
        // NWListener binds every interface; RemoteApiService still refuses non-loopback requests unless allowNetwork is on.
        val params = nw_parameters_create_secure_tcp(NW_PARAMETERS_DISABLE_PROTOCOL, NW_PARAMETERS_DEFAULT_CONFIGURATION)
        val createdListener =
            nw_listener_create_with_port(port.toString(), params) ?: run {
                scope.cancel()
                throw IllegalStateException("Unable to create the Remote API listener.")
            }

        nw_listener_set_queue(createdListener, queue)
        nw_listener_set_state_changed_handler(createdListener) { state, _ ->
            if (state == nw_listener_state_ready) {
                synchronized(lock) {
                    if (startupError == null) boundPort = nw_listener_get_port(createdListener).toInt()
                }
                dispatch_semaphore_signal(readySignal)
            }
            if (state == nw_listener_state_failed) {
                val failure = IllegalStateException("Remote API listener failed.")
                val reportFailure =
                    synchronized(lock) {
                        startupError = failure
                        boundPort = 0
                        startupDone && generation == currentGeneration
                    }
                dispatch_semaphore_signal(readySignal)
                if (reportFailure) onFailure(failure)
            }
        }
        nw_listener_set_new_connection_handler(createdListener) { connection ->
            if (connection == null) return@nw_listener_set_new_connection_handler
            val accepted =
                synchronized(lock) {
                    if (generation != currentGeneration) {
                        false
                    } else {
                        connections.add(connection)
                        true
                    }
                }
            if (!accepted) {
                nw_connection_cancel(connection)
                return@nw_listener_set_new_connection_handler
            }
            nw_connection_set_queue(connection, queue)
            nw_connection_start(connection)
            scope.launch {
                try {
                    handleRemoteApiConnection(connection, handler)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Throwable) {
                    // A peer can disconnect at any point; there is no request left to answer.
                } finally {
                    synchronized(lock) { connections.remove(connection) }
                    nw_connection_cancel(connection)
                }
            }
        }

        nw_listener_start(createdListener)
        val ready = dispatch_semaphore_wait(readySignal, dispatch_time(DISPATCH_TIME_NOW, LISTENER_START_TIMEOUT_NANOS)) == 0L
        val startPort =
            synchronized(lock) {
                if (startupError == null && ready && boundPort != 0 && generation == currentGeneration) {
                    listener = createdListener
                    serverScope = scope
                    startupDone = true
                    boundPort
                } else {
                    0
                }
            }
        if (startPort != 0) return startPort
        val (cancelled, failure) =
            synchronized(lock) {
                val wasCurrent = generation == currentGeneration
                if (wasCurrent) generation++
                !wasCurrent to startupError
            }
        nw_listener_cancel(createdListener)
        scope.cancel()
        failure?.let { throw it }
        if (cancelled) throw IllegalStateException("Server start was cancelled.")
        throw IllegalStateException("Remote API listener did not become ready.")
    }

    actual fun stop() {
        val (stoppingListener, stoppingScope, stoppingConnections) =
            synchronized(lock) {
                generation++
                val snapshot = Triple(listener, serverScope, connections.toList())
                listener = null
                serverScope = null
                connections.clear()
                snapshot
            }
        stoppingListener?.let { nw_listener_cancel(it) }
        stoppingConnections.forEach { nw_connection_cancel(it) }
        stoppingScope?.cancel()
    }
}

private const val READ_CHUNK_BYTES = 65_536
private const val MAX_REQUEST_HEAD_BYTES = 32 * 1024
private const val MAX_CHUNK_LINE_BYTES = 8 * 1024
private const val LISTENER_START_TIMEOUT_NANOS = 5_000_000_000L
private const val CR_BYTE: Byte = 13
private const val LF_BYTE: Byte = 10

private class HttpError(
    val status: Int,
    message: String,
) : Exception(message)

private fun HttpError.toResponse(): ApiResponse = ApiResponse(status, errorJson(message ?: "Bad request.", null).toString())

private suspend fun handleRemoteApiConnection(
    connection: nw_connection_t,
    handler: suspend (ApiRequest) -> ApiResponse,
) {
    val head =
        try {
            readRequestHead(connection) ?: return
        } catch (error: HttpError) {
            sendHttpResponse(connection, error.toResponse())
            return
        }
    val request =
        try {
            buildApiRequest(connection, head)
        } catch (error: HttpError) {
            sendHttpResponse(connection, error.toResponse())
            return
        }
    val response =
        try {
            handler(request)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: HttpError) {
            error.toResponse()
        } catch (_: Throwable) {
            ApiResponse(500, errorJson(API_INTERNAL_ERROR_MESSAGE, null).toString())
        }
    sendHttpResponse(connection, response)
}

private class RequestHead(
    val bytes: ByteArray,
    val bodyPrefix: ByteArray,
)

private suspend fun readRequestHead(connection: nw_connection_t): RequestHead? {
    val buffer = ByteAccumulator()
    while (true) {
        val headerEnd = buffer.indexOfHeaderEnd()
        if (headerEnd >= 0) {
            if (headerEnd > MAX_REQUEST_HEAD_BYTES) throw HttpError(431, "Request headers too large.")
            return RequestHead(
                bytes = buffer.copyRange(0, headerEnd - 4),
                bodyPrefix = buffer.copyRange(headerEnd, buffer.size),
            )
        }
        if (buffer.size > MAX_REQUEST_HEAD_BYTES) throw HttpError(431, "Request headers too large.")
        val chunk =
            readConnectionChunk(connection) ?: run {
                if (buffer.size == 0) return null
                throw HttpError(400, "Malformed request.")
            }
        buffer.append(chunk)
    }
}

private class ParsedRequestHead(
    val method: String,
    val target: String,
    val headers: List<Pair<String, String>>,
)

private fun buildApiRequest(
    connection: nw_connection_t,
    head: RequestHead,
): ApiRequest {
    val parsed = parseRequestHead(head.bytes)
    val headers = parsed.headers
    val expectContinue = headers.any { (name, value) -> name == "expect" && value.trim().equals("100-continue", ignoreCase = true) }
    val transferEncodings =
        headers
            .filter { it.first == "transfer-encoding" }
            .flatMap { it.second.split(',') }
            .map { it.trim().lowercase() }
            .filter { it.isNotEmpty() }
    val bodyReader: BodyReader =
        if (transferEncodings.isNotEmpty()) {
            if (transferEncodings != listOf("chunked")) throw HttpError(501, "Unsupported Transfer-Encoding.")
            ChunkedBodyReader(connection, head.bodyPrefix, expectContinue)
        } else {
            val contentLength = parseContentLength(headers)
            when {
                contentLength == null -> EmptyBodyReader
                contentLength > REMOTE_API_MAX_BODY_BYTES.toLong() -> TooLargeBodyReader
                else -> FixedLengthBodyReader(connection, contentLength.toInt(), head.bodyPrefix, expectContinue)
            }
        }
    return ApiRequest(
        method = parsed.method,
        path = parsed.target,
        fromLoopback = isLoopbackHost(remoteHost(connection)),
        hasOrigin = headers.any { it.first == "origin" },
        authorization = headers.firstOrNull { it.first == "authorization" }?.second,
        mcpProtocolVersion = headers.firstOrNull { it.first == "mcp-protocol-version" }?.second,
        readBody = { bodyReader.read() },
    )
}

private fun parseRequestHead(bytes: ByteArray): ParsedRequestHead {
    val lines = bytes.decodeToString().split("\r\n")
    val requestLine = lines[0].split(' ', limit = 3)
    if (requestLine.size != 3) throw HttpError(400, "Bad request.")
    val method = requestLine[0]
    val rawTarget = requestLine[1]
    val version = requestLine[2]
    if (method.isEmpty() || rawTarget.isEmpty() || (version != "HTTP/1.1" && version != "HTTP/1.0")) {
        throw HttpError(400, "Bad request.")
    }
    val headers = mutableListOf<Pair<String, String>>()
    for (index in 1 until lines.size) {
        val line = lines[index]
        val colon = line.indexOf(':')
        if (colon <= 0) throw HttpError(400, "Bad request.")
        val name = line.substring(0, colon)
        if (name.any { it <= ' ' || it == '\u007f' }) throw HttpError(400, "Bad request.")
        val value = line.substring(colon + 1).trim(' ', '\t')
        headers.add(name.lowercase() to value)
    }
    return ParsedRequestHead(method, normalizeTarget(rawTarget), headers)
}

private fun normalizeTarget(target: String): String {
    if (target.startsWith("/")) return target
    val schemeEnd = target.indexOf("://")
    if (schemeEnd > 0) {
        val slash = target.indexOf('/', schemeEnd + 3)
        return if (slash >= 0) target.substring(slash) else "/"
    }
    if (target == "*") return target
    throw HttpError(400, "Bad request.")
}

private fun parseContentLength(headers: List<Pair<String, String>>): Long? {
    var parsedLength: Long? = null
    for ((_, raw) in headers.filter { it.first == "content-length" }) {
        val value = raw.trim()
        if (value.isEmpty() || value.any { it !in '0'..'9' }) throw HttpError(400, "Bad request.")
        val length = value.toLongOrNull() ?: throw HttpError(400, "Bad request.")
        if (parsedLength != null && parsedLength != length) throw HttpError(400, "Bad request.")
        parsedLength = length
    }
    return parsedLength
}

private interface BodyReader {
    suspend fun read(): String?
}

private object EmptyBodyReader : BodyReader {
    override suspend fun read(): String = ""
}

private object TooLargeBodyReader : BodyReader {
    override suspend fun read(): String? = null
}

private class FixedLengthBodyReader(
    private val connection: nw_connection_t,
    private val length: Int,
    private val initial: ByteArray,
    private val expectContinue: Boolean,
) : BodyReader {
    private var continueSent = false

    override suspend fun read(): String? {
        if (length == 0) return ""
        val output = ByteAccumulator(minOf(initial.size, length).coerceAtLeast(64))
        var remaining = length
        if (initial.isNotEmpty()) {
            val take = minOf(initial.size, remaining)
            output.append(initial, 0, take)
            remaining -= take
        }
        if (remaining > 0 && expectContinue && !continueSent) {
            continueSent = true
            sendContinue(connection)
        }
        while (remaining > 0) {
            val chunk = readConnectionChunk(connection) ?: throw HttpError(400, "Malformed request body.")
            val take = minOf(chunk.size, remaining)
            if (take > 0) {
                output.append(chunk, 0, take)
                remaining -= take
            }
        }
        return output.toByteArray().decodeToString()
    }
}

private class ChunkedBodyReader(
    private val connection: nw_connection_t,
    initial: ByteArray,
    private val expectContinue: Boolean,
) : BodyReader {
    private val input = ConnectionInput(connection, initial)

    override suspend fun read(): String? {
        if (expectContinue) sendContinue(connection)
        val output = ByteAccumulator(64)
        while (true) {
            val size = parseChunkSize(input.readLine(MAX_CHUNK_LINE_BYTES))
            if (size == 0L) {
                var trailerBytes = 0
                while (true) {
                    val trailer = input.readLine(MAX_REQUEST_HEAD_BYTES)
                    if (trailer.isEmpty()) break
                    trailerBytes += trailer.length + 2
                    if (trailerBytes > MAX_REQUEST_HEAD_BYTES) throw HttpError(431, "Request headers too large.")
                }
                return output.toByteArray().decodeToString()
            }
            if (output.size.toLong() + size > REMOTE_API_MAX_BODY_BYTES.toLong()) return null
            input.readInto(output, size.toInt())
            input.expectCrlf()
        }
    }
}

private fun parseChunkSize(line: String): Long {
    val token = line.substringBefore(';').trim()
    if (token.isEmpty()) throw HttpError(400, "Malformed chunked body.")
    var value = 0L
    for (character in token) {
        val digit =
            when (character) {
                in '0'..'9' -> character - '0'
                in 'a'..'f' -> character - 'a' + 10
                in 'A'..'F' -> character - 'A' + 10
                else -> throw HttpError(400, "Malformed chunked body.")
            }
        value = value * 16 + digit
        if (value > REMOTE_API_MAX_BODY_BYTES.toLong()) return REMOTE_API_MAX_BODY_BYTES.toLong() + 1L
    }
    return value
}

private class ConnectionInput(
    private val connection: nw_connection_t,
    initial: ByteArray,
) {
    private var buffer = initial.copyOf()
    private var start = 0
    private var end = initial.size

    suspend fun readLine(maxLength: Int): String {
        while (true) {
            var index = start
            while (index + 1 < end) {
                if (buffer[index] == CR_BYTE && buffer[index + 1] == LF_BYTE) {
                    val length = index - start
                    if (length > maxLength) throw HttpError(400, "Bad request.")
                    val line = ByteArray(length)
                    buffer.copyInto(line, 0, start, index)
                    start = index + 2
                    return line.decodeToString()
                }
                index++
            }
            if (end - start > maxLength + 1) throw HttpError(400, "Bad request.")
            if (!fill()) throw HttpError(400, "Malformed request.")
        }
    }

    suspend fun readInto(
        output: ByteAccumulator,
        byteCount: Int,
    ) {
        var remaining = byteCount
        while (remaining > 0) {
            if (start == end && !fill()) throw HttpError(400, "Malformed request body.")
            val available = end - start
            val take = minOf(available, remaining)
            output.append(buffer, start, take)
            start += take
            remaining -= take
        }
    }

    suspend fun expectCrlf() {
        while (end - start < 2) {
            if (!fill()) throw HttpError(400, "Malformed request body.")
        }
        if (buffer[start] != CR_BYTE || buffer[start + 1] != LF_BYTE) {
            throw HttpError(400, "Malformed chunked body.")
        }
        start += 2
    }

    private suspend fun fill(): Boolean {
        val chunk = readConnectionChunk(connection) ?: return false
        if (chunk.isEmpty()) return false
        if (start > 0) {
            val remaining = end - start
            if (remaining > 0) buffer.copyInto(buffer, 0, start, end)
            start = 0
            end = remaining
        }
        if (end + chunk.size > buffer.size) {
            val capacity = maxOf(buffer.size * 2, end + chunk.size, 1024)
            buffer = buffer.copyOf(capacity)
        }
        chunk.copyInto(buffer, end)
        end += chunk.size
        return true
    }
}

private class ByteAccumulator(
    initialCapacity: Int = 1024,
) {
    private var data = ByteArray(initialCapacity.coerceAtLeast(1))
    var size = 0
        private set

    fun append(
        source: ByteArray,
        offset: Int = 0,
        length: Int = source.size,
    ) {
        if (length == 0) return
        ensureCapacity(size + length)
        source.copyInto(data, size, offset, offset + length)
        size += length
    }

    private fun ensureCapacity(required: Int) {
        if (required <= data.size) return
        var capacity = data.size
        while (capacity < required) capacity *= 2
        data = data.copyOf(capacity)
    }

    fun indexOfHeaderEnd(): Int {
        var index = 0
        while (index + 3 < size) {
            if (data[index] == CR_BYTE &&
                data[index + 1] == LF_BYTE &&
                data[index + 2] == CR_BYTE &&
                data[index + 3] == LF_BYTE
            ) {
                return index + 4
            }
            index++
        }
        return -1
    }

    fun copyRange(
        start: Int,
        end: Int,
    ): ByteArray {
        val length = end - start
        if (length <= 0) return ByteArray(0)
        val result = ByteArray(length)
        data.copyInto(result, 0, start, end)
        return result
    }

    fun toByteArray(): ByteArray = copyRange(0, size)
}

private suspend fun sendContinue(connection: nw_connection_t) {
    sendConnectionBytes(connection, "HTTP/1.1 100 Continue\r\n\r\n".encodeToByteArray(), complete = false)
}

private suspend fun sendHttpResponse(
    connection: nw_connection_t,
    response: ApiResponse,
) {
    val bodyBytes = response.body?.encodeToByteArray()
    val head =
        buildString {
            append("HTTP/1.1 ")
            append(response.status)
            append(' ')
            append(statusReason(response.status))
            append("\r\n")
            if (bodyBytes != null) append("Content-Type: application/json; charset=UTF-8\r\n")
            append("Content-Length: ")
            append(bodyBytes?.size ?: 0)
            append("\r\n")
            append("Connection: close\r\n")
            append("\r\n")
        }.encodeToByteArray()
    val body = bodyBytes ?: ByteArray(0)
    val payload = ByteArray(head.size + body.size)
    head.copyInto(payload, 0)
    body.copyInto(payload, head.size)
    sendConnectionBytes(connection, payload, complete = true)
}

private fun statusReason(status: Int): String =
    when (status) {
        200 -> "OK"
        202 -> "Accepted"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        405 -> "Method Not Allowed"
        413 -> "Payload Too Large"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        501 -> "Not Implemented"
        else -> ""
    }

private suspend fun sendConnectionBytes(
    connection: nw_connection_t,
    bytes: ByteArray,
    complete: Boolean,
) {
    val context = nw_content_context_create("http")
    suspendCancellableCoroutine<Unit> { continuation ->
        nw_connection_send(connection, bytes.toDispatchData(), context, complete) { error ->
            if (!continuation.isActive) return@nw_connection_send
            if (error == null) {
                continuation.resume(Unit)
            } else {
                continuation.resumeWithException(IllegalStateException("Remote API send failed."))
            }
        }
        continuation.invokeOnCancellation { nw_connection_cancel(connection) }
    }
}

private suspend fun readConnectionChunk(connection: nw_connection_t): ByteArray? =
    suspendCancellableCoroutine<ByteArray?> { continuation ->
        nw_connection_receive(connection, 1u, READ_CHUNK_BYTES.toUInt()) { data, _, _, error ->
            if (!continuation.isActive) return@nw_connection_receive
            if (error != null) {
                continuation.resume(null)
                return@nw_connection_receive
            }
            val chunk = data.toByteArray()
            if (chunk.isEmpty()) {
                continuation.resume(null)
            } else {
                continuation.resume(chunk)
            }
        }
        continuation.invokeOnCancellation { nw_connection_cancel(connection) }
    }

private fun remoteHost(connection: nw_connection_t): String? =
    nw_endpoint_copy_address_string(nw_connection_copy_endpoint(connection))?.let { address ->
        try {
            address.toKString().substringBefore('%')
        } finally {
            free(address)
        }
    }

private fun isLoopbackHost(host: String?): Boolean {
    val value = host?.substringBefore('%')?.lowercase() ?: return false
    if (value.isEmpty()) return false
    if (value.startsWith("127.")) return true
    if (value == "::1") return true
    val hextets = value.split(':')
    if (hextets.size == 8 && hextets.all { it.isNotEmpty() } && hextets.dropLast(1).all { it == "0" } && hextets.last() == "1") {
        return true
    }
    // IPv4-mapped IPv6 loopback, e.g. ::ffff:127.0.0.1 or ::ffff:7f00:1.
    val mapped = value.removePrefix("::ffff:")
    if (mapped != value) {
        if (mapped.startsWith("127.")) return true
        val mappedHextets = mapped.split(':')
        if (mappedHextets.size == 2) {
            val high = mappedHextets[0].toIntOrNull(16) ?: return false
            return high in 0x7f00..0x7fff
        }
    }
    return false
}

// A null destructor makes dispatch copy the bytes before usePinned releases them.
private fun ByteArray.toDispatchData(): dispatch_data_t =
    if (isEmpty()) {
        dispatch_data_create(null, 0u, null, null)
    } else {
        usePinned { dispatch_data_create(it.addressOf(0), size.toULong(), null, null) }
    }

private fun dispatch_data_t.toByteArray(): ByteArray {
    val out = ByteArray(this?.let { dispatch_data_get_size(it).toInt() } ?: 0)
    if (out.isEmpty()) return out
    out.usePinned { pinned ->
        dispatch_data_apply(this) { _, offset, buffer, size ->
            memcpy(pinned.addressOf(offset.toInt()), buffer, size)
            true
        }
    }
    return out
}

actual fun remoteApiNetworkAddresses(): List<String> =
    memScoped {
        val head = alloc<CPointerVar<ifaddrs>>()
        if (getifaddrs(head.ptr) != 0) return@memScoped emptyList()
        try {
            generateSequence(head.value) { it.pointed.ifa_next }
                .map { it.pointed }
                .filter { (it.ifa_flags.toInt() and IFF_UP) != 0 && (it.ifa_flags.toInt() and IFF_LOOPBACK) == 0 }
                .mapNotNull { it.ifa_addr?.takeIf { address -> address.pointed.sa_family.toInt() == AF_INET } }
                .mapNotNull(::numericHost)
                .filterNot { it.startsWith("127.") || it.startsWith("169.254.") }
                .distinct()
                .toList()
        } finally {
            freeifaddrs(head.value)
        }
    }

private fun numericHost(address: CPointer<sockaddr>): String? =
    memScoped {
        val host = allocArray<ByteVar>(NI_MAXHOST)
        val status = getnameinfo(address, address.pointed.sa_len.toUInt(), host, NI_MAXHOST.toUInt(), null, 0u, NI_NUMERICHOST)
        if (status == 0) host.toKString() else null
    }
