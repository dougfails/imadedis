package dev.imadedis.library

/**
 * System folder names other front ends use, mapped to ES-DE's system names, so IMadeDis can read
 * a card set up for them: Slot / Fragile ("Games/GB", "Games/PS") and NextUI / MinUI
 * ("Roms/Game Boy Advance (GBA)": the tag in brackets). ES-DE's own lower-case names match
 * directly and need no entry here.
 */
object FolderNames {
    private val TAGS = mapOf(
        "GB" to "gb", "GBC" to "gbc", "GBA" to "gba", "SGB" to "sgb", "NDS" to "nds",
        "NES" to "nes", "FC" to "nes", "FDS" to "fds", "SNES" to "snes", "SFC" to "snes", "N64" to "n64",
        "PS" to "psx", "PSX" to "psx", "PS1" to "psx", "PSP" to "psp",
        "MD" to "genesis", "GEN" to "genesis", "GENESIS" to "genesis", "SMS" to "mastersystem", "GG" to "gamegear",
        "SEGACD" to "segacd", "MDCD" to "segacd", "32X" to "sega32x", "SATURN" to "saturn", "DC" to "dreamcast",
        "PCE" to "pcengine", "PCECD" to "pcenginecd", "TG16" to "tg16",
        "NGP" to "ngp", "NGPC" to "ngpc", "WS" to "wonderswan", "WSC" to "wonderswancolor",
        "LYNX" to "atarilynx", "A2600" to "atari2600", "ATARI" to "atari2600", "A7800" to "atari7800",
        "PKM" to "pokemini", "VB" to "virtualboy", "COLECO" to "colecovision", "MSX" to "msx",
        "CPS1" to "cps1", "CPS2" to "cps2", "CPS3" to "cps3", "FBN" to "fbneo", "MAME" to "mame", "ARCADE" to "arcade",
        "P8" to "pico8", "PICO" to "pico8", "PORTS" to "ports", "SCUMMVM" to "scummvm", "DOS" to "dos",
    )

    /** The ES-DE system a folder with this name holds, or null when the name isn't a known tag. */
    fun systemFor(folder: String): String? {
        val tag = Regex("""\(([^()]+)\)\s*$""").find(folder)?.groupValues?.get(1) ?: folder
        return TAGS[tag.trim().uppercase()]
    }
}
