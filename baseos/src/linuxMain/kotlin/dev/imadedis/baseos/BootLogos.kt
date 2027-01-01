package dev.imadedis.baseos

import dev.imadedis.baseos.WebServer.HttpError
import dev.imadedis.i18n.tr
import dev.imadedis.image.Bmp
import dev.imadedis.image.Image
import dev.imadedis.image.Scale
import dev.imadedis.io.File
import dev.imadedis.io.Lock
import dev.imadedis.io.withLock
import dev.imadedis.launcher.IMadeDisData
import kotlin.math.max

/**
 * The boot logos to choose from: IMadeDis's (assets/bootlogo.bmp), BaseOS's own, and one of the
 * user's (IMadeDis Web upload, kept as IMadeDis/bootlogo/custom.bmp). Which one is installed is read
 * back from the boot partition by comparing the bytes, so the Start Menu shows the real state.
 */
class BootLogos(private val data: IMadeDisData, private val device: Device, private val builtin: File) {
    class Choice(val id: String, val label: String)

    private val lock = Lock()
    private val custom get() = File(data.root, "bootlogo/custom.bmp")
    /** What is installed, once read (null = not read yet or unreadable). */
    private var installedId: String? = null

    fun choices(): List<Choice> = listOfNotNull(
        Choice(IMADEDIS, "IMadeDis"), Choice(BASEOS, "BaseOS"),
        if (custom.isFile) Choice(CUSTOM, tr("ui.boot_logo_yours")) else null,
    )

    /** The installed logo's id, read from the boot partition the first time (or when `fresh`). */
    fun installed(fresh: Boolean = false): String? = lock.withLock {
        if (!fresh) installedId?.let { return@withLock it }
        val (cur, orig) = device.bootLogos() ?: return@withLock null
        installedId = when {
            cur == null -> null
            builtin.isFile && cur.contentEquals(builtin.readBytes()) -> IMADEDIS
            custom.isFile && cur.contentEquals(custom.readBytes()) -> CUSTOM
            orig != null && cur.contentEquals(orig) -> BASEOS
            else -> OTHER
        }
        installedId
    }

    /** The BMP for a choice (BaseOS's comes from the boot partition). */
    fun bytes(id: String): ByteArray? = when (id) {
        IMADEDIS -> builtin.takeIf { it.isFile }?.readBytes()
        CUSTOM -> custom.takeIf { it.isFile }?.readBytes()
        BASEOS -> device.bootLogos()?.second
        else -> null
    }

    fun install(id: String): Boolean = lock.withLock {
        val ok = when (id) {
            BASEOS -> device.setBootLogo(null)
            IMADEDIS, CUSTOM -> bytes(id)?.let { device.setBootLogo(it) } == true
            else -> false
        }
        if (ok) installedId = id
        ok
    }

    /** A picture from IMadeDis Web, filled to the 720 x 480 screen (cropped to fit) and kept as the user's logo. */
    fun upload(body: ByteArray) {
        if (body.isEmpty()) throw HttpError(400, tr("err.empty_upload"))
        val img = Image.decode(body, 1440) ?: Bmp.decode(body) ?: throw HttpError(400, tr("err.that_file_is_not_a_picture"))
        val k = max(W.toFloat() / img.w, H.toFloat() / img.h)
        val s = Scale.to(img, max(W, (img.w * k + 0.5f).toInt()), max(H, (img.h * k + 0.5f).toInt()))
        val bmp = Bmp.encode(s.crop((s.w - W) / 2, (s.h - H) / 2, W, H))
        lock.withLock {
            custom.parentFile!!.mkdirs()
            val tmp = File(custom.parentFile!!, ".custom.bmp.tmp"); tmp.writeBytes(bmp)
            if (!tmp.renameTo(custom)) { tmp.copyTo(custom, overwrite = true); tmp.delete() }
            if (installedId == CUSTOM) installedId = null // the installed one is the old picture now
        }
    }

    fun removeCustom() = lock.withLock {
        if (!custom.isFile) throw HttpError(404, tr("err.not_found"))
        custom.delete()
        if (installedId == CUSTOM) installedId = OTHER
    }

    companion object {
        const val IMADEDIS = "imadedis"; const val BASEOS = "baseos"; const val CUSTOM = "custom"; const val OTHER = "other"
        private const val W = 720; private const val H = 480
    }
}
