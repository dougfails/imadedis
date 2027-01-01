package dev.imadedis.baseos

import dev.imadedis.io.File
import dev.imadedis.launcher.IMadeDisData
import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * What a BaseOS frontend looks after itself (BaseOS leaves it to the frontend): the backlight,
 * the lid, the battery, Wi-Fi, SSH and powering off. Settings follow Slot / Fragile's
 * (Config/slot.state) until changed in IMadeDis, so a card moved over from Fragile behaves the same.
 */
actual class Device actual constructor(private val card: File, private val data: IMadeDisData) {
    private val battery = File("/sys/class/power_supply/axp2202-battery")
    private val dispdbg = File("/sys/kernel/debug/dispdbg")

    private fun fragile(key: String): String? = File(card, "Config/slot.state").takeIf { it.isFile }?.readLines()
        ?.lastOrNull { it.startsWith("$key=") }?.substringAfter('=')?.trim()

    /** Brightness step 1..9 (Fragile's scale). */
    actual fun brightness(): Int = data.settings().optInt("brightness", -1).takeIf { it in 1..9 } ?: fragile("brightness")?.toIntOrNull()?.coerceIn(1, 9) ?: 5

    /** Minutes the lid may stay closed before the RG SP powers off (plus a minute's grace, as Fragile). */
    actual fun lidOffMinutes(): Int = data.settings().optInt("lidOffMin", -1).takeIf { it in LID_MINUTES } ?: fragile("lid_off_min")?.toIntOrNull()?.takeIf { it in LID_MINUTES } ?: 3

    actual fun lidClosed(): Boolean = File(battery, "hallkey").takeIf { it.isFile }?.readText()?.trim() == "0"

    /** Percentage and whether it is charging: the battery's status, or a charger plugged in (the charger's
     *  "online" changes at once; the battery's status can lag a few seconds behind). */
    actual fun battery(): Pair<Int, Boolean>? {
        val pc = File(battery, "capacity").takeIf { it.isFile }?.readText()?.trim()?.toIntOrNull() ?: return null
        val st = File(battery, "status").takeIf { it.isFile }?.readText()?.trim()
        return pc to (st == "Charging" || chargerOnline())
    }

    private fun chargerOnline(): Boolean = File("/sys/class/power_supply").listFiles()?.any { d ->
        d.name != battery.name && File(d, "type").takeIf { it.isFile }?.readText()?.trim().let { it == "USB" || it == "Mains" } &&
            File(d, "online").takeIf { it.isFile }?.readText()?.trim() == "1"
    } == true

    /** Backlight on Fragile's curve (step 0 = off): the panel's debug interface, as Fragile and stock do. */
    actual fun setBacklight(step: Int) {
        val v = if (step <= 0) 0 else {
            val floor = (255 * 8.0 / 255).roundToInt().coerceAtLeast(1)
            val t = (step.coerceIn(1, 9) - 1) / 8.0
            (floor + (255 - floor) * t.pow(1.75)).roundToInt()
        }
        if (!File(dispdbg, "param").exists()) return
        try {
            File(dispdbg, "name").writeText("lcd0"); File(dispdbg, "command").writeText("setbl")
            File(dispdbg, "param").writeText("$v"); File(dispdbg, "start").writeText("1")
        } catch (e: Exception) { Log.i("backlight: $e") }
    }

    /** IMadeDis's own Wi-Fi networks, else the ones joined in Fragile / Slot. */
    fun wifiConfig(): File = File(data.root, "wifi.conf").takeIf { it.isFile } ?: File(card, "Config/wifi.conf").takeIf { it.isFile } ?: File(data.root, "wifi.conf")

    actual fun wifi(on: Boolean) = sh("${q(script("wifi.sh"))} ${if (on) "up ${q(wifiConfig().path)}" else "down"}", background = true)

    /** SSH and SFTP through BaseOS's dropbear, host keys kept on /data (as Fragile). */
    actual fun ssh(on: Boolean) = sh(if (on)
        "pidof dropbear >/dev/null || { mkdir -p /data/dropbear; for t in rsa ed25519; do [ -f /data/dropbear/dropbear_\${t}_host_key ] || dropbearkey -t \$t -f /data/dropbear/dropbear_\${t}_host_key >/dev/null 2>&1; done; " +
            "dropbear -r /data/dropbear/dropbear_rsa_host_key -r /data/dropbear/dropbear_ed25519_host_key -B -W 131072 -P /run/dropbear.pid </dev/null >/dev/null 2>&1; }"
        else "killall dropbear 2>/dev/null")

    /**
     * The logo the bootloader shows (BaseOS's boot-resource partition, as Fragile's Boot Logo
     * does): a 720x480 24-bit BMP. BaseOS's own is kept beside it as bootlogo.baseos.bmp the
     * first time another is written (Fragile does the same), so it can always come back.
     * The partition is mounted only while reading or writing.
     */
    private fun <T> bootPartition(rw: Boolean, f: (File) -> T): T? {
        val dev = File("/sys/class/block").listFiles()?.firstOrNull { d ->
            File(d, "uevent").takeIf { it.isFile }?.readLines()?.any { it == "PARTNAME=boot-resource" } == true
        }?.name ?: return null
        val mnt = "/tmp/imadedis-boot-resource"
        if (platform.posix.system("mkdir -p $mnt && mount -t vfat -o ${if (rw) "rw" else "ro"},noatime /dev/$dev $mnt") != 0) return null
        return try { f(File(mnt)) } catch (e: Exception) { Log.i("boot logo: $e"); null }
        finally { if (rw) platform.posix.system("sync"); platform.posix.system("umount $mnt") }
    }

    /** The logo installed now, and BaseOS's own (the kept copy, or the installed one if nothing else was ever written). */
    actual fun bootLogos(): Pair<ByteArray?, ByteArray?>? = bootPartition(false) { mnt ->
        val cur = File(mnt, "bootlogo.bmp").takeIf { it.isFile }?.readBytes()
        val orig = File(mnt, "bootlogo.baseos.bmp").takeIf { it.isFile }?.readBytes() ?: cur
        cur to orig
    }

    /** Install `bytes` (a BMP), or BaseOS's own logo when null. */
    actual fun setBootLogo(bytes: ByteArray?): Boolean = bootPartition(true) { mnt ->
        val cur = File(mnt, "bootlogo.bmp"); val orig = File(mnt, "bootlogo.baseos.bmp")
        if (!cur.isFile) return@bootPartition false
        if (!orig.isFile) cur.copyTo(orig)
        val b = bytes ?: orig.readBytes()
        if (b.size < 54 || b[0] != 'B'.code.toByte() || b[1] != 'M'.code.toByte()) return@bootPartition false
        cur.writeBytes(b)
        Log.i("boot logo: ${if (bytes == null) "BaseOS's" else "${b.size} bytes"}")
        true
    } == true

    /** Power off the BaseOS way (its wrapper keeps shutdown tidy), after Fragile's steps. */
    actual fun powerOff(sounds: Sounds?) {
        Log.i("powering off")
        // feedback that it went off (Start Menu > System > Power-off feedback; Slot / Fragile buzz)
        val fb = data.settings().optString("shutdownFeedback", "vibrate")
        val chime = fb == "chime" || fb == "both"
        if (chime) {
            val v = data.settings().optInt("volume", 50).coerceIn(0, 100) / 100f
            (sounds ?: Sounds(File("."), { 100 }, { true })).playPcm(Haptics.chime(v * v))
        }
        if (fb == "vibrate" || fb == "both") Haptics.buzz(300)
        if (chime) platform.posix.usleep(1_100_000u) // the device takes ~250 ms to open, the chime ~750 ms
        sh("rmmod 8821cs 2>/dev/null; sync; /usr/sbin/baseos-poweroff 2>/dev/null || poweroff")
    }

    private fun script(name: String) = File(card, "System/imadedis/$name").path
    private fun q(s: String) = "'" + s.replace("'", "'\\''") + "'"
    private fun sh(cmd: String, background: Boolean = false) {
        // /bin/sh runs it; scripts on FAT have no executable bit
        val c = cmd.replace("${q(script("wifi.sh"))}", "/bin/sh ${q(script("wifi.sh"))}")
        platform.posix.system(if (background) "( $c ) >/dev/null 2>&1 &" else c)
    }

}
