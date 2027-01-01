package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.launcher.Sync
import kotlinx.cinterop.*

/** The Linux builds' side of the shared folder sync ([Sync]): RG SP and desktop. */
internal class LinuxSyncHost(private val app: App) : Sync.Host {
    override val data get() = app.data
    override val library get() = app.library
    override val shelf get() = app.shelfStore
    override val cartColours get() = app.cartColours
    /** Beside the passwords: /data on BaseOS (not the card, which may be what is synced), ~/.config/imadedis on desktop. */
    override val stateDir: File get() = Platform.secrets
    override val deviceName: String get() = (if (Platform.name == "BaseOS") "RG SP" else hostName() ?: "Linux") + " (${Platform.name})"
    override fun wallpapers() = app.wallpapers.list().filter { it.first != Wallpapers.DEFAULT }
    override fun bezels() = app.slotStore.list().filter { !it.builtin }.map { Triple(it.name, it.label, it.mouth) }
    override val bezelDir: File get() = app.slotStore.dir
    override val consoleDir: File get() = File(app.data.root, "consoles")
    override val labelMedia: File get() = File(app.data.root, "media")
    override fun recolour(system: String, stem: String) {
        // carts drawn from a label are painted again; others take the colour when next drawn
        if (app.studio.hasLabel(system, stem)) app.studio.refit(system, stem, app.studio.settingsFor(system))
    }
    override fun saveLabel(system: String, stem: String, bytes: ByteArray) = app.studio.saveLabelAndCart(system, stem, bytes, app.studio.settingsFor(system))
    override fun deleteLabel(system: String, stem: String) = app.studio.deleteArt(system, stem)

    private fun hostName(): String? = memScoped {
        val buf = allocArray<ByteVar>(256)
        if (platform.posix.gethostname(buf, 255u) == 0) buf.toKString().trim().ifEmpty { null } else null
    }
}
