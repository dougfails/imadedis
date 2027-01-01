package dev.imadedis.baseos

import kotlinx.cinterop.*
import platform.posix.*

/**
 * Runs beside RetroArch (`frontend --watch-quit <pid> <ms>`): when M is held for `ms`, asks
 * RetroArch to quit with SIGTERM (it saves and exits as from its own menu), like Slot and
 * Fragile's hold-M; the volume buttons step IMadeDis's volume and move RetroArch's to match.
 * Ends when RetroArch does. Reads the controls read-only, so RetroArch still
 * gets every press.
 */
fun watchQuit(pid: Int, holdMs: Int, resume: Boolean = false) {
    // the volume buttons too: RetroArch gets them as its volume commands
    val card = dev.imadedis.io.File("/mnt/sdcard")
    val volume = Volume(dev.imadedis.launcher.IMadeDisData(card), card)
    var db = Volume.db(volume.level())
    // the lid (and Power) during a game: pause and dark while closed; closed too long: save, quit, power off
    val data = dev.imadedis.launcher.IMadeDisData(card)
    val device = Device(card, data)
    var closedAt = -1.0
    var dozing = false
    // left alone in a game (System > Nothing pressed: power off after): dark and paused, a minute later saved and off
    val idleMin = idleOffMinutes(data.settings())
    var lastInputAt = nowMs()
    var idleDozed = false
    var lastLid = 0.0
    fun doze(on: Boolean) {
        if (on == dozing) return
        dozing = on
        Volume.send("PAUSE_TOGGLE\n")
        device.setBacklight(if (on) 0 else device.brightness())
    }
    // Fragile's in-game shortcuts, sent to RetroArch over its command port: Select + R1 save state, Select + L1
    // load state, Select + X screenshot, R2 fast forward while held (a double tap locks it on, a press then lets it
    // go). Systems whose games use L2 / R2 (PlayStation) keep R2 for the game: fast forward is Select + R2 there.
    // The game still sees the buttons (RetroArch's input isn't ours to hold back); M + R1 / L1 keep working too.
    val playing = data.settings().optString("playingKey", "").substringBefore('/')
    val triggers = playing in TRIGGER_SYSTEMS
    var selectHeld = false
    var ffOn = false; var ffLatched = false; var ffDownAt = 0.0; var ffLastTapUp = -1e9; var ffLatchNext = false; var ffSwallowUp = false
    fun ff() = Volume.send("FAST_FORWARD\n") // RetroArch's toggle
    fun ffDown() {
        if (ffLatched) { ff(); ffLatched = false; ffOn = false; ffSwallowUp = true; return }
        if (!ffOn) { ff(); ffOn = true }
        ffDownAt = nowMs()
        ffLatchNext = nowMs() - ffLastTapUp < FF_DOUBLE_TAP_MS
    }
    fun ffUp() {
        if (ffSwallowUp) { ffSwallowUp = false; return }
        if (!ffOn) return
        if (ffLatchNext) { ffLatched = true; ffLatchNext = false; return } // the second tap of a double tap: stays on
        if (nowMs() - ffDownAt < FF_TAP_MS) ffLastTapUp = nowMs()
        ff(); ffOn = false
    }
    val fds = (0 until 16).mapNotNull { i -> open("/dev/input/event$i", O_RDONLY or O_NONBLOCK).takeIf { it >= 0 } }
    val buf = ByteArray(24 * 32)
    var downAt = -1.0
    while (kill(pid, 0) == 0) {
        for (fd in fds) while (true) {
            val n = buf.usePinned { read(fd, it.addressOf(0), buf.size.toULong()) }.toInt()
            if (n <= 0) break
            var o = 0
            while (o + 24 <= n) {
                val type = (buf[o + 16].toInt() and 0xff) or ((buf[o + 17].toInt() and 0xff) shl 8)
                val code = (buf[o + 18].toInt() and 0xff) or ((buf[o + 19].toInt() and 0xff) shl 8)
                val value = (buf[o + 20].toInt() and 0xff) or ((buf[o + 21].toInt() and 0xff) shl 8)
                if (type == 1 || type == 3) {
                    lastInputAt = nowMs()
                    // dark after being left alone: any button wakes the game again
                    if (idleDozed && dozing && type == 1 && value == 1) { idleDozed = false; doze(false); o += 24; continue }
                }
                if (type == 1 && code == 310) selectHeld = value != 0
                if (type == 1 && value == 1 && selectHeld) when (code) {
                    309 -> Volume.send("SAVE_STATE\n")
                    308 -> Volume.send("LOAD_STATE\n")
                    307 -> Volume.send("SCREENSHOT\n")
                }
                // fast forward: R2 alone, or Select + R2 where the games use R2 (a press that began with Select ends without it too)
                if (type == 1 && code == 315 && value != 2) {
                    if (value == 1 && (triggers == selectHeld)) ffDown()
                    if (value == 0) ffUp()
                }
                if (type == 1 && code == 312) downAt = if (value != 0) (if (downAt < 0) nowMs() else downAt) else -1.0
                if (type == 1 && code == 116 && value == 1) doze(!dozing)
                if (type == 1 && (code == 115 || code == 114) && value != 0) {
                    val to = Volume.db(volume.step(if (code == 115) 1 else -1))
                    Volume.nudgeRetroArch(db, to); db = to
                }
                o += 24
            }
        }
        if (nowMs() - lastLid >= 500) {
            lastLid = nowMs()
            val closed = device.lidClosed()
            if (closed && closedAt < 0) { closedAt = nowMs(); doze(true) }
            if (!closed && closedAt >= 0) { closedAt = -1.0; lastInputAt = nowMs(); idleDozed = false; doze(false) }
            val idle = nowMs() - lastInputAt
            if (!closed && idleMin > 0 && !dozing && idle >= idleMin * 60_000.0) { idleDozed = true; doze(true) }
            if ((closed && closedAt >= 0 && nowMs() - closedAt >= (device.lidOffMinutes() * 60 + 60) * 1000.0) ||
                (!closed && idleMin > 0 && dozing && idle >= (idleMin + 1) * 60_000.0)) {
                // save a state to resume from, then quit; IMadeDis starts, sees .poweroff and powers off
                // saved while still paused (un-pausing would play a moment of the game, screen dark or not)
                Volume.send("SAVE_STATE\n")
                usleep(2_000_000u)
                (data.settings().optString("playingKey", "").takeIf { it.isNotEmpty() })?.let { k -> data.updateSettings { it.put("resume", k) } }
                dev.imadedis.io.File(data.root, ".poweroff").writeText("lid")
                kill(pid, SIGTERM)
                return
            }
        }
        if (holdMs > 0 && downAt >= 0 && nowMs() - downAt >= holdMs) {
            kill(pid, SIGTERM)
            downAt = -1.0
            usleep(2_000_000u) // give it time to save and go
        }
        usleep(30_000u)
    }
}

/** Systems whose games use L2 / R2: fast forward moves to Select + R2 there (as Fragile). */
private val TRIGGER_SYSTEMS = setOf("psx")
/** A press shorter than this counts as a tap; two taps this close lock fast forward on. */
private const val FF_TAP_MS = 250.0
private const val FF_DOUBLE_TAP_MS = 400.0
