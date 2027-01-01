package dev.imadedis.launcher

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Environment
import dev.imadedis.BuildConfig
import dev.imadedis.Log
import dev.imadedis.i18n.Tr
import dev.imadedis.io.toShared
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Android's side of [BugReport]: the facts it can see, the saved file and the share sheet. */
object BugReports {
    fun text(ctx: Context): String {
        val st = AppState.get(ctx)
        val dm = ctx.resources.displayMetrics
        val fileAccess = Environment.isExternalStorageManager()
        val home = ctx.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0)?.activityInfo?.packageName
        val extra = mutableListOf(
            "Screen" to ctx.getSystemService(android.view.WindowManager::class.java).maximumWindowMetrics.bounds.let { "${it.width()}x${it.height()} (${dm.densityDpi} dpi)" },
            "Language" to Tr.lang,
            "All files access" to yesNo(fileAccess),
            "Modify system settings" to yesNo(android.provider.Settings.System.canWrite(ctx)),
            "Home app" to when (home) { null, "android" -> "none chosen"; ctx.packageName -> "IMadeDis"; else -> home },
        )
        exits(ctx)?.let { extra += "Recent exits" to it }
        val games = if (!fileAccess) null else try {
            BugReport.GamesShape(st.esde.romsDir?.path, st.library.shelves().filter { it.gameCount > 0 }.map { it.def.name to it.gameCount }, st.esde.root.exists())
        } catch (e: Exception) { BugReport.GamesShape("(could not read: ${e.message})", emptyList(), st.esde.root.exists()) }
        val log = Log.path?.let { BugReport.readLog(it.toShared()) } ?: ""
        return BugReport.make(
            BugReport.Facts("${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}${if (BuildConfig.DEBUG) ", debug" else ""})",
                "Android ${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})", "${Build.MANUFACTURER} ${Build.MODEL}", extra),
            if (fileAccess) st.data else null, games, log,
            listOf(Environment.getExternalStorageDirectory().path, ctx.filesDir.parent ?: ""))
    }

    private fun yesNo(b: Boolean) = if (b) "yes" else "no"

    /** Android's record of how IMadeDis's last few processes ended (crashes, ANRs, low memory ...). */
    private fun exits(ctx: Context): String? = try {
        val am = ctx.getSystemService(ActivityManager::class.java)
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT)
        am.getHistoricalProcessExitReasons(ctx.packageName, 0, 5).joinToString("; ") { e ->
            "${fmt.format(Date(e.timestamp))} ${reason(e.reason)}" + (e.description?.takeIf { it.isNotBlank() }?.let { " ($it)" } ?: "")
        }.ifEmpty { null }
    } catch (_: Exception) { null }

    private fun reason(r: Int) = when (r) {
        ApplicationExitInfo.REASON_CRASH -> "crash"
        ApplicationExitInfo.REASON_CRASH_NATIVE -> "native crash"
        ApplicationExitInfo.REASON_ANR -> "not responding"
        ApplicationExitInfo.REASON_LOW_MEMORY -> "low memory"
        ApplicationExitInfo.REASON_EXIT_SELF -> "closed itself"
        ApplicationExitInfo.REASON_SIGNALED -> "stopped by a signal"
        ApplicationExitInfo.REASON_USER_REQUESTED -> "stopped by the user"
        ApplicationExitInfo.REASON_USER_STOPPED -> "force-stopped"
        ApplicationExitInfo.REASON_DEPENDENCY_DIED -> "dependency died"
        ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "too much resource use"
        ApplicationExitInfo.REASON_PERMISSION_CHANGE -> "permission changed"
        ApplicationExitInfo.REASON_INITIALIZATION_FAILURE -> "failed to start"
        ApplicationExitInfo.REASON_OTHER -> "other"
        else -> "unknown ($r)"
    }

    class Made(val name: String, val savedIn: String?)

    /** Writes the report to cache/reports (for sharing) and, with file access, IMadeDis/bug-reports. */
    fun make(ctx: Context): Made {
        val text = text(ctx)
        val name = BugReport.fileName()
        val dir = ReportProvider.dir(ctx)
        dir.listFiles()?.forEach { it.delete() }
        java.io.File(dir, name).writeText(text)
        val saved = if (Environment.isExternalStorageManager()) try {
            BugReport.save(AppState.get(ctx).data, text).path.replace(Environment.getExternalStorageDirectory().path, "").trimStart('/')
        } catch (e: Exception) { Log.w("IMadeDis", "bug report not saved: ${e.message}"); null } else null
        Log.i("IMadeDis", "bug report made: $name")
        return Made(name, saved)
    }

    fun shareIntent(name: String): Intent {
        val send = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra(Intent.EXTRA_STREAM, ReportProvider.uri(name))
            .putExtra(Intent.EXTRA_SUBJECT, "IMadeDis bug report")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        return Intent.createChooser(send, null).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
}
