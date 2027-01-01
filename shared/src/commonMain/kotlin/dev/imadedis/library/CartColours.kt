package dev.imadedis.library

import dev.imadedis.io.File
import dev.imadedis.io.Zip

/**
 * Real cart colours, read from each ROM's header. Pure JVM.
 *
 * Game Boy / Color and Game Boy Advance: ported from Fragile's `slot-ui/src/shell.rs` and
 * `slot-store/src/gb.rs` (fragilesilver/slot-fragile, GPL-3.0-or-later): the header's colour
 * flag (Game Boy only = grey, works on both = black, Game Boy Color only = clear), the
 * maker's game code and a table of special carts (Pokémon Red/Blue/Yellow, Gold, Silver,
 * Crystal, Ruby/Sapphire/Emerald, FireRed/LeafGreen, Kirby, Boktai, ...). IMadeDis adds N64
 * (the gold Ocarina of Time and Majora's Mask carts) and NES (the gold Zelda carts).
 */
object CartColours {
    enum class Finish { SOLID, TRANSLUCENT, GLITTER, GOLD }

    data class Plastic(val rgb: Int, val finish: Finish = Finish.SOLID) {
        /** For caches and the per-game choice: "#rrggbb" plus ":clear", ":glitter" or ":gold". */
        val code: String get() = "#" + (rgb and 0xffffff).toString(16).padStart(6, '0') + when (finish) {
            Finish.SOLID -> ""; Finish.TRANSLUCENT -> ":clear"; Finish.GLITTER -> ":glitter"; Finish.GOLD -> ":gold"
        }

        companion object {
            fun parse(code: String?): Plastic? {
                val c = code?.trim()?.lowercase() ?: return null
                NAMED[c]?.let { return it }
                val m = Regex("^#([0-9a-f]{6})(?::(clear|glitter|gold))?$").find(c) ?: return null
                val finish = when (m.groupValues[2]) { "clear" -> Finish.TRANSLUCENT; "glitter" -> Finish.GLITTER; "gold" -> Finish.GOLD; else -> Finish.SOLID }
                return Plastic(m.groupValues[1].toInt(16), finish)
            }
        }
    }

    private fun rgb(r: Int, g: Int, b: Int) = (r shl 16) or (g shl 8) or b
    private fun solid(r: Int, g: Int, b: Int) = Plastic(rgb(r, g, b))
    private fun clear(r: Int, g: Int, b: Int) = Plastic(rgb(r, g, b), Finish.TRANSLUCENT)

    val GOLD = Plastic(rgb(0xc9, 0xa2, 0x3c), Finish.GOLD)

    // --- Game Boy Advance (Fragile's EXACT / FAMILY / DEFAULT_SHELL)
    val GBA_DEFAULT = solid(0x35, 0x35, 0x3a)
    private val GBA_CLEAR = clear(0xd9, 0xdb, 0xd8)
    private val YOSHI = solid(0x2f, 0x8f, 0x4e)
    private val GBA_EXACT = mapOf(
        "AXV" to clear(0xc2, 0x33, 0x2e), "AXP" to clear(0x2f, 0x5c, 0xc0), "BPE" to clear(0x24, 0x9c, 0x60),
        "BPR" to solid(0xd8, 0x52, 0x24), "BPG" to solid(0x63, 0xb0, 0x44),
        "U3I" to GBA_CLEAR, "U32" to GBA_CLEAR, "U33" to GBA_CLEAR,
        "V49" to solid(0xa9, 0x51, 0x3b), "KYGE" to YOSHI, "KYGP" to YOSHI,
        "RZW" to clear(0x5f, 0x62, 0x64), "RZWJ" to solid(0xec, 0xee, 0xe8),
    )
    private val GBA_FAMILY = mapOf('M' to solid(0xc6, 0xc6, 0xc9)) // Game Boy Advance Video

    // --- Game Boy / Color (Fragile's DMG / DUAL_MODE / GB_CLEAR and GB_CODES)
    val DMG = solid(0x9a, 0x97, 0x8f)
    val DUAL_MODE = solid(0x33, 0x30, 0x31)
    val GB_CLEAR = clear(0x7c, 0x7a, 0x8a)
    private val CRYSTAL = Plastic(rgb(0x86, 0xb9, 0xbf), Finish.GLITTER)
    private val KIRBY = clear(0xec, 0x94, 0xb4)
    private val GB_CODES = mapOf(
        "AAU" to solid(0xb3, 0x8b, 0x3a), "AAUJ" to DUAL_MODE, "AAX" to solid(0xa9, 0xaa, 0xa7), "AAXJ" to DUAL_MODE,
        "BYT" to CRYSTAL, "BXT" to CRYSTAL, "KTN" to KIRBY, "KKK" to KIRBY,
        "KCE" to clear(0x1f, 0x9f, 0xb6), "VCA" to clear(0xf0, 0xa9, 0x5e), "VPHJ" to solid(0xe2, 0xb4, 0x13), "BMG" to DUAL_MODE,
    )
    private val GB_OVERSEAS_TITLES = mapOf(
        "POKEMON RED" to solid(0xc0, 0x28, 0x2c), "POKEMON BLU" to solid(0x2b, 0x3a, 0x88), "POKEMON YEL" to solid(0xe9, 0xa8, 0x26),
    )

    /** The choices offered per game (besides Automatic and the system's colour), by name. */
    val NAMED: Map<String, Plastic> = linkedMapOf(
        "gold" to GOLD, "black" to DUAL_MODE, "grey" to DMG, "clear" to GBA_CLEAR, "smoke" to GB_CLEAR,
        "white" to solid(0xec, 0xee, 0xe8), "red" to solid(0xc0, 0x28, 0x2c), "blue" to solid(0x2b, 0x3a, 0x88),
        "green" to YOSHI, "yellow" to solid(0xe9, 0xa8, 0x26), "pink" to KIRBY, "purple" to solid(0x5a, 0x4f, 0xb5),
    )

    /**
     * The cart's real colour, or null to use the system's usual one. `kind` is the shell kind
     * (gb, gbc, gba, n64, nes ...); `name` the game's name (for carts without a usable header).
     */
    fun detect(kind: String, rom: File?, name: String): Plastic? = when (kind) {
        "gba" -> rom?.let { header(it, 0xa0, 16) }?.let { gba(ascii(it, 12, 4)) }
        "gb", "gbc" -> rom?.let { header(it, 0, 0x150) }?.let { GbHeader.parse(it) }?.let { gb(it) }
        "n64" -> rom?.let { n64Id(it) }?.let { id -> if (id.substring(1, 3) in N64_GOLD) GOLD else null }
            ?: if (N64_GOLD_NAMES.containsMatchIn(name)) GOLD else null
        "nes" -> if (NES_GOLD_NAMES.containsMatchIn(name)) GOLD else null
        else -> null
    }

    fun gba(code: String): Plastic {
        byCode(code, GBA_EXACT)?.let { return it }
        code.firstOrNull()?.let { GBA_FAMILY[it] }?.let { return it }
        return GBA_DEFAULT
    }

    fun gb(h: GbHeader): Plastic =
        byCode(h.code, GB_CODES)
            ?: (if (!h.japan) GB_OVERSEAS_TITLES[h.title] else null)
            ?: when (h.cgb) { 0xc0 -> GB_CLEAR; 0x80 -> DUAL_MODE; else -> DMG }

    /** Fragile's by_code: the whole 4-letter code first, then its first three letters. */
    private fun byCode(code: String, table: Map<String, Plastic>): Plastic? =
        table[code.take(4)] ?: table[code.take(3)]

    /** The two-letter N64 cartridge ids of the gold carts: Ocarina of Time, Majora's Mask. */
    private val N64_GOLD = setOf("ZL", "ZS")
    private val N64_GOLD_NAMES = Regex("ocarina of time|majora", RegexOption.IGNORE_CASE)
    private val NES_GOLD_NAMES = Regex("legend of zelda|zelda ii|adventure of link", RegexOption.IGNORE_CASE)

    data class GbHeader(val title: String, val code: String, val cgb: Int, val japan: Boolean) {
        companion object {
            /** Fragile's Header::parse. */
            fun parse(b: ByteArray): GbHeader? {
                if (b.size < 0x150) return null
                val t = b.copyOfRange(0x134, 0x134 + 11)
                val end = t.indexOfFirst { it.toInt() == 0 }.let { if (it < 0) 11 else it }
                val code = b.copyOfRange(0x13f, 0x143)
                val isCode = code.all { (it in 'A'.code.toByte()..'Z'.code.toByte()) || (it in '0'.code.toByte()..'9'.code.toByte()) }
                return GbHeader(latin1(t, 0, end).trim(), if (isCode) latin1(code, 0, code.size) else "",
                    b[0x143].toInt() and 0xff, b[0x14a].toInt() == 0)
            }
        }
    }

    /** N64 game id (4 letters at 0x3B in the big-endian .z64 order), whatever order the file is in. */
    fun n64Id(rom: File): String? {
        val h = header(rom, 0, 0x40) ?: return null
        val z = when {
            h[0] == 0x80.toByte() && h[1] == 0x37.toByte() -> h                                   // .z64
            h[0] == 0x37.toByte() && h[1] == 0x80.toByte() -> ByteArray(h.size) { h[it xor 1] }    // .v64: byte-swapped
            h[0] == 0x40.toByte() && h[1] == 0x12.toByte() -> ByteArray(h.size) { h[(it and 3.inv()) or (3 - (it and 3))] } // .n64
            else -> return null
        }
        return ascii(z, 0x3b, 4).takeIf { it.length == 4 }
    }

    private fun ascii(b: ByteArray, off: Int, len: Int): String =
        latin1(b, off, minOf(len, b.size - off).coerceAtLeast(0)).trimEnd('\u0000', ' ')

    /** `len` bytes from `off` of a ROM, reading the first file inside a .zip. Null if unreadable. */
    fun header(rom: File, off: Int, len: Int): ByteArray? = try {
        if (rom.extension.equals("zip", ignoreCase = true))
            Zip.firstEntryStart(rom, off + len)?.takeIf { it.size >= off + len }?.copyOfRange(off, off + len)
        else rom.readRange(off.toLong(), len)?.takeIf { it.size == len }
    } catch (_: Exception) { null }

    /** ISO-8859-1 bytes as text (header fields). */
    private fun latin1(b: ByteArray, off: Int, len: Int): String = CharArray(len) { (b[off + it].toInt() and 0xff).toChar() }.concatToString()
}
