package ru.avvomika.ts4.core.ai

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.int
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.validate.Tokens

/** One string sent for translation. Only text is sent — never the mod file. */
data class AiItem(
    val id: Int,
    val text: String,
    /** Existing translation (for review mode). */
    val current: String? = null,
    /** Short hints: TM suggestions, glossary terms, table label. */
    val hints: List<String> = emptyList(),
)

data class AiResult(val id: Int, val text: String, val comment: String = "")

data class AiUsage(val inputTokens: Long, val outputTokens: Long) {
    fun cost(p: AiProfile) = inputTokens / 1e6 * p.inputPricePerM + outputTokens / 1e6 * p.outputPricePerM
}

data class AiResponse(val results: List<AiResult>, val usage: AiUsage)

enum class AiMode { TRANSLATE, REVIEW, NATURALNESS, TERMINOLOGY }

interface MachineTranslator {
    fun translate(items: List<AiItem>, mode: AiMode, sourceLang: Int, targetLang: Int, glossary: List<Pair<String, String>>): AiResponse
}

object Translators {
    fun create(profile: AiProfile, apiKey: String, systemPrompt: String): MachineTranslator = when (profile.provider) {
        AiProvider.ANTHROPIC, AiProvider.OPENAI, AiProvider.GEMINI, AiProvider.OPENAI_COMPATIBLE -> LlmTranslator(profile, apiKey, systemPrompt)
        AiProvider.DEEPL -> DeepL(profile, apiKey)
        AiProvider.GOOGLE_CLOUD -> GoogleCloud(profile, apiKey)
        AiProvider.GOOGLE_FREE -> GoogleFree(profile)
        AiProvider.MYMEMORY -> MyMemory(profile)
    }

    /** Rough token estimate (no tokenizer on device). Cyrillic-heavy output costs more tokens per character. */
    fun estimateTokens(text: String): Long = (text.length / 3.2).toLong() + 4
}

private val json = Json { ignoreUnknownKeys = true; isLenient = true }

/** LLM-based translator: sends a JSON array, expects a JSON array back. */
class LlmTranslator(private val p: AiProfile, private val key: String, private val systemPrompt: String) : MachineTranslator {

    fun buildUserMessage(items: List<AiItem>, mode: AiMode, sourceLang: Int, targetLang: Int, glossary: List<Pair<String, String>>): String {
        val src = Languages.byCode(sourceLang)?.nameEn ?: "English"
        val dst = Languages.byCode(targetLang)?.nameEn ?: "Russian"
        val task = when (mode) {
            AiMode.TRANSLATE -> "Translate each \"text\" from $src to $dst."
            AiMode.REVIEW -> "Proofread each \"current\" $dst translation of \"text\" like a professional editor: fix meaning errors, grammar, punctuation, style and Sims 4 terminology. If it is already good, return it unchanged."
            AiMode.NATURALNESS -> "Check each \"current\" $dst translation for natural, idiomatic language. Rewrite only unnatural phrases (calques, literal translations); otherwise return it unchanged."
            AiMode.TERMINOLOGY -> "Check each \"current\" $dst translation against official The Sims 4 $dst terminology and the glossary. Fix only terminology; otherwise return it unchanged."
        }
        val rules = """
Rules:
- Keep every token exactly as written: {0.SimFirstName}, {1.String}, {0.Number}, <b>, </b>, <i>, \n and any other {…} or <…> construct.
- Gender constructions like {M0.he}{F0.she}: keep the "{M0." / "{F0." prefix and "}" exactly, translate only the word inside, choosing the correct grammatical form for a male and female Sim.
- Do not add or remove line breaks (\n), do not add quotes around the result.
- Answer ONLY with a JSON array: [{"id": <id>, "translation": "<text>"${if (mode != AiMode.TRANSLATE) ", \"comment\": \"<short reason in Russian or empty>\"" else ""}}] — one object for every input id, nothing else.""".trimIndent()
        val arr = buildJsonArray {
            for (i in items) addJsonObject {
                put("id", i.id); put("text", i.text)
                if (i.current != null) put("current", i.current)
                if (i.hints.isNotEmpty()) put("hints", buildJsonArray { i.hints.forEach { add(it) } })
            }
        }
        val gl = if (glossary.isEmpty()) "" else "\nGlossary (must be used):\n" + glossary.joinToString("\n") { "${it.first} → ${it.second}" }
        return "$task\n$rules$gl\n\nInput:\n$arr"
    }

    override fun translate(items: List<AiItem>, mode: AiMode, sourceLang: Int, targetLang: Int, glossary: List<Pair<String, String>>): AiResponse {
        val user = buildUserMessage(items, mode, sourceLang, targetLang, glossary)
        val (text, usage) = when (p.provider) {
            AiProvider.ANTHROPIC -> anthropic(user)
            AiProvider.GEMINI -> gemini(user)
            else -> openai(user)
        }
        return AiResponse(parse(text, items), usage)
    }

    private fun anthropic(user: String): Pair<String, AiUsage> {
        val body = buildJsonObject {
            put("model", p.model)
            put("max_tokens", p.maxTokens)
            put("system", systemPrompt)
            putJsonArray("messages") { addJsonObject { put("role", "user"); put("content", user) } }
            put("fallbacks", "default")
        }
        val resp = json.parseToJsonElement(Http.post(p.baseUrl.trimEnd('/') + "/messages", body.toString(), mapOf(
            "x-api-key" to key, "anthropic-version" to "2026-10-21", "anthropic-beta" to "server-side-fallback-2026-07-01",
        ))).jsonObject
        val stop = resp["stop_reason"]?.jsonPrimitive?.contentOrNull
        if (stop == "refusal") throw IllegalStateException("Модель отказалась выполнить запрос (stop_reason: refusal)")
        val text = resp["content"]!!.jsonArray.filter { it.jsonObject["type"]?.jsonPrimitive?.content == "text" }
            .joinToString("") { it.jsonObject["text"]!!.jsonPrimitive.content }
        if (stop == "max_tokens") throw IllegalStateException("Ответ обрезан по max_tokens — уменьшите размер пакета")
        val u = resp["usage"]?.jsonObject
        return text to AiUsage(u?.get("input_tokens")?.jsonPrimitive?.intOrNull?.toLong() ?: 0, u?.get("output_tokens")?.jsonPrimitive?.intOrNull?.toLong() ?: 0)
    }

    private fun openai(user: String): Pair<String, AiUsage> {
        val body = buildJsonObject {
            put("model", p.model)
            putJsonArray("messages") {
                addJsonObject { put("role", "system"); put("content", systemPrompt) }
                addJsonObject { put("role", "user"); put("content", user) }
            }
        }
        val headers = if (key.isNotBlank()) mapOf("Authorization" to "Bearer $key") else emptyMap()
        val resp = json.parseToJsonElement(Http.post(p.baseUrl.trimEnd('/') + "/chat/completions", body.toString(), headers)).jsonObject
        val choice = resp["choices"]!!.jsonArray[0].jsonObject
        if (choice["finish_reason"]?.jsonPrimitive?.contentOrNull == "length") throw IllegalStateException("Ответ обрезан — уменьшите размер пакета")
        val text = choice["message"]!!.jsonObject["content"]!!.jsonPrimitive.content
        val u = resp["usage"]?.jsonObject
        return text to AiUsage(u?.get("prompt_tokens")?.jsonPrimitive?.intOrNull?.toLong() ?: 0, u?.get("completion_tokens")?.jsonPrimitive?.intOrNull?.toLong() ?: 0)
    }

    private fun gemini(user: String): Pair<String, AiUsage> {
        val body = buildJsonObject {
            putJsonObject("systemInstruction") { putJsonArray("parts") { addJsonObject { put("text", systemPrompt) } } }
            putJsonArray("contents") { addJsonObject { put("role", "user"); putJsonArray("parts") { addJsonObject { put("text", user) } } } }
            putJsonObject("generationConfig") { put("responseMimeType", "application/json"); put("maxOutputTokens", p.maxTokens) }
        }
        val url = p.baseUrl.trimEnd('/') + "/models/" + p.model + ":generateContent"
        val resp = json.parseToJsonElement(Http.post(url, body.toString(), mapOf("x-goog-api-key" to key))).jsonObject
        val cand = resp["candidates"]?.jsonArray?.firstOrNull()?.jsonObject ?: throw IllegalStateException("Gemini не вернул результат: ${resp.toString().take(300)}")
        val text = cand["content"]?.jsonObject?.get("parts")?.jsonArray?.joinToString("") { it.jsonObject["text"]?.jsonPrimitive?.contentOrNull ?: "" } ?: ""
        val u = resp["usageMetadata"]?.jsonObject
        return text to AiUsage(u?.get("promptTokenCount")?.jsonPrimitive?.intOrNull?.toLong() ?: 0, u?.get("candidatesTokenCount")?.jsonPrimitive?.intOrNull?.toLong() ?: 0)
    }

    companion object {
        /** Extracts the JSON array from a model answer (tolerates ```json fences and surrounding text). */
        fun parse(text: String, items: List<AiItem>): List<AiResult> {
            val start = text.indexOf('['); val end = text.lastIndexOf(']')
            if (start < 0 || end <= start) throw IllegalStateException("Ответ модели не содержит JSON-массив: ${text.take(200)}")
            val arr = try { json.parseToJsonElement(text.substring(start, end + 1)).jsonArray } catch (e: Exception) {
                throw IllegalStateException("Ответ модели — некорректный JSON: ${e.message}")
            }
            val ids = items.map { it.id }.toSet()
            return arr.mapNotNull { el ->
                val o = el as? JsonObject ?: return@mapNotNull null
                val id = o["id"]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: return@mapNotNull null
                if (id !in ids) return@mapNotNull null
                val t = (o["translation"] ?: o["text"])?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                AiResult(id, t.replace("\r\n", "\n").replace("\n", "\\n"), o["comment"]?.jsonPrimitive?.contentOrNull ?: "")
            }
        }
    }
}

/** Base for classic MT engines: tokens are replaced with placeholders before sending and restored after. */
abstract class ClassicMt : MachineTranslator {
    open val style = Tokens.PlaceholderStyle.PARENS
    abstract fun one(text: String, sourceLang: Int, targetLang: Int): String
    override fun translate(items: List<AiItem>, mode: AiMode, sourceLang: Int, targetLang: Int, glossary: List<Pair<String, String>>): AiResponse {
        if (mode != AiMode.TRANSLATE) throw IllegalStateException("Вычитка доступна только для ИИ-моделей (Claude, OpenAI, Gemini, совместимые)")
        var chars = 0L
        val res = items.map { i ->
            val pr = Tokens.protect(i.text, style)
            chars += pr.text.length
            val t = one(pr.text, sourceLang, targetLang)
            val comment = if (pr.tokens.any { Tokens.scan(it).any { tk -> tk.kind == ru.avvomika.ts4.core.validate.TokenKind.GENDER } })
                "Гендерные конструкции сохранены без изменения — проверьте склонение" else ""
            AiResult(i.id, Tokens.restore(t, pr, style), comment)
        }
        return AiResponse(res, AiUsage(chars, 0))
    }
    protected fun iso(code: Int) = Languages.byCode(code)?.iso ?: "en"
}

class DeepL(private val p: AiProfile, private val key: String) : ClassicMt() {
    override val style = Tokens.PlaceholderStyle.XML
    override fun one(text: String, sourceLang: Int, targetLang: Int): String {
        // Free-plan keys end with ":fx" and use api-free.deepl.com; Pro keys use api.deepl.com. A custom URL is kept as is.
        val base = when {
            !p.baseUrl.contains("deepl.com") -> p.baseUrl
            key.endsWith(":fx") -> "https://api-free.deepl.com/v2"
            else -> "https://api.deepl.com/v2"
        }
        val body = buildJsonObject {
            putJsonArray("text") { add(text) }
            put("target_lang", Languages.byCode(targetLang)?.deepl ?: "RU")
            Languages.byCode(sourceLang)?.deepl?.substringBefore('-')?.takeIf { it.isNotEmpty() }?.let { put("source_lang", it) }
            put("tag_handling", "xml"); putJsonArray("ignore_tags") { add("x") }
            put("preserve_formatting", true)
        }
        val resp = json.parseToJsonElement(Http.post(base.trimEnd('/') + "/translate", body.toString(), mapOf("Authorization" to "DeepL-Auth-Key $key"))).jsonObject
        return resp["translations"]!!.jsonArray[0].jsonObject["text"]!!.jsonPrimitive.content
    }
}

class GoogleCloud(private val p: AiProfile, private val key: String) : ClassicMt() {
    override fun one(text: String, sourceLang: Int, targetLang: Int): String {
        val body = buildJsonObject { put("q", text); put("source", iso(sourceLang)); put("target", iso(targetLang)); put("format", "text") }
        val resp = json.parseToJsonElement(Http.post(p.baseUrl + "?key=" + Http.enc(key), body.toString(), emptyMap())).jsonObject
        return resp["data"]!!.jsonObject["translations"]!!.jsonArray[0].jsonObject["translatedText"]!!.jsonPrimitive.content
    }
}

/** Public web endpoint used by many tools (as the original Translator does). Unofficial: may be rate-limited or changed by Google. */
class GoogleFree(private val p: AiProfile) : ClassicMt() {
    override fun one(text: String, sourceLang: Int, targetLang: Int): String {
        val url = p.baseUrl + "?client=gtx&dt=t&sl=" + iso(sourceLang) + "&tl=" + iso(targetLang) + "&q=" + Http.enc(text)
        val arr = json.parseToJsonElement(Http.get(url)).jsonArray
        return arr[0].jsonArray.joinToString("") { it.jsonArray[0].jsonPrimitive.contentOrNull ?: "" }
    }
}

class MyMemory(private val p: AiProfile) : ClassicMt() {
    override fun one(text: String, sourceLang: Int, targetLang: Int): String {
        if (text.length > 500) throw IllegalStateException("MyMemory принимает не более 500 символов за запрос")
        var url = p.baseUrl + "?langpair=" + iso(sourceLang) + "|" + iso(targetLang) + "&q=" + Http.enc(text)
        if (p.email.isNotBlank()) url += "&de=" + Http.enc(p.email)
        val o = json.parseToJsonElement(Http.get(url)).jsonObject
        val status = o["responseStatus"]?.jsonPrimitive?.let { it.intOrNull ?: it.contentOrNull?.toIntOrNull() } ?: 200
        if (status != 200) throw HttpException(status, o["responseDetails"]?.jsonPrimitive?.contentOrNull ?: "MyMemory error")
        return o["responseData"]!!.jsonObject["translatedText"]!!.jsonPrimitive.content
    }
}
