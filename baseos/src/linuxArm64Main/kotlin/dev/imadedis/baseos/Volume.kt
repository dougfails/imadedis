package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.launcher.IMadeDisData
import kotlinx.cinterop.*
import platform.posix.*
import kotlin.math.log10
import kotlin.math.roundToInt

/**
 * Volume, done in software as Fragile does (the codec stays as it is): a level 0..100 in steps of
 * 10 (off and ten levels; steps of 5 were too fine), gain = level² (Fragile's curve), kept in settings.json `volume`. Until IMadeDis has one it
 * follows Fragile / Slot's speaker volume (Config/slot.state). RetroArch starts at it
 * (audio_volume in dB) and is moved during a game with its network commands (0.5 dB each).
 */
actual class Volume actual constructor(private val data: IMadeDisData, private val card: File) {
    actual fun level(): Int = data.settings().optInt("volume", -1).takeIf { it >= 0 } ?: fragileLevel() ?: 40

    private fun fragileLevel(): Int? = File(card, "Config/slot.state").takeIf { it.isFile }?.readLines()
        ?.firstOrNull { it.startsWith("volume=") }?.substringAfter('=')?.trim()?.toIntOrNull()?.coerceIn(0, 100)

    actual fun set(level: Int) { data.updateSettings { it.put("volume", level.coerceIn(0, 100)) } }
    /** The clicks follow IMadeDis's own level (done in software, like the games'). */
    actual val soundsGain: Int get() = level()

    /** Up or down a step; returns the new level. */
    actual fun step(dir: Int): Int {
        val v = ((level() / STEP + dir) * STEP).coerceIn(0, 100)
        data.updateSettings { it.put("volume", v) }
        return v
    }

    companion object {
        const val STEP = 10
        /** RetroArch's audio_volume for a level: 20·log10(gain), gain = (level/100)²; 0 = its floor. */
        fun db(level: Int): Float = if (level <= 0) -80f else (40 * log10(level / 100.0)).toFloat().coerceIn(-80f, 0f)

        /** One of RetroArch's network commands (PAUSE_TOGGLE, SAVE_STATE ...) to the RetroArch running here. */
        fun send(cmd: String) = nudge(cmd, 1)

        /** Tells the RetroArch running here to move its volume from `from` to `to` dB (0.5 dB a command). */
        fun nudgeRetroArch(from: Float, to: Float) {
            val n = ((to - from) / 0.5f).roundToInt()
            if (n == 0) return
            nudge(if (n > 0) "VOLUME_UP\n" else "VOLUME_DOWN\n", kotlin.math.abs(n))
        }

        private fun nudge(cmd: String, times: Int) {
            val n = times
            val s = socket(AF_INET, SOCK_DGRAM, 0)
            if (s < 0) return
            memScoped {
                val addr = alloc<sockaddr_in>()
                addr.sin_family = AF_INET.convert()
                addr.sin_port = ((55355 shr 8) or ((55355 and 0xff) shl 8)).toUShort() // network byte order
                addr.sin_addr.s_addr = 0x0100007fu // 127.0.0.1
                val bytes = cmd.encodeToByteArray()
                repeat(kotlin.math.abs(n)) {
                    bytes.usePinned { sendto(s, it.addressOf(0), bytes.size.toULong(), 0, addr.ptr.reinterpret(), sizeOf<sockaddr_in>().convert()) }
                }
            }
            close(s)
        }
    }
}
