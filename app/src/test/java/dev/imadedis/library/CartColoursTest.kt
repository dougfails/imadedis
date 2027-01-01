package dev.imadedis.library

import dev.imadedis.library.CartColours.Finish
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class CartColoursTest {
    private val dir = File.createTempDir()

    private fun gbRom(name: String, title: String, code: String, cgb: Int, dest: Int = 1): File {
        val b = ByteArray(0x8000)
        title.toByteArray().copyInto(b, 0x134); code.toByteArray().copyInto(b, 0x13f)
        b[0x143] = cgb.toByte(); b[0x14a] = dest.toByte()
        return File(dir, name).apply { writeBytes(b) }
    }

    private fun gbaRom(name: String, code: String) = File(dir, name).apply {
        writeBytes(ByteArray(0x200).also { code.toByteArray().copyInto(it, 0xac) })
    }

    @Test fun gameBoyClassesAndSpecials() {
        assertEquals(CartColours.DMG, CartColours.detect("gb", gbRom("a.gb", "TETRIS", "", 0x00), "Tetris"))
        assertEquals(CartColours.DUAL_MODE, CartColours.detect("gbc", gbRom("b.gbc", "ZELDA", "", 0x80), "Zelda"))
        assertEquals(CartColours.GB_CLEAR, CartColours.detect("gbc", gbRom("c.gbc", "X", "", 0xc0), "X"))
        assertEquals(0xb38b3a, CartColours.detect("gbc", gbRom("d.gbc", "POKEMON_GLD", "AAUE", 0x80), "Gold")!!.rgb)
        assertEquals(Finish.GLITTER, CartColours.detect("gbc", gbRom("e.gbc", "PM_CRYSTAL", "BYTE", 0xc0), "Crystal")!!.finish)
        assertEquals(0xc0282c, CartColours.detect("gb", gbRom("f.gb", "POKEMON RED", "", 0x00), "Red")!!.rgb)
        assertEquals(CartColours.DMG, CartColours.detect("gb", gbRom("g.gb", "POKEMON RED", "", 0x00, dest = 0), "Red JP")) // Japan: grey
    }

    @Test fun gameBoyAdvanceCodes() {
        assertEquals(Finish.TRANSLUCENT, CartColours.detect("gba", gbaRom("ruby.gba", "AXVE"), "Ruby")!!.finish)
        assertEquals(0x2f5cc0, CartColours.detect("gba", gbaRom("sapphire.gba", "AXPE"), "Sapphire")!!.rgb)
        assertEquals(0xc6c6c9, CartColours.detect("gba", gbaRom("video.gba", "MSKE"), "Video")!!.rgb)     // GBA Video family
        assertEquals(CartColours.GBA_DEFAULT, CartColours.detect("gba", gbaRom("other.gba", "AGSE"), "Golden Sun"))
    }

    @Test fun n64InEveryByteOrderAndGoldZelda() {
        val z = ByteArray(0x1000).also { b ->
            byteArrayOf(0x80.toByte(), 0x37, 0x12, 0x40).copyInto(b, 0); "NZLE".toByteArray().copyInto(b, 0x3b)
        }
        val v64 = ByteArray(z.size) { z[it xor 1] }
        val n64 = ByteArray(z.size) { z[(it and 3.inv()) or (3 - (it and 3))] }
        for ((name, bytes) in listOf("oot.z64" to z, "oot.v64" to v64, "oot.n64" to n64)) {
            val f = File(dir, name).apply { writeBytes(bytes) }
            assertEquals(name, "NZLE", CartColours.n64Id(f))
            assertEquals(name, CartColours.GOLD, CartColours.detect("n64", f, "whatever"))
        }
        val mario = File(dir, "mario.z64").apply { writeBytes(z.copyOf().also { "NSME".toByteArray().copyInto(it, 0x3b) }) }
        assertNull(CartColours.detect("n64", mario, "Super Mario 64"))
        assertEquals(CartColours.GOLD, CartColours.detect("n64", null, "The Legend of Zelda: Majora's Mask"))
    }

    @Test fun zippedRomAndNesByName() {
        val zip = File(dir, "pkmn.zip")
        ZipOutputStream(zip.toJava().outputStream()).use { z ->
            z.putNextEntry(ZipEntry("Pokemon Sapphire.gba")); z.write(gbaRom("in.gba", "AXPE").readBytes()); z.closeEntry()
        }
        assertEquals(0x2f5cc0, CartColours.detect("gba", zip, "Sapphire")!!.rgb)
        assertEquals(CartColours.GOLD, CartColours.detect("nes", null, "The Legend of Zelda"))
        assertEquals(CartColours.GOLD, CartColours.detect("nes", null, "Zelda II - The Adventure of Link (USA)"))
        assertNull(CartColours.detect("nes", null, "Mega Man 2"))
    }

    @Test fun choicesRoundTrip() {
        assertEquals(CartColours.GOLD, CartColours.Plastic.parse("gold"))
        val p = CartColours.Plastic(0x123456, Finish.TRANSLUCENT)
        assertEquals(p, CartColours.Plastic.parse(p.code))
        assertNull(CartColours.Plastic.parse("nonsense"))
    }
}
