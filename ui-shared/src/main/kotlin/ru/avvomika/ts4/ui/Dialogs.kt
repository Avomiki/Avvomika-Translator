package ru.avvomika.ts4.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.avvomika.ts4.core.ai.*
import ru.avvomika.ts4.core.dbpf.ResourceKey
import ru.avvomika.ts4.core.formats.*
import ru.avvomika.ts4.core.io.ByteArraySource
import ru.avvomika.ts4.core.io.ChannelSource
import ru.avvomika.ts4.core.model.*
import ru.avvomika.ts4.core.report.PdfReport
import ru.avvomika.ts4.core.report.ReportScope
import ru.avvomika.ts4.core.report.Reports
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.Tokens
import ru.avvomika.ts4.core.update.PackageStrings
import ru.avvomika.ts4.core.update.UpdateCategory
import ru.avvomika.ts4.core.update.UpdateMerger
import ru.avvomika.ts4.core.update.UpdateReport
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Large dialog that fits a tablet screen and a desktop window. */
@Composable
fun BigDialog(title: String, onDismiss: () -> Unit, actions: @Composable RowScope.() -> Unit = {}, dismissible: Boolean = true, content: @Composable ColumnScope.() -> Unit) {
    Dialog(onDismiss, DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false, dismissOnBackPress = dismissible)) {
        Surface(Modifier.widthIn(max = 980.dp).fillMaxWidth(0.94f).fillMaxHeight(0.9f).imePadding(), shape = MaterialTheme.shapes.extraLarge, tonalElevation = 4.dp) {
            Column(Modifier.padding(24.dp)) {
                Text(title, style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(12.dp))
                Column(Modifier.weight(1f).fillMaxWidth()) { content() }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End), verticalAlignment = Alignment.CenterVertically) { actions() }
            }
        }
    }
}

private fun zipOf(files: List<Pair<String, ByteArray>>): ByteArray {
    val bos = ByteArrayOutputStream()
    ZipOutputStream(bos).use { z -> for ((n, b) in files) { z.putNextEntry(ZipEntry(n)); z.write(b); z.closeEntry() } }
    return bos.toByteArray()
}

private fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|]"), "_").trim().ifEmpty { "translation" }

// ============================================================== EXPORT

enum class ExportKind(val title: String, val hint: String) {
    STANDALONE("Отдельный .package с переводом", "Только русские STBL-таблицы с оригинальными ключами и Group. Оригинальный мод не меняется. Рекомендуемый вариант."),
    INTO_COPY("Копия мода с добавленным переводом", "Копия исходного .package, в которую добавлены RU-таблицы. Остальные ресурсы копируются байт-в-байт. Оригинал не изменяется."),
    TRANSLATOR_XML("XML (формат Translator)", "Можно открыть в оригинальном Translator."),
    DP_XML("XML (формат DP STBL Editor)", "InstanceID / TextString. Несколько таблиц — ZIP с одним XML на таблицу."),
    S4S_JSON("JSON (Sims 4 Studio)", "Locale + Entries. Несколько таблиц — ZIP."),
    STBL("Файлы .stbl (бинарные)", "Имена в формате S4PE (тип!группа!экземпляр). Всегда ZIP."),
    XLSX("Excel (.xlsx)", "Колонки: Файл, Таблица STBL, Ключ, Оригинал, Перевод, Статус, Примечание."),
    CSV("CSV для Excel", "UTF-8 с BOM, разделитель «;»."),
    PDF("PDF-отчёт", "Статистика, строки и найденные проблемы."),
}

@Composable
fun ExportDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    val p = s.project
    var kind by remember { mutableStateOf(ExportKind.STANDALONE) }
    var template by remember { mutableStateOf(p.fileNameTemplate) }
    var includeUntranslated by remember { mutableStateOf(true) }
    var uniqueInstance by remember { mutableStateOf(false) }
    var scope by remember { mutableStateOf(ReportScope.ALL) }
    var fileId by remember { mutableStateOf(p.files.firstOrNull()?.id ?: 0) }
    var result by remember { mutableStateOf<String?>(null) }
    val blocking = remember(s.revision) { ru.avvomika.ts4.core.validate.ProjectValidator.blocking(s.report) }
    val isPackage = kind == ExportKind.STANDALONE || kind == ExportKind.INTO_COPY
    val options = ExportOptions(includeUntranslated = includeUntranslated, uniqueInstance = uniqueInstance)
    val conflicts = remember(kind, uniqueInstance, includeUntranslated) { if (isPackage) PackageExporter.conflicts(p, options) else emptyList() }
    val previewName = remember(template) { PackageExporter.fileName(p, template) }
    val cs = rememberCoroutineScope()

    fun run() {
        if (template != p.fileNameTemplate) { p.fileNameTemplate = template; s.markDirty() }
        s.saveNow()
        val base = safeName(PackageExporter.fileName(p, template).removeSuffix(".package"))
        val lang = Languages.byCode(p.targetLanguage)?.locale ?: "RU"
        cs.launch {
            try {
                val msg: String? = when (kind) {
                    ExportKind.STANDALONE -> {
                        var r: ExportResult? = null
                        val loc = app.platform.saveFile("$base.package", "application/octet-stream") { out -> r = PackageExporter.writeStandalone(p, out, options) }
                        loc?.let { describe(it, r!!) }
                    }
                    ExportKind.INTO_COPY -> {
                        val f = p.file(fileId) ?: error("Файл не выбран")
                        val orig = File(f.location)
                        if (!orig.exists()) error("Копия оригинала не найдена (${f.name}). Добавьте мод в проект заново.")
                        var r: ExportResult? = null
                        val loc = app.platform.saveFile(f.name.substringBeforeLast('.') + "_$lang.package", "application/octet-stream") { out ->
                            ChannelSource.open(orig).use { src -> r = PackageExporter.writeIntoCopy(p, f, src, out) }
                        }
                        loc?.let { describe(it, r!!) }
                    }
                    else -> {
                        val (name, mime, bytes) = withContext(Dispatchers.Default) { buildFile(app, p, s, kind, base, scope, options) }
                        app.platform.saveFile(name, mime) { it.write(bytes) }?.let { "Сохранено: $it" }
                    }
                }
                if (msg != null) result = msg
            } catch (e: Exception) { result = "Ошибка экспорта: ${e.message}" }
        }
    }

    BigDialog("Экспорт перевода", onDismiss, actions = {
        TextButton(onDismiss) { Text("Закрыть") }
        Button(::run, enabled = !(isPackage && blocking.isNotEmpty())) { Text("Экспортировать") }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            for (k in ExportKind.values()) Row(verticalAlignment = Alignment.CenterVertically) {
                RadioButton(kind == k, { kind = k })
                Column(Modifier.padding(vertical = 4.dp)) { Text(k.title, style = MaterialTheme.typography.titleSmall); Text(k.hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp))
            if (isPackage && blocking.isNotEmpty()) {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)) {
                    Column(Modifier.padding(12.dp)) {
                        Text("Финальный экспорт заблокирован: критических ошибок — ${blocking.size}.", fontWeight = FontWeight.Bold)
                        Text("Нарушены переменные, гендерные конструкции или теги — такой перевод может сломать текст в игре. Остальные форматы (XML, Excel, PDF) доступны.", style = MaterialTheme.typography.bodySmall)
                        TextButton({ s.filter = RowFilter.ERRORS; s.currentId = blocking.first(); onDismiss() }) { Text("Показать строки с ошибками") }
                    }
                }
                Spacer(Modifier.height(8.dp))
            }
            when (kind) {
                ExportKind.STANDALONE -> {
                    OutlinedTextField(template, { template = it }, Modifier.fillMaxWidth(), label = { Text("Шаблон имени файла") }, singleLine = true,
                        supportingText = { Text("{name} — имя проекта, {lang} — RU, {locale} — RU_RU, {version} — версия мода. Итог: $previewName") })
                    Text("Префикс «!» лишь сортирует файл в начало списка; он НЕ гарантирует приоритет загрузки игрой. При конфликте с другим переводом проверьте результат в игре.",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    LabeledSwitch("Включать непереведённые строки (с оригинальным текстом)", includeUntranslated, { includeUntranslated = it }, "Иначе в таблице будут только переведённые строки — отсутствующие покажутся в игре как пустые/ключи.")
                    LabeledSwitch("Новый Instance ID (если в моде уже есть RU-таблица)", uniqueInstance, { uniqueInstance = it }, "По умолчанию сохраняются оригинальные идентификаторы. Новый ID нужен, только чтобы не заменять уже встроенный перевод автора.")
                }
                ExportKind.INTO_COPY -> if (p.files.size > 1) Dropdown("Файл мода", p.files.map { it.id }, fileId, { id -> p.file(id)?.name ?: "" }, { fileId = it })
                ExportKind.XLSX, ExportKind.CSV, ExportKind.PDF -> Dropdown("Какие строки", ReportScope.values().toList(), scope, { it.title }, { scope = it })
                else -> {}
            }
            if (conflicts.isNotEmpty()) {
                Spacer(Modifier.height(8.dp))
                Text("Проверка конфликтов", style = MaterialTheme.typography.titleSmall)
                for (c in conflicts) Row(Modifier.padding(vertical = 2.dp)) {
                    Icon(if (c.severity == Conflict.Severity.INFO) Icons.Default.Info else Icons.Default.Warning, null, Modifier.size(18.dp), tint = if (c.severity == Conflict.Severity.ERROR) MaterialTheme.colorScheme.error else LocalExtra.current.warning)
                    Spacer(Modifier.width(6.dp)); Text(c.message, style = MaterialTheme.typography.bodySmall)
                }
            }
            result?.let { Spacer(Modifier.height(12.dp)); Card { Text(it, Modifier.padding(12.dp)) } }
        }
    }
}

private fun describe(loc: String, r: ExportResult) =
    "Сохранено: $loc\nТаблиц: ${r.tables}, строк: ${r.strings}, размер: ${r.bytes / 1024} КБ.\n" +
        (if (r.verification.isEmpty()) "Контрольное чтение файла: все таблицы совпадают с проектом." else "ПРОВЕРКА НЕ ПРОЙДЕНА:\n" + r.verification.joinToString("\n"))

private fun buildFile(app: AppState, p: Project, s: EditorSession, kind: ExportKind, base: String, scope: ReportScope, options: ExportOptions): Triple<String, String, ByteArray> {
    val byTable = p.entries.groupBy { it.tableId }
    fun tableName(t: ProjectTable, ext: String) = ResourceKey(ResourceKey.STBL_TYPE, t.group, t.targetInstance(p.targetLanguage)).s4peName + ext
    return when (kind) {
        ExportKind.TRANSLATOR_XML -> Triple("$base.xml", "application/xml", XmlFormats.writeTranslator(p, p.entries))
        ExportKind.DP_XML -> if (byTable.size == 1) Triple("$base.xml", "application/xml", XmlFormats.writeDp(p.entries))
            else Triple("${base}_DP.zip", "application/zip", zipOf(byTable.map { (tid, es) -> tableName(p.table(tid)!!, ".xml") to XmlFormats.writeDp(es) }))
        ExportKind.S4S_JSON -> if (byTable.size == 1) Triple("$base.json", "application/json", S4sJson.write(p.entries, p.targetLanguage))
            else Triple("${base}_json.zip", "application/zip", zipOf(byTable.map { (tid, es) -> tableName(p.table(tid)!!, ".json") to S4sJson.write(es, p.targetLanguage) }))
        ExportKind.STBL -> Triple("${base}_stbl.zip", "application/zip", zipOf(PackageExporter.buildTables(p, options).map { (k, t) -> k.s4peName + ".stbl" to t.encode() }))
        ExportKind.XLSX -> Triple("$base.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", Reports.xlsx(p, scope))
        ExportKind.CSV -> Triple("$base.csv", "text/csv", Reports.csv(p, scope))
        ExportKind.PDF -> { val c = app.platform.newPdfCanvas(); PdfReport.render(c, p, scope); Triple("${base}_report.pdf", "application/pdf", c.finish()) }
        else -> error("unsupported")
    }
}

// ============================================================== IMPORT TRANSLATION

/** Reads any supported translation file into a flat list of strings. */
fun readTranslationFile(name: String, bytes: ByteArray, targetLanguage: Int): List<ImportedString> {
    val ext = name.substringAfterLast('.', "").lowercase()
    return when (ext) {
        "package" -> {
            val src = ByteArraySource(bytes)
            val langs = PackageStrings.languages(src)
            val lang = if (targetLanguage in langs) targetLanguage else langs.firstOrNull { it != 0 } ?: throw IllegalArgumentException("$name: нет строковых таблиц")
            PackageStrings.read(src, lang)
        }
        "xml" -> XmlFormats.read(bytes, name)
        "json" -> S4sJson.read(bytes, name)
        "stbl", "binary" -> StblFile.read(bytes, name)
        "csv", "txt" -> Csv.toImported(Csv.parse(bytes.toString(Charsets.UTF_8)))
        "xlsx" -> Csv.toImported(Xlsx.read(bytes))
        "dct" -> TranslatorDct.read(bytes).map { ImportedString(null, null, it.key, it.source, it.translation, it.comment) }
        "zip" -> ZipImport.extract(bytes.inputStream()).files.flatMap { f -> runCatching { readTranslationFile(f.name, f.bytes, targetLanguage) }.getOrDefault(emptyList()) }
        else -> throw IllegalArgumentException("$name: неизвестный формат")
    }
}

@Composable
fun ImportTranslationDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    var items by remember { mutableStateOf<List<ImportedString>?>(null) }
    var names by remember { mutableStateOf("") }
    var overwrite by remember { mutableStateOf(false) }
    var markAs by remember { mutableStateOf(EntryStatus.TRANSLATED) }
    var toTm by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<String?>(null) }
    val cs = rememberCoroutineScope()
    BigDialog("Импорт готового перевода", onDismiss, actions = {
        TextButton(onDismiss) { Text("Закрыть") }
        Button({
            val list = items ?: return@Button
            val r = synchronized(s.project) { TranslationApplier.apply(s.project, list, overwrite, markAs, "import") }
            s.bulkChanged()
            if (toTm) app.addToTm(s.project.entries.filter { it.isTranslated && it.translation.isNotEmpty() && it.history.lastOrNull()?.origin == "import" }, s.project)
            result = "Применено: ${r.applied}. Пропущено проверенных: ${r.skippedApproved}. Не найдено ключей: ${r.notFound}." +
                if (r.sourceMismatch > 0) " Оригинал отличается у ${r.sourceMismatch} строк — они помечены «Требует вычитки»." else ""
            items = null
        }, enabled = items != null) { Text("Применить") }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text("Поддерживаются: .package с русскими таблицами, XML (Translator и DP STBL Editor), JSON (S4S), .stbl, CSV, XLSX, словарь .dct, ZIP с любым из них. Строки сопоставляются по ключу (и экземпляру таблицы, если он известен).", style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            OutlinedButton({ cs.launch {
                val files = app.platform.pickFiles(FileKind.TRANSLATIONS, true)
                if (files.isEmpty()) return@launch
                try {
                    val all = withContext(Dispatchers.IO) { files.flatMap { f -> readTranslationFile(f.name, f.open().use { it.readBytes() }, s.project.targetLanguage) } }
                    items = all; names = files.joinToString { it.name }; result = null
                } catch (e: Exception) { result = "Не удалось прочитать: ${e.message}" }
            } }) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Выбрать файлы") }
            items?.let { l ->
                Spacer(Modifier.height(8.dp))
                Text("$names: строк в файле — ${l.size}, с переводом — ${l.count { it.translation.isNotEmpty() }}")
                Dropdown("Статус импортированных строк", listOf(EntryStatus.TRANSLATED, EntryStatus.REVIEW, EntryStatus.APPROVED), markAs, ::statusTitle, { markAs = it })
                LabeledSwitch("Заменять проверенные строки", overwrite, { overwrite = it }, "По умолчанию строки со статусом «Проверено» не перезаписываются.")
                LabeledSwitch("Добавить в память переводов", toTm, { toTm = it })
            }
            result?.let { Spacer(Modifier.height(12.dp)); Card { Text(it, Modifier.padding(12.dp)) } }
        }
    }
}

// ============================================================== UPDATE MOD

@Composable
fun UpdateReportView(r: UpdateReport, modifier: Modifier = Modifier) {
    var cat by remember { mutableStateOf<UpdateCategory?>(null) }
    Column(modifier) {
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.horizontalScrollCompat()) {
            for (c in UpdateCategory.values()) FilterChip(cat == c, { cat = if (cat == c) null else c }, { Text("${c.title}: ${r.count(c)}") })
        }
        val list = remember(cat) { (cat?.let { r.of(it) } ?: r.items.filter { it.category != UpdateCategory.UNCHANGED }).take(2000) }
        LazyColumn(Modifier.weight(1f)) {
            items(list) { i ->
                Column(Modifier.padding(vertical = 6.dp)) {
                    Text("${i.keyHex} · ${i.category.title}", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                    i.oldSource?.let { Text("Было: $it", style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    i.newSource?.let { Text("Стало: $it", style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis) }
                    i.translation?.let { Text("Перевод: $it", style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.secondary) }
                }
                HorizontalDivider()
            }
        }
    }
}

@Composable
private fun Modifier.horizontalScrollCompat(): Modifier = this.then(Modifier.horizontalScroll(rememberScrollState()))

@Composable
fun UpdateModDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    val p = s.project
    var fileId by remember { mutableStateOf(p.files.firstOrNull()?.id ?: 0) }
    var report by remember { mutableStateOf<UpdateReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val cs = rememberCoroutineScope()
    BigDialog("Обновление перевода под новую версию мода", onDismiss, actions = {
        if (report != null) TextButton({ s.filter = RowFilter.CHANGED; onDismiss() }) { Text("Показать изменённые строки") }
        TextButton(onDismiss) { Text("Закрыть") }
    }) {
        if (report == null) {
            Text("Выберите новую версию мода. Перевод будет перенесён автоматически:\n• неизменённые строки сохраняют перевод и статус;\n• изменённые разработчиком — перевод сохраняется как черновик со статусом «Требует вычитки», старый оригинал показывается рядом;\n• новые строки — пустые (или из памяти переводов при совпадении текста);\n• удалённые строки попадают в отчёт.\nПеред обновлением создаётся резервная копия проекта.")
            Spacer(Modifier.height(8.dp))
            if (p.files.size > 1) Dropdown("Какой файл обновить", p.files.map { it.id }, fileId, { id -> p.file(id)?.name ?: "" }, { fileId = it })
            Button({ cs.launch {
                val f = app.platform.pickFiles(FileKind.MODS, false).firstOrNull() ?: return@launch
                try {
                    val r = withContext(Dispatchers.IO) {
                        s.saveNow(); app.store.makeBackup(p.id)
                        val stored = app.copyOriginal(p, f)
                        ChannelSource.open(stored).use { src ->
                            val imp = PackageImporter.importPackage(src, f.name, stored.path, fileId, p.nextTableId(), p.nextEntryId(), p.sourceLanguage, p.targetLanguage)
                            if (imp.tables.isEmpty()) error("В новой версии нет строковых таблиц")
                            synchronized(p) { UpdateMerger.update(p, fileId, imp) }
                        }
                    }
                    if (app.settings.autoFillFromTm) app.fillFromTm(p)
                    s.bulkChanged(); s.saveNow(); report = r
                } catch (e: Exception) { error = e.message }
            } }) { Text("Выбрать новую версию (.package)") }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } else UpdateReportView(report!!, Modifier.fillMaxSize())
    }
}

@Composable
fun CompareVersionsDialog(app: AppState, onDismiss: () -> Unit) {
    var old by remember { mutableStateOf<PickedFile?>(null) }
    var new by remember { mutableStateOf<PickedFile?>(null) }
    var report by remember { mutableStateOf<UpdateReport?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val cs = rememberCoroutineScope()
    BigDialog("Сравнение двух версий мода", onDismiss, actions = {
        report?.let { r -> TextButton({ cs.launch {
            val rows = listOf(listOf("Категория", "Ключ", "Было", "Стало")) + r.items.filter { it.category != UpdateCategory.UNCHANGED }.map { listOf(it.category.title, it.keyHex, it.oldSource ?: "", it.newSource ?: "") }
            app.platform.saveFile("compare.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") { it.write(Xlsx.write("Сравнение", rows, listOf(28, 14, 60, 60))) }?.let { app.toast("Сохранено: $it") }
        } }) { Text("Экспорт в Excel") } }
        TextButton(onDismiss) { Text("Закрыть") }
    }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton({ cs.launch { app.platform.pickFiles(FileKind.MODS, false).firstOrNull()?.let { old = it; report = null } } }) { Text(old?.name ?: "Старая версия…", maxLines = 1) }
            Text("→")
            OutlinedButton({ cs.launch { app.platform.pickFiles(FileKind.MODS, false).firstOrNull()?.let { new = it; report = null } } }) { Text(new?.name ?: "Новая версия…", maxLines = 1) }
            Button({ cs.launch {
                try {
                    report = withContext(Dispatchers.IO) {
                        val a = app.tempCopy(old!!); val b = app.tempCopy(new!!)
                        try {
                            val ia = ChannelSource.open(a).use { PackageImporter.importPackage(it, old!!.name, "", 1, 1, 1, app.settings.sourceLanguage, app.settings.targetLanguage) }
                            val ib = ChannelSource.open(b).use { PackageImporter.importPackage(it, new!!.name, "", 1, 1, 1, app.settings.sourceLanguage, app.settings.targetLanguage) }
                            UpdateMerger.compare(ia, ib)
                        } finally { a.delete(); b.delete() }
                    }; error = null
                } catch (e: Exception) { error = e.message }
            } }, enabled = old != null && new != null) { Text("Сравнить") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        report?.let { UpdateReportView(it, Modifier.fillMaxSize()) }
    }
}

// ============================================================== FIND / REPLACE

@Composable
fun FindReplaceDialog(app: AppState, s: EditorSession, visibleRows: List<Entry>, onDismiss: () -> Unit) {
    var find by remember { mutableStateOf(s.query) }
    var repl by remember { mutableStateOf("") }
    var regex by remember { mutableStateOf(false) }
    var caseSens by remember { mutableStateOf(false) }
    var wholeWord by remember { mutableStateOf(false) }
    var onlyVisible by remember { mutableStateOf(false) }
    var includeApproved by remember { mutableStateOf(false) }
    val pattern: Regex? = remember(find, regex, caseSens, wholeWord) {
        if (find.isEmpty()) null else runCatching {
            val core = if (regex) find else Regex.escape(find)
            Regex(if (wholeWord) "(?<![\\p{L}\\d])(?:$core)(?![\\p{L}\\d])" else core, if (caseSens) emptySet() else setOf(RegexOption.IGNORE_CASE))
        }.getOrNull()
    }
    data class Change(val e: Entry, val before: String, val after: String, val breaksTokens: Boolean)
    val changes = remember(pattern, repl, onlyVisible, includeApproved, s.revision) {
        val p = pattern ?: return@remember emptyList<Change>()
        (if (onlyVisible) visibleRows else s.project.entries).asSequence()
            .filter { it.translation.isNotEmpty() && (includeApproved || it.status != EntryStatus.APPROVED) }
            .mapNotNull { e ->
                if (!p.containsMatchIn(e.translation)) return@mapNotNull null
                val after = runCatching { if (regex) p.replace(e.translation, repl) else p.replace(e.translation, Regex.escapeReplacement(repl)) }.getOrNull() ?: return@mapNotNull null
                if (after == e.translation) null else Change(e, e.translation, after, Tokens.scan(after).map { it.text }.sorted() != Tokens.scan(e.translation).map { it.text }.sorted())
            }.toList()
    }
    BigDialog("Найти и заменить в переводе", onDismiss, actions = {
        Text("Будет изменено строк: ${changes.count { !it.breaksTokens }}" + if (changes.any { it.breaksTokens }) " (пропущено ${changes.count { it.breaksTokens }} — замена задевает переменные/теги)" else "", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
        TextButton(onDismiss) { Text("Закрыть") }
        Button({
            val ok = changes.filter { !it.breaksTokens }.associate { it.e.id to it.after }
            s.edit(ok.keys, "replace") { e -> EntryEditor.setTranslation(e, ok.getValue(e.id), if (e.status == EntryStatus.APPROVED) EntryStatus.REVIEW else e.status, "replace") }
            app.toast("Заменено в ${ok.size} строках (Ctrl+Z — отменить)"); onDismiss()
        }, enabled = changes.any { !it.breaksTokens }) { Text("Заменить всё") }
    }) {
        OutlinedTextField(find, { find = it }, Modifier.fillMaxWidth(), label = { Text("Найти") }, singleLine = true, isError = find.isNotEmpty() && pattern == null)
        OutlinedTextField(repl, { repl = it }, Modifier.fillMaxWidth(), label = { Text("Заменить на") }, singleLine = true)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), modifier = Modifier.horizontalScrollCompat()) {
            FilterChip(caseSens, { caseSens = !caseSens }, { Text("Учитывать регистр") })
            FilterChip(wholeWord, { wholeWord = !wholeWord }, { Text("Слово целиком") })
            FilterChip(regex, { regex = !regex }, { Text("Регулярное выражение") })
            FilterChip(onlyVisible, { onlyVisible = !onlyVisible }, { Text("Только отфильтрованные") })
            FilterChip(includeApproved, { includeApproved = !includeApproved }, { Text("Включая проверенные") })
        }
        Text("Предпросмотр", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
        val ex = LocalExtra.current
        LazyColumn(Modifier.weight(1f)) {
            items(changes.take(500)) { c ->
                Column(Modifier.padding(vertical = 4.dp)) {
                    Text(c.e.keyHex + if (c.breaksTokens) " — пропущено: изменились переменные/теги" else "", style = MaterialTheme.typography.labelSmall, color = if (c.breaksTokens) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(highlight(c.before, ex), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(highlight(c.after, ex), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                }
                HorizontalDivider()
            }
        }
    }
}

// ============================================================== AI

enum class AiScope(val title: String) { GIVEN("Выбранные строки"), UNTRANSLATED_VISIBLE("Непереведённые в текущем фильтре"), UNTRANSLATED_ALL("Все непереведённые"), MACHINE("Машинные (на повторную проверку)"), TRANSLATED_ALL("Все переведённые (для проверки)") }

@Composable
fun AiDialog(app: AppState, s: EditorSession, given: List<Int>?, visibleRows: List<Entry>, onDismiss: () -> Unit) {
    val ai = app.settings.ai
    var profileId by remember { mutableStateOf(ai.active?.id) }
    val profile = ai.profiles.firstOrNull { it.id == profileId }
    var mode by remember { mutableStateOf(AiMode.TRANSLATE) }
    var scope by remember { mutableStateOf(if (given != null) AiScope.GIVEN else AiScope.UNTRANSLATED_VISIBLE) }
    var overwrite by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<JobProgress?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var result by remember { mutableStateOf<JobResult?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val handled = remember { mutableStateListOf<Int>() }
    val entries = remember(scope, mode, s.revision) {
        when (scope) {
            AiScope.GIVEN -> given.orEmpty().mapNotNull { s.entry(it) }
            AiScope.UNTRANSLATED_VISIBLE -> visibleRows.filter { !it.isTranslated && it.source.isNotEmpty() }
            AiScope.UNTRANSLATED_ALL -> s.project.entries.filter { !it.isTranslated && it.source.isNotEmpty() }
            AiScope.MACHINE -> s.project.entries.filter { it.machine }
            AiScope.TRANSLATED_ALL -> s.project.entries.filter { it.isTranslated && it.translation.isNotEmpty() }
        }.filter { mode != AiMode.TRANSLATE || overwrite || it.status != EntryStatus.APPROVED }
            .filter { mode == AiMode.TRANSLATE || it.translation.isNotEmpty() }
    }
    val estimate = remember(entries, profile, mode) { profile?.let { AiJob.estimate(entries, it, ai.systemPrompt, mode) } }
    val cs = rememberCoroutineScope()
    val running = job?.isActive == true

    fun start() {
        val pr = profile ?: return
        val key = app.platform.secrets.get("ai.${pr.id}") ?: ""
        if (pr.provider.needsKey && key.isBlank()) { error = "Для профиля «${pr.name}» не задан ключ API. Укажите его в Настройках → ИИ."; return }
        error = null; result = null; handled.clear()
        val list = entries.toList()
        job = cs.launch {
            try {
                val tr = Translators.create(pr, key, ai.systemPrompt)
                val r = withContext(Dispatchers.IO) {
                    AiJob(tr, pr, ai.spendLimitUsd, app.tm, app.glossary).run(s.project, list, mode, overwrite,
                        onProgress = { p -> progress = p },
                        onBatch = { app.scope.launch { s.markDirty() } })
                }
                result = r
                s.bulkChanged(); s.saveNow()
                app.updateSettings { it.copy(ai = it.ai.copy(spentTotalUsd = it.ai.spentTotalUsd + r.spentUsd)) }
            } catch (e: kotlinx.coroutines.CancellationException) {
                s.bulkChanged(); s.saveNow(); error = "Остановлено. Уже переведённые строки сохранены."
            } catch (e: Exception) { s.bulkChanged(); s.saveNow(); error = "Ошибка: ${e.message}. Готовые результаты сохранены." }
        }
    }

    BigDialog("ИИ и машинный перевод", { if (!running) onDismiss() }, dismissible = !running, actions = {
        if (running) OutlinedButton({ job?.cancel() }) { Text("Остановить") }
        else {
            TextButton(onDismiss) { Text("Закрыть") }
            Button(::start, enabled = profile != null && entries.isNotEmpty()) { Text(if (mode == AiMode.TRANSLATE) "Перевести ${entries.size}" else "Проверить ${entries.size}") }
        }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            if (ai.profiles.isEmpty()) {
                Text("Нет настроенных подключений. Добавьте профиль в Настройках → ИИ (Claude, OpenAI, Gemini, DeepL, Google, MyMemory или совместимый API). Приложение полностью работает и без ИИ.")
                TextButton({ onDismiss(); app.screen = Screen.SETTINGS }) { Text("Открыть настройки") }
                return@Column
            }
            Dropdown("Подключение", ai.profiles.map { it.id }, profileId ?: "", { id -> ai.profiles.firstOrNull { it.id == id }?.let { "${it.name} (${it.provider.title}${if (it.model.isNotBlank()) ", " + it.model else ""})" } ?: "" }, { profileId = it })
            Dropdown("Режим", AiMode.values().toList(), mode, { when (it) {
                AiMode.TRANSLATE -> "Перевод"
                AiMode.REVIEW -> "Проверка готового перевода (ошибки, пропуски)"
                AiMode.NATURALNESS -> "Проверка естественности русского"
                AiMode.TERMINOLOGY -> "Проверка терминологии и единообразия"
            } }, { mode = it })
            if (profile != null && !profile.provider.isLlm && mode != AiMode.TRANSLATE) Text("Проверка доступна только для языковых моделей (Claude, OpenAI, Gemini, совместимый API).", color = MaterialTheme.colorScheme.error)
            Dropdown("Какие строки", AiScope.values().filter { it != AiScope.GIVEN || given != null }, scope, { if (it == AiScope.GIVEN) "${it.title} (${given?.size ?: 0})" else it.title }, { scope = it })
            if (mode == AiMode.TRANSLATE) LabeledSwitch("Перезаписывать проверенные строки", overwrite, { overwrite = it }, "Выключено: строки со статусом «Проверено» никогда не изменяются.")
            estimate?.let { e ->
                Text("Строк: ${e.strings}, запросов: ${e.requests}, ~${e.inputTokens} входных и ~${e.outputTokens} выходных токенов. " +
                    (e.usd?.let { "Оценка стоимости: ~$" + "%.3f".format(it) + " (по ценам из профиля)." } ?: "Цены в профиле не указаны — стоимость не оценивается."),
                    style = MaterialTheme.typography.bodySmall)
                if (ai.spendLimitUsd > 0) Text("Лимит на одно задание: $" + "%.2f".format(ai.spendLimitUsd) + ". Всего потрачено по оценке: $" + "%.2f".format(ai.spentTotalUsd), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text("Результаты получают статус «Требует вычитки» и пометку «машинный перевод». Переменные, гендерные конструкции и теги проверяются после ответа: строки с нарушениями помечаются ошибкой (финальный экспорт .package блокируется до исправления), а уже существующий ручной перевод в таком случае не затирается — ответ ИИ показывается как предложение.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            progress?.let { p ->
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator({ if (p.total == 0) 0f else p.done.toFloat() / p.total }, Modifier.fillMaxWidth())
                Text("${p.done} / ${p.total} · потрачено ~$" + "%.3f".format(p.spentUsd) + " · ${p.message}", style = MaterialTheme.typography.bodySmall)
            }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            result?.let { r ->
                Card(Modifier.padding(top = 8.dp)) { Text("Готово. Применено: ${r.applied}. Отклонено проверкой: ${r.invalid}. Ошибок: ${r.failed}. Потрачено ~$" + "%.3f".format(r.spentUsd) + "." + (r.stoppedReason?.let { " Остановлено: $it" } ?: ""), Modifier.padding(12.dp)) }
                if (r.suggestions.isNotEmpty()) {
                    Text("Предложения ИИ (${r.suggestions.size})", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp))
                    val ex = LocalExtra.current
                    for ((id, sug) in r.suggestions) {
                        if (id in handled) continue
                        val e = s.entry(id) ?: continue
                        OutlinedCard(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                            Column(Modifier.padding(10.dp)) {
                                Text(e.keyHex, style = MaterialTheme.typography.labelSmall)
                                Text(highlight(e.source, ex), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                Text(highlight(e.translation, ex), style = MaterialTheme.typography.bodyMedium)
                                if (sug.text.isNotBlank() && sug.text != e.translation) Text(highlight(sug.text, ex), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary)
                                if (sug.comment.isNotBlank()) Text(sug.comment, style = MaterialTheme.typography.bodySmall, color = LocalExtra.current.warning)
                                Row {
                                    if (sug.text.isNotBlank() && sug.text != e.translation) TextButton({ s.edit(listOf(id), "ai") { x -> EntryEditor.setTranslation(x, sug.text, EntryStatus.REVIEW, "ai", machine = true) }; handled += id }) { Text("Принять") }
                                    TextButton({ s.currentId = id; handled += id }) { Text("Открыть строку") }
                                    TextButton({ handled += id }) { Text("Пропустить") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

// ============================================================== DIAGNOSTICS, BACKUPS, PROJECT

@Composable
fun DiagnosticsDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    var findings by remember { mutableStateOf<List<Pair<String, List<Diagnostics.Finding>>>?>(null) }
    LaunchedEffect(Unit) {
        findings = withContext(Dispatchers.IO) {
            s.project.files.map { f ->
                f.name to runCatching { ChannelSource.open(File(f.location)).use { Diagnostics.scan(it) } }.getOrElse { listOf(Diagnostics.Finding("Файл недоступен", listOf(it.message ?: ""))) }
            }
        }
    }
    BigDialog("Диагностика: текст вне STBL", onDismiss, actions = { TextButton(onDismiss) { Text("Закрыть") } }) {
        Text("Часть текста в модах может находиться не в строковых таблицах: в скриптах .ts4script, XML-тюнинге с «зашитым» текстом, интерфейсе (Gfx). Такой текст нельзя перевести через STBL — его меняет только автор мода.", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        val f = findings
        if (f == null) CircularProgressIndicator() else LazyColumn(Modifier.weight(1f)) {
            for ((name, list) in f) {
                item { Text(name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 8.dp)) }
                if (list.isEmpty()) item { Text("Ничего подозрительного не найдено.", style = MaterialTheme.typography.bodySmall) }
                items(list) { d -> Column(Modifier.padding(vertical = 4.dp)) { Text("• " + d.title, fontWeight = FontWeight.Medium); d.details.take(30).forEach { Text("   $it", style = MaterialTheme.typography.bodySmall) } } }
            }
        }
    }
}

@Composable
fun BackupsDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    var list by remember { mutableStateOf(app.store.backups(s.project.id)) }
    var confirm by remember { mutableStateOf<File?>(null) }
    BigDialog("Резервные копии проекта", onDismiss, actions = {
        TextButton({ s.saveNow(); app.store.makeBackup(s.project.id); list = app.store.backups(s.project.id); app.toast("Резервная копия создана") }) { Text("Создать сейчас") }
        TextButton(onDismiss) { Text("Закрыть") }
    }) {
        Text("Копии создаются автоматически при открытии/закрытии проекта, перед обновлением мода и каждые 40 автосохранений. Хранятся последние 15.", style = MaterialTheme.typography.bodySmall)
        LazyColumn(Modifier.weight(1f)) {
            items(list) { f ->
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(vertical = 4.dp)) {
                    Text(java.text.SimpleDateFormat("dd.MM.yyyy HH:mm:ss").format(java.util.Date(f.lastModified())) + "  ·  ${f.length() / 1024} КБ", Modifier.weight(1f))
                    TextButton({ confirm = f }) { Text("Восстановить") }
                }
            }
        }
    }
    confirm?.let { f ->
        AlertDialog({ confirm = null }, title = { Text("Восстановить копию?") }, text = { Text("Текущее состояние будет сохранено отдельной резервной копией, затем проект заменится выбранной версией.") },
            confirmButton = { TextButton({
                s.saveNow(); app.store.makeBackup(s.project.id)
                val p = app.store.restoreBackup(s.project.id, f)
                confirm = null; onDismiss(); app.replaceSession(p); app.toast("Проект восстановлен")
            }) { Text("Восстановить") } },
            dismissButton = { TextButton({ confirm = null }) { Text("Отмена") } })
    }
}

@Composable
fun ProjectSettingsDialog(app: AppState, s: EditorSession, onDismiss: () -> Unit) {
    val p = s.project
    var name by remember { mutableStateOf(p.name) }
    var author by remember { mutableStateOf(p.author) }
    var ver by remember { mutableStateOf(p.modVersion) }
    var folder by remember { mutableStateOf(p.folder) }
    var notes by remember { mutableStateOf(p.notes) }
    var template by remember { mutableStateOf(p.fileNameTemplate) }
    var target by remember { mutableStateOf(p.targetLanguage) }
    BigDialog("Параметры проекта", onDismiss, actions = {
        TextButton(onDismiss) { Text("Отмена") }
        Button({
            p.name = name.ifBlank { p.name }; p.author = author; p.modVersion = ver; p.folder = folder; p.notes = notes; p.fileNameTemplate = template
            p.targetLanguage = target
            s.markDirty(); s.saveNow(); app.refreshLibrary(); onDismiss()
        }) { Text("Сохранить") }
    }) {
        Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Название") }, singleLine = true)
            OutlinedTextField(author, { author = it }, Modifier.fillMaxWidth(), label = { Text("Автор мода") }, singleLine = true)
            OutlinedTextField(ver, { ver = it }, Modifier.fillMaxWidth(), label = { Text("Версия мода") }, singleLine = true)
            OutlinedTextField(folder, { folder = it }, Modifier.fillMaxWidth(), label = { Text("Папка в библиотеке") }, singleLine = true)
            OutlinedTextField(template, { template = it }, Modifier.fillMaxWidth(), label = { Text("Шаблон имени файла перевода") }, singleLine = true)
            Dropdown("Язык перевода", Languages.all.map { it.code }, target, { c -> Languages.byCode(c)?.let { "${it.nameRu} (${it.locale}, 0x%02X)".format(it.code) } ?: "" }, { target = it })
            Text("Язык оригинала определяется при открытии мода: " + (Languages.byCode(p.sourceLanguage)?.nameRu ?: "?"), style = MaterialTheme.typography.bodySmall)
            OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Заметки") }, minLines = 3)
            Text("Файлы проекта", style = MaterialTheme.typography.titleSmall)
            for (f in p.files) Text("• ${f.name} — ${f.size / 1024} КБ, ресурсов ${f.resourceCount}, языки: ${f.languages.joinToString { Languages.byCode(it)?.locale ?: "%02X".format(it) }}", style = MaterialTheme.typography.bodySmall)
        }
    }
}
