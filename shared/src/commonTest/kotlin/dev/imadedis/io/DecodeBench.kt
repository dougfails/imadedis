package dev.imadedis.io

import dev.imadedis.image.Image
import dev.imadedis.image.Scale
import kotlin.test.Test

/** Decode time per picture on the device (set IMADEDIS_BENCH to a folder of pictures). */
class DecodeBench {
    @Test fun bench() {
        val dir = env("IMADEDIS_BENCH") ?: return
        for (f in File(dir).walk().filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg") }.sortedBy { it.name }) {
            val b = f.readBytes()
            val t0 = currentTimeMillis()
            val img = Image.decode(b)
            val t1 = currentTimeMillis()
            val t3 = currentTimeMillis()
            val reduced = Image.decode(b, 360)
            println("  reduced: ${reduced?.w}x${reduced?.h} in ${currentTimeMillis() - t3} ms")
            val small = img?.let { Scale.to(it, maxOf(1, it.w * 360 / maxOf(it.w, it.h)), maxOf(1, it.h * 360 / maxOf(it.w, it.h))) }
            val t2 = currentTimeMillis()
            println("${f.name.take(40)}: ${b.size / 1024} kB ${img?.w}x${img?.h} decode ${t1 - t0} ms, to 360 px ${t2 - t1} ms (${small?.w}x${small?.h})")
        }
    }
}
