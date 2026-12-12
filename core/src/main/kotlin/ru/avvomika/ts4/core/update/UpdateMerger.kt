package ru.avvomika.ts4.core.update

import ru.avvomika.ts4.core.dbpf.DbpfPackage
import ru.avvomika.ts4.core.formats.ImportedString
import ru.avvomika.ts4.core.io.DataSource
import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.ImportedFile
import ru.avvomika.ts4.core.model.Project
import ru.avvomika.ts4.core.model.UpdateMark
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.stbl.StringTable

enum class UpdateCategory(val title: String) {
    UNCHANGED("Без изменений"),
    NEW("Новые"),
    CHANGED("Изменены разработчиком"),
    REMOVED("Удалены"),
    RETRANSLATE("Требуют повторного перевода"),
    MANUAL("Требуют ручной проверки"),
}

data class UpdateItem(val category: UpdateCategory, val key: Int, val oldSource: String?, val newSource: String?, val translation: String?) {
    val keyHex: String get() = "0x%08X".format(key.toLong() and 0xFFFFFFFFL)
}

data class UpdateReport(val items: List<UpdateItem>) {
    fun count(c: UpdateCategory) = items.count { it.category == c }
    fun of(c: UpdateCategory) = items.filter { it.category == c }
}

object UpdateMerger {

    /**
     * Replaces the content of project file [fileId] with the new version of the mod, carrying over translations.
     * - same key and same source: translation and status kept;
     * - same key, source changed: old translation kept as a draft, status REVIEW, previous source stored, never "approved";
     * - new key whose source text already has a translation in the old version: reused, status REVIEW;
     * - new key: untranslated.
     */
    fun update(project: Project, fileId: Int, newVersion: ImportedFile): UpdateReport {
        val oldTables = project.tables.filter { it.fileId == fileId }
        val oldTableIds = oldTables.map { it.id }.toSet()
        val oldEntries = project.entries.filter { it.tableId in oldTableIds }
        val baseOf = oldTables.associate { it.id to it.baseInstance }
        val byBaseKey = oldEntries.associateBy { baseOf[it.tableId] to it.key }
        val byKey = oldEntries.groupBy { it.key }
        val bySource = oldEntries.filter { it.isTranslated && it.translation.isNotEmpty() && it.source.isNotEmpty() }.groupBy { it.source }

        val items = mutableListOf<UpdateItem>()
        val usedOld = HashSet<Int>()
        project.tables.removeAll { it.fileId == fileId }
        project.entries.removeAll { it.tableId in oldTableIds }
        project.files.removeAll { it.id == fileId }
        project.files += newVersion.file.copy(id = fileId)

        var tableId = project.nextTableId()
        var entryId = project.nextEntryId()
        for ((t, es) in newVersion.tables) {
            val nt = t.copy(id = tableId++, fileId = fileId)
            project.tables += nt
            for (ne in es) {
                val e = ne.copy(id = entryId++, tableId = nt.id, acceptedWarnings = mutableSetOf(), history = mutableListOf())
                val old = byBaseKey[nt.baseInstance to e.key] ?: byKey[e.key]?.singleOrNull()
                if (e.source.isEmpty()) { project.entries += e; old?.let { usedOld += it.id }; continue }
                if (old != null) {
                    usedOld += old.id
                    e.comment = old.comment
                    e.history = old.history.toMutableList()
                    if (old.source == e.source) {
                        // keep imported target-language text of the new version only if the old project had nothing
                        if (old.isTranslated) { e.translation = old.translation; e.status = old.status; e.machine = old.machine; e.acceptedWarnings = old.acceptedWarnings.toMutableSet() }
                        e.updateMark = UpdateMark.NONE
                        items += UpdateItem(UpdateCategory.UNCHANGED, e.key, old.source, e.source, e.translation)
                        if (old.status == EntryStatus.REVIEW) items += UpdateItem(UpdateCategory.MANUAL, e.key, old.source, e.source, e.translation)
                    } else {
                        e.previousSource = old.source
                        e.updateMark = UpdateMark.CHANGED
                        if (old.isTranslated && old.translation.isNotEmpty()) {
                            e.translation = old.translation; e.status = EntryStatus.REVIEW
                            items += UpdateItem(UpdateCategory.RETRANSLATE, e.key, old.source, e.source, old.translation)
                        } else if (!e.isTranslated) {
                            e.status = EntryStatus.UNTRANSLATED
                        }
                        items += UpdateItem(UpdateCategory.CHANGED, e.key, old.source, e.source, old.translation)
                    }
                } else {
                    e.updateMark = UpdateMark.NEW
                    val reuse = bySource[e.source]?.firstOrNull()
                    if (reuse != null && !e.isTranslated) {
                        e.translation = reuse.translation; e.status = EntryStatus.REVIEW
                        items += UpdateItem(UpdateCategory.MANUAL, e.key, null, e.source, reuse.translation)
                    }
                    items += UpdateItem(UpdateCategory.NEW, e.key, null, e.source, e.translation.ifEmpty { null })
                }
                project.entries += e
            }
        }
        val removed = oldEntries.filter { it.id !in usedOld && it.source.isNotEmpty() }
        for (r in removed) items += UpdateItem(UpdateCategory.REMOVED, r.key, r.source, null, r.translation.ifEmpty { null })
        project.removedInUpdate = removed.map { it.keyHex + " — " + it.source.take(120) }
        project.updatedAt = System.currentTimeMillis()
        return UpdateReport(items)
    }

    /** Compares two versions of a mod without translations ("compare mode"). */
    fun compare(old: ImportedFile, new: ImportedFile): UpdateReport {
        val o = old.tables.flatMap { (t, es) -> es.map { (t.baseInstance to it.key) to it } }.toMap()
        val n = new.tables.flatMap { (t, es) -> es.map { (t.baseInstance to it.key) to it } }.toMap()
        val items = mutableListOf<UpdateItem>()
        for ((k, e) in n) {
            val p = o[k]
            items += when {
                p == null -> UpdateItem(UpdateCategory.NEW, e.key, null, e.source, null)
                p.source == e.source -> UpdateItem(UpdateCategory.UNCHANGED, e.key, p.source, e.source, null)
                else -> UpdateItem(UpdateCategory.CHANGED, e.key, p.source, e.source, null)
            }
        }
        for ((k, e) in o) if (k !in n) items += UpdateItem(UpdateCategory.REMOVED, e.key, e.source, null, null)
        return UpdateReport(items)
    }
}

/** Reads strings of one language from any package (e.g. an existing Russian translation package). */
object PackageStrings {
    fun read(source: DataSource, language: Int): List<ImportedString> {
        val pkg = DbpfPackage.open(source)
        val out = mutableListOf<ImportedString>()
        for (e in pkg.stblEntries()) {
            if (Languages.codeOf(e.key.instance) != language) continue
            val st = StringTable.decode(pkg.readContent(e))
            for (s in st.entries) out += ImportedString(e.key.instance, e.key.group, s.key, null, s.value)
        }
        return out
    }

    fun languages(source: DataSource): List<Int> = DbpfPackage.open(source).stblEntries().map { Languages.codeOf(it.key.instance) }.distinct().sorted()
}
