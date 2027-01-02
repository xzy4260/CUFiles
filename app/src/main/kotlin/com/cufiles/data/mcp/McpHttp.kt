package com.cufiles.data.mcp

import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Locale
import kotlinx.coroutines.CancellationException

/** Stateless Streamable HTTP. One JSON-RPC message per connection, no cookies or event stream. */
internal class McpHttp(private val token: String?, private val handler: suspend (String, String) -> String?) {
    private class BadRequest(val status: String = "400 Bad Request") : Exception()
    private val maxBody = 128 * 1024

    private fun InputStream.line(max: Int): String {
        val line = StringBuilder()
        while (line.length <= max) {
            val byte = read()
            if (byte == -1) throw EOFException()
            if (byte == 13 && read() == 10) return line.toString()
            if (byte !in 32..126 && byte != 9) throw BadRequest()
            line.append(byte.toChar())
        }
        throw BadRequest("431 Request Header Fields Too Large")
    }

    private fun InputStream.bytes(n: Int): ByteArray {
        if (n !in 0..maxBody) throw BadRequest("413 Content Too Large")
        val bytes = ByteArray(n)
        var offset = 0
        while (offset < n) {
            val read = read(bytes, offset, n - offset)
            if (read < 0) throw EOFException()
            offset += read
        }
        return bytes
    }

    private fun InputStream.payload(headers: Map<String, String>): String {
        val length = headers["content-length"]
        val transfer = headers["transfer-encoding"]
        val data = when {
            transfer == null -> bytes(length?.toIntOrNull() ?: throw BadRequest("411 Length Required"))
            transfer.equals("chunked", true) && length == null -> {
                val buffer = ByteArrayOutputStream()
                while (true) {
                    val size = line(80).substringBefore(';').toIntOrNull(16) ?: throw BadRequest()
                    if (size !in 0..(maxBody - buffer.size())) throw BadRequest("413 Content Too Large")
                    buffer.write(bytes(size))
                    if (line(0).isNotEmpty()) throw BadRequest()
                    if (size == 0) break
                }
                buffer.toByteArray()
            }
            else -> throw BadRequest()
        }
        return Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString()
    }

    suspend fun serve(socket: Socket) {
        socket.soTimeout = 10000
        val input = socket.getInputStream().buffered()
        val out = socket.getOutputStream()
        fun respond(status: String, body: String = "") {
            val bytes = body.toByteArray()
            val headers = buildString {
                append("HTTP/1.1 $status\r\nConnection: close\r\nCache-Control: no-store\r\n")
                if (status.startsWith("401")) append("WWW-Authenticate: Bearer realm=\"CUFiles\"\r\n")
                if (status.startsWith("405")) append("Allow: POST\r\n")
                if (bytes.isNotEmpty()) append("Content-Type: application/json; charset=utf-8\r\n")
                append("Content-Length: ${bytes.size}\r\n\r\n")
            }
            out.write(headers.toByteArray())
            out.write(bytes)
            out.flush()
        }
        try {
            val start = input.line(2048).split(' ')
            if (start.size != 3 || start[2] !in setOf("HTTP/1.0", "HTTP/1.1")) throw BadRequest()
            val headers = mutableMapOf<String, String>()
            var remaining = 16384
            while (true) {
                val line = input.line(remaining)
                if (line.isEmpty()) break
                remaining -= line.length + 2
                val name = line.substringBefore(':').lowercase(Locale.ROOT)
                if (':' !in line || name.isBlank() || name != name.trim() || headers.containsKey(name)) throw BadRequest()
                headers[name] = line.substringAfter(':').trim()
            }
            if (start[1] !in setOf("/mcp", "/mcp/")) return respond("404 Not Found")
            val host = headers["host"]?.lowercase(Locale.ROOT) ?: throw BadRequest()
            val ip = socket.localAddress.hostAddress
            if (host.substringBefore(':') !in setOf(ip, "127.0.0.1", "localhost") ||
                headers["origin"]?.let { it != "http://$host" } == true) return respond("403 Forbidden")
            if (token != null && !MessageDigest.isEqual("Bearer $token".toByteArray(), headers["authorization"].orEmpty().toByteArray()))
                return respond("401 Unauthorized")
            if (start[0] != "POST") return respond("405 Method Not Allowed")
            if (headers["content-type"]?.substringBefore(';')?.trim()?.lowercase() != "application/json") return respond("415 Unsupported Media Type")
            if (headers["mcp-protocol-version"]?.let { it !in McpProtocol.versions } == true) throw BadRequest()
            if (headers["expect"].equals("100-continue", true)) out.write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray())
            val result = handler(input.payload(headers), socket.inetAddress.hostAddress ?: "本机")
            if (result == null) respond("202 Accepted") else respond("200 OK", result)
        } catch (e: CancellationException) { throw e }
        catch (e: BadRequest) { respond(e.status) }
        catch (_: SocketTimeoutException) { respond("408 Request Timeout") }
        catch (_: java.nio.charset.CharacterCodingException) { respond("400 Bad Request") }
    }
}
