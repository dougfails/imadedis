package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

class LaunchTest {
    private val assets = File("src/main/assets/esde")
    private val rules = FindRules.parse(
        """<ruleList><emulator name="CITRON"><rule type="androidpackage">
           <entry>org.citron.citron_emu/.activities.EmulationActivity</entry></rule></emulator></ruleList>""",
        File(assets, "es_find_rules.xml").readText(),
    )
    private val storage = File("/storage/emulated/0")
    private val romDir = File(storage, "ROMs/psx")

    private fun refs(f: File) = RomRefs(f.path, RomRefs.saf(f, storage, File(storage, "ROMs/" + f.path.removePrefix(storage.path + "/ROMs/").substringBefore("/"))), "content://dev.imadedis.roms/x")

    private fun plan(template: String, rom: File, installed: Set<String>) = Launch.plan(
        Command("t", template), rom, rom.parentFile!!, refs(rom), rules, "/data/user/0", "/storage/emulated/0",
        installed = { p, _ -> p in installed },
    )

    @Test fun retroarch() {
        val rom = File(storage, "ROMs/gba/Golden Sun # GBA.GBA")
        val p = plan("%EMULATOR_RETROARCH% %EXTRA_CONFIGFILE%=%EXTERNALDATA%/Android/data/%ANDROIDPACKAGE%/files/retroarch.cfg " +
            "%EXTRA_LIBRETRO%=%INTERNALDATA%/%ANDROIDPACKAGE%/cores/mgba_libretro_android.so %EXTRA_ROM%=%ROM%",
            rom, setOf("com.retroarch.aarch64"))
        assertEquals("com.retroarch.aarch64", p.pkg)
        assertEquals("com.retroarch.browser.retroactivity.RetroActivityFuture", p.activity)
        assertEquals("/storage/emulated/0/Android/data/com.retroarch.aarch64/files/retroarch.cfg", p.extras["CONFIGFILE"])
        assertEquals("/data/user/0/com.retroarch.aarch64/cores/mgba_libretro_android.so", p.extras["LIBRETRO"])
        assertEquals(rom.path, p.extras["ROM"])
        assertNull(p.action); assertNull(p.data)
    }

    @Test fun duckstationSafExtraAndBool() {
        val rom = File(romDir, "Valkyrie Profile/Valkyrie Profile (USA) (Disc 1)/Valkyrie Profile (USA) (Disc 1).cue")
        val p = plan("%EMULATOR_DUCKSTATION% %ACTIVITY_CLEAR_TASK% %ACTIVITY_CLEAR_TOP% %EXTRABOOL_resumeState%=false %EXTRA_bootPath%=%ROMSAF%",
            rom, setOf("com.github.stenzek.duckstation"))
        assertEquals("com.github.stenzek.duckstation", p.pkg)
        assertTrue(p.clearTask); assertTrue(p.clearTop); assertFalse(p.noHistory)
        assertEquals(false, p.boolExtras["resumeState"])
        assertEquals("content://com.android.externalstorage.documents/tree/primary%3AROMs%2Fpsx/document/primary%3A" +
            "ROMs%2Fpsx%2FValkyrie%20Profile%2FValkyrie%20Profile%20%28USA%29%20%28Disc%201%29%2FValkyrie%20Profile%20%28USA%29%20%28Disc%201%29.cue",
            p.extras["bootPath"])
    }

    @Test fun dolphinActionCategory() {
        val rom = File(storage, "ROMs/gc/Twin Snakes.rvz")
        val p = plan("%EMULATOR_DOLPHIN% %ACTION%=android.intent.action.MAIN %CATEGORY%=android.intent.category.LEANBACK_LAUNCHER %EXTRA_AutoStartFile%=%ROMSAF%",
            rom, setOf("org.dolphinemu.dolphinemu"))
        assertEquals("android.intent.action.MAIN", p.action)
        assertEquals("android.intent.category.LEANBACK_LAUNCHER", p.category)
        assertTrue(p.extras.getValue("AutoStartFile").startsWith("content://com.android.externalstorage.documents/"))
    }

    @Test fun providerDataGrantsRead() {
        val rom = File(storage, "ROMs/switch/Game.nsp")
        val p = plan("%EMULATOR_CITRON% %ACTION%=android.nfc.action.TECH_DISCOVERED %DATA%=%ROMPROVIDER%", rom, setOf("org.citron.citron_emu"))
        assertEquals("org.citron.citron_emu.activities.EmulationActivity", p.activity) // custom rule, relative activity
        assertEquals("content://dev.imadedis.roms/x", p.data)
        assertTrue(p.grantRead)
    }

    @Test fun firstInstalledEntryWins() {
        val rom = File(storage, "ROMs/gba/a.gba")
        val p = plan("%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%", rom, setOf("com.retroarch", "com.retroarch.ra32"))
        assertEquals("com.retroarch.ra32", p.pkg)
    }

    @Test fun notInstalled() {
        try {
            plan("%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%", File(storage, "ROMs/gba/a.gba"), emptySet()); fail()
        } catch (e: LaunchError) { assertTrue(e.message!!.contains("not installed")) }
    }

    @Test fun androidAppFromFile() {
        val dir = File.createTempDir()
        val app = File(dir, "Clock.app").apply { writeText("com.android.deskclock\r\n") }
        val p = Launch.plan(Command(null, "%ANDROIDAPP%=%FILEINJECT%"), app, dir, refs(app), rules, "", "",
            installed = { pk, _ -> pk == "com.android.deskclock" })
        assertTrue(p.isApp); assertEquals("com.android.deskclock", p.pkg); assertNull(p.activity)
        val q = Launch.plan(Command(null, "%ANDROIDAPP%=org.ppsspp.ppssppgold/org.ppsspp.ppsspp.PpssppActivity"), app, dir, refs(app), rules, "", "",
            installed = { _, _ -> true })
        assertEquals("org.ppsspp.ppsspp.PpssppActivity", q.activity)
        dir.deleteRecursively()
    }

    @Test fun quotedArrayIntAndSlashes() {
        val rom = File(storage, "ROMs/x/g.bin")
        val p = plan("%EMULATOR_RETROARCH% %EXTRAARRAY_args%=a,b\\,c,d %EXTRAINTEGER_n%=7 %EXTRA_dir%=%GAMEDIRRAW%//sub %EXTRA_q%=\"two words\"",
            rom, setOf("com.retroarch"))
        assertEquals(listOf("a", "b,c", "d"), p.arrayExtras["args"])
        assertEquals(7, p.intExtras["n"])
        assertEquals("/storage/emulated/0/ROMs/x/sub", p.extras["dir"])
        assertEquals("two words", p.extras["q"])
    }

    @Test fun chooseCommand() {
        val def = SystemDef("nes", "NES", File("/r/nes"), setOf(".nes"),
            listOf(Command("Mesen", "a"), Command("Nestopia UE", "b"), Command("FCEUmm", "c")), null, null, "bundled")
        assertEquals("a", Launch.chooseCommand(def, null, null)!!.template)
        assertEquals("b", Launch.chooseCommand(def, "Nestopia UE", null)!!.template)
        assertEquals("c", Launch.chooseCommand(def, "Nestopia UE", "FCEUmm")!!.template)
        assertEquals("b", Launch.chooseCommand(def, "Nestopia UE", "Gone")!!.template)
    }

    @Test fun bundledTableLabelsSysteminfoSystems() {
        val root = File.createTempDir()
        File(root, "ROMs/nes").mkdirs()
        File(root, "ROMs/nes/systeminfo.txt").writeText("System name:\nnes\n\nLaunch command:\n%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%\n")
        File(root, "ROMs/oddball").mkdirs()
        File(root, "ROMs/oddball/systeminfo.txt").writeText("System name:\noddball\n\nLaunch command:\n%EMULATOR_X%\n")
        val defs = Systems.load(Esde(root), File(assets, "es_systems.xml").readText())
        assertEquals("bundled", defs.getValue("nes").source)
        assertTrue(defs.getValue("nes").commands.any { it.label == "Nestopia UE" })
        assertEquals("systeminfo", defs.getValue("oddball").source)
        assertFalse("psx" in defs) // no ROM folder
        root.deleteRecursively()
    }
}

class EmulatorOptionTest {
    private val def = SystemDef("nes", "NES", File("/r/nes"), setOf(".nes"),
        listOf(Command("Mesen", "%EMULATOR_RETROARCH% a"), Command(null, "%EMULATOR_X%"),
            Command("Nestopia UE", "%EMULATOR_RETROARCH% b"), Command("NES.emu (Standalone)", "%EMULATOR_NES-EMU% c")),
        null, null, "bundled")

    @Test fun defaultAndCurrent() {
        val o = Launch.options(def, "Nestopia UE", "NES.emu (Standalone)")
        assertEquals(listOf("Mesen", "Nestopia UE", "NES.emu (Standalone)"), o.map { it.label }) // unlabelled dropped
        assertEquals("Nestopia UE", o.single { it.isDefault }.label)
        assertEquals("NES.emu (Standalone)", o.single { it.isCurrent }.label)
        assertEquals("Mesen", Launch.options(def, null, "Gone").single { it.isCurrent }.label) // unknown choice -> default
        assertEquals("NES-EMU", Launch.emulatorName(o[2].command))
        assertNull(Launch.emulatorName(Command(null, "%ANDROIDAPP%=%FILEINJECT%")))
    }
}
