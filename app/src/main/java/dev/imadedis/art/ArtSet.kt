package dev.imadedis.art

import android.content.res.AssetManager

/**
 * Which art set the launcher draws with. Release builds have only IMadeDis's own art. Debug
 * builds also carry the original Slot / Markus / Fragile art under assets/legacy/ (same paths
 * below it); settings.json `legacyArt`: true draws with them (no menu row since 2026-12-31); see
 * docs/ASSETS.md. [path] maps an asset name to the legacy copy when that set is on and has one.
 */
object ArtSet {
    @Volatile var legacy = false
        private set
    @Volatile private var files: Set<String> = emptySet()

    /** Whether this build carries the original art at all (debug builds). */
    val available get() = files.isNotEmpty()

    /** `setting`: settings.json `legacyArt`; null (unset) = IMadeDis's own art. */
    fun init(assets: AssetManager, setting: Boolean?) {
        if (files.isEmpty()) files = list(assets, "legacy")
        legacy = available && (setting ?: false)
    }

    fun use(on: Boolean) { legacy = available && on }

    fun path(name: String): String = if (legacy && "legacy/$name" in files) "legacy/$name" else name

    /** A short tag for caches that hold drawn art. */
    val tag get() = if (legacy) "L" else "N"

    private fun list(assets: AssetManager, dir: String): Set<String> {
        val out = HashSet<String>()
        val kids = try { assets.list(dir) } catch (_: Exception) { null } ?: return out
        for (k in kids) {
            val p = "$dir/$k"
            val sub = list(assets, p)
            if (sub.isEmpty()) out += p else out += sub
        }
        return out
    }
}
