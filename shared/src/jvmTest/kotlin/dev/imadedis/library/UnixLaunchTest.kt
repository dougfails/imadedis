package dev.imadedis.library

import dev.imadedis.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class UnixLaunchTest {
    private fun tmp(): java.io.File = kotlin.io.path.createTempDirectory("unixlaunch").toFile()

    private val bundled = """<?xml version="1.0"?>
<ruleList>
  <emulator name="RETROARCH">
    <rule type="systempath"><entry>retroarch</entry></rule>
    <rule type="staticpath"><entry>~/Applications/RetroArch-Linux*.AppImage</entry></rule>
  </emulator>
  <core name="RETROARCH">
    <rule type="corepath"><entry>~/.config/retroarch/cores</entry><entry>/nowhere/cores</entry></rule>
  </core>
  <emulator name="DOLPHIN"><rule type="systempath"><entry>dolphin-emu</entry></rule></emulator>
</ruleList>"""

    @Test fun retroArchAppImageAndCore() {
        val home = tmp()
        java.io.File(home, "Applications").mkdirs()
        java.io.File(home, "Applications/RetroArch-Linux-x86_64.AppImage").writeText("")
        java.io.File(home, "Applications/RetroArch-Linux-1.19.AppImage").writeText("")
        java.io.File(home, ".config/retroarch/cores").mkdirs()
        java.io.File(home, ".config/retroarch/cores/snes9x_libretro.so").writeText("")
        val rules = UnixFindRules.parse(bundled)
        val rom = File(home.path + "/roms/snes/Super Mario World (USA).sfc")
        val p = UnixLaunch.plan(Command("Snes9x", "%EMULATOR_RETROARCH% -L %CORE_RETROARCH%/snes9x_libretro.so %ROM%"),
            rom, File(home.path + "/roms/snes"), "snes", "Super Mario World", rules, home.path, emptyList())
        assertEquals("${home.path}/Applications/RetroArch-Linux-x86_64.AppImage -L ${home.path}/.config/retroarch/cores/snes9x_libretro.so " +
            "${home.path}/roms/snes/Super\\ Mario\\ World\\ \\(USA\\).sfc", p.shell)
        assertEquals(null, p.startDir)
    }

    @Test fun systemPathWinsAndCustomReplacesBundled() {
        val home = tmp(); val bin = java.io.File(home, "bin").apply { mkdirs() }
        java.io.File(bin, "dolphin-emu").writeText("")
        java.io.File(home, "launchers").mkdirs(); java.io.File(home, "launchers/dolphin.sh").writeText("")
        val custom = """<ruleList><emulator name="DOLPHIN"><rule type="staticpath"><entry>~/launchers/dolphin.sh</entry></rule></emulator></ruleList>"""
        val c = Command("Dolphin", "%EMULATOR_DOLPHIN% -b -e %ROM%")
        val rom = File(home.path + "/gc/Game's.iso")
        // bundled only: found in PATH
        assertEquals("${bin.path}/dolphin-emu -b -e ${home.path}/gc/Game\\'s.iso",
            UnixLaunch.plan(c, rom, File(home.path + "/gc"), "gc", "G", UnixFindRules.parse(bundled), home.path, listOf(bin.path)).shell)
        // EmuDeck-style custom rule replaces the bundled one (PATH is not looked at any more)
        assertEquals("${home.path}/launchers/dolphin.sh -b -e ${home.path}/gc/Game\\'s.iso",
            UnixLaunch.plan(c, rom, File(home.path + "/gc"), "gc", "G", UnixFindRules.parse(custom, bundled), home.path, listOf(bin.path)).shell)
    }

    @Test fun startDirInjectAndPlainCommands() {
        val home = tmp()
        java.io.File(home, "roms/ports").mkdirs()
        java.io.File(home, "roms/ports/Doom.args").writeText("-iwad doom.wad\n-fast")
        val rules = UnixFindRules.parse(bundled)
        val rom = File(home.path + "/roms/ports/Doom.sh")
        val p = UnixLaunch.plan(Command("Script", "%STARTDIR%=~/.mame /bin/bash %ROM% %INJECT%=%BASENAME%.args -rompath %GAMEDIR%\\;%ROMPATH%/adam"),
            rom, File(home.path + "/roms/ports"), "ports", "Doom", rules, home.path, emptyList())
        assertEquals("${home.path}/.mame", p.startDir)
        assertEquals("/bin/bash ${home.path}/roms/ports/Doom.sh -iwad doom.wad -fast -rompath ${home.path}/roms/ports\\;${home.path}/roms/ports/adam", p.shell)
        assertTrue(!p.background)
    }

    @Test fun missingEmulatorOrCoreSaysSo() {
        val home = tmp()
        val rules = UnixFindRules.parse(bundled)
        val rom = File(home.path + "/x.sfc")
        assertFailsWith<LaunchError> { UnixLaunch.plan(Command("Snes9x", "%EMULATOR_RETROARCH% -L %CORE_RETROARCH%/snes9x_libretro.so %ROM%"), rom, File(home.path), "snes", "x", rules, home.path, emptyList()) }
        assertFailsWith<LaunchError> { UnixLaunch.plan(Command("X", "%EMULATOR_NOPE% %ROM%"), rom, File(home.path), "snes", "x", rules, home.path, emptyList()) }
        java.io.File(home, "bin").mkdirs(); java.io.File(home, "bin/retroarch").writeText("")
        assertFailsWith<LaunchError> { UnixLaunch.plan(Command("Snes9x", "%EMULATOR_RETROARCH% -L %CORE_RETROARCH%/snes9x_libretro.so %ROM%"), rom, File(home.path), "snes", "x", rules, home.path, listOf(home.path + "/bin")) }
        assertTrue(!UnixLaunch.available(Command("Snes9x", "%EMULATOR_RETROARCH% -L %CORE_RETROARCH%/snes9x_libretro.so %ROM%"), rules, home.path, listOf(home.path + "/bin")))
        assertTrue(UnixLaunch.available(Command("RA", "%EMULATOR_RETROARCH% %ROM%"), rules, home.path, listOf(home.path + "/bin")))
    }
}
