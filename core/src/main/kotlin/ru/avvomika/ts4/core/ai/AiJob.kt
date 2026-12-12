package ru.avvomika.ts4.core.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.coroutineContext
import ru.avvomika.ts4.core.formats.EntryEditor
import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.Project
import ru.avvomika.ts4.core.tm.Glossary
import ru.avvomika.ts4.core.tm.TranslationMemory
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.Validator

data class CostEstimate(val strings: Int, val inputTokens: Long, val outputTokens: Long, val usd: Double?, val requests: Int)

data class JobProgress(val done: Int, val total: Int, val spentUsd: Double, val message: String)

data class JobResult(
    val applied: Int,
    val suggestions: Map<Int, AiResult>,
    val failed: Int,
    val spentUsd: Double,
    val stoppedReason: String?,
    val invalid: Int,
)

/**
 * Runs AI/MT over project entries.
 * - Never overwrites APPROVED strings unless [overwriteApproved] is explicitly true.
 * - TRANSLATE mode writes results as status REVIEW (machine flag); review modes return suggestions only.
 * - Results of each finished batch are applied immediately and [onBatch] is called (the caller autosaves),
 *   so cancelling or a network error keeps all work done so far.
 */
class AiJob(
    private val translator: MachineTranslator,
    private val profile: AiProfile,
    private val spendLimitUsd: Double,
    private val tm: TranslationMemory? = null,
    private val glossary: Glossary? = null,
) {
    companion object {
        fun estimate(entries: List<Entry>, profile: AiProfile, systemPrompt: String, mode: AiMode): CostEstimate {
            val batches = if (profile.provider.isLlm) (entries.size + profile.batchSize - 1) / maxOf(1, profile.batchSize) else entries.size
            val overhead = if (profile.provider.isLlm) Translators.estimateTokens(systemPrompt) + 350 else 0
            val input = entries.sumOf { Translators.estimateTokens(it.source) + 12 + if (mode != AiMode.TRANSLATE) Translators.estimateTokens(it.translation) else 0 } + overhead * batches
            val output = entries.sumOf { (Translators.estimateTokens(it.source) * 1.35).toLong() + 12 }
            val priced = profile.inputPricePerM > 0 || profile.outputPricePerM > 0
            return CostEstimate(entries.size, input, if (profile.provider.isLlm) output else 0, if (priced) AiUsage(input, output).cost(profile) else null, batches)
        }
    }

    suspend fun run(
        project: Project,
        entries: List<Entry>,
        mode: AiMode,
        overwriteApproved: Boolean,
        onProgress: (JobProgress) -> Unit,
        onBatch: () -> Unit,
    ): JobResult {
        val todo = entries.filter { it.source.isNotEmpty() && (overwriteApproved || it.status != EntryStatus.APPROVED || mode != AiMode.TRANSLATE) }
        val size = if (profile.provider.isLlm) maxOf(1, profile.batchSize) else 1
        var spent = 0.0; var applied = 0; var failed = 0; var invalid = 0; var done = 0
        val suggestions = LinkedHashMap<Int, AiResult>()
        var stopped: String? = null
        val byId = todo.associateBy { it.id }
        val gl = glossary?.terms?.filter { !it.doNotTranslate && it.target.isNotBlank() }?.map { it.source to it.target } ?: emptyList()

        for (batch in todo.chunked(size)) {
            coroutineContext.ensureActive()
            if (spendLimitUsd > 0 && spent >= spendLimitUsd) { stopped = "Достигнут лимит расходов $${"%.2f".format(spendLimitUsd)}"; break }
            val items = batch.map { e ->
                val hints = mutableListOf<String>()
                tm?.search(e.source, project.targetLanguage, 75, 2)?.forEach { hints += "TM ${it.score}%: ${it.entry.source} → ${it.entry.target}" }
                glossary?.relevant(e.source)?.forEach { t -> hints += if (t.doNotTranslate) "Не переводить: ${t.source}" else "Термин: ${t.source} → ${t.target}" }
                AiItem(e.id, e.source, if (mode != AiMode.TRANSLATE) e.translation else null, hints)
            }
            onProgress(JobProgress(done, todo.size, spent, "Отправка ${items.size} строк…"))
            var attempt = 0
            var response: AiResponse? = null
            while (response == null) {
                try {
                    response = translator.translate(items, mode, project.sourceLanguage, project.targetLanguage, gl)
                } catch (e: CancellationException) { throw e } catch (e: HttpException) {
                    attempt++
                    if ((e.code == 429 || e.code >= 500) && attempt <= 4) {
                        onProgress(JobProgress(done, todo.size, spent, "Сервер занят (${e.code}), повтор через ${2 shl attempt} с…"))
                        delay((2000L shl attempt)); continue
                    }
                    stopped = when (e.code) { 401, 403 -> "Ошибка доступа (${e.code}): проверьте API-ключ"; else -> e.message }
                    break
                } catch (e: java.io.IOException) {
                    attempt++
                    if (attempt <= 2) { delay(3000L * attempt); continue }
                    stopped = "Сетевая ошибка: ${e.message}"; break
                } catch (e: Exception) {
                    stopped = e.message ?: e.toString(); break
                }
            }
            if (response == null) { failed += batch.size; break }
            spent += response.usage.cost(profile)
            val got = response.results.associateBy { it.id }
            for (e in batch) {
                val r = got[e.id]
                if (r == null) { failed++; continue }
                if (mode == AiMode.TRANSLATE) {
                    val target = byId[e.id] ?: continue
                    if (target.status == EntryStatus.APPROVED && !overwriteApproved) continue
                    val before = target.copy()
                    EntryEditor.setTranslation(target, r.text, EntryStatus.REVIEW, "ai:${profile.provider.name}", machine = true)
                    if (Validator.check(target, project.targetLanguage).any { it.severity == Severity.ERROR }) {
                        // keep the result visible but flagged; never silently drop work
                        invalid++
                        if (before.isTranslated && !before.machine) { target.translation = before.translation; target.status = before.status; target.machine = false; suggestions[e.id] = r; applied--; }
                    }
                    if (r.comment.isNotEmpty()) target.comment = (target.comment + "\n" + r.comment).trim()
                    applied++
                } else {
                    if (r.text != e.translation || r.comment.isNotEmpty()) suggestions[e.id] = r
                }
            }
            done += batch.size
            onBatch()
            onProgress(JobProgress(done, todo.size, spent, "Готово $done из ${todo.size}"))
        }
        return JobResult(applied, suggestions, failed, spent, stopped, invalid)
    }
}
