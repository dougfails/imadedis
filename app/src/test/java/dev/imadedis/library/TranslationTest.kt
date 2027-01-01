package dev.imadedis.library

import dev.imadedis.i18n.Tr
import dev.imadedis.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import dev.imadedis.io.File
import dev.imadedis.io.toJava
import dev.imadedis.io.toShared

/** Every language has every key, the same {placeholders}, and the plural forms its grammar needs. */
class TranslationTest {
    private fun load(code: String) = JSONObject(File("src/main/assets/i18n/$code.json").readText())
    private val PH = Regex("\\{(\\w+)\\}")
    private fun placeholders(v: Any) = (if (v is JSONObject) v.keys().asSequence().map { v.getString(it) }.toList() else listOf(v.toString()))
        .flatMap { s -> PH.findAll(s).map { it.groupValues[1] }.toList() }.toSet()

    @Test fun languagesComplete() {
        val en = load("en")
        val keys = en.keys().asSequence().filter { !it.startsWith("_") }.toSet()
        val problems = ArrayList<String>()
        for (code in Tr.LANGUAGES.keys - "en") {
            val f = File("src/main/assets/i18n/$code.json")
            if (!f.isFile) { problems += "$code: file missing"; continue }
            val t = load(code)
            for (k in keys) {
                if (!t.has(k)) { problems += "$code: missing $k"; continue }
                val ev = en.get(k); val tv = t.get(k)
                val want = placeholders(ev) - "n"
                val got = placeholders(tv) - "n"
                if (want != got) problems += "$code: $k placeholders $got, English has $want"
                if (ev is JSONObject) {
                    if (tv !is JSONObject) { problems += "$code: $k needs plural forms"; continue }
                    val forms = when (code) { "ru" -> setOf("one", "few", "many"); "ja", "zh-CN" -> setOf("other"); else -> setOf("one", "other") }
                    for (form in forms) if (!tv.has(form)) problems += "$code: $k lacks plural '$form'"
                }
            }
            for (k in t.keys()) if (!k.startsWith("_") && k !in keys) problems += "$code: unknown key $k"
        }
        assertTrue(problems.take(40).joinToString("\n"), problems.isEmpty())
    }

    @Test fun pluralsAndPlaceholders() {
        Tr.use("en")
        assertEquals("1 game", Tr.n("ui.count_games", 1))
        assertEquals("31 games", Tr.n("ui.count_games", 31))
        assertEquals("3 of 22", Tr.t("ui.i_of_total", "i" to 3, "total" to 22))
        assertEquals("many", Tr.pluralForm("ru", 25)); assertEquals("few", Tr.pluralForm("ru", 22)); assertEquals("one", Tr.pluralForm("ru", 21))
        assertEquals("one", Tr.pluralForm("pt-BR", 0))
        assertEquals("nonexistent.key", Tr.t("nonexistent.key"))
    }
}
