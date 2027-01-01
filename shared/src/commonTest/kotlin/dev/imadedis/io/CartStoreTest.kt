package dev.imadedis.io

import dev.imadedis.art.CartStore
import dev.imadedis.image.Image
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class CartStoreTest {
    @Test fun keepsAndReadsBack() {
        val d = File.createTempDir()
        val s = CartStore(File(d, "carts"))
        val img = Image(37, 21, IntArray(37 * 21) { (it * 2654435761L).toInt() })
        assertNull(s.get("gb/Tetris.gb:123:w"))
        s.put("gb/Tetris.gb:123:w", img)
        assertTrue(s.has("gb/Tetris.gb:123:w"))
        assertContentEquals(img.p, s.get("gb/Tetris.gb:123:w")!!.p)
        assertNull(s.get("gb/Tetris.gb:124:w")) // another key, another picture
        d.deleteRecursively()
    }
}

class PngEncodeTest {
    @Test fun roundTrip() {
        val img = dev.imadedis.image.Image(23, 17, IntArray(23 * 17) { (it * 2654435761L).toInt() })
        val back = dev.imadedis.image.Png.decode(dev.imadedis.image.Png.encode(img))
        assertContentEquals(img.p, back.p)
    }
}
