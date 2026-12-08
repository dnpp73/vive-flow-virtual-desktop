package org.dnpp.viveflowdesktop.network

import java.io.BufferedInputStream
import java.io.Closeable
import java.io.DataInputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket

interface SillConnection : Closeable {
    val input: DataInputStream
    val output: OutputStream
    val endpointLabel: String
}

interface SillTransport {
    val transportName: String

    fun connect(): SillConnection
}

class PlainTcpTransport(
    private val host: String = "127.0.0.1",
    private val port: Int = 17455,
    private val connectTimeoutMs: Int = 3_000,
    private val readTimeoutMs: Int = 10_000,
) : SillTransport {
    override val transportName: String = if (host == "127.0.0.1") "USB" else "TCP"

    override fun connect(): SillConnection {
        val socket = Socket()
        try {
            socket.tcpNoDelay = true
            socket.receiveBufferSize = 1024 * 1024
            socket.soTimeout = readTimeoutMs
            socket.connect(InetSocketAddress(host, port), connectTimeoutMs)
            val dataIn = DataInputStream(BufferedInputStream(socket.getInputStream(), 256 * 1024))
            val out = socket.getOutputStream()
            return object : SillConnection {
                override val input: DataInputStream = dataIn
                override val output: OutputStream = out
                override val endpointLabel: String = "$host:$port"

                override fun close() {
                    try {
                        socket.close()
                    } catch (_: Exception) {
                    }
                }
            }
        } catch (e: Exception) {
            try {
                socket.close()
            } catch (_: Exception) {
            }
            throw e
        }
    }
}
