package dev.imadedis.library

import dev.imadedis.art.Face
import dev.imadedis.art.ShelfLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared
import kotlin.math.roundToInt

class ShelfLifeTest {
    // ---- Fragile's play_log tests, ported
    @Test fun readsBackWhatItWroteAndKeepsUnknownFields() {
        val log = ShelfLog.parse("gba/Golden Sun.gba\tseconds=60\tlast=5\tsparkle=yes\n")
        log.addPlay("gba", "Golden Sun.gba", 30, 9)
        log.see(listOf("nes" to "Super Mario Bros..nes"), 7)
        val again = ShelfLog.parse(log.text())
        assertEquals(log.text(), again.text())
        val gs = again.get("gba", "Golden Sun.gba")!!
        assertEquals(90L, gs.seconds); assertEquals(9L, gs.last); assertEquals(9L, gs.seen)
        assertTrue(log.text().contains("sparkle=yes"))
    }

    @Test fun cleaningStartsDustAndWearAgain() {
        val log = ShelfLog()
        log.see(listOf("gb" to "Tetris.gb"), 100)
        log.addPlay("gb", "Tetris.gb", 3600, 200)
        assertEquals(3600L, log.get("gb", "Tetris.gb")!!.wornSeconds())
        log.clean("gb", "Tetris.gb", 300, 3600)
        val r = log.get("gb", "Tetris.gb")!!
        assertEquals(300L, r.idleSince()); assertEquals(0L, r.wornSeconds())
        log.addPlay("gb", "Tetris.gb", 60, 400)
        assertEquals(60L, log.get("gb", "Tetris.gb")!!.wornSeconds())
    }

    @Test fun seeingTwiceKeepsTheFirstTime() {
        val log = ShelfLog()
        assertTrue(log.see(listOf("snes" to "Super Metroid.sfc"), 10))
        assertFalse(log.see(listOf("snes" to "Super Metroid.sfc"), 20))
        assertEquals(10L, log.get("snes", "Super Metroid.sfc")!!.seen)
    }

    @Test fun playTimeText() {
        assertEquals("Under a minute", ShelfLife.playTimeText(20))
        assertEquals("45 m", ShelfLife.playTimeText(45 * 60))
        assertEquals("12 h 05 m", ShelfLife.playTimeText(12 * 3600 + 5 * 60))
    }

    @Test fun levels() {
        assertEquals(0, ShelfLife.dustLevel(13 * 86_400L)); assertEquals(1, ShelfLife.dustLevel(14 * 86_400L))
        assertEquals(3, ShelfLife.dustLevel(400 * 86_400L))
        assertEquals(0, ShelfLife.wearLevel(2 * 3600L)); assertEquals(2, ShelfLife.wearLevel(8 * 3600L))
        assertEquals(4, ShelfLife.wearLevel(100 * 3600L))
    }

    @Test fun money() {
        assertEquals(Money.YEN, Money.of("Mother 3 (Japan)"))
        assertEquals(Money.EURO, Money.of("Game (Europe) (En,Fr,De)"))
        assertEquals(Money.DOLLAR, Money.of("Game (USA, Europe)"))
        assertEquals(Money.DOLLAR, Money.of("Advanced Wars  # GBA"))
        assertEquals(Money.EURO, Money.of("Game (Australia)"))
    }

    // ---- merging with ES-DE's history, and the look
    private fun game(id: String, playCount: Int = 0, playTime: Long = 0, last: String? = null) =
        Game("gba", id, id, id, null, File(id), listOf(id), emptyMap(), false, false, playCount, last, playTime, emptyMap(), null)

    @Test fun lookFromBothHistories() {
        val now = 2_000_000_000L
        val log = ShelfLog()
        val fresh = game("New.gba")
        log.see(listOf("gba" to fresh.id), now - 100 * 86_400L)
        assertEquals(Look(wrap = true, dust = 3, wear = 0), log.look(fresh, now)) // never played, long on the shelf

        // played in ES-DE only: unwrapped, worn by ES-DE's play time, dust from its lastplayed
        val es = game("Es.gba", playCount = 3, playTime = 9 * 3600L, last = "20260101T120000")
        val l = log.look(es, ShelfLife.esdeTime("20260120T120000")!!)
        assertEquals(Look(false, 1, 2), l)

        // IMadeDis play adds to ES-DE's (9 h + 17 h = 26 h: wear 3), cleaning resets
        log.addPlay("gba", es.id, 17 * 3600L, now)
        assertEquals(26 * 3600L, log.kept(es).seconds)
        assertEquals(Look(false, 0, 3), log.look(es, now))
        log.clean("gba", es.id, now, log.kept(es).seconds)
        assertTrue(log.look(es, now).plain)

        // Clean All opens unplayed carts; rewrap closes them again
        log.cleanAll(listOf(Triple("gba", fresh.id, log.kept(fresh))), now)
        assertFalse(log.look(fresh, now).wrap)
        assertTrue(log.anyOpened())
        log.rewrapUnplayed()
        assertTrue(log.look(fresh, now).wrap)
        // toggles
        assertEquals(Look(false, 0, 0), log.look(fresh, now, wrapOn = false))
    }

    // ---- drawing
    private fun cart(): Face {
        val w = 300; val h = 200
        val px = IntArray(w * h * 4)
        for (y in 10 until 190) for (x in 10 until 290) {
            val at = (y * w + x) * 4
            px[at] = 90; px[at + 1] = 80; px[at + 2] = 180; px[at + 3] = 255
        }
        return Face(w, h, px)
    }

    private val text = { w: Int, h: Int, _: String, _: Float -> IntArray(w * h) { if (it % 7 == 0) 255 else 0 } }

    @Test fun effectsAreDeterministicAndVisible() {
        val looks = listOf(Look(true, 0, 0), Look(false, 3, 0), Look(false, 0, 4), Look(true, 2, 0), Look(false, 1, 3))
        for (look in looks) {
            val a = cart(); val b = cart(); val plain = cart()
            val seed = ShelfLife.seedOf("Golden Sun (USA)")
            ShelfLook.apply(a, look, seed, intArrayOf(40, 30, 220, 120), Money.DOLLAR, text)
            ShelfLook.apply(b, look, seed, intArrayOf(40, 30, 220, 120), Money.DOLLAR, text)
            assertTrue("same seed, same cart: $look", a.rgba.contentEquals(b.rgba))
            assertFalse("visible: $look", a.rgba.contentEquals(plain.rgba))
            assertTrue(a.rgba.all { it in 0..255 })
        }
        val other = cart()
        ShelfLook.apply(other, Look(false, 0, 4), ShelfLife.seedOf("Mother 3 (Japan)"), intArrayOf(40, 30, 220, 120), Money.YEN, text)
        val first = cart()
        ShelfLook.apply(first, Look(false, 0, 4), ShelfLife.seedOf("Golden Sun (USA)"), intArrayOf(40, 30, 220, 120), Money.YEN, text)
        assertNotEquals(other.rgba.toList(), first.rgba.toList())
    }

    @Test fun wrapLeavesFilmAroundTheCart() {
        val f = cart()
        ShelfLook.apply(f, Look(true, 0, 0), 42L, null, Money.DOLLAR, null)
        // above the (now smaller) cart, the column passes through see-through film
        val alphas = (0 until 40).map { f.rgba[(it * f.w + 150) * 4 + 3] }
        assertTrue("film alphas $alphas", alphas.any { it in 40..254 })
        assertEquals(0, alphas.first())
    }

    @Test fun filmIsSeeThroughOverTheCart() {
        val film = ShelfLook.filmOf(cart(), 7L, Money.DOLLAR)
        val mid = (100 * film.w + 150) * 4
        assertTrue("film over the cart is faint: ${film.rgba[mid + 3]}", film.rgba[mid + 3] in 1..120)
        val corner = (1 * film.w + 1) * 4
        assertEquals(0, film.rgba[corner + 3])
        // same seed, same film
        assertTrue(film.rgba.contentEquals(ShelfLook.filmOf(cart(), 7L, Money.DOLLAR).rgba))
    }

    @Test fun stickerLandsInItsSpot() {
        val board = cart()
        val at = ShelfLook.stickerSpot("gba", 360, 212)!!
        assertEquals(listOf(224, 56), at.toList())
        assertEquals(null, ShelfLook.stickerSpot("generic", 360, 212))
        val before = board.rgba.copyOf()
        ShelfLook.playSticker(board, intArrayOf(40, 40), 5L) { w, h -> IntArray(w * h) { 200 } }
        val p = (52 * board.w + 60) * 4
        assertNotEquals(before[p], board.rgba[p]) // paper over the cart
    }

    @Test fun romMarking() {
        assertEquals("Golden Sun", ShelfLook.cleanLabel("Golden Sun (USA) [!]"))
        assertEquals(listOf("BOKTAI THE", "SUN IS IN", "YOUR HAND"), ShelfLook.romMarking("Boktai - The Sun Is in Your Hand (USA)"))
        assertEquals(listOf("MARIO &", "LUIGI :", "SUPERSTAR SAGA"), ShelfLook.romMarking("Mario & Luigi : Superstar Saga"))
    }

    @Test fun discStickerStaysOnTheDisc() {
        val n = 337; val r = 160.0; val hole = 20.0
        val c = n / 2.0
        // many seeds: every sticker kind and corner Fragile might pick
        for (seed in 1L..40L) {
            val px = IntArray(n * n * 4)
            for (y in 0 until n) for (x in 0 until n) {
                val d = Math.hypot(x - c, y - c)
                if (d <= r && d >= hole) { val at = (y * n + x) * 4; px[at] = 200; px[at + 1] = 200; px[at + 2] = 210; px[at + 3] = 255 }
            }
            val f = Face(n, n, px)
            ShelfLook.apply(f, Look(true, 0, 0), seed, null, Money.DOLLAR, text)
            for (y in 0 until n) for (x in 0 until n)
                if (Math.hypot(x - c, y - c) > r + 1) assertTrue("seed $seed: opaque at $x,$y", f.rgba[(y * n + x) * 4 + 3] < 255)
        }
    }

    private fun disc(): Face {
        val n = 337; val r = 160.0; val c = n / 2.0
        val px = IntArray(n * n * 4)
        for (y in 0 until n) for (x in 0 until n) {
            val d = Math.hypot(x - c, y - c)
            if (d <= r && d >= 20.0) { val at = (y * n + x) * 4; px[at] = 200; px[at + 1] = 200; px[at + 2] = 210; px[at + 3] = 255 }
        }
        return Face(n, n, px)
    }

    @Test fun heartStickerSitsOnTheItemClearOfThePriceTag() {
        assertFalse(Look(heart = true).plain)
        assertTrue(Look(heart = true).key != Look().key)
        for (make in listOf(::cart, ::disc)) for (seed in 1L..40L) {
            val before = make()
            val price = ShelfLook.priceRect(before, seed xor 0x5ea1L)
            val f = make()
            // wrapped (only wrapped carts have a price tag); no text, so the tag itself is not drawn
            ShelfLook.apply(f, Look(wrap = true, heart = true), seed, null, Money.DOLLAR, null)
            var red = 0
            for (y in 0 until f.h) for (x in 0 until f.w) {
                val at = (y * f.w + x) * 4
                if (f.rgba[at] - f.rgba[at + 1] > 60 && f.rgba[at + 3] == 255) { // heart red, even under film
                    red++
                    assertEquals("seed $seed: heart off the item at $x,$y", 255, before.rgba[at + 3])
                    val inPrice = x >= price[0] && y >= price[1] && x < price[0] + price[2] && y < price[1] + price[3]
                    assertFalse("seed $seed: heart under the price tag at $x,$y", inPrice)
                }
            }
            assertTrue("seed $seed: no heart drawn", red > 200)
        }
    }

    @Test fun consoleDustFollowsTheLastPlayInTheSystem() {
        val day = 86_400L
        fun game(id: String, lastplayed: String? = null) =
            Game("gba", id, id, id, null, File(id), listOf(id), emptyMap(), false, false, 0, lastplayed, 0, emptyMap(), null)
        val a = game("A.gba"); val b = game("B.gba")
        val log = ShelfLog()
        // never seen: no dust
        assertEquals(0, log.consoleLook("gba", listOf(a, b), 100 * day).dust)
        log.see(listOf("gba" to ShelfLog.CONSOLE), 0)
        assertEquals(0, log.consoleLook("gba", listOf(a, b), 13 * day).dust)
        assertEquals(1, log.consoleLook("gba", listOf(a, b), 14 * day).dust)
        assertEquals(3, log.consoleLook("gba", listOf(a, b), 90 * day).dust)
        // a play of any game in the system counts
        log.addPlay("gba", "B.gba", 600, 80 * day)
        assertEquals(0, log.consoleLook("gba", listOf(a, b), 90 * day).dust)
        assertEquals(2, log.consoleLook("gba", listOf(a, b), 80 * day + 45 * day).dust)
        // so does ES-DE's own history (1 Jan 1971 = day 365)
        val c = game("C.gba", "19710101T000000")
        assertEquals(1, log.consoleLook("gba", listOf(c), 365 * day + 20 * day).dust)
        // a wipe starts it again; the switch turns it off
        log.cleanConsole("gba", 200 * day)
        assertEquals(0, log.consoleLook("gba", listOf(a, b), 210 * day).dust)
        assertEquals(0, log.consoleLook("gba", listOf(a, b), 400 * day, dustOn = false).dust)
        // survives the file round trip
        assertEquals(log.text(), ShelfLog.parse(log.text()).text())
        assertTrue(log.text().contains("gba/@console\t"))
    }

    @Test fun jewelCaseTearsOffWithTheFilm() {
        val disc = disc()
        val canvas = ShelfLook.caseCanvas(disc)
        assertEquals((disc.w * ShelfLook.JEWEL_W).roundToInt(), canvas.w)
        for (seed in listOf(3L, 11L, 29L)) {
            val wrapped = ShelfLook.caseCanvas(disc)
            ShelfLook.apply(wrapped, Look(wrap = true), seed, null, Money.DOLLAR, null, jewel = true)
            // the case fills its canvas: corners are covered (not the transparent corners of a disc)
            assertTrue(wrapped.rgba[(4 * wrapped.w + 4) * 4 + 3] > 60)
            assertTrue(wrapped.rgba[((wrapped.h - 5) * wrapped.w + wrapped.w - 5) * 4 + 3] > 60)
            // bare disc + (case and film) == the wrapped disc, so nothing jumps when the tear starts
            val bare = ShelfLook.caseCanvas(disc)
            val film = ShelfLook.filmOf(ShelfLook.caseCanvas(disc), seed, Money.DOLLAR, null, jewel = true)
            var diff = 0L; var n = 0
            for (p in 0 until bare.w * bare.h) {
                val at = p * 4
                val fa = film.rgba[at + 3] / 255f; val ba = bare.rgba[at + 3] / 255f
                val oa = fa + ba * (1 - fa)
                if (oa < 0.05f) continue
                for (k in 0 until 3) {
                    val c = (film.rgba[at + k] * fa + bare.rgba[at + k] * ba * (1 - fa)) / oa
                    diff += kotlin.math.abs(c.roundToInt() - wrapped.rgba[at + k]); n++
                }
            }
            assertTrue("seed $seed: mean difference ${diff.toDouble() / n}", diff.toDouble() / n < 3.0)
        }
    }
}





