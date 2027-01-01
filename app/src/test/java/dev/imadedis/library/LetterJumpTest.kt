package dev.imadedis.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LetterJumpTest {
    private val names = listOf("Zelda" to true, "Metroid" to true, "1942" to false, "ActRaiser" to false, "Axelay" to false,
        "Battletoads" to false, "Contra" to false, "Castlevania" to false, "Donkey Kong" to false)
    private val g = names.map { (n, f) -> LetterJump.group(n, f) }

    @Test fun groups() {
        assertEquals(listOf("♥", "♥", "#", "A", "A", "B", "C", "C", "D"), g)
    }

    @Test fun upGoesToTheNextLetter() {
        assertEquals(5, LetterJump.target(g, 3, +1, false))  // ActRaiser -> Battletoads
        assertEquals(5, LetterJump.target(g, 4, +1, false))  // Axelay -> Battletoads
        assertEquals(2, LetterJump.target(g, 0, +1, false))  // favorites -> first non-favorite
        assertNull(LetterJump.target(g, 8, +1, false))        // last letter, no wrap
        assertEquals(0, LetterJump.target(g, 8, +1, true))    // wraps to the favorites
    }

    @Test fun downGoesToThePreviousLetter() {
        assertEquals(6, LetterJump.target(g, 8, -1, false))   // Donkey Kong -> Contra (start of C)
        assertEquals(5, LetterJump.target(g, 7, -1, false))   // Castlevania -> Battletoads
        assertEquals(3, LetterJump.target(g, 5, -1, false))   // Battletoads -> ActRaiser
        assertEquals(0, LetterJump.target(g, 2, -1, false))   // # -> favorites
        assertNull(LetterJump.target(g, 1, -1, false))        // in the first group, no wrap
        assertEquals(8, LetterJump.target(g, 1, -1, true))    // wraps to the last letter
    }

    @Test fun oneGroupStays() {
        assertNull(LetterJump.target(listOf("A", "A"), 0, +1, true))
        assertNull(LetterJump.target(listOf("A", "A"), 1, -1, true))
    }
}
