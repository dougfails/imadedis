package dev.imadedis.launcher

import dev.imadedis.io.File
import dev.imadedis.library.Esde
import dev.imadedis.library.EsdeTables
import dev.imadedis.library.Library
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/** Two IMadeDis installs in one test, their link servers wired straight to each other. */
class LinkSyncTest {
    private val xml = """<systemList><system><name>snes</name><fullname>SNES</fullname><path>%ROMPATH%/snes</path>
        <extension>.sfc</extension><command>x</command></system></systemList>"""

    inner class Dev(name: String) {
        val home: File = File.createTempDir().also { File(it, "ROMs/snes").mkdirs(); File(it, "ROMs/snes/Mario.sfc").writeText("x") }
        val data = IMadeDisData(home)
        val library = Library(Esde(home), EsdeTables(xml, null), own = data.root)
        val sync = Sync(object : Sync.Host {
            override val data get() = this@Dev.data
            override val library get() = this@Dev.library
            override val shelf = ShelfStore(this@Dev.data)
            override val cartColours = CartColourStore(this@Dev.data, { "snes" }) { File(home, "ROMs") }
            override val stateDir = File(home, "state")
            override val deviceName = name
            override fun wallpapers() = emptyList<Pair<String, String>>()
            override fun bezels() = emptyList<Triple<String, String, Float>>()
            override val bezelDir = File(home, "IMadeDis/bezels")
            override val consoleDir = File(home, "IMadeDis/consoles")
            override val labelMedia: File? = null
            override fun saveLabel(system: String, stem: String, bytes: ByteArray) {}
            override fun deleteLabel(system: String, stem: String) {}
        })
        lateinit var link: LinkSync
        val address = "$name:8124"
    }

    private val devs = HashMap<String, Dev>()
    /** Requests go straight to the other device's handler; `tamper` changes a request on the way. */
    var tamper: ((ByteArray) -> ByteArray)? = null
    val sent = ArrayList<Triple<String, String, ByteArray>>()
    private fun make(name: String) = Dev(name).also { d ->
        devs[d.address] = d
        d.link = LinkSync(d.sync, File(d.home, "state")) { address, op, from, body ->
            sent += Triple(address, op, body)
            val target = devs.getValue(address)
            try { target.link.handle(op, from, tamper?.invoke(body) ?: body, d.address) }
            catch (e: LinkSync.LinkError) { throw e }
        }
        d.link.afterPeerSync = { d.sync.syncFolder(d.link.folder, "link_state.json") }
    }

    private fun pairUp(a: Dev, b: Dev) {
        b.link.pairingOpen = true
        val pa = a.link.pair(b.address)
        val pb = b.link.incoming!!
        assertEquals("both screens show the same code", pa.code, pb.code)
        assertEquals(6, pa.code.length)
        a.link.accept(pa); b.link.accept(pb); b.link.pairingOpen = false
    }

    @Test fun pairAndSyncBothWays() {
        val a = make("retroid"); val b = make("deck")
        pairUp(a, b)
        assertEquals(listOf(b.sync.deviceId), a.link.peers().map { it.id })
        // A: a favourite and a menu colour; B gets them
        val mario = a.library.games("snes")!!.first()
        a.library.setFavorite(mario, true, null)
        a.data.updateSettings { it.put("menuTheme", "purple") }
        val r = a.link.syncWith(a.link.peers().first())
        assertTrue(r.message, r.ok)
        assertEquals("purple", b.data.settings().optString("menuTheme"))
        b.library.reload()
        assertTrue(b.library.games("snes")!!.first().favorite)
        // B changes it back; a sync started by B brings it to A
        b.data.updateSettings { it.put("menuTheme", "blue") }
        val rb = b.link.syncWith(b.link.peers().first())
        assertTrue(rb.message, rb.ok)
        assertEquals("blue", a.data.settings().optString("menuTheme"))
        // settles: another round moves nothing new
        val again = a.link.syncWith(a.link.peers().first())
        assertTrue(again.ok); assertEquals(0, again.applied)
    }

    @Test fun aChangeMadeSinceTheOtherSideLastSyncedStillArrives() {
        val a = make("a"); val b = make("b")
        pairUp(a, b)
        assertTrue(a.link.syncWith(a.link.peers().first()).ok)        // both have each other's files now
        // B favourites a game and does nothing else; A starts the next sync and must get it
        b.library.setFavorite(b.library.games("snes")!!.first(), true, null)
        val r = a.link.syncWith(a.link.peers().first())
        assertTrue(r.message, r.ok)
        a.library.reload()
        assertTrue(a.library.games("snes")!!.first().favorite)
    }

    @Test fun strangersTamperingAndRepeatsAreRefused() {
        val a = make("a"); val b = make("b"); val c = make("c")
        pairUp(a, b)
        // C was never paired with B: B refuses it (C pretends with a key of its own)
        val fake = LinkSync.Peer(b.sync.deviceId, "b", ByteArray(32) { 7 }, b.address, 0)
        assertFalse(c.link.syncWith(fake).ok)
        // a request changed on the way fails authentication
        tamper = { body -> body.copyOf().also { it[it.size - 1] = (it[it.size - 1].toInt() xor 1).toByte() } }
        assertFalse(a.link.syncWith(a.link.peers().first()).ok)
        tamper = null
        // the same sealed request sent again is refused
        sent.clear()
        assertTrue(a.link.ping(a.link.peers().first(), b.address))
        val (addr, op, body) = sent.last()
        try { b.link.handle(op, a.sync.deviceId, body, null); fail("a repeated request was answered") } catch (e: LinkSync.LinkError) { assertEquals(403, e.code) }
        // pairing is refused unless the other side has its pairing page open
        try { c.link.pair(b.address); fail("paired without consent") } catch (e: LinkSync.LinkError) { assertEquals(403, e.code) }
    }

    @Test fun aKeyThatDoesNotMatchItsPromiseStopsPairing() {
        val a = make("a"); val b = make("b")
        b.link.pairingOpen = true
        // hello1 promises one key, hello2 brings another (what someone in the middle grinding codes would need)
        b.link.handle("hello1", "x", ("{\"id\":\"aaaaaaaaaaaa\",\"name\":\"m\",\"commit\":\"" + "00".repeat(32) + "\"}").encodeToByteArray(), null)
        try {
            b.link.handle("hello2", "x", ("{\"id\":\"aaaaaaaaaaaa\",\"pub\":\"" + "11".repeat(32) + "\"}").encodeToByteArray(), null)
            fail("accepted a key that wasn't promised")
        } catch (e: LinkSync.LinkError) { assertEquals(403, e.code) }
        assertEquals(null, b.link.incoming)
    }
}
