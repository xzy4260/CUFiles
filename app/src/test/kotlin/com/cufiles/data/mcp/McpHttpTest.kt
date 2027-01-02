package com.cufiles.data.mcp

import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class McpHttpTest {
    private fun send(request: String, token: String? = null, handler: (String) -> String?): String = runBlocking {
        val loopback = InetAddress.getByName("127.0.0.1")
        ServerSocket(0, 1, loopback).use { server ->
            val serving = async(Dispatchers.IO) {
                server.accept().use { socket -> McpHttp(token) { text, _ -> handler(text) }.serve(socket) }
            }
            val response = Socket(loopback, server.localPort).use { socket ->
                socket.soTimeout = 4000
                socket.getOutputStream().write(request.toByteArray())
                socket.shutdownOutput()
                socket.getInputStream().bufferedReader().readText()
            }
            serving.await()
            response
        }
    }

    private val head = "POST /mcp HTTP/1.1\r\nHost: localhost:8765\r\nContent-Type: application/json\r\n"
    private val body = "Content-Length: 2\r\n\r\n{}"

    @Test fun `only authenticated requests reach the handler`() {
        assertTrue(send(head + body, "test") { fail(); null }.contains("401 Unauthorized"))
        val response = send(head + "Authorization: Bearer test\r\n" + body, "test") { it }
        assertTrue(response.startsWith("HTTP/1.1 200"))
        assertTrue(response.endsWith("\r\n\r\n{}"))
    }

    @Test fun `origin and framing are checked before dispatch`() {
        for ((request, code) in listOf(
            head + "Origin: https://example.invalid\r\n" + body to 403,
            head.replace("localhost", "example.invalid") + body to 403,
            head.replace("POST", "GET") + body to 405,
            head + "Content-Length: 2\r\n" + body to 400,
            head + "Transfer-Encoding: chunked\r\n" + body to 400,
            head + "Content-Length: 50000000\r\n\r\n" to 413,
            head + "MCP-Protocol-Version: invalid\r\n" + body to 400,
        )) assertTrue(send(request) { fail(); null }.startsWith("HTTP/1.1 $code"))
    }

    @Test fun `chunk lengths are bytes and an accepted notification has no body`() {
        val payload = "{\"name\":\"中文\"}"
        val first = payload.substringBefore("中文")
        val last = payload.removePrefix(first)
        val request = head + "Transfer-Encoding: chunked\r\n\r\n${first.length.toString(16)}\r\n$first\r\n" +
            "${last.toByteArray().size.toString(16)}\r\n$last\r\n0\r\n\r\n"
        val response = send(request) { assertEquals(payload, it); null }
        assertTrue(response.startsWith("HTTP/1.1 202"))
        assertTrue(response.endsWith("Content-Length: 0\r\n\r\n"))
    }
}
