package ru.avvomika.ts4.core.model

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.dbpf.IndexEntry
import ru.avvomika.ts4.core.dbpf.ResourceKey
import ru.avvomika.ts4.core.io.DataSource
import ru.avvomika.ts4.core.io.FormatException
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable
import java.security.MessageDigest

/** Result of reading one mod file. */
class ImportedFile(
    val file: ProjectFile,
    val tables: List<Pair<ProjectTable, List<Entry>>>,
    val orphanTargetStrings: Int,
    val warnings: List<String>,
)

object KnownTypes {
    val names: Map<Int, String> = mapOf(
        0x220557DA to "STBL (строки)",
        0x545AC67A to "SimData",
        0x62E94D38 to "XML Tuning (CombinedTuning)",
        0x0C772E27 to "XML Tuning (loot)",
        0xCB5FDDC7.toInt() to "XML Tuning (trait)",
        0x6017E896 to "XML Tuning (buff)",
        0xE882D22F.toInt() to "XML Tuning (interaction)",
        0x00B2D882 to "Изображение DDS",
        0x2F7D0004 to "Изображение PNG",
        0x3453CF95 to "RLE2 текстура",
        0x62ECC59A to "Gfx (Scaleform UI)",
        0xC0DB5AE7.toInt() to "Object Definition",
    )

    /** Resource types that may contain player-visible text outside of STBL. */
    val textOutsideStbl: Map<Int, String> = mapOf(
        0x62ECC59A to "интерфейсные ресурсы Gfx (Scaleform) могут содержать встроенный текст",
    )
}

object PackageImporter {

    fun sha256(source: DataSource): String {
        val md = MessageDigest.getInstance("SHA-256")
        var off = 0L
        val chunk = 1 shl 20
        while (off < source.size) {
            val n = minOf(chunk.toLong(), source.size - off).toInt()
            md.update(source.read(off, n)); off += n
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /**
     * Reads all string tables of a package and builds project tables.
     * Source table per group+base instance: the [sourceLang] table, otherwise English, otherwise any language.
     * Existing target-language strings are imported as translations.
     */
    fun importPackage(
        source: DataSource,
        name: String,
        location: String,
        fileId: Int,
        firstTableId: Int,
        firstEntryId: Int,
        sourceLang: Int,
        targetLang: Int,
    ): ImportedFile {
        val pkg = DbpfPackage.open(source)
        val warnings = mutableListOf<String>()
        val stbls = pkg.stblEntries()
        val langs = stbls.map { Languages.codeOf(it.key.instance) }.distinct().sorted()

        val groups = LinkedHashMap<Pair<Int, Long>, MutableList<IndexEntry>>()
        for (e in stbls) groups.getOrPut(e.key.group to Languages.baseOf(e.key.instance)) { mutableListOf() }.add(e)

        val result = mutableListOf<Pair<ProjectTable, List<Entry>>>()
        var tableId = firstTableId
        var entryId = firstEntryId
        var orphans = 0

        for ((gk, list) in groups) {
            val byLang = list.associateBy { Languages.codeOf(it.key.instance) }
            val srcIdx = byLang[sourceLang] ?: byLang[Languages.ENGLISH.code]
                ?: list.firstOrNull { Languages.codeOf(it.key.instance) != targetLang } ?: byLang[targetLang] ?: continue
            val tgtIdx = byLang[targetLang]?.takeIf { it !== srcIdx }
            val src = try { StringTable.decode(pkg.readContent(srcIdx)) } catch (e: FormatException) {
                warnings += "Таблица ${srcIdx.key}: ${e.message}"; continue
            }
            val tgt = tgtIdx?.let {
                try { StringTable.decode(pkg.readContent(it)).toMap() } catch (e: FormatException) {
                    warnings += "Таблица ${it.key}: ${e.message}"; null
                }
            }
            val table = ProjectTable(
                id = tableId++, fileId = fileId, group = gk.first, baseInstance = gk.second,
                sourceInstance = srcIdx.key.instance, sourceLanguageCode = Languages.codeOf(srcIdx.key.instance),
                existingTargetInstance = tgtIdx?.key?.instance,
            )
            val seen = HashSet<Int>()
            val entries = src.entries.mapNotNull { se ->
                if (!seen.add(se.key)) { warnings += "Таблица ${table.label}: повтор ключа ${se.keyHex} пропущен"; return@mapNotNull null }
                val existing = tgt?.get(se.key)
                val e = Entry(id = entryId++, tableId = table.id, key = se.key, source = se.value, flags = se.flags)
                when {
                    se.value.isEmpty() -> { e.status = EntryStatus.APPROVED }
                    existing != null && existing.isNotEmpty() && existing != se.value -> {
                        e.translation = existing; e.status = EntryStatus.TRANSLATED
                    }
                    !TextUtil.hasTranslatableText(se.value) -> {
                        e.translation = se.value; e.status = EntryStatus.TRANSLATED
                    }
                }
                e
            }
            if (tgt != null) orphans += tgt.keys.count { it !in seen }
            result += table to entries
        }

        val counts = pkg.resources.groupingBy { it.key.type }.eachCount()
        val diagnostics = mutableListOf<String>()
        for ((t, n) in counts) {
            KnownTypes.textOutsideStbl[t]?.let { diagnostics += "$n × ${KnownTypes.names[t] ?: "0x%08X".format(t)}: $it" }
        }
        val file = ProjectFile(
            id = fileId, name = name, location = location, size = source.size,
            sha256 = sha256(source), languages = langs, resourceCount = pkg.resources.size, diagnostics = diagnostics,
        )
        return ImportedFile(file, result, orphans, warnings)
    }

    /** Resource type statistics for the diagnostics screen. */
    fun describe(source: DataSource): List<Pair<String, Int>> {
        val pkg = DbpfPackage.open(source)
        return pkg.resources.groupingBy { it.key.type }.eachCount().map { (t, n) ->
            (KnownTypes.names[t] ?: "0x%08X".format(t.toLong() and 0xFFFFFFFFL)) to n
        }.sortedByDescending { it.second }
    }

    /** Adds an imported file into a project. */
    fun addTo(project: Project, imported: ImportedFile) {
        project.files += imported.file
        for ((t, es) in imported.tables) { project.tables += t; project.entries += es }
    }

    fun keyOf(t: ProjectTable): ResourceKey = ResourceKey(ResourceKey.STBL_TYPE, t.group, t.sourceInstance)
}
