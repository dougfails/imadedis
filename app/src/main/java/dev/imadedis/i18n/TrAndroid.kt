package dev.imadedis.i18n

/** The chosen language as a java.util.Locale, so text is drawn with the right regional glyphs (Chinese vs Japanese Han). */
val Tr.locale: java.util.Locale get() = java.util.Locale.forLanguageTag(lang)
