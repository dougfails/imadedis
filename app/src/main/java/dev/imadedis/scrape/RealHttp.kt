package dev.imadedis.scrape

import dev.imadedis.io.File
import dev.imadedis.io.outputStream
import java.net.HttpURLConnection
import java.net.URL

/** Android's network for the shared scraper (HttpURLConnection). */
class RealHttp(private val agent: String = "IMadeDis") : Http {
    private fun open(url: String) = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000; setRequestProperty("User-Agent", agent); instanceFollowRedirects = true
    }
    override fun get(url: String): Http.Resp {
        val c = open(url)
        return try {
            val code = c.responseCode
            val body = (if (code < 400) c.inputStream else c.errorStream)?.use { it.readBytes() } ?: ByteArray(0)
            Http.Resp(code, body)
        } finally { c.disconnect() }
    }
    override fun download(url: String, to: File): Int {
        val c = open(url)
        try {
            val code = c.responseCode
            if (code != 200) return code
            to.parentFile?.mkdirs()
            val tmp = File(to.parentFile, ".${to.name}.part")
            c.inputStream.use { input -> tmp.outputStream().use { input.copyTo(it, 1 shl 16) } }
            if (tmp.length() == 0L) { tmp.delete(); return 204 }
            if (!tmp.renameTo(to)) { tmp.copyTo(to, overwrite = true); tmp.delete() }
            return 200
        } finally { c.disconnect() }
    }
}

