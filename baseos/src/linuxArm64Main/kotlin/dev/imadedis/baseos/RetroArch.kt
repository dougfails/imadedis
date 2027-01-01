package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.io.currentTimeMillis
import dev.imadedis.json.JSONObject
import dev.imadedis.launcher.IMadeDisData
import dev.imadedis.launcher.ShelfStore
import dev.imadedis.library.Game
import kotlinx.cinterop.*
import platform.posix.*

/**
 * Starting games on BaseOS with RetroArch (IMadeDis launches emulators; it does not host cores).
 * On A, IMadeDis writes a "playing" note to the card, lets go of the screen and replaces itself
 * (exec) with a shell that runs RetroArch with the game and then starts IMadeDis again, so the
 * game has all the memory. Back in IMadeDis, [returned] finishes the play-log entry.
 *
 * Saves and states go where Slot / Fragile keep them (Saves/<SYS>, States/<SYS>), and a game's
 * Fragile save (<rom>.sav) is copied to RetroArch's name (<rom>.srm) before it starts and back
 * after, so both front ends see the same progress.
 */
actual class RetroArch actual constructor(private val card: File, private val data: IMadeDisData, private val shelf: ShelfStore) {
    private val home = File(card, "System/imadedis/retroarch")
    private val bin = File(home, "retroarch")
    private val config = File(home, "retroarch.cfg")
    private val playing = File(data.root, ".playing.json")

    /** libretro cores by system, the first one found wins: IMadeDis's own, then Fragile's / Slot's. */
    private val CORES = mapOf(
        "gb" to listOf("gambatte", "mgba", "gearboy"), "gbc" to listOf("gambatte", "mgba", "gearboy"),
        "gba" to listOf("gpsp", "mgba"), "nes" to listOf("fceumm", "nestopia"), "famicom" to listOf("fceumm", "nestopia"),
        "snes" to listOf("snes9x", "mednafen_supafaust", "snes9x2005"), "snesna" to listOf("snes9x", "mednafen_supafaust", "snes9x2005"),
        "sfc" to listOf("snes9x", "mednafen_supafaust"),
        "genesis" to listOf("genesis_plus_gx", "picodrive"), "megadrive" to listOf("genesis_plus_gx", "picodrive"),
        "mastersystem" to listOf("genesis_plus_gx", "picodrive"), "gamegear" to listOf("genesis_plus_gx"),
        "segacd" to listOf("genesis_plus_gx", "picodrive"), "psx" to listOf("pcsx_rearmed"),
    )

    /** The cores on the card for a system, in order of preference (X menu > Emulator). */
    actual fun attach(library: dev.imadedis.library.Library, tables: dev.imadedis.library.EsdeTables, esde: dev.imadedis.library.Esde) {}
    actual val choiceField = "core"
    /** RetroArch replaces IMadeDis here: nothing runs beside it. */
    actual val running = false
    actual fun poll(): JSONObject? = null

    actual fun cores(system: String): List<String> = CORES[system].orEmpty().filter { name ->
        listOf(File(card, "System/imadedis/cores"), File(card, "System")).any { File(it, "${name}_libretro.so").isFile }
    }

    /** The core a game starts in: its own choice (X menu, kept as the "core" field) when on the card, else the system's first. */
    fun core(system: String, preferred: String? = null): File? {
        val dirs = listOf(File(card, "System/imadedis/cores"), File(card, "System"))
        for (name in listOfNotNull(preferred) + CORES[system].orEmpty()) for (d in dirs) File(d, "${name}_libretro.so").takeIf { it.isFile }?.let { return it }
        return null
    }

    val installed get() = bin.isFile

    /**
     * Start `g`. `release` lets go of the screen and input first. Does not return when it works
     * (the process becomes the shell); returns a reason when it can't start.
     */
    actual fun launch(g: Game, release: () -> Unit): String? {
        if (!bin.isFile) return "RetroArch is not on the card (${bin.path})"
        val core = core(g.system, g.meta["core"]) ?: return "No emulator core for ${g.system}"
        writeConfig()
        // Slot / Fragile folders for saves and states: Saves/<the system's games folder> (Games/PS -> Saves/PS),
        // also for games in a folder of their own (Games/PS/Front Mission 3 (USA)/...)
        val sysDir = if (g.id.contains('/')) File(g.file.path.removeSuffix("/" + g.id)) else g.file.parentFile
        val folder = sysDir?.name ?: g.system
        val saves = File(card, "Saves/$folder").also { it.mkdirs() }
        val states = File(card, "States/$folder").also { it.mkdirs() }
        File(card, "Screenshots").mkdirs()
        // earlier builds used the game's own folder: bring what is there over once
        g.file.parentFile?.name?.takeIf { it != folder }?.let { old ->
            for ((from, to) in listOf(File(card, "Saves/$old") to saves, File(card, "States/$old") to states)) {
                from.listFiles()?.forEach { f -> val t = File(to, f.name); if (f.isFile && !t.exists()) { if (!f.renameTo(t)) try { f.copyTo(t); f.delete() } catch (_: Exception) {} } }
                if (from.list()?.isEmpty() == true) from.delete()
            }
        }
        val stem = g.file.nameWithoutExtension
        val sav = File(saves, "$stem.sav"); val srm = File(saves, "$stem.srm")
        if (sav.isFile && (!srm.isFile || sav.lastModified() > srm.lastModified())) try { sav.copyTo(srm, overwrite = true) } catch (_: Exception) {}
        val append = File("/tmp/imadedis-ra.cfg")
        // extra.cfg beside retroarch.cfg (optional): the user's own RetroArch settings, which win
        val extra = File(home, "extra.cfg").takeIf { it.isFile }?.readText().orEmpty()
        // resuming after the lid powered off: the saved state as RetroArch's auto state, loaded before the first frame
        val key = "${g.system}/${g.id}"
        val resume = data.settings().optString("resume", "") == key
        val state = File(states, "$stem.state"); val auto = File(states, "$stem.state.auto")
        val resumeNow = resume && state.isFile && try { state.copyTo(auto, overwrite = true); true } catch (_: Exception) { false }
        append.writeText("savefile_directory = \"${saves.path}\"\nsavestate_directory = \"${states.path}\"\n" +
            (if (resumeNow) "savestate_auto_load = \"true\"\n" else "savestate_auto_load = \"false\"\n") + extra)
        playing.parentFile?.mkdirs()
        playing.writeText(JSONObject().put("system", g.system).put("id", g.id).put("name", g.name)
            .put("emulator", core.nameWithoutExtension.removeSuffix("_libretro")).put("start", currentTimeMillis())
            .put("sav", sav.path).put("srm", srm.path).put("auto", if (resumeNow) auto.path else "").toString())
        Log.i("launch ${g.name}: ${core.name}")
        // what's playing (the watcher marks it for resuming when the lid powers the RG SP off)
        data.updateSettings { it.put("playingKey", key); if (resume) it.remove("resume") }
        release()
        val ld = "/lib/ld-linux-aarch64.so.1"
        val self = File(card, "System/frontend").path
        // RetroArch, then IMadeDis again (its output goes to the card's log folder)
        // RetroArch in the background, IMadeDis's hold-M watcher beside it (Slot / Fragile quit on a held M),
        // then IMadeDis again once RetroArch has gone
        val hold = data.settings().optInt("quitHoldMs", 1000)
        val cmd = "cd ${q(card.path)}; $ld ${q(bin.path)} -v -c ${q(config.path)} --appendconfig ${q(append.path)} -L ${q(core.path)} ${q(g.file.path)} " +
            ">${q(File(home, "retroarch.log").path)} 2>&1 & RA=\$!; " +
            // the watcher always runs: lid, Power, volume, resume (and hold-M when on)
            "$ld ${q(self)} --watch-quit \$RA $hold & W=\$!; " +
            "wait \$RA; kill \$W 2>/dev/null; exec $ld ${q(self)}"
        memScoped {
            val argv = allocArrayOf("/bin/sh".cstr.ptr, "-c".cstr.ptr, cmd.cstr.ptr, null)
            execv("/bin/sh", argv)
        }
        return "could not start the shell: errno $errno"
    }

    /** At start-up: a game was being played. Records the session and copies its save back for Fragile. */
    actual fun returned(): JSONObject? {
        if (!playing.isFile) return null
        val rec = try { JSONObject(playing.readText()) } catch (_: Exception) { null }
        playing.delete()
        rec ?: return null
        val end = currentTimeMillis()
        rec.put("end", end)
        val secs = (end - rec.optLong("start", end)) / 1000
        try { shelf.update { it.addPlay(rec.getString("system"), rec.getString("id"), secs, end / 1000); true } } catch (_: Exception) {}
        val srm = File(rec.optString("srm")); val sav = File(rec.optString("sav"))
        if (srm.isFile && (!sav.isFile || srm.lastModified() > sav.lastModified())) try { srm.copyTo(sav, overwrite = true) } catch (_: Exception) {}
        rec.optString("auto").takeIf { it.isNotEmpty() }?.let { File(it).delete() } // the one-off resume state
        rec.remove("srm"); rec.remove("sav"); rec.remove("auto")
        try { File(data.root, "playlog.jsonl").appendText(rec.toString() + "\n") } catch (_: Exception) {}
        Log.i("back from ${rec.optString("name")} after ${secs}s")
        return rec
    }

    /**
     * Timing: the RG SP's panel runs at about 59.5 Hz (it reports "720x480p-59") and the Mali
     * fbdev driver returns from a swap unevenly, so RetroArch locked to vsync (assuming 60 Hz)
     * made sound ~0.8% too slowly, beyond its 0.5% rate control: the buffer ran dry and crackled
     * (worse with a bigger buffer). With vsync off, RetroArch waits on the sound card instead,
     * as Fragile paces its frames by a clock and its sound ring. The Mali swap also stalls for
     * ~50 ms now and then (seen every 10 s in IMadeDis's own frame times), so video and sound
     * each get a thread of their own (threaded video, alsathread with 96 ms) and a stall no
     * longer empties the sound buffer.
     */
    /** RetroArch's settings and the RG SP controller map, written each launch (cheap; keeps them right after an update). */
    private fun writeConfig() {
        home.mkdirs()
        val auto = File(home, "autoconfig/linuxraw").also { it.mkdirs() }
        val c = card.path
        config.writeText("""
            video_driver = "gl"
            video_context_driver = "mali_fbdev"
            video_fullscreen = "true"
            video_vsync = "false"
            video_threaded = "true"
            video_smooth = "false"
            video_font_enable = "true"
            aspect_ratio_index = "22"
            audio_driver = "alsathread"
            audio_volume = "${Volume.db(Volume(data, card).level())}"
            network_cmd_enable = "true"
            network_cmd_port = "55355"
            screenshot_directory = "$c/Screenshots"
            fastforward_ratio = "3.0"
            audio_latency = "96"
            audio_out_rate = "48000"
            log_verbosity = "true"
            audio_sync = "true"
            input_driver = "null"
            input_joypad_driver = "linuxraw"
            input_autodetect_enable = "true"
            joypad_autoconfig_dir = "${auto.parent}"
            input_max_users = "1"
            input_enable_hotkey_btn = "8"
            input_exit_emulator_btn = "7"
            input_menu_toggle_btn = "6"
            input_save_state_btn = "5"
            input_load_state_btn = "4"
            input_menu_toggle_gamepad_combo = "0"
            input_quit_gamepad_combo = "0"
            menu_driver = "rgui"
            rgui_aspect_ratio_lock = "1"
            system_directory = "$c/BIOS"
            libretro_directory = "$c/System/imadedis/cores"
            libretro_info_path = "${File(home, "info").path}"
            config_save_on_exit = "false"
            pause_nonactive = "false"
            notification_show_autoconfig = "false"
            menu_show_core_updater = "false"
            menu_show_online_updater = "false"
            savestate_auto_save = "false"
            sort_savefiles_enable = "false"
            sort_savestates_enable = "false"
            sort_savefiles_by_content_enable = "false"
            sort_savestates_by_content_enable = "false"
            video_driver_save_on_exit = "false"
        """.trimIndent() + "\n")
        // Core info files: without one RetroArch takes a core to have no save states and refuses SAVE_STATE (the
        // shortcuts and the lid's resume both use it). Our cores are built without them, so the essentials are written here.
        val info = File(home, "info").also { it.mkdirs() }
        for ((core, v) in CORE_INFO) {
            val (name, exts, features) = v
            File(info, "${core}_libretro.info").writeText("display_name = \"$name\"\ncorename = \"$name\"\nsupported_extensions = \"$exts\"\n" +
                "savestate = \"true\"\nsavestate_features = \"$features\"\n")
        }
        // RG SP buttons as the joystick device numbers them: A 0, B 1, Y 2, X 3, L1 4, R1 5, Select 6, Start 7, M 8, L2 9, R2 10; d-pad = axes 3 (x), 4 (y)
        File(auto, "ANBERNIC-keys.cfg").writeText("""
            input_driver = "linuxraw"
            input_device = "ANBERNIC-keys"
            input_device_display_name = "Anbernic H700 controls"
            input_a_btn = "0"
            input_b_btn = "1"
            input_y_btn = "2"
            input_x_btn = "3"
            input_l_btn = "4"
            input_r_btn = "5"
            input_select_btn = "6"
            input_start_btn = "7"
            input_l2_btn = "9"
            input_r2_btn = "10"
            input_left_axis = "-3"
            input_right_axis = "+3"
            input_up_axis = "-4"
            input_down_axis = "+4"
        """.trimIndent() + "\n")
    }

    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"

/** The essentials of each core's libretro info file: name, extensions, save state support. */
private val CORE_INFO = mapOf(
    "gambatte" to Triple("Gambatte", "gb|gbc|dmg", "deterministic"),
    "gpsp" to Triple("gpSP", "gba|bin", "deterministic"),
    "mgba" to Triple("mGBA", "gb|gbc|gba|sgb", "deterministic"),
    "fceumm" to Triple("FCEUmm", "fds|nes|unf|unif", "deterministic"),
    "snes9x" to Triple("Snes9x", "smc|sfc|swc|fig|bs|st", "deterministic"),
    "mednafen_supafaust" to Triple("Supafaust", "smc|sfc|swc|fig", "deterministic"),
    "genesis_plus_gx" to Triple("Genesis Plus GX", "mdx|md|smd|gen|bin|cue|iso|sms|bms|gg|sg|68k|sgd|m3u|chd", "deterministic"),
    "pcsx_rearmed" to Triple("PCSX-ReARMed", "bin|cue|img|mdf|pbp|toc|cbn|m3u|ccd|chd|iso|exe", "serialized"),
)

}
