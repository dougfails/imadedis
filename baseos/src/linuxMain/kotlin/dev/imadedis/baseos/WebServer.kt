package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.json.JSONObject
import kotlinx.cinterop.*
import platform.posix.*
import kotlin.native.concurrent.ObsoleteWorkersApi
import kotlin.native.concurrent.Worker

/**
 * IMadeDis Web's server on BaseOS (port 8123), like the Android one (companion/HttpServer): HTTP/1.1
 * with Connection: close, Content-Length bodies up to 30 MB, signed in with Basic Auth (user
 * "imadedis"), the sign-in link's key (`/?key=` sets a cookie) or that cookie. Password and key
 * live on BaseOS's /data partition, not on the card. Requests are handled one at a time on a
 * worker thread, so the shelf never waits.
 */
@OptIn(ObsoleteWorkersApi::class)
class WebServer(private val port: Int = 8123, private val handle: (Request) -> Response) {
    class Request(val method: String, val path: String, val query: Map<String, String>, val headers: Map<String, String>, val body: ByteArray)
    class Response(val code: Int, val body: ByteArray, val type: String = "application/json; charset=utf-8",
                   val headers: Map<String, String> = emptyMap(), val file: File? = null)
    class HttpError(val code: Int, message: String) : Exception(message)

    private val secrets = File(Platform.secrets, "imadedis-web.json")
    @kotlin.concurrent.Volatile var password: String = ""
        private set
    @kotlin.concurrent.Volatile var key: String = ""
        private set

    init {
        val o = try { JSONObject(secrets.readText()) } catch (_: Exception) { JSONObject() }
        // made before 2026-12-11 with a predictable random generator ("v" missing): new ones once
        val fresh = o.optInt("v", 1) >= 2
        password = o.optString("password").takeIf { fresh }?.ifEmpty { null } ?: token(10)
        key = o.optString("key").takeIf { fresh }?.ifEmpty { null } ?: token(24)
        if (!fresh || !o.has("password") || !o.has("key")) save()
    }

    private fun save() { try { secrets.writeText(JSONObject().put("v", 2).put("password", password).put("key", key).toString()); platform.posix.chmod(secrets.path, "600".toUInt(8)) } catch (_: Exception) {} }

    /** A new password and sign-in key: everyone signed in has to sign in again. */
    fun renew() { password = token(10); key = token(24); save() }

    @kotlin.concurrent.Volatile var running = false
        private set
    private var listenFd = -1
    private val worker = Worker.start(name = "web")

    fun start(): Boolean {
        if (running) return true
        // close-on-exec: launching a game execs RetroArch, which must not keep the port (the
        // IMadeDis started after the game could not open it again, and nothing answered on it)
        val fd = socket(AF_INET, SOCK_STREAM or SOCK_CLOEXEC, 0)
        if (fd < 0) { Log.i("IMadeDis Web: no socket (errno $errno)"); return false }
        memScoped {
            val one = alloc<IntVar>(); one.value = 1
            setsockopt(fd, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
            val addr = alloc<sockaddr_in>()
            addr.sin_family = AF_INET.convert()
            addr.sin_port = (((port shr 8) and 0xff) or ((port and 0xff) shl 8)).toUShort()
            addr.sin_addr.s_addr = 0u // all addresses
            // a process that is just ending may still hold the port for a moment: try for up to 2 s
            var bound = false
            for (t in 0 until 10) {
                if (bind(fd, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0) { bound = true; break }
                if (errno != EADDRINUSE) break
                usleep(200_000u)
            }
            if (!bound || listen(fd, 8) != 0) {
                Log.i("IMadeDis Web: port $port not available (errno $errno)"); close(fd); return false
            }
        }
        listenFd = fd; running = true
        worker.executeAfter(0L) { acceptLoop(fd) }
        Log.i("IMadeDis Web on port $port")
        return true
    }

    fun stop() {
        if (!running) return
        running = false
        shutdown(listenFd, SHUT_RDWR); close(listenFd); listenFd = -1
        Log.i("IMadeDis Web stopped")
    }

    private fun acceptLoop(fd: Int) {
        while (running) {
            val c = accept(fd, null, null)
            if (c >= 0) fcntl(c, F_SETFD, FD_CLOEXEC)
            if (c < 0) { if (!running) break; continue }
            try { serve(c) } catch (e: Throwable) { Log.i("web: $e") } finally { close(c) }
        }
    }

    /** When a request last came in (the RG SP doesn't power off while someone is using IMadeDis Web). */
    @kotlin.concurrent.Volatile var lastRequestAt = -1e12 // none yet (nowMs counts from near 0 after a boot)
    private fun serve(c: Int) {
        lastRequestAt = nowMs()
        memScoped { val tv = alloc<timeval>(); tv.tv_sec = 30; setsockopt(c, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert()) }
        val resp = try {
            val req = read(c)
            when {
                req.path == "/" && req.query["key"]?.let { same(it, key) } == true -> Response(302, ByteArray(0), "text/plain",
                    mapOf("Location" to "/", "Set-Cookie" to "imadedis_web=$key; Path=/; HttpOnly; SameSite=Lax; Max-Age=31536000"))
                !authed(req) -> { platform.posix.usleep(500_000u) /* slows password guessing, as on Android */; Response(401, "Sign in to IMadeDis Web.".encodeToByteArray(), "text/plain", mapOf("WWW-Authenticate" to "Basic realm=\"IMadeDis Web\"")) }
                else -> handle(req)
            }
        } catch (e: HttpError) { Response(e.code, ("{\"error\":" + JSONObject.quote(e.message ?: "") + "}").encodeToByteArray()) }
        catch (e: Throwable) { Log.i("web: $e"); Response(500, ("{\"error\":" + JSONObject.quote(e.toString()) + "}").encodeToByteArray()) }
        write(c, resp)
    }

    private fun authed(r: Request): Boolean {
        r.headers["cookie"]?.split(';')?.map { it.trim() }?.firstOrNull { it.startsWith("imadedis_web=") }?.substringAfter('=')?.let { if (same(it, key)) return true }
        val h = r.headers["authorization"] ?: return false
        if (!h.startsWith("Basic ")) return false
        val dec = base64(h.removePrefix("Basic ").trim()) ?: return false
        return same(dec, "imadedis:$password")
    }

    // ---------------------------------------------------------------- reading and writing
    private fun read(c: Int): Request {
        val buf = ByteArray(65536)
        var head = ByteArray(0)
        var end = -1
        while (end < 0) {
            val n = buf.usePinned { recv(c, it.addressOf(0), buf.size.convert(), 0) }.toInt()
            if (n <= 0) throw HttpError(400, "Connection closed.")
            head += buf.copyOf(n)
            end = indexOf(head, "\r\n\r\n".encodeToByteArray())
            if (end < 0 && head.size > 65536) throw HttpError(431, "Headers too large.")
        }
        val lines = head.copyOf(end).decodeToString().split("\r\n")
        val (method, target) = lines[0].split(' ').let { if (it.size < 3) throw HttpError(400, "Bad request line.") else it[0] to it[1] }
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len < 0) throw HttpError(400, "Bad Content-Length.")
        if (len > 30 shl 20) throw HttpError(413, "That file is too large (limit 30 MB).")
        var body = head.copyOfRange(end + 4, head.size)
        while (body.size < len) {
            val n = buf.usePinned { recv(c, it.addressOf(0), minOf(buf.size, len - body.size).convert(), 0) }.toInt()
            if (n <= 0) throw HttpError(400, "Body cut short.")
            body += buf.copyOf(n)
        }
        val path = target.substringBefore('?')
        val query = target.substringAfter('?', "").split('&').filter { it.isNotEmpty() }.associate { kv ->
            decode(kv.substringBefore('=')) to decode(kv.substringAfter('=', ""))
        }
        return Request(method, decode(path), query, headers, body.copyOf(len))
    }

    private fun write(c: Int, r: Response) {
        val bytes = r.file?.let { try { it.readBytes() } catch (_: Exception) { null } } ?: r.body
        val sb = StringBuilder("HTTP/1.1 ${r.code} ${reason(r.code)}\r\nContent-Type: ${r.type}\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\nCache-Control: no-store\r\n")
        for ((k, v) in r.headers) sb.append("$k: $v\r\n")
        sb.append("\r\n")
        sendAll(c, sb.toString().encodeToByteArray()); sendAll(c, bytes)
    }

    private fun sendAll(c: Int, b: ByteArray) {
        var off = 0
        while (off < b.size) {
            val n = b.usePinned { send(c, it.addressOf(off), (b.size - off).convert(), MSG_NOSIGNAL) }.toInt()
            if (n <= 0) return
            off += n
        }
    }

    private fun reason(code: Int) = when (code) { 200 -> "OK"; 302 -> "Found"; 400 -> "Bad Request"; 401 -> "Unauthorized"; 403 -> "Forbidden"; 404 -> "Not Found"; 413 -> "Payload Too Large"; 501 -> "Not Implemented"; else -> "Error" }

    companion object {
        private val ALPHABET = "abcdefghijkmnpqrstuvwxyz23456789"
        /** A random password / key from the system's cryptographic source (/dev/urandom; never Kotlin's Random, which can be guessed). */
        fun token(n: Int): String {
            val f = platform.posix.fopen("/dev/urandom", "rb") ?: error("no /dev/urandom")
            val out = StringBuilder()
            try {
                val b = ByteArray(1)
                while (out.length < n) {
                    b.usePinned { platform.posix.fread(it.addressOf(0), 1u, 1u, f) }
                    val v = b[0].toInt() and 0xff
                    if (v < 256 - 256 % ALPHABET.length) out.append(ALPHABET[v % ALPHABET.length]) // no bias
                }
            } finally { platform.posix.fclose(f) }
            return out.toString()
        }
        /** Compares without stopping at the first difference (no timing hint about how much was right). */
        fun same(a: String, b: String): Boolean {
            var d = a.length xor b.length
            for (i in 0 until maxOf(a.length, b.length)) d = d or (a.getOrElse(i) { ' ' }.code xor b.getOrElse(i) { ' ' }.code)
            return d == 0
        }

        fun indexOf(h: ByteArray, n: ByteArray): Int {
            outer@ for (i in 0..h.size - n.size) { for (j in n.indices) if (h[i + j] != n[j]) continue@outer; return i }
            return -1
        }

        /** %XX and + in URLs. */
        fun decode(s: String): String {
            if (!s.contains('%') && !s.contains('+')) return s
            val out = ArrayList<Byte>()
            var i = 0
            while (i < s.length) {
                val c = s[i]
                val hex = if (c == '%' && i + 2 < s.length) s.substring(i + 1, i + 3).toIntOrNull(16) else null
                when {
                    hex != null -> { out += hex.toByte(); i += 3 }
                    c == '+' -> { out += ' '.code.toByte(); i++ }
                    else -> { c.toString().encodeToByteArray().forEach { out += it }; i++ }
                }
            }
            return out.toByteArray().decodeToString()
        }

        fun base64(s: String): String? {
            val tbl = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
            val out = ArrayList<Byte>(); var buf = 0; var bits = 0
            for (c in s) {
                if (c == '=') break
                val v = tbl.indexOf(c); if (v < 0) return null
                buf = (buf shl 6) or v; bits += 6
                if (bits >= 8) { bits -= 8; out += ((buf shr bits) and 0xff).toByte() }
            }
            return out.toByteArray().decodeToString()
        }
    }
}
