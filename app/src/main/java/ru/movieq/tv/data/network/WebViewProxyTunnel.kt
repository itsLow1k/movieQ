package ru.movieq.tv.data.network

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Semaphore
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Adds Basic authentication to the upstream CONNECT without terminating WebView TLS. */
internal class WebViewProxyTunnel(
    private val proxy: NetworkEndpoint,
    credentials: ProxyCredentials,
    private val allowsTarget: (NetworkEndpoint) -> Boolean
) : AutoCloseable {
    private val authorization = credentials.authorization
    private val listener = ServerSocket().apply {
        try {
            bind(InetSocketAddress(LOOPBACK, 0), MAX_CONNECTIONS)
        } catch (error: IOException) {
            close()
            throw error
        }
    }
    val endpoint = NetworkEndpoint(LOOPBACK, listener.localPort)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val capacity = Semaphore(MAX_CONNECTIONS)
    private val sockets = mutableSetOf<Socket>()

    init {
        scope.launch {
            while (!listener.isClosed) {
                val client = try { listener.accept() } catch (_: IOException) { break }
                if (!capacity.tryAcquire()) {
                    closeSocket(client)
                    continue
                }
                if (!track(client)) {
                    capacity.release()
                    continue
                }
                scope.launch {
                    try {
                        tunnel(client)
                    } catch (_: IOException) {
                        // The browser may cancel a request or close either side of the tunnel.
                    } finally {
                        release(client)
                        capacity.release()
                    }
                }
            }
        }
    }

    private suspend fun tunnel(client: Socket) {
        client.soTimeout = HEADER_TIMEOUT_MS
        val input = BufferedInputStream(client.getInputStream())
        val output = client.getOutputStream()
        val requestLine = readHeader(input)?.substringBefore("\r\n")?.split(' ')
        val target = requestLine?.takeIf {
            it.size == 3 && it[0] == "CONNECT" && (it[2] == "HTTP/1.0" || it[2] == "HTTP/1.1")
        }
            ?.get(1)?.let { NetworkEndpoint.parse(it) }
        if (target == null || !allowsTarget(target)) {
            output.write("HTTP/1.1 403 Forbidden\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
            return
        }

        val upstream = Socket(Proxy.NO_PROXY)
        if (!track(upstream)) return
        try {
            forwardTunnel(target, client, input, upstream)
        } finally {
            release(upstream)
        }
    }

    private suspend fun forwardTunnel(
        target: NetworkEndpoint, client: Socket, input: BufferedInputStream, upstream: Socket
    ) {
        val output = client.getOutputStream()
        val upstreamInput = try { connect(upstream, target) } catch (_: IOException) { null }
        if (upstreamInput == null) {
            output.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\nContent-Length: 0\r\n\r\n".toByteArray())
            return
        }
        client.soTimeout = IDLE_TIMEOUT_MS
        upstream.soTimeout = IDLE_TIMEOUT_MS
        output.write("HTTP/1.1 200 Connection Established\r\n\r\n".toByteArray())
        coroutineScope {
            launch {
                try {
                    input.copyTo(upstream.getOutputStream(), BUFFER_SIZE)
                    upstream.shutdownOutput()
                } catch (_: IOException) {
                    closeSocket(client)
                    closeSocket(upstream)
                }
            }
            try {
                upstreamInput.copyTo(output, BUFFER_SIZE)
                client.shutdownOutput()
            } catch (_: IOException) {
                closeSocket(client)
                closeSocket(upstream)
            }
        }
    }

    private fun connect(socket: Socket, target: NetworkEndpoint): BufferedInputStream? {
        socket.connect(InetSocketAddress(proxy.host, proxy.port), CONNECT_TIMEOUT_MS)
        socket.soTimeout = HEADER_TIMEOUT_MS
        val authority = target.authority
        val request = "CONNECT $authority HTTP/1.1\r\nHost: $authority\r\n" +
            "Proxy-Authorization: $authorization\r\n\r\n"
        socket.getOutputStream().write(request.toByteArray(Charsets.US_ASCII))
        val response = BufferedInputStream(socket.getInputStream())
        val status = readHeader(response)?.substringBefore("\r\n")?.split(' ', limit = 3)
        val code = status?.getOrNull(1)?.toIntOrNull() ?: return null
        return response.takeIf { status[0] in listOf("HTTP/1.0", "HTTP/1.1") && code in 200..299 }
    }

    private fun readHeader(input: BufferedInputStream): String? {
        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(HEADER_TIMEOUT_MS.toLong())
        val header = ByteArrayOutputStream()
        var ending = 0
        repeat(MAX_HEADER_BYTES) {
            if (System.nanoTime() >= deadline) return null
            val byte = input.read()
            if (byte < 0) return null
            header.write(byte)
            ending = (ending shl 8) or byte
            if (ending == 0x0d0a0d0a) return header.toString(Charsets.US_ASCII.name())
        }
        return null
    }

    private fun track(socket: Socket): Boolean = synchronized(sockets) {
        if (listener.isClosed) {
            closeSocket(socket)
            false
        } else sockets.add(socket)
    }

    private fun release(socket: Socket) {
        synchronized(sockets) { sockets.remove(socket) }
        closeSocket(socket)
    }

    override fun close() {
        synchronized(sockets) {
            runCatching { listener.close() }
            sockets.forEach(::closeSocket)
            sockets.clear()
        }
        scope.cancel()
    }

    private companion object {
        const val LOOPBACK = "127.0.0.1"
        const val MAX_CONNECTIONS = 16
        const val MAX_HEADER_BYTES = 16 * 1024
        const val BUFFER_SIZE = 16 * 1024
        const val HEADER_TIMEOUT_MS = 5_000
        const val CONNECT_TIMEOUT_MS = 12_000
        const val IDLE_TIMEOUT_MS = 60_000

        fun closeSocket(socket: Socket) {
            try { socket.close() } catch (_: IOException) { }
        }
    }
}
