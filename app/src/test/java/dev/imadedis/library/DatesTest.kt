package dev.imadedis.library

import dev.imadedis.i18n.Dates
import dev.imadedis.i18n.Tr
import org.junit.Assert.assertEquals
import org.junit.Test

class DatesTest {
    private fun load(lang: String) {
        Tr.init { p -> java.io.File("src/main/assets/$p").takeIf { it.isFile }?.readText() }
        Tr.use(lang)
    }

    @Test fun releaseDatesInEachLanguage() {
        val want = mapOf("en" to "Aug 11, 1995", "es" to "11 ago 1995", "pt-BR" to "11 de ago. de 1995", "de" to "11.08.1995",
            "ru" to "11 авг. 1995 г.", "ja" to "1995/08/11", "zh-CN" to "1995年8月11日")
        for ((lang, text) in want) { load(lang); assertEquals(lang, text, Dates.esde("19950811T000000")) }
        load("en")
        assertEquals("1995", Dates.esde("19950101T000000")) // ES-DE's "year only"
        assertEquals(null, Dates.esde(""))
        assertEquals("3:05 PM", Dates.format(dev.imadedis.i18n.tr("date.time"), 2026, 12, 11, 15, 5))
        assertEquals("12:00 AM", Dates.format(dev.imadedis.i18n.tr("date.time"), 2026, 12, 11, 0, 0))
        load("de"); assertEquals("15:05", Dates.format(dev.imadedis.i18n.tr("date.time"), 2026, 12, 11, 15, 5))
        load("en")
    }
}
