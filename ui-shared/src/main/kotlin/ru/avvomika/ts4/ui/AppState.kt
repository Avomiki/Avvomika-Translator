package ru.avvomika.ts4.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import ru.avvomika.ts4.core.ai.AiSettings
import ru.avvomika.ts4.core.appupdate.AppRelease
import ru.avvomika.ts4.core.appupdate.AppUpdates
import ru.avvomika.ts4.core.appupdate.UpdateCheck
import ru.avvomika.ts4.core.formats.EntryEditor
import ru.avvomika.ts4.core.formats.ZipImport
import ru.avvomika.ts4.core.io.ChannelSource
import ru.avvomika.ts4.core.model.*
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.tm.Glossary
import ru.avvomika.ts4.core.tm.GlossaryTerm
import ru.avvomika.ts4.core.tm.TmEntry
import ru.avvomika.ts4.core.tm.TmKind
import ru.avvomika.ts4.core.tm.TranslationMemory
import ru.avvomika.ts4.core.validate.ProjectValidator
import ru.avvomika.ts4.core.validate.Tokens
import java.io.File
import java.util.UUID

@Serializable enum class ThemeMode { SYSTEM, LIGHT, DARK }

@Serializable
data class AppSettings(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val uiScale: Float = 1.0f,
    val editorFontSize: Int = 16,
    /** Font size of the string list (smaller than the edit window, so more rows fit). */
    val listFontSize: Int = 13,
    /** true: a row opens in a separate window on double click; false: the editing panel under the list. */
    val editInWindow: Boolean = true,
    val sourceLanguage: Int = Languages.ENGLISH.code,
    val targetLanguage: Int = Languages.RUSSIAN.code,
    val fileNameTemplate: String = Project.DEFAULT_TEMPLATE,
    val autoAdvance: Boolean = true,
    val autoFillFromTm: Boolean = true,
    val autosaveSeconds: Int = 3,
    val columnSplit: Float = 0.5f,
    val showKeys: Boolean = true,
    val ai: AiSettings = AiSettings(),
    val autoCheckUpdates: Boolean = true,
    /** A version the user chose to skip: it is not offered automatically again (a manual check still shows it). */
    val skippedUpdate: String? = null,
)

enum class Screen { LIBRARY, EDITOR, DICTIONARIES, SETTINGS }

class Toast(val text: String, val isError: Boolean = false, val id: Long = System.nanoTime())

/** Application-wide state and actions. UI code only reads state and calls methods. */
class AppState(val platform: Platform, val scope: CoroutineScope) {
    val store = ProjectStore(platform.dataDir)
    var settings by mutableStateOf(store.readJson("settings.json", AppSettings.serializer()) { AppSettings() })
        private set
    var screen by mutableStateOf(Screen.LIBRARY)
    var library by mutableStateOf<List<ProjectSummary>>(emptyList())
        private set
    var busy by mutableStateOf<String?>(null)
    val toasts = mutableStateListOf<Toast>()
    var session by mutableStateOf<EditorSession?>(null)
        private set
    var tm = TranslationMemory(); private set
    var tmRevision by mutableIntStateOf(0)
    var glossaryTerms by mutableStateOf<List<GlossaryTerm>>(emptyList()); private set
    val glossary: Glossary get() = Glossary(glossaryTerms)
    val crashRecovered = store.recoveredFromCrash

    init {
        scope.launch(Dispatchers.IO) {
            val lib = runCatching { store.summaries() }.getOrDefault(emptyList())
            val t = TranslationMemory(runCatching { store.loadTm() }.getOrDefault(emptyList()))
            val g = runCatching { store.loadGlossary() }.getOrDefault(DefaultGlossary.terms)
            withContext(Dispatchers.Main) { library = lib; tm = t; glossaryTerms = g; tmRevision++ }
        }
        if (crashRecovered) toast("Предыдущий сеанс завершился аварийно. Проекты восстановлены из автосохранения.")
        // an update that was installed (or abandoned) leaves its file behind; nothing in this folder is needed any more
        scope.launch(Dispatchers.IO) { runCatching { updatesDir.listFiles()?.forEach { it.delete() } }; delay(4000); withContext(Dispatchers.Main) { maybeAutoCheck() } }
    }

    // ---------------- problems and ideas (kept on this device, see Feedback.kt)

    var feedback by mutableStateOf(store.readJson("feedback.json", ListSerializer(FeedbackNote.serializer())) { emptyList() })
        private set
    var showFeedback by mutableStateOf(false)

    private fun saveFeedback(l: List<FeedbackNote>) {
        feedback = l
        scope.launch(Dispatchers.IO) { store.writeJson("feedback.json", ListSerializer(FeedbackNote.serializer()), l) }
    }

    fun addFeedback(kind: FeedbackKind, text: String) {
        if (text.isBlank()) return
        val where = when (screen) {
            Screen.EDITOR -> "Редактор" + (session?.project?.name?.let { " — $it" } ?: "")
            Screen.LIBRARY -> "Список проектов"
            Screen.DICTIONARIES -> "Словари и память переводов"
            Screen.SETTINGS -> "Настройки"
        }
        saveFeedback(feedback + FeedbackNote(UUID.randomUUID().toString(), kind, text.trim(), System.currentTimeMillis(), where))
    }

    fun updateFeedback(n: FeedbackNote) = saveFeedback(feedback.map { if (it.id == n.id) n else it })
    fun removeFeedback(n: FeedbackNote) = saveFeedback(feedback.filter { it.id != n.id })

    // ---------------- app updates

    val updatesDir: File get() = File(platform.dataDir, "updates")
    /** A newer release to offer in the update dialog (null = dialog hidden). */
    var updateOffer by mutableStateOf<AppRelease?>(null)
    /** Download progress 0..1 while an update is being downloaded, -1 when the size is unknown, null otherwise. */
    var updateProgress by mutableStateOf<Float?>(null)
    var checkingUpdates by mutableStateOf(false)
    var lastUpdateResult by mutableStateOf<String?>(null)
    private var lastAutoCheck = 0L
    private var updateJob: Job? = null

    /** Called at start and when the app returns to the foreground; checks at most every 6 hours. */
    fun maybeAutoCheck() {
        if (!settings.autoCheckUpdates || System.currentTimeMillis() - lastAutoCheck < 6 * 3600_000L) return
        lastAutoCheck = System.currentTimeMillis()
        checkForUpdates(manual = false)
    }

    fun checkForUpdates(manual: Boolean) {
        if (checkingUpdates || updateProgress != null) return
        checkingUpdates = true
        scope.launch {
            val r = withContext(Dispatchers.IO) { AppUpdates.check(platform.appVersion) }
            checkingUpdates = false
            when (r) {
                is UpdateCheck.Available -> {
                    lastUpdateResult = "Доступна версия ${r.release.version}"
                    if (manual || settings.skippedUpdate != r.release.version) updateOffer = r.release
                }
                is UpdateCheck.UpToDate -> { lastUpdateResult = "Установлена последняя версия (${platform.appVersion})"; if (manual) toast(lastUpdateResult!!) }
                is UpdateCheck.Failed -> { lastUpdateResult = r.message; if (manual) toast(r.message, true) }
            }
        }
    }

    fun skipUpdate(r: AppRelease) { updateSettings { it.copy(skippedUpdate = r.version) }; updateOffer = null }

    fun cancelUpdate() { updateJob?.cancel(); updateJob = null; updateProgress = null }

    /** Downloads the release file for this platform, verifies it and hands it to the system installer. */
    fun installUpdate(r: AppRelease) {
        val asset = platform.updateAsset(r.assets)
        if (asset == null) { platform.openUrl(r.pageUrl.ifBlank { AppUpdates.RELEASES_PAGE }); updateOffer = null; return }
        if (updateJob != null) return
        updateProgress = -1f
        updateJob = scope.launch {
            val me = coroutineContext[Job]
            try {
                val f = withContext(Dispatchers.IO) {
                    AppUpdates.download(r, asset, updatesDir, progress = { done, total ->
                        val p = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else -1f
                        scope.launch(Dispatchers.Main) { if (me?.isActive == true) updateProgress = p }
                    }, cancelled = { me?.isActive != true })
                }
                withContext(Dispatchers.IO) { flush() } // the installer closes the app: make sure nothing is lost
                val err = platform.installUpdate(f)
                resumed()
                if (err != null) toast(err, true) else updateOffer = null
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: InterruptedException) {
                toast("Загрузка обновления отменена")
            } catch (e: Throwable) {
                toast("Не удалось обновить: " + (e.message ?: e.toString()), true)
            } finally { updateProgress = null; if (updateJob === me) updateJob = null }
        }
    }

    fun toast(text: String, error: Boolean = false) { toasts += Toast(text, error) }

    fun updateSettings(f: (AppSettings) -> AppSettings) {
        settings = f(settings)
        val s = settings
        scope.launch(Dispatchers.IO) { store.writeJson("settings.json", AppSettings.serializer(), s) }
    }

    /** Runs blocking work off the UI thread with a progress label; errors become a toast, never a crash. */
    fun <T> work(label: String, block: suspend () -> T, done: (T) -> Unit = {}) {
        scope.launch {
            busy = label
            try {
                val r = withContext(Dispatchers.IO) { block() }
                done(r)
            } catch (e: kotlinx.coroutines.CancellationException) { throw e } catch (e: Throwable) {
                toast(e.message ?: e.toString(), true)
            } finally { busy = null }
        }
    }

    fun refreshLibrary() = scope.launch(Dispatchers.IO) { val l = store.summaries(); withContext(Dispatchers.Main) { library = l } }

    // ---------------- projects

    /** Creates a project from picked mods (.package or .zip). Originals are copied into app storage (never modified). */
    fun createProject(files: List<PickedFile>, name: String? = null) {
        if (files.isEmpty()) return
        work("Открытие модов…", {
            val id = UUID.randomUUID().toString()
            val now = System.currentTimeMillis()
            val p = Project(id = id, name = name ?: files.first().name.substringBeforeLast('.'), createdAt = now, updatedAt = now,
                sourceLanguage = settings.sourceLanguage, targetLanguage = settings.targetLanguage, fileNameTemplate = settings.fileNameTemplate)
            val msgs = addFilesTo(p, files)
            if (p.files.isEmpty()) { store.originalsDir.resolve(id).deleteRecursively(); throw IllegalStateException("В выбранных файлах не найдено строковых таблиц STBL." + (if (msgs.isNotEmpty()) "\n" + msgs.joinToString("\n") else "")) }
            if (settings.autoFillFromTm) fillFromTm(p)
            store.save(p, backup = true)
            p to msgs
        }) { (p, msgs) ->
            msgs.forEach { toast(it) }
            refreshLibrary(); openLoaded(p)
        }
    }

    /** Adds mod files to a project; returns warnings. Works in IO context. */
    fun addFilesTo(p: Project, files: List<PickedFile>): List<String> {
        val msgs = mutableListOf<String>()
        val expanded = mutableListOf<Pair<String, ByteArray?>>()
        val direct = mutableListOf<PickedFile>()
        for (f in files) {
            if (f.name.lowercase().endsWith(".zip")) {
                val r = f.open().use { ZipImport.extract(it) }
                r.files.filter { it.name.lowercase().endsWith(".package") }.forEach { expanded += it.name to it.bytes }
                ru.avvomika.ts4.core.model.Diagnostics.zipWarnings(r.skipped).forEach { msgs += it.title + ": " + it.details.first() }
                if (r.files.none { it.name.lowercase().endsWith(".package") }) msgs += "${f.name}: в архиве нет файлов .package"
            } else direct += f
        }
        fun import(name: String, stored: File) {
            try {
                ChannelSource.open(stored).use { src ->
                    val imp = PackageImporter.importPackage(src, name, stored.path, p.nextFileId(), p.nextTableId(), p.nextEntryId(), p.sourceLanguage, p.targetLanguage)
                    if (imp.tables.isEmpty()) { msgs += "$name: строковых таблиц не найдено"; stored.delete(); return }
                    PackageImporter.addTo(p, imp)
                    msgs += imp.warnings.take(5)
                }
            } catch (e: Exception) { msgs += "$name: ${e.message}"; stored.delete() }
        }
        for (f in direct) {
            val dir = store.originalsDir.resolve(p.id).apply { mkdirs() }
            val target = uniqueFile(dir, f.name)
            f.open().use { input -> target.outputStream().use { input.copyTo(it) } }
            import(f.name, target)
        }
        for ((n, bytes) in expanded) {
            val target = uniqueFile(store.originalsDir.resolve(p.id).apply { mkdirs() }, n)
            ProjectStore.atomicWrite(target, bytes!!)
            import(n, target)
        }
        return msgs
    }

    /** Copies a picked mod into app storage (originals are never modified in place). */
    fun copyOriginal(p: Project, f: PickedFile): File {
        val target = uniqueFile(store.originalsDir.resolve(p.id).apply { mkdirs() }, f.name)
        f.open().use { input -> target.outputStream().use { input.copyTo(it) } }
        return target
    }

    /** Copies a picked file to a temporary file (for read-only analysis such as version comparison). */
    fun tempCopy(f: PickedFile): File {
        val dir = File(platform.dataDir, "tmp").apply { mkdirs() }
        val t = File.createTempFile("cmp", ".package", dir)
        f.open().use { input -> t.outputStream().use { input.copyTo(it) } }
        t.deleteOnExit()
        return t
    }

    /** Re-opens a project object in the editor (after restoring a backup). */
    fun replaceSession(p: Project) { session?.let { it.saveNow() }; session = EditorSession(this, p); screen = Screen.EDITOR; refreshLibrary() }

    private fun uniqueFile(dir: File, name: String): File {
        val clean = name.replace(Regex("[\\\\/:*?\"<>|]"), "_")
        var f = File(dir, clean); var i = 2
        while (f.exists()) { f = File(dir, clean.substringBeforeLast('.') + "_$i." + clean.substringAfterLast('.', "package")); i++ }
        return f
    }

    fun fillFromTm(p: Project): Int {
        var n = 0
        for (e in p.entries) {
            if (e.isTranslated || e.source.isEmpty()) continue
            val m = tm.exactMatches(e.source, p.targetLanguage).firstOrNull() ?: continue
            EntryEditor.setTranslation(e, m.target, EntryStatus.TRANSLATED, "tm"); n++
        }
        return n
    }

    fun openProject(id: String) = work("Загрузка проекта…", { store.load(id) }) { openLoaded(it) }

    private fun openLoaded(p: Project) {
        session?.close()
        session = EditorSession(this, p)
        screen = Screen.EDITOR
    }

    fun closeProject() {
        session?.close(); session = null; screen = Screen.LIBRARY; refreshLibrary()
    }

    fun saveProjectMeta(id: String, edit: (Project) -> Unit) {
        val s = session
        if (s != null && s.project.id == id) { edit(s.project); s.markDirty(); s.saveNow(); refreshLibrary(); return }
        work("Сохранение…", { val p = store.load(id); edit(p); store.save(p) }) { refreshLibrary() }
    }

    fun deleteProject(id: String) = work("Удаление…", { store.delete(id) }) { refreshLibrary() }

    // ---------------- translation memory

    fun addToTm(entries: List<Entry>, p: Project) {
        if (entries.isEmpty()) return
        val now = System.currentTimeMillis()
        for (e in entries) if (e.isTranslated && e.translation.isNotEmpty() && e.translation != e.source && e.source.isNotEmpty())
            tm.add(TmEntry(e.source, e.translation, TmKind.MOD, p.name, p.author, "", e.key, p.targetLanguage, now))
        tmRevision++
        scheduleTmSave()
    }

    fun importTm(list: List<TmEntry>) { list.forEach { tm.add(it) }; tmRevision++; scheduleTmSave() }
    fun removeTm(e: TmEntry) { tm.remove(e); tmRevision++; scheduleTmSave() }

    private var tmSaveJob: Job? = null
    private fun scheduleTmSave() {
        tmSaveJob?.cancel()
        tmSaveJob = scope.launch(Dispatchers.IO) { delay(2000); store.saveTm(tm.all().toList()) }
    }

    fun setGlossary(list: List<GlossaryTerm>) { glossaryTerms = list; scope.launch(Dispatchers.IO) { store.saveGlossary(list) } }

    /** Saves everything; used when the app goes to background (Android may kill it without warning). */
    fun flush() { session?.saveNow(); runCatching { store.saveTm(tm.all().toList()) }; store.closeSession() }
    fun resumed() { store.reopenSession(); maybeAutoCheck() }

    /** Handles the system Back gesture. Returns false when the app should close. */
    fun back(): Boolean = when (screen) {
        Screen.LIBRARY -> false
        Screen.EDITOR -> { closeProject(); true }
        else -> { screen = if (session != null) Screen.EDITOR else Screen.LIBRARY; true }
    }

    fun shutdown() { session?.saveNow(); store.saveTm(tm.all().toList()); store.closeSession() }
}

enum class RowFilter(val title: String) {
    ALL("Все"), UNTRANSLATED("Непереведённые"), TRANSLATED("Переведённые"), APPROVED("Проверенные"), REVIEW("Требуют вычитки"),
    ERRORS("С ошибками"), WARNINGS("С предупреждениями"), CHANGED("Изменены после обновления"), NEW("Новые строки"),
    DUPLICATES("Дубликаты"), VARIABLES("С переменными"), HTML("С HTML-тегами"), MACHINE("Машинный перевод"),
}

enum class SearchIn(val title: String) { ALL("Везде"), SOURCE("Оригинал"), TRANSLATION("Перевод"), KEY("Ключ") }

private data class Change(val id: Int, val bt: String, val bs: EntryStatus, val bm: Boolean, val at: String, val ast: EntryStatus, val am: Boolean)

/** State of the open project in the editor. */
class EditorSession(val app: AppState, val project: Project) {
    var revision by mutableIntStateOf(0); private set
    /** Bumped when the visible row set must be recomputed (filters, bulk operations). Single edits keep rows in place,
     *  so a string does not jump away from under the cursor when it stops matching the filter. */
    var listVersion by mutableIntStateOf(0); private set
    fun refreshList() { listVersion++ }
    var report by mutableStateOf(ProjectValidator.run(project, app.glossary)); private set
    var filter by mutableStateOf(RowFilter.ALL)
    var query by mutableStateOf("")
    var searchIn by mutableStateOf(SearchIn.ALL)
    var tableFilter by mutableStateOf<Int?>(null)
    var currentId by mutableStateOf<Int?>(null)
    val selected = mutableStateListOf<Int>()
    var dirty by mutableStateOf(false); private set
    var lastSaved by mutableStateOf(0L); private set
    private val undo = ArrayDeque<List<Change>>()
    private val redo = ArrayDeque<List<Change>>()
    var canUndo by mutableStateOf(false); private set
    var canRedo by mutableStateOf(false); private set
    private var saveJob: Job? = null
    private var validateJob: Job? = null
    val byId: Map<Int, Entry> = HashMap<Int, Entry>().also { m -> project.entries.forEach { m[it.id] = it } }
    private var byIdCache = byId

    fun entry(id: Int): Entry? = byIdCache[id]

    /** Row numbers 1..n in project order (strings with an empty original are not shown and not numbered).
     *  A string keeps its number whatever filter is on. */
    private var numbers = numberRows()
    private fun numberRows(): Map<Int, Int> { var n = 0; return project.entries.filter { it.source.isNotEmpty() }.associate { it.id to ++n } }
    fun number(id: Int): Int = numbers[id] ?: 0
    val numberCount: Int get() = numbers.size

    private val duplicates: Set<String> get() = project.entries.groupBy { it.source }.filter { it.value.size > 1 && it.key.isNotEmpty() }.keys

    /** Visible rows for the current filters. */
    fun visible(): List<Entry> {
        val q = query.trim()
        val dups = if (filter == RowFilter.DUPLICATES) duplicates else emptySet()
        val keyQ = q.lowercase().removePrefix("0x")
        return project.entries.filter { e ->
            if (e.source.isEmpty()) return@filter false
            if (tableFilter != null && e.tableId != tableFilter) return@filter false
            val ok = when (filter) {
                RowFilter.ALL -> true
                RowFilter.UNTRANSLATED -> !e.isTranslated
                RowFilter.TRANSLATED -> e.isTranslated
                RowFilter.APPROVED -> e.status == EntryStatus.APPROVED
                RowFilter.REVIEW -> e.status == EntryStatus.REVIEW
                RowFilter.ERRORS -> report.of(e.id).any { it.severity == ru.avvomika.ts4.core.validate.Severity.ERROR }
                RowFilter.WARNINGS -> report.of(e.id).any { it.severity == ru.avvomika.ts4.core.validate.Severity.WARNING }
                RowFilter.CHANGED -> e.updateMark == UpdateMark.CHANGED
                RowFilter.NEW -> e.updateMark == UpdateMark.NEW
                RowFilter.DUPLICATES -> e.source in dups
                RowFilter.VARIABLES -> Tokens.hasVariables(e.source)
                RowFilter.HTML -> Tokens.hasTags(e.source)
                RowFilter.MACHINE -> e.machine
            }
            if (!ok) return@filter false
            if (q.isEmpty()) return@filter true
            when (searchIn) {
                SearchIn.SOURCE -> e.source.contains(q, true)
                SearchIn.TRANSLATION -> e.translation.contains(q, true)
                SearchIn.KEY -> e.keyHex.lowercase().contains(keyQ)
                SearchIn.ALL -> e.source.contains(q, true) || e.translation.contains(q, true) || e.keyHex.lowercase().contains(keyQ)
            }
        }
    }

    fun markDirty() {
        dirty = true; revision++
        saveJob?.cancel()
        saveJob = app.scope.launch { delay(app.settings.autosaveSeconds * 1000L); saveNow() }
        validateJob?.cancel()
        validateJob = app.scope.launch {
            delay(400)
            val r = withContext(Dispatchers.Default) { ProjectValidator.run(project, app.glossary) }
            report = r; revision++
        }
    }

    private var savesSinceBackup = 0
    fun saveNow() {
        if (!dirty) return
        dirty = false
        val backup = ++savesSinceBackup >= 40
        if (backup) savesSinceBackup = 0
        try {
            synchronized(project) { app.store.save(project, backup) }
            lastSaved = System.currentTimeMillis()
        } catch (e: Exception) { dirty = true; app.toast("Не удалось сохранить: ${e.message}", true) }
    }

    fun close() { saveJob?.cancel(); saveNow(); app.store.makeBackup(project.id) }

    // ---- editing with undo

    fun edit(ids: Collection<Int>, origin: String = "manual", f: (Entry) -> Unit) {
        val changes = mutableListOf<Change>()
        val approved = mutableListOf<Entry>()
        for (id in ids) {
            val e = entry(id) ?: continue
            val bt = e.translation; val bs = e.status; val bm = e.machine
            f(e)
            if (e.translation != bt || e.status != bs || e.machine != bm) {
                changes += Change(id, bt, bs, bm, e.translation, e.status, e.machine)
                if (e.status == EntryStatus.APPROVED && bs != EntryStatus.APPROVED) approved += e
                if (e.status == EntryStatus.APPROVED) e.updateMark = UpdateMark.NONE
            }
        }
        if (changes.isEmpty()) return
        undo.addLast(changes); if (undo.size > 300) undo.removeFirst()
        redo.clear(); canUndo = true; canRedo = false
        app.addToTm(approved, project)
        markDirty()
    }

    fun setTranslation(id: Int, text: String) = edit(listOf(id)) { e ->
        val st = if (text.isEmpty()) EntryStatus.UNTRANSLATED else if (e.status == EntryStatus.APPROVED || e.status == EntryStatus.UNTRANSLATED) EntryStatus.TRANSLATED else e.status
        EntryEditor.setTranslation(e, text, st, "manual")
    }

    fun setStatus(ids: Collection<Int>, status: EntryStatus) = edit(ids) { e ->
        if (status != EntryStatus.UNTRANSLATED && e.translation.isEmpty() && e.source.isNotEmpty()) return@edit
        e.status = status; if (status == EntryStatus.APPROVED) e.machine = false
    }

    fun copySource(ids: Collection<Int>) = edit(ids) { e -> EntryEditor.setTranslation(e, e.source, EntryStatus.TRANSLATED, "manual") }
    fun clear(ids: Collection<Int>) = edit(ids) { e -> EntryEditor.setTranslation(e, "", EntryStatus.UNTRANSLATED, "manual") }

    fun acceptWarning(id: Int, code: String) { entry(id)?.acceptedWarnings?.add(code); markDirty() }

    fun undo() { val c = undo.removeLastOrNull() ?: return; for (x in c) entry(x.id)?.let { it.translation = x.bt; it.status = x.bs; it.machine = x.bm }; redo.addLast(c); canUndo = undo.isNotEmpty(); canRedo = true; markDirty() }
    fun redo() { val c = redo.removeLastOrNull() ?: return; for (x in c) entry(x.id)?.let { it.translation = x.at; it.status = x.ast; it.machine = x.am }; undo.addLast(c); canUndo = true; canRedo = redo.isNotEmpty(); markDirty() }

    /** Called after bulk operations that modify entries directly (import, AI, update). */
    fun bulkChanged() { listVersion++; byIdCache = project.entries.associateBy { it.id }; numbers = numberRows(); undo.clear(); redo.clear(); canUndo = false; canRedo = false; markDirty() }

    fun move(delta: Int, rows: List<Entry>) {
        if (rows.isEmpty()) return
        val idx = rows.indexOfFirst { it.id == currentId }
        val n = if (idx < 0) 0 else (idx + delta).coerceIn(0, rows.lastIndex)
        currentId = rows[n].id
    }
}
