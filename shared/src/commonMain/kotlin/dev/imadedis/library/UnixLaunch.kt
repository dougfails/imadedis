package dev.imadedis.library

import dev.imadedis.i18n.tr
import dev.imadedis.io.File

/**
 * ES-DE's Linux find rules (es_find_rules.xml for Unix): per emulator, `systempath` entries (a
 * program name looked up in PATH) and `staticpath` entries (a full path, `~` for the home folder,
 * `*` allowed in the file name); per core, `corepath` folders. A custom file's emulator or core
 * replaces the bundled one of the same name entirely, as in ES-DE.
 */
class UnixFindRules(
    val emulators: Map<String, List<Pair<String, String>>>, // name -> (type, entry), in file order
    val cores: Map<String, List<String>>,
) {
    companion object {
        /** Custom rules (ES-DE/custom_systems/es_find_rules.xml) first, then the bundled ones. */
        fun parse(vararg texts: String?): UnixFindRules {
            val emus = LinkedHashMap<String, List<Pair<String, String>>>()
            val cores = LinkedHashMap<String, List<String>>()
            for (t in texts) {
                if (t.isNullOrBlank()) continue
                val doc = try { Xml.parseLenient(t) } catch (_: Exception) { continue }
                for (list in Xml.children(doc.documentElement, "ruleList")) {
                    for (emu in Xml.children(list, "emulator")) {
                        val name = emu.getAttribute("name").trim().uppercase()
                        if (name.isEmpty() || name in emus) continue // an earlier (custom) file defined it
                        val entries = ArrayList<Pair<String, String>>()
                        for (rule in Xml.children(emu, "rule")) {
                            val type = rule.getAttribute("type")
                            if (type != "systempath" && type != "staticpath") continue
                            for (e in Xml.children(rule, "entry")) e.textContent.trim().takeIf { it.isNotEmpty() }?.let { entries += type to it }
                        }
                        emus[name] = entries
                    }
                    for (core in Xml.children(list, "core")) {
                        val name = core.getAttribute("name").trim().uppercase()
                        if (name.isEmpty() || name in cores) continue
                        val entries = ArrayList<String>()
                        for (rule in Xml.children(core, "rule")) {
                            if (rule.getAttribute("type") != "corepath") continue
                            for (e in Xml.children(rule, "entry")) e.textContent.trim().takeIf { it.isNotEmpty() }?.let { entries += it }
                        }
                        cores[name] = entries
                    }
                }
            }
            return UnixFindRules(emus, cores)
        }
    }
}

/** A Linux launch: the shell command to run (with /bin/sh, as ES-DE's popen does), the folder to start in. */
data class UnixPlan(
    val shell: String,
    val startDir: String?,
    /** %RUNINBACKGROUND%: IMadeDis stays in front and does not wait for it. */
    val background: Boolean,
    /** The emulator programs found (for the log). */
    val programs: List<String>,
    val label: String?,
)

/**
 * Turns an ES-DE Unix launch command ("%EMULATOR_RETROARCH% -L %CORE_RETROARCH%/snes9x_libretro.so
 * %ROM%") into a shell command, following ES-DE's FileData::launchGame for Linux: the variables are
 * replaced by paths escaped with backslashes (Utils::FileSystem::getEscapedPath), %STARTDIR%= and
 * %INJECT%= are taken out of the command, and the result goes to /bin/sh.
 */
object UnixLaunch {
    /** ES-DE's characters to escape under Unix, plus ` and | for safety. */
    private const val SPECIAL = " '\"\\!$^&*(){}[]?;<>`|"

    fun escape(path: String): String {
        val sb = StringBuilder()
        for (c in path) { if (c in SPECIAL) sb.append('\\'); sb.append(c) }
        return sb.toString()
    }

    /** `~` at the start -> the home folder. */
    fun expandHome(p: String, home: String) = if (p == "~" || p.startsWith("~/")) home + p.substring(1) else p

    /**
     * A program for the emulator: systempath entries in PATH first, then staticpath entries (ES-DE's
     * order). A `*` in a static entry's file name matches like a shell glob; the last match in sort
     * order wins (usually the newest version of an AppImage).
     */
    fun findEmulator(name: String, rules: UnixFindRules, home: String, path: List<String>): String? {
        val entries = rules.emulators[name.uppercase()] ?: return null
        for ((type, e) in entries) if (type == "systempath") {
            for (dir in path) { val f = File(dir, e); if (f.isFile) return f.path }
        }
        for ((type, e) in entries) if (type == "staticpath") {
            val p = expandHome(e, home)
            if ('*' !in p) { if (File(p).exists()) return p; continue }
            val f = File(p)
            val dir = f.parentFile ?: continue
            val re = Regex(Regex.escape(f.name).replace("*", "\\E.*\\Q"))
            dir.listFiles()?.map { it.name }?.filter { re.matches(it) }?.sorted()?.lastOrNull()?.let { return File(dir, it).path }
        }
        return null
    }

    /** The folder holding `coreFile` among the core's corepath entries. */
    fun findCoreDir(name: String, coreFile: String, rules: UnixFindRules, home: String): String? {
        for (e in rules.cores[name.uppercase()] ?: return null) {
            val dir = expandHome(e, home)
            if (File(dir, coreFile).isFile) return dir
        }
        return null
    }

    /** The emulator names a command uses (%EMULATOR_X% and %PRECOMMAND_X%). */
    fun emulatorNames(template: String): List<String> =
        Regex("%(?:EMULATOR|PRECOMMAND)_([^%]+)%").findAll(template).map { it.groupValues[1].uppercase() }.distinct().toList()

    /** True when every emulator (and core) the command needs is found: the "installed" test for the emulator picker. */
    fun available(c: Command, rules: UnixFindRules, home: String, path: List<String>): Boolean = try {
        val plain = c.template
        emulatorNames(plain).all { findEmulator(it, rules, home, path) != null } &&
            Regex("%CORE_([^%]+)%/(\\S+)").findAll(plain).all { m -> findCoreDir(m.groupValues[1], m.groupValues[2].trim('"'), rules, home) != null }
    } catch (_: Exception) { false }

    /** The value after `token=`: quoted, or up to the next space. Returns (value, the whole text to remove). */
    private fun valueAfter(cmd: String, token: String): Pair<String, String>? {
        val pos = cmd.indexOf(token)
        if (pos < 0) return null
        val start = pos + token.length
        if (start < cmd.length && cmd[start] == '"') {
            val close = cmd.indexOf('"', start + 1)
            if (close < 0) throw LaunchError(tr("err.unclosed_quote_in_the_launch_command"))
            return cmd.substring(start + 1, close) to cmd.substring(pos, close + 1)
        }
        var end = start
        while (end < cmd.length && cmd[end] != ' ') { if (cmd[end] == '\\' && end + 1 < cmd.length) end++; end++ }
        end = end.coerceAtMost(cmd.length)
        return cmd.substring(start, end).replace("\\ ", " ") to cmd.substring(pos, end)
    }

    fun plan(
        command: Command,
        rom: File,
        romDir: File,
        systemName: String,
        gameName: String,
        rules: UnixFindRules,
        home: String,
        path: List<String>,
        readInject: (File) -> String? = { f -> try { if (f.isFile && f.length() <= 4096) f.readText() else null } catch (_: Exception) { null } },
    ): UnixPlan {
        var cmd = command.template.trim()
        val programs = ArrayList<String>()
        var emuDir: String? = null

        // ---- %EMULATOR_X% and %PRECOMMAND_X%
        for (m in Regex("%(EMULATOR|PRECOMMAND)_([^%]+)%").findAll(command.template).toList()) {
            val name = m.groupValues[2]
            val found = findEmulator(name, rules, home, path)
                ?: throw LaunchError(if (rules.emulators[name.uppercase()] == null) tr("err.no_find_rule", "emulator" to name)
                    else tr("err.emulator_not_found_linux", "emulator" to (command.label ?: name)))
            programs += found
            if (m.groupValues[1] == "EMULATOR" && emuDir == null) emuDir = File(found).parent
            cmd = cmd.replace(m.value, escape(found))
        }

        // ---- %CORE_X%/file
        for (m in Regex("%CORE_([^%]+)%/(\\S+)").findAll(cmd).toList()) {
            val file = m.groupValues[2].trim('"')
            val dir = findCoreDir(m.groupValues[1], file, rules, home)
                ?: throw LaunchError(tr("err.core_not_found", "core" to file))
            cmd = cmd.replace("%CORE_${m.groupValues[1]}%", escape(dir))
        }

        val gameDir = rom.parent ?: romDir.path
        val base = rom.nameWithoutExtension

        // ---- %STARTDIR%=folder
        var startDir: String? = null
        valueAfter(cmd, "%STARTDIR%=")?.let { (v, whole) ->
            startDir = expandHome(v.replace("%EMUDIR%", emuDir ?: "").replace("%GAMEDIR%", gameDir).replace("%ROMPATH%", romDir.path), home)
                .ifBlank { null }
            cmd = cmd.replace(whole, "")
        }

        // ---- %INJECT%=file (relative to the game's folder): its text goes into the command
        valueAfter(cmd, "%INJECT%=")?.let { (v, whole) ->
            val name = v.replace("%BASENAME%", base)
            val f = if (name.startsWith("/")) File(name) else File(gameDir, name)
            val text = readInject(f)?.replace("\r", " ")?.replace("\n", " ")?.trim().orEmpty()
            cmd = cmd.replace(whole, text)
        }

        val background = "%RUNINBACKGROUND%" in cmd
        cmd = cmd.replace("%RUNINBACKGROUND%", "").replace("%HIDEWINDOW%", "").replace("%ENABLESHORTCUTS%", "")
            .replace("%ROMRAW%", rom.path)
            .replace("%ROMPATHRAW%", romDir.path)
            .replace("%GAMEDIRRAW%", gameDir)
            .replace("%ROM%", escape(rom.path))
            .replace("%ROMPATH%", escape(romDir.path))
            .replace("%GAMEDIR%", escape(gameDir))
            .replace("%EMUDIR%", escape(emuDir ?: ""))
            .replace("%BASENAME%", escape(base))
            .replace("%FILENAME%", escape(rom.name))
            .replace("%GAMEENTRYNAME%", escape(gameName))
            .replace("%SYSTEMNAME%", systemName)
            .replace("%ESPATH%", "")
        cmd = cmd.replace(Regex(" {2,}"), " ").trim()
        return UnixPlan(cmd, startDir, background, programs, command.label)
    }
}
