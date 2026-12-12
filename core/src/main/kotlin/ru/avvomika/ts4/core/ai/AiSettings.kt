package ru.avvomika.ts4.core.ai

import kotlinx.serialization.Serializable

@Serializable
enum class AiProvider(val title: String, val isLlm: Boolean, val needsKey: Boolean, val defaultModel: String, val defaultBaseUrl: String) {
    ANTHROPIC("Anthropic Claude", true, true, "claude-opus-5-5", "https://api.anthropic.com/v1"),
    OPENAI("OpenAI", true, true, "gpt-5", "https://api.openai.com/v1"),
    GEMINI("Google Gemini", true, true, "gemini-2.5-pro", "https://generativelanguage.googleapis.com/v1beta"),
    OPENAI_COMPATIBLE("Совместимый API (OpenAI-формат)", true, false, "", "http://localhost:11434/v1"),
    DEEPL("DeepL", false, true, "", "https://api-free.deepl.com/v2"),
    GOOGLE_CLOUD("Google Cloud Translation (ключ API)", false, true, "", "https://translation.googleapis.com/language/translate/v2"),
    GOOGLE_FREE("Google Translate (без ключа, неофициально)", false, false, "", "https://translate.googleapis.com/translate_a/single"),
    MYMEMORY("MyMemory", false, false, "", "https://api.mymemory.translated.net/get"),
}

/** Connection profile. The API key is NOT part of this object: it lives in the platform secure storage. */
@Serializable
data class AiProfile(
    val id: String,
    val name: String,
    val provider: AiProvider,
    val model: String = provider.defaultModel,
    val baseUrl: String = provider.defaultBaseUrl,
    /** USD per 1M tokens, entered by the user (tariffs change; the app does not invent them). 0 = unknown. */
    val inputPricePerM: Double = 0.0,
    val outputPricePerM: Double = 0.0,
    val batchSize: Int = 25,
    val maxTokens: Int = 16000,
    /** Optional e-mail for MyMemory (raises the free daily limit). */
    val email: String = "",
)

@Serializable
data class AiSettings(
    val profiles: List<AiProfile> = listOf(
        AiProfile("anthropic", "Claude", AiProvider.ANTHROPIC, inputPricePerM = 4.0, outputPricePerM = 20.0),
        AiProfile("openai", "OpenAI", AiProvider.OPENAI),
        AiProfile("gemini", "Gemini", AiProvider.GEMINI),
        AiProfile("deepl", "DeepL", AiProvider.DEEPL),
        AiProfile("google", "Google Translate", AiProvider.GOOGLE_FREE),
        AiProfile("mymemory", "MyMemory", AiProvider.MYMEMORY),
    ),
    val activeProfileId: String = "anthropic",
    val systemPrompt: String = DEFAULT_SYSTEM_PROMPT,
    /** Stop a batch job when the estimated spend reaches this amount (USD). 0 = no limit. */
    val spendLimitUsd: Double = 2.0,
    val spentTotalUsd: Double = 0.0,
) {
    val active: AiProfile? get() = profiles.firstOrNull { it.id == activeProfileId } ?: profiles.firstOrNull()

    companion object {
        const val DEFAULT_SYSTEM_PROMPT = """Ты — профессиональный переводчик и редактор модификаций The Sims 4.
Переводи строки на естественный русский язык в соответствии с официальной игровой локализацией.
Учитывай контекст игровых взаимодействий, мудлетов, черт характера, навыков, стремлений, карьер, отношений, уведомлений и настроек.
Избегай буквального машинного перевода, кальки, неестественных формулировок и смысловых ошибок.
Сохраняй оригинальные ключи, идентификаторы, игровые переменные, параметры, технический синтаксис, гендерные конструкции, HTML-теги и обязательные переносы строк.
Переводи только предназначенный для локализации текст.
Соблюдай единообразие терминологии и учитывай предоставленные словари, предыдущие переводы и игровой контекст.
Перед завершением проверь полноту перевода, грамматику, пунктуацию, стилистику и сохранность технических конструкций.
Возвращай результат в указанном машинно-читаемом формате с исходными идентификаторами строк."""
    }
}
