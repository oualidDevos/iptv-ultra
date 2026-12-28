package ultra.app

import java.io.BufferedInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.Inet4Address
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

class Request(val method: String, val path: String, val query: String, val headers: Map<String, String>, val body: String)

class Reply(private val out: OutputStream) {
    var started = false; private set

    /** Sends the head of an answer, and returns where its body goes. */
    fun start(code: Int, headers: Map<String, String>): OutputStream {
        started = true
        val head = buildString {
            append("HTTP/1.1 $code ${if (code < 400) "OK" else "Error"}\r\n")
            headers.forEach { (k, v) -> append("$k: $v\r\n") }
            append("Connection: close\r\n\r\n")
        }
        out.write(head.toByteArray(Charsets.ISO_8859_1))
        return out
    }

    fun send(code: Int, body: ByteArray, headers: Map<String, String>) = start(code, headers + ("Content-Length" to "${body.size}")).write(body)
}

/** A very small web server for the home network. It runs only while something needs it. */
class LocalServer(port: Int = 0, private val maxBody: Int = 64 * 1024, private val handle: (Request, Reply) -> Unit) {
    private val socket = try { ServerSocket(port) } catch (e: IOException) { ServerSocket(0) }
    private val workers = Executors.newCachedThreadPool()
    val port get() = socket.localPort

    init {
        workers.execute {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (e: IOException) { break }
                try { workers.execute { try { client.use(::serve) } catch (e: IOException) { /* the other side left */ } } }
                catch (e: RejectedExecutionException) { runCatching { client.close() } } // came in just as the server stopped
            }
        }
    }

    /** Takes no new visitors; answers that are under way are finished. */
    fun stop() { runCatching { socket.close() }; workers.shutdown() }

    private fun serve(s: Socket) {
        s.soTimeout = 20_000
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        val first = line(input).split(' ')
        if (first.size < 2) return
        val headers = generateSequence { line(input).ifEmpty { null } }.take(100)
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val length = headers["content-length"]?.toIntOrNull() ?: 0
        val reply = Reply(out)
        if (length > maxBody) return reply.send(413, ByteArray(0), emptyMap())
        val body = ByteArray(length)
        var got = 0
        while (got < length) { val n = input.read(body, got, length - got); if (n < 0) return; got += n }
        val request = Request(first[0], first[1].substringBefore('?'), first[1].substringAfter('?', ""), headers, String(body, Charsets.UTF_8))
        try { handle(request, reply) }
        catch (e: Exception) { if (!reply.started) reply.send(502, ByteArray(0), mapOf("Access-Control-Allow-Origin" to "*")) }
        out.flush()
    }

    private fun line(input: InputStream): String {
        val b = StringBuilder()
        while (true) {
            val c = input.read()
            if (c < 0 || c == '\n'.code) break
            if (b.length > MAX_LINE) throw IOException("Line too long")
            if (c != '\r'.code) b.append(c.toChar())
        }
        return b.toString()
    }

    private companion object { const val MAX_LINE = 16 * 1024 }
}

/** This device's address on the home network, or null when it is on none. */
fun lanAddress(): String? = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
        .sortedByDescending { it.name.startsWith("wlan") || it.name.startsWith("eth") }
        .flatMap { it.inetAddresses.toList() }.filter { it is Inet4Address && !it.isLinkLocalAddress && !it.isLoopbackAddress }
        .let { l -> l.firstOrNull { it.isSiteLocalAddress } ?: l.firstOrNull() }?.hostAddress
}.getOrNull()

fun parseForm(s: String): Map<String, String> = s.split('&').filter { '=' in it }
    .associate { decode(it.substringBefore('=')) to decode(it.substringAfter('=')) }

private fun decode(s: String) = runCatching { java.net.URLDecoder.decode(s, "UTF-8") }.getOrDefault("")
fun encode(s: String): String = java.net.URLEncoder.encode(s, "UTF-8")
