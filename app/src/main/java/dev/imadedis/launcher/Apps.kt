package dev.imadedis.launcher

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas

/** Every app with a launcher icon (what an app drawer shows), for the All Apps shelf. */
object Apps {
    class App(val label: String, val pkg: String, val activity: String, val version: Long) {
        val component get() = ComponentName(pkg, activity)
    }

    fun list(ctx: Context): List<App> {
        val pm = ctx.packageManager
        val self = ComponentName(ctx, dev.imadedis.launcher.ui.LauncherActivity::class.java)
        val found = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
        return found.mapNotNull { ri ->
            val ai = ri.activityInfo ?: return@mapNotNull null
            if (ai.packageName == self.packageName && ai.name == self.className) return@mapNotNull null
            val version = try { pm.getPackageInfo(ai.packageName, 0).longVersionCode } catch (_: PackageManager.NameNotFoundException) { 0L }
            App(ri.loadLabel(pm).toString().trim().ifEmpty { ai.packageName }, ai.packageName, ai.name, version)
        }.distinctBy { it.pkg + "/" + it.activity }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun launchIntent(app: App): Intent = Intent(Intent.ACTION_MAIN)
        .addCategory(Intent.CATEGORY_LAUNCHER)
        .setComponent(app.component)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)

    /** The app's icon as a square bitmap (adaptive icons included). */
    fun icon(ctx: Context, app: App, size: Int = 256): Bitmap? {
        val d = try { ctx.packageManager.getActivityIcon(app.component) } catch (_: Exception) { return null }
        val b = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        d.setBounds(0, 0, size, size)
        d.draw(Canvas(b))
        return b
    }
}
