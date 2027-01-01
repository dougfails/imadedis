package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Test
import dev.imadedis.io.File

/** Region groups (snes / snesna / sfc) shown as one shelf; games keep their own systems. */
class SystemGroupsTest {
    private fun sys(n: String, full: String) = """<system><name>$n</name><fullname>$full</fullname><path>%ROMPATH%/$n</path>
        <extension>.sfc .nes</extension><command label="A">a %ROM%</command><command label="B">b %ROM%</command></system>"""
    private val xml = "<systemList>" + sys("snes", "SNES") + sys("snesna", "SNES NA") + sys("sfc", "Super Famicom") +
        sys("nes", "NES") + sys("famicom", "Famicom") + sys("gb", "Game Boy") + "</systemList>"

    private fun root() = File.createTempDir().also { r ->
        for ((d, f) in listOf("snesna" to "Zelda.sfc", "snesna" to "Mario.sfc", "sfc" to "Bahamut.sfc", "sfc" to "Mario.sfc",
                "nes" to "Metroid.nes", "gb" to "Tetris.nes")) { File(r, "ROMs/$d").mkdirs(); File(r, "ROMs/$d/$f").writeText("x") }
    }

    @Test fun groupsWithGamesInTwoSystemsBecomeOneShelf() {
        val r = root()
        var merge = true
        val lib = Library(Esde(r), EsdeTables(xml, null), own = File(r, "IMadeDis"), mergeRegions = { merge })
        val shelves = lib.shelves().filter { it.gameCount > 0 }
        // snesna is the first member with games: the shelf's key; nes alone (famicom empty) stays as it was
        assertEquals(listOf("gb", "nes", "snesna"), shelves.map { it.def.name }.sorted())
        val snes = shelves.first { it.def.name == "snesna" }
        assertEquals("Nintendo SNES / Super Famicom", snes.def.fullName)
        assertEquals(4, snes.gameCount)
        assertEquals("NES", shelves.first { it.def.name == "nes" }.def.fullName)
        // both Marios, each with its own system
        val games = lib.shelfGames("snesna")!!
        assertEquals(listOf("Bahamut", "Mario", "Mario", "Zelda"), games.map { it.name })
        assertEquals(setOf("snesna", "sfc"), games.filter { it.name == "Mario" }.map { it.system }.toSet())
        assertEquals("snesna", lib.shelfOf("sfc"))
        assertEquals("gb", lib.shelfOf("gb"))
        // the shelf's emulator choice goes to every member
        lib.setShelfEmulator("snesna", "B")
        assertEquals("B", lib.ownSystemEmulator("snesna")); assertEquals("B", lib.ownSystemEmulator("sfc"))
        lib.setShelfEmulator("snesna", null)
        assertEquals(null, lib.ownSystemEmulator("sfc"))
        // separate, as ES-DE
        merge = false
        assertEquals(listOf("gb", "nes", "sfc", "snesna"), lib.shelves().filter { it.gameCount > 0 }.map { it.def.name }.sorted())
        assertEquals(2, lib.shelfGames("snesna")!!.size)
        assertEquals("sfc", lib.shelfOf("sfc"))
        r.deleteRecursively()
    }
}
