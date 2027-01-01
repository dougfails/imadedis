package dev.imadedis.launcher

import dev.imadedis.i18n.tr
import dev.imadedis.i18n.trn

import android.app.Activity
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Environment
import dev.imadedis.Log
import dev.imadedis.library.EsdeTables
import dev.imadedis.library.FindRules
import dev.imadedis.library.Game
import dev.imadedis.library.Launch
import dev.imadedis.library.LaunchError
import dev.imadedis.library.LaunchPlan
import dev.imadedis.library.Library
import dev.imadedis.library.RomRefs
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/** Starts games: ES-DE launch command -> [LaunchPlan] -> Intent. */
class Launcher(private val ctx: Context, private val library: Library) {
    private val storage: File = Environment.getExternalStorageDirectory().toShared()
    private val pm = ctx.packageManager
    @Volatile private var rules: Pair<Long, FindRules>? = null

    private fun rules(): FindRules {
        val custom = library.esde.customFindRulesFile
        val stamp = custom.lastModified()
        rules?.let { if (it.first == stamp) return it.second }
        val customText = try { if (custom.isFile) custom.readText() else null } catch (_: Exception) { null }
        return FindRules.parse(customText, library.tables.findRulesXml).also { rules = stamp to it }
    }

    private fun installed(pkg: String, activity: String?): Boolean = try {
        if (activity != null) pm.getActivityInfo(ComponentName(pkg, activity), 0)
        else pm.getPackageInfo(pkg, 0)
        true
    } catch (_: PackageManager.NameNotFoundException) { false }

    /** ES-DE's rule for a folder named like a file ("Game.m3u/"): launch the same-named file inside. */
    private fun launchFile(f: File): File {
        if (!f.isDirectory) return f
        return File(f, f.name).takeIf { it.isFile } ?: f
    }

    fun plan(game: Game): LaunchPlan {
        val def = library.systemDefs()[game.system] ?: throw LaunchError(tr("err.unknown_system", "system" to game.system))
        val alt = library.systems().firstOrNull { it.def.name == game.system }?.alternativeEmulator
        val cmd = Launch.chooseCommand(def, alt, game.meta["altemulator"])
            ?: throw LaunchError(tr("err.no_launch_command", "system" to def.fullName))
        val rom = launchFile(game.file)
        val refs = RomRefs(rom.path, RomRefs.saf(rom, storage, def.romDir), RomProvider.uriFor(rom, storage).toString())
        // an installed app with no .app file (Library.withApps): its package/activity stands in for the file's text
        return Launch.plan(cmd, rom, def.romDir, refs, rules(), "/data/user/0", storage.path, ::installed) { f ->
            if (f.isFile) try { f.readText() } catch (_: Exception) { null } else game.androidPackage
        }
    }

    /** True when some app named by the command's find rule is installed (always true for %ANDROIDAPP%). */
    fun installed(c: dev.imadedis.library.Command): Boolean {
        val name = Launch.emulatorName(c) ?: return true
        val entries = rules().emulators[name] ?: return false
        return entries.any { val (p, a) = Launch.splitComponent(it); installed(p, a) }
    }

    /** Emulator choices for a game, plus whether each is installed. */
    fun options(game: Game): List<Pair<dev.imadedis.library.EmulatorOption, Boolean>> {
        val def = library.systemDefs()[game.system] ?: return emptyList()
        val alt = library.systems().firstOrNull { it.def.name == game.system }?.alternativeEmulator
        return Launch.options(def, alt, game.meta["altemulator"]).map { it to installed(it.command) }
    }

    /**
     * Emulator choices for a whole system (Start Menu > This system > Emulator), with whether each
     * is installed: `isCurrent` = the system's choice in effect, `isDefault` = what ES-DE's own
     * setting (or the first command) gives without IMadeDis's choice.
     */
    fun systemOptions(system: String): List<Pair<dev.imadedis.library.EmulatorOption, Boolean>> {
        val def = library.systemDefs()[system] ?: return emptyList()
        val esde = library.esdeSystemEmulator(system)
        val now = library.systems().firstOrNull { it.def.name == system }?.alternativeEmulator
        val base = Launch.chooseCommand(def, esde, null)?.label
        val cur = Launch.chooseCommand(def, now, null)?.label
        return Launch.options(def, now, null).map { it.copy(isDefault = it.label == base, isCurrent = it.label == cur) to installed(it.command) }
    }

    fun intentFor(p: LaunchPlan): Intent {
        if (p.isApp) {
            val act = p.activity
        val i = if (act != null) Intent(Intent.ACTION_MAIN).setComponent(ComponentName(p.pkg, act))
                .addCategory(Intent.CATEGORY_LAUNCHER)
            else pm.getLaunchIntentForPackage(p.pkg) ?: pm.getLeanbackLaunchIntentForPackage(p.pkg)
                ?: throw LaunchError(tr("err.no_launcher_activity", "app" to p.pkg))
            return i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val i = Intent()
        p.activity.let { a -> if (a != null) i.component = ComponentName(p.pkg, a) else i.`package` = p.pkg }
        p.action?.let { i.action = it }
        p.category?.let { i.addCategory(it) }
        val uri = p.data?.let { android.net.Uri.parse(it) }
        when {
            uri != null && p.mimeType != null -> i.setDataAndType(uri, p.mimeType)
            uri != null -> i.data = uri
            p.mimeType != null -> i.type = p.mimeType
        }
        p.extras.forEach { (k, v) -> i.putExtra(k, v) }
        p.boolExtras.forEach { (k, v) -> i.putExtra(k, v) }
        p.intExtras.forEach { (k, v) -> i.putExtra(k, v) }
        p.arrayExtras.forEach { (k, v) -> i.putExtra(k, v.toTypedArray()) }
        var flags = Intent.FLAG_ACTIVITY_NEW_TASK
        if (p.clearTask) flags = flags or Intent.FLAG_ACTIVITY_CLEAR_TASK
        if (p.clearTop) flags = flags or Intent.FLAG_ACTIVITY_CLEAR_TOP
        if (p.noHistory) flags = flags or Intent.FLAG_ACTIVITY_NO_HISTORY
        if (p.grantRead) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        i.addFlags(flags)
        return i
    }

    /** Throws [LaunchError] with a message fit for the screen. */
    fun start(from: Activity, game: Game, p: LaunchPlan = plan(game)): LaunchPlan {
        val i = intentFor(p)
        Log.i(TAG, "launch ${game.system}/${game.id} via ${p.label ?: p.pkg}: $i extras=${i.extras?.keySet()?.associateWith { i.extras?.get(it) }}")
        try {
            from.startActivity(i)
        } catch (e: Exception) {
            Log.w(TAG, "launch failed", e)
            throw LaunchError(tr("err.could_not_start_app", "app" to (p.label ?: p.pkg), "reason" to e.message))
        }
        return p
    }

    companion object {
        const val TAG = "IMadeDisLaunch"

        fun tables(ctx: Context) = EsdeTables(
            readAsset(ctx, "esde/es_systems.xml"), readAsset(ctx, "esde/es_find_rules.xml"))

        private fun readAsset(ctx: Context, name: String) =
            try { ctx.assets.open(name).bufferedReader().use { it.readText() } } catch (_: Exception) { null }
    }
}
