package dev.imadedis.baseos

import kotlinx.cinterop.*
import platform.posix.*

/**
 * Controls straight from /dev/input/event* (BaseOS has no udev). Reads `struct input_event`
 * (24 bytes on AArch64: 16 of time, then type u16, code u16, value s32), non-blocking.
 * Turns the d-pad (keys or hat axis) and buttons into simple named presses; every key event is
 * also logged so the RG SP's codes can be checked.
 */
class EvdevInput : InputSource {

    private val fds = ArrayList<Int>()
    private val buf = ByteArray(24 * 32)

    init {
        for (i in 0 until 16) {
            val fd = open("/dev/input/event$i", O_RDONLY or O_NONBLOCK)
            if (fd >= 0) { fds += fd; Log.i("input: /dev/input/event$i open") }
        }
    }

    /** Close the devices (before RetroArch takes over). */
    override fun close() { for (fd in fds) platform.posix.close(fd); fds.clear() }

    /** A raw event: type 1 = key (value 1 down, 2 repeat, 0 up), 3 = axis. */
    data class Raw(val type: Int, val code: Int, val value: Int)
    val raw = ArrayList<Raw>()

    /** Presses since the last call (key down and auto-repeat), in order; raw events go to [raw]. */
    /** A direction held on the d-pad repeats (hats have no auto-repeat of their own): after [REPEAT_DELAY_MS], every [REPEAT_EVERY_MS]. */
    private var held: Input.Button? = null
    private var heldAt = 0.0
    private var repeatedAt = 0.0

    private fun hold(b: Input.Button?) { held = b; heldAt = nowMs(); repeatedAt = heldAt }

    /** Buttons let go of during the last [poll] (hold B to wipe needs them). */
    override val released = ArrayList<Input.Button>()

    override fun poll(): List<Input.Button> {
        val out = ArrayList<Input.Button>()
        released.clear()
        raw.clear()
        for (fd in fds) while (true) {
            val n = buf.usePinned { read(fd, it.addressOf(0), buf.size.toULong()) }.toInt()
            if (n <= 0) break
            var o = 0
            while (o + 24 <= n) {
                val type = u16(o + 16); val code = u16(o + 18); val value = s32(o + 20)
                if (type == 1 || type == 3) raw += Raw(type, code, value)
                when (type) {
                    1 -> { // EV_KEY
                        if (value != 0) Log.i("key code=$code value=$value")
                        if (value == 1 || value == 2) KEYS[code]?.let { out += it }
                        else if (value == 0) KEYS[code]?.let { released += it }
                    }
                    3 -> if (value != 0 && (code == 16 || code == 17)) Log.i("hat code=$code value=$value")
                    else -> {}
                }
                when (type) {
                    3 -> when (code) { // EV_ABS: d-pad as a hat
                        16 -> when {
                            value < 0 -> { out += Input.Button.LEFT; hold(Input.Button.LEFT) }
                            value > 0 -> { out += Input.Button.RIGHT; hold(Input.Button.RIGHT) }
                            held == Input.Button.LEFT || held == Input.Button.RIGHT -> hold(null)
                        }
                        17 -> when {
                            value < 0 -> { out += Input.Button.UP; hold(Input.Button.UP) }
                            value > 0 -> { out += Input.Button.DOWN; hold(Input.Button.DOWN) }
                            held == Input.Button.UP || held == Input.Button.DOWN -> hold(null)
                        }
                    }
                }
                o += 24
            }
        }
        held?.let { b ->
            val now = nowMs()
            if (now - heldAt >= REPEAT_DELAY_MS && now - repeatedAt >= REPEAT_EVERY_MS) { out += b; repeatedAt = now }
        }
        return out
    }

    private fun u16(o: Int) = (buf[o].toInt() and 0xff) or ((buf[o + 1].toInt() and 0xff) shl 8)
    private fun s32(o: Int) = (buf[o].toInt() and 0xff) or ((buf[o + 1].toInt() and 0xff) shl 8) or
        ((buf[o + 2].toInt() and 0xff) shl 16) or (buf[o + 3].toInt() shl 24)

    companion object {
        const val REPEAT_DELAY_MS = 400.0
        const val REPEAT_EVERY_MS = 75.0
        /**
         * Linux key codes. RG SP (ANBERNIC-keys, learned on the device 2026-12-08): A 304, B 305,
         * X 307, Y 306, L1 308, R1 309, L2 314, R2 315, Select 310, Start 311, Menu 312, volume
         * 115/114 (same as Fragile's evdev.rs); the M button also sends 354, ignored like Fragile does; d-pad = hat axes 16 (left/right) and 17 (up/down); lid 110 closed / 111 open;
         * power on axp2202-pek (116). The arrow keys are kept for other pads.
         */
        private val KEYS = mapOf(
            105 to Input.Button.LEFT, 106 to Input.Button.RIGHT, 103 to Input.Button.UP, 108 to Input.Button.DOWN,
            304 to Input.Button.A, 305 to Input.Button.B, 307 to Input.Button.X, 306 to Input.Button.Y,
            308 to Input.Button.L1, 309 to Input.Button.R1, 314 to Input.Button.L2, 315 to Input.Button.R2,
            310 to Input.Button.SELECT, 311 to Input.Button.START, 312 to Input.Button.MENU,
            116 to Input.Button.POWER, 115 to Input.Button.VOL_UP, 114 to Input.Button.VOL_DOWN,
        )
    }
}
