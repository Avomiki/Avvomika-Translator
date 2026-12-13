package ru.avvomika.ts4.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import ru.avvomika.ts4.core.formats.Csv
import ru.avvomika.ts4.core.formats.TranslatorDct
import ru.avvomika.ts4.core.formats.XmlFormats
import ru.avvomika.ts4.core.formats.Xlsx
import ru.avvomika.ts4.core.formats.ZipImport
import ru.avvomika.ts4.core.io.ByteArraySource
import ru.avvomika.ts4.core.stbl.Languages
import ru.avvomika.ts4.core.tm.GlossaryTerm
import ru.avvomika.ts4.core.tm.TmEntry
import ru.avvomika.ts4.core.tm.TmKind
import ru.avvomika.ts4.core.tm.TranslationMemory

private fun kindTitle(k: TmKind) = when (k) {
    TmKind.PERSONAL -> "Личный"; TmKind.MOD -> "Из проектов"; TmKind.COMMON -> "Общий"; TmKind.OFFICIAL -> "Официальный (игра)"; TmKind.IMPORTED -> "Импорт"
}

/** Reads dictionary files into TM entries. Every format keeps source + translation pairs only. */
fun readDictionary(name: String, bytes: ByteArray, sourceLang: Int, targetLang: Int, kind: TmKind): List<TmEntry> {
    val now = System.currentTimeMillis()
    val label = name.substringBeforeLast('.')
    fun pair(src: String?, dst: String, key: Int? = null) = if (src.isNullOrBlank() || dst.isBlank() || src == dst) null else TmEntry(src, dst, kind, label, "", "", key, targetLang, now)
    return when (name.substringAfterLast('.').lowercase()) {
        "dct" -> TranslatorDct.read(bytes).mapNotNull { pair(it.source, it.translation, it.key) }
        "xml" -> XmlFormats.read(bytes, name).mapNotNull { pair(it.source, it.translation, it.key) }
        "package" -> TranslationMemory.fromPackagePair(ByteArraySource(bytes), null, sourceLang, targetLang, label).map { it.copy(kind = kind) }
        "csv", "xlsx" -> {
            val rows = if (name.endsWith("xlsx", true)) Xlsx.read(bytes) else Csv.parse(bytes.toString(Charsets.UTF_8))
            val h = rows.firstOrNull()?.map { it.trim().lowercase() } ?: return emptyList()
            val s = h.indexOfFirst { it in setOf("оригинал", "source", "original", "english") }
            val t = h.indexOfFirst { it in setOf("перевод", "translation", "dest", "russian") }
            if (s < 0 || t < 0) throw IllegalArgumentException("$name: нужны столбцы «Оригинал» и «Перевод»")
            rows.drop(1).mapNotNull { r -> pair(r.getOrNull(s)?.let(ru.avvomika.ts4.core.model.TextUtil::editorToStbl), ru.avvomika.ts4.core.model.TextUtil.editorToStbl(r.getOrNull(t) ?: "")) }
        }
        "zip" -> ZipImport.extract(bytes.inputStream()).files.flatMap { f -> runCatching { readDictionary(f.name, f.bytes, sourceLang, targetLang, kind) }.getOrDefault(emptyList()) }
        else -> throw IllegalArgumentException("$name: неподдерживаемый формат словаря")
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DictionariesScreen(app: AppState) {
    var tab by remember { mutableIntStateOf(0) }
    Scaffold(topBar = {
        TopAppBar(title = { Text("Словари и память переводов") }, navigationIcon = { TipIconButton("Назад", { app.screen = if (app.session != null) Screen.EDITOR else Screen.LIBRARY }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Назад") } })
    }) { pad ->
        Column(Modifier.padding(pad).fillMaxSize()) {
            PrimaryTabRow(tab) {
                Tab(tab == 0, { tab = 0 }, text = { Text("Память переводов (${app.tm.size})") })
                Tab(tab == 1, { tab = 1 }, text = { Text("Термины (${app.glossaryTerms.size})") })
            }
            if (tab == 0) TmTab(app) else GlossaryTab(app)
        }
    }
}

@Composable
private fun TmTab(app: AppState) {
    var query by remember { mutableStateOf("") }
    var kind by remember { mutableStateOf<TmKind?>(null) }
    var importKind by remember { mutableStateOf(TmKind.IMPORTED) }
    var showImport by remember { mutableStateOf(false) }
    val rev = app.tmRevision
    val list = remember(query, kind, rev) {
        val base = if (query.isBlank()) app.tm.all() else app.tm.concordance(query, 2000)
        base.filter { kind == null || it.kind == kind }.take(2000)
    }
    val cs = rememberCoroutineScope()
    val ex = LocalExtra.current
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Поиск по оригиналу и переводу (конкорданс)") }, leadingIcon = { Icon(Icons.Default.Search, null) })
            Dropdown("", listOf<TmKind?>(null) + TmKind.values(), kind, { it?.let(::kindTitle) ?: "Все типы" }, { kind = it })
            OutlinedButton({ showImport = true }) { Icon(Icons.Default.FileOpen, null); Spacer(Modifier.width(6.dp)); Text("Импорт") }
            OutlinedButton({ cs.launch {
                val rows = listOf(listOf("Оригинал", "Перевод", "Тип", "Мод", "Ключ")) + app.tm.all().map { listOf(ru.avvomika.ts4.core.model.TextUtil.stblToEditor(it.source), ru.avvomika.ts4.core.model.TextUtil.stblToEditor(it.target), kindTitle(it.kind), it.mod, it.key?.let { k -> "0x%08X".format(k.toLong() and 0xFFFFFFFFL) } ?: "") }
                app.platform.saveFile("Avvomika_TM.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") { it.write(Xlsx.write("Память", rows, listOf(60, 60, 18, 30, 14))) }?.let { app.toast("Сохранено: $it") }
            } }) { Text("Экспорт XLSX") }
        }
        Text("Показано: ${list.size}", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(vertical = 6.dp))
        val st = rememberLazyListState()
        Box(Modifier.weight(1f)) {
            LazyColumn(state = st, modifier = Modifier.fillMaxSize().padding(end = 10.dp)) {
                items(list) { e ->
                    Row(Modifier.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text(highlight(e.source, ex, query), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(highlight(e.target, ex, query), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.primary, maxLines = 3, overflow = TextOverflow.Ellipsis)
                            Text(kindTitle(e.kind) + (if (e.mod.isNotBlank()) " · ${e.mod}" else ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        TipIconButton("Удалить", { app.removeTm(e) }) { Icon(Icons.Default.Delete, "Удалить") }
                    }
                    HorizontalDivider()
                }
            }
            app.platform.VerticalScrollbar(st, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
        }
    }
    if (showImport) AlertDialog({ showImport = false }, title = { Text("Импорт в память переводов") },
        text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("• Словарь Translator (.dct)\n• XML Translator или DP STBL Editor (нужен оригинал в файле)\n• .package с английскими и русскими таблицами (например, ваши файлы локализации игры — Strings_ENG_US/RUS_RU упакованные в один .package, или переведённый мод)\n• CSV/XLSX со столбцами «Оригинал» и «Перевод»\n• ZIP с любыми из них", style = MaterialTheme.typography.bodySmall)
            Dropdown("Тип словаря", listOf(TmKind.IMPORTED, TmKind.OFFICIAL, TmKind.COMMON, TmKind.PERSONAL), importKind, ::kindTitle, { importKind = it })
            Text("Для официального перевода игры используйте свои файлы установленной игры; приложение их не содержит и не скачивает.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedButton({ cs.launch {
                val files = app.platform.pickFiles(FileKind.DICTIONARIES, true)
                if (files.isEmpty()) return@launch
                showImport = false
                app.work("Импорт словаря…", { files.flatMap { f -> readDictionary(f.name, f.open().use { it.readBytes() }, app.settings.sourceLanguage, app.settings.targetLanguage, importKind) } }) { l -> app.importTm(l); app.toast("Добавлено записей: ${l.size}") }
            } }) { Text("Выбрать файлы…") }
            OutlinedButton({ cs.launch {
                val en = app.platform.pickFiles(FileKind.MODS, false).firstOrNull() ?: return@launch
                app.toast("Теперь выберите файл с русскими строками")
                val ru = app.platform.pickFiles(FileKind.MODS, false).firstOrNull() ?: return@launch
                showImport = false
                app.work("Сопоставление строк…", {
                    TranslationMemory.fromPackagePair(ByteArraySource(en.open().use { it.readBytes() }), ByteArraySource(ru.open().use { it.readBytes() }), app.settings.sourceLanguage, app.settings.targetLanguage, en.name.substringBeforeLast('.')).map { it.copy(kind = importKind) }
                }) { l -> app.importTm(l); app.toast("Добавлено пар: ${l.size}") }
            } }) { Text("Пара файлов: оригинал + перевод…") }
        } },
        confirmButton = { TextButton({ showImport = false }) { Text("Закрыть") } })
}

@Composable
private fun GlossaryTab(app: AppState) {
    var editing by remember { mutableStateOf<Pair<Int, GlossaryTerm>?>(null) }
    var query by remember { mutableStateOf("") }
    val terms = app.glossaryTerms
    val cs = rememberCoroutineScope()
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Text("Термины подсказываются в редакторе и передаются ИИ. Валидатор предупреждает, если термин переведён иначе или «непереводимое» слово изменено.", style = MaterialTheme.typography.bodySmall)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.padding(vertical = 8.dp)) {
            OutlinedTextField(query, { query = it }, Modifier.weight(1f), singleLine = true, placeholder = { Text("Поиск") })
            Button({ editing = -1 to GlossaryTerm("") }) { Icon(Icons.Default.Add, null); Text("Термин") }
            OutlinedButton({ cs.launch {
                val f = app.platform.pickFiles(FileKind.DICTIONARIES, false).firstOrNull() ?: return@launch
                try {
                    val b = f.open().use { it.readBytes() }
                    val rows = if (f.name.endsWith("xlsx", true)) Xlsx.read(b) else Csv.parse(b.toString(Charsets.UTF_8))
                    val h = rows.first().map { it.trim().lowercase() }
                    val s = h.indexOfFirst { it in setOf("термин", "оригинал", "source", "term") }; val t = h.indexOfFirst { it in setOf("перевод", "translation", "target") }
                    val n = h.indexOfFirst { it in setOf("примечание", "note", "comment") }; val d = h.indexOfFirst { it in setOf("не переводить", "dnt") }
                    require(s >= 0) { "Нужен столбец «Термин» или «Оригинал»" }
                    val add = rows.drop(1).filter { it.getOrNull(s)?.isNotBlank() == true }.map { r -> GlossaryTerm(r[s].trim(), r.getOrNull(t)?.trim() ?: "", r.getOrNull(n) ?: "", d >= 0 && r.getOrNull(d)?.trim()?.lowercase() in setOf("да", "yes", "1", "true", "x")) }
                    app.setGlossary((terms.filter { o -> add.none { it.source.equals(o.source, true) } } + add)); app.toast("Импортировано терминов: ${add.size}")
                } catch (e: Exception) { app.toast("Не удалось импортировать: ${e.message}", true) }
            } }) { Text("Импорт CSV/XLSX") }
            OutlinedButton({ cs.launch {
                val rows = listOf(listOf("Термин", "Перевод", "Примечание", "Не переводить")) + terms.map { listOf(it.source, it.target, it.note, if (it.doNotTranslate) "да" else "") }
                app.platform.saveFile("Avvomika_glossary.xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet") { it.write(Xlsx.write("Термины", rows, listOf(30, 30, 40, 14))) }?.let { app.toast("Сохранено: $it") }
            } }) { Text("Экспорт") }
        }
        LazyColumn(Modifier.weight(1f)) {
            val shown = terms.withIndex().filter { query.isBlank() || it.value.source.contains(query, true) || it.value.target.contains(query, true) }
            items(shown) { (i, t) ->
                Row(Modifier.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("${t.source} → ${if (t.doNotTranslate) "(не переводить)" else t.target}", style = MaterialTheme.typography.bodyMedium)
                        if (t.note.isNotBlank()) Text(t.note, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    TipIconButton("Изменить", { editing = i to t }) { Icon(Icons.Default.Edit, "Изменить") }
                    TipIconButton("Удалить", { app.setGlossary(terms.filterIndexed { j, _ -> j != i }) }) { Icon(Icons.Default.Delete, "Удалить") }
                }
                HorizontalDivider()
            }
        }
    }
    editing?.let { (idx, t0) ->
        var t by remember(idx) { mutableStateOf(t0) }
        AlertDialog({ editing = null }, title = { Text(if (idx < 0) "Новый термин" else "Термин") },
            text = { Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                OutlinedTextField(t.source, { t = t.copy(source = it) }, label = { Text("Оригинал") }, singleLine = true)
                OutlinedTextField(t.target, { t = t.copy(target = it) }, label = { Text("Перевод") }, singleLine = true, enabled = !t.doNotTranslate)
                OutlinedTextField(t.note, { t = t.copy(note = it) }, label = { Text("Примечание") })
                LabeledSwitch("Не переводить (имя, бренд, название мода)", t.doNotTranslate, { t = t.copy(doNotTranslate = it) })
                LabeledSwitch("Учитывать регистр", t.caseSensitive, { t = t.copy(caseSensitive = it) })
            } },
            confirmButton = { TextButton({ if (t.source.isNotBlank()) app.setGlossary(if (idx < 0) terms + t else terms.mapIndexed { j, o -> if (j == idx) t else o }); editing = null }) { Text("Сохранить") } },
            dismissButton = { TextButton({ editing = null }) { Text("Отмена") } })
    }
}
