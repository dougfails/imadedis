package dev.imadedis.library

// Shelf Life types shared by every platform (Android, BaseOS, desktop). The rules that work
// them out from the play log are in ShelfLife (still JVM-only).

/** Dust runs 0..MAX_DUST, wear 0..MAX_WEAR. */
object ShelfLevels {
    const val MAX_DUST = 3
    /** Wear goes one further than dust (Fragile leaves the last level out of its docs). */
    const val MAX_WEAR = 4
}

/** How a cart has been kept. Dust runs 0..3, wear 0..4. */
data class Look(val wrap: Boolean = false, val dust: Int = 0, val wear: Int = 0, val heart: Boolean = false) {
    val plain get() = !wrap && dust == 0 && wear == 0 && !heart
    /** Something a wipe would take away. */
    val cleanable get() = dust > 0 || wear > 0
    /** Short form for cache keys. */
    val key get() = "${if (wrap) "w" else ""}${if (heart) "h" else ""}d${dust}r$wear"
}

/** The money on a wrapped game's price sticker, from the region in its file name (Fragile's Money::of). */
enum class Money {
    DOLLAR, YEN, EURO;

    fun prices(): List<String> = when (this) {
        DOLLAR -> listOf("9.99", "14.99", "19.95", "24.99", "29.95", "34.99", "39.95", "49.99")
        YEN -> listOf("2,800", "3,800", "4,200", "4,800", "5,200", "5,800", "6,800", "7,800")
        EURO -> listOf("9,99", "14,99", "19,99", "24,99", "29,99", "34,99", "39,99", "49,99")
    }

    fun show(p: String) = when (this) { DOLLAR -> "$$p"; YEN -> "¥$p"; EURO -> "$p €" }
    fun showSpaced(p: String) = when (this) { DOLLAR -> "$ $p"; YEN -> "¥ $p"; EURO -> "$p €" }

    companion object {
        private val EUROPE = setOf("Europe", "Germany", "France", "Spain", "Italy", "Netherlands", "Sweden", "UK",
            "Denmark", "Norway", "Finland", "Portugal", "Austria", "Belgium", "Switzerland", "Scandinavia")
        private val OTHER = setOf("USA", "World", "Korea", "Australia", "Canada", "Brazil", "Asia", "China", "Taiwan", "Hong Kong")

        fun of(stem: String, code: String = ""): Money {
            var japan = false; var europe = false; var other = false; var tagged = false
            for (group in stem.split('(').drop(1)) {
                val g = group.substringBefore(')')
                val regions = g.split(',').map { it.trim() }
                if (regions.isEmpty() || !regions.all { it == "Japan" || it in EUROPE || it in OTHER }) continue
                tagged = true
                for (r in regions) when {
                    r == "Japan" -> japan = true
                    r in EUROPE || r == "Australia" -> europe = true
                    else -> other = true
                }
                break
            }
            if (!tagged) return when (code.getOrNull(3)) {
                'J' -> YEN
                'P', 'D', 'F', 'S', 'I', 'X', 'Y', 'H', 'U' -> EURO
                else -> DOLLAR
            }
            return when {
                japan && !europe && !other -> YEN
                europe && !japan && !other -> EURO
                else -> DOLLAR
            }
        }
    }
}
