package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

class GamesFolderTest {
    private val esSystems = File("src/main/assets/esde/es_systems.xml").readText()

    @Test fun findsUsualPlacesAndCountsSystems() {
        val root = File.createTempDir(); val sd = File.createTempDir()
        fun w(base: File, p: String) = File(base, p).apply { parentFile!!.mkdirs(); writeText("x") }
        w(root, "roms/gba/Game.gba"); w(root, "roms/nes/systeminfo.txt"); File(root, "roms/notasystem").mkdirs()
        w(sd, "Emulation/ROMS/snes/Game.sfc")
        val known = setOf("gba", "nes", "snes")
        val found = GamesFolder.look(listOf(root, sd), emptyList(), known)
        assertEquals(2, found.size)
        assertEquals(1, found[0].systemsWithGames); assertEquals(2, found[0].systemFolders) // nes has only systeminfo.txt
        assertEquals("ROMS", found[1].dir.name)                                                // case kept as on disk
        root.deleteRecursively(); sd.deleteRecursively()
    }

    @Test fun createsEveryFolderLikeEsdeAndKeepsWhatIsThere() {
        val root = File.createTempDir()
        val systems = GamesFolder.systemsOf(esSystems)
        assertTrue("ES-DE's Android table has ${systems.size} systems", systems.size > 100)
        File(root, "ROMs/gba").mkdirs(); File(root, "ROMs/gba/systeminfo.txt").writeText("mine")
        File(root, "ROMs/gba/Game.gba").writeText("rom")
        val made = GamesFolder.create(File(root, "ROMs"), systems)
        val folders = systems.map { it.folder.lowercase() }.distinct()
        assertEquals(folders.size - 1, made)
        assertEquals("mine", File(root, "ROMs/gba/systeminfo.txt").readText())   // left alone
        assertEquals("rom", File(root, "ROMs/gba/Game.gba").readText())
        assertFalse(File(root, "ROMs/bios").exists() && systems.none { it.folder == "bios" })
        // our systeminfo.txt reads back as ES-DE's does
        val nes = Systems.parseSystemInfo(File(root, "ROMs/nes/systeminfo.txt").readText(), File(root, "ROMs/nes"))!!
        assertEquals("nes", nes.name); assertTrue(".nes" in nes.extensions); assertTrue(nes.commands.isNotEmpty())
        root.deleteRecursively()
    }

    @Test fun libraryWorksWithoutEsdeInstalled() {
        val root = File.createTempDir()
        val games = File(root, "MyGames")
        GamesFolder.create(games, GamesFolder.systemsOf(esSystems))
        File(games, "gba/Advance Wars (USA).gba").writeText("rom")
        val esde = Esde(root).apply { chosen = { games.path } }   // no ES-DE folder at all
        val lib = Library(esde, EsdeTables(esSystems, null), own = File(root, "IMadeDis"))
        val sys = lib.systems().filter { it.gameCount > 0 }
        assertEquals(listOf("gba"), sys.map { it.def.name })
        assertEquals("Advance Wars (USA)", lib.games("gba")!!.single().name)
        assertTrue(sys.single().def.commands.isNotEmpty())                 // launch commands from the bundled table
        lib.setFavorite(lib.games("gba")!!.single(), true, null)
        assertTrue(lib.games("gba")!!.single().favorite)
        assertFalse(File(root, "ES-DE").exists())                          // nothing of ES-DE's was made
        root.deleteRecursively()
    }
}
