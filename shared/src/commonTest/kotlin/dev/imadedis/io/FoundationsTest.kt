package dev.imadedis.io

import dev.imadedis.json.JSONArray
import dev.imadedis.json.JSONObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FoundationsTest {
    @Test fun files() {
        val d = File.createTempDir()
        val f = File(d, "a/b/c.txt")
        assertFalse(f.exists())
        f.parentFile!!.mkdirs()
        f.writeText("héllo")
        assertTrue(f.isFile); assertEquals(6L, f.length()); assertEquals("héllo", f.readText())
        assertEquals("c", f.nameWithoutExtension); assertEquals("txt", f.extension)
        f.appendText("!"); assertEquals("héllo!", f.readText())
        assertEquals("ll", f.readRange(3, 2)!!.decodeToString())
        assertEquals(listOf("c.txt"), File(d, "a/b").list()!!.toList())
        val g = File(d, "a/g.txt"); assertTrue(f.renameTo(g)); assertTrue(g.isFile); assertFalse(f.exists())
        assertTrue(g.setLastModified(1_000_000_000_000L)); assertEquals(1_000_000_000_000L, g.lastModified())
        assertEquals(File("/x/y"), File(File("/x/"), "y")); assertEquals("/x", File("/x/y").parent)
        assertTrue(d.deleteRecursively()); assertFalse(d.exists())
    }

    @Test fun json() {
        val o = JSONObject("""{"a":1,"b":"x\/y\n","c":[true,null,2.5,{"d":-3}],"e":12345678901234,"f":{}}""")
        assertEquals(1, o.optInt("a")); assertEquals("x/y\n", o.optString("b"))
        assertTrue(o.getJSONArray("c").optBoolean(0)); assertTrue(o.getJSONArray("c").isNull(1))
        assertEquals(2.5, o.getJSONArray("c").optDouble(2)); assertEquals(-3, o.getJSONArray("c").getJSONObject(3).optInt("d"))
        assertEquals(12345678901234L, o.optLong("e")); assertEquals("", o.optString("missing")); assertEquals("z", o.optString("missing", "z"))
        assertEquals("""{"a":1,"b":"x\/y\n","c":[true,null,2.5,{"d":-3}],"e":12345678901234,"f":{}}""", o.toString())
        // Android's org.json pretty form, as settings.json is written
        val p = JSONObject().put("wallpaper", "nerd").put("n", 2.0).put("s", JSONObject()).put("l", JSONArray().put("covers"))
        assertEquals("{\n  \"wallpaper\": \"nerd\",\n  \"n\": 2,\n  \"s\": {},\n  \"l\": [\n    \"covers\"\n  ]\n}", p.toString(2))
        assertEquals(listOf("wallpaper", "n", "s", "l"), p.keys().asSequence().toList())
        assertEquals("5", JSONObject().put("x", 5).optString("x"))
        assertTrue(JSONObject("{\"t\":\"true\"}").optBoolean("t"))
        assertEquals("é😀", JSONObject("{\"u\":\"\\u00e9\\ud83d\\ude00\"}").optString("u"))
    }

    @Test fun xml() {
        val doc = XmlReader.parseLenient("""<?xml version="1.0"?>
            <!-- c --><alternativeEmulator><label>A &amp; B</label></alternativeEmulator>
            <gameList><game id='7'><path>./Zelda.nes</path><name>Zelda &#x26; Link</name><desc><![CDATA[<b>x</b>]]></desc><empty/></game></gameList>""")
        val root = doc.documentElement
        assertEquals(listOf("alternativeEmulator", "gameList"), root.children.map { it.tagName })
        assertEquals("A & B", root.children[0].children[0].textContent)
        val game = root.children[1].children[0]
        assertEquals("7", game.getAttribute("id")); assertEquals("", game.getAttribute("nope"))
        assertEquals(listOf("path", "name", "desc", "empty"), game.children.map { it.tagName })
        assertEquals("Zelda & Link", game.children[1].textContent); assertEquals("<b>x</b>", game.children[2].textContent)
    }

    @Test fun hashes() {
        fun sha(s: String) = Md(true).also { it.update(s.encodeToByteArray()) }.hex()
        fun md5(s: String) = Md(false).also { it.update(s.encodeToByteArray()) }.hex()
        assertEquals("da39a3ee5e6b4b0d3255bfef95601890afd80709", sha(""))
        assertEquals("a9993e364706816aba3e25717850c26c9cd0d89d", sha("abc"))
        assertEquals("84983e441c3bd26ebaae4aa1f95129e5e54670f1", sha("abcdbcdecdefdefgefghfghighijhijkijkljklmklmnlmnomnopnopq"))
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", md5(""))
        assertEquals("9e107d9d372bb6826bd81d3542a419d6", md5("The quick brown fox jumps over the lazy dog"))
        assertEquals(0x414FA339, Crc32.of("The quick brown fox jumps over the lazy dog".encodeToByteArray()))
    }

    @Test fun time() {
        assertEquals(0L, Time.daysFromCivil(1970, 1, 1)); assertEquals(Triple(2026, 12, 8), Time.civilFromDays(Time.daysFromCivil(2026, 12, 8)))
        assertEquals(Triple(2000, 2, 29), Time.civilFromDays(Time.daysFromCivil(2000, 2, 29)))
        val now = 1_796_750_270_000L
        val s = Time.esde(now)
        assertEquals(now / 1000, Time.parseEsde(s))
        assertNull(Time.parseEsde("nonsense"))
    }

    @Test fun inflateStoredAndFixed() {
        // "hello hello hello" deflated (fixed Huffman, with a back reference), from zlib with wbits=-15
        val data = byteArrayOf(0xcb.toByte(), 0x48, 0xcd.toByte(), 0xc9.toByte(), 0xc9.toByte(), 0x57, 0xc8.toByte(), 0x40, 0x90.toByte(), 0x00)
    }
}
