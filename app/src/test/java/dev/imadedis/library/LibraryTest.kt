package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/** Fixtures mirror what is on the Retroid (gamelists, PS1 folders, androidapps). */
class LibraryTest {
    @get:Rule val tmp = TemporaryFolder()
    private lateinit var storage: File
    private lateinit var lib: Library

    private fun write(path: String, text: String = "x") =
        File(storage, path).apply { parentFile!!.mkdirs(); writeText(text) }

    private fun sysinfo(name: String, full: String, exts: String) = """System name:
$name

Full system name:
$full

Supported file extensions:
$exts

Launch command:
%EMULATOR_RETROARCH% %EXTRA_LIBRETRO%=core_$name.so %EXTRA_ROM%=%ROM%

Alternative launch commands:
%EMULATOR_ALT% %DATA%=%ROMPROVIDER%
%EMULATOR_ALT2% %DATA%=%ROMSAF%

Platform (for scraping):
$name

Theme folder:
$name
"""

    @Before fun setUp() {
        storage = tmp.newFolder("storage").toShared()
        write("ES-DE/settings/es_settings.xml", """<?xml version="1.0"?>
<string name="MediaDirectory" value="" />
<string name="Theme" value="slot-es-de" />""")

        // GBA: plain files, systeminfo only, scraped metadata
        write("ROMs/gba/systeminfo.txt", sysinfo("gba", "Nintendo Game Boy Advance", ".gba .GBA .zip .ZIP"))
        write("ROMs/gba/Advanced Wars  # GBA.GBA")
        write("ROMs/gba/Golden Sun # GBA.GBA")
        write("ROMs/gba/Kirby (U) [!].gba")
        write("ROMs/gba/notes.txt")
        write("ROMs/gba/.hidden.gba")
        write("ES-DE/gamelists/gba/gamelist.xml", """<?xml version="1.0"?>
<gameList>
	<game>
		<path>./Advanced Wars  # GBA.GBA</path>
		<name>Advance Wars</name>
		<desc>Strategy &amp; tactics.</desc>
		<rating>0.8</rating>
		<playcount>2</playcount>
		<playtime>150</playtime>
		<lastplayed>20261119T150232</lastplayed>
		<favorite>true</favorite>
	</game>
	<game>
		<path>./Golden Sun # GBA.GBA</path>
		<name>Golden Sun</name>
		<hidden>true</hidden>
	</game>
</gameList>""")
        write("ES-DE/downloaded_media/gba/covers/Advanced Wars  # GBA.png")
        write("ES-DE/downloaded_media/gba/covers/Advanced Wars  # GBA.jpg") // png should win
        write("ES-DE/downloaded_media/gba/physicalmedia/Advanced Wars  # GBA.png")
        write("ES-DE/downloaded_media/gba/videos/Advanced Wars  # GBA.mp4")

        // PSX: custom system, folders, cue/bin, multi-disc, alternativeEmulator header
        write("ROMs/psx/systeminfo.txt", sysinfo("psx", "SHOULD BE OVERRIDDEN", ".cue"))
        write("ES-DE/custom_systems/es_systems.xml", """<?xml version="1.0"?>
<systemList>
    <system>
        <name>psx</name>
        <fullname>Sony PlayStation</fullname>
        <path>%ROMPATH%/psx</path>
        <extension>.bin .BIN .cue .CUE .m3u .M3U .chd .CHD</extension>
        <command label="DuckStation (Standalone)">%EMULATOR_DUCKSTATION% %DATA%=%ROMSAF%</command>
        <command label="SwanStation">%EMULATOR_RETROARCH% %EXTRA_ROM%=%ROM%</command>
        <platform>psx</platform>
        <theme>psx</theme>
    </system>
    <system>
        <name>gbh</name>
        <fullname>Game Boy Hacks</fullname>
        <path>%ROMPATH%/gbh</path>
        <extension>.gb</extension>
    </system>
</systemList>""")
        val pa = "PaRappa the Rapper (USA) (En,Fr,De,Es,It)"
        write("ROMs/psx/$pa/$pa.bin"); write("ROMs/psx/$pa/$pa.cue")
        write("ROMs/psx/Tony Hawk (USA)/Tony Hawk (USA).bin") // bin only, no cue
        val vp = "Valkyrie Profile"
        for (d in 1..2) {
            val disc = "Valkyrie Profile (USA) (Disc $d)"
            write("ROMs/psx/$vp/$disc/$disc.bin"); write("ROMs/psx/$vp/$disc/$disc.cue")
        }
        write("ROMs/psx/Compilation/Game A.chd"); write("ROMs/psx/Compilation/Game B.chd")
        write("ROMs/psx/FF7.m3u", "FF7 (Disc 1).chd\nFF7 (Disc 2).chd\n")
        write("ROMs/psx/FF7 (Disc 1).chd"); write("ROMs/psx/FF7 (Disc 2).chd")
        write("ROMs/psx/MGS (USA).m3u/MGS (USA) (Disc 1).chd") // folder interpreted as a file
        write("ES-DE/downloaded_media/psx/covers/MGS (USA).m3u.png")
        write("ROMs/psx/Skipped/noload.txt"); write("ROMs/psx/Skipped/Nope.chd")
        write("ES-DE/gamelists/psx/gamelist.xml", """<?xml version="1.0"?>
<alternativeEmulator>
	<label>DuckStation (Standalone)</label>
</alternativeEmulator>
<gameList>
	<folder>
		<path>./$pa</path>
		<name>PaRappa the Rapper</name>
	</folder>
	<game>
		<path>./$pa/$pa.cue</path>
		<name>PaRappa (game entry)</name>
		<desc>Rap.</desc>
		<playcount>3</playcount>
	</game>
	<folder>
		<path>./$vp</path>
		<name>Valkyrie Profile</name>
	</folder>
</gameList>""")
        write("ES-DE/downloaded_media/psx/covers/$pa.png")
        write("ES-DE/downloaded_media/psx/covers/$pa/$pa.png")
        write("ES-DE/downloaded_media/psx/screenshots/$pa/$pa.png") // only the per-file one exists
        write("ES-DE/downloaded_media/psx/covers/$vp/Valkyrie Profile (USA) (Disc 1).png")

        // Saturn: one .cue listing many (Track NN).bin files
        write("ROMs/saturn/systeminfo.txt", sysinfo("saturn", "Sega Saturn", ".bin .cue .chd"))
        val ea = "Elevator Action^2 - Returns (Japan)"
        write("ROMs/saturn/$ea/$ea.cue", (1..3).joinToString("\n") {
            "FILE \"$ea (Track 0$it).bin\" BINARY\n  TRACK 0$it MODE1/2352\n    INDEX 01 00:00:00" })
        for (i in 1..3) write("ROMs/saturn/$ea/$ea (Track 0$i).bin")

        // androidapps: .app files hold a package name
        write("ROMs/androidapps/systeminfo.txt", sysinfo("androidapps", "Android Apps", ".app"))
        write("ROMs/androidapps/Clock.app", "com.android.deskclock\n")
        write("ES-DE/downloaded_media/androidapps/screenshots/Clock.png")

        // a ROM folder with no systeminfo and no custom entry is ignored
        write("ROMs/bios/scph1001.bin")

        lib = Library(Esde(storage))
    }

    @Test fun systemsCombineCustomAndSysteminfo() {
        val defs = lib.systemDefs()
        assertEquals(setOf("androidapps", "gba", "psx", "saturn"), defs.keys) // gbh has no ROM folder, bios has no definition
        val psx = defs.getValue("psx")
        assertEquals("custom", psx.source)
        assertEquals("Sony PlayStation", psx.fullName)
        assertEquals(listOf("DuckStation (Standalone)", "SwanStation"), psx.commands.map { it.label })
        assertTrue(".cue" in psx.extensions && ".chd" in psx.extensions)
        val gba = defs.getValue("gba")
        assertEquals("systeminfo", gba.source)
        assertEquals("Nintendo Game Boy Advance", gba.fullName)
        assertEquals(3, gba.commands.size)
        assertEquals(setOf(".gba", ".zip"), gba.extensions)
    }

    @Test fun gbaGamesMetadataAndMedia() {
        val games = lib.games("gba")!!
        assertEquals(listOf("Advance Wars", "Kirby (U) [!]"), games.map { it.name }) // hidden excluded, sorted
        val aw = games[0]
        assertEquals("Advanced Wars  # GBA.GBA", aw.id)
        assertEquals("Strategy & tactics.", aw.meta["desc"])
        assertTrue(aw.favorite)
        assertEquals(2, aw.playCount)
        assertEquals(150L, aw.playTime)
        assertEquals("20261119T150232", aw.lastPlayed)
        assertEquals(setOf("covers", "physicalmedia", "videos"), aw.media.keys)
        assertTrue(aw.media.getValue("covers").name.endsWith(".png"))
        assertNull(aw.folder)
        assertEquals(3, lib.games("gba", includeHidden = true)!!.size)
    }

    @Test fun psxFoldersCollapseAndDedupe() {
        val games = lib.games("psx")!!.associateBy { it.name }
        val pa = games.getValue("PaRappa the Rapper") // folder name wins over game entry name
        assertEquals("PaRappa the Rapper (USA) (En,Fr,De,Es,It)/PaRappa the Rapper (USA) (En,Fr,De,Es,It).cue", pa.id)
        assertEquals(1, pa.discs.size)
        assertEquals("Rap.", pa.meta["desc"]) // filled from the game entry
        assertEquals(3, pa.playCount)
        assertTrue(pa.media.getValue("covers").path.endsWith("covers/PaRappa the Rapper (USA) (En,Fr,De,Es,It).png"))
        assertTrue(pa.media.getValue("screenshots").path.endsWith(".png")) // fell back to the per-file key

        val th = games.getValue("Tony Hawk (USA)")
        assertTrue(th.id.endsWith(".bin")) // bin without cue stays

        val vp = games.getValue("Valkyrie Profile")
        assertEquals(2, vp.discs.size)
        assertTrue(vp.id.contains("(Disc 1)"))
        assertNotNull(vp.media["covers"])

        assertEquals("Compilation", games.getValue("Game A").folder) // two different games: not collapsed
        assertEquals("Compilation", games.getValue("Game B").folder)

        assertTrue("FF7" in games) // m3u kept
        assertFalse(games.keys.any { it.startsWith("FF7 (Disc") }) // its discs hidden
        assertFalse("Nope" in games) // noload.txt
        val mgs = games.getValue("MGS (USA)")
        assertEquals("MGS (USA).m3u", mgs.id)
        assertTrue(mgs.media.getValue("covers").name == "MGS (USA).m3u.png")
        assertEquals(setOf("PaRappa the Rapper", "Tony Hawk (USA)", "Valkyrie Profile", "Game A", "Game B", "FF7", "MGS (USA)"), games.keys)
    }

    @Test fun alternativeEmulatorAndCounts() {
        val s = lib.systems().associateBy { it.def.name }
        assertEquals("DuckStation (Standalone)", s.getValue("psx").alternativeEmulator)
        assertEquals(2, s.getValue("gba").gameCount)
        assertEquals(7, s.getValue("psx").gameCount)
    }

    @Test fun multiTrackCueIsOneGame() {
        val g = lib.games("saturn")!!.single()
        assertTrue(g.id.endsWith(".cue"))
        assertNull(g.folder)
        assertEquals(listOf("a b.bin", "t2.bin"), Library.referencedFiles(".cue",
            listOf("FILE \"a b.bin\" BINARY", "  TRACK 01 MODE1/2352", "file t2.bin binary")))
        assertEquals(listOf("track01.bin", "track 02.raw"), Library.referencedFiles(".gdi",
            listOf("2", "1 0 4 2352 track01.bin 0", "2 756 0 2352 \"track 02.raw\" 0")))
    }

    @Test fun androidAppsPackage() {
        val clock = lib.games("androidapps")!!.single()
        assertEquals("Clock", clock.name)
        assertEquals("com.android.deskclock", clock.androidPackage)
        assertNotNull(clock.media["screenshots"])
    }

    @Test fun cacheNoticesGamelistChange() {
        assertEquals(2, lib.games("gba")!!.size)
        val gl = File(storage, "ES-DE/gamelists/gba/gamelist.xml")
        gl.writeText(gl.readText().replace("<hidden>true</hidden>", ""))
        gl.setLastModified(gl.lastModified() + 5000)
        assertEquals(3, lib.games("gba")!!.size)
    }

    @Test fun helpers() {
        assertEquals("a/b", Library.mediaKey("a/b.cue"))
        assertEquals("Game.v1", Library.mediaKey("Game.v1.zip"))
        assertEquals(2, Library.discNumber("X (USA) (Disc 2).bin"))
        assertEquals(1, Library.discNumber("X [CD1 of 2].chd".replace("CD1", "CD 1")))
        assertEquals("X (USA)", Library.titleWithoutDisc("X (USA) (Disc 2)"))
        assertEquals("a/b.gba", Gamelist.normalize("./a/b.gba", File("/r")))
        assertEquals("b.gba", Gamelist.normalize("/r/b.gba", File("/r")))
        assertNull(Gamelist.normalize("/elsewhere/b.gba", File("/r")))
    }

    @Test fun cacheNoticesMediaAddedInsideAMediaFolder() {
        val root = File.createTempDir()
        fun w(p: String) = File(root, p).apply { parentFile!!.mkdirs(); writeText("x") }
        w("ROMs/gba/systeminfo.txt").writeText("System name:\ngba\n\nSupported file extensions:\n.gba\n\nLaunch command:\n%EMULATOR_X%\n")
        w("ROMs/gba/A.gba"); w("ES-DE/downloaded_media/gba/covers/Other.png")
        val lib = Library(Esde(root))
        assertNull(lib.games("gba")!!.single().media["covers"])
        Thread.sleep(1100) // file times have 1 s resolution on some file systems
        w("ES-DE/downloaded_media/gba/covers/A.png")
        assertNotNull(lib.games("gba")!!.single().media["covers"])
        File(root, "ES-DE/downloaded_media/gba/covers/A.png").delete()
        Thread.sleep(1100)
        File(root, "ES-DE/downloaded_media/gba/covers/Other.png").setLastModified(System.currentTimeMillis())
        File(root, "ES-DE/downloaded_media/gba/covers").setLastModified(System.currentTimeMillis())
        assertNull(lib.games("gba")!!.single().media["covers"])
        root.deleteRecursively()
    }
}

