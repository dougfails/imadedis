package dev.imadedis.library

import dev.imadedis.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** A card laid out for Slot / Fragile (Games/GB, Labels/GB) or NextUI (Roms/Game Boy (GB)). */
class SlotLayoutTest {
    private val systems = """<systemList>
        <system><name>gb</name><fullname>Nintendo Game Boy</fullname><path>%ROMPATH%/gb</path><extension>.gb .zip</extension><command>%EMULATOR_RETROARCH%</command></system>
        <system><name>psx</name><fullname>Sony PlayStation</fullname><path>%ROMPATH%/psx</path><extension>.cue .chd .m3u</extension><command>%EMULATOR_RETROARCH%</command></system>
        </systemList>"""

    private fun card(gamesDir: String, gbFolder: String, psFolder: String): Pair<File, Library> {
        val r = File.createTempDir()
        File(r, "$gamesDir/$gbFolder").mkdirs(); File(r, "$gamesDir/$psFolder").mkdirs(); File(r, "$gamesDir/Ports").mkdirs()
        File(r, "$gamesDir/$gbFolder/Tetris (USA).gb").writeText("")
        File(r, "$gamesDir/$gbFolder/Tetris (USA).sav").writeText("")
        File(r, "$gamesDir/$psFolder/Crash.cue").writeText("")
        File(r, "Labels/$gbFolder").mkdirs(); File(r, "Labels/$gbFolder/Tetris (USA).png").writeText("x")
        val esde = Esde(r).also { e -> e.chosen = { File(r, gamesDir).path } }
        return r to Library(esde, EsdeTables(systems, null))
    }

    @Test fun slotFolders() {
        val (r, lib) = card("Games", "GB", "PS")
        assertEquals(setOf("gb", "psx"), lib.systemDefs().keys)
        val g = lib.games("gb")!!
        assertEquals(listOf("Tetris (USA)"), g.map { it.name }) // the .sav is not a game
        assertTrue(g[0].media[Library.LABELS]!!.path.endsWith("Labels/GB/Tetris (USA).png"))
        assertEquals(1, lib.games("psx")!!.size)
        r.deleteRecursively()
    }

    @Test fun nextUiFolders() {
        val (r, lib) = card("Roms", "Game Boy (GB)", "Sony PlayStation (PS)")
        assertEquals(setOf("gb", "psx"), lib.systemDefs().keys)
        assertEquals(1, lib.games("gb")!!.size)
        r.deleteRecursively()
    }

    @Test fun tags() {
        assertEquals("gba", FolderNames.systemFor("GBA"))
        assertEquals("snes", FolderNames.systemFor("Super Nintendo (SFC)"))
        assertNull(FolderNames.systemFor("Ports Collection"))
    }
}
