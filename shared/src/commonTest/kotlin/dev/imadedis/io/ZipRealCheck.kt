package dev.imadedis.io

import kotlin.test.Test

/** IMADEDIS_ZIP_CHECK=<zip> unpacks a real release zip's System/ folder into a temp folder and reports the time (skipped otherwise). */
class ZipRealCheck {
    @Test fun realZip() {
        val path = env("IMADEDIS_ZIP_CHECK") ?: return
        val dest = File.createTempDir()
        val t0 = currentTimeMillis()
        val n = Zip.extract(File(path), dest, "System/")
        println("ZipRealCheck: $n files in ${currentTimeMillis() - t0} ms into ${dest.path}")
    }
}
