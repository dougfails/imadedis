package dev.imadedis.io

import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals

/** Our inflate against Java's deflate, on data that makes dynamic Huffman blocks, and a real zip. */
class InflateJvmTest {
    @Test fun matchesJavaDeflate() {
        val r = Random(7)
        val text = buildString { repeat(20000) { append("ABCDEFGH"[r.nextInt(8)]); if (r.nextInt(10) == 0) append("Pokemon Crystal ") } }.encodeToByteArray()
        for (level in listOf(0, 1, 9)) {
            val d = java.util.zip.Deflater(level, true); d.setInput(text); d.finish()
            val buf = ByteArray(text.size * 2); val n = d.deflate(buf)
            assertContentEquals(text, Inflater(buf.copyOf(n)).inflate(text.size))
        }
    }

    @Test fun firstEntryOfAZip() {
        val dir = File.createTempDir(); val z = File(dir, "rom.zip")
        val rom = ByteArray(0x150) { (it * 7).toByte() }
        java.util.zip.ZipOutputStream(java.io.FileOutputStream(z.path)).use { zo ->
            zo.putNextEntry(java.util.zip.ZipEntry("game.gb")); zo.write(rom); zo.closeEntry()
        }
        assertContentEquals(rom.copyOf(0x150), Zip.firstEntryStart(z, 0x150))
        dir.deleteRecursively()
    }
}
