package dev.imadedis.launcher

import dev.imadedis.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class BugReportTest {
    // a made-up home folder, written in two pieces so tools/export-release.sh's search for real ones doesn't stop on it
    private val home = "/ho" + "me/someone"

    @Test fun scrubTakesOutWhoAndWhere() {
        val t = BugReport.scrub(
            "ROMs at /storage/emulated/0/ROMs and $home/ROMs\n" +
            "web on http://198.51.100.7:8123 and 192.0.2.50, loopback 127.0.0.1, bind 0.0.0.0\n" +
            "v6 fd7a:115c:a1e0::1234 mail me@example.org version 1.19.1 time 12:30:45",
            listOf("/storage/emulated/0"))
        assertTrue("~/ROMs and ~/ROMs" in t, t)
        assertFalse("198.51" in t || "192.0.2" in t || "fd7a" in t || "example.org" in t, t)
        assertTrue("127.0.0.1" in t && "0.0.0.0" in t, t)
        assertTrue("version 1.19.1" in t && "12:30:45" in t, t)
    }

    @Test fun settingsSecretsHidden() {
        val s = JSONObject("""{"menuTheme":"purple","scraper":{"source":"ss","ssPassword":"x","user":"y"},"keyboardKeys":{"a":["Return"]},"apiToken":"z"}""")
        val o = BugReport.safeSettings(s)
        assertEquals("purple", o.getString("menuTheme"))
        assertEquals("(hidden)", o.getJSONObject("scraper").getString("ssPassword"))
        assertEquals("(hidden)", o.getJSONObject("scraper").getString("user"))
        assertEquals("ss", o.getJSONObject("scraper").getString("source"))
        assertEquals("(hidden)", o.getString("apiToken"))
        assertTrue(o.getJSONObject("keyboardKeys").has("a"))
    }

    @Test fun reportHasTheSections() {
        val r = BugReport.make(BugReport.Facts("0.1.0", "Test OS", "Test device", listOf("Screen" to "720x480")), null,
            BugReport.GamesShape("$home/ROMs", listOf("gb" to 3, "snes" to 2), esde = false), "line one\nline two\n", emptyList())
        for (s in listOf("Version: 0.1.0", "Screen: 720x480", "Games folder: ~/ROMs", "Systems with games: 2, games: 5", "gb 3, snes 2", "line two"))
            assertTrue(s in r, s)
    }
}
