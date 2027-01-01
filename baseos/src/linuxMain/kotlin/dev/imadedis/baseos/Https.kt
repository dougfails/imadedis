package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.io.withLock
import dev.imadedis.scrape.Http
import kotlinx.cinterop.*
import platform.posix.*

/**
 * HTTP and HTTPS for the scraper on BaseOS: plain sockets, TLS through BaseOS's own OpenSSL 3
 * (libssl.so.3, found with dlopen like the other system libraries), certificates checked against
 * /etc/ssl/certs/ca-certificates.crt and the host name. HTTP/1.1 keep-alive (one connection kept per server); bodies by
 * Content-Length, chunked or to the end; up to 5 redirects. One request at a time per call, any
 * thread (each request has its own connection and TLS session).
 */
class Https(private val agent: String = "IMadeDis") : Http {
    class HttpFailure(message: String) : Exception(message)
    private companion object { const val IDLE_MS = 15_000L }

    override fun get(url: String): Http.Resp {
        val out = Sink.Memory()
        val code = fetch(url, out)
        return Http.Resp(code, out.bytes())
    }

    override fun download(url: String, to: File): Int {
        to.parentFile?.mkdirs()
        val tmp = File(to.parentFile!!, ".${to.name}.part")
        val sink = Sink.ToFile(tmp.path)
        val code = try { fetch(url, sink) } finally { sink.close() }
        if (code != 200) { tmp.delete(); return code }
        if (tmp.length() == 0L) { tmp.delete(); return 204 }
        if (!tmp.renameTo(to)) { tmp.copyTo(to, overwrite = true); tmp.delete() }
        return 200
    }

    /**
     * One open connection kept per server (keep-alive): every new TLS connection costs ~0.5 s on the RG SP
     * (handshake with a server in France), which was most of a small picture's download time.
     */
    private val idle = HashMap<String, Conn>()
    private val idleLock = dev.imadedis.io.Lock()
    private fun take(key: String): Conn? = idleLock.withLock {
        val c = idle.remove(key) ?: return@withLock null
        if (dev.imadedis.io.currentTimeMillis() - c.idleSince > IDLE_MS) { c.close(); null } else c
    }
    private fun giveBack(key: String, c: Conn) = idleLock.withLock {
        c.idleSince = dev.imadedis.io.currentTimeMillis()
        idle.put(key, c)?.close()
    }
    /** Lets go of the kept connections (a run ended). */
    fun closeIdle() = idleLock.withLock { idle.values.forEach { it.close() }; idle.clear() }

    /** Fetches `url` (following redirects); the body of a 200 goes to `sink`. Returns the final status code. */
    private fun fetch(url0: String, sink: Sink): Int {
        var url = url0
        repeat(6) {
            val u = Parsed.of(url) ?: throw HttpFailure("bad URL")
            val key = "${u.tls}:${u.host}:${u.port}"
            var conn = take(key)
            var reused = conn != null
            if (conn == null) conn = Conn.open(u.host, u.port, u.tls)
            var keep = false
            try {
                // a kept connection the server has closed meanwhile fails at once: one more go on a new one
                val head = try { ask(conn, u) } catch (e: HttpFailure) {
                    if (!reused) throw e
                    conn.close(); conn = Conn.open(u.host, u.port, u.tls); reused = false
                    ask(conn, u)
                }
                val (status, headers, http11) = head
                val r = conn.reader
                val chunked = headers["transfer-encoding"]?.contains("chunked", ignoreCase = true) == true
                val length = headers["content-length"]?.toLongOrNull()
                if (status in 300..399 && headers["location"] != null) {
                    // read past the redirect's body so the connection can carry the next request
                    if (chunked) { while (true) { val n = r.line().substringBefore(';').trim().toLongOrNull(16) ?: throw HttpFailure("bad chunk"); if (n == 0L) break; r.copy(n, Sink.Discard); r.line() }; r.trailers() }
                    else if (length != null) r.copy(length, Sink.Discard)
                    keep = http11 && (chunked || length != null) && headers["connection"]?.equals("close", true) != true
                    url = resolve(u, headers.getValue("location")); return@repeat
                }
                // error bodies go to memory too (short texts like ScreenScraper's "Erreur ..."); downloads only keep a 200
                val target = if (status == 200 || sink is Sink.Memory) sink else Sink.Discard
                when {
                    chunked -> { while (true) {
                        val n = r.line().substringBefore(';').trim().toLongOrNull(16) ?: throw HttpFailure("bad chunk")
                        if (n == 0L) break
                        r.copy(n, target); r.line()
                    }; r.trailers() }
                    length != null -> r.copy(length, target)
                    else -> r.copyToEnd(target)
                }
                keep = http11 && (chunked || length != null) && headers["connection"]?.equals("close", true) != true
                return status
            } finally { if (keep) giveBack(key, conn) else conn.close() }
        }
        throw HttpFailure("too many redirects")
    }

    /** Sends the request and reads the status line and headers. */
    private fun ask(conn: Conn, u: Parsed): Triple<Int, Map<String, String>, Boolean> {
        conn.write("GET ${u.path} HTTP/1.1\r\nHost: ${u.host}\r\nUser-Agent: $agent\r\nAccept-Encoding: identity\r\nConnection: keep-alive\r\n\r\n".encodeToByteArray())
        val r = conn.reader
        val first = r.line()
        val status = first.split(' ').getOrNull(1)?.toIntOrNull() ?: throw HttpFailure("bad reply")
        val headers = HashMap<String, String>()
        while (true) {
            val l = r.line()
            if (l.isEmpty()) break
            val i = l.indexOf(':'); if (i > 0) headers[l.substring(0, i).trim().lowercase()] = l.substring(i + 1).trim()
        }
        return Triple(status, headers, first.startsWith("HTTP/1.1"))
    }

    private fun resolve(base: Parsed, loc: String) = when {
        loc.startsWith("http://") || loc.startsWith("https://") -> loc
        loc.startsWith("//") -> (if (base.tls) "https:" else "http:") + loc
        loc.startsWith("/") -> (if (base.tls) "https://" else "http://") + base.host + (if (base.port != (if (base.tls) 443 else 80)) ":${base.port}" else "") + loc
        else -> (if (base.tls) "https://" else "http://") + base.host + base.path.substringBeforeLast('/') + "/" + loc
    }

    private class Parsed(val tls: Boolean, val host: String, val port: Int, val path: String) {
        companion object {
            fun of(url: String): Parsed? {
                val tls = url.startsWith("https://")
                if (!tls && !url.startsWith("http://")) return null
                val rest = url.substringAfter("://")
                val hostPort = rest.substringBefore('/')
                val path = "/" + rest.substringAfter('/', "")
                val host = hostPort.substringBefore(':')
                val port = hostPort.substringAfter(':', "").toIntOrNull() ?: if (tls) 443 else 80
                return if (host.isEmpty()) null else Parsed(tls, host, port, path)
            }
        }
    }

    // ---------------------------------------------------------------- where a body goes
    private sealed class Sink {
        abstract fun put(b: ByteArray, n: Int)
        class Memory : Sink() {
            private var buf = ByteArray(1 shl 14); private var size = 0
            override fun put(b: ByteArray, n: Int) {
                if (size + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, size + n))
                b.copyInto(buf, size, 0, n); size += n
            }
            fun bytes() = buf.copyOf(size)
        }
        class ToFile(path: String) : Sink() {
            private val f = fopen(path, "wb") ?: throw HttpFailure("cannot write $path")
            private var open = true
            override fun put(b: ByteArray, n: Int) { b.usePinned { if (fwrite(it.addressOf(0), 1u, n.convert(), f).toInt() != n) throw HttpFailure("write failed") } }
            fun close() { if (open) { fclose(f); open = false } }
        }
        object Discard : Sink() { override fun put(b: ByteArray, n: Int) {} }
    }

    // ---------------------------------------------------------------- reading a reply
    private class Reader(private val c: Conn) {
        private val buf = ByteArray(1 shl 16)
        private var pos = 0; private var end = 0
        private fun fill(): Boolean { if (pos < end) return true; pos = 0; end = c.read(buf); return end > 0 }
        fun line(): String {
            val sb = ArrayList<Byte>()
            while (true) {
                if (!fill()) throw HttpFailure("connection closed")
                val b = buf[pos++]
                if (b == '\n'.code.toByte()) break
                if (b != '\r'.code.toByte()) sb += b
                if (sb.size > 16384) throw HttpFailure("line too long")
            }
            return sb.toByteArray().decodeToString()
        }
        fun copy(n0: Long, s: Sink) {
            var n = n0
            while (n > 0) {
                if (!fill()) throw HttpFailure("reply cut short")
                val k = minOf((end - pos).toLong(), n).toInt()
                if (pos == 0) s.put(buf, k) else s.put(buf.copyOfRange(pos, pos + k), k)
                pos += k; n -= k
            }
        }
        /** The lines after a chunked body's last chunk, up to the empty one. */
        fun trailers() { while (line().isNotEmpty()) {} }
        fun copyToEnd(s: Sink) {
            while (fill()) { val k = end - pos; if (pos == 0) s.put(buf, k) else s.put(buf.copyOfRange(pos, end), k); pos = end }
        }
    }

    // ---------------------------------------------------------------- a connection (TCP, maybe TLS)
    private class Conn(private val fd: Int, private val ssl: COpaquePointer?) {
        /** Kept with the connection: bytes read ahead belong to the next reply. */
        val reader by lazy { Reader(this) }
        var idleSince = 0L
        fun write(b: ByteArray) {
            var off = 0
            while (off < b.size) {
                val n = b.usePinned { p ->
                    if (ssl != null) Ssl.write!!(ssl, p.addressOf(off), b.size - off)
                    else send(fd, p.addressOf(off), (b.size - off).convert(), MSG_NOSIGNAL).toInt()
                }
                if (n <= 0) throw HttpFailure("send failed")
                off += n
            }
        }
        /** Bytes read into `b`; 0 at the end of the reply. */
        fun read(b: ByteArray): Int {
            val n = b.usePinned { p -> if (ssl != null) Ssl.read!!(ssl, p.addressOf(0), b.size) else recv(fd, p.addressOf(0), b.size.convert(), 0).toInt() }
            if (n > 0) return n
            if (ssl != null) {
                // a clean close (6) or the server just dropping the connection after the reply both end it
                val e = Ssl.getError!!(ssl, n)
                if (e == 6 || e == 5 || n == 0) return 0
                throw HttpFailure("TLS read failed ($e)")
            }
            if (n < 0) throw HttpFailure("receive failed (errno $errno)")
            return 0
        }
        fun close() {
            if (ssl != null) { Ssl.shutdown?.invoke(ssl); Ssl.free?.invoke(ssl) }
            close(fd)
        }

        companion object {
            fun open(host: String, port: Int, tls: Boolean): Conn {
                val fd = connect(host, port)
                if (!tls) return Conn(fd, null)
                val ssl = try { Ssl.handshake(fd, host) } catch (e: Throwable) { close(fd); throw e }
                return Conn(fd, ssl)
            }

            private fun connect(host: String, port: Int): Int = memScoped {
                val hints = alloc<addrinfo>().apply { ai_family = AF_UNSPEC; ai_socktype = SOCK_STREAM }
                val res = alloc<CPointerVar<addrinfo>>()
                val rc = getaddrinfo(host, port.toString(), hints.ptr, res.ptr)
                if (rc != 0) throw HttpFailure("cannot find $host (${gai_strerror(rc)?.toKString()})")
                try {
                    var ai = res.value
                    var lastErr = 0
                    while (ai != null) {
                        val a = ai.pointed
                        val fd = socket(a.ai_family, a.ai_socktype or SOCK_CLOEXEC, a.ai_protocol)
                        if (fd >= 0) {
                            // Linux applies the send timeout to connect() as well
                            val tv = alloc<timeval>().apply { tv_sec = 20; tv_usec = 0 }
                            setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, tv.ptr, sizeOf<timeval>().convert())
                            tv.tv_sec = 60
                            setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
                            if (connect(fd, a.ai_addr, a.ai_addrlen) == 0) return fd
                            lastErr = errno
                            close(fd)
                        }
                        ai = a.ai_next
                    }
                    throw HttpFailure("cannot connect to $host (errno $lastErr)")
                } finally { freeaddrinfo(res.value) }
            }
        }
    }

    /** BaseOS's OpenSSL 3, by dlopen. One client context for the program (OpenSSL's contexts are thread-safe). */
    private object Ssl {
        private const val CA = "/etc/ssl/certs/ca-certificates.crt"
        private val lib: COpaquePointer? = dlopen("libssl.so.3", RTLD_NOW) ?: dlopen("libssl.so", RTLD_NOW)
        private fun <F : Function<*>> fn(name: String): CPointer<CFunction<F>>? = lib?.let { dlsym(it, name)?.reinterpret() }
        private val method = fn<() -> COpaquePointer?>("TLS_client_method")
        private val ctxNew = fn<(COpaquePointer?) -> COpaquePointer?>("SSL_CTX_new")
        private val loadCa = fn<(COpaquePointer?, CPointer<ByteVar>?, CPointer<ByteVar>?) -> Int>("SSL_CTX_load_verify_locations")
        private val defaultCa = fn<(COpaquePointer?) -> Int>("SSL_CTX_set_default_verify_paths")
        private val setVerify = fn<(COpaquePointer?, Int, COpaquePointer?) -> Unit>("SSL_CTX_set_verify")
        private val sslNew = fn<(COpaquePointer?) -> COpaquePointer?>("SSL_new")
        private val setFd = fn<(COpaquePointer?, Int) -> Int>("SSL_set_fd")
        private val ctrl = fn<(COpaquePointer?, Int, Long, COpaquePointer?) -> Long>("SSL_ctrl")
        private val set1Host = fn<(COpaquePointer?, CPointer<ByteVar>?) -> Int>("SSL_set1_host")
        private val connect = fn<(COpaquePointer?) -> Int>("SSL_connect")
        private val verifyResult = fn<(COpaquePointer?) -> Long>("SSL_get_verify_result")
        val read = fn<(COpaquePointer?, COpaquePointer?, Int) -> Int>("SSL_read")
        val write = fn<(COpaquePointer?, COpaquePointer?, Int) -> Int>("SSL_write")
        val getError = fn<(COpaquePointer?, Int) -> Int>("SSL_get_error")
        val shutdown = fn<(COpaquePointer?) -> Int>("SSL_shutdown")
        val free = fn<(COpaquePointer?) -> Unit>("SSL_free")

        private val ctx: COpaquePointer? by lazy {
            val c = ctxNew?.invoke(method?.invoke()) ?: return@lazy null
            val ok = memScoped { loadCa?.invoke(c, CA.cstr.ptr, null) == 1 } || defaultCa?.invoke(c) == 1
            if (!ok) Log.i("https: no CA certificates")
            setVerify?.invoke(c, 1 /* SSL_VERIFY_PEER */, null)
            c
        }

        fun handshake(fd: Int, host: String): COpaquePointer {
            val c = ctx ?: throw HttpFailure("TLS is not available (libssl.so.3)")
            val s = sslNew!!(c) ?: throw HttpFailure("TLS setup failed")
            memScoped {
                setFd!!(s, fd)
                // SNI (SSL_set_tlsext_host_name is a macro: SSL_ctrl 55, name type 0) and the name the certificate must carry
                ctrl!!(s, 55, 0L, host.cstr.ptr)
                set1Host!!(s, host.cstr.ptr)
            }
            if (connect!!(s) != 1) {
                val v = verifyResult?.invoke(s) ?: -1
                free?.invoke(s)
                throw HttpFailure(if (v != 0L) "certificate not trusted for $host ($v)" else "TLS handshake with $host failed")
            }
            return s
        }
    }
}
