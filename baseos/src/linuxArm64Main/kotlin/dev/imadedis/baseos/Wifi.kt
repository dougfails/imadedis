package dev.imadedis.baseos

import kotlinx.cinterop.*
import platform.posix.*

/**
 * Wi-Fi networks through wpa_supplicant's own tool (wpa_cli on its control socket), as Slot /
 * Fragile do: scan, list, join (saved to the config in use, so every front end on the card knows
 * the network), and the current connection.
 */
actual object Wifi {
    actual class Network(actual val ssid: String, actual val signal: Int, actual val secured: Boolean)
    actual class Status(actual val ssid: String?, actual val ip: String?, actual val state: String?)

    private const val CLI = "wpa_cli -p /var/run/wpa_supplicant -i wlan0"

    /** A command's output (popen). */
    fun run(cmd: String): String {
        val f = popen("$cmd 2>/dev/null", "r") ?: return ""
        val sb = StringBuilder()
        memScoped {
            val buf = allocArray<ByteVar>(1024)
            while (fgets(buf, 1024, f) != null) sb.append(buf.toKString())
        }
        pclose(f)
        return sb.toString()
    }

    actual fun status(): Status {
        val m = run("$CLI status").lines().mapNotNull { l -> l.split('=', limit = 2).takeIf { it.size == 2 }?.let { it[0] to it[1] } }.toMap()
        return Status(m["ssid"], m["ip_address"], m["wpa_state"])
    }

    /** Scan (about 2.5 s) and list what was seen, strongest first, one entry per name. */
    actual fun scan(): List<Network> {
        run("$CLI scan"); usleep(2_500_000u)
        return run("$CLI scan_results").lines().drop(1).mapNotNull { l ->
            val p = l.split('\t')
            if (p.size < 5 || p[4].isBlank()) null
            else Network(unescape(p[4]), p[2].toIntOrNull() ?: -100, p[3].contains("WPA") || p[3].contains("WEP") || p[3].contains("SAE"))
        }.groupBy { it.ssid }.map { (_, v) -> v.maxBy { it.signal } }.sortedByDescending { it.signal }
    }

    /** Networks the config already knows (joined before, here or in Fragile). */
    actual fun known(): Map<String, Int> = run("$CLI list_networks").lines().drop(1).mapNotNull { l ->
        val p = l.split('\t'); if (p.size >= 2) unescape(p[1]) to (p[0].toIntOrNull() ?: return@mapNotNull null) else null
    }.toMap()

    /** Join a network: a known one by its entry, else a new entry with `password` (null = open), saved to the config. */
    actual fun join(ssid: String, password: String?): Boolean {
        known()[ssid]?.let { id ->
            if (password == null) { run("$CLI select_network $id"); run("$CLI save_config"); return true }
            run("$CLI remove_network $id")
        }
        val id = run("$CLI add_network").trim().lines().lastOrNull()?.trim()?.toIntOrNull() ?: return false
        run("$CLI set_network $id ssid ${q("\"" + ssid + "\"")}")
        if (password == null) run("$CLI set_network $id key_mgmt NONE")
        else run("$CLI set_network $id psk ${q("\"" + password + "\"")}")
        run("$CLI enable_network $id"); run("$CLI select_network $id"); run("$CLI save_config")
        return true
    }

    /** wpa_cli prints non-ASCII names as \xNN bytes. */
    private fun unescape(s: String): String {
        if (!s.contains("\\x")) return s
        val out = ArrayList<Byte>()
        var i = 0
        while (i < s.length) {
            val hex = if (s.startsWith("\\x", i) && i + 4 <= s.length) s.substring(i + 2, i + 4).toIntOrNull(16) else null
            if (hex != null) { out += hex.toByte(); i += 4; continue }
            s.substring(i, i + 1).encodeToByteArray().forEach { out += it }; i++
        }
        return out.toByteArray().decodeToString()
    }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
}

