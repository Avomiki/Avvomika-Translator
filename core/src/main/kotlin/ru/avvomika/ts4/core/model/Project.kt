package ru.avvomika.ts4.core.model

import kotlinx.serialization.Serializable
import ru.avvomika.ts4.core.stbl.Languages

@Serializable
enum class EntryStatus { UNTRANSLATED, TRANSLATED, REVIEW, APPROVED }

/** Marks produced by "update translation" comparison. */
@Serializable
enum class UpdateMark { NONE, NEW, CHANGED }

@Serializable
enum class ProjectStatus { NEW, IN_PROGRESS, NEEDS_REVIEW, READY, NEEDS_UPDATE }

@Serializable
data class HistoryItem(val time: Long, val text: String, val status: EntryStatus, val origin: String)

@Serializable
data class Entry(
    val id: Int,
    val tableId: Int,
    /** Original STBL key (unsigned 32-bit in Int). Never recalculated from text. */
    val key: Int,
    val source: String,
    var translation: String = "",
    var status: EntryStatus = EntryStatus.UNTRANSLATED,
    var updateMark: UpdateMark = UpdateMark.NONE,
    /** Source text of the previous mod version, kept when the developer changed the string. */
    var previousSource: String? = null,
    var comment: String = "",
    /** true when the current translation came from AI/MT and was not edited by a human. */
    var machine: Boolean = false,
    /** Validation warning codes the user confirmed manually. */
    var acceptedWarnings: MutableSet<String> = mutableSetOf(),
    var history: MutableList<HistoryItem> = mutableListOf(),
    /** Original STBL record flags byte, preserved on export. */
    val flags: Int = 0,
) {
    val keyHex: String get() = "0x%08X".format(key.toLong() and 0xFFFFFFFFL)
    val isEmptySource: Boolean get() = source.isEmpty()
    val isTranslated: Boolean get() = status != EntryStatus.UNTRANSLATED
}

@Serializable
data class ProjectTable(
    val id: Int,
    val fileId: Int,
    /** Group of the source table, kept on export. */
    val group: Int,
    /** Instance without language byte. */
    val baseInstance: Long,
    /** Full instance of the source-language table found in the mod. */
    val sourceInstance: Long,
    val sourceLanguageCode: Int,
    /** Instance of a target-language table already present in the mod, if any (possible conflict). */
    val existingTargetInstance: Long? = null,
) {
    fun targetInstance(code: Int): Long = Languages.withLanguage(baseInstance, code)
    val label: String get() = "%08X:%016X".format(group.toLong() and 0xFFFFFFFFL, sourceInstance)
}

@Serializable
data class ProjectFile(
    val id: Int,
    val name: String,
    /** Desktop: absolute path. Android: content:// URI. Used only to re-open the original for "export into copy". */
    val location: String,
    val size: Long,
    val sha256: String,
    val languages: List<Int> = emptyList(),
    val resourceCount: Int = 0,
    /** Short diagnostics about non-STBL content that may contain untranslatable text. */
    val diagnostics: List<String> = emptyList(),
)

@Serializable
data class Project(
    val id: String,
    var name: String,
    var author: String = "",
    var modVersion: String = "",
    var folder: String = "",
    var favorite: Boolean = false,
    var archived: Boolean = false,
    val createdAt: Long,
    var updatedAt: Long,
    var sourceLanguage: Int = Languages.ENGLISH.code,
    var targetLanguage: Int = Languages.RUSSIAN.code,
    var fileNameTemplate: String = DEFAULT_TEMPLATE,
    var notes: String = "",
    val files: MutableList<ProjectFile> = mutableListOf(),
    val tables: MutableList<ProjectTable> = mutableListOf(),
    val entries: MutableList<Entry> = mutableListOf(),
    /** Keys removed by the developer in the last update (informational). */
    var removedInUpdate: List<String> = emptyList(),
    var formatVersion: Int = 1,
) {
    fun table(id: Int): ProjectTable? = tables.firstOrNull { it.id == id }
    fun file(id: Int): ProjectFile? = files.firstOrNull { it.id == id }

    fun nextEntryId(): Int = (entries.maxOfOrNull { it.id } ?: 0) + 1
    fun nextTableId(): Int = (tables.maxOfOrNull { it.id } ?: 0) + 1
    fun nextFileId(): Int = (files.maxOfOrNull { it.id } ?: 0) + 1

    companion object {
        const val DEFAULT_TEMPLATE = "!{name}_Avvomika_{lang}"
    }
}

@Serializable
data class ProjectStats(
    val files: Int,
    val tables: Int,
    val strings: Int,
    val translated: Int,
    val approved: Int,
    val review: Int,
    val errors: Int,
    val warnings: Int,
    val changed: Int,
    val added: Int,
) {
    val percent: Int get() = if (strings == 0) 0 else (translated * 100L / strings).toInt()
}

/** Lightweight data shown in the project library without loading every project. */
@Serializable
data class ProjectSummary(
    val id: String,
    val name: String,
    val author: String,
    val modVersion: String,
    val folder: String,
    val favorite: Boolean,
    val archived: Boolean,
    val updatedAt: Long,
    val stats: ProjectStats,
    val status: ProjectStatus,
)
