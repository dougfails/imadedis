package dev.imadedis.baseos

import dev.imadedis.io.Lock
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.io.startThread
import dev.imadedis.io.withLock
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.LinkSync
import kotlinx.cinterop.*
import platform.posix.*

/**
 * The network side of built-in sync on the Linux builds ([LinkSync] does the rest): a small HTTP
 * listener for paired devices' sealed requests (port 8124), the client for ours, and the local
 * network announcements that let IMadeDis installs find each other (UDP 8125, broadcast and a
 * multicast group). Everything is close-on-exec (RetroArch is exec'd in IMadeDis's place on BaseOS).
 */
@OptIn(ExperimentalForeignApi::class)
object LinkNet {
    fun env(name: String): String? = getenv(name)?.toKString()
    private fun htons(p: Int): UShort = (((p shr 8) and 0xff) or ((p and 0xff) shl 8)).toUShort()

    private fun ipOf(a: sockaddr_in): String {
        val v = a.sin_addr.s_addr.toInt() // network order in memory: first byte first
        return "${v and 0xff}.${(v shr 8) and 0xff}.${(v shr 16) and 0xff}.${(v shr 24) and 0xff}"
    }

    private fun sendAll(c: Int, b: ByteArray): Boolean {
        var off = 0
        while (off < b.size) {
            val n = b.usePinned { send(c, it.addressOf(off), (b.size - off).convert(), MSG_NOSIGNAL) }.toInt()
            if (n <= 0) return false
            off += n
        }
        return true
    }

    private fun timeouts(fd: Int, secs: Int) = memScoped {
        val tv = alloc<timeval>().apply { tv_sec = secs.convert(); tv_usec = 0 }
        setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, tv.ptr, sizeOf<timeval>().convert())
        setsockopt(fd, SOL_SOCKET, SO_SNDTIMEO, tv.ptr, sizeOf<timeval>().convert())
    }

    /** Reads an HTTP message (request or reply): first line, lower-case headers, body by Content-Length. */
    private fun readMessage(c: Int, limit: Int): Triple<String, Map<String, String>, ByteArray>? {
        val buf = ByteArray(65536)
        var head = ByteArray(0); var end = -1
        while (end < 0) {
            val n = buf.usePinned { recv(c, it.addressOf(0), buf.size.convert(), 0) }.toInt()
            if (n <= 0) return null
            head += buf.copyOf(n)
            end = (0..head.size - 4).firstOrNull { head[it] == 13.toByte() && head[it + 1] == 10.toByte() && head[it + 2] == 13.toByte() && head[it + 3] == 10.toByte() } ?: -1
            if (end < 0 && head.size > 16384) return null
        }
        val lines = head.copyOf(end).decodeToString().split("\r\n")
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len < 0 || len > limit) return null
        var body = head.copyOfRange(end + 4, head.size)
        while (body.size < len) {
            val n = buf.usePinned { recv(c, it.addressOf(0), minOf(buf.size, len - body.size).convert(), 0) }.toInt()
            if (n <= 0) return null
            body += buf.copyOf(n)
        }
        return Triple(lines[0], headers, body.copyOf(len))
    }

    private const val LIMIT = 32 shl 20

    // ---------------------------------------------------------------- the listener
    class Server(private val port: Int, private val handle: (op: String, from: String, body: ByteArray, remote: String) -> ByteArray) {
        @kotlin.concurrent.Volatile var running = false; private set
        private var fd = -1

        fun start(): Boolean {
            if (running) return true
            val s = socket(AF_INET, SOCK_STREAM or SOCK_CLOEXEC, 0)
            if (s < 0) return false
            val ok = memScoped {
                val one = alloc<IntVar>(); one.value = 1
                setsockopt(s, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
                val a = alloc<sockaddr_in>(); a.sin_family = AF_INET.convert(); a.sin_port = htons(port); a.sin_addr.s_addr = 0u
                bind(s, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0 && listen(s, 8) == 0
            }
            if (!ok) { Log.i("link: port $port not available (errno $errno)"); close(s); return false }
            fd = s; running = true
            startThread("link-server") { loop(s) }
            Log.i("link: listening on $port")
            return true
        }

        fun stop() {
            if (!running) return
            running = false; shutdown(fd, SHUT_RDWR); close(fd); fd = -1
        }

        private fun loop(s: Int) {
            while (running) {
                val (c, remote) = memScoped {
                    val a = alloc<sockaddr_in>(); val l = alloc<socklen_tVar>(); l.value = sizeOf<sockaddr_in>().convert()
                    val c = accept(s, a.ptr.reinterpret(), l.ptr)
                    c to ipOf(a)
                }
                if (c < 0) { if (!running) break; continue }
                fcntl(c, F_SETFD, FD_CLOEXEC)
                // each request on a thread of its own, so a slow peer doesn't hold up the next
                startThread("link-req") {
                    try { serve(c, remote) } catch (e: Throwable) { Log.i("link: $e") } finally { close(c) }
                }
            }
        }

        private fun serve(c: Int, remote: String) {
            timeouts(c, 30)
            val (first, headers, body) = readMessage(c, LIMIT) ?: return
            val parts = first.split(' ')
            val op = parts.getOrNull(1)?.takeIf { parts[0] == "POST" && it.startsWith("/link/") }?.removePrefix("/link/")
            val (code, out) = if (op == null) 404 to ByteArray(0) else try {
                200 to handle(op, headers["x-imd-from"].orEmpty(), body, remote)
            } catch (e: LinkSync.LinkError) { e.code to (e.message ?: "").encodeToByteArray() }
            catch (e: Exception) { 400 to (e.message ?: "").encodeToByteArray() }
            sendAll(c, ("HTTP/1.1 $code X\r\nContent-Type: application/octet-stream\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n").encodeToByteArray())
            sendAll(c, out)
        }
    }

    // ---------------------------------------------------------------- the client
    val client = LinkSync.Transport { address, op, from, body ->
        val host = address.substringBeforeLast(':'); val port = address.substringAfterLast(':').toIntOrNull() ?: LinkSync.PORT
        val c = connect(host, port)
        try {
            timeouts(c, 30)
            if (!sendAll(c, ("POST /link/$op HTTP/1.1\r\nHost: $host\r\nX-IMD-From: $from\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").encodeToByteArray()) || !sendAll(c, body))
                throw LinkSync.LinkError(0, "send failed")
            val (first, _, reply) = readMessage(c, LIMIT) ?: throw LinkSync.LinkError(0, "no reply")
            val code = first.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            if (code != 200) throw LinkSync.LinkError(code, reply.decodeToString().ifEmpty { "error $code" })
            reply
        } finally { close(c) }
    }

    private fun connect(host: String, port: Int): Int = memScoped {
        val hints = alloc<addrinfo>().apply { ai_family = AF_INET; ai_socktype = SOCK_STREAM }
        val res = alloc<CPointerVar<addrinfo>>()
        if (getaddrinfo(host, port.toString(), hints.ptr, res.ptr) != 0) throw LinkSync.LinkError(0, "cannot find $host")
        try {
            var ai = res.value
            while (ai != null) {
                val a = ai.pointed
                val fd = socket(a.ai_family, a.ai_socktype or SOCK_CLOEXEC, a.ai_protocol)
                if (fd >= 0) {
                    timeouts(fd, 5) // connect gives up after 5 s
                    if (connect(fd, a.ai_addr, a.ai_addrlen) == 0) return fd
                    close(fd)
                }
                ai = a.ai_next
            }
            throw LinkSync.LinkError(0, "cannot reach $host")
        } finally { freeaddrinfo(res.value) }
    }

    // ---------------------------------------------------------------- finding each other
    class Found(val id: String, val name: String, val address: String, val seenAt: Long)

    /** Announces this device every 2 s and collects the others' announcements, while running. */
    class Discovery(private val id: () -> String, private val name: () -> String, private val port: Int) {
        @kotlin.concurrent.Volatile var running = false; private set
        private val lock = Lock()
        private val found = HashMap<String, Found>()
        private var fd = -1

        /** Devices heard in the last 10 s. */
        fun nearby(): List<Found> = lock.withLock { val now = currentTimeMillis(); found.values.filter { now - it.seenAt < 10_000 }.sortedBy { it.name } }

        fun start() {
            if (running) return
            val s = socket(AF_INET, SOCK_DGRAM or SOCK_CLOEXEC, 0)
            if (s < 0) return
            val ok = memScoped {
                val one = alloc<IntVar>(); one.value = 1
                setsockopt(s, SOL_SOCKET, SO_REUSEADDR, one.ptr, sizeOf<IntVar>().convert())
                setsockopt(s, SOL_SOCKET, SO_BROADCAST, one.ptr, sizeOf<IntVar>().convert())
                val a = alloc<sockaddr_in>(); a.sin_family = AF_INET.convert(); a.sin_port = htons(DISCOVERY_PORT); a.sin_addr.s_addr = 0u
                val bound = bind(s, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) == 0
                val m = alloc<ip_mreq>(); m.imr_multiaddr.s_addr = GROUP; m.imr_interface.s_addr = 0u
                setsockopt(s, IPPROTO_IP, IP_ADD_MEMBERSHIP, m.ptr, sizeOf<ip_mreq>().convert())
                bound
            }
            if (!ok) { Log.i("link: discovery port $DISCOVERY_PORT not available"); close(s); return }
            timeouts(s, 1)
            fd = s; running = true
            startThread("link-discovery") { loop(s) }
        }

        fun stop() { if (!running) return; running = false; shutdown(fd, SHUT_RDWR); close(fd); fd = -1 }

        private fun loop(s: Int) {
            var lastSend = 0L
            val buf = ByteArray(1024)
            while (running) {
                if (currentTimeMillis() - lastSend > 2000) { lastSend = currentTimeMillis(); announce(s) }
                val (n, from) = memScoped {
                    val a = alloc<sockaddr_in>(); val l = alloc<socklen_tVar>(); l.value = sizeOf<sockaddr_in>().convert()
                    val n = buf.usePinned { recvfrom(s, it.addressOf(0), buf.size.convert(), 0, a.ptr.reinterpret(), l.ptr) }.toInt()
                    n to ipOf(a)
                }
                if (n <= 4) continue
                val text = buf.copyOf(n).decodeToString()
                if (!text.startsWith("IMD1 ")) continue
                val o = try { JSONObject(text.removePrefix("IMD1 ")) } catch (_: Exception) { continue }
                val pid = o.optString("id")
                if (pid.isEmpty() || pid == id()) continue
                lock.withLock { found[pid] = Found(pid, o.optString("name").take(60), "$from:${o.optInt("port", LinkSync.PORT)}", currentTimeMillis()) }
            }
        }

        private fun announce(s: Int) {
            val msg = ("IMD1 " + JSONObject().put("id", id()).put("name", name()).put("port", port).toString()).encodeToByteArray()
            for (dest in listOf(0xffffffffu, GROUP)) memScoped {
                val a = alloc<sockaddr_in>(); a.sin_family = AF_INET.convert(); a.sin_port = htons(DISCOVERY_PORT); a.sin_addr.s_addr = dest
                msg.usePinned { sendto(s, it.addressOf(0), msg.size.convert(), 0, a.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
            }
        }
    }

    const val DISCOVERY_PORT = 8125
    /** 239.255.42.99 in network order (an organisation-local multicast group). */
    private val GROUP: UInt = (239u or (255u shl 8) or (42u shl 16) or (99u shl 24))
}
