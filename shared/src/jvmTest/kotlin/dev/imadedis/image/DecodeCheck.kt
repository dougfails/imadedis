package dev.imadedis.image

import kotlin.test.Test
import kotlin.test.assertTrue

/**
 * Our PNG/JPEG decoders against reference decodes (raw RGBA written by Pillow next to each picture
 * as <file>.ref: int32 w, h, then RGBA). Set IMADEDIS_DECODE_CHECK to the folder.
 */
class DecodeCheck {
    @Test fun matchesReference() {
        val dir = System.getenv("IMADEDIS_DECODE_CHECK") ?: return
        var n = 0; var worst = 0.0; val reducedAll = ArrayList<Pair<Double, String>>(); var worstReduced = 0.0; var worstReducedName = ""; var worstName = ""; var slowest = 0L; var failed = 0
        for (f in java.io.File(dir).walk().filter { it.isFile && it.extension.lowercase() in setOf("png", "jpg", "jpeg") }) {
            val ref = java.io.File(f.path + ".ref").takeIf { it.isFile }?.readBytes() ?: continue
            val t0 = System.nanoTime()
            val img = Image.decode(f.readBytes())
            slowest = maxOf(slowest, (System.nanoTime() - t0) / 1_000_000)
            if (img == null) { println("FAILED ${f.path}"); failed++; continue }
            fun i32(o: Int) = (ref[o].toInt() and 0xff) or ((ref[o + 1].toInt() and 0xff) shl 8) or ((ref[o + 2].toInt() and 0xff) shl 16) or ((ref[o + 3].toInt() and 0xff) shl 24)
            val w = i32(0); val h = i32(4)
            if (w != img.w || h != img.h) { println("SIZE ${f.path} ${img.w}x${img.h} vs ${w}x$h"); failed++; continue }
            var sum = 0L
            for (i in 0 until w * h) {
                val c = img.p[i]
                val o = 8 + i * 4
                sum += kotlin.math.abs(((c shr 16) and 0xff) - (ref[o].toInt() and 0xff)) + kotlin.math.abs(((c shr 8) and 0xff) - (ref[o + 1].toInt() and 0xff)) +
                    kotlin.math.abs((c and 0xff) - (ref[o + 2].toInt() and 0xff)) + kotlin.math.abs((c ushr 24) - (ref[o + 3].toInt() and 0xff))
            }
            // JPEGs at a quarter size too, against libjpeg's own scaled decoding (Pillow's draft mode, <file>.ref4)
            val ref4 = java.io.File(f.path + ".ref4").takeIf { it.isFile }?.readBytes()
            if (ref4 != null) {
                fun r32(o: Int) = (ref4[o].toInt() and 0xff) or ((ref4[o + 1].toInt() and 0xff) shl 8) or ((ref4[o + 2].toInt() and 0xff) shl 16) or ((ref4[o + 3].toInt() and 0xff) shl 24)
                val rw = r32(0); val rh = r32(4)
                val r = Jpeg.decode(f.readBytes(), maxOf(w, h) / 4)
                if (r.w != rw || r.h != rh) { println("REDUCED SIZE ${f.name} ${r.w}x${r.h} vs ${rw}x$rh"); failed++ }
                else {
                    var rs = 0L
                    for (i in 0 until rw * rh) {
                        val c = r.p[i]; val o = 8 + i * 4
                        rs += kotlin.math.abs(((c shr 16) and 0xff) - (ref4[o].toInt() and 0xff)) + kotlin.math.abs(((c shr 8) and 0xff) - (ref4[o + 1].toInt() and 0xff)) + kotlin.math.abs((c and 0xff) - (ref4[o + 2].toInt() and 0xff))
                    }
                    val rm = rs.toDouble() / (rw * rh * 3)
                    reducedAll += rm to f.name
                    if (rm > worstReduced) { worstReduced = rm; worstReducedName = f.name }
                }
            }
            val mean = sum.toDouble() / (w * h * 4)
            if (mean > worst) { worst = mean; worstName = f.name }
            n++
        }
        println("decoded $n, failed $failed, worst mean difference %.3f (%s), slowest %d ms; quarter-size JPEG worst %.3f (%s)".format(worst, worstName, slowest, worstReduced, worstReducedName))
        reducedAll.sortBy { it.first }
        if (reducedAll.isNotEmpty()) println("quarter-size median %.3f, worst five: %s".format(reducedAll[reducedAll.size / 2].first, reducedAll.takeLast(5).joinToString { "%.2f %s".format(it.first, it.second.take(30)) }))
        assertTrue(failed == 0 && worst < 3.0 && worstReduced < 8.0)
        // libjpeg's 2x2/4x4 scaled IDCTs use extra odd terms (jidctred.c); ours keeps the low frequencies: median ~1.9, worst ~6.6 on a test set of 361
    }
}
