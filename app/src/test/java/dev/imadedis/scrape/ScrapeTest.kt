package dev.imadedis.scrape

import dev.imadedis.library.Esde
import dev.imadedis.library.Library
import dev.imadedis.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

class ScrapeTest {
    private val ssReply = """
    {"header":{"success":"true"},"response":{
      "ssuser":{"id":"player","requeststoday":"12","maxrequestsperday":"20000","requestskotoday":"1","maxrequestskoperday":"2000","maxrequestspermin":"256","maxthreads":"1"},
      "jeu":{"id":"3","noms":[{"region":"ss","text":"Golden Sun SS"},{"region":"us","text":"Golden Sun"},{"region":"jp","text":"Ougon no Taiyou"}],
        "synopsis":[{"langue":"fr","text":"Texte"},{"langue":"en","text":"Isaac's quest."}],
        "dates":[{"region":"jp","text":"2001-08-01"},{"region":"us","text":"2001-11-11"}],
        "developpeur":{"id":"1","text":"Camelot"},"editeur":{"id":"2","text":"Nintendo"},
        "genres":[{"id":"7","noms":[{"langue":"de","text":"Rollenspiel"},{"langue":"en","text":"Role Playing Game"}]}],
        "joueurs":{"text":"1"},"note":{"text":"17"},
        "medias":[
          {"type":"box-2D","region":"jp","url":"https://x/jp box.png","format":"png"},
          {"type":"box-2D","region":"us","url":"https://x/us box.png","format":"png"},
          {"type":"sstitle","region":"wor","url":"https://x/title","format":"png"},
          {"type":"ss","url":"https://x/ss","format":"jpg"},
          {"type":"wheel-hd","region":"us","url":"https://x/wheelhd","format":"png"},
          {"type":"video","url":"https://x/v","format":"mp4"},
          {"type":"video-normalized","url":"https://x/vn","format":"mp4"}]}}}"""

    @Test fun parsesScreenScraperReply() {
        val root = JSONObject(ssReply)
        val g = ScreenScraperParse.game(root, ScrapeOptions(source = "screenscraper", region = "us"))!!
        assertEquals("Golden Sun", g.fields["name"])
        assertEquals("Isaac's quest.", g.fields["desc"])
        assertEquals("20011111T000000", g.fields["releasedate"])
        assertEquals("Camelot", g.fields["developer"]); assertEquals("Nintendo", g.fields["publisher"])
        assertEquals("Role Playing Game", g.fields["genre"]); assertEquals("1", g.fields["players"])
        assertEquals("0.85", g.fields["rating"])
        assertEquals("https://x/us%20box.png", g.media[MediaKind.COVERS]!!.url)
        assertEquals("https://x/title", g.media[MediaKind.TITLESCREENS]!!.url)
        assertEquals("jpg", g.media[MediaKind.SCREENSHOTS]!!.ext)
        assertEquals("https://x/wheelhd", g.media[MediaKind.MARQUEES]!!.url) // "wheel" missing -> "wheel-hd"
        assertEquals("https://x/vn", g.media[MediaKind.VIDEOS]!!.url)        // normalized preferred
        assertNull(g.media[MediaKind.MANUALS])
        // Japan preference
        val jp = ScreenScraperParse.game(root, ScrapeOptions(source = "screenscraper", region = "jp"))!!
        assertEquals("Ougon no Taiyou", jp.fields["name"]); assertEquals("https://x/jp%20box.png", jp.media[MediaKind.COVERS]!!.url)
        val q = ScreenScraperParse.quota(root)!!
        assertEquals(256, q.maxPerMin); assertFalse(q.exhausted)
        assertTrue(q.copy(requestsToday = 19999).exhausted)
    }

    @Test fun placeholderMediaIsSkipped() {
        val reply = JSONObject("""{"response":{"jeu":{"id":"1","medias":[
            {"type":"box-2D-back","region":"us","url":"https://x/us","format":"png","size":"356"},
            {"type":"box-2D-back","region":"ss","url":"https://x/ss","format":"png","size":"432477"}]}}}""")
        val g = ScreenScraperParse.game(reply, ScrapeOptions(source = "screenscraper", region = "us"))!!
        assertEquals("https://x/ss", g.media[MediaKind.BACKCOVERS]!!.url)
    }

    @Test fun dates() {
        assertEquals("19980101T000000", ScreenScraperParse.esdeDate("1998"))
        assertEquals("19980301T000000", ScreenScraperParse.esdeDate("1998-03"))
        assertNull(ScreenScraperParse.esdeDate("unknown"))
        assertEquals("1", ScreenScraperParse.esdeRating(1.0)); assertEquals("0.5", ScreenScraperParse.esdeRating(0.5))
    }

    private val index = listOf("Advance Wars (USA)", "Advance Wars (Europe) (En,Fr,De,Es)", "Advance Wars (USA) (Beta)",
        "Golden Sun (USA, Europe)", "Mario & Luigi - Superstar Saga (USA)", "Mario _ Luigi - Superstar Saga (Europe)",
        "Kirby (Japan)", "Kirby (USA)")

    @Test fun libretroMatching() {
        val html = index.joinToString("") { "<a href=\"${java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")}.png\">x</a>" }
        assertEquals(index, Libretro.parseIndex(html))
        assertEquals("Golden Sun (USA, Europe)", Libretro.pick("Golden Sun (USA, Europe)", null, index, "us"))        // exact
        assertEquals("Advance Wars (USA)", Libretro.pick("Advanced Wars  # GBA", "Advance Wars", index, "us"))       // by gamelist name
        assertEquals("Advance Wars (Europe) (En,Fr,De,Es)", Libretro.pick("Advance Wars", null, index, "eu"))
        assertEquals("Golden Sun (USA, Europe)", Libretro.pick("Golden Sun # GBA", null, index, "us"))
        assertEquals("Kirby (USA)", Libretro.pick("Kirby", null, index, "us"))
        assertEquals("Kirby (Japan)", Libretro.pick("Kirby", null, index, "jp"))
        assertNull(Libretro.pick("Unknown Game", "Also Unknown", index, "us"))
        assertEquals("Mario _ Luigi - Superstar Saga (Europe)", Libretro.safeName("Mario & Luigi - Superstar Saga (Europe)"))
    }

    @Test fun pacer() {
        var now = 0L; val slept = ArrayList<Long>()
        val p = Pacer(minGapMs = 1000, clock = { now }, sleep = { slept += it; now += it })
        p.await(); now += 200; p.await()
        assertEquals(listOf(800L), slept)
        p.perMinute = 20 // 3.3 s with the margin
        now += 100; p.await()
        assertEquals(3300L - 100, slept.last())
    }

    // ------------------------------------------------------------------ full runs on a fake ES-DE + fake network
    private class FakeHttp(val routes: (String) -> Http.Resp) : Http {
        val gets = ArrayList<String>(); val downloads = ArrayList<String>()
        override fun get(url: String): Http.Resp { gets += url; return routes(url) }
        override fun download(url: String, to: File): Int {
            downloads += url
            val r = routes(url); if (r.code != 200) return r.code
            to.parentFile!!.mkdirs(); to.writeBytes(r.body); return 200
        }
    }

    private fun tree(): File {
        val root = File.createTempDir()
        fun w(p: String, t: String = "x") = File(root, p).apply { parentFile!!.mkdirs(); writeText(t) }
        w("ES-DE/custom_systems/es_systems.xml", """<systemList><system><name>gba</name><fullname>Game Boy Advance</fullname>
            <path>%ROMPATH%/gba</path><extension>.gba .GBA</extension><command>%EMULATOR_X%</command><platform>gba</platform></system></systemList>""")
        w("ROMs/gba/Golden Sun # GBA.GBA", "rom bytes")
        w("ROMs/gba/Advanced Wars  # GBA.GBA", "rom2")
        w("ES-DE/gamelists/gba/gamelist.xml", "<gameList>\n\t<game>\n\t\t<path>./Advanced Wars  # GBA.GBA</path>\n\t\t<name>Advance Wars</name>\n\t\t<desc>Mine.</desc>\n\t</game>\n</gameList>\n")
        w("ES-DE/downloaded_media/gba/covers/Advanced Wars  # GBA.png", "existing cover")
        return root
    }

    @Test fun libretroRunFillsOnlyMissingArt() {
        val root = tree()
        val lib = Library(Esde(root))
        val tree = dev.imadedis.json.JSONObject().put("truncated", false).put("tree", dev.imadedis.json.JSONArray(
            (index.map { "Named_Boxarts/$it.png" } + index.map { "Named_Titles/$it.png" } + listOf("README.md")).map { dev.imadedis.json.JSONObject().put("path", it) }))
        val http = FakeHttp { url ->
            when {
                url == Libretro.treeUrl("Nintendo - Game Boy Advance") -> Http.Resp(200, tree.toString().toByteArray())
                url.startsWith(Libretro.RAW + "/Nintendo_-_Game_Boy_Advance/master/") && url.endsWith(".png") -> Http.Resp(200, "PNG:${url.substringAfterLast('/')}".toByteArray())
                else -> Http.Resp(404, ByteArray(0))
            }
        }
        val s = Scraper(lib, http, { SsCreds("", "", "IMadeDis", null, null) }, null,
            pacer = Pacer(0, sleep = {}), libretroPacer = Pacer(0, sleep = {}))
        s.run(ScrapeOptions(source = "libretro", media = setOf(MediaKind.COVERS, MediaKind.TITLESCREENS)))
        val media = File(root, "ES-DE/downloaded_media/gba")
        assertEquals("PNG:Golden Sun (USA, Europe).png", java.net.URLDecoder.decode(File(media, "covers/Golden Sun # GBA.png").readText(), "UTF-8"))
        assertEquals("existing cover", File(media, "covers/Advanced Wars  # GBA.png").readText()) // left alone
        assertTrue(File(media, "titlescreens/Advanced Wars  # GBA.png").isFile)                  // missing kind filled, via gamelist name
        assertEquals(3, s.status.files); assertFalse(s.status.running); assertNull(s.status.stopReason)
        assertTrue(lib.games("gba")!!.first { it.name == "Golden Sun # GBA" }.media["covers"] != null) // library sees it
        root.deleteRecursively()
    }

    @Test fun screenScraperRunWritesArtAndOnlyEmptyDetails() {
        val root = tree()
        val lib = Library(Esde(root))
        val http = FakeHttp { url ->
            when {
                url.contains("jeuInfos.php") && url.contains("Golden%20Sun") -> Http.Resp(200, ssReply.toByteArray())
                url.contains("jeuInfos.php") -> Http.Resp(200, ssReply.replace("Golden Sun", "Advance Wars").toByteArray())
                url.startsWith("https://x/") -> Http.Resp(200, ByteArray(8192) { 7 }) // real art is bigger than a placeholder
                else -> Http.Resp(404, ByteArray(0))
            }
        }
        val s = Scraper(lib, http, { SsCreds("dev", "pw", "IMadeDis", "player", "secret") }, File(root, "backups"),
            pacer = Pacer(0, sleep = {}))
        s.run(ScrapeOptions(source = "screenscraper", media = setOf(MediaKind.COVERS, MediaKind.SCREENSHOTS)))
        val call = http.gets.first { it.contains("Golden%20Sun") }
        assertTrue(call.contains("systemeid=12")); assertTrue(call.contains("ssid=player")); assertTrue(call.contains("md5="))
        assertTrue(call.contains("romnom=Golden%20Sun%20%23%20GBA.GBA")); assertTrue(call.contains("softname=IMadeDis"))
        val media = File(root, "ES-DE/downloaded_media/gba")
        assertTrue(File(media, "covers/Golden Sun # GBA.png").isFile)
        assertTrue(File(media, "screenshots/Golden Sun # GBA.jpg").isFile)
        assertEquals("existing cover", File(media, "covers/Advanced Wars  # GBA.png").readText())
        val gl = File(root, "ES-DE/gamelists/gba/gamelist.xml").readText()
        assertTrue(gl.contains("<name>Golden Sun</name>")); assertTrue(gl.contains("<developer>Camelot</developer>"))
        assertTrue(gl.contains("<desc>Mine.</desc>"))            // existing detail kept
        assertFalse(gl.contains("Isaac's quest.") && gl.indexOf("Isaac") > gl.indexOf("Advanced Wars")) // not overwritten there
        assertTrue(File(root, "backups/gba.xml").isFile)
        assertEquals(256, s.status.quota!!.maxPerMin)
        root.deleteRecursively()
    }

    @Test fun quotaReplyStopsTheRun() {
        val root = tree()
        val lib = Library(Esde(root))
        val http = FakeHttp { Http.Resp(430, "quota".toByteArray()) }
        val s = Scraper(lib, http, { SsCreds("dev", "pw", "IMadeDis", null, null) }, null, pacer = Pacer(0, sleep = {}))
        s.run(ScrapeOptions(source = "screenscraper"))
        assertEquals(1, http.gets.size)                                   // no second game tried
        assertTrue(s.status.stopReason!!.contains("allowance"))
        root.deleteRecursively()
    }

    private val systemList = """{"response":{"systemes":[
        {"id":12,"noms":{"nom_eu":"Game Boy Advance"},"medias":[
          {"type":"photo","region":"jp","format":"png","url":"https://x/photo-jp.png"},
          {"type":"photo","region":"wor","format":"png","url":"https://x/photo-wor.png"},
          {"type":"illustration","region":"wor","format":"png","url":"https://x/drawn.png"}]},
        {"id":3,"medias":[{"type":"illustration","region":"wor","format":"png","url":"https://x/nes-drawn.png"}]}]}}"""

    @Test fun consolePicturePicksStyleThenRegion() {
        val root = dev.imadedis.json.JSONObject(systemList)
        assertEquals("https://x/photo-wor.png", SystemMedia.pictures(root, "photo", "us")[12])
        assertEquals("https://x/drawn.png", SystemMedia.pictures(root, "illustration", "us")[12])
        assertEquals("https://x/nes-drawn.png", SystemMedia.pictures(root, "photo", "us")[3]) // falls back to the other style
    }

    @Test fun consolePicturesOnlyWhereThereIsNone() {
        val root = tree()
        val lib = Library(Esde(root), own = File(root, "IMadeDis"))
        val http = FakeHttp { url ->
            when {
                url.contains("systemesListe.php") -> Http.Resp(200, systemList.toByteArray())
                url.startsWith("https://x/") -> Http.Resp(200, ByteArray(8192) { 3 })
                else -> Http.Resp(404, ByteArray(0))
            }
        }
        var own = false
        val s = Scraper(lib, http, { SsCreds("dev", "pw", "IMadeDis", null, null) }, null, pacer = Pacer(0, sleep = {}),
            libretroPacer = Pacer(0, sleep = {}), ownConsolePicture = { own })
        s.run(ScrapeOptions(source = "libretro", media = emptySet(), consoles = true))
        val pic = File(root, "IMadeDis/media/consoles/gba.png")
        assertTrue(pic.isFile)
        assertEquals(listOf("https://x/photo-wor.png"), http.downloads)
        assertTrue(http.gets.single { it.contains("systemesListe") }.contains("softname=IMadeDis"))
        // already there: nothing fetched again; the user's or a theme's picture: never
        s.run(ScrapeOptions(source = "libretro", media = emptySet(), consoles = true))
        own = true
        s.run(ScrapeOptions(source = "libretro", media = emptySet(), consoles = true, overwrite = true))
        assertEquals(1, http.downloads.size)
        root.deleteRecursively()
    }

    @Test fun gamesScreenScraperDidNotKnowAreNotAskedAgain() {
        val root = tree()
        val lib = Library(Esde(root))
        var t = 1_800_000_000L
        val misses = ScrapeMisses(null, now = { t })
        val http = FakeHttp { Http.Resp(404, "Erreur : Rom/Iso/Dossier non trouvée !".toByteArray()) }
        val s = Scraper(lib, http, { SsCreds("dev", "pw", "IMadeDis", null, null) }, null, pacer = Pacer(0, sleep = {}), misses = misses)
        val opts = ScrapeOptions(source = "screenscraper", media = setOf(MediaKind.COVERS, MediaKind.SCREENSHOTS))
        s.run(opts)
        val first = http.gets.size
        assertEquals(2, first)                                     // both games asked about once
        s.run(opts)
        assertEquals(first, http.gets.size)                        // not again
        assertEquals(2, s.status.remembered)
        File(root, "ROMs/gba/Golden Sun # GBA.GBA").appendText("patched")  // the ROM changed: ask about that one
        s.run(opts)
        assertEquals(first + 1, http.gets.size)
        s.run(opts.copy(overwrite = true))                         // Replace asks about everything
        assertEquals(first + 3, http.gets.size)
        t += 31 * 86_400L                                          // a month later: ask again
        s.run(opts)
        assertEquals(first + 5, http.gets.size)
        root.deleteRecursively()
    }

    @Test fun mediaScreenScraperDoesNotHaveIsNotAskedForAgain() {
        val root = tree()
        val lib = Library(Esde(root))
        val http = FakeHttp { url ->
            when {
                url.contains("jeuInfos.php") -> Http.Resp(200, ssReply.toByteArray())   // has covers and screenshots, no manual
                url.startsWith("https://x/") -> Http.Resp(200, ByteArray(8192) { 7 })
                else -> Http.Resp(404, ByteArray(0))
            }
        }
        val s = Scraper(lib, http, { SsCreds("dev", "pw", "IMadeDis", null, null) }, null, pacer = Pacer(0, sleep = {}), misses = ScrapeMisses(null))
        val opts = ScrapeOptions(source = "screenscraper", media = setOf(MediaKind.MANUALS), metadata = false)
        s.run(opts)
        val asked = http.gets.count { it.contains("jeuInfos.php") }
        assertEquals(2, asked)
        s.run(opts)
        assertEquals(asked, http.gets.count { it.contains("jeuInfos.php") })   // no manual last time: not asked again
        assertEquals(2, s.status.remembered)
        root.deleteRecursively()
    }
}
