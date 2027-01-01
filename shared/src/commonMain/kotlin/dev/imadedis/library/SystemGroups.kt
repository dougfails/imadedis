package dev.imadedis.library

/**
 * ES-DE keeps a console's regional names as separate systems (snes / snesna / sfc, genesis /
 * megadrive / megadrivejp ...). IMadeDis can show each group as one shelf (settings.json
 * `mergeRegions`, default on). Only the shelves change: every game keeps its real system, so
 * launching, ES-DE's gamelists and media, IMadeDis's own records, the play log and the scraper
 * all go on using the game's own folder. Different hardware (Famicom Disk System, Satellaview,
 * Sufami Turbo, 64DD, SNES HD hacks) stays on its own shelf.
 *
 * A merged shelf's key is the first member in the group's order that has games, so a setup with
 * only one of the folders keeps that system's key and per-system settings exactly as before.
 */
object SystemGroups {
    class Group(val members: List<String>, val fullName: String)

    val groups: List<Group> = listOf(
        Group(listOf("snes", "snesna", "sfc"), "Nintendo SNES / Super Famicom"),
        Group(listOf("nes", "famicom"), "Nintendo NES / Famicom"),
        Group(listOf("genesis", "megadrive", "megadrivejp"), "Sega Genesis / Mega Drive"),
        Group(listOf("sega32x", "sega32xna", "sega32xjp"), "Sega 32X"),
        Group(listOf("segacd", "megacd", "megacdjp"), "Sega CD / Mega-CD"),
        Group(listOf("saturn", "saturnjp"), "Sega Saturn"),
        Group(listOf("mastersystem", "mark3"), "Sega Master System / Mark III"),
        Group(listOf("tg16", "pcengine"), "NEC TurboGrafx-16 / PC Engine"),
        Group(listOf("tg-cd", "pcenginecd"), "NEC TurboGrafx-CD / PC Engine CD"),
        Group(listOf("neogeocd", "neogeocdjp"), "SNK Neo Geo CD"),
        Group(listOf("odyssey2", "videopac"), "Magnavox Odyssey 2 / Videopac"),
    )

    private val byMember: Map<String, Group> = groups.flatMap { g -> g.members.map { it to g } }.toMap()

    fun groupOf(system: String): Group? = byMember[system]

    /** The group's first member: the same on every device, whichever folders exist (for sync). */
    fun canonical(system: String): String = byMember[system]?.members?.first() ?: system
}
