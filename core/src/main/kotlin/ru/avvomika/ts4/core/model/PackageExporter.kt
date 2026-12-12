package ru.avvomika.ts4.core.model

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.dbpf.DbpfWriter
import ru.avvomika.ts4.core.dbpf.ResourceKey
import ru.avvomika.ts4.core.dbpf.WriteEntry
import ru.avvomika.ts4.core.io.ByteArraySource
import ru.avvomika.ts4.core.io.DataSource
import ru.avvomika.ts4.core.stbl.Fnv
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StblEntry
import ru.avvomika.ts4.core.stbl.StringTable
import java.io.ByteArrayOutputStream
import java.io.OutputStream

data class ExportOptions(
    /** Untranslated strings are written with the original text so the table is complete. When false they are skipped. */
    val includeUntranslated: Boolean = true,
    /**
     * Use a new instance id (FNV-64 of mod name + original instance) instead of the original one, like the
     * "experimental" mode of the original Translator. Avoids a resource-ID collision with a translation that is
     * already inside the mod. Default off: original identifiers are preserved.
     */
    val uniqueInstance: Boolean = false,
    val fileIds: Set<Int>? = null,
)

data class Conflict(val severity: Severity, val message: String) {
    enum class Severity { INFO, WARNING, ERROR }
}

data class ExportResult(val bytes: Long, val tables: Int, val strings: Int, val conflicts: List<Conflict>, val verification: List<String>)

object PackageExporter {

    fun fileName(project: Project, template: String = project.fileNameTemplate): String {
        val lang = Languages.byCode(project.targetLanguage)
        val safeName = project.name.replace(Regex("[\\\\/:*?\"<>|]"), "_").replace(' ', '_')
        var n = template
            .replace("{name}", safeName)
            .replace("{lang}", lang?.iso?.uppercase()?.substringBefore('-') ?: "XX")
            .replace("{locale}", lang?.locale ?: "XX")
            .replace("{version}", project.modVersion.ifBlank { "" })
            .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        if (!n.endsWith(".package", true)) n += ".package"
        return n
    }

    /** Builds target-language string tables from the project. Original keys and order are preserved. */
    fun buildTables(project: Project, options: ExportOptions = ExportOptions()): LinkedHashMap<ResourceKey, StringTable> {
        val byTable = project.entries.groupBy { it.tableId }
        val out = LinkedHashMap<ResourceKey, StringTable>()
        for (t in project.tables) {
            if (options.fileIds != null && t.fileId !in options.fileIds) continue
            val es = byTable[t.id] ?: continue
            val list = es.mapNotNull { e ->
                val value = when {
                    e.isTranslated && e.translation.isNotEmpty() -> e.translation
                    e.isEmptySource -> ""
                    options.includeUntranslated -> e.source
                    else -> return@mapNotNull null
                }
                StblEntry(e.key, value, e.flags)
            }
            if (list.isEmpty()) continue
            val instance = if (options.uniqueInstance) {
                val h = Fnv.fnv64("avvomika:" + project.name + ":" + "%016X".format(t.sourceInstance))
                Languages.withLanguage(h, project.targetLanguage)
            } else t.targetInstance(project.targetLanguage)
            val key = ResourceKey(ResourceKey.STBL_TYPE, t.group, instance)
            val prev = out[key]
            out[key] = if (prev == null) StringTable(list) else StringTable(prev.entries + list.filter { n -> prev.entries.none { it.key == n.key } })
        }
        return out
    }

    /** Checks that could make the game show the wrong text. */
    fun conflicts(project: Project, options: ExportOptions = ExportOptions()): List<Conflict> {
        val res = mutableListOf<Conflict>()
        if (!options.uniqueInstance) {
            for (t in project.tables) {
                if (options.fileIds != null && t.fileId !in options.fileIds) continue
                val existing = t.existingTargetInstance ?: continue
                if (existing == t.targetInstance(project.targetLanguage)) {
                    res += Conflict(Conflict.Severity.WARNING,
                        "Мод «${project.file(t.fileId)?.name}» уже содержит таблицу ${Languages.byCode(project.targetLanguage)?.nameRu} " +
                            "с тем же ID (${"%016X".format(existing)}). Отдельный файл перевода будет конфликтовать с ней; " +
                            "какая таблица загрузится, зависит от порядка загрузки игры и не гарантируется префиксом «!». " +
                            "Надёжнее экспортировать «в копию оригинального мода».")
                }
            }
        }
        res += keyCollisions(listOf(project), options)
        return res
    }

    private fun keyCollisions(projects: List<Project>, options: ExportOptions): List<Conflict> {
        val res = mutableListOf<Conflict>()
        val owner = HashMap<Int, Pair<String, String>>() // key -> (project, text)
        var count = 0
        for (p in projects) for (e in p.entries) {
            val t = p.table(e.tableId) ?: continue
            if (options.fileIds != null && t.fileId !in options.fileIds) continue
            val text = if (e.isTranslated) e.translation else e.source
            val prev = owner.putIfAbsent(e.key, p.name to text)
            if (prev != null && prev.second != text && prev.first != p.name) {
                count++
                if (count <= 20) res += Conflict(Conflict.Severity.WARNING,
                    "Ключ ${e.keyHex} есть и в «${prev.first}», и в «${p.name}» с разным текстом — в игре будет показан только один вариант.")
            }
        }
        if (count > 20) res += Conflict(Conflict.Severity.WARNING, "…и ещё ${count - 20} совпадающих ключей с разным текстом.")
        return res
    }

    fun writeStandalone(project: Project, out: OutputStream, options: ExportOptions = ExportOptions()): ExportResult {
        val tables = buildTables(project, options)
        val bytes = encode(tables.map { (k, v) -> WriteEntry.Content(k, v.encode()) })
        out.write(bytes)
        return ExportResult(bytes.size.toLong(), tables.size, tables.values.sumOf { it.entries.size }, conflicts(project, options), verify(bytes, tables))
    }

    /**
     * Copy of the original mod with translated tables inserted. All other resources are copied byte-for-byte.
     * Existing target-language tables with the same id are replaced.
     */
    fun writeIntoCopy(project: Project, file: ProjectFile, original: DataSource, out: OutputStream): ExportResult {
        val tables = buildTables(project, ExportOptions(fileIds = setOf(file.id)))
        val pkg = DbpfPackage.open(original)
        val list = mutableListOf<WriteEntry>()
        val used = HashSet<ResourceKey>()
        for (e in pkg.resources) {
            val replacement = tables[e.key]
            if (replacement != null) {
                list += WriteEntry.Content(e.key, replacement.encode()); used += e.key
            } else if (used.add(e.key)) {
                list += WriteEntry.Raw(e.key, pkg.readRaw(e), e.memSize, e.compression, e.committed)
            }
        }
        for ((k, v) in tables) if (k !in used) { list += WriteEntry.Content(k, v.encode()); used += k }
        val bytes = encode(list)
        out.write(bytes)
        return ExportResult(bytes.size.toLong(), tables.size, tables.values.sumOf { it.entries.size }, emptyList(), verify(bytes, tables, expectResources = list.size))
    }

    /** One package with the translations of several projects. Identical resource ids are merged per string key. */
    fun writeMerged(projects: List<Project>, out: OutputStream): ExportResult {
        val merged = LinkedHashMap<ResourceKey, StringTable>()
        val conflicts = mutableListOf<Conflict>()
        for (p in projects) for ((k, t) in buildTables(p)) {
            val prev = merged[k]
            if (prev == null) merged[k] = t else {
                conflicts += Conflict(Conflict.Severity.WARNING, "Таблица $k встречается в нескольких проектах — строки объединены, при совпадении ключа оставлен первый вариант.")
                val keys = prev.entries.map { it.key }.toHashSet()
                merged[k] = StringTable(prev.entries + t.entries.filter { it.key !in keys })
            }
        }
        conflicts += keyCollisions(projects, ExportOptions())
        val bytes = encode(merged.map { (k, v) -> WriteEntry.Content(k, v.encode()) })
        out.write(bytes)
        return ExportResult(bytes.size.toLong(), merged.size, merged.values.sumOf { it.entries.size }, conflicts, verify(bytes, merged))
    }

    private fun encode(entries: List<WriteEntry>): ByteArray {
        val bos = ByteArrayOutputStream()
        DbpfWriter.write(bos, entries)
        return bos.toByteArray()
    }

    /** Re-reads the written package and compares every table string-by-string. Returns problems (empty = OK). */
    fun verify(bytes: ByteArray, expected: Map<ResourceKey, StringTable>, expectResources: Int? = null): List<String> {
        val problems = mutableListOf<String>()
        try {
            val pkg = DbpfPackage.open(ByteArraySource(bytes))
            if (expectResources != null && pkg.resources.size != expectResources) problems += "Ожидалось $expectResources ресурсов, прочитано ${pkg.resources.size}"
            val found = pkg.stblEntries().associateBy { it.key }
            for ((k, t) in expected) {
                val e = found[k]
                if (e == null) { problems += "Нет таблицы $k"; continue }
                val back = StringTable.decode(pkg.readContent(e)).entries
                if (back != t.entries) problems += "Таблица $k прочитана с отличиями"
            }
        } catch (e: Exception) {
            problems += "Файл не читается: ${e.message}"
        }
        return problems
    }
}
