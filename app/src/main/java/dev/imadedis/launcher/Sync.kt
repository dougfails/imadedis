package dev.imadedis.launcher

import android.content.Context
import android.os.Build
import dev.imadedis.io.File
import dev.imadedis.io.toShared

/** Android's side of the shared folder sync ([Sync]): where its wallpapers, slots, consoles and labels live. */
class AndroidSyncHost(private val ctx: Context, private val st: AppState.Inst) : Sync.Host {
    override val data get() = st.data
    override val library get() = st.library
    override val shelf get() = st.shelf
    override val cartColours get() = st.cartColours
    override val stateDir: File get() = ctx.filesDir.toShared()
    override val deviceName: String get() = listOf(Build.MANUFACTURER, Build.MODEL).distinct().joinToString(" ").trim().ifEmpty { "Android" }
    override fun wallpapers() = st.wallpapers.list().filter { !it.builtin }.map { it.name to it.label }
    override fun bezels() = st.bezels.list().filter { !it.builtin }.map { Triple(it.name, it.label, it.mouth) }
    override val bezelDir: File get() = st.bezels.dir
    override val consoleDir: File get() = st.consoles.dir
    override val labelMedia: File? get() = st.esde.mediaDir
    override fun recolour(system: String, stem: String) { st.art.recolour(system, stem) }
    override fun saveLabel(system: String, stem: String, bytes: ByteArray) {
        val fit = st.art.settingsFor(system)
        st.art.saveLabelAndCart(system, stem, bytes, fit.mode, fit.fx, fit.fy)
    }
    override fun deleteLabel(system: String, stem: String) { st.art.deleteArt(system, stem) }
    override fun <T> playLogLocked(block: () -> T): T = synchronized(st.playLog) { block() }
}
