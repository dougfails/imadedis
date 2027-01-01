package dev.imadedis.baseos

import dev.imadedis.io.File
import kotlinx.cinterop.*
import platform.posix.*
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Feedback when the RG SP powers itself off (lid closed long enough), as Slot / Fragile give one:
 * a short buzz of the rumble motor and/or a chime. The motor is the input device that offers force
 * feedback (/sys/class/input/eventN/device/capabilities/ff); a rumble effect is uploaded with
 * EVIOCSFF and played with an EV_FF event, the way Fragile drives it (slot-power/src/device.rs).
 */
object Haptics {
    private const val EV_FF = 0x15
    private const val FF_RUMBLE = 0x50
    /** _IOW('E', 0x80, struct ff_effect), ff_effect being 48 bytes on AArch64. */
    private const val EVIOCSFF = 0x40304580UL

    /** The rumble motor's event device, or null when there is none. */
    fun motor(): String? = File("/sys/class/input").listFiles()?.filter { it.name.startsWith("event") }?.firstOrNull { d ->
        File(d, "device/capabilities/ff").takeIf { it.isFile }?.readText()?.trim()?.let { it.isNotEmpty() && it.any { c -> c != '0' && c != ' ' } } == true
    }?.let { "/dev/input/${it.name}" }

    /** Run the motor for `ms` at `strength` (0..65535) and wait until it is done. */
    fun buzz(ms: Int = 300, strength: Int = 0xC000): Boolean {
        val path = motor() ?: return false
        val fd = open(path, O_RDWR or O_CLOEXEC)
        if (fd < 0) { Log.i("rumble: cannot open $path"); return false }
        try {
            memScoped {
                val eff = allocArray<ByteVar>(48)
                for (i in 0 until 48) eff[i] = 0
                fun put16(o: Int, v: Int) { eff[o] = v.toByte(); eff[o + 1] = (v shr 8).toByte() }
                put16(0, FF_RUMBLE)      // type
                put16(2, 0xFFFF)         // id -1: a new effect
                put16(10, ms)            // replay.length
                put16(16, strength)      // u.rumble.strong_magnitude
                put16(18, strength / 2)  // u.rumble.weak_magnitude
                if (ioctl(fd, EVIOCSFF, eff) < 0) { Log.i("rumble: upload failed (errno $errno)"); return false }
                val id = (eff[2].toInt() and 0xff) or (eff[3].toInt() shl 8)
                val ev = allocArray<ByteVar>(24)
                for (i in 0 until 24) ev[i] = 0
                ev[16] = EV_FF.toByte(); ev[18] = id.toByte(); ev[19] = (id shr 8).toByte(); ev[20] = 1 // play once
                write(fd, ev, 24u)
                usleep((ms * 1000).toUInt())
            }
            return true
        } finally { close(fd) }
    }

    /** A soft two-note chime (48 kHz mono 16-bit), made here so no sound file is needed. */
    fun chime(volume: Float): ShortArray {
        val rate = 48000
        val notes = listOf(0.0 to 880.0, 0.14 to 659.25) // A5 then E5, a gentle falling step
        val len = (0.75 * rate).toInt()
        val out = ShortArray(len)
        for (i in 0 until len) {
            val t = i.toDouble() / rate
            var v = 0.0
            for ((start, f) in notes) if (t >= start) {
                val u = t - start
                val attack = minOf(1.0, u / 0.006)
                v += attack * exp(-u * 5.0) * (sin(2 * PI * f * u) + 0.25 * sin(4 * PI * f * u))
            }
            out[i] = (v * 0.35 * volume * 32767).toInt().coerceIn(-32768, 32767).toShort()
        }
        return out
    }
}
