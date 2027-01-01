package dev.imadedis.i18n

import dev.imadedis.io.Time

/**
 * Dates and times in the language's own format, the same on every build (Android's medium date style,
 * done here so BaseOS and the desktop match). The patterns are translations ("date.medium",
 * "date.time", month names in "date.months_short", "|" between them) in a tiny CLDR-like syntax:
 * y year, M / MM month number, MMM short month name, d / dd day, H / HH 0-23 hour, h 1-12 hour,
 * mm minutes, a am/pm ("date.am_pm"), 'quoted' text as is.
 */
object Dates {
    /** An ES-DE date ("19950811T000000") as the language writes it; a date on 1 January (ES-DE's "year only") is the year alone. */
    fun esde(v: String?): String? {
        if (v.isNullOrBlank()) return null
        val m = Regex("^(\\d{4})(\\d{2})(\\d{2})").find(v) ?: return v
        val (y, mo, d) = m.destructured
        if (mo == "00" || (mo == "01" && d == "01")) return y
        val month = mo.toInt().takeIf { it in 1..12 } ?: return y
        return format(tr("date.medium"), y.toInt(), month, d.toInt().coerceAtLeast(1), 0, 0)
    }

    /** A moment (epoch ms) as the time of day in the language's format. */
    fun time(epochMs: Long): String {
        val p = Time.localParts(epochMs)
        return format(tr("date.time"), p[0], p[1], p[2], p[3], p[4])
    }

    fun format(pattern: String, y: Int, mo: Int, d: Int, h: Int, mi: Int): String {
        val months = tr("date.months_short").split('|')
        val ampm = tr("date.am_pm").split('|')
        val out = StringBuilder()
        var i = 0
        while (i < pattern.length) {
            val c = pattern[i]
            if (c == '\'') { val j = pattern.indexOf('\'', i + 1).let { if (it < 0) pattern.length else it }; out.append(pattern, i + 1, j); i = j + 1; continue }
            var n = 1
            while (i + n < pattern.length && pattern[i + n] == c) n++
            fun two(v: Int) = v.toString().padStart(2, '0')
            when (c) {
                'y' -> out.append(y)
                'M' -> out.append(when { n >= 3 -> months.getOrElse(mo - 1) { mo.toString() }; n == 2 -> two(mo); else -> mo.toString() })
                'd' -> out.append(if (n >= 2) two(d) else d.toString())
                'H' -> out.append(if (n >= 2) two(h) else h.toString())
                'h' -> out.append(((h + 11) % 12 + 1).toString())
                'm' -> out.append(two(mi))
                'a' -> out.append(ampm.getOrElse(if (h < 12) 0 else 1) { "" })
                else -> out.append(c.toString().repeat(n))
            }
            i += n
        }
        return out.toString()
    }
}
