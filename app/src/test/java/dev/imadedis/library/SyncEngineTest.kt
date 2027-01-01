package dev.imadedis.library

import dev.imadedis.library.SyncEngine.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

class SyncEngineTest {
    private val folder = File.createTempDir()
    private var clock = 1_000L

    /** One simulated device: its live values, its saved sync state, and a sync that applies results. */
    private inner class Device(id: String) {
        val engine = SyncEngine(folder, id, id) { clock }
        val values = HashMap<String, String?>()
        var state: Map<String, Entry> = emptyMap()
        fun sync(): SyncEngine.Result {
            val r = engine.sync(values, state)
            for ((k, v) in r.apply) if (v == null) values.remove(k) else values[k] = v
            state = r.merged
            return r
        }
    }

    @Test fun changesTravelAndNewestWins() {
        val a = Device("aaa"); val b = Device("bbb")
        a.values["setting:menuTheme"] = "purple"; a.values["fav:gba/Zelda.gba"] = "true"
        clock = 10; a.sync()
        clock = 20; val r = b.sync()
        assertEquals("purple", b.values["setting:menuTheme"]); assertEquals(2, r.received)
        // both change the same thing; the later change wins everywhere
        a.values["setting:menuTheme"] = "blue"; clock = 30; a.sync()
        b.values["setting:menuTheme"] = "light"; clock = 40; b.sync()
        clock = 50; a.sync(); b.sync()
        assertEquals("light", a.values["setting:menuTheme"]); assertEquals("light", b.values["setting:menuTheme"])
    }

    @Test fun anUntouchedDeviceDoesNotUndoAnotherOnesChange() {
        val a = Device("aaa"); val b = Device("bbb")
        a.values["x"] = "1"; clock = 10; a.sync(); clock = 11; b.sync()
        a.values["x"] = "2"; clock = 20; a.sync()
        clock = 30; b.sync()                                  // b never changed x: it takes a's 2
        assertEquals("2", b.values["x"])
        clock = 40; a.sync()
        assertEquals("2", a.values["x"])
    }

    @Test fun deletionsTravel() {
        val a = Device("aaa"); val b = Device("bbb")
        a.values["wallpaper:sunset"] = "abc.jpg"; clock = 10; a.sync(); clock = 11; b.sync()
        assertEquals("abc.jpg", b.values["wallpaper:sunset"])
        a.values.remove("wallpaper:sunset"); clock = 20; a.sync()
        clock = 30; b.sync()
        assertNull(b.values["wallpaper:sunset"])
        assertTrue(b.state.containsKey("wallpaper:sunset"))   // remembered as deleted, so it isn't brought back
    }

    @Test fun blobsAndHalfCopiedFiles() {
        val a = Device("aaa"); val b = Device("bbb")
        val pic = File(folder, "pic.png").apply { writeBytes(ByteArray(5000) { (it % 7).toByte() }) }
        val name = a.engine.putBlob(pic)
        assertEquals(name, a.engine.putBlob(pic))              // stored once
        assertEquals(pic.readBytes().toList(), b.engine.blob(name)!!.readBytes().toList())
        File(a.engine.blobsDir, name).appendBytes(byteArrayOf(1))  // a damaged or half-arrived copy
        assertNull(b.engine.blob(name))
        a.values["k"] = "v"; clock = 10; a.sync()
        File(a.engine.root, "devices/ccc.json").writeText("{\"items\": {\"k\": {\"v\": \"zz")  // half-copied by a sync tool
        clock = 20; val r = b.sync()
        assertEquals("v", b.values["k"]); assertEquals(1, r.devices)
    }

    @Test fun itemsThatCannotBeAppliedYetAreRetriedNotOverwritten() {
        val a = Device("aaa"); val b = Device("bbb")
        b.values["wallpaper:sea"] = "old.jpg"; clock = 5; b.sync()
        clock = 6; a.sync()                                    // a joins (takes old.jpg)
        a.values["wallpaper:sea"] = "new.jpg"; clock = 10; a.sync()
        // b can't apply it yet (the picture hasn't been copied over)
        clock = 20
        val r = b.engine.sync(b.values, b.state) { arrived -> arrived.keys }
        b.state = r.merged
        assertEquals("old.jpg", b.values["wallpaper:sea"]); assertEquals(0, r.received)
        clock = 30; a.sync()
        assertEquals("new.jpg", a.values["wallpaper:sea"])     // b's old value did not come back as a change
        clock = 40; b.sync()                                   // the picture is there now
        assertEquals("new.jpg", b.values["wallpaper:sea"])
    }

    @Test fun aNewDeviceJoiningDoesNotOverrideButAddsItsOwn() {
        val a = Device("aaa"); val b = Device("zzz")             // zzz would win a tie
        a.values["set:menuTheme"] = "purple"; clock = 10; a.sync()
        b.values["set:menuTheme"] = "default"; b.values["play:zzz:1"] = "{}"
        clock = 20; b.sync()
        assertEquals("purple", b.values["set:menuTheme"])
        clock = 30; a.sync()
        assertEquals("purple", a.values["set:menuTheme"]); assertEquals("{}", a.values["play:zzz:1"])
    }
}
