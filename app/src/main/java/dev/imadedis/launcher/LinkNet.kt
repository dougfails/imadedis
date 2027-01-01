package dev.imadedis.launcher

import android.content.Context
import android.net.wifi.WifiManager
import dev.imadedis.Log
import dev.imadedis.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.ServerSocket
import java.net.Socket
import kotlin.concurrent.thread

/**
 * Android's network side of built-in sync ([LinkSync] does the rest), the same protocol as the Linux
 * builds' LinkNet: a small HTTP listener for paired devices' sealed requests (port 8124), the client
 * for ours, and the local network announcements (UDP 8125, broadcast and multicast 239.255.42.99).
 */
object LinkNet {
    private const val TAG = "IMadeDisLink"
    private const val LIMIT = 32 shl 20
    const val DISCOVERY_PORT = 8125
    private const val GROUP = "239.255.42.99"

    private fun readMessage(input: InputStream): Triple<String, Map<String, String>, ByteArray>? {
        val head = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read(); if (b < 0) return null
            head.write(b); last4 = (last4 shl 8) or b
            if (last4 == 0x0d0a0d0a) break
            if (head.size() > 16384) return null
        }
        val lines = head.toString("ISO-8859-1").trimEnd().split("\r\n")
        val headers = lines.drop(1).mapNotNull { l -> l.indexOf(':').takeIf { it > 0 }?.let { l.substring(0, it).trim().lowercase() to l.substring(it + 1).trim() } }.toMap()
        val len = headers["content-length"]?.toIntOrNull() ?: 0
        if (len < 0 || len > LIMIT) return null
        val body = ByteArray(len); var got = 0
        while (got < len) { val n = input.read(body, got, len - got); if (n < 0) return null; got += n }
        return Triple(lines[0], headers, body)
    }

    // ---------------------------------------------------------------- the listener
    class Server(private val port: Int, private val handle: (op: String, from: String, body: ByteArray, remote: String) -> ByteArray) {
        @Volatile var running = false; private set
        private var socket: ServerSocket? = null

        fun start(): Boolean {
            if (running) return true
            val s = try { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(port)) } } catch (e: Exception) { Log.w(TAG, "port $port: $e"); return false }
            socket = s; running = true
            thread(name = "link-server", isDaemon = true) {
                while (running) {
                    val c = try { s.accept() } catch (_: Exception) { break }
                    thread(name = "link-req", isDaemon = true) { c.use { serve(it) } }
                }
            }
            return true
        }

        fun stop() { running = false; try { socket?.close() } catch (_: Exception) {}; socket = null }

        private fun serve(c: Socket) {
            try {
                c.soTimeout = 30_000
                val (first, headers, body) = readMessage(BufferedInputStream(c.getInputStream())) ?: return
                val parts = first.split(' ')
                val op = parts.getOrNull(1)?.takeIf { parts[0] == "POST" && it.startsWith("/link/") }?.removePrefix("/link/")
                val (code, out) = if (op == null) 404 to ByteArray(0) else try {
                    200 to handle(op, headers["x-imd-from"].orEmpty(), body, c.inetAddress.hostAddress ?: "")
                } catch (e: LinkSync.LinkError) { e.code to (e.message ?: "").toByteArray() }
                catch (e: Exception) { 400 to (e.message ?: "").toByteArray() }
                val o = c.getOutputStream()
                o.write("HTTP/1.1 $code X\r\nContent-Type: application/octet-stream\r\nContent-Length: ${out.size}\r\nConnection: close\r\n\r\n".toByteArray())
                o.write(out); o.flush()
            } catch (e: Exception) { Log.w(TAG, "request: $e") }
        }
    }

    // ---------------------------------------------------------------- the client
    val client = LinkSync.Transport { address, op, from, body ->
        val host = address.substringBeforeLast(':'); val port = address.substringAfterLast(':').toIntOrNull() ?: LinkSync.PORT
        Socket().use { s ->
            s.connect(InetSocketAddress(host, port), 5_000); s.soTimeout = 30_000
            val o = s.getOutputStream()
            o.write("POST /link/$op HTTP/1.1\r\nHost: $host\r\nX-IMD-From: $from\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n".toByteArray())
            o.write(body); o.flush()
            val (first, _, reply) = readMessage(BufferedInputStream(s.getInputStream())) ?: throw LinkSync.LinkError(0, "no reply")
            val code = first.split(' ').getOrNull(1)?.toIntOrNull() ?: 0
            if (code != 200) throw LinkSync.LinkError(code, String(reply).ifEmpty { "error $code" })
            reply
        }
    }

    // ---------------------------------------------------------------- finding each other
    class Found(val id: String, val name: String, val address: String, val seenAt: Long)

    /** Announces this device every 2 s and collects the others' announcements, while running (Wi-Fi multicast held meanwhile). */
    class Discovery(private val ctx: Context, private val id: () -> String, private val name: () -> String, private val port: Int) {
        @Volatile var running = false; private set
        private val found = HashMap<String, Found>()
        private var socket: MulticastSocket? = null
        private var lock: WifiManager.MulticastLock? = null

        fun nearby(): List<Found> = synchronized(found) { val now = System.currentTimeMillis(); found.values.filter { now - it.seenAt < 10_000 }.sortedBy { it.name } }

        fun start() {
            if (running) return
            val s = try {
                MulticastSocket(null).apply { reuseAddress = true; broadcast = true; soTimeout = 1000; bind(InetSocketAddress(DISCOVERY_PORT)) }
            } catch (e: Exception) { Log.w(TAG, "discovery: $e"); return }
            try { @Suppress("DEPRECATION") s.joinGroup(InetAddress.getByName(GROUP)) } catch (e: Exception) { Log.w(TAG, "multicast: $e") }
            lock = (ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("imadedis-link").apply { setReferenceCounted(false); acquire() }
            socket = s; running = true
            thread(name = "link-discovery", isDaemon = true) { loop(s) }
        }

        fun stop() {
            running = false
            try { socket?.close() } catch (_: Exception) {}; socket = null
            try { lock?.release() } catch (_: Exception) {}; lock = null
        }

        private fun loop(s: MulticastSocket) {
            var lastSend = 0L
            val buf = ByteArray(1024)
            while (running) {
                if (System.currentTimeMillis() - lastSend > 2000) { lastSend = System.currentTimeMillis(); announce(s) }
                val p = DatagramPacket(buf, buf.size)
                try { s.receive(p) } catch (_: java.net.SocketTimeoutException) { continue } catch (_: Exception) { if (!running) break; continue }
                val text = String(p.data, 0, p.length)
                if (!text.startsWith("IMD1 ")) continue
                val o = try { JSONObject(text.removePrefix("IMD1 ")) } catch (_: Exception) { continue }
                val pid = o.optString("id")
                if (pid.isEmpty() || pid == id()) continue
                val addr = (p.address?.hostAddress ?: continue) + ":" + o.optInt("port", LinkSync.PORT)
                synchronized(found) { found[pid] = Found(pid, o.optString("name").take(60), addr, System.currentTimeMillis()) }
            }
        }

        private fun announce(s: MulticastSocket) {
            val msg = ("IMD1 " + JSONObject().put("id", id()).put("name", name()).put("port", port).toString()).toByteArray()
            for (dest in listOf("255.255.255.255", GROUP)) try {
                s.send(DatagramPacket(msg, msg.size, InetAddress.getByName(dest), DISCOVERY_PORT))
            } catch (_: Exception) {}
        }
    }
}
