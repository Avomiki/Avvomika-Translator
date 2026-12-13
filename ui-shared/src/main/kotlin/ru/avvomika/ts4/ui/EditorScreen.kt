package ru.avvomika.ts4.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.automirrored.filled.Redo
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.launch
import ru.avvomika.ts4.core.model.Entry
import ru.avvomika.ts4.core.model.EntryStatus
import ru.avvomika.ts4.core.model.TextUtil
import ru.avvomika.ts4.core.model.UpdateMark
import ru.avvomika.ts4.core.validate.Severity
import ru.avvomika.ts4.core.validate.TokenKind
import ru.avvomika.ts4.core.validate.Tokens
import ru.avvomika.ts4.core.validate.Validator
import ru.avvomika.ts4.core.validate.computeStats

enum class EditorDialog { NONE, EXPORT, IMPORT, UPDATE, FIND_REPLACE, AI, DIAGNOSTICS, BACKUPS, PROJECT, FULLSCREEN }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(app: AppState, s: EditorSession) {
    val rev = s.revision
    val rows = remember(s.listVersion, s.filter, s.query, s.searchIn, s.tableFilter) { s.visible() }
    val stats = remember(rev) { s.project.computeStats(s.report) }
    var dialog by remember { mutableStateOf(EditorDialog.NONE) }
    var aiScope by remember { mutableStateOf<List<Int>?>(null) }
    var shiftHeld by remember { mutableStateOf(false) }
    var ctrlHeld by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val searchFocus = remember { FocusRequester() }

    LaunchedEffect(rows) { if (s.currentId == null || rows.none { it.id == s.currentId }) s.currentId = rows.firstOrNull()?.id }
    LaunchedEffect(s.currentId) {
        val idx = rows.indexOfFirst { it.id == s.currentId }
        if (idx >= 0) {
            val vis = listState.layoutInfo.visibleItemsInfo
            if (vis.isEmpty() || idx < vis.first().index || idx > vis.last().index - 1) listState.animateScrollToItem(maxOf(0, idx - 2))
        }
    }

    fun handleKey(e: KeyEvent): Boolean {
        shiftHeld = e.isShiftPressed; ctrlHeld = e.isCtrlPressed || e.isMetaPressed
        if (e.type != KeyEventType.KeyDown) return false
        val ctrl = e.isCtrlPressed || e.isMetaPressed
        return when {
            ctrl && e.key == Key.Z && !e.isShiftPressed -> { s.undo(); true }
            ctrl && (e.key == Key.Y || (e.key == Key.Z && e.isShiftPressed)) -> { s.redo(); true }
            ctrl && e.key == Key.S -> { s.saveNow(); app.toast("Сохранено"); true }
            ctrl && e.key == Key.F -> { runCatching { searchFocus.requestFocus() }; true }
            ctrl && e.key == Key.H -> { dialog = EditorDialog.FIND_REPLACE; true }
            ctrl && e.key == Key.E -> { dialog = EditorDialog.EXPORT; true }
            ctrl && e.key == Key.DirectionDown -> { s.move(1, rows); true }
            ctrl && e.key == Key.DirectionUp -> { s.move(-1, rows); true }
            ctrl && e.key == Key.A && e.isShiftPressed -> { s.selected.clear(); s.selected.addAll(rows.map { it.id }); true }
            e.key == Key.F2 -> { dialog = EditorDialog.FULLSCREEN; true }
            e.key == Key.Escape && s.selected.isNotEmpty() -> { s.selected.clear(); true }
            else -> false
        }
    }

    Scaffold(
        modifier = Modifier.onPreviewKeyEvent(::handleKey),
        topBar = {
            TopAppBar(
                navigationIcon = { TipIconButton("К проектам", onClick = { app.closeProject() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "К проектам") } },
                // buttons at the left edge, the project name and progress at the right edge
                title = {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        TipIconButton("Отменить (Ctrl+Z)", onClick = s::undo, enabled = s.canUndo) { Icon(Icons.AutoMirrored.Filled.Undo, "Отменить (Ctrl+Z)") }
                        TipIconButton("Повторить (Ctrl+Y)", onClick = s::redo, enabled = s.canRedo) { Icon(Icons.AutoMirrored.Filled.Redo, "Повторить (Ctrl+Y)") }
                        val errs = s.report.entriesWithErrors
                        Tip(if (errs > 0) "Показать строки с ошибками" else "Показать строки с предупреждениями") { AssistChip(onClick = { s.filter = if (errs > 0) RowFilter.ERRORS else RowFilter.WARNINGS },
                            label = { Text(if (errs > 0) "Ошибок: $errs" else "Ошибок нет") },
                            leadingIcon = { Icon(if (errs > 0) Icons.Default.ErrorOutline else Icons.Default.CheckCircle, null, tint = if (errs > 0) MaterialTheme.colorScheme.error else LocalExtra.current.statusApproved) }) }
                        Spacer(Modifier.width(4.dp))
                        TipIconButton("ИИ-перевод", onClick = { aiScope = null; dialog = EditorDialog.AI }) { Icon(Icons.Outlined.AutoAwesome, "ИИ-перевод") }
                        TipIconButton("Найти и заменить (Ctrl+H)", onClick = { dialog = EditorDialog.FIND_REPLACE }) { Icon(Icons.Outlined.FindReplace, "Найти и заменить (Ctrl+H)") }
                        Tip("Сохранить перевод в .package и другие форматы (Ctrl+E)") { FilledTonalButton(onClick = { dialog = EditorDialog.EXPORT }) { Icon(Icons.Outlined.Save, null); Spacer(Modifier.width(6.dp)); Text("Экспорт") } }
                        var more by remember { mutableStateOf(false) }
                        Box {
                            TipIconButton("Ещё действия: импорт, обновление мода, резервные копии…", onClick = { more = true }) { Icon(Icons.Default.MoreVert, "Ещё действия") }
                            DropdownMenu(more, { more = false }) {
                                DropdownMenuItem({ Text("Импорт перевода (package, XML DP/Translator, JSON, STBL, CSV, XLSX)") }, { more = false; dialog = EditorDialog.IMPORT }, leadingIcon = { Icon(Icons.Outlined.FileOpen, null) })
                                DropdownMenuItem({ Text("Обновить мод до новой версии") }, { more = false; dialog = EditorDialog.UPDATE }, leadingIcon = { Icon(Icons.Outlined.Update, null) })
                                DropdownMenuItem({ Text("Добавить файлы мода в проект") }, { more = false; scope.launch {
                                    val files = app.platform.pickFiles(FileKind.MODS, true)
                                    if (files.isNotEmpty()) app.work("Добавление файлов…", { app.addFilesTo(s.project, files) }) { m -> m.forEach(app::toast); s.bulkChanged() }
                                } }, leadingIcon = { Icon(Icons.Outlined.NoteAdd, null) })
                                DropdownMenuItem({ Text("Заполнить из памяти переводов (100%)") }, { more = false; val n = app.fillFromTm(s.project); s.bulkChanged(); app.toast("Заполнено строк: $n") }, leadingIcon = { Icon(Icons.Outlined.Memory, null) })
                                DropdownMenuItem({ Text("Диагностика мода (текст вне STBL)") }, { more = false; dialog = EditorDialog.DIAGNOSTICS }, leadingIcon = { Icon(Icons.Outlined.ManageSearch, null) })
                                DropdownMenuItem({ Text("Резервные копии проекта") }, { more = false; dialog = EditorDialog.BACKUPS }, leadingIcon = { Icon(Icons.Outlined.History, null) })
                                DropdownMenuItem({ Text("Параметры проекта (языки, имя файла)") }, { more = false; dialog = EditorDialog.PROJECT }, leadingIcon = { Icon(Icons.Outlined.Tune, null) })
                                DropdownMenuItem({ Text("Отметить все переведённые как проверенные") }, { more = false; s.setStatus(s.project.entries.filter { it.status == EntryStatus.TRANSLATED && s.report.of(it.id).none { i -> i.severity == Severity.ERROR } }.map { it.id }, EntryStatus.APPROVED) }, leadingIcon = { Icon(Icons.Outlined.DoneAll, null) })
                            }
                        }
                        FeedbackButton(app, withText = false)
                        Spacer(Modifier.width(16.dp))
                        // takes all the room left and keeps the text at the right edge; a long name is shortened with "…"
                        Column(Modifier.weight(1f).padding(end = 12.dp), horizontalAlignment = Alignment.End) {
                            Text(s.project.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text("${stats.percent}% · ${stats.translated}/${stats.strings} · проверено ${stats.approved}" + (if (s.dirty) " · сохранение…" else " · сохранено"),
                                style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                },
            )
        },
    ) { pad ->
        Column(Modifier.padding(pad).fillMaxSize().imePadding()) {
            FilterBar(app, s, rows.size, searchFocus, onAiSelected = { aiScope = s.selected.toList(); dialog = EditorDialog.AI })
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val landscape = maxWidth > maxHeight && maxWidth >= 700.dp
                var panelFraction by remember { mutableFloatStateOf(0.5f) }
                val density = LocalDensity.current
                val totalPx = with(density) { maxHeight.toPx() }
                Column(Modifier.fillMaxSize()) {
                    if (landscape) TableHeader(app)
                    Box(Modifier.weight(1f - panelFraction).fillMaxWidth()) {
                        LazyColumn(state = listState, modifier = Modifier.fillMaxSize().padding(end = 10.dp)) {
                            items(rows, key = { it.id }) { e ->
                                EntryRow(app, s, e, landscape, rev,
                                    onClick = {
                                        when {
                                            shiftHeld && s.currentId != null -> {
                                                val a = rows.indexOfFirst { it.id == s.currentId }; val b = rows.indexOf(e)
                                                if (a >= 0) for (i in minOf(a, b)..maxOf(a, b)) if (rows[i].id !in s.selected) s.selected.add(rows[i].id)
                                            }
                                            ctrlHeld || s.selected.isNotEmpty() -> if (e.id in s.selected) s.selected.remove(e.id) else s.selected.add(e.id)
                                        }
                                        s.currentId = e.id
                                    },
                                    onLongClick = { if (e.id in s.selected) s.selected.remove(e.id) else s.selected.add(e.id) })
                            }
                        }
                        app.platform.VerticalScrollbar(listState, Modifier.align(Alignment.CenterEnd).fillMaxHeight())
                        if (rows.isEmpty()) Text("Нет строк для выбранного фильтра", Modifier.align(Alignment.Center), color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    // drag handle between list and editor
                    Box(Modifier.fillMaxWidth().height(14.dp).background(MaterialTheme.colorScheme.surfaceContainerHigh)
                        .pointerInput(totalPx) { detectDragGestures { ch, d -> ch.consume(); panelFraction = (panelFraction - d.y / totalPx).coerceIn(0.2f, 0.8f) } },
                        contentAlignment = Alignment.Center) {
                        Box(Modifier.width(48.dp).height(4.dp).background(MaterialTheme.colorScheme.outline, MaterialTheme.shapes.small))
                    }
                    Box(Modifier.weight(panelFraction).fillMaxWidth()) {
                        val cur = s.currentId?.let { s.entry(it) }
                        if (cur != null) EntryEditorPanel(app, s, cur, rows, rev, landscape, onFullscreen = { dialog = EditorDialog.FULLSCREEN }, onAi = { aiScope = listOf(cur.id); dialog = EditorDialog.AI })
                        else Text("Выберите строку", Modifier.align(Alignment.Center))
                    }
                }
            }
        }
    }

    when (dialog) {
        EditorDialog.EXPORT -> ExportDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.IMPORT -> ImportTranslationDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.UPDATE -> UpdateModDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.FIND_REPLACE -> FindReplaceDialog(app, s, rows) { dialog = EditorDialog.NONE }
        EditorDialog.AI -> AiDialog(app, s, aiScope, rows) { dialog = EditorDialog.NONE }
        EditorDialog.DIAGNOSTICS -> DiagnosticsDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.BACKUPS -> BackupsDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.PROJECT -> ProjectSettingsDialog(app, s) { dialog = EditorDialog.NONE }
        EditorDialog.FULLSCREEN -> s.currentId?.let { s.entry(it) }?.let { FullscreenEditor(app, s, it) { dialog = EditorDialog.NONE } }
        EditorDialog.NONE -> {}
    }
}

@Composable
private fun FilterBar(app: AppState, s: EditorSession, count: Int, searchFocus: FocusRequester, onAiSelected: () -> Unit) {
    @Suppress("DEPRECATION") val clip = androidx.compose.ui.platform.LocalClipboardManager.current
    Surface(color = MaterialTheme.colorScheme.surfaceContainer) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Dropdown("", RowFilter.values().toList(), s.filter, { it.title }, { s.filter = it })
                if (s.project.tables.size > 1) Dropdown("", listOf<Int?>(null) + s.project.tables.map { it.id }, s.tableFilter,
                    { id -> if (id == null) "Все таблицы (${s.project.tables.size})" else s.project.table(id)!!.let { t -> (s.project.file(t.fileId)?.name?.take(24) ?: "") + " · " + t.label } }, { s.tableFilter = it })
                OutlinedTextField(s.query, { s.query = it }, Modifier.weight(1f).focusRequester(searchFocus), singleLine = true,
                    placeholder = { Text("Поиск (Ctrl+F)") }, leadingIcon = { Icon(Icons.Default.Search, null) },
                    trailingIcon = { if (s.query.isNotEmpty()) TipIconButton("Очистить", { s.query = "" }) { Icon(Icons.Default.Close, "Очистить") } },
                    textStyle = MaterialTheme.typography.bodyMedium)
                Dropdown("", SearchIn.values().toList(), s.searchIn, { it.title }, { s.searchIn = it })
                Text("$count", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
                TipIconButton("Обновить список по фильтру", { s.refreshList() }) { Icon(Icons.Default.Refresh, "Обновить список по фильтру") }
            }
            if (s.selected.isNotEmpty()) {
                Row(Modifier.padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Выбрано: ${s.selected.size}", style = MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.weight(1f)) {
                        item { AssistChip({ s.setStatus(s.selected.toList(), EntryStatus.APPROVED) }, { Text("Проверено") }, leadingIcon = { Icon(Icons.Default.Done, null) }) }
                        item { AssistChip({ s.setStatus(s.selected.toList(), EntryStatus.REVIEW) }, { Text("На вычитку") }) }
                        item { AssistChip(onAiSelected, { Text("ИИ-перевод") }, leadingIcon = { Icon(Icons.Outlined.AutoAwesome, null) }) }
                        item { AssistChip({ s.copySource(s.selected.toList()) }, { Text("Копировать оригинал") }) }
                        item { AssistChip({ s.clear(s.selected.toList()) }, { Text("Очистить перевод") }) }
                        item { AssistChip({ clip.setText(androidx.compose.ui.text.AnnotatedString(s.selected.mapNotNull { s.entry(it) }.joinToString("\n") { TextUtil.stblToEditor(it.translation.ifEmpty { it.source }) })) }, { Text("Копировать текст") }) }
                    }
                    TextButton({ s.selected.clear() }) { Text("Снять выбор") }
                }
            }
        }
    }
}

@Composable
private fun TableHeader(app: AppState) {
    val split = app.settings.columnSplit
    var local by remember { mutableFloatStateOf(split) }
    BoxWithConstraints(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh).padding(vertical = 6.dp)) {
        val w = with(LocalDensity.current) { maxWidth.toPx() }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            if (app.settings.showKeys) Text("Ключ", Modifier.width(96.dp), style = MaterialTheme.typography.labelLarge)
            Text("Оригинал", Modifier.weight(local), style = MaterialTheme.typography.labelLarge)
            Box(Modifier.width(16.dp).height(20.dp).pointerInput(w) { detectDragGestures(onDragEnd = { app.updateSettings { it.copy(columnSplit = local) } }) { ch, d -> ch.consume(); local = (local + d.x / w).coerceIn(0.2f, 0.8f) } }, contentAlignment = Alignment.Center) {
                Box(Modifier.width(2.dp).fillMaxHeight().background(MaterialTheme.colorScheme.outline))
            }
            Text("Перевод", Modifier.weight(1f - local), style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(28.dp))
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun EntryRow(app: AppState, s: EditorSession, e: Entry, landscape: Boolean, rev: Int, onClick: () -> Unit, onLongClick: () -> Unit) {
    val ex = LocalExtra.current
    val issues = s.report.of(e.id)
    val hasErr = issues.any { it.severity == Severity.ERROR }
    val hasWarn = issues.isNotEmpty()
    val current = s.currentId == e.id
    val sel = e.id in s.selected
    val bg = when { current -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f); sel -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f); else -> Color.Transparent }
    val fs = app.settings.editorFontSize.sp
    val q = if (s.searchIn != SearchIn.KEY) s.query.trim() else ""
    val qbg = MaterialTheme.colorScheme.secondaryContainer
    Column(Modifier.fillMaxWidth().background(bg).combinedClickable(onClick = onClick, onLongClick = onLongClick)) {
        Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
            Box(Modifier.width(4.dp).fillMaxHeight().background(statusColor(e.status)))
            if (s.selected.isNotEmpty()) Checkbox(sel, { onLongClick() }, Modifier.align(Alignment.CenterVertically))
            val src = remember(e.source, q) { highlight(e.source, ex, q, qbg) }
            val dst = remember(e.translation, q, rev) { highlight(e.translation, ex, q, qbg) }
            if (landscape) {
                Row(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
                    if (app.settings.showKeys) Text(e.keyHex, Modifier.width(96.dp), fontFamily = Mono, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(src, Modifier.weight(app.settings.columnSplit).padding(end = 12.dp), fontSize = fs, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Text(if (e.translation.isEmpty()) highlight("—", ex) else dst, Modifier.weight(1f - app.settings.columnSplit), fontSize = fs, maxLines = 4, overflow = TextOverflow.Ellipsis,
                        color = if (e.isTranslated) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
                }
            } else {
                Column(Modifier.weight(1f).padding(horizontal = 8.dp, vertical = 8.dp)) {
                    if (app.settings.showKeys) Text(e.keyHex, fontFamily = Mono, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    Text(src, fontSize = fs, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    Spacer(Modifier.height(4.dp))
                    Text(if (e.translation.isEmpty()) highlight("—", ex) else dst, fontSize = fs, maxLines = 3, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.primary)
                }
            }
            Column(Modifier.width(28.dp).padding(top = 8.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                if (hasErr) Icon(Icons.Default.Error, "Ошибка", Modifier.size(18.dp), tint = MaterialTheme.colorScheme.error)
                else if (hasWarn && e.isTranslated) Icon(Icons.Default.Warning, "Предупреждение", Modifier.size(18.dp), tint = ex.warning)
                if (e.updateMark == UpdateMark.NEW) Text("NEW", fontSize = 9.sp, color = MaterialTheme.colorScheme.secondary, fontWeight = FontWeight.Bold)
                if (e.updateMark == UpdateMark.CHANGED) Text("ИЗМ", fontSize = 9.sp, color = ex.warning, fontWeight = FontWeight.Bold)
                if (e.machine) Icon(Icons.Outlined.AutoAwesome, "Машинный перевод", Modifier.size(14.dp), tint = MaterialTheme.colorScheme.secondary)
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}

@Composable
private fun EntryEditorPanel(app: AppState, s: EditorSession, e: Entry, rows: List<Entry>, rev: Int, landscape: Boolean, onFullscreen: () -> Unit, onAi: () -> Unit) {
    val ex = LocalExtra.current
    var tfv by remember(e.id) { mutableStateOf(TextFieldValue(TextUtil.stblToEditor(e.translation))) }
    LaunchedEffect(e.id, rev) { val t = TextUtil.stblToEditor(e.translation); if (t != tfv.text) tfv = TextFieldValue(t, TextRange(t.length)) }
    val focus = remember { FocusRequester() }
    LaunchedEffect(e.id) { runCatching { focus.requestFocus() } }
    val table = s.project.table(e.tableId)
    val liveIssues = remember(e.id, tfv.text, rev) {
        val tmp = e.copy(translation = TextUtil.editorToStbl(tfv.text), status = if (tfv.text.isEmpty()) EntryStatus.UNTRANSLATED else EntryStatus.TRANSLATED)
        Validator.check(tmp, s.project.targetLanguage, app.glossary) + s.report.of(e.id).filter { it.code == "INCONSISTENT" || it.code == "DUP_KEY" }
    }
    val tmMatches = remember(e.id, app.tmRevision) { app.tm.search(e.source, s.project.targetLanguage, 60, 5).filter { it.entry.target != e.translation || it.score < 100 } }
    val terms = remember(e.id) { app.glossary.relevant(e.source) }
    val fs = app.settings.editorFontSize.sp

    fun approveAndNext() {
        if (tfv.text.isEmpty()) return
        s.setTranslation(e.id, TextUtil.editorToStbl(tfv.text))
        s.setStatus(listOf(e.id), EntryStatus.APPROVED)
        if (app.settings.autoAdvance) {
            val idx = rows.indexOfFirst { it.id == e.id }
            val next = rows.drop(idx + 1).firstOrNull { it.status != EntryStatus.APPROVED } ?: rows.getOrNull(idx + 1)
            if (next != null) s.currentId = next.id
        }
    }

    fun insert(token: String) {
        val t = tfv.text; val sel = tfv.selection
        val nt = t.substring(0, sel.min) + token + t.substring(sel.max)
        tfv = TextFieldValue(nt, TextRange(sel.min + token.length))
        s.setTranslation(e.id, TextUtil.editorToStbl(nt))
        runCatching { focus.requestFocus() }
    }

    Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxSize().padding(12.dp)) {
            Column(Modifier.weight(if (landscape) 0.68f else 1f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(e.keyHex, fontFamily = Mono, style = MaterialTheme.typography.labelLarge)
                    Pill(statusTitle(e.status), statusColor(e.status))
                    if (e.machine) Pill("ИИ", MaterialTheme.colorScheme.secondary)
                    Text((s.project.file(table?.fileId ?: -1)?.name ?: "") + " · " + (table?.label ?: ""), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    TipIconButton("Предыдущая (Ctrl+↑)", { s.move(-1, rows) }) { Icon(Icons.Default.KeyboardArrowUp, "Предыдущая (Ctrl+↑)") }
                    TipIconButton("Следующая (Ctrl+↓)", { s.move(1, rows) }) { Icon(Icons.Default.KeyboardArrowDown, "Следующая (Ctrl+↓)") }
                    TipIconButton("Полноэкранное редактирование (F2)", onFullscreen) { Icon(Icons.Default.OpenInFull, "Полноэкранное редактирование (F2)") }
                }
                e.previousSource?.let {
                    Text("Было в старой версии:", style = MaterialTheme.typography.labelMedium, color = ex.warning)
                    SelectionContainer { Text(highlight(it, ex), fontSize = fs, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                    Spacer(Modifier.height(6.dp))
                }
                SelectionContainer { Text(highlight(e.source, ex), fontSize = fs, modifier = Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainer, MaterialTheme.shapes.small).padding(10.dp)) }
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = tfv,
                    onValueChange = { v -> val changed = v.text != tfv.text; tfv = v; if (changed) s.setTranslation(e.id, TextUtil.editorToStbl(v.text)) },
                    modifier = Modifier.fillMaxWidth().focusRequester(focus).testTag("translationField").onPreviewKeyEvent { k ->
                        if (k.type == KeyEventType.KeyDown && (k.isCtrlPressed || k.isMetaPressed)) when {
                            k.key == Key.Enter -> { approveAndNext(); true }
                            k.key == Key.C && k.isShiftPressed -> { tfv = TextFieldValue(TextUtil.stblToEditor(e.source)); s.setTranslation(e.id, e.source); true }
                            k.key == Key.T -> { onAi(); true }
                            else -> false
                        } else false
                    },
                    label = { Text("Перевод") },
                    textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = fs),
                    visualTransformation = TokenVisualTransformation(ex),
                    minLines = 2,
                )
                val tokens = remember(e.source) { Tokens.scan(e.source).filter { it.kind != TokenKind.TAG || true }.map { if (it.kind == TokenKind.LINEBREAK) "\n" else it.text }.distinct() }
                if (tokens.isNotEmpty()) LazyRow(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    item { Text("Вставить:", style = MaterialTheme.typography.labelMedium, modifier = Modifier.padding(top = 8.dp)) }
                    items(tokens) { t -> SuggestionChip({ insert(t) }, { Text(if (t == "\n") "↵ перенос" else t, fontFamily = Mono, fontSize = 12.sp) }) }
                }
                Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Button(::approveAndNext, enabled = tfv.text.isNotEmpty()) { Icon(Icons.Default.Done, null); Spacer(Modifier.width(4.dp)); Text("Подтвердить") }
                    OutlinedButton({ s.setStatus(listOf(e.id), EntryStatus.REVIEW) }, enabled = tfv.text.isNotEmpty()) { Text("На вычитку") }
                    TextButton({ tfv = TextFieldValue(TextUtil.stblToEditor(e.source)); s.setTranslation(e.id, e.source) }) { Text("Копия оригинала") }
                    TextButton(onAi) { Icon(Icons.Outlined.AutoAwesome, null); Spacer(Modifier.width(4.dp)); Text("ИИ") }
                }
                for (i in liveIssues) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Icon(if (i.severity == Severity.ERROR) Icons.Default.Error else Icons.Default.Warning, null, Modifier.size(16.dp), tint = if (i.severity == Severity.ERROR) MaterialTheme.colorScheme.error else ex.warning)
                    Spacer(Modifier.width(6.dp))
                    Text(i.message, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
                    if (i.severity == Severity.WARNING && i.code != "EMPTY") TextButton({ s.acceptWarning(e.id, i.code) }) { Text("Принять") }
                }
                if (!landscape) SidePanel(app, s, e, tmMatches, terms, ::insert) { t -> tfv = TextFieldValue(TextUtil.stblToEditor(t)); s.setTranslation(e.id, t) }
            }
            if (landscape) {
                VerticalDivider(Modifier.padding(horizontal = 12.dp))
                Column(Modifier.weight(0.32f).fillMaxHeight().verticalScroll(rememberScrollState())) {
                    SidePanel(app, s, e, tmMatches, terms, ::insert) { t -> tfv = TextFieldValue(TextUtil.stblToEditor(t)); s.setTranslation(e.id, t) }
                }
            }
        }
    }
}

@Composable
private fun SidePanel(app: AppState, s: EditorSession, e: Entry, tm: List<ru.avvomika.ts4.core.tm.TmMatch>, terms: List<ru.avvomika.ts4.core.tm.GlossaryTerm>, insert: (String) -> Unit, apply: (String) -> Unit) {
    val ex = LocalExtra.current
    Text("Память переводов", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    if (tm.isEmpty()) Text("Совпадений нет", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    for (m in tm) OutlinedCard(onClick = { apply(m.entry.target) }, modifier = Modifier.fillMaxWidth().padding(vertical = 3.dp)) {
        Column(Modifier.padding(8.dp)) {
            Row { Pill("${m.score}%", if (m.score == 100) ex.statusApproved else MaterialTheme.colorScheme.secondary); Spacer(Modifier.width(6.dp)); Text(m.entry.mod.ifBlank { m.entry.kind.name }, style = MaterialTheme.typography.labelSmall, maxLines = 1) }
            Text(highlight(m.entry.source, ex), style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(highlight(m.entry.target, ex), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
    if (terms.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Text("Термины", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        for (t in terms) Row(verticalAlignment = Alignment.CenterVertically) {
            Text("${t.source} → ${if (t.doNotTranslate) "(не переводить)" else t.target}", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (!t.doNotTranslate && t.target.isNotBlank()) TextButton({ insert(t.target) }) { Text("Вставить") }
        }
    }
    Spacer(Modifier.height(8.dp))
    var comment by remember(e.id) { mutableStateOf(e.comment) }
    OutlinedTextField(comment, { comment = it; e.comment = it; s.markDirty() }, Modifier.fillMaxWidth(), label = { Text("Примечание") }, textStyle = MaterialTheme.typography.bodySmall)
    if (e.history.isNotEmpty()) {
        var open by remember(e.id) { mutableStateOf(false) }
        TextButton({ open = !open }) { Text("История изменений (${e.history.size})") }
        if (open) for (h in e.history.asReversed().take(15)) Column(Modifier.padding(vertical = 2.dp)) {
            Text(java.text.SimpleDateFormat("dd.MM HH:mm").format(java.util.Date(h.time)) + " · " + statusTitle(h.status) + " · " + h.origin, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(TextUtil.stblToEditor(h.text).ifEmpty { "—" }, style = MaterialTheme.typography.bodySmall, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.combinedClickableCompat { if (h.text.isNotEmpty()) apply(h.text) })
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
private fun Modifier.combinedClickableCompat(onClick: () -> Unit): Modifier = this.then(Modifier.combinedClickable(onClick = onClick))

@Composable
private fun FullscreenEditor(app: AppState, s: EditorSession, e: Entry, onClose: () -> Unit) {
    val ex = LocalExtra.current
    var tfv by remember { mutableStateOf(TextFieldValue(TextUtil.stblToEditor(e.translation))) }
    Dialog(onClose, DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize().padding(24.dp).imePadding(), shape = MaterialTheme.shapes.large) {
            Column(Modifier.padding(20.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Строка ${e.keyHex}", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    TextButton(onClose) { Text("Отмена") }
                    Button({ s.setTranslation(e.id, TextUtil.editorToStbl(tfv.text)); onClose() }) { Text("Готово") }
                }
                Spacer(Modifier.height(12.dp))
                Row(Modifier.weight(1f)) {
                    SelectionContainer(Modifier.weight(1f).fillMaxHeight().verticalScroll(rememberScrollState())) { Text(highlight(e.source, ex), fontSize = (app.settings.editorFontSize + 2).sp) }
                    Spacer(Modifier.width(16.dp))
                    OutlinedTextField(tfv, { tfv = it }, Modifier.weight(1f).fillMaxHeight(), textStyle = MaterialTheme.typography.bodyLarge.copy(fontSize = (app.settings.editorFontSize + 2).sp), visualTransformation = TokenVisualTransformation(ex))
                }
            }
        }
    }
}
