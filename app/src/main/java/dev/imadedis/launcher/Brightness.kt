package dev.imadedis.launcher

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlin.math.roundToInt

/**
 * The system screen brightness (it carries into emulators). Changing it needs Android's
 * "Modify system settings" for IMadeDis, granted once on Android's own screen ([permissionIntent]).
 * Levels are linear percentages of the brightness range, the same numbers the Retroid's own
 * slider shows (Android 13 stores the 1..255 setting as (v - 1) / 254; the Retroid's quick
 * settings slider is linear in that, unlike stock Android's curved slider).
 */
object Brightness {
    val LEVELS = listOf(5, 10, 20, 30, 40, 50, 60, 70, 80, 90, 100)

    fun allowed(ctx: Context) = Settings.System.canWrite(ctx)

    fun permissionIntent(ctx: Context) =
        Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${ctx.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** Current level in percent (nearest of [LEVELS]). */
    fun percent(ctx: Context): Int {
        val v = try { Settings.System.getInt(ctx.contentResolver, Settings.System.SCREEN_BRIGHTNESS) } catch (_: Exception) { 128 }
        val p = toPercent(v)
        return LEVELS.minByOrNull { kotlin.math.abs(it - p) } ?: 50
    }

    /** Set a level in percent; false without permission. Turns adaptive brightness off (it would undo this). */
    fun set(ctx: Context, percent: Int): Boolean {
        if (!allowed(ctx)) return false
        val r = ctx.contentResolver
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS_MODE, Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL)
        val v = toSetting(percent)
        Settings.System.putInt(r, Settings.System.SCREEN_BRIGHTNESS, v)
        return true
    }

    /** 0..100 % <-> the 1..255 setting, linearly (as the system slider reads it). */
    fun toSetting(percent: Int) = (1 + percent.coerceIn(0, 100) * 254 / 100.0).roundToInt().coerceIn(1, 255)
    fun toPercent(setting: Int) = ((setting.coerceIn(1, 255) - 1) * 100 / 254.0).roundToInt()

    /** One step up (+1) or down (-1); returns the new level, or null without permission. */
    fun step(ctx: Context, dir: Int): Int? {
        if (!allowed(ctx)) return null
        val i = LEVELS.indexOf(percent(ctx)).coerceAtLeast(0)
        val p = LEVELS[(i + dir).coerceIn(0, LEVELS.size - 1)]
        set(ctx, p)
        return p
    }
}
