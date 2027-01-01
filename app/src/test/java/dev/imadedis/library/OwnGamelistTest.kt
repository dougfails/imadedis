package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/** IMadeDis's own per-game file over ES-DE's gamelist: ES-DE's files are left alone. */
class OwnGamelistTest {
    private val esdeList = "<gameList>\n\t<game>\n\t\t<path>./Zelda.nes</path>\n\t\t<name>Zelda</name>\n\t\t<favorite>true</favorite>\n" +
        "\t\t<playcount>3</playcount>\n\t\t<lastplayed>20261201T101010</lastplayed>\n\t\t<playtime>4000</playtime>\n\t</game>\n</gameList>\n"

    private class Setup(val root: File, val gl: File, val lib: Library, var write: Boolean)

    private fun setup(): Setup {
        val root = File.createTempDir()
        fun w(p: String, t: String = "") = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
        w("ES-DE/custom_systems/es_systems.xml", """<systemList><system><name>nes</name><fullname>NES</fullname>
            <path>%ROMPATH%/nes</path><extension>.nes</extension><command>%EMULATOR_X%</command></system></systemList>""")
        w("ROMs/nes/Zelda.nes"); w("ROMs/nes/Metroid.nes")
        val gl = w("ES-DE/gamelists/nes/gamelist.xml", esdeList)
        lateinit var s: Setup
        val lib = Library(Esde(root), own = File(root, "IMadeDis"), writeEsde = { s.write })
        s = Setup(root, gl, lib, false)
        return s
    }

    private fun Setup.game(name: String) = lib.games("nes")!!.first { it.name == name }
    private fun Setup.ownFile() = File(root, "IMadeDis/gamelists/nes.json")

    @Test fun favouritesStayOutOfEsde() {
        val s = setup()
        s.lib.setFavorite(s.game("Metroid"), true, File(s.root, "backups"))
        assertTrue(s.game("Metroid").favorite)
        s.lib.setFavorite(s.game("Zelda"), false, File(s.root, "backups"))   // ES-DE says favourite; IMadeDis clears it
        assertFalse(s.game("Zelda").favorite)
        assertEquals(esdeList, s.gl.readText())                              // ES-DE's file untouched
        assertFalse(File(s.root, "backups").exists())                        // no backup needed either
        assertEquals("", s.lib.ownFields("nes")["Zelda.nes"]!!["favorite"])
        // back to what ES-DE has: nothing left to keep
        s.lib.setFavorite(s.game("Zelda"), true, null)
        s.lib.setFavorite(s.game("Metroid"), false, null)
        assertTrue(s.lib.ownFields("nes").isEmpty())
        assertTrue(s.game("Zelda").favorite)
        s.root.deleteRecursively()
    }

    @Test fun esdeChangesStillShowForFieldsIMadeDisNeverSet() {
        val s = setup()
        s.lib.setEmulator(s.game("Zelda"), "FCEUmm", null)
        Thread.sleep(1100) // file times have 1 s resolution on some systems
        s.gl.writeText(esdeList.replace("\t\t<playcount>3</playcount>\n", "\t\t<playcount>3</playcount>\n\t\t<genre>Adventure</genre>\n"))
        val g = s.game("Zelda")
        assertEquals("FCEUmm", g.meta["altemulator"])
        assertEquals("Adventure", g.meta["genre"])
        assertTrue(g.favorite)
        s.root.deleteRecursively()
    }

    @Test fun resetIgnoresEsdeHistoryUntilPlayedThereAgain() {
        val s = setup()
        s.lib.resetPlayed(s.game("Zelda"), null, now = "20261207T120000")
        val g = s.game("Zelda")
        assertEquals(0, g.playCount); assertEquals(0L, g.playTime); assertNull(g.lastPlayed)
        assertEquals(esdeList, s.gl.readText())
        Thread.sleep(1100)
        s.gl.writeText(esdeList.replace("20261201T101010", "20261208T090000").replace("<playcount>3", "<playcount>4"))
        assertEquals(4, s.game("Zelda").playCount)
        s.root.deleteRecursively()
    }

    @Test fun writingToEsdeWhenTurnedOn() {
        val s = setup()
        s.lib.setFavorite(s.game("Metroid"), true, null)       // kept by IMadeDis
        s.write = true
        s.lib.setFavorite(s.game("Metroid"), true, File(s.root, "backups"))
        assertTrue(s.gl.readText().contains("<path>./Metroid.nes</path>"))
        assertTrue(s.lib.ownFields("nes").isEmpty())          // ES-DE holds it now
        assertTrue(s.game("Metroid").favorite)
        s.write = false
        s.lib.resetPlayed(s.game("Zelda"), null, now = "20261207T120000")
        assertTrue(s.gl.readText().contains("<playcount>3</playcount>"))
        s.root.deleteRecursively()
    }

    @Test fun ownMediaFirst() {
        val s = setup()
        fun w(p: String) = File(s.root, p).apply { parentFile!!.mkdirs(); writeText("x") }
        val esdeCover = w("ES-DE/downloaded_media/nes/covers/Zelda.png")
        val esdeShot = w("ES-DE/downloaded_media/nes/screenshots/Zelda.png")
        assertEquals(esdeCover, s.game("Zelda").media["covers"])
        val ownCover = w("IMadeDis/media/nes/covers/Zelda.jpg")
        val ownTitle = w("IMadeDis/media/nes/titlescreens/Metroid.png")
        assertEquals(ownCover, s.game("Zelda").media["covers"])
        assertEquals(esdeShot, s.game("Zelda").media["screenshots"])
        assertEquals(ownTitle, s.game("Metroid").media["titlescreens"])
        s.root.deleteRecursively()
    }

    @Test fun editedDetailsFallBackWhenDropped() {
        val s = setup()
        s.lib.setGameFields(s.game("Zelda"), mapOf("desc" to "My hack's story", "developer" to "Me"), null)
        assertEquals("My hack's story", s.game("Zelda").meta["desc"])
        assertEquals(esdeList, s.gl.readText())
        s.lib.dropOwnFields(s.game("Zelda"), listOf("desc"), null)
        assertNull(s.game("Zelda").meta["desc"])                 // ES-DE has none: gone
        assertEquals("Me", s.game("Zelda").meta["developer"])   // the other edit stays
        root(s)
    }

    private fun root(s: Setup) = s.root.deleteRecursively()

    @Test fun systemEmulatorWinsOverEsdesButNotOverAGamesOwn() {
        val s = setup()
        // ES-DE's own system choice in its gamelist
        val withAlt = esdeList.replace("<gameList>\n", "<alternativeEmulator>\n\t<label>Nestopia</label>\n</alternativeEmulator>\n<gameList>\n")
        s.gl.writeText(withAlt)
        assertEquals("Nestopia", s.lib.systems().first { it.def.name == "nes" }.alternativeEmulator)
        s.lib.setSystemEmulator("nes", "FCEUmm")
        assertEquals("FCEUmm", s.lib.systems().first { it.def.name == "nes" }.alternativeEmulator)
        assertEquals("FCEUmm", s.lib.ownSystemEmulator("nes"))
        assertEquals("Nestopia", s.lib.esdeSystemEmulator("nes"))
        // a game's own choice is a per-game record beside it, untouched
        s.lib.setEmulator(s.game("Zelda"), "Mesen", null)
        assertEquals("Mesen", s.game("Zelda").meta["altemulator"])
        assertEquals("FCEUmm", s.lib.ownSystemEmulator("nes"))
        assertEquals(withAlt, s.gl.readText()) // ES-DE's file untouched
        // back to ES-DE's choice
        s.lib.setSystemEmulator("nes", null)
        assertNull(s.lib.ownSystemEmulator("nes"))
        assertEquals("Mesen", s.game("Zelda").meta["altemulator"]) // the game's own record stays
        s.lib.setEmulator(s.game("Zelda"), null, null)
        s.lib.setSystemEmulator("nes", null)
        assertFalse(s.ownFile().exists()) // nothing of IMadeDis's own left: no file
        assertEquals("Nestopia", s.lib.systems().first { it.def.name == "nes" }.alternativeEmulator)
        s.root.deleteRecursively()
    }
}
