package dev.imadedis.companion

import dev.imadedis.io.inputStream
import dev.imadedis.io.outputStream
import dev.imadedis.Log
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.SocketException
import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Minimal HTTP/1.1 server for the companion. One request per connection (Connection: close),
 * Content-Length bodies only, Basic Auth on every request. This covers everything slot_web.py
 * does; it is not a general-purpose server.
 */
class HttpServer(
    private val port: Int,
    private val user: String,
    private val password: () -> String,
    private val handler: (Request) -> Response,
    /** Sign-in key for links/QR codes: GET /?key=<key> sets a cookie that counts as signed in. */
    private val loginKey: () -> String = { "" },
) {
    class Request(
        val method: String,
        val path: String,
        val query: Map<String, String>,
        val headers: Map<String, String>, // lower-case keys
        val body: ByteArray,
    )

    class Response(
        val code: Int,
        val body: ByteArray,
        val contentType: String,
        val extraHeaders: Map<String, String> = emptyMap(),
        /** When set, the file is streamed instead of `body` (large media such as videos). */
        val file: java.io.File? = null,
    )

    class HttpError(val code: Int, message: String) : Exception(message)

    private var socket: ServerSocket? = null
    private var pool: ExecutorService? = null
    @Volatile private var running = false

    fun start() {
        if (running) return
        // reuseAddress has to be set before bind, or a quick restart can fail with "address in use"
        val ss = ServerSocket().apply { reuseAddress = true; bind(java.net.InetSocketAddress(InetAddress.getByName("0.0.0.0"), port), 50) }
        socket = ss
        pool = Executors.newFixedThreadPool(8)
        running = true
        Thread({
            while (running) {
                val client = try { ss.accept() } catch (e: SocketException) { break }
                pool?.execute { serve(client) }
            }
        }, "http-accept").start()
        Log.i(TAG, "listening on port $port")
    }

    fun stop() {
        running = false
        try { socket?.close() } catch (_: Exception) {}
        pool?.shutdownNow()
        socket = null
        pool = null
        Log.i(TAG, "stopped")
    }

    private fun serve(client: Socket) {
        client.use { s ->
            s.soTimeout = 20_000
            val input = BufferedInputStream(s.getInputStream())
            val out = s.getOutputStream()
            val resp = try {
                val req = readRequest(input)
                Log.d(TAG, "${req.method} ${req.path} from ${s.inetAddress.hostAddress}")
                val key = req.query["key"]
                if (req.method == "GET" && req.path == "/" && key != null && keyOk(key)) {
                    // A sign-in link: remember this browser, then show the page without the key in the address
                    Response(302, ByteArray(0), "text/plain", mapOf(
                        "Location" to "/",
                        "Set-Cookie" to "$COOKIE=$key; Path=/; HttpOnly; SameSite=Lax; Max-Age=31536000"))
                } else if (!authed(req)) {
                    Thread.sleep(500) // slow down password guessing, as slot_web.py does
                    Response(401, ByteArray(0), "text/plain",
                        mapOf("WWW-Authenticate" to "Basic realm=\"IMadeDis Web\""))
                } else {
                    handler(req)
                }
            } catch (e: HttpError) {
                json(e.code, """{"error":${jsonString(e.message ?: "")}}""")
            } catch (e: Exception) {
                Log.w(TAG, "request failed", e)
                try { json(500, """{"error":"Something went wrong on the device."}""") } catch (_: Exception) { return }
            }
            try {
                val head = StringBuilder()
                    .append("HTTP/1.1 ").append(resp.code).append(' ').append(reason(resp.code)).append("\r\n")
                    .append("Content-Type: ").append(resp.contentType).append("\r\n")
                    .append("Content-Length: ").append(resp.file?.length() ?: resp.body.size.toLong()).append("\r\n")
                    .append("Cache-Control: no-store\r\n")
                    .append("X-Content-Type-Options: nosniff\r\n")
                    .append("Connection: close\r\n")
                resp.extraHeaders.forEach { (k, v) -> head.append(k).append(": ").append(v).append("\r\n") }
                head.append("\r\n")
                out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
                if (resp.file != null) resp.file.inputStream().use { it.copyTo(out, 64 * 1024) } else out.write(resp.body)
                out.flush()
            } catch (_: Exception) {
                // client went away
            }
        }
    }

    private fun readLine(input: InputStream): String {
        val buf = ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) { if (buf.size() == 0) throw HttpError(400, "Connection closed."); break }
            if (b == '\n'.code) break
            if (b != '\r'.code) buf.write(b)
            if (buf.size() > 8192) throw HttpError(431, "Header line too long.")
        }
        return buf.toString(Charsets.ISO_8859_1.name())
    }

    private fun readRequest(input: InputStream): Request {
        val parts = readLine(input).split(' ')
        if (parts.size < 3) throw HttpError(400, "Bad request line.")
        val method = parts[0].uppercase()
        val target = parts[1]
        val headers = HashMap<String, String>()
        var count = 0
        while (true) {
            val line = readLine(input)
            if (line.isEmpty()) break
            if (++count > 100) throw HttpError(431, "Too many headers.")
            val i = line.indexOf(':')
            if (i > 0) headers[line.substring(0, i).trim().lowercase()] = line.substring(i + 1).trim()
        }
        val len = headers["content-length"]?.toLongOrNull() ?: 0L
        if (len < 0) throw HttpError(400, "Bad Content-Length.")
        if (len > MAX_BODY) throw HttpError(413, "That file is too large (limit 30 MB).")
        val body = ByteArray(len.toInt())
        var read = 0
        while (read < body.size) {
            val n = input.read(body, read, body.size - read)
            if (n == -1) throw HttpError(400, "Body cut short.")
            read += n
        }
        val q = target.indexOf('?')
        val rawPath = if (q >= 0) target.substring(0, q) else target
        val query = if (q >= 0) parseQuery(target.substring(q + 1)) else emptyMap()
        return Request(method, URLDecoder.decode(rawPath, "UTF-8"), query, headers, body)
    }

    private fun parseQuery(s: String): Map<String, String> {
        val out = LinkedHashMap<String, String>()
        for (pair in s.split('&')) {
            if (pair.isEmpty()) continue
            val i = pair.indexOf('=')
            val k = URLDecoder.decode(if (i >= 0) pair.substring(0, i) else pair, "UTF-8")
            val v = if (i >= 0) URLDecoder.decode(pair.substring(i + 1), "UTF-8") else ""
            out.putIfAbsent(k, v) // first value wins, like slot_web.py
        }
        return out
    }

    private fun keyOk(k: String): Boolean {
        val want = loginKey()
        return want.length >= 16 && MessageDigest.isEqual(k.toByteArray(), want.toByteArray())
    }

    private fun cookieKey(req: Request): String? = req.headers["cookie"]?.split(';')
        ?.map { it.trim() }?.firstOrNull { it.startsWith("$COOKIE=") }?.substringAfter('=')

    private fun authed(req: Request): Boolean {
        cookieKey(req)?.let { if (keyOk(it)) return true }
        val h = req.headers["authorization"] ?: return false
        if (!h.startsWith("Basic ")) return false
        val decoded = try {
            String(Base64.getDecoder().decode(h.substring(6).trim()), Charsets.UTF_8)
        } catch (_: IllegalArgumentException) { return false }
        val i = decoded.indexOf(':')
        if (i < 0) return false
        val u = decoded.substring(0, i)
        val p = decoded.substring(i + 1)
        // Constant-time on both parts; evaluate both so timing does not reveal which failed.
        val okUser = MessageDigest.isEqual(u.toByteArray(), user.toByteArray())
        val okPass = MessageDigest.isEqual(p.toByteArray(), password().toByteArray())
        return okUser and okPass
    }

    companion object {
        const val COOKIE = "imadedis_web"
        private const val TAG = "IMadeDisHttp"
        const val MAX_BODY = 30L * 1024 * 1024

        fun json(code: Int, body: String) =
            Response(code, body.toByteArray(Charsets.UTF_8), "application/json")

        fun html(body: String) =
            Response(200, body.toByteArray(Charsets.UTF_8), "text/html; charset=utf-8")

        fun jsonString(s: String): String = dev.imadedis.json.JSONObject.quote(s)

        private fun reason(code: Int) = when (code) {
            200 -> "OK"; 302 -> "Found"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"
            404 -> "Not Found"; 409 -> "Conflict"; 413 -> "Payload Too Large"; 431 -> "Request Header Fields Too Large"
            500 -> "Internal Server Error"; 501 -> "Not Implemented"; 502 -> "Bad Gateway"; 503 -> "Service Unavailable"; else -> "Status"
        }
    }
}
