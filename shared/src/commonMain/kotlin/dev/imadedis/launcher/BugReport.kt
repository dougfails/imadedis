package dev.imadedis.launcher

import dev.imadedis.io.File
import dev.imadedis.io.Time
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.json.JSONObject

/**
 * Start Menu > About > Make a bug report, on every build, and IMadeDis Web's download: one plain-text
 * file the user reads and attaches to a GitHub issue themselves. Nothing is sent anywhere by IMadeDis.
 *
 * It holds the version, platform, device, the games folder's shape (systems and counts, no game
 * names), settings.json and the end of IMadeDis's log. Before it is saved, [scrub] takes out what
 * would say who or where the user is: the home folder's path (shown as ~), network addresses,
 * e-mail addresses, and settings whose names suggest a secret. Passwords and accounts are not in
 * settings.json in the first place (they live in app-private storage / the secrets folder).
 */
object BugReport {
    /** The GitHub page for a new bug report (the form in .github/ISSUE_TEMPLATE/bug_report.yml). */
    const val ISSUES_URL = "https://github.com/dougfails/imadedis/issues/new?template=bug_report.yml"
    /** The same, short enough for a menu. */
    const val ISSUES_SHORT = "github.com/dougfails/imadedis/issues"

    /** Most of the log that goes in (the end of it). */
    const val LOG_CHARS = 200_000

    class Facts(
        val version: String,
        /** "Android 13 (SDK 33)", "BaseOS 1.4.0", "Linux: Fedora Linux 45" ... */
        val platform: String,
        /** Maker and model as the system reports them. */
        val device: String,
        /** Anything else worth a line (screen size, language, free space ...). */
        val extra: List<Pair<String, String>> = emptyList(),
    )

    /** Systems with games: system name -> number of games, in shelf order. */
    class GamesShape(val folder: String?, val systems: List<Pair<String, Int>>, val esde: Boolean)

    fun fileName(now: Long = currentTimeMillis()): String {
        val p = Time.localParts(now)
        fun two(v: Int) = v.toString().padStart(2, '0')
        return "imadedis-bug-report-${p[0]}-${two(p[1])}-${two(p[2])}-${two(p[3])}${two(p[4])}${two(p[5])}.txt"
    }

    /** The report's text, already scrubbed. `homes`: paths to show as "~" (the user's home / storage root). */
    fun make(facts: Facts, data: IMadeDisData?, games: GamesShape?, log: String, homes: List<String>,
             now: Long = currentTimeMillis()): String {
        val p = Time.localParts(now)
        fun two(v: Int) = v.toString().padStart(2, '0')
        val sb = StringBuilder()
        sb.append("IMadeDis bug report\n")
        sb.append("Made: ${p[0]}-${two(p[1])}-${two(p[2])} ${two(p[3])}:${two(p[4])} (local time)\n")
        sb.append("Version: ${facts.version}\n")
        sb.append("Platform: ${facts.platform}\n")
        sb.append("Device: ${facts.device}\n")
        for ((k, v) in facts.extra) sb.append("$k: $v\n")

        sb.append("\n== Games ==\n")
        if (games == null) sb.append("Not read\n") else {
            sb.append("Games folder: ${games.folder ?: "none chosen"}\n")
            sb.append("ES-DE found: ${if (games.esde) "yes" else "no"}\n")
            sb.append("Systems with games: ${games.systems.size}, games: ${games.systems.sumOf { it.second }}\n")
            if (games.systems.isNotEmpty()) sb.append(games.systems.joinToString(", ") { "${it.first} ${it.second}" }).append('\n')
        }

        sb.append("\n== Settings (settings.json) ==\n")
        val settings = try { data?.settings() } catch (e: Exception) { null }
        if (settings == null) sb.append("Not read\n") else sb.append(safeSettings(settings).toString(2)).append('\n')

        sb.append("\n== Log (most recent last) ==\n")
        sb.append(if (log.length > LOG_CHARS) "[...]\n" + log.substring(log.length - LOG_CHARS).substringAfter('\n') else log)
        if (!sb.endsWith("\n")) sb.append('\n')
        return scrub(sb.toString(), homes)
    }

    private val SECRET = Regex("pass|secret|token|key$|account|user", RegexOption.IGNORE_CASE)
    /** Keys that are choices, not secrets, though their names match [SECRET]. */
    private val NOT_SECRET = setOf("keyboardKeys")

    /** settings.json with anything secret-looking replaced (nested objects too). */
    fun safeSettings(o: JSONObject): JSONObject {
        val out = JSONObject()
        for (k in o.keys()) {
            val v = o.opt(k)
            out.put(k, when {
                k !in NOT_SECRET && SECRET.containsMatchIn(k) -> "(hidden)"
                v is JSONObject -> safeSettings(v)
                else -> v
            })
        }
        return out
    }

    private val IPV4 = Regex("""(?<![\w.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?![\w.])""")
    private val IPV6 = Regex("""(?<![\w:])[0-9a-fA-F]{0,4}(?::[0-9a-fA-F]{0,4}){2,7}(?![\w:])""")
    private val EMAIL = Regex("""[\w.%+-]+@[\w-]+(\.[\w-]+)+""")
    private val HOME_DIR = Regex("""/home/[^/\s"']+""")

    /** Takes out home paths, network and e-mail addresses. 127.0.0.1 and 0.0.0.0 stay (they say nothing). */
    fun scrub(text: String, homes: List<String>): String {
        var t = text
        for (h in homes.filter { it.length > 1 }.sortedByDescending { it.length }) t = t.replace(h.trimEnd('/'), "~")
        t = HOME_DIR.replace(t, "~")
        t = EMAIL.replace(t, "(e-mail)")
        t = IPV4.replace(t) { m ->
            val parts = m.groupValues.drop(1).map { it.toInt() }
            when {
                parts.any { it > 255 } -> m.value
                m.value == "127.0.0.1" || m.value == "0.0.0.0" || m.value == "255.255.255.255" -> m.value
                else -> "(address)"
            }
        }
        // an IPv6 address has a hex letter or "::" (a time such as 12:30:45 has neither)
        t = IPV6.replace(t) { m -> val v = m.value
            if (v.any { it.isLetterOrDigit() } && ("::" in v || v.any { it in 'a'..'f' || it in 'A'..'F' })) "(address)" else v }
        return t
    }

    /** Saves the report in IMadeDis/bug-reports/ (older reports beyond the newest 5 removed). */
    fun save(data: IMadeDisData, text: String, now: Long = currentTimeMillis()): File {
        val dir = File(data.root, "bug-reports").also { it.mkdirs() }
        val f = File(dir, fileName(now))
        f.writeText(text)
        dir.listFiles()?.filter { it.name.startsWith("imadedis-bug-report-") }?.sortedByDescending { it.name }?.drop(5)?.forEach { it.delete() }
        return f
    }

    /** A log file that stays small: past `max` bytes it becomes <name>.1 (the older half kept once). */
    fun rotate(log: File, max: Long = 512_000) {
        if (log.exists() && log.length() > max) {
            val old = File(log.path + ".1")
            old.delete(); log.renameTo(old)
        }
    }

    /** The log's text for a report: the older file then the current one. */
    fun readLog(log: File): String {
        val old = File(log.path + ".1")
        return buildString {
            if (old.exists()) append(try { old.readText() } catch (e: Exception) { "" })
            if (log.exists()) append(try { log.readText() } catch (e: Exception) { "" })
        }
    }
}
