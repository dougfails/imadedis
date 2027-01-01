package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/** Installed apps join ES-DE's Android Apps system (no separate All Apps shelf). */
class AndroidAppsTest {
    private val systems = """<systemList><system><name>androidapps</name><fullname>Android Apps</fullname>
        <path>%ROMPATH%/androidapps</path><extension>.app</extension><command>%ANDROIDAPP%=%FILEINJECT%</command></system>
        <system><name>nes</name><fullname>NES</fullname><path>%ROMPATH%/nes</path><extension>.nes</extension><command>%EMULATOR_X%</command></system></systemList>"""

    private fun root() = File.createTempDir().also { r ->
        File(r, "ROMs/nes").mkdirs(); File(r, "ROMs/nes/Zelda.nes").writeText("")
    }

    private val apps = listOf(
        InstalledApp("RetroArch", "com.retroarch", "com.retroarch.Main"),
        InstalledApp("Settings", "com.android.settings", "com.android.settings.Settings"),
        InstalledApp("Kodi", "org.xbmc.kodi", "org.xbmc.kodi.Splash"),
    )

    @Test fun appsWithoutFilesJoinTheAppFiles() {
        val r = root()
        File(r, "ROMs/androidapps").mkdirs()
        File(r, "ROMs/androidapps/Kodi Media.app").writeText("org.xbmc.kodi\n")  // ES-DE's file for Kodi
        val lib = Library(Esde(r), EsdeTables(systems, null), installedApps = { apps })
        val g = lib.games("androidapps")!!
        assertEquals(listOf("Kodi Media", "RetroArch", "Settings"), g.map { it.name })   // Kodi once, from its file
        val ra = g.first { it.name == "RetroArch" }
        assertEquals("RetroArch.app", ra.id)
        assertEquals("com.retroarch/com.retroarch.Main", ra.androidPackage)
        assertEquals(3, lib.systems().first { it.def.name == "androidapps" }.gameCount)
        r.deleteRecursively()
    }

    @Test fun shownEvenWithoutAnAndroidAppsFolder() {
        val r = root()
        val lib = Library(Esde(r), EsdeTables(systems, null), installedApps = { apps })
        assertTrue("androidapps" in lib.systemDefs())
        assertEquals(3, lib.games("androidapps")!!.size)
        // and no apps, no shelf
        assertTrue("androidapps" !in Library(Esde(r), EsdeTables(systems, null)).systemDefs())
        r.deleteRecursively()
    }

    @Test fun favouriteOnAnAppWithoutAFile() {
        val r = root()
        val lib = Library(Esde(r), EsdeTables(systems, null), own = File(r, "IMadeDis"), installedApps = { apps })
        lib.setFavorite(lib.games("androidapps")!!.first { it.name == "Settings" }, true, null)
        assertTrue(lib.games("androidapps")!!.first { it.name == "Settings" }.favorite)
        r.deleteRecursively()
    }
}
