package ru.avvomika.ts4.core.stbl

import kotlinx.serialization.Serializable

/** The Sims 4 locales. The high byte of an STBL instance id is the language code. */
@Serializable
data class Ts4Language(val code: Int, val locale: String, val nameRu: String, val nameEn: String, val iso: String, val deepl: String)

object Languages {
    val all: List<Ts4Language> = listOf(
        Ts4Language(0x00, "ENG_US", "Английский", "English", "en", "EN"),
        Ts4Language(0x01, "CHS_CN", "Китайский (упрощ.)", "Chinese (Simplified)", "zh-CN", "ZH"),
        Ts4Language(0x02, "CHT_CN", "Китайский (традиц.)", "Chinese (Traditional)", "zh-TW", "ZH-HANT"),
        Ts4Language(0x03, "CZE_CZ", "Чешский", "Czech", "cs", "CS"),
        Ts4Language(0x04, "DAN_DK", "Датский", "Danish", "da", "DA"),
        Ts4Language(0x05, "DUT_NL", "Нидерландский", "Dutch", "nl", "NL"),
        Ts4Language(0x06, "FIN_FI", "Финский", "Finnish", "fi", "FI"),
        Ts4Language(0x07, "FRE_FR", "Французский", "French", "fr", "FR"),
        Ts4Language(0x08, "GER_DE", "Немецкий", "German", "de", "DE"),
        Ts4Language(0x0B, "ITA_IT", "Итальянский", "Italian", "it", "IT"),
        Ts4Language(0x0C, "JPN_JP", "Японский", "Japanese", "ja", "JA"),
        Ts4Language(0x0D, "KOR_KR", "Корейский", "Korean", "ko", "KO"),
        Ts4Language(0x0E, "NOR_NO", "Норвежский", "Norwegian", "no", "NB"),
        Ts4Language(0x0F, "POL_PL", "Польский", "Polish", "pl", "PL"),
        Ts4Language(0x10, "POR_PT", "Португальский", "Portuguese", "pt", "PT-PT"),
        Ts4Language(0x11, "POR_BR", "Португальский (Бразилия)", "Portuguese (Brazil)", "pt-BR", "PT-BR"),
        Ts4Language(0x12, "RUS_RU", "Русский", "Russian", "ru", "RU"),
        Ts4Language(0x13, "SPA_ES", "Испанский", "Spanish", "es", "ES"),
        Ts4Language(0x15, "SWE_SE", "Шведский", "Swedish", "sv", "SV"),
        Ts4Language(0x16, "THA_TH", "Тайский", "Thai", "th", ""),
        Ts4Language(0x17, "UKR_UA", "Украинский", "Ukrainian", "uk", "UK"),
    )

    val ENGLISH = all.first { it.code == 0x00 }
    val RUSSIAN = all.first { it.code == 0x12 }

    fun byCode(code: Int): Ts4Language? = all.firstOrNull { it.code == code }
    fun byLocale(locale: String): Ts4Language? = all.firstOrNull { it.locale.equals(locale, true) || it.iso.equals(locale, true) }

    /** Language code stored in the top byte of an STBL instance. */
    fun codeOf(instance: Long): Int = ((instance ushr 56) and 0xFF).toInt()

    /** Instance without the language byte: identifies "the same table" across languages. */
    fun baseOf(instance: Long): Long = instance and 0x00FFFFFFFFFFFFFFL

    /** Replace only the language byte; the remaining 56 bits are kept unchanged. */
    fun withLanguage(instance: Long, code: Int): Long = baseOf(instance) or ((code.toLong() and 0xFF) shl 56)
}

object Fnv {
    fun fnv32(text: String, lower: Boolean = true): Int {
        var h = 0x811C9DC5L
        for (b in (if (lower) text.lowercase() else text).toByteArray(Charsets.UTF_8)) {
            h = (h * 0x01000193L) and 0xFFFFFFFFL
            h = h xor (b.toLong() and 0xFF)
        }
        return h.toInt()
    }

    fun fnv64(text: String, lower: Boolean = true): Long {
        var h = -0x340d631b7bdddcdbL // 0xCBF29CE484222325
        for (b in (if (lower) text.lowercase() else text).toByteArray(Charsets.UTF_8)) {
            h *= 0x100000001B3L
            h = h xor (b.toLong() and 0xFF)
        }
        return h
    }
}
