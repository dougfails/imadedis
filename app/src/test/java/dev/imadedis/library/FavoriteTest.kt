package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

class FavoriteTest {
    private val romDir = File("/storage/emulated/0/ROMs/psx")

    private val sample = """<?xml version="1.0"?>
<alternativeEmulator>
	<label>DuckStation (Standalone)</label>
</alternativeEmulator>
<gameList>
	<folder>
		<path>./PaRappa the Rapper (USA)</path>
		<name>PaRappa the Rapper</name>
		<desc>Kick, punch, it's all in the mind &amp; more.</desc>
	</folder>
	<game>
		<path>./Tom &amp; Jerry.bin</path>
		<name>Tom and Jerry</name>
		<favorite>true</favorite>
		<playcount>3</playcount>
	</game>
</gameList>
"""

    @Test fun addToExistingEntryKeepsEverythingElse() {
        val out = GamelistWriter.setField(sample, romDir, "PaRappa the Rapper (USA)", true, "favorite", "true", "x")!!
        assertEquals(sample.replace("more.</desc>\n", "more.</desc>\n\t\t<favorite>true</favorite>\n"), out)
        assertEquals("true", Gamelist.parse(out, romDir).entries.getValue("PaRappa the Rapper (USA)").fields["favorite"])
        assertEquals("DuckStation (Standalone)", Gamelist.parse(out, romDir).alternativeEmulator)
    }

    @Test fun removeMatchesEscapedPath() {
        val out = GamelistWriter.setField(sample, romDir, "Tom & Jerry.bin", false, "favorite", null, null)!!
        assertEquals(sample.replace("\t\t<favorite>true</favorite>\n", ""), out)
        assertNull(GamelistWriter.setField(out, romDir, "Tom & Jerry.bin", false, "favorite", null, null)) // already gone
        assertNull(GamelistWriter.setField(sample, romDir, "Tom & Jerry.bin", false, "favorite", "true", null)) // unchanged
    }

    @Test fun newEntryAndNewFile() {
        val out = GamelistWriter.setField(sample, romDir, "Silent Hill (USA).chd", false, "favorite", "true", "Silent <Hill>")!!
        assertTrue(out.endsWith("\t<game>\n\t\t<path>./Silent Hill (USA).chd</path>\n\t\t<name>Silent &lt;Hill&gt;</name>\n\t\t<favorite>true</favorite>\n\t</game>\n</gameList>\n"))
        val e = Gamelist.parse(out, romDir).entries.getValue("Silent Hill (USA).chd")
        assertEquals("Silent <Hill>", e.fields["name"])
        val fresh = GamelistWriter.setField(null, romDir, "a.bin", false, "favorite", "true", null)!!
        assertEquals("true", Gamelist.parse(fresh, romDir).entries.getValue("a.bin").fields["favorite"])
    }

    @Test fun libraryToggleOnCollapsedFolder() {
        val root = File.createTempDir()
        fun w(p: String, t: String = "") = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
        w("ES-DE/custom_systems/es_systems.xml", """<systemList><system><name>psx</name><fullname>PS</fullname>
            <path>%ROMPATH%/psx</path><extension>.cue .bin .chd</extension><command>%EMULATOR_X%</command></system></systemList>""")
        w("ROMs/psx/PaRappa the Rapper (USA)/PaRappa.cue"); w("ROMs/psx/PaRappa the Rapper (USA)/PaRappa.bin")
        w("ROMs/psx/Silent Hill (USA).chd")
        w("ES-DE/gamelists/psx/gamelist.xml", sample)
        val lib = Library(Esde(root))
        val backups = File(root, "IMadeDis/backups/gamelists")
        fun game(name: String) = lib.games("psx")!!.first { it.name == name }

        val pa = game("PaRappa the Rapper")
        assertFalse(pa.favorite)
        lib.setFavorite(pa, true, backups)
        assertTrue(game("PaRappa the Rapper").favorite)
        assertEquals(sample, File(backups, "psx.xml").readText()) // original kept
        assertTrue(File(root, "ES-DE/gamelists/psx/gamelist.xml").readText().contains("more.</desc>\n\t\t<favorite>true</favorite>\n\t</folder>"))

        lib.setFavorite(game("PaRappa the Rapper"), false, backups)
        assertFalse(game("PaRappa the Rapper").favorite)

        lib.setFavorite(game("Silent Hill (USA)"), true, backups) // no entry yet
        assertTrue(game("Silent Hill (USA)").favorite)
        assertEquals(sample, File(backups, "psx.xml").readText()) // backup only written once
        root.deleteRecursively()
    }
}

class EmulatorChoiceTest {
    @Test fun writeAndClear() {
        val root = File.createTempDir()
        fun w(p: String, t: String = "") = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
        w("ES-DE/custom_systems/es_systems.xml", """<systemList><system><name>nes</name><fullname>NES</fullname>
            <path>%ROMPATH%/nes</path><extension>.nes</extension>
            <command label="Mesen">%EMULATOR_RETROARCH% a</command><command label="FCEUmm">%EMULATOR_RETROARCH% b</command></system></systemList>""")
        w("ROMs/nes/Zelda.nes")
        val original = "<gameList>\n\t<game>\n\t\t<path>./Zelda.nes</path>\n\t\t<name>Zelda</name>\n\t</game>\n</gameList>\n"
        val gl = w("ES-DE/gamelists/nes/gamelist.xml", original)
        val lib = Library(Esde(root))
        fun zelda() = lib.games("nes")!!.single()
        lib.setEmulator(zelda(), "FCEUmm", null)
        assertEquals("FCEUmm", zelda().meta["altemulator"])
        assertEquals("FCEUmm", Launch.chooseCommand(lib.systemDefs().getValue("nes"), null, zelda().meta["altemulator"])!!.label)
        lib.setEmulator(zelda(), null, null)
        assertNull(zelda().meta["altemulator"])
        assertEquals(original, gl.readText())
        root.deleteRecursively()
    }

    @Test fun resetToUnplayedClearsEsdeHistoryOnly() {
        val root = File.createTempDir()
        fun w(p: String, t: String = "") = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
        w("ES-DE/custom_systems/es_systems.xml", """<systemList><system><name>nes</name><fullname>NES</fullname>
            <path>%ROMPATH%/nes</path><extension>.nes</extension><command>%EMULATOR_X%</command></system></systemList>""")
        w("ROMs/nes/Zelda.nes")
        val unplayed = "<gameList>\n\t<game>\n\t\t<path>./Zelda.nes</path>\n\t\t<name>Zelda</name>\n\t\t<favorite>true</favorite>\n\t</game>\n</gameList>\n"
        val played = unplayed.replace("\t\t<favorite>true</favorite>\n",
            "\t\t<favorite>true</favorite>\n\t\t<playcount>3</playcount>\n\t\t<lastplayed>20261201T101010</lastplayed>\n\t\t<playtime>4000</playtime>\n")
        val gl = w("ES-DE/gamelists/nes/gamelist.xml", played)
        val lib = Library(Esde(root))
        val g = lib.games("nes")!!.single()
        val log = ShelfLog()
        log.addPlay("nes", g.id, 900, 1_796_000_000)
        assertFalse(log.look(g, 1_796_100_000).wrap)
        lib.setGameFields(g, mapOf("playcount" to null, "playtime" to null, "lastplayed" to null), File(root, "backups"))
        log.resetUnplayed("nes", g.id, 1_796_100_000)
        assertEquals(unplayed, gl.readText())                       // only the three fields went
        assertEquals(played, File(root, "backups/nes.xml").readText()) // original kept
        val fresh = lib.games("nes")!!.single()
        val look = log.look(fresh, 1_796_100_000)
        assertTrue(look.wrap); assertEquals(0, look.dust); assertEquals(0, look.wear)
        assertEquals(0L, log.kept(fresh).seconds)
        root.deleteRecursively()
    }
}

