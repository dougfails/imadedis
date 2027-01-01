package dev.imadedis.library

/**
 * Up / down on a shelf: jump to the start of the next / previous letter. Favorites (when they
 * are sorted first) are a group of their own at the start; names not starting with a letter
 * are "#". With wrap-around on, going past the last group comes back to the first.
 */
object LetterJump {
    const val FAVORITES = "♥"

    fun group(name: String, favorite: Boolean = false): String {
        if (favorite) return FAVORITES
        val c = name.trimStart().firstOrNull()?.uppercaseChar() ?: return "#"
        return if (c in 'A'..'Z') c.toString() else "#"
    }

    /** The index to jump to, or null to stay put. `dir` +1 = next group, -1 = previous group. */
    fun target(groups: List<String>, current: Int, dir: Int, wrap: Boolean): Int? {
        val n = groups.size
        if (n < 2 || current !in 0 until n) return null
        fun startOf(i: Int): Int { var s = i; while (s > 0 && groups[s - 1] == groups[i]) s--; return s }
        val here = groups[current]
        if (dir > 0) {
            for (j in current + 1 until n) if (groups[j] != here) return j
            return if (wrap && startOf(current) != 0) 0 else null
        }
        val p = startOf(current) - 1
        if (p >= 0) return startOf(p)
        if (!wrap) return null
        val last = startOf(n - 1)
        return if (last != 0) last else null
    }
}
