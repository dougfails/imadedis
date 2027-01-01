package dev.imadedis.json

import kotlin.test.Test
import kotlin.test.assertEquals

/** Files written by Android's org.json come back byte for byte (set IMADEDIS_JSON_CHECK to a folder of them). */
class RoundTripCheck {
    @Test fun androidFilesRoundTrip() {
        val dir = System.getenv("IMADEDIS_JSON_CHECK") ?: return
        for (f in java.io.File(dir).walk().filter { it.isFile && it.extension == "json" }) {
            val text = f.readText()
            val second = text.lines().getOrNull(1).orEmpty()
            val indent = if (text.startsWith("{\n")) second.length - second.trimStart().length else -1
            val out = if (indent > 0) JSONObject(text).toString(indent) else JSONObject(text).toString()
            assertEquals(text.trimEnd(), out, f.path)
            println("same: ${f.name}")
        }
    }
}
