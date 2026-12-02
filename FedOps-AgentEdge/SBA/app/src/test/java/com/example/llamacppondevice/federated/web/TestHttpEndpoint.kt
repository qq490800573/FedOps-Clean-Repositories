package com.example.llamacppondevice.federated.web

import java.net.ServerSocket
import java.net.Socket
import java.net.InetSocketAddress
import java.net.URI
import java.util.concurrent.Executor

/** Small loopback/LAN fixture without Android or optional JDK HTTP modules. */
internal class TestHttpEndpoint private constructor(address: InetSocketAddress) {
    private val listener = ServerSocket().apply { reuseAddress = true; bind(address) }
    val address get() = listener.localSocketAddress as InetSocketAddress
    lateinit var executor: Executor
    private lateinit var handler: (Exchange) -> Unit
    fun createContext(prefix: String, callback: (Exchange) -> Unit) { require(prefix.startsWith('/')); handler = callback }
    fun start() {
        Thread {
            while (!listener.isClosed) {
                val socket = runCatching { listener.accept() }.getOrNull() ?: break
                executor.execute { runCatching { socket.use { handler(Exchange(it)) } } }
            }
        }.apply { isDaemon = true; start() }
    }
    fun stop(delay: Int) { require(delay >= 0); listener.close() }
    class Headers {
        private val values = linkedMapOf<String, MutableList<String>>()
        fun add(name: String, value: String) { values.getOrPut(name.lowercase()) { mutableListOf() }.add(value) }
        fun getFirst(name: String): String? = values[name.lowercase()]?.firstOrNull()
        fun lines() = values.flatMap { (name, values) -> values.map { "$name: $it\r\n" } }.joinToString("")
    }
    class Exchange(private val socket: Socket) {
        val requestHeaders = Headers()
        val responseHeaders = Headers()
        val responseBody get() = socket.getOutputStream()
        val requestURI: URI
        val requestMethod: String
        val requestBody: java.io.InputStream
        init {
            val input = socket.getInputStream().buffered()
            fun line(): String {
                val bytes = java.io.ByteArrayOutputStream()
                while (true) { val byte = input.read(); if (byte < 0 || byte == 10) break; if (byte != 13) bytes.write(byte) }
                return bytes.toString("US-ASCII")
            }
            val requestLine=line().split(' ')
            requestMethod=requestLine[0]
            requestURI = URI(requestLine[1])
            while (true) {
                val header = line()
                if (header.isEmpty()) break
                requestHeaders.add(header.substringBefore(':'), header.substringAfter(':').trim())
            }
            val bytes=ByteArray(requestHeaders.getFirst("Content-Length")?.toInt() ?: 0)
            for(i in bytes.indices) bytes[i]=input.read().also { require(it>=0) }.toByte()
            requestBody=java.io.ByteArrayInputStream(bytes)
        }
        fun sendResponseHeaders(code: Int, size: Long) {
            responseBody.write(("HTTP/1.1 $code Test\r\nContent-Length: $size\r\nConnection: close\r\n" + responseHeaders.lines() + "\r\n").toByteArray(Charsets.US_ASCII))
        }
        fun close() = socket.close()
    }
    companion object { fun create(address: InetSocketAddress, backlog: Int): TestHttpEndpoint { require(backlog >= 0); return TestHttpEndpoint(address) } }
}
