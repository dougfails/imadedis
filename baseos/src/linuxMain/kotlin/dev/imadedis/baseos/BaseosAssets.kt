package dev.imadedis.baseos

import dev.imadedis.art.ArtAssets
import dev.imadedis.image.Image
import dev.imadedis.io.File

/**
 * IMadeDis's own art on the card: System/imadedis/assets/<name> (copied from the app's assets).
 * Development deploys also carry the original Slot / Markus / Fragile art under assets/legacy/
 * (same paths below it), used when `legacy()` says so, as Android's debug builds do (art/ArtSet);
 * release packages leave that folder out (docs/ASSETS.md).
 */
class BaseosAssets(private val root: File = File("System/imadedis/assets"), private val legacy: () -> Boolean = { false }) : ArtAssets {
    /** Whether this card carries the original art at all. */
    val hasLegacy get() = File(root, "legacy").isDirectory
    /** The file for an asset name: the original's copy when that set is on and has one. */
    fun file(name: String): File = File(root, "legacy/$name").takeIf { legacy() && it.exists() } ?: File(root, name)
    override fun image(name: String): Image? = file(name).takeIf { it.isFile }?.let { Image.decode(it.readBytes()) }
}
