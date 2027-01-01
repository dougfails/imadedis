package dev.imadedis

import android.content.Context
import dev.imadedis.io.toShared
import dev.imadedis.launcher.BugReport
import java.io.File
import java.io.FileWriter
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.Executors

/**
 * IMadeDis's own log: android.util.Log's calls (logcat as before) plus a file in app-private storage
 * (files/logs/imadedis.log, ~512 KB, then imadedis.log.1), so Start Menu > About > Make a bug report
 * can include it. Written on one background thread; a crash is written straight away ([crash]).
 */
object Log {
    private val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.ROOT)
    private val writer = Executors.newSingleThreadExecutor { r -> Thread(r, "imadedis-log").apply { isDaemon = true } }
    @Volatile private var file: File? = null

    fun init(context: Context) {
        val dir = File(context.filesDir, "logs").apply { mkdirs() }
        val f = File(dir, "imadedis.log")
        BugReport.rotate(f.toShared())
        file = f
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e -> crash(t, e); previous?.uncaughtException(t, e) }
    }

    val path: File? get() = file

    fun d(tag: String, msg: String): Int { write('D', tag, msg, null); return android.util.Log.d(tag, msg) }
    fun i(tag: String, msg: String): Int { write('I', tag, msg, null); return android.util.Log.i(tag, msg) }
    fun w(tag: String, msg: String): Int { write('W', tag, msg, null); return android.util.Log.w(tag, msg) }
    fun w(tag: String, msg: String, tr: Throwable?): Int { write('W', tag, msg, tr); return android.util.Log.w(tag, msg, tr) }
    fun e(tag: String, msg: String): Int { write('E', tag, msg, null); return android.util.Log.e(tag, msg) }
    fun e(tag: String, msg: String, tr: Throwable?): Int { write('E', tag, msg, tr); return android.util.Log.e(tag, msg, tr) }

    private fun line(level: Char, tag: String, msg: String, tr: Throwable?): String {
        val sb = StringBuilder().append(synchronized(stamp) { stamp.format(Date()) }).append(' ').append(level).append(' ').append(tag).append(": ").append(msg).append('\n')
        if (tr != null) sb.append(StringWriter().also { tr.printStackTrace(PrintWriter(it)) })
        return sb.toString()
    }

    private fun write(level: Char, tag: String, msg: String, tr: Throwable?) {
        val f = file ?: return
        val text = line(level, tag, msg, tr)
        try { writer.execute { append(f, text) } } catch (_: Exception) {}
    }

    private fun append(f: File, text: String) {
        try {
            if (f.length() > 512_000) BugReport.rotate(f.toShared())
            FileWriter(f, true).use { it.write(text) }
        } catch (_: Exception) {}
    }

    /** Written on the crashing thread (the process is about to end, the writer thread may never run). */
    private fun crash(t: Thread, e: Throwable) {
        val f = file ?: return
        append(f, line('E', "IMadeDis", "crash on thread ${t.name}", e))
    }
}
