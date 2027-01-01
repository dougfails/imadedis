package dev.imadedis.io

/** Calendar maths without java.time: days from civil dates (Howard Hinnant's algorithm). */
object Time {
    fun daysFromCivil(y0: Int, m: Int, d: Int): Long {
        val y = if (m <= 2) y0 - 1 else y0
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val doy = (153 * (if (m > 2) m - 3 else m + 9) + 2) / 5 + d - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146097L + doe - 719468
    }

    /** (year, month 1-12, day) for days since 1970-01-01. */
    fun civilFromDays(z0: Long): Triple<Int, Int, Int> {
        val z = z0 + 719468
        val era = (if (z >= 0) z else z - 146096) / 146097
        val doe = z - era * 146097
        val yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + (if (m <= 2) 1 else 0)).toInt()
        return Triple(y, m, d)
    }

    /** Local date and time parts of a moment: year, month, day, hour, minute, second. */
    fun localParts(epochMs: Long): IntArray {
        val local = epochMs / 1000 + localOffsetSeconds(epochMs)
        val days = floorDiv(local, 86400L); val secs = (local - days * 86400L).toInt()
        val (y, m, d) = civilFromDays(days)
        return intArrayOf(y, m, d, secs / 3600, secs / 60 % 60, secs % 60)
    }

    /** Seconds since 1970 for a local date and time (the zone's offset at that moment). */
    fun fromLocal(y: Int, mo: Int, d: Int, h: Int, mi: Int, s: Int): Long {
        val asUtc = daysFromCivil(y, mo, d) * 86400L + h * 3600L + mi * 60L + s
        // the offset depends on the moment; settle it from the UTC guess (right except within the hour of a change)
        val off = localOffsetSeconds((asUtc - localOffsetSeconds(asUtc * 1000)) * 1000)
        return asUtc - off
    }

    /** ES-DE's timestamp format "20261207T153000" (local time). */
    fun esde(epochMs: Long = currentTimeMillis()): String {
        val p = localParts(epochMs)
        fun two(v: Int) = v.toString().padStart(2, '0')
        return "${p[0].toString().padStart(4, '0')}${two(p[1])}${two(p[2])}T${two(p[3])}${two(p[4])}${two(p[5])}"
    }

    /** ES-DE's "20261207T153000" (local) as seconds since 1970, or null. */
    fun parseEsde(s: String): Long? {
        val m = Regex("^(\\d{4})(\\d{2})(\\d{2})T(\\d{2})(\\d{2})(\\d{2})").find(s.trim()) ?: return null
        val v = m.groupValues.drop(1).map { it.toInt() }
        if (v[1] !in 1..12 || v[2] !in 1..31) return null
        return fromLocal(v[0], v[1], v[2], v[3], v[4], v[5])
    }

    private fun floorDiv(a: Long, b: Long): Long { val q = a / b; return if ((a % b != 0L) && ((a < 0) != (b < 0))) q - 1 else q }
}

/** A copy sorted by key (java's toSortedMap is JVM-only); iteration follows the keys' order. */
fun <V> Map<String, V>.sortedByKey(): Map<String, V> = entries.sortedBy { it.key }.associateTo(LinkedHashMap()) { it.key to it.value }
