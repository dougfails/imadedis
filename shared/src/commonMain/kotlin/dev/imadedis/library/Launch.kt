package dev.imadedis.library

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import dev.imadedis.io.File

/**
 * Turns an ES-DE Android launch command ("%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM% ...") into a
 * plain description of the Intent to send. Pure JVM so it can be unit-tested; the Android side
 * (launcher/Launcher.kt) builds and starts the real Intent.
 *
 * Follows ES-DE's FileData::launchGame (es-app/src/FileData.cpp) and the variable list in its
 * INSTALL.md. The ROM variables (%ROM%, %ROMSAF%, %ROMPROVIDER%) are expanded by ES-DE's closed
 * Java side, so their exact URI shapes here are our own choice (see [RomRefs]).
 */
data class LaunchPlan(
    /** Package to start. */
    val pkg: String,
    /** Fully qualified activity, or null for the package's default launch activity. */
    val activity: String?,
    val action: String?,
    val category: String?,
    val mimeType: String?,
    val data: String?,
    val extras: Map<String, String>,
    val boolExtras: Map<String, Boolean>,
    val intExtras: Map<String, Int>,
    val arrayExtras: Map<String, List<String>>,
    val clearTask: Boolean,
    val clearTop: Boolean,
    val noHistory: Boolean,
    /** Data is a URI from our own provider: grant the emulator read access. */
    val grantRead: Boolean,
    /** Plain-text summary for logs and error messages. */
    val label: String?,
    /** The %ANDROIDAPP% case: launching an Android app, not an emulator. */
    val isApp: Boolean,
)

class LaunchError(message: String) : Exception(message)

/** How the current game is referred to in a command. */
data class RomRefs(
    /** Absolute path (%ROM%). */
    val path: String,
    /** content://com.android.externalstorage.documents/... document URI (%ROMSAF%). */
    val saf: String,
    /** content:// URI from IMadeDis's own provider (%ROMPROVIDER%). */
    val provider: String,
) {
    companion object {
        /**
         * SAF document URI inside the system's ROM folder as the tree:
         * content://com.android.externalstorage.documents/tree/primary%3AROMs%2Fpsx/document/primary%3AROMs%2Fpsx%2FGame.cue
         * Emulators are set up with a folder grant on the system folder (seen on the Retroid:
         * DuckStation holds tree/primary%3AROMs%2Fpsx), and Android matches grants by prefix,
         * so the tree part must be that folder. ES-DE's own Java code is closed; this is our version.
         */
        fun saf(file: File, storageRoot: File, treeDir: File): String {
            fun rel(f: File) = f.path.removePrefix(storageRoot.path).trimStart('/')
            return "content://com.android.externalstorage.documents/tree/primary%3A" + encode(rel(treeDir)) +
                "/document/primary%3A" + encode(rel(file))
        }

        /** Percent-encode like Uri.encode (keeps unreserved characters only). */
        fun encode(s: String): String {
            val sb = StringBuilder()
            for (b in s.encodeToByteArray()) {
                val c = b.toInt() and 0xff
                val ch = c.toChar()
                if (ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch in "-_.~") sb.append(ch)
                else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
            }
            return sb.toString()
        }
    }
}

/** ES-DE find rules: emulator name -> "package/activity" entries, first installed wins. */
class FindRules(val emulators: Map<String, List<String>>) {
    companion object {
        /** Custom rules (ES-DE/custom_systems/es_find_rules.xml) go first, as in ES-DE. */
        fun parse(vararg texts: String?): FindRules {
            val out = LinkedHashMap<String, MutableList<String>>()
            for (t in texts) {
                if (t.isNullOrBlank()) continue
                val doc = try { Xml.parseLenient(t) } catch (_: Exception) { continue }
                for (list in Xml.children(doc.documentElement, "ruleList")) {
                    for (emu in Xml.children(list, "emulator")) {
                        val name = emu.getAttribute("name").trim().uppercase()
                        if (name.isEmpty()) continue
                        val entries = out.getOrPut(name) { ArrayList() }
                        for (rule in Xml.children(emu, "rule")) {
                            if (rule.getAttribute("type") != "androidpackage") continue
                            for (e in Xml.children(rule, "entry")) e.textContent.trim().takeIf { it.isNotEmpty() }?.let { entries += it }
                        }
                    }
                }
            }
            return FindRules(out)
        }
    }
}

/** One choice in the per-game emulator picker. */
data class EmulatorOption(val label: String, val command: Command, val isDefault: Boolean, val isCurrent: Boolean)

object Launch {
    /**
     * The labelled commands a game can use. `isDefault` = what the game gets with no per-game
     * choice (the gamelist's system choice, else the first); `isCurrent` = what it uses now.
     * Unlabelled commands (systeminfo.txt) cannot be stored in <altemulator>, so they are left out.
     */
    fun options(def: SystemDef, systemAlt: String?, gameAlt: String?): List<EmulatorOption> {
        val default = chooseCommand(def, systemAlt, null)
        val current = chooseCommand(def, systemAlt, gameAlt)
        return def.commands.filter { !it.label.isNullOrBlank() }.distinctBy { it.label }.map {
            EmulatorOption(it.label!!, it, it.label == default?.label, it.label == current?.label)
        }
    }

    /** The emulator name in a command ("RETROARCH"), or null for %ANDROIDAPP% commands. */
    fun emulatorName(c: Command): String? = Regex("%EMULATOR_([^%]+)%").find(c.template)?.groupValues?.get(1)?.uppercase()

    /** Pick the command for a game: per-game <altemulator>, then the gamelist's system choice, then the first. */
    fun chooseCommand(def: SystemDef, systemAlt: String?, gameAlt: String?): Command? {
        for (want in listOf(gameAlt, systemAlt)) {
            if (want.isNullOrBlank()) continue
            def.commands.firstOrNull { it.label == want }?.let { return it }
        }
        return def.commands.firstOrNull()
    }

    /** "pkg/.Activity" or "pkg/full.Activity" or "pkg" -> (pkg, fully qualified activity or null). */
    fun splitComponent(entry: String): Pair<String, String?> {
        val e = entry.trim()
        val slash = e.indexOf('/')
        if (slash < 0) return e to null
        val pkg = e.substring(0, slash)
        val act = e.substring(slash + 1).trim()
        return pkg to when {
            act.isEmpty() -> null
            act.startsWith(".") -> pkg + act
            else -> act
        }
    }

    /**
     * @param installed returns true when the package (and activity, if given) exists on the device.
     * @param readAppFile reads an .app inject file (androidapps).
     */
    fun plan(
        command: Command,
        rom: File,
        romDir: File,
        refs: RomRefs,
        rules: FindRules,
        internalData: String,
        externalData: String,
        installed: (pkg: String, activity: String?) -> Boolean,
        readAppFile: (File) -> String? = { f -> try { f.readText() } catch (_: Exception) { null } },
    ): LaunchPlan {
        var cmd = command.template

        // ---- native Android apps: %ANDROIDAPP%=<package[/activity]> or =%FILEINJECT%
        Regex("%ANDROIDAPP%=(\\S*)").find(cmd)?.let { m ->
            var target = m.groupValues[1]
            if (target == "%FILEINJECT%") {
                val text = readAppFile(rom)?.replace("\r", "")?.replace("\n", "")?.trim()
                if (text.isNullOrEmpty()) throw LaunchError(tr("err.the_app_file_is_empty_or"))
                if (text.length > 4096) throw LaunchError(tr("err.the_app_file_is_too_large"))
                target = text
            }
            if (target.isEmpty()) throw LaunchError(tr("err.no_app_named_in_the_launch"))
            val (pkg, act) = splitComponent(target)
            if (!installed(pkg, act)) throw LaunchError(tr("err.pkg_not_installed", "app" to pkg))
            return LaunchPlan(pkg, act, null, null, null, null, emptyMap(), emptyMap(), emptyMap(), emptyMap(),
                clearTask = false, clearTop = false, noHistory = false, grantRead = false, label = command.label, isApp = true)
        }

        // ---- emulator: %EMULATOR_NAME%
        val emuName = Regex("%EMULATOR_([^%]+)%").find(cmd)?.groupValues?.get(1)
            ?: throw LaunchError(tr("err.the_launch_command_names_no_emulator"))
        val entries = rules.emulators[emuName.uppercase()]
            ?: throw LaunchError(tr("err.no_find_rule", "emulator" to emuName))
        val (pkg, activity) = entries.map { splitComponent(it) }.firstOrNull { (p, a) -> installed(p, a) }
            ?: throw LaunchError(tr("err.emulator_not_installed", "emulator" to (command.label ?: emuName), "looked" to entries.joinToString { splitComponent(it).first }.ifEmpty { "-" }))

        cmd = cmd.replace("%ANDROIDPACKAGE%", pkg)
            .replace("\\\"", "%QUOTATION%")
            .replace("%INTERNALDATA%", internalData)
            .replace("%EXTERNALDATA%", externalData)

        fun romVars(v: String, allowProvider: Boolean): String {
            var s = v
            if (allowProvider) s = s.replace("%ROMPROVIDER%", refs.provider)
            return s.replace("%ROMSAF%", refs.saf).replace("%ROM%", refs.path)
        }

        // ---- %ACTION%= %CATEGORY%= %MIMETYPE%= %DATA%=  (value up to the next space, or quoted)
        fun single(variable: String): String? {
            val pos = cmd.indexOf(variable)
            if (pos < 0) return null
            val start = pos + variable.length
            return if (start < cmd.length && cmd[start] == '"') {
                val close = cmd.indexOf('"', start + 1)
                if (close < 0) throw LaunchError(tr("err.unclosed_quote_in_the_launch_command"))
                cmd.substring(start + 1, close)
            } else {
                val sp = cmd.indexOf(' ', start)
                if (sp < 0) cmd.substring(start) else cmd.substring(start, sp)
            }
        }
        val action = single("%ACTION%=")
        val category = single("%CATEGORY%=")
        val mime = single("%MIMETYPE%=")
        val rawData = single("%DATA%=")
        val data = rawData?.let { romVars(it, allowProvider = true) }

        // ---- extras
        val strings = LinkedHashMap<String, String>()
        val bools = LinkedHashMap<String, Boolean>()
        val ints = LinkedHashMap<String, Int>()
        val arrays = LinkedHashMap<String, List<String>>()
        val extraRe = Regex("%(EXTRA|EXTRAARRAY|EXTRAINTEGER|EXTRABOOL)_([^%=\\s]+)%=(\"[^\"]*\"|\\S*)")
        for (m in extraRe.findAll(cmd)) {
            val kind = m.groupValues[1]
            val name = m.groupValues[2]
            var value = m.groupValues[3].let { if (it.startsWith("\"")) it.substring(1, it.length - 1) else it }
            if (value.isEmpty()) continue
            value = value.replace("%QUOTATION%", "\\\"")
                .replace("%GAMEDIRRAW%", rom.parent ?: "")
                .replace("%ROMPATHRAW%", romDir.path)
                .replace("%ROMRAW%", rom.path)
                .replace("%BASENAME%", rom.nameWithoutExtension)
            // ES-DE collapses "//" before its Java side expands the ROM variables, so URIs survive.
            value = value.replace(Regex("/{2,}"), "/").replace("\\/", "/")
            value = romVars(value, allowProvider = false)
            when (kind) {
                "EXTRA" -> strings[name] = value
                "EXTRAARRAY" -> arrays[name] = splitArray(value)
                "EXTRAINTEGER" -> ints[name] = value.toIntOrNull() ?: throw LaunchError(tr("err.extra_not_number", "name" to name))
                "EXTRABOOL" -> bools[name] = when (value.lowercase()) {
                    "true", "1" -> true; "false", "0" -> false
                    else -> throw LaunchError(tr("err.extra_not_bool", "name" to name))
                }
            }
        }

        return LaunchPlan(
            pkg = pkg, activity = activity, action = action, category = category, mimeType = mime, data = data,
            extras = strings, boolExtras = bools, intExtras = ints, arrayExtras = arrays,
            clearTask = "%ACTIVITY_CLEAR_TASK%" in cmd, clearTop = "%ACTIVITY_CLEAR_TOP%" in cmd,
            noHistory = "%ACTIVITY_NO_HISTORY%" in cmd,
            grantRead = rawData?.contains("%ROMPROVIDER%") == true,
            label = command.label, isApp = false,
        )
    }

    private fun splitArray(v: String): List<String> {
        val out = ArrayList<String>(); val cur = StringBuilder()
        var i = 0
        while (i < v.length) {
            val c = v[i]
            if (c == '\\' && i + 1 < v.length && v[i + 1] == ',') { cur.append(','); i += 2; continue }
            if (c == ',') { out += cur.toString(); cur.clear() } else cur.append(c)
            i++
        }
        out += cur.toString()
        return out
    }
}
