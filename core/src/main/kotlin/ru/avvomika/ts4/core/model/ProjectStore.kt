package ru.avvomika.ts4.core.model

import kotlinx.serialization.KSerializer
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import ru.avvomika.ts4.core.tm.GlossaryTerm
import ru.avvomika.ts4.core.tm.TmEntry
import ru.avvomika.ts4.core.validate.ProjectValidator
import ru.avvomika.ts4.core.validate.computeStats
import ru.avvomika.ts4.core.validate.projectStatus
import java.io.File
import java.io.FileOutputStream
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

val AppJson = Json { ignoreUnknownKeys = true; encodeDefaults = true; prettyPrint = false }

/**
 * File-based storage. Every write is atomic (temp file + fsync + rename) and the previous version is kept as .bak,
 * so a crash or power loss never leaves a half-written project. Projects are plain JSON: easy to move between
 * PC and tablet (see [exportArchive]/[importArchive]).
 */
class ProjectStore(val root: File) {
    val projectsDir = File(root, "projects").apply { mkdirs() }
    val backupsDir = File(root, "backups").apply { mkdirs() }
    val originalsDir = File(root, "originals").apply { mkdirs() }
    private val indexFile = File(root, "index.json")
    private val lockFile = File(root, "session.lock")

    /** true when the previous session did not close normally (crash / killed). */
    val recoveredFromCrash: Boolean = lockFile.exists()
    init { runCatching { lockFile.writeText(System.currentTimeMillis().toString()) } }
    fun closeSession() { lockFile.delete() }
    /** Marks the session as open again (Android: app returns from background). */
    fun reopenSession() { runCatching { lockFile.writeText(System.currentTimeMillis().toString()) } }

    fun file(id: String) = File(projectsDir, "$id.json")

    @Synchronized
    fun save(p: Project, backup: Boolean = false) {
        p.updatedAt = System.currentTimeMillis()
        atomicWrite(file(p.id), AppJson.encodeToString(Project.serializer(), p).toByteArray(Charsets.UTF_8))
        if (backup) makeBackup(p.id)
        updateIndex(p)
    }

    fun load(id: String): Project {
        val f = file(id)
        val candidates = listOf(f, File(f.path + ".bak")) + (File(backupsDir, id).listFiles()?.sortedByDescending { it.name } ?: emptyList())
        var lastError: Exception? = null
        for (c in candidates) {
            if (!c.exists()) continue
            try {
                val bytes = if (c.name.endsWith(".gz")) GZIPInputStream(c.inputStream()).use { it.readBytes() } else c.readBytes()
                val p = AppJson.decodeFromString(Project.serializer(), bytes.toString(Charsets.UTF_8))
                if (c != f) save(p) // restored from backup
                return p
            } catch (e: Exception) { lastError = e }
        }
        throw IllegalStateException("Проект $id не удалось прочитать: ${lastError?.message}", lastError)
    }

    fun delete(id: String) {
        file(id).delete(); File(file(id).path + ".bak").delete()
        File(backupsDir, id).deleteRecursively(); File(originalsDir, id).deleteRecursively()
        val idx = summaries().filter { it.id != id }
        atomicWrite(indexFile, AppJson.encodeToString(ListSerializer(ProjectSummary.serializer()), idx).toByteArray())
    }

    /** Gzipped snapshot; the last [keep] are kept. */
    fun makeBackup(id: String, keep: Int = 15) {
        val dir = File(backupsDir, id).apply { mkdirs() }
        val src = file(id); if (!src.exists()) return
        val out = File(dir, "%d.json.gz".format(System.currentTimeMillis()))
        GZIPOutputStream(FileOutputStream(out)).use { it.write(src.readBytes()) }
        dir.listFiles()?.sortedByDescending { it.name }?.drop(keep)?.forEach { it.delete() }
    }

    fun backups(id: String): List<File> = File(backupsDir, id).listFiles()?.sortedByDescending { it.name } ?: emptyList()

    fun restoreBackup(id: String, backup: File): Project {
        val p = AppJson.decodeFromString(Project.serializer(), GZIPInputStream(backup.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8))
        save(p, backup = true)
        return p
    }

    fun summaries(): List<ProjectSummary> {
        val idx = runCatching { AppJson.decodeFromString(ListSerializer(ProjectSummary.serializer()), indexFile.readText()) }.getOrNull()
        val ids = projectsDir.listFiles { f -> f.name.endsWith(".json") }?.map { it.name.removeSuffix(".json") }?.toSet() ?: emptySet()
        if (idx != null && idx.map { it.id }.toSet() == ids) return idx
        // rebuild index (first start, or index lost)
        val rebuilt = ids.mapNotNull { id -> runCatching { summaryOf(load(id)) }.getOrNull() }
        atomicWrite(indexFile, AppJson.encodeToString(ListSerializer(ProjectSummary.serializer()), rebuilt).toByteArray())
        return rebuilt
    }

    @Synchronized
    private fun updateIndex(p: Project) {
        val list = runCatching { AppJson.decodeFromString(ListSerializer(ProjectSummary.serializer()), indexFile.readText()) }.getOrDefault(emptyList())
        val s = summaryOf(p)
        val updated = list.filter { it.id != p.id } + s
        atomicWrite(indexFile, AppJson.encodeToString(ListSerializer(ProjectSummary.serializer()), updated).toByteArray())
    }

    fun summaryOf(p: Project): ProjectSummary {
        val report = ProjectValidator.run(p)
        val st = p.computeStats(report)
        return ProjectSummary(p.id, p.name, p.author, p.modVersion, p.folder, p.favorite, p.archived, p.updatedAt, st, projectStatus(st))
    }

    /** Keeps a private copy of an original mod (needed on Android where content:// permissions can expire). */
    fun storeOriginal(projectId: String, fileName: String, bytes: ByteArray): File {
        val dir = File(originalsDir, projectId).apply { mkdirs() }
        val f = File(dir, fileName.replace(Regex("[\\\\/:*?\"<>|]"), "_"))
        atomicWrite(f, bytes)
        return f
    }

    // ---- simple typed blobs (TM, glossary, settings)
    fun <T> readJson(name: String, ser: KSerializer<T>, default: () -> T): T {
        val f = File(root, name)
        for (c in listOf(f, File(f.path + ".bak"))) {
            if (!c.exists()) continue
            val r = runCatching {
                val bytes = if (name.endsWith(".gz")) GZIPInputStream(c.inputStream()).use { it.readBytes() } else c.readBytes()
                AppJson.decodeFromString(ser, bytes.toString(Charsets.UTF_8))
            }
            if (r.isSuccess) return r.getOrThrow()
        }
        return default()
    }

    fun <T> writeJson(name: String, ser: KSerializer<T>, value: T) {
        val bytes = AppJson.encodeToString(ser, value).toByteArray(Charsets.UTF_8)
        atomicWrite(File(root, name), if (name.endsWith(".gz")) gzip(bytes) else bytes)
    }

    fun loadTm(): List<TmEntry> = readJson("tm.json.gz", ListSerializer(TmEntry.serializer())) { emptyList() }
    fun saveTm(list: List<TmEntry>) = writeJson("tm.json.gz", ListSerializer(TmEntry.serializer()), list)
    fun loadGlossary(): List<GlossaryTerm> = readJson("glossary.json", ListSerializer(GlossaryTerm.serializer())) { DefaultGlossary.terms }
    fun saveGlossary(list: List<GlossaryTerm>) = writeJson("glossary.json", ListSerializer(GlossaryTerm.serializer()), list)

    /**
     * Archive for moving between devices: projects (+ optionally stored originals), TM and glossary.
     * API keys are never included.
     */
    fun exportArchive(out: java.io.OutputStream, projectIds: Collection<String>, includeOriginals: Boolean, includeTm: Boolean) {
        ZipOutputStream(out).use { z ->
            fun put(name: String, data: ByteArray) { z.putNextEntry(ZipEntry(name)); z.write(data); z.closeEntry() }
            put("avvomika.txt", "AVVOMIKA TS4 Translator archive v1".toByteArray())
            for (id in projectIds) {
                put("projects/$id.json", file(id).readBytes())
                if (includeOriginals) File(originalsDir, id).listFiles()?.forEach { put("originals/$id/${it.name}", it.readBytes()) }
            }
            if (includeTm) {
                File(root, "tm.json.gz").takeIf { it.exists() }?.let { put("tm.json.gz", it.readBytes()) }
                File(root, "glossary.json").takeIf { it.exists() }?.let { put("glossary.json", it.readBytes()) }
            }
        }
    }

    data class ArchiveImport(val projects: Int, val tmEntries: Int, val glossary: Int)

    fun importArchive(input: java.io.InputStream, mergeTm: (List<TmEntry>) -> Unit): ArchiveImport {
        var projects = 0; var tm = 0; var gl = 0
        ZipInputStream(input).use { z ->
            var e = z.nextEntry
            var marker = false
            while (e != null) {
                val name = e.name.replace('\\', '/')
                if (name.split('/').any { it == ".." } || name.startsWith("/")) { e = z.nextEntry; continue }
                val data = z.readBytes()
                when {
                    name == "avvomika.txt" -> marker = true
                    name.startsWith("projects/") && name.endsWith(".json") -> {
                        val p = AppJson.decodeFromString(Project.serializer(), data.toString(Charsets.UTF_8))
                        if (file(p.id).exists()) makeBackup(p.id)
                        atomicWrite(file(p.id), data); updateIndex(p); projects++
                    }
                    name.startsWith("originals/") -> {
                        val parts = name.split('/')
                        if (parts.size == 3) { val dir = File(originalsDir, parts[1]).apply { mkdirs() }; atomicWrite(File(dir, parts[2]), data) }
                    }
                    name == "tm.json.gz" -> {
                        val list = AppJson.decodeFromString(ListSerializer(TmEntry.serializer()), GZIPInputStream(data.inputStream()).use { it.readBytes() }.toString(Charsets.UTF_8))
                        mergeTm(list); tm += list.size
                    }
                    name == "glossary.json" -> {
                        val incoming = AppJson.decodeFromString(ListSerializer(GlossaryTerm.serializer()), data.toString(Charsets.UTF_8))
                        val cur = loadGlossary(); val keys = cur.map { it.source.lowercase() }.toSet()
                        saveGlossary(cur + incoming.filter { it.source.lowercase() !in keys }); gl += incoming.size
                    }
                }
                e = z.nextEntry
            }
            if (!marker && projects == 0) throw IllegalArgumentException("Это не архив AVVOMIKA")
        }
        return ArchiveImport(projects, tm, gl)
    }

    companion object {
        fun gzip(b: ByteArray): ByteArray { val bos = java.io.ByteArrayOutputStream(); GZIPOutputStream(bos).use { it.write(b) }; return bos.toByteArray() }

        fun atomicWrite(target: File, data: ByteArray) {
            target.parentFile?.mkdirs()
            val tmp = File(target.parentFile, target.name + ".tmp")
            FileOutputStream(tmp).use { fos -> fos.write(data); fos.flush(); fos.fd.sync() }
            if (target.exists()) {
                val bak = File(target.path + ".bak")
                bak.delete()
                target.renameTo(bak)
            }
            if (!tmp.renameTo(target)) {
                target.delete()
                if (!tmp.renameTo(target)) throw java.io.IOException("Не удалось записать ${target.name}")
            }
        }
    }
}

/** Small starter glossary of terms that are kept as is in the official Russian localization style. Editable by the user. */
object DefaultGlossary {
    val terms = listOf(
        GlossaryTerm("Sim", "сим", "Персонаж игры; во множественном числе «симы»"),
        GlossaryTerm("Sims", "симы"),
        GlossaryTerm("Moodlet", "мудлет"),
        GlossaryTerm("Simoleons", "симолеоны"),
        GlossaryTerm("WooHoo", "Ву-ху", "Официальный перевод"),
        GlossaryTerm("Aspiration", "стремление"),
        GlossaryTerm("Trait", "черта характера"),
        GlossaryTerm("Skill", "навык"),
        GlossaryTerm("Career", "карьера"),
        GlossaryTerm("Lot", "участок"),
        GlossaryTerm("Household", "семья"),
        GlossaryTerm("Build Mode", "режим строительства"),
        GlossaryTerm("Buy Mode", "режим покупки"),
        GlossaryTerm("Create a Sim", "«Создать персонажа»", "CAS"),
        GlossaryTerm("Satisfaction Points", "очки удовлетворения"),
        GlossaryTerm("Need", "потребность"),
        GlossaryTerm("Buff", "мудлет", "В коде buff = мудлет"),
        GlossaryTerm("MCCC", doNotTranslate = true),
        GlossaryTerm("UI Cheats", doNotTranslate = true),
    )
}
